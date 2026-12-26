package ru.storage.app

import android.content.Context
import android.content.Intent
import android.widget.Toast
import android.app.Activity
import android.speech.RecognizerIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * «Проблемные товары»: товары, которые приёмщик не может внести в систему (не заказаны, испорчены, лишнее количество, просрочены).
 *
 * Главное окно: сверху «Добавить», под ней список сессий. Каждое нажатие «Добавить» открывает НОВУЮ пустую сессию;
 * после выхода из окна непустая сессия автоматически остаётся в списке под кнопкой (хранится на телефоне).
 * В PDF порядок такой: сам документ → скан документа (накладная) → фото товаров.
 * Окно сессии: сверху «Поисковик» (штрихкод или артикул, сканер внутри), в середине список со свайпом как в инвентаризации
 * (срок годности, количество, фото), внизу «Далее» — PDF на немецком с QR-кодом на фото и меню «Поделиться».
 * Найденный на сайте товар сначала показывается в подсказках и попадает в список только после нажатия.
 * Список хранится на телефоне.
 *
 * «Фото док.» (свайп по строке): камера не открывается. Если документ уже отсканирован кнопкой «Скан документа» вверху, открывается
 * редактор метки (PdfMarkEditor): телефон сам находит строку товара на страницах скана и ставит красную метку; нажатием на нужную
 * строку (или «Выше»/«Ниже») метку можно переставить. Метка хранится в ItemRow.docPhoto ("mark:стр:x:y:w:h"), а в итоговом PDF
 * рисуется прямо на страницах скана — скан один, и на нём стоят все метки. Нет скана — предлагается сначала отсканировать.
 */

/** Причины проблемы (по-русски для экрана; для документа переводятся на немецкий). Первая в списке — «не могу внести в систему». */
object ProblemReasons {
    const val CANT_ENTER = "Не могу внести товар в систему WMS COGLAS"
    const val DAMAGED = "Привезли испорченный товар"
    const val MORE = "Привезли товар в большем количестве"
    const val WRONG = "Привезли не тот товар"
    const val BARCODE = "Проблема со штрихкодом (новый штрихкод)"
    val all = listOf(CANT_ENTER, DAMAGED, MORE, WRONG, BARCODE)

    fun german(r: String): String = when (r) {
        CANT_ENTER -> "Die Ware kann nicht im WMS COGLAS erfasst werden"
        DAMAGED -> "Beschädigte Ware geliefert"
        MORE -> "Ware in größerer Menge geliefert (Mehrmenge)"
        WRONG -> "Falsche Ware geliefert"
        BARCODE -> "Barcode-Problem: Der Absender hat die Ware mit einem neuen Barcode geliefert"
        else -> CustomReasons.deOf(r) ?: r
    }

    fun sorted(list: List<String>): List<String> = list.sortedBy { all.indexOf(it).let { i -> if (i < 0) 99 else i } }
}


/**
 * Свои причины: работник пишет по-русски, ИИ исправляет ошибки и переводит на немецкий; пара «русский — немецкий» хранится на телефоне
 * и предлагается в следующих приёмах (отмечается галочкой, как готовые причины). В PDF идёт немецкий.
 */
object CustomReasons {
    class Item(val ru: String, val de: String)
    val items = mutableStateListOf<Item>()
    private var loaded = false

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("problem_reasons", Context.MODE_PRIVATE)

    @Synchronized
    fun load(c: Context) {
        if (loaded) return
        loaded = true
        try {
            val a = JSONArray(sp(c).getString("list", "[]") ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                if (o.optString("ru").isNotBlank()) items.add(Item(o.getString("ru"), o.optString("de")))
            }
        } catch (e: Exception) { }
    }

    private fun save(c: Context) {
        val a = JSONArray()
        items.toList().forEach { a.put(JSONObject().put("ru", it.ru).put("de", it.de)) }
        sp(c).edit().putString("list", a.toString()).apply()
    }

    fun deOf(ru: String): String? = items.firstOrNull { it.ru == ru }?.de?.takeIf { it.isNotBlank() }

    /** Добавляет (или обновляет перевод у такой же причины) и сохраняет. */
    fun add(c: Context, ru: String, de: String): Item {
        val ex = items.indexOfFirst { it.ru.equals(ru, ignoreCase = true) }
        val it = Item(ru, de)
        if (ex >= 0) items[ex] = it else items.add(it)
        save(c)
        return it
    }

    fun remove(c: Context, ru: String) {
        items.removeAll { it.ru == ru }
        save(c)
    }
}

/** Причина по-русски → исправленный русский текст и немецкий перевод (ИИ). Не в главном потоке. */
object ReasonAi {
    class Result(val ru: String, val de: String)

    private fun prompt(text: String) =
        "A warehouse worker wrote a short reason in Russian why delivered goods are a problem. " +
            "1) Correct spelling, typos and punctuation of the Russian text; keep the meaning and wording, do not add facts. " +
            "2) Translate the corrected text into clear, polite, business German for a note to the office; keep numbers, product names and codes unchanged.\n" +
            "Answer with JSON only (no markdown): {\"ru\":\"...\",\"de\":\"...\"}\nText: " + text

