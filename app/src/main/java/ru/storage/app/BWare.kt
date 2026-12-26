package ru.storage.app

import android.content.Context
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.snapshotFlow
import java.util.Locale

/*
 * «Приём B-Ware» — приём испорченного товара, который привезли.
 * Окно 1 (минимализм): Отправитель, Номер заказа, Номер машины, Номер прицепа (каждое на своей строке), поиск «Товар» с «+»,
 *   ниже обычный список. Тап по строке +1 (вибрация, голос), тап по числу — барабан цифр,
 *   свайп вправо — срок годности, свайп влево — «Причины» и «Удалить», удержание — причины и повреждения.
 *   «Далее» (вверху справа) — предпросмотр документа и печать.
 * Состояние живёт в BWareHolder, поэтому не теряется при переходе между вкладками.
 */

object BWareHolder {
    /** номер приёма в списке и время создания */
    var id by mutableStateOf("")
    var created by mutableStateOf(0L)
    /** true — открыто окно данных приёма, false — список приёмов */
    var editing by mutableStateOf(false)
    var sender by mutableStateOf("")
    var order by mutableStateOf("")
    var truck by mutableStateOf("")
    var trailer by mutableStateOf("")
    /** Водитель расписался на накладной: на документе (1-й лист) появляется рукописная надпись. */
    var driverSigned by mutableStateOf(false)
    val rows = mutableStateListOf<ItemRow>()
    /** 0 — ввод и подсчёт, 1 — предпросмотр и печать */
    var step by mutableIntStateOf(0)

    /** Код приёма: он в QR на документе и в имени каждого фото (BW-КОД-….jpg). Пусто, пока не нужен. */
    var code by mutableStateOf("")
    /** Имена файлов фото испорченного товара этого приёма (до BW_MAX_PHOTOS). */
    val photos = mutableStateListOf<String>()

    fun ensureCode(): String {
        if (code.isBlank()) code = newBwCode()
        return code
    }

    /** Очистка не удаляет файлы фото: QR на уже напечатанном документе должен продолжать открывать их. */
    fun clear() {
        id = ""
        created = 0L
        sender = ""
        order = ""
        truck = ""
        trailer = ""
        driverSigned = false
        rows.clear()
        photos.clear()
        code = ""
        step = 0
        BWareDraft.delete("recv")
    }
}

/** Варианты повреждений при приёме: как испортился, в каком виде привезли, что с содержимым. */
object BWareDetails {
    val groups: List<Pair<String, List<String>>> = listOf(
        "Когда испортился" to listOf(
            "Испортился во время перевозки",
            "Был испорчен уже при погрузке (таким и привезли)",
            "Причина неизвестна"
        ),
        "В каком виде привезли" to listOf(
            "Паллет упал или груз сместился",
            "Плёнка на паллете порвана",
            "Коробка помята",
            "Коробка мокрая",
            "Упаковка порвана",
            "Упаковка вскрыта",
            "Крышка или пробка открыта",
            "Упаковка грязная",
            "Этикетка повреждена или отсутствует"
        ),
        "Содержимое" to listOf(
            "Товар рассыпался",
            "Содержимое осталось внутри упаковки",
            "Содержимое вытекло или высыпалось наружу",
            "Стекло или банка разбита, треснула",
            "Товар раздавлен или деформирован",
            "Плесень или посторонний запах",
            "Срок годности истёк"
        )
    )
}

internal fun bwQty(s: String): Double = normalizeQty(s).toDoubleOrNull() ?: 0.0

internal fun bwFmt(d: Double): String =
    if (d == Math.floor(d) && d < 1e9) d.toLong().toString()
    else String.format(Locale.ROOT, "%.2f", d).trimEnd('0').trimEnd('.')

internal fun bwEsc(s: String) =
    s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

internal fun bwDash(s: String) = s.trim().ifBlank { "—" }

/** Выбранное в позиции по группам (для документа): «Группа: пункт; пункт» построчно. */
internal fun bwDetailsHtml(row: ItemRow, groups: List<Pair<String, List<String>>>): String {
    val sb = StringBuilder()
    groups.forEach { (title, opts) ->
        val sel = opts.filter { it in row.reasons }
        if (sel.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.append("<br>")
            sb.append("<b>${bwEsc(trOpt(title))}:</b> ").append(sel.joinToString("; ") { bwEsc(trOpt(it)) })
        }
    }
    if (row.note.isNotBlank()) {
        if (sb.isNotEmpty()) sb.append("<br>")
        sb.append("<i>${bwEsc(row.note.trim()).replace("\n", "<br>")}</i>")
    }
    return if (sb.isEmpty()) "—" else sb.toString()
}

internal const val BW_CSS =
    "@page{margin:12mm}body{font-family:sans-serif;font-size:12px;color:#111;margin:0;padding:8mm 10mm}" +
        "h1{font-size:20px;margin:0 0 8px}h2{font-size:15px;margin:16px 0 6px}" +
        "table{border-collapse:collapse;width:100%}" +
        "th,td{border:1px solid #888;padding:4px 5px;text-align:left;vertical-align:top}" +
        "th{background:#eee}.n{text-align:right;white-space:nowrap}" +
        ".info td{border:none;padding:2px 10px 2px 0}.info td:first-child{color:#444}" +
        ".sign{margin-top:36px}.sign td{border:none;padding:18px 10px 0 0;width:50%}" +
        ".line{border-top:1px solid #111;padding-top:2px;font-size:11px;color:#444}" +
        Signature.CSS

