package ru.storage.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/** Позиция приёмки: товар + количество (используется и при приёме, и в карточке партии). */
class EditItem(
    val productId: String,
    val name: String,
    initial: String,
    val plan: String = "",
    val defect: String = "",
    val barcode: String = ""
) {
    var qty by mutableStateOf(initial)
    /** срок годности дд.мм.гггг, "" — не указан */
    var expiry by mutableStateOf("")
}

fun qtyValid(q: String): Boolean = (q.trim().replace(',', '.').toDoubleOrNull() ?: 0.0) > 0.0

/**
 * «Приём вручную»: список сеансов (новые сверху) и кнопка «Добавить». Сеанс открывается окном подсчёта.
 * Сеансы хранятся в ManualHolder, поэтому выход на другие вкладки не сбрасывает работу: возвращаемся в то же окно.
 */
@Composable
fun ManualReceiveScreen(prefs: Prefs, receiver: String, onBack: () -> Unit) {
    // открытие сеанса: сеанс выезжает справа, список уходит влево; «‹ Список» — наоборот
    SlidePages(page = ManualHolder.openId, depth = { if (it == null) 0 else 1 }) { id ->
        val session = id?.let { ManualHolder.get(it) }
        if (id != null && session == null) Box(Modifier.fillMaxSize())
        else ManualReceiveBody(prefs, receiver, session, onBack)
    }
}

@Composable
private fun ManualReceiveBody(prefs: Prefs, receiver: String, open: ManualSession?, onBack: () -> Unit) {
    val ctx = LocalContext.current
    if (open != null) {
        ManualCountScreen(open, prefs, receiver, onBack = { ManualHolder.openId = null })
        return
    }
    var journal by remember { mutableStateOf(false) }
    if (journal) {
        ScanJournalScreen(receiver, onBack = { journal = false })
        return
    }
    var dayDocs by remember { mutableStateOf(false) }
    if (dayDocs) {
        DayDocsScreen(receiver, onBack = { dayDocs = false })
        return
    }
    BackHandler(onBack = onBack)
    var askDelete by remember { mutableStateOf<ManualSession?>(null) }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Приём товаров", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { ManualHolder.openId = ManualHolder.today(ctx).id },
            modifier = Modifier.fillMaxWidth().height(56.dp)
        ) { Text("Сегодня · " + ScanLog.dayTitle(System.currentTimeMillis()), style = MaterialTheme.typography.titleMedium) }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { journal = true }, modifier = Modifier.fillMaxWidth()) { Text("Журнал: что и когда принято") }
        Spacer(Modifier.height(12.dp))
        if (ManualHolder.sessions.isEmpty()) {
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(ManualHolder.sessions.toList(), key = { it.id }) { s ->
                Card(Modifier.fillMaxWidth().clickable { ManualHolder.openId = s.id }) {
                    Row(Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(s.title(), style = MaterialTheme.typography.titleMedium, maxLines = 2)
                            val flags = buildList {
                                add(fmtTime(s.createdAt))
                                if (ScanLog.dayKey(s.createdAt) != ScanLog.dayKey(System.currentTimeMillis())) add("день закрыт")
                                add("позиций ${s.rows.size}")
                                add("посчитано ${fmtQ(s.countedUnits())}")
                                if (s.counter.unresolved > 0) add("без названия/не в системе ${s.counter.unresolved}")
                            }
                            Text(flags.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                        }
                        // сеанс прошлого дня закрыт: удалить его нельзя
                        if (ScanLog.dayKey(s.createdAt) == ScanLog.dayKey(System.currentTimeMillis())) {
                            TextButton(onClick = { askDelete = s }) { Text("✕") }
                        }
                    }
                }
            }
        }
    }
    askDelete?.let { s ->
        AlertDialog(
            onDismissRequest = { askDelete = null },
            title = { Text("Удалить сеанс?") },
            text = { Text(s.title() + ": посчитанное в нём будет потеряно.") },
            confirmButton = { Button(onClick = { ManualHolder.remove(ctx, s); askDelete = null }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { askDelete = null }) { Text("Отмена") } }
        )
    }
}

