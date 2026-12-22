package ru.storage.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private class Stats(
    val receipts: Int,
    val lines: Int,
    val units: Double,
    val defects: Double,
    val mismatches: Int
)

private fun dayStart(ms: Long): Long {
    val c = Calendar.getInstance()
    c.timeInMillis = ms
    c.set(Calendar.HOUR_OF_DAY, 0)
    c.set(Calendar.MINUTE, 0)
    c.set(Calendar.SECOND, 0)
    c.set(Calendar.MILLISECOND, 0)
    return c.timeInMillis
}

private fun addDays(ms: Long, d: Int): Long {
    val c = Calendar.getInstance()
    c.timeInMillis = ms
    c.add(Calendar.DAY_OF_YEAR, d)
    return c.timeInMillis
}

private fun num(s: String): Double = s.trim().replace(',', '.').toDoubleOrNull() ?: 0.0

private fun fmtNum(d: Double): String =
    if (d == Math.floor(d)) d.toLong().toString() else String.format(Locale.getDefault(), "%.1f", d)

private fun receiptUnits(r: Receipt): Double {
    var s = 0.0
    r.items.forEach { s += num(it.qty) }
    return s
}

private fun statsOf(list: List<Receipt>): Stats {
    var lines = 0
    var units = 0.0
    var defects = 0.0
    var mismatches = 0
    list.forEach { r ->
        r.items.forEach { i ->
            lines++
            units += num(i.qty)
            defects += num(i.defect)
            if (i.plan.isNotBlank() && num(i.plan) != num(i.qty)) mismatches++
        }
    }
    return Stats(list.size, lines, units, defects, mismatches)
}

/**
 * Главное окно — дашборд: строка поиска сверху, под ней карточки-метрики по последним операциям
 * (приёмки, позиции, брак, расхождения), график за 7 дней, топ товаров и поставщиков, последние операции.
 * Когда в поиск что-то введено — вместо дашборда показываются результаты поиска.
 */