/** HTML документа приёма для предпросмотра и печати. Язык(и) и автоподпись — по настройкам печати. */
private fun bwareHtml(receiver: String, now: Long, photosHtml: String = "", qrHtml: String = ""): String {
    val h = BWareHolder
    // слева — только значения, как в образце; пустое значение — «–»
    val info = DocLayout.info(
        listOf(
            "" to bwDash(h.sender),
            "" to bwDash(h.order),
            "" to bwDash(h.truck),
            "" to bwDash(h.trailer),
            "" to bwDash(receiver),
            "" to fmtTime(now)
        )
    )
    val top = DocLayout.top(info, DocLayout.title("bw_t1", "bw_t2"))
    val head = "<table class='dt'><tr><th></th><th>${trb("th_item")}</th><th class='n'>${trb("th_qty")}</th>" +
        "<th>${trb("th_expiry")}</th><th>${trb("th_details")}</th></tr>"
    var total = 0.0
    val rows = mutableListOf<String>()
    val heights = mutableListOf<Int>()
    h.rows.forEachIndexed { i, r ->
        val q = bwQty(r.fact)
        total += q
        val art = ArticleLookup.html(r)
        val details = bwDetailsHtml(r, BWareDetails.groups)
        rows.add(
            "<tr><td>${i + 1}.</td><td>${bwEsc(r.name.trim())}$art</td><td class='n'>${bwFmt(q)}</td>" +
                "<td>${bwEsc(bwDash(r.expiry))}</td><td>$details</td></tr>"
        )
        val nameLines = bwLines(r.name, 22) + if (art.isBlank()) 0 else bwLines(art, 26)
        val detailLines = details.split("<br>").sumOf { bwLines(it, 22) }
        heights.add(20 + 16 * maxOf(nameLines, detailLines))
    }
    val totalRow = "<tr class='tot'><th></th><th>${trb("total")}</th><th class='n'>${bwFmt(total)}</th><th></th><th></th></tr>"

    // низ документа: надпись «водитель расписался» и подпись (с автоподписью) — всегда внизу листа, не под списком
    var note = ""
    if (h.driverSigned) {
        val sb = StringBuilder("<style>.drv .sigtext{max-width:520px}.drv{margin:16px 0 0;page-break-inside:avoid}</style><div class='drv'>")
        trList("driver_signed").forEach { sb.append(Signature.handwritten(it, 900.0)) }
        note = sb.append("</div>").toString()
    }
    val sign = DocLayout.signBlock(receiver, now)
    val qr = if (qrHtml.isNotBlank()) "<div>$qrHtml</div>" else ""

    // разбиение на листы по оценке высоты строк (в px, с запасом)
    val pageH = 780
    val topH = 240
    val qrH = if (qr.isEmpty()) 0 else 180
    val signH = 150 + if (h.driverSigned) 130 * trList("driver_signed").size else 0
    fun cap(page: Int) = if (page == 0) pageH - topH - qrH else pageH - 40
    val pages = mutableListOf(mutableListOf<Int>())
    var used = 0
    heights.forEachIndexed { i, rh ->
        if (used + rh > cap(pages.lastIndex) && pages.last().isNotEmpty()) {
            pages.add(mutableListOf())
            used = 0
        }
        pages.last().add(i)
        used += rh
    }
    val onePage = pages.size == 1 && topH + heights.sum() + maxOf(qrH, signH) <= pageH
    // подписи не хватает места на последнем листе списка: переносим на новый лист вместе с последней строкой
    if (!onePage && (pages.size == 1 || pages.last().sumOf { heights[it] } + signH > cap(pages.lastIndex))) {
        val prev = pages.last()
        pages.add(if (prev.size > 1) mutableListOf(prev.removeAt(prev.lastIndex)) else mutableListOf())
    }
    val bodies = pages.mapIndexed { p, ids ->
        val last = p == pages.lastIndex
        if (ids.isEmpty() && !last) "" else
            head + ids.joinToString("") { rows[it] } + (if (last) totalRow else "") + "</table>"
    }
    // QR — всегда на первом листе слева внизу, подпись — внизу последнего листа списка справа
    val bottoms = pages.indices.map { p ->
        val first = p == 0
        val last = p == pages.lastIndex
        val left = if (first && qr.isNotEmpty()) qr else "<div></div>"
        when {
            last -> "$note<div class='bot'>$left$sign</div>"
            first -> "<div class='bot'>$left<div></div></div>"
            else -> ""
        }
    }
    return DocLayout.pages(top, bodies, bottoms, after = photosHtml)
}

/** Сколько строк займёт текст (без HTML-тегов) в колонке шириной perLine знаков. */
private fun bwLines(text: String, perLine: Int): Int =
    text.replace(Regex("<[^>]*>"), "").split("\n").sumOf { maxOf(1, (it.length + perLine - 1) / perLine) }

private val bwBg = CoroutineScope(SupervisorJob() + Dispatchers.IO)

private fun bwToast(ctx: Context, text: String) {
    android.os.Handler(android.os.Looper.getMainLooper()).post {
        Toast.makeText(ctx.applicationContext, text, Toast.LENGTH_LONG).show()
    }
}

/**
 * Кнопка «Печать»: на принтер уходит документ с фото на втором листе (6×8 см); в фоне тот же документ сохраняется PDF-файлом на Google Диск — QR на первом листе ведёт в папку с фото (открыта по ссылке только на просмотр).
 */
private suspend fun bwPrintAndSave(ctx: Context, jobName: String, receiver: String, stamp: Long, readyQr: String) {
    val h = BWareHolder
    val app = ctx.applicationContext
    val code = h.ensureCode()
    val driveOn = DriveCfg.ready(app)
    // документ с фото на втором листе (6×8 см): один и тот же и для печати, и для PDF на Диске
    // если в предпросмотре QR не получился (не было связи), пробуем ещё раз
    val qr = readyQr.ifBlank { bwQr(app, code, h.photos.toList()) }
    val html = bwareHtml(receiver, stamp, bwPhotosHtml(app, h.photos.toList()), qr)

    Printer.print(ctx, jobName, html, key = "bw:$code")

    bwSaveDrive(app, code, html, driveOn)
}