    fun fix(ctx: Context, text: String): Result {
        val t = text.trim()
        val answer = Ai.task(ctx, "reason_de", JSONObject().put("text", t), null) { prompt(t) }
        val s = answer.indexOf('{')
        val e = answer.lastIndexOf('}')
        if (s < 0 || e <= s) throw RuntimeException("ИИ вернул ответ без JSON")
        val o = JSONObject(answer.substring(s, e + 1))
        val ru = o.optString("ru").trim().ifBlank { t }
        val de = o.optString("de").trim()
        if (de.isEmpty()) throw RuntimeException("ИИ не вернул перевод")
        return Result(ru, de)
    }
}

/** Одна сессия «Проблемных товаров»: свои товары, отправитель, номер заказа и скан документа. Создаётся кнопкой «Добавить». */
class PSession(val id: String, val created: Long) {
    var sender by mutableStateOf("")
    var order by mutableStateOf("")
    /** Имя файла скана документа (PDF) в filesDir/problem_scans; "" — скана нет. */
    var scan by mutableStateOf("")
    val rows = mutableStateListOf<ItemRow>()
    /** Фото документа (кнопка «Фото»): имена файлов в Media; в PDF идут после списка, перед распознанной накладной. */
    val docPhotos = mutableStateListOf<String>()

    fun isEmpty() = rows.isEmpty() && scan.isBlank() && sender.isBlank() && order.isBlank() && docPhotos.isEmpty()
}

private object ProblemStore {
    private const val FILE = "problem_goods"
    private const val KEY_SESSIONS = "sessions"

    private fun dir(c: Context) = File(c.filesDir, "problem_scans").apply { mkdirs() }

    fun scanFile(c: Context, name: String): File? =
        if (name.isBlank()) null else File(dir(c), name).takeIf { it.exists() && it.length() > 0 }

    fun deleteScan(c: Context, name: String) {
        if (name.isNotBlank()) try { File(dir(c), name).delete() } catch (e: Exception) { }
    }

    /** Скан (PDF) → копия в память приложения (предварительно выравнивается). Вызывать не в главном потоке. Возвращает имя файла. */
    fun saveScan(c: Context, sessionId: String, uri: android.net.Uri): String? = try {
        val src = try { ScanFix.fix(c, uri) } catch (e: Exception) { uri }
        val name = "scan_${sessionId}_${System.nanoTime()}.pdf"
        val input = c.contentResolver.openInputStream(src)
        if (input == null) null else {
            input.use { i -> File(dir(c), name).outputStream().use { o -> i.copyTo(o) } }
            name
        }
    } catch (e: Exception) {
        null
    }

    private fun rowFrom(o: JSONObject): ItemRow =
        ItemRow(o.optString("name"), "").also { r ->
            r.article = o.optString("article")
            r.barcode = o.optString("gtin")
            r.fact = o.optString("qty").ifBlank { "1" }
            r.expiry = o.optString("expiry")
            r.photo = o.optString("photo")
            r.docPhoto = o.optString("docphoto")
            r.newBarcode = o.optString("newcode")
            val ra = o.optJSONArray("reasons")
            if (ra != null) for (k in 0 until ra.length()) r.reasons.add(ra.getString(k))
        }

    private fun rowTo(it: ItemRow): JSONObject =
        JSONObject().put("name", it.name).put("article", it.article).put("gtin", it.barcode)
            .put("qty", it.fact).put("expiry", it.expiry).put("photo", it.photo).put("docphoto", it.docPhoto)
            .put("newcode", it.newBarcode).put("reasons", JSONArray(it.reasons.toList()))

    private fun rowsFrom(arr: JSONArray?): List<ItemRow> =
        if (arr == null) emptyList() else (0 until arr.length()).map { rowFrom(arr.getJSONObject(it)) }

    fun load(c: Context): List<PSession> = try {
        val sp = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val raw = sp.getString(KEY_SESSIONS, null)
        if (raw != null) {
            val arr = JSONArray(raw)
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                PSession(o.optString("id").ifBlank { System.nanoTime().toString() }, o.optLong("created", System.currentTimeMillis())).also { s ->
                    s.sender = o.optString("sender")
                    s.order = o.optString("order")
                    s.scan = o.optString("scan")
                    o.optJSONArray("docPhotos")?.let { a -> for (k in 0 until a.length()) s.docPhotos.add(a.getString(k)) }
                    s.rows.addAll(rowsFrom(o.optJSONArray("items")))
                }
            }
        } else {
            // старая версия: один общий список → он становится первой сессией
            val old = rowsFrom(JSONArray(sp.getString("items", "[]") ?: "[]"))
            if (old.isEmpty()) emptyList() else listOf(
                PSession(System.currentTimeMillis().toString(), System.currentTimeMillis()).also { s ->
                    s.sender = sp.getString("sender", "") ?: ""
                    s.order = sp.getString("order", "") ?: ""
                    s.rows.addAll(old)
                }
            )
        }
    } catch (e: Exception) {
        emptyList()
    }

    /** Пустые сессии (открыли «Добавить» и ничего не сделали) не сохраняются. */
    fun save(c: Context, list: List<PSession>) {
        val arr = JSONArray()
        list.filter { !it.isEmpty() }.forEach { s ->
            arr.put(
                JSONObject().put("id", s.id).put("created", s.created).put("sender", s.sender).put("order", s.order)
                    .put("scan", s.scan).put("docPhotos", JSONArray(s.docPhotos.toList()))
                    .put("items", JSONArray(s.rows.map { rowTo(it) }))
            )
        }
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY_SESSIONS, arr.toString()).apply()
    }
}