/** Сколько позиций держим обычным списком; барабан включается, когда позиций больше. */
private const val MANUAL_DRUM_FROM = 10
/** Кнопка «Документ» (скан накладной в сеансе) пока скрыта. */
private const val SHOW_DOC_BUTTON = false

/** Окно подсчёта одного сеанса. */
@Composable
private fun ManualCountScreen(session: ManualSession, prefs: Prefs, receiver: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val db = remember { ProductDb.get(ctx) }
    val scope = rememberCoroutineScope()
    val sync = remember { SyncState() }
    var query by rememberSaveable { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    var suggestions by remember { mutableStateOf(emptyList<Product>()) }
    // строки списка: qty — план (из вставки), fact — посчитано, defect — испорченные, expiry — срок годности
    val rows = session.rows
    // день сеанса закончился — сеанс закрыт: новые товары в него добавлять нельзя (сканировать, искать, вставлять, считать)
    fun lockedNow() = ScanLog.dayKey(session.createdAt) != ScanLog.dayKey(System.currentTimeMillis())
    val locked = lockedNow()
    LaunchedEffect(receiver) { session.receiver = receiver }
    var addTick by remember { mutableIntStateOf(0) }
    var focusTarget by remember { mutableStateOf<ItemRow?>(null) }
    var showDialog by remember { mutableStateOf(false) }
    var showRecon by remember { mutableStateOf(false) }
    var showCmp by remember { mutableStateOf(false) }
    var showCheck by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    // данные шапки из вставки (отправитель / заказ / время)
    var metaSender by session::sender
    var metaOrder by session::order
    var metaStamp by session::stamp
    var metaAt by session::metaAt
    val clipboard = LocalClipboardManager.current
    // разгрузка, к которой привязан этот приём (машина, время привоза, EB, Lieferant)
    remember { UnloadStore.load(ctx) }
    var linkedUnload by session::linkedUnload
    var pickUnload by remember { mutableStateOf(false) }
    // заказ из вставки совпал с EB разгрузки — привязываем сами
    LaunchedEffect(metaOrder) {
        if (linkedUnload == null && metaOrder.isNotBlank()) {
            val eb = Ai.latinOrder(metaOrder)
            UnloadStore.items.firstOrNull { u -> u.allDocs().any { d -> d.eb.isNotBlank() && d.eb.equals(eb, true) } }?.let { linkedUnload = it.id }
        }
    }

    var showDoc by remember { mutableStateOf(false) }
    var showDayDocs by remember { mutableStateOf(false) }
    // подсчёт сканером: код → строка или +1; название с сайта подтягивается в фоне
    val counter = session.counter
    // «Фото документа»: скан накладной → ИИ → плановые количества (скрыты до скана товара)
    val startDoc = rememberDocScannerFor { uri -> session.recognizeDoc(ctx, uri) }
    // «Скан накладной»: сразу камера документа; после «Далее» скан сохраняется в документы дня и показывается уведомление
    val startInvoiceScan = rememberDocScannerFor { uri ->
        kotlin.concurrent.thread {
            val saved = try {
                val pdf = ScanFix.fix(ctx, uri)
                val db = ProductDb.get(ctx)
                val name = Media.importUri(ctx, pdf, db, "IN")
                Media.uploadPending(ctx, db)
                if (name != null) { DayDocs.add(ctx, name, receiver); true } else false
            } catch (e: Exception) { false }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(
                    ctx.applicationContext, if (saved) "Документ сохранён" else "Документ не сохранён", android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
    }
    // плановые количества (накладная / сайт) подставляются в строки при скане, при появлении названия и при загрузке плана
    LaunchedEffect(rows.size, session.docPlan.size, session.sitePlan.size, counter.searching.size) { session.refreshPlans() }
    // пока окно открыто, страница сайта (через неё идут запросы по штрих-коду) не должна «засыпать» или отсутствовать
    DisposableEffect(Unit) {
        CoglasWeb.ensure(ctx)
        ctx.pgActivity()?.let { CoglasWeb.hold(it) }
        onDispose { CoglasWeb.release() }
    }
    // раз в минуту будим страницу; пока есть строки «сайт не ответил» — сами проверяем их каждые 12 секунд
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            CoglasWeb.wake()
        }
    }
    LaunchedEffect(counter.offline.size) {
        while (counter.offline.isNotEmpty()) {
            delay(12_000)
            CoglasWeb.wake()
            counter.recheck(onlyOffline = true)
            delay(20_000)
        }
    }
    // внешний Bluetooth-сканер: коды идут прямо в подсчёт (пока открыто это окно)
    DisposableEffect(Unit) {
        val h: (String) -> Unit = { c -> if (!lockedNow()) counter.onScan(c, external = true) }
        BtScan.handler = h
        BtScan.lenient = true
        onDispose { if (BtScan.handler === h) { BtScan.handler = null; BtScan.lenient = false } }
    }
    // сканер, который «печатает» в строку поиска: быстрые символы подряд = код
    val typeBurst = remember { longArrayOf(0L, 0L) } // [время последнего символа, символов подряд «быстро»]
    LaunchedEffect(query) {
        if (typeBurst[1] >= 4L) {
            delay(150)
            val burst = typeBurst[1] >= 4L
            typeBurst[1] = 0L
            val code = query.trim()
            if (burst && manualLooksLikeBarcode(code)) { query = ""; counter.onScan(code, external = true) }
        }
    }

    // номер палеты / коробки набран руками (4+ цифр, не штрих-код товара): через секунду без ввода сам спрашивает сайт и берёт товары палеты
    LaunchedEffect(query) {
        val c = query.trim()
        if (c.length < 4 || !c.all { it.isDigit() } || c.length in listOf(8, 12, 13, 14)) return@LaunchedEffect
        delay(1000)
        if (lockedNow()) return@LaunchedEffect
        counter.onScan(c, external = false, palletOnly = true, done = { ok -> if (ok && query.trim() == c) query = "" }, quiet = true)
    }

    fun addRow(p: Product) {
        val existing = rows.firstOrNull { it.productId == p.id }
        if (existing != null) {
            focusTarget = existing
        } else {
            rows.add(ItemRow(p.name, "", extra = true, productId = p.id).also { r -> r.barcode = p.barcode })
            focusTarget = null
        }
        addTick++
    }

    // вставка из ИИ / Excel: текст с меткой #LAGER — товары попадают в список, дальше их считают тапами
    fun importAi(text: String) {
        val res = AiImport.parse(text)
        if (res == null) {
            message = "Не удалось разобрать текст"
            return
        }
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                res.items.map { it to (db.findByName(it.name) ?: if (it.barcode.isNotBlank()) db.findByBarcode(it.barcode) else null) }
            }
            var added = 0
            for ((it, p) in found) {
                val same = rows.firstOrNull { r ->
                    (p != null && r.productId == p.id) || r.name.trim().equals(it.name.trim(), true)
                }
                if (same != null) {
                    val sum = (normalizeQty(same.qty).toDoubleOrNull() ?: 0.0) + (it.qty.toDoubleOrNull() ?: 0.0)
                    same.qty = cleanQty(sum.toString())
                } else {
                    rows.add(ItemRow(it.name, it.qty, productId = p?.id ?: "").also { r -> r.barcode = it.barcode.ifBlank { p?.barcode ?: "" } })
                    added++
                }
            }
            if (res.sender.isNotBlank()) metaSender = res.sender
            if (res.order.isNotBlank()) metaOrder = res.order
            if (res.stamp.isNotBlank()) { metaStamp = res.stamp; metaAt = res.receivedAt }
            focusTarget = null
            addTick++
            message = buildString {
                append("В список добавлено позиций: $added")
                if (res.zeroLines.isNotEmpty()) append(" · пропущено с количеством 0: ${res.zeroLines.size}")
                if (res.badLines.isNotEmpty()) append(" · не разобрано строк: ${res.badLines.size}")
            }
        }
    }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { Media.uploadPending(ctx, db) }
        Cloud.runProducts(db, sync, false)
    }
    LaunchedEffect(query, sync.version) {
        suggestions = if (query.isBlank()) emptyList()
        else withContext(Dispatchers.IO) { db.search(query, 8) }
    }

    // сайт stroeh.de по названию и артикулу; совпал артикул с каталогом — одна подсказка с одним именем
    val siteSug = rememberSiteSuggest(query, suggestions)

    // товар только с сайта: строка в списке с названием и артикулом со страницы товара
    fun addSite(sg: Suggest) {
        scope.launch {
            val info = SiteSearch.infoOf(ctx, sg)
            val name = (info?.name ?: "").ifBlank { sg.hit?.name.orEmpty() }.trim()
            if (name.isEmpty()) return@launch
            val known = withContext(Dispatchers.IO) { db.findByName(name) }
            if (known != null) { addRow(known); return@launch }
            val existing = rows.firstOrNull { it.name.trim().equals(name, true) }
            if (existing != null) focusTarget = existing
            else {
                rows.add(ItemRow(name, "", extra = true).also { r -> r.article = info?.article.orEmpty() })
                focusTarget = null
            }
            addTick++
        }
    }

    if (scanning) {
        ScannerScreen(prefs = prefs, onResult = { counter.onScan(it); scanning = false }, onClose = { scanning = false })
        return
    }

    val sessionDay = ScanLog.dayKey(session.createdAt)
    val dayInvoices = DayDocs.items.count { it.day == sessionDay }
    BackHandler(onBack = onBack)
    BackHandler(enabled = showCheck) { showCheck = false }
    if (showDayDocs) {
        // накладные дня одним документом: все листы подряд, пролистывание сверху вниз (направление меняется в шапке просмотра)
        DocViewerScreen(DayDocs.items.filter { it.day == sessionDay }.sortedBy { it.addedAt }.map { it.file }) { showDayDocs = false }
        return
    }
    if (showCheck) {
        ManualCheckScreen(session, receiver, onBack = { showCheck = false }, onRecon = { showRecon = true }, onSave = { showDialog = true })
    } else Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // кнопки «Назад» сверху нет: назад — системной кнопкой телефона (BackHandler ниже)
            Text(session.title(), style = MaterialTheme.typography.titleMedium, maxLines = 1, modifier = Modifier.weight(1f))
            if (SHOW_DOC_BUTTON && !locked) {
                Spacer(Modifier.width(6.dp))
                FilledTonalButton(
                    onClick = { showDoc = true },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    modifier = Modifier.height(34.dp)
                ) { Text("Документ", style = MaterialTheme.typography.labelMedium) }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (!locked) SearchBar(
            query = query,
            onChange = { v ->
                if (AiImport.looksLike(v)) {
                    // вставлен текст с меткой #LAGER — сразу кладём товары в список
                    query = ""
                    importAi(v)
                } else {
                    val now = android.os.SystemClock.uptimeMillis()
                    val added = v.length - query.length
                    if (added > 0) {
                        typeBurst[1] = if (added >= 4 || now - typeBurst[0] < 40L) typeBurst[1] + added else added.toLong()
                        typeBurst[0] = now
                    } else typeBurst[1] = 0L
                    query = v
                }
            },
            onScan = { scanning = true },
            placeholder = "Поиск",
            multilinePaste = true,
            // номер палеты или коробки, набранный руками: Enter — проверить на сайте (InfoScan) и принять товары по тому же алгоритму, что и скан
            onSubmit = {
                val c = query.trim()
                if (c.length >= 4 && c.all { it.isDigit() }) counter.onScan(c, external = false, palletOnly = true) { ok -> if (ok) query = "" }
            }
        )
        if (message.isNotBlank()) {
            Text(message, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
        } else if (sync.text.isNotBlank() && (sync.busy || suggestions.isEmpty())) {
            Text(sync.text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
        }

        if (siteSug.items.isNotEmpty()) {
            Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Column {
                    siteSug.items.forEachIndexed { i, sg ->
                        SuggestRow(sg, onClick = {
                            val p = sg.product
                            if (p != null) {
                                scope.launch(Dispatchers.IO) { SiteSearch.bind(ctx, sg) }
                                addRow(p)
                            } else addSite(sg)
                            query = ""
                            message = ""
                        })
                        if (i < siteSug.items.lastIndex) HorizontalDivider()
                    }
                    SiteBusyLine(siteSug.busy)
                }
            }
        } else if (query.isNotBlank() && siteSug.busy) {
            SiteBusyLine(true)
        } else if (query.isNotBlank() && !sync.busy) {
            Text("Ничего не найдено", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        }

        Spacer(Modifier.height(12.dp))
        if (counter.unresolved > 0) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    buildString {
                        if (counter.unknown.isNotEmpty()) append("Нет в системе: ${counter.unknown.size}")
                        if (counter.offline.isNotEmpty()) { if (isNotEmpty()) append(" · "); append("Сайт не ответил: ${counter.offline.size}") }
                    },
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f)
                )
                OutlinedButton(onClick = { CoglasWeb.wake(); counter.recheck() }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)) {
                    Text("Проверить снова")
                }
            }
            if (counter.offline.isNotEmpty() && counter.lastError.isNotBlank()) {
                Text(counter.lastError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 2)
            }
            Spacer(Modifier.height(4.dp))
        }
        // обычный список (без барабана): тап +1, тап по числу — барабан с вибрацией, голосом и числом на экране
        CountWheelList(
            rows = rows,
            editable = !locked,
            // до 10 позиций — обычный список без повторов; с 11-й позиции включается барабан (бесконечная прокрутка)
            plain = locked || rows.size <= MANUAL_DRUM_FROM,
            modifier = Modifier.weight(1f),
            addTick = addTick,
            emptyText = "",
            uniformRows = true,
            drumTotal = true,
            showSearch = false,
            nameMode = true, // тот же барабан, что и в «Приём по имени» (распознавание, Excel, «Поделиться»)
            focusTarget = focusTarget,
            extraLabel = "",
            jumpTo = counter.jumpTo, jumpTick = counter.jumpTick,
            rowTint = { counter.tintFor(it) },
            expiryHint = false,
            planFactOf = { r -> counter.productRows(r).sumOf { parseQ(it.fact) } },
            onSplit = { r -> counter.splitRow = r }
        )
        // накладные, отсканированные в день этого приёма: кнопки внизу экрана, список над ними просто прокручивается
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!locked) FilledTonalButton(
                onClick = startInvoiceScan,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.weight(1f).height(44.dp)
            ) { Text("Скан накладной", maxLines = 1) }
            OutlinedButton(
                onClick = {
                    if (dayInvoices == 0) android.widget.Toast.makeText(ctx, "Накладных за этот день нет", android.widget.Toast.LENGTH_SHORT).show()
                    else showDayDocs = true
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.weight(1f).height(44.dp)
            ) { Text(when (dayInvoices) { 0 -> "Накладные"; 1 -> "Накладная"; else -> "Накладные · $dayInvoices" }, maxLines = 1) }
        }
        // «Далее» убрано: приём сам уходит в базу раз в 5 минут (ManualHolder.autoSave), а сверка и итоговое сохранение — в «Прочее → Сверка товаров»
    }

    ManualCounterUi(counter, rows)

    if (showDoc) {
        val luNow = linkedUnload?.let { UnloadStore.get(it) }
        ManualDocDialog(
            session,
            unloadText = if (luNow == null) "Привязать разгрузку" else unloadLine(luNow),
            onScanDoc = startDoc,
            onPickUnload = { pickUnload = true },
            onDismiss = { showDoc = false }
        )
    }

    if (showCmp) CompareDialog(session, onDismiss = { showCmp = false })

    if (showRecon) {
        ReconcileDialog(
            rows = rows,
            initialEb = metaOrder.ifBlank { linkedUnload?.let { UnloadStore.get(it)?.eb }.orEmpty() },
            onDismiss = { showRecon = false },
            onOrder = { n -> if (metaOrder.isBlank()) metaOrder = n }
        )
    }

    if (pickUnload) {
        UnloadPickDialog(
            onDismiss = { pickUnload = false },
            onClear = { linkedUnload = null; pickUnload = false },
            onPick = { uid ->
                linkedUnload = uid
                pickUnload = false
                // номер заказа в приём подтягивается из EB разгрузки, если свой ещё не указан
                UnloadStore.get(uid)?.let { u -> if (metaOrder.isBlank() && u.eb.isNotBlank()) metaOrder = u.eb }
            }
        )
    }

    if (showDialog) {
        SaveReceiptDialog(
            initialSender = metaSender,
            initialOrder = metaOrder,
            onDismiss = { showDialog = false },
            onSave = { sender, order, photos, invoices ->
                val now = System.currentTimeMillis()
                fun q(x: String) = normalizeQty(x).ifEmpty { "0" }
                val items = rows
                    .filter { !(it.extra && (normalizeQty(it.fact).toDoubleOrNull() ?: 0.0) <= 0.0) }
                    .map {
                        ReceiptItem(
                            it.productId, it.name.trim(), q(it.fact),
                            if (it.extra) "" else q(it.qty),
                            normalizeQty(it.defect).let { dft -> if ((dft.toDoubleOrNull() ?: 0.0) > 0.0) dft else "" },
                            it.expiry.trim(), it.barcode.trim()
                        )
                    }
                val r = Receipt(
                    id = UUID.randomUUID().toString(),
                    sender = sender.trim(), orderNo = order.trim(), receivedAt = metaAt ?: now, receiver = receiver,
                    items = items,
                    photos = (photos + rows.flatMap { it.defectPhotos }).distinct(), invoices = invoices, updatedAt = now, stamp = metaStamp
                )
                scope.launch(Dispatchers.IO) {
                    Cloud.saveReceipt(db, r)
                    Media.uploadPending(ctx, db)
                }
                linkedUnload?.let { UnloadStore.linkReceipt(ctx, it, r.id) }
                linkedUnload = null
                showDialog = false
                // сеанс закрыт: удаляется из списка, окно возвращается к списку сеансов
                android.widget.Toast.makeText(ctx.applicationContext, "Приём сохранён: ${fmtTime(now)}", android.widget.Toast.LENGTH_LONG).show()
                ManualHolder.remove(ctx, session)
            }
        )
    }
}