@Composable
fun HomeScreen(prefs: Prefs, userName: String, onOpenTab: (Int) -> Unit) {
    val ctx = LocalContext.current
    val db = remember { ProductDb.get(ctx) }
    val sync = remember { SyncState() }
    remember { DayDocs.load(ctx); 0 }
    var query by rememberSaveable { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf(emptyList<HistoryHit>()) }   // строки истории для товаров, которых нет в каталоге
    var prodHits by remember { mutableStateOf(emptyList<ProdHit>()) }      // подсказки из каталога
    var openProductId by rememberSaveable { mutableStateOf<String?>(null) }
    var pallet by remember { mutableStateOf<PalletInfo?>(null) }                     // палета с сайта Coglas (поиск по её номеру)
    var palletMsg by remember { mutableStateOf("") }
    var manualInfo by remember { mutableStateOf<Pair<ManualHit, Suggest?>?>(null) }   // информационная карточка товара из «Ручного приёма»
    var infoHit by remember { mutableStateOf<ProdHit?>(null) }                     // информационная карточка товара
    var autoKey by remember { mutableStateOf("") }                                  // по какому запросу карточка уже открывалась
    var focusIn by remember { mutableStateOf<((ReceiptItem) -> Boolean)?>(null) }  // строки товара, которые мигают в окне партии
    var cardId by remember { mutableStateOf<String?>(null) }                        // полная карточка товара (из информационной)
    var siteHit by remember { mutableStateOf<DriveApi.StrohHit?>(null) }          // открыта карточка товара с сайта
    var openReceiptId by rememberSaveable { mutableStateOf<String?>(null) }
    var dayDocsDay by rememberSaveable { mutableStateOf<String?>(null) }   // «Документы дня» на выбранную дату (из поиска)
    var section by rememberSaveable { mutableStateOf<String?>(null) }
    val startDocScan = rememberDocScanner()
    var browseQuery by rememberSaveable { mutableStateOf<String?>(null) }   // «Файлы» с подставленным запросом из главного поиска
    var receiptHits by remember { mutableStateOf(emptyList<ReceiptHit>()) } // приёмки: по номеру заказа, дате, файлу, отправителю
    var fileHits by remember { mutableStateOf(emptyList<FolderFile>()) }    // файлы из папок: по дате и названию
    var manualHits by remember { mutableStateOf(emptyList<ManualHit>()) }   // «Приём вручную»: что и когда принято (ищется первым)
    var all by remember { mutableStateOf(emptyList<Receipt>()) }
    var productCount by remember { mutableIntStateOf(0) }
    val enough = query.trim().length >= MIN_SEARCH_CHARS
    // сайт stroeh.de по названию и артикулу; совпал артикул с каталогом — одна строка с одним именем
    val siteSug = rememberSiteSuggest(query, prodHits.map { it.product }, enabled = enough)
    SideEffect { TabRoot.set(0, !scanning && openProductId == null && openReceiptId == null && section == null && browseQuery == null && query.isEmpty()) }

    LaunchedEffect(Unit) {
        InvoiceProfiles.load(ctx)
        try { withContext(Dispatchers.IO) { InvoiceProfiles.refresh(ctx) } } catch (e: Exception) { }
    }
    LaunchedEffect(Unit) {
        try {
            Cloud.runReceipts(db, sync, false)
            Cloud.runProducts(db, sync, false)
            if (Cloud.migrateOrdersToLatin(db) > 0) sync.version++
        } catch (e: Exception) { }
    }
    LaunchedEffect(sync.version, Media.version, SendState.version, ReceiptsLive.version) {
        withContext(Dispatchers.IO) {
            all = db.allReceipts()
            productCount = db.countProducts()
        }
    }
    // подсказки — из каталога (один товар = одна строка, сверху тот, что принимали последним);
    // товары, принятые без карточки в каталоге, показываются отдельным списком ниже
    LaunchedEffect(query, sync.version, all) {
        if (query.trim().length < MIN_SEARCH_CHARS) {
            prodHits = emptyList(); results = emptyList(); receiptHits = emptyList(); fileHits = emptyList(); manualHits = emptyList()
        } else withContext(Dispatchers.IO) {
            prodHits = searchProducts(db, all, query)
            val ids = db.allProducts().map { it.id }.toSet()
            results = searchHistory(db, all, query).filter { it.item.productId !in ids }
            receiptHits = searchReceipts(all, query)
            // «Приём вручную»: открытые сеансы и журнал сканов — по штрих-коду, артикулу и названию (в том числе найденных товаров каталога)
            val codes = HashSet<String>()
            val arts = HashSet<String>()
            prodHits.forEach { h -> h.members.forEach { m ->
                Regex("\\d{8,14}").findAll(m.barcode).forEach { codes.add(it.value) }
                if (m.article.isNotBlank()) arts.add(m.article)
                if (m.webArticle.isNotBlank()) arts.add(m.webArticle)
            } }
            manualHits = try { ManualSearch.search(query, codes, arts) } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; emptyList() }
        }
    }
    // номер палеты (только цифры): содержимое берётся с сайта Coglas — артикул, название, штрих-код, количество, срок годности
    LaunchedEffect(query) {
        pallet = null
        palletMsg = ""
        val q = query.trim()
        if (!Regex("\\d{3,14}").matches(q)) return@LaunchedEffect
        delay(500)
        var info: PalletInfo? = null
        var err = ""
        for (attempt in 0..1) {
            try {
                info = withContext(Dispatchers.IO) { CoglasData.pallet(q) }
                err = ""
                break
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                err = e.message ?: "Ошибка связи с сайтом"
                if (attempt == 0) { CoglasWeb.wake(); delay(1000) }
            }
        }
        pallet = info
        palletMsg = if (info == null) err else ""
    }
    // набрали или отсканировали штрих-код товара из каталога — информационная карточка открывается сразу
    LaunchedEffect(prodHits) {
        val q = query.trim()
        if (q == autoKey || !Regex("\\d{8,14}").matches(q)) return@LaunchedEffect
        val z = ManualPlan.zeroless(q)
        val h = prodHits.firstOrNull { ph -> ph.members.any { m -> Regex("\\d{8,14}").findAll(m.barcode).any { ManualPlan.zeroless(it.value) == z } } }
            ?: return@LaunchedEffect
        autoKey = q
        infoHit = h
    }
    // файлы из папок — по дате и названию (как в окне «Файлы»); список папок читаем один раз на запрос
    LaunchedEffect(query) {
        if (query.trim().length < MIN_SEARCH_CHARS) fileHits = emptyList()
        else withContext(Dispatchers.IO) {
            val q = query.trim()
            val qd = parseQueryDate(q)
            fileHits = try {
                Folders.load(ctx)
                Folders.scanAll(ctx, false)
                    .filter { if (qd != null) matchesDate(it, qd) else foldDe(it.name).contains(foldDe(q)) }
                    .sortedByDescending { effMillis(it) }
                    .take(30)
            } catch (e: Exception) { emptyList() }
        }
    }

    // код с Bluetooth-сканера попадает в строку поиска
    LaunchedEffect(BtScan.version) {
        val c = BtScan.pending
        if (c != null) {
            BtScan.pending = null
            query = c
        }
    }
    if (scanning) {
        ScannerScreen(prefs = prefs, onResult = { query = it; scanning = false }, onClose = { scanning = false })
        return
    }
    siteHit?.let { h ->
        ProductCardScreen(null, prefs, site = h) {
            siteHit = null
            sync.version++
        }
        return
    }
    val cid = cardId
    if (cid != null) {
        ProductCardScreen(cid, prefs) {
            cardId = null
            sync.version++
        }
        return
    }
    val pid = openProductId
    if (pid != null) {
        // в поиске — только история приёма товара, без правки
        ProductHistoryScreen(pid) {
            openProductId = null
            sync.version++
        }
        return
    }
    val ddd = dayDocsDay
    if (ddd != null) {
        // имя принимающего — как в накладных этого дня (по нему отбирается журнал сканов)
        val rcv = Session.displayName
        DayDocsScreen(rcv, onBack = { dayDocsDay = null }, initialDay = ddd)
        return
    }
    val rid = openReceiptId
    if (rid != null) {
        ReceiptCardScreen(rid, focus = focusIn) {
            openReceiptId = null
            focusIn = null
            sync.version++
        }
        return
    }
    // нажатие на уведомление открывает чат или задачи
    LaunchedEffect(Nav.target) {
        when (Nav.target) {
            "chat" -> section = "Чат"
            "tasks" -> section = "Задачи"
            "scan" -> { ScanOrigin.fromWidget = true; startDocScan() }   // кнопка виджета: сразу открыть сканер документа
        }
        if (Nav.target != null) Nav.target = null
    }
    val bq = browseQuery
    if (bq != null) {
        FileBrowserScreen(onBack = { browseQuery = null }, initialQuery = bq)
        return
    }
    val sec = section
    if (sec == "Чат") {
        ChatScreen { section = null }
        return
    }
    if (sec == "Задачи") {
        TasksScreen(onBack = { section = null }, onOpenTab = onOpenTab)
        return
    }
    if (sec != null) {
        SectionScreen(sec) { section = null }
        return
    }

    // «Назад» при введённом запросе очищает поиск и возвращает дашборд
    BackHandler(enabled = query.isNotEmpty()) { query = "" }

    // сверху экрана мягкий цвет, плавно уходящий в фон: ничего не перекрывает
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(
                listOf(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f), Color.Transparent),
                endY = 900f
            )
        )
    ) {
    Column(Modifier.fillMaxSize().then(if (infoHit != null || manualInfo != null) Modifier.blur(12.dp) else Modifier).padding(horizontal = 16.dp).padding(top = 12.dp)) {
        SearchBar(
            query = query,
            onChange = { query = it },
            onScan = { scanning = true },
            placeholder = "Товар, заказ EB…, дата"
        )
        Spacer(Modifier.height(8.dp))
        if (query.isEmpty()) {
            val me = Session.user
            val rv = Live.readVersion
            val unread = if (me != null) remember(Live.msgs, rv) { Live.unreadTotal(ctx, me) } else 0
            val openTasks = if (me != null) Live.openTasksCount(me) else 0
            // фон кнопок — белая поверхность с тенью: отделяется от цветного фона окна
            val btnColors = ButtonDefaults.elevatedButtonColors(
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.primary
            )
            // сверху «Управление» (у не-админа «Задачи») и «Чат», под ними на всю ширину «Сканирование документа»
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ElevatedButton(onClick = { section = "Задачи" }, colors = btnColors, modifier = Modifier.weight(1f)) {
                    BadgedBox(badge = { if (openTasks > 0) Badge { Text(openTasks.toString()) } }) { Text(if (Session.isAdmin) "Управление" else "Задачи") }
                }
                ElevatedButton(onClick = { section = "Чат" }, colors = btnColors, modifier = Modifier.weight(1f)) {
                    BadgedBox(badge = { if (unread > 0) Badge { Text(unread.toString()) } }) { Text("Чат") }
                }
            }
            Spacer(Modifier.height(8.dp))
            ElevatedButton(onClick = startDocScan, colors = btnColors, modifier = Modifier.fillMaxWidth()) { Text("Сканирование документа") }
            Spacer(Modifier.height(8.dp))
        }
        if (query.isNotEmpty()) {
            SearchResultsList(
                enough = enough,
                busy = sync.busy,
                prodHits = prodHits,
                results = results,
                receiptHits = receiptHits,
                fileHits = fileHits,
                manualHits = manualHits,
                pallet = pallet,
                palletMsg = palletMsg,
                onPickQuery = { query = it },
                onOpenManual = { h, sg -> manualInfo = h to sg },
                onOpenDayDocs = { dayDocsDay = it },
                onOpenProduct = { id -> infoHit = prodHits.firstOrNull { it.product.id == id } ?: run { openProductId = id; null } },
                site = siteSug.items,
                siteBusy = siteSug.busy,
                onOpenSite = { siteHit = it.hit },
                onOpen = { openReceiptId = it },
                onOpenFiles = { browseQuery = query.trim() }
            )
        } else {
            Dashboard(
                userName = userName,
                // сегодняшние незавершённые сеансы «Приёма вручную» тоже идут в счётчики
                all = ManualLive.merge(ManualLive.receipts(), all).sortedByDescending { it.receivedAt },
                productCount = productCount,
                onOpenReceipt = { id ->
                    if (ManualLive.isLive(id)) {
                        ManualHolder.openId = ManualLive.sessionId(id); TabNav.jobAction = "manual"; onOpenTab(1)
                    } else openReceiptId = id
                },
                onOpenTab = onOpenTab,
                onSection = { section = it }
            )
        }
    }
    manualInfo?.let { (mh, sg) ->
        // информационная карточка товара «Ручного приёма»: приёмы по дням; тап по приёму открывает документы этого дня (или сеанс, если он идёт сегодня)
        val prod = sg?.product ?: Product(
            id = "manual:" + mh.key, name = mh.name.ifBlank { mh.barcode.ifBlank { mh.article } }, article = mh.article, barcode = mh.barcode,
            weight = "", unit = "", pack = "", manufacturer = "", photos = emptyList(), updatedAt = 0L
        )
        val members = sg?.members?.takeIf { it.isNotEmpty() } ?: listOf(prod)
        val fmtDay = remember { SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US) }
        val today = ScanLog.dayKey(System.currentTimeMillis())
        val entries = remember(mh) {
            mh.days.map { d ->
                val tm = Regex("(\\d{1,2}):(\\d{2})").find(d.times)
                val off = if (tm != null) (tm.groupValues[1].toLong() * 60L + tm.groupValues[2].toLong()) * 60_000L else 12L * 3600_000L
                val at = try { (fmtDay.parse(d.day)?.time ?: 0L) + off } catch (e: Exception) { 0L }
                InfoEntry("day:" + d.day, at, d.qty, fmtNum(d.qty), false)
            }
        }
        ProductInfoSheet(
            prod, members, entries,
            onOpenCard = { id -> manualInfo = null; if (!id.startsWith("manual:")) cardId = id },
            onOpenEntry = { e ->
                manualInfo = null
                val day = e.receiptId.removePrefix("day:")
                val sid = mh.sessionId
                if (sid != null && day == today) { ManualHolder.openId = sid; TabNav.jobAction = "manual"; onOpenTab(1) }
                else dayDocsDay = day
            },
            onClose = { manualInfo = null }
        )
    }
    infoHit?.let { h ->
        val entries = remember(h, all) { productEntries(h, ManualLive.merge(ManualLive.receipts(), all)) }
        ProductInfoSheet(
            h.product, h.members, entries,
            onOpenCard = { id -> infoHit = null; cardId = id },
            onOpenEntry = { e ->
                infoHit = null
                if (e.live) { ManualHolder.openId = ManualLive.sessionId(e.receiptId); TabNav.jobAction = "manual"; onOpenTab(1) }
                else {
                    val ids = h.members.map { it.id }.toSet()
                    val names = h.members.map { it.name.trim().lowercase() }.toSet()
                    focusIn = { it.productId in ids || (it.productId.isEmpty() && it.name.trim().lowercase() in names) }
                    openReceiptId = e.receiptId
                }
            },
            onClose = { infoHit = null }
        )
    }
    }
}