/** PDF приёма на Диск под постоянным именем: новая версия заменяет прежнюю. */
private fun bwSaveDrive(app: Context, code: String, html: String, driveOn: Boolean) {
    if (!driveOn) {
        bwToast(app, "На Диск не сохранено: Google Диск не настроен (Профиль → Настройки)")
        return
    }
    bwBg.launch {
        try {
            val pdf = HtmlPdf.render(app, html) ?: throw RuntimeException("не удалось создать PDF")
            val name = "BWDOC-$code.pdf"
            // повторная печать того же приёма заменяет прежний файл
            try { DriveApi.delete(app, name) } catch (e: Exception) { }
            DriveApi.uploadBytes(app, name, "application/pdf", pdf)
            bwToast(app, "PDF с фото сохранён на Google Диск")
        } catch (e: Exception) {
            bwToast(app, "На Диск не сохранено: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}

/** QR приёма B-Ware создаётся всегда (независимо от переключателя в настройках печати), если есть фото. */
private suspend fun bwQr(ctx: Context, code: String, photos: List<String>): String =
    PhotoQr.html(ctx, code, photos, force = true, tag = "#$BW_QR_PREFIX$code")

/** Кнопка «Поделиться»: тот же документ (с фото и QR) PDF-файлом в мессенджер, почту и т. п. */
private suspend fun bwShare(ctx: Context, jobName: String, receiver: String, stamp: Long, readyQr: String) {
    val h = BWareHolder
    val app = ctx.applicationContext
    try {
        val code = h.ensureCode()
        val qr = readyQr.ifBlank { bwQr(app, code, h.photos.toList()) }
        val html = bwareHtml(receiver, stamp, bwPhotosHtml(app, h.photos.toList()), qr)
        val pdf = HtmlPdf.render(app, html) ?: throw RuntimeException("не удалось создать PDF")
        DocStore.recordPrinted(app, jobName, html, "bw:$code")
        bwSaveDrive(app, code, html, DriveCfg.ready(app))
        val file = withContext(Dispatchers.IO) {
            val dir = java.io.File(app.cacheDir, "export").apply { mkdirs() }
            java.io.File(dir, "${jobName.take(60)}.pdf").apply { writeBytes(pdf) }
        }
        val uri = androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.files", file)
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            clipData = android.content.ClipData.newRawUri("", uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(android.content.Intent.createChooser(send, "Поделиться документом"))
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        bwToast(app, "Не удалось поделиться: ${e.message ?: e.javaClass.simpleName}")
    }
}

/** Невысокое поле ввода без рамки: подсказка внутри, заглавные буквы для номеров. */
@Composable
fun CompactField(
    value: String,
    onChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    caps: Boolean = false
) {
    Box(
        modifier.height(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (value.isEmpty()) {
            Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium, maxLines = 1)
        }
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(
                capitalization = if (caps) KeyboardCapitalization.Characters else KeyboardCapitalization.None
            ),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** Поиск товара: лупа, надпись «Товар», «+» справа. */
@Composable
private fun BWareSearchField(query: String, onChange: (String) -> Unit, onAdd: () -> Unit, onScan: (() -> Unit)? = null, focusRequester: androidx.compose.ui.focus.FocusRequester? = null, busy: Boolean = false, showAdd: Boolean = true) {
    Row(
        Modifier.fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(start = 12.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text("Товар", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge, maxLines = 1)
            }
            BasicTextField(
                value = query,
                onValueChange = onChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onAdd() }),
                modifier = Modifier.fillMaxWidth().then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            )
        }
        // анимация ожидания прямо в поле: идёт поиск по каталогу / на сайте
        if (busy) {
            CircularProgressIndicator(Modifier.padding(horizontal = 6.dp).size(20.dp), strokeWidth = 2.5.dp, color = MaterialTheme.colorScheme.primary)
        }
        if (query.isNotEmpty()) {
            TextButton(onClick = { onChange("") }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("✕") }
        }
        if (onScan != null) {
            IconButton(onClick = onScan) { BarcodeScannerIcon(color = MaterialTheme.colorScheme.primary) }
        }
        if (showAdd) IconButton(onClick = onAdd) {
            Icon(Icons.Default.Add, contentDescription = "Добавить товар", tint = MaterialTheme.colorScheme.primary)
        }
    }
}

/**
 * Поиск по каталогу («+» добавляет как написано) и обычный список под ним — общий блок для «Приём B-Ware»
 * и «Инвентарь B-Ware». groups — варианты для окна «причины и повреждения» (удержание строки).
 */
@Composable
fun CatalogWheel(
    rows: SnapshotStateList<ItemRow>,
    groups: List<Pair<String, List<String>>>,
    modifier: Modifier = Modifier,
    errorText: String = "",
    emptyText: String = "Введите товар и нажмите «+»",
    onAdded: () -> Unit = {},
    /** true — сканер штрих-кодов в поиске, кнопки «Штрих-код» и «Фото» в свайпе влево (инвентарь) */
    scanner: Boolean = false,
    /** true — «Инвентаризация»: обычный счёт (факт и брак барабаном, количество с клавиатуры), неизвестный штрих-код — окно с названием */
    inventory: Boolean = false,
    /** true — «Сборка»: строки списка партии — база; поиск идёт и по ним (название, артикул, ШК), тот же товар не дублируется */
    listBase: Boolean = false,
    /** true — общий каталог не используется вовсе: ни поиск, ни синхронизация, ни подсказки (свой список — «Сборка») */
    isolated: Boolean = false,
    /** true (вместе с isolated) — можно считать только товары списка; чего нет в списке, добавить нельзя */
    strict: Boolean = false,
    /** растёт — курсор встаёт в поле поиска и открывается клавиатура (кнопка поиска в шапке экрана) */
    focusSearchTick: Int = 0,
    /** false — в поле поиска нет кнопки «+» */
    showAdd: Boolean = true,
    /** не null — долгое нажатие на строку вызывает это вместо «Изменить» */
    onRowLongPress: ((ItemRow) -> Unit)? = null,
    /** true — у строки видны «часть · упаковка» */
    showPart: Boolean = false,
    groupOf: ((ItemRow) -> String)? = null,
    groupHeader: (@Composable (String) -> Unit)? = null,
    rowTint: ((ItemRow) -> androidx.compose.ui.graphics.Color?)? = null,
    /** «Прием товаров»: вид строки без слов «арт.», «срок», «план» и без значка штрихкода */
    recvStyle: Boolean = false,
    /** «Прием товаров»: скрытые плановые позиции; в списке появляются только после скана (или выбора в поиске) */
    pool: SnapshotStateList<ItemRow>? = null,
    /** растёт — открывается сканер на 10 минут (кнопка «Скан» в шапке «Приема товаров»): коды идут подряд, внизу срок годности последнего товара */
    multiScanTick: Int = 0,
    /** «Приём B-Ware»: поиск с 3 букв, подсказки Google, неизвестный штрих-код — окно с названием */
    bwReceive: Boolean = false,
    onTyping: (Boolean) -> Unit = {}
) {
    val ctx = LocalContext.current
    val searchFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    LaunchedEffect(focusSearchTick) {
        if (focusSearchTick > 0) {
            try { searchFocus.requestFocus(); keyboard?.show() } catch (e: Exception) { }
        }
    }
    val db = remember { ProductDb.get(ctx) }
    val sync = remember { SyncState() }
    val scope = rememberCoroutineScope()
    var unknownCode by remember { mutableStateOf<String?>(null) }
    val unknownQueue = remember { mutableStateListOf<String>() } // коды этикеток без названия: спрашиваем по одному
    var labelScan by remember { mutableStateOf(false) }          // обычный снимок списка (Инвентаризация, «+» при пустом поиске)
    fun nextUnknown() { unknownCode = if (unknownQueue.isNotEmpty()) unknownQueue.removeAt(0) else null }
    var scanBanner by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    LaunchedEffect(scanBanner) { if (scanBanner != null) { delay(1500); scanBanner = null } }
    ScanBanner(scanBanner)
    var scanMode by remember { mutableStateOf<String?>(null) } // "add" — добавить товар по коду, "bind" — привязать код к строке
    var bindRow by remember { mutableStateOf<ItemRow?>(null) }
    // сканер на 10 минут: когда закончится, какой товар сканировали последним (его срок годности и правится внизу)
    var multiUntil by remember { mutableStateOf(0L) }
    var lastScan by remember { mutableStateOf<ItemRow?>(null) }
    var multiTickSeen by remember { mutableIntStateOf(multiScanTick) }
    LaunchedEffect(multiScanTick) {
        if (multiScanTick != multiTickSeen) {
            multiTickSeen = multiScanTick
            if (scanner) {
                multiUntil = System.currentTimeMillis() + 10L * 60L * 1000L
                lastScan = null
                scanMode = "multi"
            }
        }
    }
    var query by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf(emptyList<Product>()) }
    var addTick by remember { mutableIntStateOf(0) }
    var focusTarget by remember { mutableStateOf<ItemRow?>(null) }
    var detailsRow by remember { mutableStateOf<ItemRow?>(null) }

    LaunchedEffect(Unit) { if (!isolated) Cloud.runProducts(db, sync, false) }
    var catBusy by remember { mutableStateOf(false) }
    LaunchedEffect(query, sync.version) {
        if (isolated || query.trim().length < MIN_SEARCH_CHARS) {
            suggestions = emptyList()
            catBusy = false
        } else {
            catBusy = true
            suggestions = withContext(Dispatchers.IO) { ProductGroups.collapse(db, db.search(query, 12)).take(8) }
            catBusy = false
        }
    }

    // сайт stroeh.de по названию и артикулу; совпал артикул с каталогом — одна подсказка с одним именем
    val siteSug = rememberSiteSuggest(query, suggestions, enabled = !strict, fromThree = bwReceive)
    val google = rememberGoogleSuggest(query, enabled = bwReceive)
    val typingRef = rememberUpdatedState(onTyping)
    LaunchedEffect(query.isNotEmpty()) { typingRef.value(query.isNotEmpty()) }

    // созданный список (партия) тоже связан с сайтом stroeh.de: у строк без артикула он подтягивается по названию
    val siteTried = remember { HashSet<String>() }
    LaunchedEffect(rows.size) {
        if (!isolated || strict || !DriveCfg.ready(ctx)) return@LaunchedEffect
        for (r in rows.toList()) {
            val n = r.name.trim()
            if (r.article.isNotBlank() || n.length < MIN_SEARCH_CHARS || !SiteSearch.eligible(n) || !siteTried.add(n.lowercase())) continue
            val hits = try {
                SiteSearch.search(ctx, n)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            val h = hits.firstOrNull { it.name.trim().equals(n, true) } ?: continue
            val info = try { SiteSearch.infoOf(ctx, Suggest(null, emptyList(), h, null)) } catch (e: Exception) { null }
            val a = info?.article.orEmpty().trim()
            if (a.isNotBlank() && r.article.isBlank()) r.article = a
            delay(300)
        }
    }

    fun addRow(name: String, productId: String, fact: String = "", barcode: String = "") {
        val n = name.trim()
        if (n.isEmpty()) return
        // тот же товар под другими названиями (группа) считается тем же товаром
        val ids = HashSet<String>()
        val names = hashSetOf(n.lowercase())
        if (productId.isNotEmpty()) {
            ids.add(productId)
            try {
                db.getProduct(productId)?.let { p -> ProductGroups.membersOf(db, p).forEach { ids.add(it.id); names.add(it.name.trim().lowercase()) } }
            } catch (e: Exception) { }
        }
        val existing = rows.firstOrNull {
            (it.productId.isNotEmpty() && it.productId in ids) || it.name.trim().lowercase() in names
        }
        // Инвентаризация: тот же товар можно добавить ещё одной строкой (у партий разные сроки годности); сканер по-прежнему считает +1
        val another = inventory && !listBase && fact.isBlank() && existing != null
        if (strict && existing == null) {
            Toast.makeText(ctx, "Этого товара нет в списке партии", Toast.LENGTH_SHORT).show()
            query = ""
            return
        }
        if (existing != null && !another) {
            focusTarget = existing
            if (barcode.isNotBlank() && existing.barcode.isBlank()) existing.barcode = barcode
            if (fact.isNotBlank()) {
                // сканером: товар уже в списке — +1
                existing.fact = fmtQ(bwQty(existing.fact) + 1)
                Haptics.pulse(ctx, Haptics.TAP)
                CountAnnouncer.tap(ctx, existing)
            } else Toast.makeText(ctx, "Этот товар уже в списке", Toast.LENGTH_SHORT).show()
        } else {
            // новый товар — на самый верх списка
            val fresh = ItemRow(n, "", extra = true, productId = productId.ifEmpty { existing?.productId.orEmpty() })
            if (fact.isNotBlank()) fresh.fact = fact
            // у новой строки того же товара код и артикул те же: сканер считает в самую новую (верхнюю) строку
            fresh.barcode = barcode.ifBlank { existing?.barcode.orEmpty() }
            fresh.article = existing?.article.orEmpty()
            rows.add(0, fresh)
            focusTarget = fresh
        }
        addTick++
        query = ""
        onAdded()
    }

    // товар с сайта stroeh.de: название и артикул со страницы товара → новая строка с подставленным артикулом
    fun addFromSite(sg: Suggest) {
        scope.launch {
            val r = SiteSearch.infoOf(ctx, sg)
            val name = (r?.name ?: "").ifBlank { sg.hit?.name.orEmpty() }
            val art = r?.article.orEmpty()
            addRow(name, withContext(Dispatchers.IO) { db.findByName(name.trim())?.id } ?: "")
            if (art.isNotBlank()) rows.firstOrNull { it.name.trim().equals(name.trim(), true) }?.let { if (it.article.isBlank()) it.article = art }
            if (art.isBlank()) Toast.makeText(ctx, "Артикул на странице товара не найден", Toast.LENGTH_SHORT).show()
        }
    }

    // штрих-код (камера или внешний сканер): строка с этим кодом +1, иначе товар из каталога добавляется со счётом 1
    fun onCode(raw: String, mode: String?) {
        val code = raw.trim()
        if (code.isEmpty()) return
        val br = bindRow
        if (mode == "bind" && br != null) {
            br.barcode = code
            Haptics.pulse(ctx, Haptics.TAP)
            ScanFeedback.beep(true)
            scanBanner = "Штрих-код привязан: ${br.name.trim()}" to true
            Toast.makeText(ctx, "Штрих-код привязан: ${br.name}", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            val row = rows.firstOrNull { sameBarcode(it.barcode, code) }
                ?: (if (listBase) rows.firstOrNull { it.article.isNotBlank() && it.article.trim().equals(code, true) } else null)
                // «Прием товаров»: товар берётся из скрытого плана и впервые появляется в списке
                ?: pool?.firstOrNull { sameBarcode(it.barcode, code) || (it.article.isNotBlank() && it.article.trim().equals(code, true)) }
                    ?.also { p -> pool?.remove(p); rows.add(0, p) }
            if (row != null) {
                if (!inventory && !isolated) MissingBarcodes.result(ctx, code, true)
                row.fact = fmtQ(bwQty(row.fact) + 1)
                focusTarget = row; addTick++
                if (mode == "multi") lastScan = row
                Haptics.pulse(ctx, Haptics.TAP)
                ScanFeedback.beep(true)
                scanBanner = "${row.name.trim()} · ${row.fact}" to true
                // голосом количество называем только для внешнего сканера
                if (mode == "ext") CountAnnouncer.tap(ctx, row)
                return@launch
            }
            val p = if (isolated) null else withContext(Dispatchers.IO) { db.findByBarcode(code) }
            if (!inventory && !isolated) MissingBarcodes.result(ctx, code, p != null)
            if (p != null) {
                addRow(p.name, p.id, fact = "1", barcode = code)
                if (mode == "multi") lastScan = focusTarget
                Haptics.pulse(ctx, Haptics.TAP)
                ScanFeedback.beep(true)
                scanBanner = "Добавлено: ${p.name.trim()}" to true
            } else {
                ScanFeedback.beep(false)
                if (strict) scanBanner = "Нет в списке: $code" to false
                else if (inventory || bwReceive) {
                    if (unknownCode == null) unknownCode = code else unknownQueue.add(code)
                }
                else scanBanner = "Нет в каталоге: $code" to false
            }
        }
    }
    val onCodeRef = rememberUpdatedState<(String, String?) -> Unit> { c, m -> onCode(c, m) }
    val scanModeRef = rememberUpdatedState(scanMode)
    if (scanner) {
        DisposableEffect(Unit) {
            val h: (String) -> Unit = { c ->
                if (scanModeRef.value == null) onCodeRef.value(c, "ext")
                else if (scanModeRef.value == "multi") onCodeRef.value(c, "multi")
            }
            BtScan.handler = h
            onDispose { if (BtScan.handler === h) BtScan.handler = null }
        }
    }
    // «Инвентаризация»: у строки без артикула артикул ищется на stroeh.de по названию (артикул из базы главнее: ищем только если его нигде нет).
    // Берётся только товар сайта с таким же названием, чужой артикул не подставляется.
    if (inventory && !isolated) {
        val artTried = remember { HashSet<String>() }
        val names = rows.map { it.name.trim() }
        LaunchedEffect(names) {
            val app = ctx.applicationContext
            if (!DriveCfg.ready(app)) return@LaunchedEffect
            fun nk(t: String) = t.lowercase().filter { it.isLetterOrDigit() }
            for (row in rows.toList()) {
                val n = row.name.trim()
                val k = nk(n)
                if (n.length < 4 || k in artTried || row.article.isNotBlank()) continue
                val known = withContext(Dispatchers.IO) { ArticleLookup.find(row).isNotBlank() }
                if (known) { artTried.add(k); continue }
                var art = ""
                var done = true
                try {
                    for (h in SiteSearch.search(app, n).take(3)) {
                        val info = SiteSearch.infoOf(app, Suggest(null, emptyList(), h, null))
                        if (nk(h.name) == k || nk(info?.name.orEmpty()) == k) { art = info?.article.orEmpty().trim(); break }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    done = false // нет сети — попробуем в следующий раз
                }
                if (done) artTried.add(k)
                if (art.isBlank()) continue
                withContext(Dispatchers.IO) {
                    try {
                        val p = (if (row.productId.isNotEmpty()) db.getProduct(row.productId) else null) ?: db.findByName(n)
                        if (p != null && p.webArticle.isBlank()) Cloud.saveProduct(db, p.copy(webArticle = art), log = false)
                    } catch (e: Exception) { }
                }
                rows.toList().filter { it.name.trim().equals(n, true) && it.article.isBlank() }.forEach { it.article = art }
            }
        }
    }
    // тот же новый код, отсканированный ещё раз, пока было открыто окно названия: сразу +1
    LaunchedEffect(unknownCode) {
        val c = unknownCode
        if (bwReceive && c != null && rows.any { sameBarcode(it.barcode, c) }) { onCode(c, "ext"); nextUnknown() }
    }
    unknownCode?.let { code ->
        var nm by remember(code) { mutableStateOf("") }
        var pid by remember(code) { mutableStateOf("") }          // товар каталога, выбранный в подсказках
        var siteArt by remember(code) { mutableStateOf("") }      // артикул со страницы товара сайта, если выбран товар сайта
        var picked by remember(code) { mutableStateOf(false) }    // подсказка выбрана: список закрыт до следующего набора
        var dbHits by remember(code) { mutableStateOf(emptyList<Product>()) }
        LaunchedEffect(nm, picked) {
            dbHits = if (picked || nm.trim().length < MIN_SEARCH_CHARS) emptyList()
            else withContext(Dispatchers.IO) { ProductGroups.collapse(db, db.search(nm, 12)).take(8) }
        }
        val nameSug = rememberSiteSuggest(nm, dbHits, enabled = !picked && !strict)
        // порядок: сначала база с артикулом, затем сайт stroeh.de, затем база без артикула
        val sugItems = if (picked) emptyList() else nameSug.items
        val ordered = sugItems.filter { it.product != null && it.article.isNotBlank() } +
            sugItems.filter { it.product == null } +
            sugItems.filter { it.product != null && it.article.isBlank() }
        fun pickSug(sg: Suggest) {
            picked = true
            val p = sg.product
            if (p != null) {
                nm = p.name; pid = p.id; siteArt = ""
                scope.launch(Dispatchers.IO) { SiteSearch.bind(ctx, sg) }
            } else scope.launch {
                val info = SiteSearch.infoOf(ctx, sg)
                val n = (info?.name ?: "").ifBlank { sg.hit?.name.orEmpty() }.trim()
                if (n.isNotBlank()) nm = n
                siteArt = info?.article.orEmpty().trim()
                pid = withContext(Dispatchers.IO) { db.findByName(n)?.id } ?: ""
            }
        }
        AlertDialog(
            onDismissRequest = { nextUnknown() },
            title = { Text("Товара нет в базе") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Штрих-код $code. Наберите название — вес и упаковку пишите прямо в названии.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = nm, onValueChange = { nm = germanKeys(it); picked = false; pid = ""; siteArt = "" },
                        label = { Text("Название товара") }, singleLine = false, modifier = Modifier.fillMaxWidth()
                    )
                    if (ordered.isNotEmpty() || nameSug.busy) {
                        // список подсказок: свой цвет и рамка, чтобы отличался от окна, в котором стоит
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            border = BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                        ) {
                            Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                                ordered.forEachIndexed { i, sg ->
                                    SuggestRow(sg, zebra = i % 2 == 1, onClick = { pickSug(sg) })
                                    if (i < ordered.lastIndex) HorizontalDivider()
                                }
                                SiteBusyLine(nameSug.busy)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(enabled = nm.isNotBlank(), onClick = {
                    val n = nm.trim()
                    addRow(n, pid, fact = "1", barcode = code)
                    if (siteArt.isNotBlank()) rows.toList().filter { it.name.trim().equals(n, true) && it.article.isBlank() }.forEach { it.article = siteArt }
                    nextUnknown()
                }) { Text("Добавить") }
            },
            dismissButton = { TextButton(onClick = { nextUnknown() }) { Text("Отмена") } }
        )
    }

    // список с камеры (этикетки, монитор, бумага): каждая позиция — отдельная строка наверх списка, количество пишут потом.
    // Одинаковые товары не склеиваются: у них могут быть разные даты (срок годности).
    fun addScanned(list: List<ScannedLabel>) {
        if (list.isEmpty()) return
        scope.launch {
            var added = 0
            val noName = ArrayList<String>()
            var last: ItemRow? = null
            for (l in list.asReversed()) {
                val prod = withContext(Dispatchers.IO) {
                    try {
                        if (isolated) return@withContext null
                        (if (l.barcode.isNotBlank()) db.findByBarcode(l.barcode) else null)
                            ?: (if (l.article.isNotBlank()) db.findByArticle(l.article) else null)
                    } catch (e: Exception) { null }
                }
                val name = (prod?.name?.takeIf { it.isNotBlank() } ?: l.name).trim()
                if (name.isEmpty()) {
                    if (l.barcode.isNotBlank()) noName.add(l.barcode)
                    continue
                }
                val row = ItemRow(name, "", extra = true, productId = prod?.id.orEmpty())
                row.barcode = l.barcode
                row.article = l.article.ifBlank { prod?.article.orEmpty() }
                // список камеры идёт от новых к старым; идём с конца, чтобы самая новая строка оказалась сверху
                rows.add(0, row)
                last = row
                added++
            }
            if (last != null) focusTarget = last
            if (added > 0) { addTick++; query = ""; onAdded() }
            Toast.makeText(
                ctx,
                "Добавлено строк: $added" + (if (noName.isNotEmpty()) ", без названия: ${noName.size}" else ""),
                Toast.LENGTH_LONG
            ).show()
            if (noName.isNotEmpty()) { unknownQueue.addAll(noName); if (unknownCode == null) nextUnknown() }
        }
    }
    if (labelScan) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { labelScan = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)
        ) {
            Surface(Modifier.fillMaxSize()) {
                ListPhotoScreen(
                    onDone = { list -> labelScan = false; addScanned(list) },
                    onCancel = { labelScan = false }
                )
            }
        }
    }
    if (scanMode == "multi") {
        var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
        var expRow by remember { mutableStateOf<ItemRow?>(null) }
        LaunchedEffect(Unit) {
            while (true) {
                delay(1000)
                nowMs = System.currentTimeMillis()
                if (nowMs >= multiUntil) {
                    scanMode = null
                    Toast.makeText(ctx, "Сканер закрыт: прошло 10 минут", Toast.LENGTH_LONG).show()
                    break
                }
            }
        }
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { scanMode = null },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)
        ) {
            Surface(Modifier.fillMaxSize()) {
                // экран не гаснет, пока идёт сканирование
                val hostView = androidx.compose.ui.platform.LocalView.current
                DisposableEffect(Unit) {
                    val old = hostView.keepScreenOn
                    hostView.keepScreenOn = true
                    onDispose { hostView.keepScreenOn = old }
                }
                val left = ((multiUntil - nowMs) / 1000L).coerceAtLeast(0L)
                val last = lastScan
                val miss = scanBanner?.takeIf { !it.second }?.first
                ScannerScreen(
                    prefs = remember { Prefs(ctx) },
                    continuous = true,
                    status = "Скан · осталось " + (left / 60L) + ":" + (left % 60L).toString().padStart(2, '0') +
                        (if (last != null) "\n" + last.name.trim() + " · " + last.fact else "") +
                        (if (miss != null) "\n" + miss else ""),
                    onResult = { raw -> onCodeRef.value(raw, "multi") },
                    onClose = { scanMode = null },
                    // внизу всегда срок годности товара, который сканировали последним; правка меняет только его
                    bottomContent = {
                        androidx.compose.material3.Surface(Modifier.fillMaxWidth(), color = androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.78f)) {
                            androidx.compose.foundation.layout.Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                                    Text(
                                        if (last != null) last.name.trim() else "Отсканируйте товар",
                                        color = androidx.compose.ui.graphics.Color.White,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "Срок годности: " + (if (last == null) "—" else last.expiry.ifBlank { "не указан" }),
                                        color = androidx.compose.ui.graphics.Color.White,
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                }
                                androidx.compose.material3.Button(enabled = last != null, onClick = { expRow = last }) { Text("Изменить") }
                            }
                        }
                    }
                )
                expRow?.let { row ->
                    ExpiryPickerDialog(
                        initial = row.expiry,
                        onPick = { row.expiry = it; expRow = null },
                        onDismiss = { expRow = null }
                    )
                }
            }
        }
    }
    scanMode?.takeIf { it != "multi" }?.let { mode ->
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { scanMode = null },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)
        ) {
            Surface(Modifier.fillMaxSize()) {
                ScannerScreen(
                    prefs = remember { Prefs(ctx) },
                    continuous = false,
                    status = "",
                    onResult = { raw -> scanMode = null; onCodeRef.value(raw, mode) },
                    onClose = { scanMode = null }
                )
            }
        }
    }

    Column(modifier) {
        BWareSearchField(
            query = query,
            busy = !isolated && query.trim().length >= MIN_SEARCH_CHARS && (catBusy || siteSug.busy || sync.busy),
            onChange = { query = germanKeys(it) },
            onAdd = {
                val typed = query.trim()
                if (typed.isEmpty() && inventory && !strict) {
                    // «Инвентаризация»: «+» при пустом поиске открывает камеру для этикеток
                    labelScan = true
                } else {
                    val pid = suggestions.firstOrNull { it.name.trim().equals(typed, true) }?.id.orEmpty()
                    addRow(typed, pid)
                }
            },
            onScan = if (scanner) ({ scanMode = "add" }) else null,
            focusRequester = searchFocus,
            showAdd = showAdd
        )
        if (errorText.isNotBlank()) {
            Text(errorText, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp))
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)) {
            CountWheelList(
                rows = rows,
                editable = true,
                modifier = Modifier.fillMaxSize(),
                addTick = addTick,
                emptyText = emptyText,
                showSearch = false,
                bware = !inventory,
                catalogSync = !inventory,
                plain = true,
                extraLabel = if (inventory) "" else "нет в плане",
                focusTarget = focusTarget,
                onDetails = { r -> detailsRow = r },
                onLongPress = onRowLongPress,
                showPart = showPart,
                groupOf = groupOf, groupHeader = groupHeader, rowTint = rowTint,
                onScanBind = if (scanner) ({ r -> bindRow = r; scanMode = "bind" }) else null,
                photoButton = scanner,
                // «Инвентаризация»: в строке нет кнопок «Фото» и «Брак»
                rowPhoto = !inventory,
                rowDefect = !inventory,
                expiryHint = inventory && !listBase,
                recvStyle = recvStyle
            )
            val typed = query.trim()
            // «Сборка»: сначала товары из самого списка партии (работает без интернета)
            val listHits = if (listBase && typed.length >= MIN_SEARCH_CHARS) (rows.toList() + (pool?.toList() ?: emptyList())).filter { r ->
                r.name.contains(typed, true) || (r.article.isNotBlank() && r.article.contains(typed, true)) ||
                    (r.barcode.isNotBlank() && r.barcode.contains(typed))
            }.take(8) else emptyList()
            if (typed.length >= MIN_SEARCH_CHARS) {
                // окно подсказок: свой цвет и рамка, чтобы оно отличалось от списка товаров под ним
                Card(
                    Modifier.fillMaxWidth().heightIn(max = 300.dp).align(Alignment.TopCenter),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 16.dp),
                    border = BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary)
                ) {
                    val siteItems = SearchCfg.filterSuggest(siteSug.items)
                    if (siteItems.isEmpty() && listHits.isEmpty() && google.isEmpty() && siteSug.busy) {
                        SiteBusyLine(true)
                    } else if (siteItems.isEmpty() && listHits.isEmpty() && google.isEmpty()) {
                        Text(
                            if (sync.busy) "Загрузка каталога…" else if (strict) "Нет в списке партии." else if (isolated) "Нет в списке — нажмите «+», чтобы добавить как написано." else "Нет в каталоге — нажмите «+», чтобы добавить как написано.",
                            Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium
                        )
                    } else {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            listHits.forEachIndexed { zi, r ->
                                Column(
                                    Modifier.fillMaxWidth().background(if (zi % 2 == 1) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else androidx.compose.ui.graphics.Color.Transparent).clickable {
                                        if (pool != null && pool.remove(r)) rows.add(0, r)
                                        r.fact = fmtQ(bwQty(r.fact) + 1)
                                        focusTarget = r; addTick++; query = ""
                                        Haptics.pulse(ctx, Haptics.TAP)
                                        ScanFeedback.beep(true)
                                    }.padding(horizontal = 14.dp, vertical = 10.dp)
                                ) {
                                    Text(r.name, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    val sub = if (recvStyle) listOf(r.article.trim(), r.barcode.trim()).filter { it.isNotEmpty() }.joinToString(" - ") else listOf(
                                        "из списка", if (showPart) "${r.part} · ${r.pack}" else "", if (r.article.isNotBlank()) "арт. ${r.article}" else "",
                                        if (r.barcode.isNotBlank()) "ШК ${r.barcode}" else ""
                                    ).filter { it.isNotEmpty() }.joinToString(" · ")
                                    Text(sub, style = MaterialTheme.typography.bodySmall)
                                }
                                HorizontalDivider()
                            }
                            siteItems.forEachIndexed { i, sg ->
                                SuggestRow(sg, zebra = (listHits.size + i) % 2 == 1, onClick = {
                                    val p = sg.product
                                    if (p != null) {
                                        scope.launch(Dispatchers.IO) { SiteSearch.bind(ctx, sg) }
                                        addRow(p.name, p.id)
                                    } else addFromSite(sg)
                                })
                                if (i < siteItems.lastIndex) HorizontalDivider()
                            }
                            SiteBusyLine(siteSug.busy)
                            google.forEach { g ->
                                HorizontalDivider()
                                Text("Google · $g", Modifier.fillMaxWidth().clickable {
                                    scope.launch { addRow(g, withContext(Dispatchers.IO) { db.findByName(g)?.id } ?: "") }
                                }.padding(horizontal = 14.dp, vertical = 12.dp), maxLines = 2)
                            }
                        }
                    }
                }
            }
        }
    }

    detailsRow?.let { r -> BWareItemDialog(r, groups) { detailsRow = null } }
}