/**
 * «Прочее → Сверка товаров»: сегодняшний приём вручную — таблица «накладная / сайт / посчитано», PDF, сверка с сайтом
 * и итоговое сохранение (закрывает сеанс; обычно хватает автосохранения, оно идёт само раз в 5 минут).
 */
@Composable
fun ManualCheckWindow(receiver: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    BackHandler(onBack = onBack)
    remember { UnloadStore.load(ctx); 0 }
    val todayKey = ScanLog.dayKey(System.currentTimeMillis())
    val s = ManualHolder.sessions.firstOrNull { !it.removed && ScanLog.dayKey(it.createdAt) == todayKey }
    if (s == null) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Text("Сверка товаров", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(12.dp))
            Text("Сегодня приём ещё не начат: откройте «Приём товаров» и начните считать.", style = MaterialTheme.typography.bodyMedium)
        }
        return
    }
    var showRecon by remember { mutableStateOf(false) }
    var showDialog by remember { mutableStateOf(false) }
    ManualCheckScreen(s, receiver, onBack = onBack, onRecon = { showRecon = true }, onSave = { showDialog = true })
    if (showRecon) {
        ReconcileDialog(
            rows = s.rows,
            initialEb = s.order.ifBlank { s.linkedUnload?.let { UnloadStore.get(it)?.eb }.orEmpty() },
            onDismiss = { showRecon = false },
            onOrder = { n -> if (s.order.isBlank()) s.order = n }
        )
    }
    if (showDialog) {
        SaveReceiptDialog(
            initialSender = s.sender,
            initialOrder = s.order,
            onDismiss = { showDialog = false },
            onSave = { sender, order, photos, invoices ->
                showDialog = false
                saveManualSession(ctx, s, receiver, sender, order, photos, invoices)
                onBack()
            }
        )
    }
}