/** Приёмы товара для графика в информационной карточке: время и количество (новые сверху). */
private fun productEntries(h: ProdHit, rs: List<Receipt>): List<InfoEntry> {
    val ids = h.members.map { it.id }.toSet()
    val names = h.members.map { it.name.trim().lowercase() }.toSet()
    return rs.mapNotNull { r ->
        val lines = r.items.filter { it.productId in ids || (it.productId.isEmpty() && it.name.trim().lowercase() in names) }
        if (lines.isEmpty()) return@mapNotNull null
        val q = lines.sumOf { parseQ(it.qty) }
        val t = if (q == Math.floor(q)) q.toLong().toString() else q.toString()
        InfoEntry(r.id, r.receivedAt, q, t, ManualLive.isLive(r.id))
    }.sortedByDescending { it.at }.take(60)
}

/** Строка истории: товар в конкретной приёмке. */
private class HistoryHit(val receipt: Receipt, val item: ReceiptItem, val key: String)

private fun searchHistory(db: ProductDb, all: List<Receipt>, query: String): List<HistoryHit> {
    val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return emptyList()
    val products = db.allProducts().associateBy { it.id }
    val out = ArrayList<HistoryHit>()
    for (r in all) {
        r.items.forEachIndexed { i, item ->
            val p = products[item.productId]
            val hay = listOf(item.name, item.barcode, item.expiry, p?.name ?: "", p?.article ?: "", p?.webArticle ?: "", p?.barcode ?: "", r.sender, r.orderNo)
                .joinToString(" ").lowercase()
            if (words.all { w -> hay.contains(w) }) out.add(HistoryHit(r, item, r.id + "#" + i))
        }
    }
    out.sortByDescending { it.receipt.receivedAt }
    return out.take(300)
}