private fun rowInfo(r: ItemRow): String {
    val parts = ArrayList<String>()
    parts.add(if (r.article.isNotEmpty()) "арт. ${r.article}" else "арт. не указан")
    parts.add(if (r.barcode.isNotEmpty()) "GTIN ${r.barcode}" else "GTIN не указан")
    return parts.joinToString(" · ")
}

private fun rowExtra(r: ItemRow): String {
    val parts = ArrayList<String>()
    parts.add("кол-во: " + r.fact.ifBlank { "1" })
    if (r.expiry.isNotBlank()) parts.add("срок: " + r.expiry)
    if (r.photo.isNotBlank()) parts.add("фото ✓")
    return parts.joinToString(" · ")
}

private fun rowReasons(r: ItemRow): String {
    val parts = ArrayList<String>()
    ProblemReasons.sorted(r.reasons.toList()).forEach {
        parts.add(it + if (it == ProblemReasons.BARCODE && r.newBarcode.isNotBlank()) ": новый ${r.newBarcode}" else "")
    }
    return parts.joinToString("\n")
}

@Composable
fun ProblemGoodsScreen(prefs: Prefs, onBack: () -> Unit) {
    val ctx = LocalContext.current

    // пока окно открыто, страница сайта (через неё идёт поиск) не должна «засыпать»
    DisposableEffect(Unit) {
        ctx.pgActivity()?.let { CoglasWeb.hold(it) }
        onDispose { CoglasWeb.release() }
    }

    val sessions = remember { ProblemStore.load(ctx).toMutableStateList() }
    LaunchedEffect(Unit) {
        snapshotFlow {
            sessions.map { s ->
                listOf(
                    s.id, s.sender, s.order, s.scan, s.docPhotos.joinToString("|"),
                    s.rows.map { listOf(it.name, it.article, it.barcode, it.fact, it.expiry, it.photo, it.docPhoto, it.newBarcode, it.reasons.joinToString("|")) }
                )
            }
        }.collect { ProblemStore.save(ctx, sessions.toList()) }
    }

    var curId by rememberSaveable { mutableStateOf("") }       // открытая сессия ("" — главное окно)
    var deleteTarget by remember { mutableStateOf<PSession?>(null) }
    val cur = sessions.firstOrNull { it.id == curId }

    /** Выход из окна сессии: пустая сессия не остаётся в списке, непустая уже сохранена и видна под кнопкой «Добавить». */
    fun closeSession() {
        val c = sessions.firstOrNull { it.id == curId }
        curId = ""
        if (c != null && c.isEmpty()) sessions.remove(c)
    }

    if (cur != null) {
        ProblemSessionScreen(prefs, cur, onClose = { closeSession() })
        return
    }

    BackHandler { onBack() }

    // ---------- главное окно: «Добавить» и под ней список сессий ----------
    val fmt = remember { SimpleDateFormat("dd.MM.yyyy, HH:mm", Locale.GERMANY) }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        TextButton(onClick = onBack) { Text("‹ Назад") }
        Text("Товары с проблемами", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = {
                // каждое нажатие — новая пустая сессия
                val now = System.currentTimeMillis()
                val s = PSession(now.toString(), now)
                sessions.add(s)
                curId = s.id
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
        ) { Text("Добавить", style = MaterialTheme.typography.titleMedium) }
        Spacer(Modifier.height(8.dp))
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            if (sessions.isEmpty()) {
                Text(
                    "Список пуст. Нажмите «Добавить», чтобы начать новую сессию.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                // новые сессии сверху, старые уходят вниз; номер — по порядку создания
                val ordered = sessions.sortedByDescending { it.created }
                ordered.forEachIndexed { idx, s ->
                    val head = listOf(
                        if (s.sender.isNotBlank()) s.sender else "",
                        if (s.order.isNotBlank()) s.order else ""
                    ).filter { it.isNotEmpty() }.joinToString(" · ")
                    val photos = s.rows.count { it.photo.isNotBlank() }
                    Row(
                        Modifier.fillMaxWidth().clickable { curId = s.id }.padding(vertical = 8.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Сессия ${ordered.size - idx} · ${fmt.format(Date(s.created))}", fontWeight = FontWeight.Medium)
                            if (head.isNotEmpty()) Text(head, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                "товаров: ${s.rows.size}" + (if (photos > 0) " · фото: $photos" else "") + (if (s.scan.isNotBlank()) " · скан документа ✓" else "") + (if (s.docPhotos.isNotEmpty()) " · фото документа: ${s.docPhotos.size}" else ""),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val names = s.rows.take(3).joinToString(", ") { it.name.ifEmpty { it.article } }
                            if (names.isNotEmpty()) Text(
                                names + if (s.rows.size > 3) "…" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2, overflow = TextOverflow.Ellipsis
                            )
                        }
                        TextButton(onClick = { deleteTarget = s }) { Text("Удалить") }
                    }
                    HorizontalDivider()
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
    deleteTarget?.let { t ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Удалить сессию?") },
            text = { Text("Сессия и все её товары будут удалены.") },
            confirmButton = {
                Button(onClick = {
                    ProblemStore.deleteScan(ctx, t.scan)
                    t.docPhotos.forEach { n -> try { Media.file(ctx, n).delete() } catch (e: Exception) { } }
                    t.rows.forEach { r -> if (r.docPhoto.isNotBlank() && !PdfMark.isMark(r.docPhoto)) try { Media.file(ctx, r.docPhoto).delete() } catch (e: Exception) { } }
                    sessions.remove(t)
                    deleteTarget = null
                }) { Text("Удалить") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Отмена") } }
        )
    }
}

/** Окно одной сессии: сверху поисковик, посередине список со свайпом, внизу «Далее». */
@Composable
private fun ProblemSessionScreen(prefs: Prefs, session: PSession, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val rows = session.rows

    var query by rememberSaveable { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var candidates by remember { mutableStateOf<List<CgArticle>>(emptyList()) }
    var manual by remember { mutableStateOf(false) }
    var mName by remember { mutableStateOf("") }
    var mArticle by remember { mutableStateOf("") }
    var mGtin by remember { mutableStateOf("") }
    var pdfBusy by remember { mutableStateOf(false) }
    var reasonRow by remember { mutableStateOf<ItemRow?>(null) }       // окно «Причина» для этой строки
    var customText by remember { mutableStateOf("") }                  // своя причина (по-русски) — ИИ исправит и переведёт
    var customBusy by remember { mutableStateOf(false) }
    var customErr by remember { mutableStateOf("") }
    remember { CustomReasons.load(ctx); 0 }
    // голосовой ввод причины: системное окно распознавания речи (по-русски), текст добавляется в поле
    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val s = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
            if (s.isNotBlank()) { customText = (customText.trim() + " " + s.trim()).trim(); customErr = "" }
        }
    }
    fun startVoice() {
        try {
            voiceLauncher.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Говорите причину")
            })
        } catch (e: Exception) {
            customErr = "Голосовой ввод недоступен на этом телефоне"
        }
    }
    var scanTarget by remember { mutableStateOf<ItemRow?>(null) }       // сканируем новый штрихкод для этой строки
    var docBusy by remember { mutableStateOf(false) }
    var docNote by remember { mutableStateOf("") }
    var headerOpen by remember { mutableStateOf(false) }
    var docPhotosOpen by remember { mutableStateOf(false) }
    var markRow by remember { mutableStateOf<ItemRow?>(null) }          // редактор метки: строка, которую отмечаем на скане
    var needScanRow by remember { mutableStateOf<ItemRow?>(null) }      // «Фото док.» нажали, а скана ещё нет
    var pendingMarkRow by remember { mutableStateOf<ItemRow?>(null) }   // после скана сразу открыть редактор метки для этой строки
    // «Фото»: снимок документа; в PDF — после списка, перед распознанной накладной
    val takeDocPhoto = rememberPhotoCapture("PD") { n -> session.docPhotos.add(n) }

    /** Скан документа: сохраняется в сессии (уйдёт в PDF после отчёта, перед фото) и сразу на ИИ — подставляются отправитель и номер заказа EB. */
    val startDocScan = rememberDocScannerFor { uri ->
        docBusy = true
        docNote = ""
        scope.launch {
            try {
                val name = withContext(Dispatchers.IO) { ProblemStore.saveScan(ctx, session.id, uri) }
                var src = uri
                if (name != null) {
                    val old = session.scan
                    session.scan = name
                    if (old != name) ProblemStore.deleteScan(ctx, old)
                    // метки привязаны к страницам прежнего скана: на новом скане они стояли бы не там
                    if (old.isNotBlank() && old != name) {
                        var cleared = 0
                        rows.forEach { r -> if (PdfMark.isMark(r.docPhoto)) { r.docPhoto = ""; cleared++ } }
                        if (cleared > 0) Toast.makeText(ctx, "Документ отсканирован заново: метки сброшены, поставьте их снова («Фото док.»)", Toast.LENGTH_LONG).show()
                    }
                    ProblemStore.scanFile(ctx, name)?.let { src = android.net.Uri.fromFile(it) }
                }
                val r = recognizeDocHeader(ctx, src)
                if (r.sender.isNotEmpty()) session.sender = r.sender
                if (r.order.isNotEmpty()) session.order = r.order
                val saved = if (name != null) " Скан будет приложен к PDF." else " Скан не удалось сохранить."
                pendingMarkRow?.let { pr -> pendingMarkRow = null; if (name != null && pr in rows) markRow = pr }
                docNote = (if (r.sender.isEmpty() && r.order.isEmpty())
                    "Документ не распознан" + (if (r.error.isNotEmpty()) " (" + r.error + ")" else "") + ". Данные можно ввести вручную, нажав на строку."
                else "Документ распознан.") + saved
            } catch (e: Exception) {
                docNote = "Ошибка распознавания: " + (e.message ?: e.javaClass.simpleName)
            } finally {
                docBusy = false
            }
        }
    }

    /** Новая строка в конец списка; тот же товар (по GTIN или артикулу) не дублируется, а увеличивает количество. */
    fun addItem(article: String, name: String, gtin: String): String {
        val ex = rows.firstOrNull {
            (gtin.isNotEmpty() && it.barcode == gtin) || (article.isNotEmpty() && it.article == article)
        }
        return if (ex != null) {
            val n = parseQ(ex.fact.ifBlank { "1" }) + 1
            ex.fact = fmtQ(n)
            "Уже в списке, количество: ${fmtQ(n)}"
        } else {
            val r = ItemRow(name, "")
            r.article = article
            r.barcode = gtin
            r.fact = "1"
            rows.add(r)
            "Добавлено: " + name.ifEmpty { article }
        }
    }

    // коды, пришедшие со сканера, пока идёт поиск предыдущего: ждут очереди (раньше они терялись)
    val scanQueue = remember { kotlin.collections.ArrayDeque<String>() }

    /**
     * Поиск товара по коду/тексту. Штрихкод (камера, внешний сканер, ввод): если на сайте ровно один товар — он сразу попадает в список;
     * тот же штрихкод ещё раз — количество +1 (без запроса на сайт). Несколько вариантов (поиск по названию) — выбор нажатием.
     */
    fun lookup(raw: String, fromScan: Boolean = false) {
        val c = raw.trim()
        if (c.isEmpty()) return
        val isCode = c.length >= 8 && c.all { it.isDigit() }
        if (isCode) {
            val ex = rows.firstOrNull { it.barcode.isNotBlank() && ManualPlan.zeroless(it.barcode) == ManualPlan.zeroless(c) }
            if (ex != null) {
                note = addItem(ex.article, ex.name, ex.barcode)
                query = ""; candidates = emptyList(); manual = false
                try { ScanFeedback.beep(true) } catch (e: Exception) { }
                return
            }
        }
        if (busy) {
            if (fromScan || isCode) scanQueue.addLast(c)
            return
        }
        busy = true
        note = ""
        manual = false
        candidates = emptyList()
        scope.launch {
            try {
                var found: List<CgArticle> = emptyList()
                var searchErr: String? = null
                if (isCode) found = listOfNotNull(CoglasData.articleByBarcode(c))
                if (found.isEmpty()) {
                    try {
                        found = CoglasData.articleSearch(c)
                    } catch (e: CgError) {
                        if (e.needSite) throw e
                        searchErr = e.message
                    }
                }
                if (found.isNotEmpty()) {
                    if (isCode && found.size == 1) {
                        val a = found[0]
                        note = addItem(a.number, a.name, a.gtin.ifEmpty { c })
                        query = ""
                        try { ScanFeedback.beep(true) } catch (e: Exception) { }
                    } else {
                        candidates = found
                        note = if (found.size == 1) "Найден товар. Нажмите на него, чтобы добавить в список."
                        else "Найдено: ${found.size}. Нажмите на нужный товар, чтобы добавить в список."
                    }
                } else {
                    manual = true
                    mGtin = if (isCode) c else ""
                    mArticle = if (!isCode) c else ""
                    mName = ""
                    note = "На сайте товар не найден. Введите название вручную." +
                        (if (!isCode && searchErr != null) "\n$searchErr" else "")
                    try { ScanFeedback.beep(false) } catch (e: Exception) { }
                }
            } catch (e: CgError) {
                note = e.message ?: "Ошибка"
            } catch (e: Exception) {
                note = e.message ?: "Ошибка"
            } finally {
                busy = false
                // следующий код из очереди сканера
                val next = scanQueue.removeFirstOrNull()
                if (next != null) lookup(next, true)
            }
        }
    }

    /** «Далее»: список → PDF на немецком (с QR на фото) → меню «Поделиться» телефона. */
    fun makePdfAndShare() {
        if (pdfBusy || rows.isEmpty()) return
        pdfBusy = true
        scope.launch {
            try {
                val now = Date()
                val number = "PW" + SimpleDateFormat("yyMMddHHmm", Locale.GERMANY).format(now)
                val snapshot = rows.toList()
                val qrUrl = PhotoQr.shareUrl(ctx, number, snapshot.map { it.photo })
                val receiver = AutoReceiveHolder.receiver.ifBlank { Session.displayName }
                // цветные фото на последних листах (если не выключено в настройках)
                val photos = if (ProblemDocCfg.photosOn(ctx)) snapshot.mapNotNull { r ->
                    if (r.photo.isBlank()) null else Media.load(ctx, r.photo)?.let { f -> r to f }
                } else emptyList()
                val docPhotoFiles = session.docPhotos.toList().mapNotNull { n -> Media.load(ctx, n) }
                // снимки накладной с красной отметкой строки: по одному листу на товар
                val markedDocs = snapshot.mapNotNull { r ->
                    if (r.docPhoto.isBlank() || PdfMark.isMark(r.docPhoto)) null else Media.load(ctx, r.docPhoto)?.let { f -> r to f }
                }
                // метки на страницах отсканированного документа: (номер товара в отчёте, метка)
                val scanFile = ProblemStore.scanFile(ctx, session.scan)
                val pdfMarks = if (scanFile == null) emptyList() else snapshot.mapIndexedNotNull { i, r ->
                    PdfMark.parse(r.docPhoto)?.let { m -> (i + 1) to m }
                }
                val pdf = withContext(Dispatchers.Default) {
                    ProblemPdf.build(snapshot, receiver, now, session.sender, session.order, qrUrl, number, photos, scanFile, docPhotoFiles, markedDocs, pdfMarks)
                }
                if (pdf == null) {
                    Toast.makeText(ctx, "Не удалось создать PDF", Toast.LENGTH_LONG).show()
                } else {
                    val name = "Problemware_" + SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.GERMANY).format(now) + ".pdf"
                    val f = withContext(Dispatchers.IO) {
                        val dir = File(ctx.cacheDir, "export").apply { mkdirs() }
                        File(dir, name).also { it.writeBytes(pdf) }
                    }
                    DocStore.recordPdf(ctx, name.removeSuffix(".pdf"), pdf, "problem:${session.id}")
                    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "application/pdf"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, "Problemware Wareneingang " + SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY).format(now))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    ctx.startActivity(Intent.createChooser(send, "Отправить отчёт").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            } catch (e: Exception) {
                Toast.makeText(ctx, "Ошибка: " + (e.message ?: ""), Toast.LENGTH_LONG).show()
            } finally {
                pdfBusy = false
            }
        }
    }

    /** Код со сканера (камера телефона или внешний Bluetooth): новый штрихкод для строки или поиск товара. */
    fun onCode(code: String) {
        scanning = false
        val t = scanTarget
        scanTarget = null
        if (t != null) {
            // новый штрихкод от отправителя: старый (системный) остаётся в строке, новый уходит в документ
            if (code.trim() == t.barcode.trim()) {
                note = "Этот штрихкод уже записан у товара. Причина «штрихкод» не добавлена."
            } else {
                t.newBarcode = code.trim()
                if (ProblemReasons.BARCODE !in t.reasons) {
                    val l = ProblemReasons.sorted(t.reasons.toList() + ProblemReasons.BARCODE)
                    t.reasons.clear(); t.reasons.addAll(l)
                }
                note = "Новый штрихкод записан: ${t.newBarcode}"
            }
        } else {
            query = code
            lookup(code, fromScan = true)
        }
    }

    // внешний Bluetooth-сканер: коды идут прямо в поисковик (пока открыто это окно)
    DisposableEffect(Unit) {
        val h: (String) -> Unit = { c -> onCode(c) }
        BtScan.handler = h
        onDispose { if (BtScan.handler === h) BtScan.handler = null }
    }

    if (scanning) {
        ScannerScreen(
            prefs = prefs,
            onResult = { code -> onCode(code) },
            onClose = { scanning = false; scanTarget = null }
        )
        return
    }

    // «Фото док.»: редактор метки на отсканированном документе (камера не открывается)
    markRow?.let { mr ->
        val sf = ProblemStore.scanFile(ctx, session.scan)
        if (sf == null || mr !in rows) {
            markRow = null
        } else {
            val photoDb = remember { ProductDb.get(ctx) }
            PdfMarkEditor(
                scan = sf,
                row = mr,
                rowNo = rows.indexOf(mr) + 1,
                others = rows.mapIndexedNotNull { i, r -> if (r === mr) null else PdfMark.parse(r.docPhoto)?.let { m -> (i + 1) to m } },
                onSave = { m ->
                    val old = mr.docPhoto
                    // раньше «Фото док.» было снимком камеры: старый снимок заменяется меткой
                    if (old.isNotBlank() && !PdfMark.isMark(old)) Media.discard(ctx, photoDb, listOf(old))
                    mr.docPhoto = m?.encode() ?: ""
                },
                onClose = { markRow = null }
            )
            return
        }
    }

    BackHandler { onClose() }

    needScanRow?.let { nr ->
        AlertDialog(
            onDismissRequest = { needScanRow = null },
            title = { Text("Документ не отсканирован") },
            text = { Text("Сначала отсканируйте документ — после скана откроется отметка строки этого товара. Камера для этого не нужна.") },
            confirmButton = {
                Button(onClick = { pendingMarkRow = nr; needScanRow = null; startDocScan() }) { Text("Сканировать") }
            },
            dismissButton = { TextButton(onClick = { needScanRow = null }) { Text("Отмена") } }
        )
    }

    if (headerOpen) {
        var eS by remember { mutableStateOf(session.sender) }
        var eO by remember { mutableStateOf(session.order) }
        AlertDialog(
            onDismissRequest = { headerOpen = false },
            title = { Text("Данные документа") },
            text = {
                Column {
                    OutlinedTextField(value = eS, onValueChange = { eS = it }, label = { Text("Отправитель") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = eO, onValueChange = { eO = it }, label = { Text("Номер нашего заказа (EB…)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    session.sender = eS.trim(); session.order = eO.trim().uppercase()
                    headerOpen = false
                }) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { headerOpen = false }) { Text("Отмена") } }
        )
    }

    reasonRow?.let { r ->
        AlertDialog(
            onDismissRequest = { reasonRow = null },
            title = { Text("Причина") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(r.name.ifBlank { "—" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    ProblemReasons.all.forEach { reason ->
                        val on = reason in r.reasons
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable {
                                if (on) {
                                    r.reasons.remove(reason)
                                    if (reason == ProblemReasons.BARCODE) r.newBarcode = ""
                                } else if (reason == ProblemReasons.BARCODE) {
                                    // следующее окно: сканирование нового штрихкода; причина добавится после скана
                                    reasonRow = null
                                    scanTarget = r
                                    scanning = true
                                } else {
                                    val l = ProblemReasons.sorted(r.reasons.toList() + reason)
                                    r.reasons.clear(); r.reasons.addAll(l)
                                }
                            }.padding(vertical = 4.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                        ) {
                            Checkbox(checked = on, onCheckedChange = null)
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(reason, style = MaterialTheme.typography.bodyMedium)
                                if (on && reason == ProblemReasons.BARCODE && r.newBarcode.isNotBlank()) {
                                    Text("новый: ${r.newBarcode}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    // свои причины: сохранены с прошлых приёмов
                    CustomReasons.items.toList().forEach { c ->
                        val on = c.ru in r.reasons
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable {
                                if (on) r.reasons.remove(c.ru)
                                else { val l = ProblemReasons.sorted(r.reasons.toList() + c.ru); r.reasons.clear(); r.reasons.addAll(l) }
                            }.padding(vertical = 4.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                        ) {
                            Checkbox(checked = on, onCheckedChange = null)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(c.ru, style = MaterialTheme.typography.bodyMedium)
                                Text(c.de, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { r.reasons.remove(c.ru); CustomReasons.remove(ctx, c.ru) }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("✕") }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = customText, onValueChange = { customText = it; customErr = "" },
                        label = { Text("Своя причина (по-русски)") }, modifier = Modifier.fillMaxWidth(), minLines = 2,
                        trailingIcon = { TextButton(onClick = { startVoice() }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("🎤", style = MaterialTheme.typography.titleLarge) } }
                    )
                    if (customErr.isNotBlank()) Text(customErr, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.height(4.dp))
                    Button(
                        enabled = customText.isNotBlank() && !customBusy,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val txt = customText.trim()
                            customBusy = true; customErr = ""
                            scope.launch {
                                try {
                                    val res = withContext(Dispatchers.IO) { ReasonAi.fix(ctx, txt) }
                                    CustomReasons.add(ctx, res.ru, res.de)
                                    if (res.ru !in r.reasons) {
                                        val l = ProblemReasons.sorted(r.reasons.toList() + res.ru)
                                        r.reasons.clear(); r.reasons.addAll(l)
                                    }
                                    customText = ""
                                } catch (e: Exception) {
                                    customErr = "Не получилось перевести: " + (e.message ?: e.javaClass.simpleName)
                                } finally { customBusy = false }
                            }
                        }
                    ) { Text(if (customBusy) "Перевожу…" else "Добавить причину") }
                }
            },
            confirmButton = { Button(onClick = { reasonRow = null }) { Text("Готово") } }
        )
    }

    // ---------- окно сессии: сверху поисковик, посередине список со свайпом, внизу «Далее» ----------
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            TextButton(onClick = onClose, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("‹ Список") }
            Spacer(Modifier.weight(1f))
            FilledTonalButton(
                onClick = { pendingMarkRow = null; startDocScan() }, enabled = !docBusy,
                contentPadding = PaddingValues(horizontal = 12.dp)
            ) {
                Text(if (docBusy) "Распознаю…" else if (session.scan.isNotBlank()) "Скан документа ✓" else "Скан документа")
            }
            Spacer(Modifier.width(6.dp))
            FilledTonalButton(
                onClick = { takeDocPhoto() },
                contentPadding = PaddingValues(horizontal = 12.dp)
            ) {
                Text(if (session.docPhotos.isEmpty()) "Фото" else "Фото (${session.docPhotos.size})")
            }
        }
        if (session.docPhotos.isNotEmpty()) {
            TextButton(onClick = { docPhotosOpen = true }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text("Фото документа: ${session.docPhotos.size} — управление", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (docPhotosOpen) {
            AlertDialog(
                onDismissRequest = { docPhotosOpen = false },
                title = { Text("Фото документа: ${session.docPhotos.size}") },
                text = { Text("Они идут в PDF после списка товаров, перед распознанной накладной. Нажмите «Фото», чтобы добавить ещё.") },
                confirmButton = { TextButton(onClick = { docPhotosOpen = false }) { Text("Закрыть") } },
                dismissButton = {
                    TextButton(onClick = {
                        if (session.docPhotos.isNotEmpty()) session.docPhotos.removeAt(session.docPhotos.lastIndex)
                        if (session.docPhotos.isEmpty()) docPhotosOpen = false
                    }) { Text("Удалить последнее") }
                }
            )
        }
        ProblemHeaderLine(session.sender, session.order, docNote) { headerOpen = true }
        Spacer(Modifier.height(4.dp))
        SearchBar(
            query = query,
            onChange = { query = it },
            onScan = { scanning = true },
            placeholder = "Поисковик: штрихкод или артикул"
        )
        Spacer(Modifier.height(6.dp))
        FilledTonalButton(
            onClick = { focus.clearFocus(); lookup(query) },
            enabled = query.isNotBlank() && !busy,
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (busy) "Ищу на сайте…" else "Найти") }
        if (note.isNotBlank()) {
            Text(
                note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )
        }

        // окно подсказок: результат поиска попадает в список только после нажатия
        if (candidates.isNotEmpty() || manual) {
            Spacer(Modifier.height(6.dp))
            Card(
                Modifier.fillMaxWidth().heightIn(max = 280.dp),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)
            ) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
                    candidates.forEach { a ->
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable {
                                note = addItem(a.number, a.name, a.gtin)
                                candidates = emptyList()
                                query = ""
                            }.padding(vertical = 8.dp)
                        ) {
                            Text(a.name.ifEmpty { "(без названия)" }, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOf(
                                    a.number.takeIf { it.isNotEmpty() }?.let { "арт. $it" } ?: "",
                                    a.gtin.takeIf { it.isNotEmpty() }?.let { "GTIN $it" } ?: ""
                                ).filter { it.isNotEmpty() }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        HorizontalDivider()
                    }
                    if (manual) {
                        OutlinedTextField(
                            value = mName, onValueChange = { mName = it },
                            label = { Text("Название товара") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = mArticle, onValueChange = { mArticle = it },
                            label = { Text("Артикул") }, singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = mGtin, onValueChange = { mGtin = it },
                            label = { Text("Штрихкод (GTIN)") }, singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = {
                                note = addItem(mArticle.trim(), mName.trim(), mGtin.trim())
                                manual = false
                                query = ""
                                mName = ""; mArticle = ""; mGtin = ""
                            },
                            enabled = mName.isNotBlank(),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Добавить в список") }
                    }
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        // список со свайпом: «Срок», «Фото», «Удалить»; количество — нажатием на строку (как в инвентаризации)
        CountWheelList(
            rows = rows,
            editable = true,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            emptyText = "Список пуст. Найдите товар в поисковике.",
            showSearch = false,
            bware = true,
            plain = true,
            extraLabel = "",
            catalogSync = false,
            photoButton = true,
            rowPhoto = true,
            rowDefect = true,
            rowDocPhoto = true,
            onDocMark = { r ->
                if (ProblemStore.scanFile(ctx, session.scan) != null) markRow = r else needScanRow = r
            },
            onDetails = { r -> reasonRow = r },
            showReasons = true
        )

        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { makePdfAndShare() },
            enabled = rows.isNotEmpty() && !pdfBusy,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
        ) { Text(if (pdfBusy) "Создаю PDF…" else "Далее", style = MaterialTheme.typography.titleMedium) }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ProblemHeaderLine(sender: String, order: String, note: String, onClick: () -> Unit) {
    val line = listOf(
        if (sender.isNotBlank()) "Отправитель: $sender" else "",
        if (order.isNotBlank()) "Заказ: $order" else ""
    ).filter { it.isNotEmpty() }.joinToString(" · ")
    if (line.isNotEmpty() || note.isNotBlank()) {
        Column(Modifier.fillMaxWidth().clickable { onClick() }.padding(vertical = 6.dp)) {
            if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            if (note.isNotBlank()) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