/** Итоговое сохранение приёма: id приёмки = id сеанса (та же запись, что и автосохранение), сеанс закрывается. */
private fun saveManualSession(
    ctx: android.content.Context, session: ManualSession, receiver: String,
    sender: String, order: String, photos: List<String>, invoices: List<String>
) {
    val app = ctx.applicationContext
    val db = ProductDb.get(app)
    val now = System.currentTimeMillis()
    fun q(x: String) = normalizeQty(x).ifEmpty { "0" }
    val rows = session.rows.toList()
    val items = rows
        .filter { !(it.extra && (normalizeQty(it.fact).toDoubleOrNull() ?: 0.0) <= 0.0) }
        .map {
            ReceiptItem(
                it.productId, it.name.trim(), q(it.fact),
                if (it.extra) "" else q(it.qty),
                normalizeQty(it.defect).let { dft -> if ((dft.toDoubleOrNull() ?: 0.0) > 0.0) dft else "" },
                it.expiry.trim(), it.barcode.trim()
            )
        }
    val r = Receipt(
        id = session.id,
        sender = sender.trim(), orderNo = order.trim(), receivedAt = session.metaAt ?: session.createdAt, receiver = receiver,
        items = items,
        photos = (photos + rows.flatMap { it.defectPhotos }).distinct(), invoices = invoices, updatedAt = now, stamp = session.stamp
    )
    ManualHolder.scope.launch(Dispatchers.IO) {
        Cloud.saveReceipt(db, r, auto = true)
        Media.uploadPending(app, db)
    }
    session.linkedUnload?.let { UnloadStore.linkReceipt(app, it, r.id) }
    session.linkedUnload = null
    android.widget.Toast.makeText(app, "Приём сохранён: ${fmtTime(now)}", android.widget.Toast.LENGTH_LONG).show()
    ManualHolder.remove(app, session)
}