/** Приёмка, найденная по номеру заказа, дате, названию файла или отправителю. */
private class ReceiptHit(val receipt: Receipt, val why: String)

/** «ЕБ1234567», «еб-1234567», «eb 1234567» → «eb1234567»: русские и латинские буквы номера заказа сравниваются одинаково. */
private fun orderKey(s: String): String =
    Ai.latinOrder(s).lowercase().replace(Regex("[\\s\\-–]+"), "").replace(Regex("^[её][бb6]"), "eb")

private fun searchReceipts(all: List<Receipt>, query: String): List<ReceiptHit> {
    val q = query.trim()
    if (q.isEmpty()) return emptyList()
    val qd = parseQueryDate(q)
    val qo = orderKey(q)
    val ql = q.lowercase()
    val out = ArrayList<ReceiptHit>()
    for (r in all) {
        val ok = r.orderNo.isNotBlank() && r.orderNo != "none" && qo.length >= MIN_SEARCH_CHARS && orderKey(r.orderNo).contains(qo)
        var why = ""
        if (ok) why = "заказ"
        else if (qd != null) {
            val days = HashSet<Int>()
            days.add(dayKey(r.receivedAt))
            parseTime(r.stamp)?.let { days.add(dayKey(it)) }
            nameMillis(r.fileName)?.let { days.add(dayKey(it)) }
            if (days.any { k -> (k / 100) % 100 == qd.m && k % 100 == qd.d && (qd.y == null || k / 10000 == qd.y) }) why = "дата"
        } else if (r.fileName.isNotBlank() && r.fileName.lowercase().contains(ql)) why = "файл"
        else if (r.sender.isNotBlank() && r.sender.lowercase().contains(ql)) why = "отправитель"
        if (why.isNotEmpty()) out.add(ReceiptHit(r, why))
    }
    out.sortByDescending { it.receipt.receivedAt }
    return out.take(100)
}

/** Подсказка из каталога: товар (все названия одного товара — одной строкой), когда его принимали в последний раз и сколько раз. */
private class ProdHit(val product: Product, val last: Receipt?, val count: Int, val members: List<Product> = listOf(product))