/** Предпросмотр HTML-документа (как лист бумаги, можно увеличивать щипком). */
@Composable
fun HtmlPreview(html: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        color = androidx.compose.ui.graphics.Color.White
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { c ->
                WebView(c).apply {
                    setBackgroundColor(android.graphics.Color.WHITE)
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.setSupportZoom(true)
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                }
            },
            update = { v ->
                if (v.tag != html) {
                    v.tag = html
                    v.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
                }
            }
        )
    }
}

/** Причины и повреждения одной позиции (удержание строки). Попадает в документ. */
@Composable
private fun BWareItemDialog(row: ItemRow, groups: List<Pair<String, List<String>>>, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(row.name.ifBlank { "Товар" }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                groups.forEach { (title, opts) ->
                    Text(title, style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
                    opts.forEach { o ->
                        val on = o in row.reasons
                        Row(
                            Modifier.fillMaxWidth().clickable { if (on) row.reasons.remove(o) else row.reasons.add(o) },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = on, onCheckedChange = { if (it) row.reasons.add(o) else row.reasons.remove(o) })
                            Text(o, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    row.note, { row.note = it },
                    label = { Text("Примечание") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = { Button(onClick = onClose) { Text("Готово") } },
        dismissButton = {
            TextButton(onClick = { row.reasons.clear(); row.note = "" }) { Text("Сбросить") }
        }
    )
}

/** Верхняя строка окна: заголовок, «Очистить», «Далее». */
@Composable
internal fun BWareHeader(title: String, canClear: Boolean, canNext: Boolean, onClear: () -> Unit, onNext: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 1)
        if (canClear) TextButton(onClick = onClear, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Очистить") }
        Button(
            onClick = onNext,
            enabled = canNext,
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
            modifier = Modifier.height(36.dp)
        ) { Text("Далее") }
    }
}

@Composable
fun BWareReceiveScreen(receiver: String, fromList: Boolean = true, onBack: () -> Unit) {
    val h = BWareHolder
    if (fromList && !h.editing) {
        BWareListScreen(onBack)
        return
    }
    fun leave() {
        BWareList.saveCurrent()
        if (fromList) {
            h.editing = false
        } else {
            onBack()
        }
    }
    var typing by remember { mutableStateOf(false) }
    val app = LocalContext.current.applicationContext
    LaunchedEffect(Unit) { BWareList.load(app) }
    // список приёмов обновляется вместе с изменениями в открытом приёме
    LaunchedEffect(Unit) {
        snapshotFlow { BWareDraft.snapshot("recv") }.collectLatest { delay(700); BWareList.saveCurrent() }
    }
    BackHandler { if (h.step == 1) h.step = 0 else leave() }
    MissingBarcodesRef({ "" }, { h.order })
    BWareDraftEffect("recv")   // состояние сохраняется на телефоне и в облаке: не пропадёт ни при выходе, ни при переустановке
    if (h.step == 1) {
        BWarePreview(receiver) { leave() }
        return
    }

    var clearOpen by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        BWareHeader(
            title = "Данные приёма",
            canClear = h.rows.isNotEmpty() || h.sender.isNotBlank() || h.order.isNotBlank() ||
                h.truck.isNotBlank() || h.trailer.isNotBlank() || h.photos.isNotEmpty(),
            canNext = h.rows.isNotEmpty(),
            onClear = { clearOpen = true },
            onNext = {
                val bad = h.rows.firstOrNull { bwQty(it.fact) <= 0.0 }
                if (bad != null) error = "Укажите количество: ${bad.name.trim()}"
                else { error = ""; h.ensureCode(); h.step = 1 }
            }
        )
        Spacer(Modifier.height(4.dp))
        // пока набирают товар, поля скрыты: больше места для подсказок и списка
        if (!typing) {
            CompactField(h.sender, { h.sender = it }, "Отправитель", Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp))
            CompactField(h.order, { h.order = it }, "Номер заказа", Modifier.fillMaxWidth(), caps = true)
            Spacer(Modifier.height(4.dp))
            // номера — свободный ввод: сохраняются ровно так, как набраны
            CompactField(h.truck, { h.truck = it }, "Номер машины", Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp))
            CompactField(h.trailer, { h.trailer = it }, "Номер прицепа", Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp))
            BWarePhotoButton()
            Row(
                Modifier.fillMaxWidth().height(44.dp).clickable { h.driverSigned = !h.driverSigned },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(checked = h.driverSigned, onCheckedChange = { h.driverSigned = it })
                Text("Водитель расписался на накладной", maxLines = 1)
            }
            Spacer(Modifier.height(2.dp))
        }
        CatalogWheel(
            rows = h.rows,
            groups = BWareDetails.groups,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            errorText = error,
            emptyText = "Сканируйте товар или наберите название",
            onAdded = { error = "" },
            scanner = true,
            bwReceive = true,
            onTyping = { typing = it }
        )
    }

    if (clearOpen) {
        AlertDialog(
            onDismissRequest = { clearOpen = false },
            title = { Text("Очистить приём?") },
            text = { Text("Список товаров, отправитель, заказ, номера машины и фото будут убраны из окна. Уже сохранённые фото останутся доступны по QR-коду напечатанного документа.") },
            confirmButton = { Button(onClick = { val id = h.id; val t = h.created; h.clear(); h.id = id; h.created = t; BWareList.saveCurrent(); clearOpen = false; error = "" }) { Text("Очистить") } },
            dismissButton = { TextButton(onClick = { clearOpen = false }) { Text("Отмена") } }
        )
    }
}

