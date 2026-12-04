package ru.storage.app

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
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
 * Главное окно: сверху «Добавить», под ней список созданных строк.
 * Окно добавления: сверху «Поисковик» (штрихкод или артикул, сканер внутри), в середине список со свайпом как в инвентаризации
 * (срок годности, количество, фото), внизу «Далее» — PDF на немецком с QR-кодом на фото и меню «Поделиться».
 * Найденный на сайте товар сначала показывается в подсказках и попадает в список только после нажатия.
 * Список хранится на телефоне.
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
        else -> r
    }

    fun sorted(list: List<String>): List<String> = list.sortedBy { all.indexOf(it).let { i -> if (i < 0) 99 else i } }
}

private object ProblemStore {
    private const val FILE = "problem_goods"
    private const val KEY = "items"

    fun load(c: Context): List<ItemRow> = try {
        val arr = JSONArray(c.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]")
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            ItemRow(o.optString("name"), "").also { r ->
                r.article = o.optString("article")
                r.barcode = o.optString("gtin")
                r.fact = o.optString("qty").ifBlank { "1" }
                r.expiry = o.optString("expiry")
                r.photo = o.optString("photo")
                r.newBarcode = o.optString("newcode")
                val ra = o.optJSONArray("reasons")
                if (ra != null) for (k in 0 until ra.length()) r.reasons.add(ra.getString(k))
            }
        }
    } catch (e: Exception) {
        emptyList()
    }

    fun loadHeader(c: Context): Pair<String, String> {
        val sp = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        return (sp.getString("sender", "") ?: "") to (sp.getString("order", "") ?: "")
    }

    fun saveHeader(c: Context, sender: String, order: String) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString("sender", sender).putString("order", order).apply()
    }

    fun save(c: Context, list: List<ItemRow>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject().put("name", it.name).put("article", it.article).put("gtin", it.barcode)
                    .put("qty", it.fact).put("expiry", it.expiry).put("photo", it.photo)
                    .put("newcode", it.newBarcode).put("reasons", JSONArray(it.reasons.toList()))
            )
        }
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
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
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    // пока окно открыто, страница сайта (через неё идёт поиск) не должна «засыпать»
    DisposableEffect(Unit) {
        ctx.pgActivity()?.let { CoglasWeb.hold(it) }
        onDispose { CoglasWeb.release() }
    }

    val rows = remember { ProblemStore.load(ctx).toMutableStateList() }
    LaunchedEffect(Unit) {
        snapshotFlow { rows.map { listOf(it.name, it.article, it.barcode, it.fact, it.expiry, it.photo, it.newBarcode, it.reasons.joinToString("|")) } }
            .collect { ProblemStore.save(ctx, rows.toList()) }
    }

    var adding by rememberSaveable { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var candidates by remember { mutableStateOf<List<CgArticle>>(emptyList()) }
    var manual by remember { mutableStateOf(false) }
    var mName by remember { mutableStateOf("") }
    var mArticle by remember { mutableStateOf("") }
    var mGtin by remember { mutableStateOf("") }
    var pdfBusy by remember { mutableStateOf(false) }
    var reasonRow by remember { mutableStateOf<ItemRow?>(null) }       // окно «Причина» для этой строки
    var scanTarget by remember { mutableStateOf<ItemRow?>(null) }       // сканируем новый штрихкод для этой строки
    var clearOpen by remember { mutableStateOf(false) }
    val hdr0 = remember { ProblemStore.loadHeader(ctx) }
    var sender by remember { mutableStateOf(hdr0.first) }
    var order by remember { mutableStateOf(hdr0.second) }
    var docBusy by remember { mutableStateOf(false) }
    var docNote by remember { mutableStateOf("") }
    var headerOpen by remember { mutableStateOf(false) }

    /** Скан документа → сразу на ИИ: подставляются отправитель и номер нашего заказа EB. */
    val startDocScan = rememberDocScannerFor { uri ->
        docBusy = true
        docNote = ""
        scope.launch {
            try {
                val r = recognizeDocHeader(ctx, uri)
                if (r.sender.isNotEmpty()) sender = r.sender
                if (r.order.isNotEmpty()) order = r.order
                ProblemStore.saveHeader(ctx, sender, order)
                docNote = if (r.sender.isEmpty() && r.order.isEmpty())
                    "Документ не распознан" + (if (r.error.isNotEmpty()) " (" + r.error + ")" else "") + ". Данные можно ввести вручную, нажав на строку."
                else "Документ распознан."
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

    fun lookup(raw: String) {
        val c = raw.trim()
        if (c.isEmpty() || busy) return
        busy = true
        note = ""
        manual = false
        candidates = emptyList()
        scope.launch {
            try {
                val isCode = c.length >= 8 && c.all { it.isDigit() }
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
                    candidates = found
                    note = if (found.size == 1) "Найден товар. Нажмите на него, чтобы добавить в список."
                    else "Найдено: ${found.size}. Нажмите на нужный товар, чтобы добавить в список."
                } else {
                    manual = true
                    mGtin = if (isCode) c else ""
                    mArticle = if (!isCode) c else ""
                    mName = ""
                    note = "На сайте товар не найден. Введите название вручную." +
                        (if (!isCode && searchErr != null) "\n$searchErr" else "")
                }
            } catch (e: CgError) {
                note = e.message ?: "Ошибка"
            } catch (e: Exception) {
                note = e.message ?: "Ошибка"
            } finally {
                busy = false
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
                val pdf = withContext(Dispatchers.Default) {
                    ProblemPdf.build(snapshot, receiver, now, sender, order, qrUrl, number, photos)
                }
                if (pdf == null) {
                    Toast.makeText(ctx, "Не удалось создать PDF", Toast.LENGTH_LONG).show()
                } else {
                    val name = "Problemware_" + SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.GERMANY).format(now) + ".pdf"
                    val f = withContext(Dispatchers.IO) {
                        val dir = File(ctx.cacheDir, "export").apply { mkdirs() }
                        File(dir, name).also { it.writeBytes(pdf) }
                    }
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

    if (scanning) {
        ScannerScreen(
            prefs = prefs,
            onResult = { code ->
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
                    lookup(code)
                }
            },
            onClose = { scanning = false; scanTarget = null }
        )
        return
    }

    BackHandler {
        if (adding) adding = false else onBack()
    }

    if (headerOpen) {
        var eS by remember { mutableStateOf(sender) }
        var eO by remember { mutableStateOf(order) }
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
                    sender = eS.trim(); order = eO.trim().uppercase()
                    ProblemStore.saveHeader(ctx, sender, order)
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
                }
            },
            confirmButton = { Button(onClick = { reasonRow = null }) { Text("Готово") } }
        )
    }

    if (!adding) {
        // ---------- главное окно: «Добавить» и список под ней ----------
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            TextButton(onClick = onBack) { Text("‹ Назад") }
            Text("Проблемные товары", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = { adding = true; note = ""; manual = false; candidates = emptyList() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
            ) { Text("Добавить", style = MaterialTheme.typography.titleMedium) }
            ProblemHeaderLine(sender, order, docNote) { headerOpen = true }
            Spacer(Modifier.height(8.dp))
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                if (rows.isEmpty()) {
                    Text(
                        "Список пуст. Нажмите «Добавить» и отсканируйте штрихкод товара.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("В списке: ${rows.size}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                        TextButton(onClick = { clearOpen = true }) { Text("Очистить") }
                    }
                    rows.forEach { r ->
                        Column(Modifier.fillMaxWidth().clickable { adding = true }.padding(vertical = 8.dp)) {
                            Text(r.name.ifEmpty { "(без названия)" }, fontWeight = FontWeight.Medium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Text(rowInfo(r), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(rowExtra(r), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            val rr = rowReasons(r)
                            if (rr.isNotEmpty()) Text(rr, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.error)
                        }
                        HorizontalDivider()
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
        if (clearOpen) {
            AlertDialog(
                onDismissRequest = { clearOpen = false },
                title = { Text("Очистить список?") },
                text = { Text("Все строки будут удалены из списка.") },
                confirmButton = { Button(onClick = { rows.clear(); sender = ""; order = ""; docNote = ""; ProblemStore.saveHeader(ctx, "", ""); clearOpen = false }) { Text("Очистить") } },
                dismissButton = { TextButton(onClick = { clearOpen = false }) { Text("Отмена") } }
            )
        }
        return
    }

    // ---------- окно добавления: сверху поисковик, посередине список со свайпом, внизу «Далее» ----------
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            TextButton(onClick = { adding = false }) { Text("‹ К списку") }
            Spacer(Modifier.weight(1f))
            FilledTonalButton(onClick = { startDocScan() }, enabled = !docBusy) {
                Text(if (docBusy) "Распознаю…" else "Скан документа")
            }
        }
        ProblemHeaderLine(sender, order, docNote) { headerOpen = true }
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