private fun searchProducts(db: ProductDb, all: List<Receipt>, query: String): List<ProdHit> {
    val found = db.search(query, 100)
    if (found.isEmpty()) return emptyList()
    // карточки одного товара под разными названиями сводим в одну строку, даже если запросу подошло только одно из названий
    val groups = ProductGroups.groupsOf(db, found)
    val out = groups.map { members ->
        val ids = members.map { it.id }.toSet()
        val names = members.map { it.name.trim().lowercase() }.toSet()
        val rs = all.filter { r ->
            r.items.any { it.productId in ids || (it.productId.isEmpty() && it.name.trim().lowercase() in names) }
        }
        ProdHit(ProductGroups.primary(members), rs.maxByOrNull { it.receivedAt }, rs.size, members)
    }
    // сначала те, что принимали недавно; не принимавшиеся — в конце, по алфавиту
    return out.sortedWith(compareByDescending<ProdHit> { it.last?.receivedAt ?: Long.MIN_VALUE }.thenBy { it.product.name.lowercase() })
}

/** Ищет для товара «Приёма вручную» тот же товар среди подсказок сайта / каталога: по названию, артикулу или штрих-коду. */
private fun matchSuggest(h: ManualHit, site: List<Suggest>, prod: List<ProdHit>): Suggest? {
    val hn = ManualPlan.nameKey(h.name)
    val ha = ScanLog.normArt(h.article)
    val hb = ManualPlan.zeroless(h.barcode)
    fun same(s: Suggest): Boolean =
        (hn.isNotEmpty() && ManualPlan.nameKey(s.name) == hn) ||
            (ha.isNotEmpty() && ScanLog.normArt(s.article) == ha) ||
            (hb.isNotEmpty() && s.members.any { ManualPlan.zeroless(it.barcode) == hb })
    site.firstOrNull { same(it) }?.let { return it }
    val p = prod.firstOrNull { ph ->
        (hn.isNotEmpty() && ph.members.any { ManualPlan.nameKey(it.name) == hn }) ||
            (ha.isNotEmpty() && ph.members.any { ScanLog.normArt(it.article) == ha || ScanLog.normArt(it.webArticle) == ha }) ||
            (hb.isNotEmpty() && ph.members.any { ManualPlan.zeroless(it.barcode) == hb })
    } ?: return null
    return site.firstOrNull { it.product?.id == p.product.id } ?: Suggest(p.product, p.members, null, null)
}