/** Окно «Далее»: предпросмотр документа и печать. */
@Composable
private fun BWarePreview(receiver: String, onDone: () -> Unit) {
    val h = BWareHolder
    val ctx = LocalContext.current
    val stamp = remember { System.currentTimeMillis() }
    val photoNames = h.photos.toList()
    // null — ещё готовится: фото уходят на Google Диск, строится QR
    val ready by produceState<Pair<String, String>?>(null, photoNames) {
        value = null
        val app = ctx.applicationContext
        value = bwPhotosHtml(app, photoNames) to bwQr(app, h.ensureCode(), photoNames)
    }
    val html = bwareHtml(receiver, stamp, ready?.first.orEmpty(), ready?.second.orEmpty())
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { h.step = 0 }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("← Назад") }
            Text("Документ", style = MaterialTheme.typography.titleLarge)
        }
        HtmlPreview(html, Modifier.weight(1f).fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        fun jobName() = "BWare_" + (h.order.ifBlank { h.sender }.ifBlank { "приём" })
            .replace(Regex("[^\\p{L}\\p{N}_-]+"), "_")
        fun run(action: suspend (String) -> Unit) {
            busy = true
            scope.launch {
                try {
                    action(jobName())
                } finally {
                    busy = false
                }
            }
        }
        val enabled = !busy && ready != null
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = enabled,
                onClick = { run { bwPrintAndSave(ctx, it, receiver, stamp, ready?.second.orEmpty()) } },
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) { Text(if (busy || ready == null) "Подготовка…" else "🖨 Печать и сохранить") }
            OutlinedButton(
                enabled = enabled,
                onClick = { run { bwShare(ctx, it, receiver, stamp, ready?.second.orEmpty()) } },
                contentPadding = PaddingValues(horizontal = 12.dp)
            ) { Text("Поделиться") }
        }
        TextButton(onClick = { h.step = 0; onDone() }, modifier = Modifier.fillMaxWidth()) {
            Text("Готово — в список")
        }
    }
}