@Composable
private fun SaveReceiptDialog(
    initialSender: String = "",
    initialOrder: String = "",
    onDismiss: () -> Unit,
    onSave: (String, String, List<String>, List<String>) -> Unit
) {
    val ctx = LocalContext.current
    val db = remember { ProductDb.get(ctx) }
    val scope = rememberCoroutineScope()
    var sender by remember { mutableStateOf(initialSender) }
    var order by remember { mutableStateOf(initialOrder) }
    val photos = remember { mutableStateListOf<String>() }
    val invoices = remember { mutableStateListOf<String>() }

    fun cancel() {
        val all = photos.toList() + invoices.toList()
        scope.launch(Dispatchers.IO) { Media.discard(ctx, db, all) }
        onDismiss()
    }

    AlertDialog(
        onDismissRequest = { cancel() },
        title = { Text("Данные приёма") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(sender, { sender = it }, label = { Text("Имя отправителя") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(order, { order = it }, label = { Text("Номер заказа") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("Фото товара", style = MaterialTheme.typography.titleSmall)
                MediaStrip(photos) { photos.remove(it) }
                MediaButtons(kind = "RC", allowFile = false) { photos.add(it) }
                Text("Накладные (фото или файл)", style = MaterialTheme.typography.titleSmall)
                MediaStrip(invoices) { invoices.remove(it) }
                MediaButtons(kind = "IN", allowFile = true) { invoices.add(it) }
                Text("Время приёма сохранится автоматически", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Button(onClick = { onSave(sender, order, photos.toList(), invoices.toList()) }) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = { cancel() }) { Text("Отмена") } }
    )
}

/** Поисковая строка в стиле Google: скруглённая, невысокая, сканер справа внутри. */
@Composable
fun SearchBar(
    query: String,
    onChange: (String) -> Unit,
    onScan: () -> Unit,
    placeholder: String = "Артикул, название или штрих-код",
    /** true — поле принимает вставку из нескольких строк (приём из ИИ); выглядит так же, Enter не делает перенос */
    multilinePaste: Boolean = false,
    /** Enter / «Поиск» на клавиатуре */
    onSubmit: (() -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    placeholder,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onChange,
                singleLine = !multilinePaste,
                maxLines = if (multilinePaste) 1 else Int.MAX_VALUE,
                keyboardOptions = if (multilinePaste || onSubmit != null) KeyboardOptions(imeAction = ImeAction.Search) else KeyboardOptions.Default,
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { onSubmit?.invoke() }),
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (query.isNotEmpty()) {
            TextButton(onClick = { onChange("") }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("✕") }
        }
        IconButton(onClick = onScan) { BarcodeScannerIcon() }
    }
}