@Composable
private fun SearchResultsList(
    enough: Boolean,
    busy: Boolean,
    prodHits: List<ProdHit>,
    results: List<HistoryHit>,
    receiptHits: List<ReceiptHit>,
    fileHits: List<FolderFile>,
    manualHits: List<ManualHit>,
    pallet: PalletInfo?,
    palletMsg: String,
    onPickQuery: (String) -> Unit,
    onOpenManual: (ManualHit, Suggest?) -> Unit,
    onOpenDayDocs: (String) -> Unit,
    onOpenProduct: (String) -> Unit,
    site: List<Suggest>,
    siteBusy: Boolean,
    onOpenSite: (Suggest) -> Unit,
    onOpen: (String) -> Unit,
    onOpenFiles: () -> Unit
) {
    when {
        !enough -> Text(
            "Введите минимум $MIN_SEARCH_CHARS символа: название, артикул, штрих-код, номер заказа (EB…) или дату",
            style = MaterialTheme.typography.bodySmall
        )
        prodHits.isEmpty() && results.isEmpty() && receiptHits.isEmpty() && fileHits.isEmpty() && manualHits.isEmpty() && pallet == null -> Text(
            if (busy) "Загрузка…" else if (palletMsg.isNotBlank()) "Ничего не найдено. Сайт Coglas: $palletMsg" else "Ничего не найдено",
            style = MaterialTheme.typography.bodySmall
        )
        else -> Text(
            "Ручной приём: ${manualHits.size} · товаров: ${prodHits.size} · приёмок: ${receiptHits.size} · файлов: ${fileHits.size}",
            style = MaterialTheme.typography.bodySmall
        )
    }
    Spacer(Modifier.height(4.dp))
    LazyColumn(Modifier.fillMaxSize()) {
        if (pallet != null) {
            item(key = "pallet_hdr") {
                Text(
                    "Палета ${pallet.code} (сайт Coglas)" + (pallet.arrival?.let { " · приход " + fmtTime(it) } ?: ""),
                    style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp)
                )
                if (pallet.lines.isEmpty()) Text("Товаров на палете нет", style = MaterialTheme.typography.bodySmall)
            }
            items(pallet.lines.size, key = { "pallet_$it" }) { i ->
                val l = pallet.lines[i]
                Column(Modifier.fillMaxWidth().clickable { onPickQuery(l.article.ifBlank { l.name }) }.padding(vertical = 6.dp)) {
                    Text(l.name, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val sub = listOf(
                        if (l.article.isNotBlank()) "арт. " + l.article else "",
                        if (l.gtin.isNotBlank()) l.gtin else "",
                        (fmtQ(l.qty) + " " + l.unit).trim(),
                        if (l.expiry.isNotBlank()) "срок годности " + l.expiry else "",
                        if (l.batch.isNotBlank()) "партия " + l.batch else ""
                    ).filter { it.isNotBlank() }.joinToString(" · ")
                    Text(sub, style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
            }
        }
        if (manualHits.isNotEmpty()) {
            item(key = "manual_hdr") {
                Text("Ручной приём (день · время · количество)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
            }
            items(manualHits.size, key = { "manual_$it" }) { i ->
                val h = manualHits[i]
                // тот же товар на сайте или в каталоге (совпало название, артикул или штрих-код) — одна строка с именем сайта и фото по свайпу
                val sg = matchSuggest(h, site, prodHits)
                PhotoSwipeBox(sg, Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth()
                            .clickable { PhotoMark.mark(sg); onOpenManual(h, sg) }
                            .padding(vertical = 6.dp)
                    ) {
                        Text((sg?.name ?: h.name).ifBlank { h.barcode.ifBlank { h.article } }, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val sub = listOf(sg?.article?.takeIf { it.isNotBlank() } ?: h.article, sg?.barcode?.takeIf { it.isNotBlank() } ?: h.barcode, if (sg?.linked == true) "🔗 связан с сайтом" else "")
                            .filter { it.isNotBlank() }.joinToString(" · ")
                        if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall)
                        h.days.take(3).forEach { d ->
                            Text(
                                listOf(DayDocs.dayTitle(d.day), d.times.ifBlank { "—" }, fmtNum(d.qty) + " шт").joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        if (h.days.size > 3) Text("…и ещё дней: ${h.days.size - 3}", style = MaterialTheme.typography.bodySmall)
                    }
                }
                HorizontalDivider()
            }
        }
        if (receiptHits.isNotEmpty()) {
            item(key = "receipt_hdr") {
                Text("Приёмки (заказ, дата, файл, отправитель)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
            }
            items(receiptHits.distinctBy { it.receipt.id }, key = { "receipt_" + it.receipt.id }) { h ->
                val r = h.receipt
                Column(Modifier.fillMaxWidth().clickable { onOpen(r.id) }.padding(vertical = 6.dp)) {
                    Text(
                        if (r.orderNo.isNotBlank() && r.orderNo != "none") "Заказ № ${Ai.latinOrder(r.orderNo)}" else r.sender.ifBlank { "Приёмка" },
                        fontWeight = FontWeight.Medium
                    )
                    val sub = listOf(
                        fmtTime(r.receivedAt),
                        if (r.orderNo.isNotBlank() && r.orderNo != "none") r.sender else "",
                        r.fileName,
                        "позиций ${r.items.size}"
                    ).filter { it.isNotBlank() }.joinToString(" · ")
                    Text(sub, style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
            }
        }
        if (fileHits.isNotEmpty()) {
            item(key = "file_hdr") {
                Text("Файлы", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
            }
            items(fileHits.distinctBy { it.id }, key = { "file_" + it.id }) { f ->
                Column(Modifier.fillMaxWidth().clickable { onOpenFiles() }.padding(vertical = 6.dp)) {
                    Text(f.name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOf(if (f.modified > 0) fmtTime(f.modified) else "", f.folder).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                HorizontalDivider()
            }
        }
        val usedKeys = manualHits.mapNotNull { matchSuggest(it, site, prodHits)?.key }.toSet()
        items(prodHits.distinctBy { it.product.id }.filter { "p" + it.product.id !in usedKeys }, key = { "prod_" + it.product.id }) { h ->
            // тот же товар на сайте (совпал артикул) — одна строка с одним именем; свайп вправо — фото
            val sg = site.firstOrNull { it.product?.id == h.product.id } ?: Suggest(h.product, h.members, null, null)
            PhotoSwipeBox(sg, Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().clickable { PhotoMark.mark(sg); onOpenProduct(h.product.id) }.padding(vertical = 6.dp)) {
                Text(sg.name, fontWeight = FontWeight.Medium)
                val sub = listOf(sg.article, sg.barcode, if (sg.linked) "🔗 связан с сайтом" else "").filter { it.isNotBlank() }.joinToString(" · ")
                if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall)
                val others = h.members.filter { it.id != h.product.id }
                if (others.isNotEmpty()) Text(
                    "🔗 Тот же товар: " + others.joinToString("; ") { it.name },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
                val l = h.last
                Text(
                    if (l == null) "Ещё не принимали"
                    else "Последний приём: " + fmtTime(l.receivedAt) + (if (l.receiver.isNotBlank()) " · " + l.receiver else "") +
                        (if (h.count > 1) " · приёмов: ${h.count}" else ""),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            }
            HorizontalDivider()
        }
        val siteOnly = site.filter { it.product == null && it.key !in usedKeys }
        if (siteOnly.isNotEmpty() || siteBusy) {
            item(key = "site_hdr") {
                Text(
                    if (siteBusy && siteOnly.isEmpty()) "Ищу на stroeh.de…" else "С сайта stroeh.de (нажмите — карточка; свайп вправо — фото)",
                    style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
                )
            }
            items(siteOnly.distinctBy { it.key }, key = { "site_" + it.key }) { sg ->
                SuggestRow(sg, onClick = { onOpenSite(sg) })
                HorizontalDivider()
            }
        }
        if (results.isNotEmpty()) {
            item(key = "nocard_hdr") {
                Text("Принято без карточки в каталоге", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
            }
            items(results.distinctBy { it.key }, key = { "nocard_" + it.key }) { h ->
                val r = h.receipt
                Column(Modifier.fillMaxWidth().clickable { onOpen(r.id) }.padding(vertical = 6.dp)) {
                    Text(h.item.name, fontWeight = FontWeight.Medium)
                    Text(fmtTime(r.receivedAt) + " · количество ${h.item.qty}", style = MaterialTheme.typography.bodySmall)
                    val sub = listOf(
                        r.sender,
                        if (r.orderNo.isNotBlank() && r.orderNo != "none") "заказ ${r.orderNo}" else ""
                    ).filter { it.isNotBlank() }.joinToString(" · ")
                    if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun Dashboard(
    userName: String,
    all: List<Receipt>,
    productCount: Int,
    onOpenReceipt: (String) -> Unit,
    onOpenTab: (Int) -> Unit,
    onSection: (String) -> Unit
) {
    val now = System.currentTimeMillis()
    val today = dayStart(now)
    // для подсчётов: проведённое на сайте не считается второй раз
    val counted = TeamCount.countable(all)
    val cur = counted.filter { it.receivedAt >= today && it.receivedAt < addDays(today, 1) }
    val st = statsOf(cur)
    val monthStart = Calendar.getInstance().apply {
        timeInMillis = now; set(Calendar.DAY_OF_MONTH, 1)
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val month = counted.filter { it.receivedAt >= monthStart }

    val topProducts = month.flatMap { it.items }
        .groupBy { it.name }
        .map { e -> e.key to e.value.sumOf { num(it.qty) } }
        .sortedByDescending { it.second }
        .take(3)
    val topSenders = month.filter { it.sender.isNotBlank() }
        .groupBy { it.sender }
        .map { e -> e.key to e.value.size }
        .sortedByDescending { it.second }
        .take(3)
    val bars = (6 downTo 0).map { k ->
        val s = addDays(today, -k)
        val e = addDays(s, 1)
        val v = counted.filter { it.receivedAt >= s && it.receivedAt < e }.sumOf { receiptUnits(it) }
        Pair(s, v)
    }
    val recent = all.take(5)
    val jobsInWork = AutoReceiveHolder.jobs.count { !it.saved }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        val dateText = SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(Date(now))
            .replaceFirstChar { it.uppercase() }
        Text(dateText, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))

        PeriodWidget(counted, now)
        Spacer(Modifier.height(12.dp))
        TeamCountCard(counted)
        SectionTitle("Последние операции")
        Card(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            if (recent.isEmpty()) {
                Text("Пока нет операций", modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
            } else {
                Column {
                    recent.forEachIndexed { i, r ->
                        RecentRow(r) { onOpenReceipt(r.id) }
                        if (i < recent.size - 1) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    }
                }
            }
        }
        val openJobs = AutoReceiveHolder.jobs.filter { !it.saved }
        if (openJobs.isNotEmpty()) {
            SectionTitle("В работе: ${openJobs.size}")
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column {
                    openJobs.forEachIndexed { i, j ->
                        Row(
                            Modifier.fillMaxWidth().clickable { Incoming.openPath = j.file.path }.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                val title = j.sender.takeIf { !it.equals("none", true) && it.isNotBlank() } ?: j.file.name
                                Text(title, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    (if (j.nameMode) "По имени · " else "Автоприём · ") + j.statusLine,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
                        }
                        if (i < openJobs.size - 1) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    }
                }
            }
        }
        SectionTitle("Сегодня")

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricCard(Icons.Default.Check, st.receipts.toString(), "Приёмок", Modifier.weight(1f), MaterialTheme.colorScheme.primary)
            MetricCard(Icons.Default.Menu, st.lines.toString(), "Позиций", Modifier.weight(1f), MaterialTheme.colorScheme.secondary)
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricCard(
                Icons.Default.Warning, fmtNum(st.defects), "Брак, шт", Modifier.weight(1f),
                if (st.defects > 0.0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary
            )
            MetricCard(
                Icons.Default.Info, st.mismatches.toString(), "Расхождений с планом", Modifier.weight(1f),
                if (st.mismatches > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary
            )
        }

        SectionTitle("Принято за 7 дней, шт")
        BarsCard(bars, today)

        SectionTitle("Сейчас")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricCard(
                Icons.Default.Refresh, jobsInWork.toString(), "Партий в работе", Modifier.weight(1f),
                MaterialTheme.colorScheme.primary, onClick = {
                    val open = AutoReceiveHolder.jobs.filter { !it.saved }
                    if (open.size == 1) Incoming.openPath = open[0].file.path else onOpenTab(1)
                }
            )
            MetricCard(
                Icons.Default.Edit, InvoiceProfiles.newCount.toString(), "Новых шаблонов", Modifier.weight(1f),
                MaterialTheme.colorScheme.tertiary, onClick = { onOpenTab(2) }
            )
            MetricCard(
                Icons.Default.Menu, productCount.toString(), "Товаров в каталоге", Modifier.weight(1f),
                MaterialTheme.colorScheme.secondary, onClick = { onOpenTab(2) }
            )
        }

        if (topProducts.isNotEmpty() || topSenders.isNotEmpty()) {
            SectionTitle("Топ за месяц")
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column(Modifier.padding(16.dp)) {
                    if (topProducts.isNotEmpty()) {
                        Text("Товары", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        topProducts.forEach { p ->
                            TopRow(p.first, fmtNum(p.second) + " шт")
                        }
                    }
                    if (topProducts.isNotEmpty() && topSenders.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider()
                        Spacer(Modifier.height(8.dp))
                    }
                    if (topSenders.isNotEmpty()) {
                        Text("Поставщики", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        topSenders.forEach { s ->
                            TopRow(s.first, "приёмок: ${s.second}")
                        }
                    }
                }
            }
        }

    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 20.dp, bottom = 8.dp)
    )
}

private class Span(val title: String, val from: Long, val to: Long, val prevFrom: Long, val prevTo: Long, val prevName: String)

private fun calMs(ms: Long, f: Calendar.() -> Unit): Long =
    Calendar.getInstance().apply {
        timeInMillis = ms
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        f()
    }.timeInMillis

private fun spansOf(now: Long): List<Span> {
    val d0 = dayStart(now)
    val m0 = calMs(now) { set(Calendar.DAY_OF_MONTH, 1) }
    val y0 = calMs(now) { set(Calendar.DAY_OF_YEAR, 1) }
    return listOf(
        Span("за сегодня", d0, addDays(d0, 1), addDays(d0, -1), d0, "вчерашнему дню"),
        Span("за месяц", m0, calMs(m0) { add(Calendar.MONTH, 1) }, calMs(m0) { add(Calendar.MONTH, -1) }, m0, "прошлому месяцу"),
        Span("за год", y0, calMs(y0) { add(Calendar.YEAR, 1) }, calMs(y0) { add(Calendar.YEAR, -1) }, y0, "прошлому году")
    )
}

/** Виджет «Принято»: три фиксированных счётчика — за сегодня, за месяц и за год. Цифры не крутятся и сами не переключаются. */
@Composable
private fun PeriodWidget(all: List<Receipt>, now: Long) {
    val spans = remember(now / 60000L) { spansOf(now) }
    val names = listOf("Сегодня", "Месяц", "Год")
    val shape = RoundedCornerShape(28.dp)
    Box(
        Modifier.fillMaxWidth().clip(shape)
            .background(Brush.linearGradient(listOf(BrandBlueDark, BrandBlue)))
            .padding(20.dp)
    ) {
        Column {
            Text("Принято, шт", style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.8f))
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                spans.forEachIndexed { k, sp ->
                    val cur = all.filter { it.receivedAt >= sp.from && it.receivedAt < sp.to }
                    val units = cur.sumOf { receiptUnits(it) }
                    Column(Modifier.weight(1f)) {
                        Text(names[k], style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.8f))
                        Text(
                            fmtNum(units),
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                            color = Color.White, maxLines = 1, softWrap = false
                        )
                        Text(
                            "вы: " + fmtNum(cur.filter { TeamCount.isMe(it.receiver) }.sumOf { receiptUnits(it) }),
                            style = MaterialTheme.typography.bodySmall, color = Color.White, fontWeight = FontWeight.Bold
                        )
                        Text("приёмок: ${cur.size}", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.85f))
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroCard(st: Stats, prevUnits: Double, periodTitle: String) {
    val shape = RoundedCornerShape(28.dp)
    val delta = when {
        prevUnits <= 0.0 && st.units <= 0.0 -> "Операций пока нет"
        prevUnits <= 0.0 -> "В прошлом периоде приёмок не было"
        else -> {
            val pct = ((st.units - prevUnits) / prevUnits * 100.0).roundToInt()
            when {
                pct > 0 -> "▲ $pct% к прошлому периоду"
                pct < 0 -> "▼ ${abs(pct)}% к прошлому периоду"
                else -> "Как в прошлом периоде"
            }
        }
    }
    Box(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(Brush.linearGradient(listOf(BrandBlueDark, BrandBlue)))
            .padding(20.dp)
    ) {
        Column {
            Text("Принято $periodTitle", style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.8f))
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    fmtNum(st.units),
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "шт",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier.padding(bottom = 6.dp)
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(delta, style = MaterialTheme.typography.bodyMedium, color = Color.White)
        }
    }
}

@Composable
private fun MetricCard(
    icon: ImageVector,
    value: String,
    label: String,
    modifier: Modifier,
    accent: Color,
    onClick: (() -> Unit)? = null
) {
    Card(
        onClick = onClick ?: {},
        enabled = onClick != null,
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
            disabledContainerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Box(
                Modifier.size(34.dp).clip(CircleShape).background(accent.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.height(10.dp))
            Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun BarsCard(bars: List<Pair<Long, Double>>, today: Long) {
    val maxV = max(1.0, bars.maxOf { it.second })
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            bars.forEach { b ->
                val isToday = b.first == today
                val color = if (isToday) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                val h = (6.0 + b.second / maxV * 70.0).toFloat()
                Column(
                    Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom
                ) {
                    Text(
                        if (b.second > 0.0) fmtNum(b.second) else "",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1
                    )
                    Spacer(Modifier.height(2.dp))
                    Box(
                        Modifier.fillMaxWidth().height(h.dp)
                            .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp, bottomStart = 3.dp, bottomEnd = 3.dp))
                            .background(color)
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        SimpleDateFormat("EE", Locale.getDefault()).format(Date(b.first)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
        }
    }
}

@Composable
private fun TopRow(title: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.width(12.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun RecentRow(r: Receipt, onClick: () -> Unit) {
    val title = when {
        r.sender.isNotBlank() -> r.sender
        r.orderNo.isNotBlank() -> "Заказ № ${r.orderNo}"
        else -> "Приёмка"
    }
    val sub = listOf(
        fmtTime(r.receivedAt),
        if (r.sender.isNotBlank() && r.orderNo.isNotBlank()) "заказ № ${r.orderNo}" else ""
    ).filter { it.isNotEmpty() }.joinToString(" · ")
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(34.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text("+${fmtNum(receiptUnits(r))} шт", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            Text("поз.: ${r.items.size}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
