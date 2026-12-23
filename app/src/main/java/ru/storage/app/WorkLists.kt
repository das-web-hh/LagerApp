package ru.storage.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/*
 * Окна «Заказы» и «Накладные» на вкладке «Работа» (новые, с нуля):
 *  — сверху строка поиска, внутри неё кнопка сканера штрихкодов; отсканированный код вставляется в строку поиска;
 *  — под строкой поиска список заказов / накладных, как его показывает сайт COGLAS.
 * Список берётся прямо у сайта (общая сессия входа), поиск по тексту делает сам сайт.
 */
object WorkLists {
    private const val ORDERS = "GoodsInOrder.Forms.GoodsInOrderList.LayoutItems.GoodsInOrderList.Actions.Search"
    private const val NOTES = "DeliveryNote.Forms.DeliveryNoteList.LayoutItems.DeliveryNoteList.Actions.Search"

    class St {
        var items by mutableStateOf<List<JSONObject>>(emptyList())
        var total by mutableIntStateOf(0)
        var busy by mutableStateOf(false)
        var err by mutableStateOf("")
        var query by mutableStateOf("")
        /** Текст, по которому показан результат поиска сайта; "" — показан обычный список. */
        var searched by mutableStateOf("")
        var searching by mutableStateOf(false)
        var searchErr by mutableStateOf("")
        var autoTries = 0
        /** Открытая запись (заказ / накладная): сверху поиск со сканером, снизу её позиции. */
        var detail by mutableStateOf<Detail?>(null)
    }

    class Detail(val id: Long, val title: String) {
        var header by mutableStateOf<List<Pair<String, String>>>(emptyList())
        var items by mutableStateOf<List<JSONObject>>(emptyList())
        var total by mutableIntStateOf(0)
        var busy by mutableStateOf(false)
        var err by mutableStateOf("")
        var query by mutableStateOf("")
    }

    private val map = HashMap<String, St>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun st(kind: String): St = map.getOrPut(kind) { St() }
    private fun action(kind: String) = if (kind == "orders") ORDERS else NOTES
    fun de(kind: String) = if (kind == "orders") "Bestellungen" else "Lieferscheine"
    fun ru(kind: String) = if (kind == "orders") "Заказы" else "Накладные"

    /** Отсканированный код попадает в строку поиска. */
    fun setQuery(kind: String, code: String) {
        val s = st(kind)
        val d = s.detail
        if (d != null) d.query = code.trim() else s.query = code.trim()
    }

    fun closeDetail(kind: String) { st(kind).detail = null }

    private fun base(kind: String) = if (kind == "orders") "GoodsInOrder.Forms.GoodsInOrder.LayoutItems" else "DeliveryNote.Forms.DeliveryNote.LayoutItems"

    fun openDetail(kind: String, id: Long, title: String) {
        val d = Detail(id, title)
        // код из строки поиска списка (отсканировали, нашлись заказы / накладные) сразу встаёт в поиск открытой записи — один раз, при открытии;
        // дальнейшие сканы в открытом окне, как и раньше, заменяют содержимое строки новым кодом
        d.query = st(kind).query.trim()
        st(kind).detail = d
        loadDetail(kind, d)
    }

    fun reloadDetail(kind: String) { st(kind).detail?.let { loadDetail(kind, it) } }

    /** Те же запросы, что шлёт сайт при открытии записи: шапка (Read) и позиции (Positions.Actions.Search). */
    private fun loadDetail(kind: String, d: Detail) {
        if (d.busy) return
        d.busy = true
        d.err = ""
        scope.launch {
            try {
                val b = base(kind)
                try {
                    val details = if (kind == "orders") "GoodsInOrderDetails" else "DeliveryNoteDetails"
                    val txt = CoglasData.call("$b.$details.Actions.Read", JSONObject().put("Id", d.id).toString(), retry = true)
                    JSONObject(txt).optJSONObject("Result")?.let { d.header = CgList.flat(it) }
                } catch (x: CgError) {
                    if (x.needSite) throw x
                }
                val all = ArrayList<JSONObject>()
                var skip = 0
                var total = 0
                while (true) {
                    val sr = JSONObject()
                        .put("SortConfigurationKey", if (kind == "orders") "GoodsInOrder.SortConfigurations.Number" else JSONObject.NULL)
                        .put("PropertyFilters", JSONArray())
                        .put("InvertSorting", false)
                        .put("CancelSearchRequestIfAbortedByClient", true)
                        .put("Skip", skip)
                        .put("Top", 100)
                    val body = JSONObject().put("SearchRequest", sr).put("ParentId", d.id)
                    if (kind == "orders") body.put("AddOverdeliveryWarning", true).put("AddSinglePartRequirements", true).put("AddStockQualificationsRequiredFields", true)
                    val txt = CoglasData.call("$b.Positions.Actions.Search", body.toString(), retry = true)
                    val pr = JSONObject(txt).optJSONObject("PageResult")
                    val arr = pr?.optJSONArray("Items")
                    total = pr?.optInt("Total") ?: 0
                    var got = 0
                    if (arr != null) for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { all.add(it); got++ }
                    skip += got
                    if (got <= 0 || skip >= total || skip >= 500) break
                }
                d.items = all
                d.total = total
            } catch (x: CgError) {
                d.err = x.message ?: "Ошибка"
            } catch (x: Exception) {
                d.err = "Не удалось разобрать ответ сайта"
            } finally {
                d.busy = false
            }
        }
    }

    // ---- позиция: заголовок и строка под ним (артикул · название; количество, EAN, MHD, статус)
    private fun statusOf(calc: JSONObject?): String {
        val k = when (val raw = calc?.opt("Status")) {
            is JSONObject -> raw.optString("Key")
            is String -> raw
            else -> ""
        }
        return CoglasData.statusRu(k.substringAfterLast('.'))
    }

    private fun artOf(p: JSONObject): JSONObject? = p.optJSONObject("Calculated")?.optJSONObject("Article") ?: p.optJSONObject("Article")

    fun gtinOf(p: JSONObject): String = artOf(p)?.optString("GTIN").orEmpty()
    fun articleOf(p: JSONObject): String = artOf(p)?.optString("Number").orEmpty().trim()

    /** Имя поставщика записи списка (без слова «Lieferant»); пусто, если сайт его не прислал. */
    private fun supplierOf(f: List<Pair<String, String>>): String =
        f.firstOrNull { it.first == "Supplier.Name1" || it.first.endsWith(".Supplier.Name1") }?.second.orEmpty().trim()

    /** Первая строка записи списка: имя поставщика; нет имени — как раньше (номер EB). */
    fun rowTitle(f: List<Pair<String, String>>): String = supplierOf(f).ifEmpty { CgList.titleOf(f) }

    /** Вторая строка: номер EB и после него дата создания. Нет имени поставщика — как раньше. */
    fun rowSub(f: List<Pair<String, String>>): String {
        if (supplierOf(f).isEmpty()) return CgList.subOf(f)
        val eb = CgList.titleOf(f)
        val date = f.firstOrNull { it.first.substringAfterLast('.') == "CreationDate" }?.second.orEmpty()
        return listOf(eb, date).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    /** Ключ позиции для галочек: Id записи, а если его нет — артикул + штрихкод. */
    fun posKey(p: JSONObject): String {
        val id = p.optLong("Id")
        return if (id != 0L) id.toString() else posTitle(p) + "|" + gtinOf(p)
    }

    /** Количество позиции из списка, не меньше 1. */
    fun qtyOf(p: JSONObject): Int {
        if (!p.has("Quantity") || p.isNull("Quantity")) return 1
        val q = p.optDouble("Quantity")
        return if (q.isNaN() || q < 1.0) 1 else Math.round(q).toInt()
    }

    fun posTitle(p: JSONObject): String {
        val a = artOf(p)
        val t = listOf(a?.optString("Number").orEmpty(), a?.optString("Name").orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")
        return t.ifEmpty { CgList.titleOf(CgList.flat(p)) }
    }

    fun posSub(p: JSONObject): String {
        val parts = ArrayList<String>()
        if (p.has("Quantity") && !p.isNull("Quantity")) {
            val q = p.optDouble("Quantity")
            parts.add(if (q == Math.floor(q)) q.toLong().toString() else q.toString())
        }
        val g = gtinOf(p)
        if (g.isNotEmpty()) parts.add("EAN $g")
        val e = p.optString("ExpirationDate")
        if (e.length >= 10 && e[4] == '-') parts.add("MHD " + e.substring(8, 10) + "." + e.substring(5, 7) + "." + e.substring(0, 4))
        val st = statusOf(p.optJSONObject("Calculated"))
        if (st.isNotEmpty()) parts.add(st)
        return parts.joinToString(" · ")
    }

    /** Обычный список (без поиска): первые 30, потом «Показать ещё». */
    fun load(kind: String, more: Boolean = false) {
        val s = st(kind)
        if (s.busy) return
        s.busy = true
        s.err = ""
        val skip = if (more) s.items.size else 0
        scope.launch {
            try {
                val body = JSONObject().put(
                    "SearchRequest", JSONObject()
                        .put("SortConfigurationKey", JSONObject.NULL)
                        .put("PropertyFilters", JSONArray())
                        .put("InvertSorting", false)
                        .put("CancelSearchRequestIfAbortedByClient", true)
                        .put("Skip", skip)
                        .put("Top", 30)
                ).toString()
                val txt = CoglasData.call(action(kind), body, retry = true)
                val pr = JSONObject(txt).optJSONObject("PageResult")
                val arr = pr?.optJSONArray("Items")
                val got = ArrayList<JSONObject>()
                if (arr != null) for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { got.add(it) }
                s.total = pr?.optInt("Total") ?: got.size
                s.items = if (more) s.items + got else got
                s.searched = ""
                s.searchErr = ""
            } catch (x: CgError) {
                s.err = x.message ?: "Ошибка"
            } catch (x: Exception) {
                s.err = "Не удалось разобрать ответ сайта"
            } finally {
                s.busy = false
            }
        }
    }

    private fun has(o: Any?, v: String): Boolean = when (o) {
        is JSONObject -> o.keys().asSequence().any { has(o.opt(it), v) }
        is JSONArray -> (0 until o.length()).any { has(o.opt(it), v) }
        is String -> o == v
        else -> false
    }

    private fun subst(o: Any?, old: String, new: String): Any? = when (o) {
        is JSONObject -> JSONObject().also { r -> o.keys().forEach { k -> r.put(k, subst(o.opt(k), old, new)) } }
        is JSONArray -> JSONArray().also { r -> for (i in 0 until o.length()) r.put(subst(o.opt(i), old, new)) }
        is String -> if (o == old) new else o
        else -> o
    }

    /**
     * Поиск. Как только приложение один раз увидело, какой запрос сайт шлёт при поиске по тексту, дальше оно шлёт такой же
     * запрос само (быстро, без сайта). Пока такого образца нет, поиск делается через строку поиска сайта.
     */
    fun search(kind: String, text: String, ctx: android.content.Context) {
        val s = st(kind)
        s.searching = true
        s.searchErr = ""
        val prefs = ctx.getSharedPreferences("coglas_tr", android.content.Context.MODE_PRIVATE)
        val tpl = prefs.getString("search_body_work-$kind", "") ?: ""
        val old = prefs.getString("search_text_work-$kind", "") ?: ""
        scope.launch {
            var done = false
            if (tpl.isNotEmpty() && old.isNotEmpty()) {
                try {
                    val t = JSONObject(tpl)
                    if (has(t, old)) {
                        val body = subst(t, old, text) as JSONObject
                        body.optJSONObject("SearchRequest")?.put("Skip", 0)?.put("Top", 30)
                        val txt = CoglasData.call(action(kind), body.toString(), retry = true)
                        val pr = JSONObject(txt).optJSONObject("PageResult")
                        val arr = pr?.optJSONArray("Items")
                        val got = ArrayList<JSONObject>()
                        if (arr != null) for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { got.add(it) }
                        s.items = got
                        s.total = pr?.optInt("Total") ?: got.size
                        s.searched = text
                        s.searching = false
                        done = true
                    }
                } catch (x: Exception) {
                    done = false
                }
            }
            if (!done) siteSearch(kind, text)
        }
    }

    private fun siteSearch(kind: String, text: String) {
        val s = st(kind)
        CoglasWeb.siteSearch("work-$kind", de(kind), ru(kind), text) { ok, resp, err ->
            s.searching = false
            if (!ok) { s.searchErr = err; return@siteSearch }
            try {
                val pr = JSONObject(resp).optJSONObject("PageResult")
                val arr = pr?.optJSONArray("Items")
                val got = ArrayList<JSONObject>()
                if (arr != null) for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { got.add(it) }
                s.items = got
                s.total = pr?.optInt("Total") ?: got.size
                s.searched = text
            } catch (x: Exception) {
                s.searchErr = "Не удалось разобрать ответ сайта"
            }
        }
    }

    fun reload(kind: String, ctx: android.content.Context) {
        val s = st(kind)
        val q = s.query.trim()
        if (q.isEmpty()) load(kind) else search(kind, q, ctx)
    }
}

@Composable
fun WorkListScreen(kind: String, onScan: () -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { OrderScan.init(ctx) }
    val d = WorkLists.st(kind).detail
    var dlg by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        // верхняя строка: шестерёнка с выключателем «Автоматика заказов»
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (OrderScan.enabled) "Автоматика заказов: включена" else "Автоматика заказов: выключена",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { dlg = true }) { Icon(Icons.Default.Settings, contentDescription = "Автоматика заказов") }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (d != null) WorkDetailScreen(kind, d, onScan) else WorkListMain(kind, onScan)
            if (d != null && OrderScan.enabled) BigScanCount()
        }
    }
    if (dlg) {
        AlertDialog(
            onDismissRequest = { dlg = false },
            confirmButton = { TextButton(onClick = { dlg = false }) { Text("Закрыть") } },
            title = { Text("Автоматика заказов") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Включить", fontSize = 16.sp, modifier = Modifier.weight(1f))
                        Switch(checked = OrderScan.enabled, onCheckedChange = { OrderScan.setEnabled(ctx, it) })
                    }
                    Text(
                        "Когда включено, скан в открытом заказе или накладной сам находит товар на сайте и отмечает его галочкой. " +
                            "Кнопку «Провести» приложение никогда не нажимает. Когда выключено, всё работает как раньше: код попадает в строку поиска.",
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        )
    }
}

/** Состояние автоматики под строкой поиска: что делает, плашка скана, предупреждения, кнопка «Отсканировано». */
@Composable
private fun ScanPanel(s: OrderScan.Sess, picks: List<Pair<String, Int>> = emptyList(), onPicksUsed: () -> Unit = {}) {
    var list by remember { mutableStateOf(false) }
    // окно закрыли, пока мини-окно «Новая накладная» ждало ответа: форму на сайте закрываем кнопкой «Отмена», накладная не создаётся
    androidx.compose.runtime.DisposableEffect(s) {
        onDispose { if (s.noteAsk) { s.noteCancel = true; s.noteAsk = false } }
    }
    LaunchedEffect(s.bannerTick) {
        val t = s.bannerTick
        if (t > 0) {
            kotlinx.coroutines.delay(5000)
            if (s.bannerTick == t) s.banner = ""
        }
    }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (s.busy.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("  " + s.busy, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (s.banner.isNotEmpty()) Text(s.banner, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary)
        if (s.warn.isNotEmpty()) Text(s.warn, fontSize = 13.sp, color = Color(0xFFB26A00))
        if (s.error.isNotEmpty()) Text(s.error, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
        if (s.noteBusy.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("  " + s.noteBusy + " Не закрывайте окно.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (s.noteDone.isNotEmpty()) Text(s.noteDone, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Color(0xFF2E7D32))
        if (s.noteError.isNotEmpty()) Text(s.noteError, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
        OutlinedButton(onClick = { list = true }, modifier = Modifier.fillMaxWidth()) {
            Text("Отсканировано: ${s.total()} шт. · товаров: ${s.items.size}")
        }
        // одна кнопка вместо двух: «Заказы» — нажимает «Добавить накладную … (поз.)» и после открытия формы показывает мини-окно;
        // «Накладные» — отмечает запомненные товары и нажимает «Ручное оприходование (поз.)»;
        // если на сайте уже открыто «Оприходование», «Приход товара» или форма позиции — просто открывает окно приложения
        val rctx = LocalContext.current
        SkippedButton(Modifier.fillMaxWidth())
        Button(
            onClick = {
                if (s.kind == "orders") {
                    if (picks.isNotEmpty()) { OrderScan.receiveSelected(rctx, s, picks); onPicksUsed() }
                    else OrderNote.press(rctx, s)
                } else {
                    // «Накладные»: «Далее» = нажать на сайте «Ручное оприходование (поз.)» и открыть следующее окно
                    if (picks.isNotEmpty()) { OrderScan.receiveSelected(rctx, s, picks); onPicksUsed() }
                    else OrderNote.next(rctx, s)
                }
            },
            enabled = !s.noteRunning && s.busy.isEmpty() && s.cands.isEmpty(),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text(
            if (s.kind != "orders") "Далее"
            else if (picks.isNotEmpty()) "Оприходовать выбранные (${picks.size})" else "Оприходование / Приход товара",
            fontSize = 16.sp
        ) }
    }
    if (s.noteAsk) NoteDialog(s)
    if (OrderRecv.open) RecvDialog()
    if (list) {
        AlertDialog(
            onDismissRequest = { list = false },
            confirmButton = { TextButton(onClick = { list = false }) { Text("Закрыть") } },
            title = { Text("Что отсканировано") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (s.items.isEmpty()) Text("Пока ничего.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    s.items.toList().forEach { item ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(item.name.ifEmpty { item.code }, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    listOf(item.article, item.gtin, if (item.manual) "выбрано вручную" else "").filter { x -> x.isNotEmpty() }.joinToString(" · "),
                                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            OutlinedButton(onClick = { OrderScan.minus(s, item) }) { Text("−") }
                            Text("${item.count}", fontSize = 16.sp, modifier = Modifier.padding(horizontal = 8.dp))
                            OutlinedButton(onClick = { OrderScan.plus(item) }) { Text("+") }
                        }
                    }
                }
            }
        )
    }
    if (s.cands.isNotEmpty()) {
        val ctx = LocalContext.current
        AlertDialog(
            onDismissRequest = { OrderScan.cancelPick(s) },
            confirmButton = { TextButton(onClick = { OrderScan.cancelPick(s) }) { Text("Отмена") } },
            title = { Text("Выберите товар") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("По коду ${s.candCode} сайт нашёл несколько позиций. Ничего не отмечено.", fontSize = 13.sp)
                    s.cands.forEach { c ->
                        OutlinedButton(onClick = { OrderScan.pick(ctx, s, c) }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(c.name.ifEmpty { "Позиция ${c.idx + 1}" }, fontSize = 14.sp)
                                Text(
                                    listOf(c.article, c.gtin, if (c.done) "уже принята" else "").filter { x -> x.isNotEmpty() }.joinToString(" · "),
                                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        )
    }
}

@Composable
private fun WorkListMain(kind: String, onScan: () -> Unit) {
    val ctx = LocalContext.current
    val st = WorkLists.st(kind)
    val q = st.query

    // первый показ: список сделанных заказов / накладных
    LaunchedEffect(kind) { if (st.items.isEmpty() && !st.busy && st.query.isBlank()) WorkLists.load(kind) }
    // сайт мог ещё не войти: пробуем несколько раз
    LaunchedEffect(st.err) {
        if (st.err.isNotEmpty() && st.items.isEmpty() && st.autoTries < 5) {
            st.autoTries++
            kotlinx.coroutines.delay(3000)
            if (st.err.isNotEmpty() && !st.busy) WorkLists.load(kind)
        }
    }
    // текст в строке поиска (набран или отсканирован): сайт ищет, потом показываем его ответ
    LaunchedEffect(q) {
        val t = q.trim()
        if (t.isEmpty()) {
            if (st.searched.isNotEmpty()) { st.searched = ""; WorkLists.load(kind) }
            return@LaunchedEffect
        }
        if (t == st.searched) return@LaunchedEffect
        kotlinx.coroutines.delay(450)
        WorkLists.search(kind, t, ctx)
    }

    val rows = st.items.map { CgList.flat(it) to it.optLong("Id") }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        OutlinedTextField(
            value = q, onValueChange = { st.query = it }, singleLine = true,
            placeholder = { Text("Поиск") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            shape = MaterialTheme.shapes.large,
            trailingIcon = {
                IconButton(onClick = onScan) { CgBarcodeIcon(MaterialTheme.colorScheme.primary) }
            }
        )
        when {
            st.searching -> Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("  Поиск на сайте…", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            st.searchErr.isNotEmpty() -> Text(
                st.searchErr + ". Показаны загруженные записи.", fontSize = 13.sp,
                color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)
            )
            st.searched.isNotEmpty() -> Text(
                "Результат поиска на сайте: ${st.total}", fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp)
            )
        }
        if (st.err.isNotEmpty()) {
            Text(st.err, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
            OutlinedButton(onClick = { WorkLists.reload(kind, ctx) }) { Text("Повторить") }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(rows) { r ->
                Column(Modifier.fillMaxWidth().clickable { WorkLists.openDetail(kind, r.second, CgList.titleOf(r.first)) }.padding(vertical = 12.dp)) {
                    Text(WorkLists.rowTitle(r.first), fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    val sub = WorkLists.rowSub(r.first)
                    if (sub.isNotEmpty()) Text(sub, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
            }
            item {
                Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                    when {
                        st.busy -> CircularProgressIndicator(Modifier.size(28.dp))
                        st.searched.isEmpty() && st.items.isNotEmpty() && st.items.size < st.total ->
                            OutlinedButton(onClick = { WorkLists.load(kind, more = true) }) { Text("Показать ещё (${st.items.size} из ${st.total})") }
                        st.items.isNotEmpty() -> Text("Всего: ${st.total}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        st.err.isEmpty() && !st.searching -> Text("Список пуст", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** Открытая запись: сверху поиск со сканером штрихкодов, под ним позиции (поиск по артикулу, названию, штрихкоду). */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun WorkDetailScreen(kind: String, d: WorkLists.Detail, onScan: () -> Unit) {
    var sel by remember { mutableStateOf<JSONObject?>(null) }
    val needle = d.query.trim().lowercase()
    val rows = d.items.filter { p ->
        needle.isEmpty() || (CgList.flat(p).joinToString(" ") { it.second } + " " + WorkLists.gtinOf(p)).lowercase().contains(needle)
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        OutlinedTextField(
            value = d.query, onValueChange = { d.query = it }, singleLine = true,
            placeholder = { Text("Поиск: артикул, название, штрихкод") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            shape = MaterialTheme.shapes.large,
            trailingIcon = { IconButton(onClick = onScan) { CgBarcodeIcon(MaterialTheme.colorScheme.primary) } }
        )
        val ss = OrderScan.sess(kind, d.id, d.title)
        val pickedRows = d.items.filter { ss.picked.contains(WorkLists.posKey(it)) }
        val pickList = pickedRows.mapNotNull { p ->
            val g = WorkLists.gtinOf(p)
            val a = WorkLists.articleOf(p)
            // нет штрихкода: ищем товар на сайте по артикулу
            if (g.isNotEmpty()) g to WorkLists.qtyOf(p) else if (a.isNotEmpty()) ("@A:" + a) to WorkLists.qtyOf(p) else null
        }
        pickedRows.forEach { p -> val g = WorkLists.gtinOf(p); val a = WorkLists.articleOf(p); if (g.isNotEmpty() && a.isNotEmpty()) ss.arts[g] = a }
        if (OrderScan.enabled) ScanPanel(ss, pickList) { ss.picked.clear() }
        if (OrderScan.enabled && pickedRows.size > pickList.size) {
            Text("У ${pickedRows.size - pickList.size} выбранных нет ни штрихкода, ни артикула: они будут пропущены.", fontSize = 12.sp, color = Color(0xFFB26A00))
        }
        if (OrderScan.enabled && d.items.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Выбрано: ${ss.picked.size}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                TextButton(onClick = { rows.forEach { r -> val k = WorkLists.posKey(r); if (!ss.picked.contains(k)) ss.picked.add(k) } }) { Text("Выбрать все") }
                TextButton(onClick = { ss.picked.clear() }, enabled = ss.picked.isNotEmpty()) { Text("Снять") }
            }
        }
        val head = d.header.filter { it.second.length <= 40 }.take(4).joinToString(" · ") { it.second }
        if (head.isNotEmpty()) Text(head, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        if (d.busy) {
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("  Загрузка…", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if (d.err.isNotEmpty()) {
            Text(d.err, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
            OutlinedButton(onClick = { WorkLists.reloadDetail(kind) }) { Text("Повторить") }
        } else {
            Text(
                if (needle.isEmpty()) "Позиций: ${d.total}" else "Найдено: ${rows.size} из ${d.items.size}",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp)
            )
        }
        // Позиций 50 и меньше: список целиком в приложении. Скан сам находит строку, подсвечивает её и ставит посередине экрана.
        // Всё, что выше списка (поиск, панель сканирования), стоит на месте как шапка; листается только список.
        val listState = rememberLazyListState()
        val density = LocalDensity.current
        var viewH by remember { mutableIntStateOf(0) }
        val local = d.items.isNotEmpty() && d.items.size <= OrderScan.LOCAL_MAX
        LaunchedEffect(ss.focusTick) {
            if (ss.focusTick == 0 || !local) return@LaunchedEffect
            val idx = rows.indexOfFirst { WorkLists.posKey(it) == ss.focusKey }
            if (idx < 0) return@LaunchedEffect
            var info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == idx }
            if (info == null) {
                listState.scrollToItem(idx)
                kotlinx.coroutines.delay(40)
                info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == idx }
            }
            if (info != null && viewH > 0) listState.animateScrollBy((info.offset + info.size / 2f) - viewH / 2f)
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().onSizeChanged { viewH = it.height },
            state = listState,
            // снизу пустое место в пол-экрана, чтобы и последние строки могли встать посередине
            contentPadding = PaddingValues(bottom = if (local) with(density) { (viewH / 2).toDp() } else 0.dp)
        ) {
            items(rows) { p ->
                val key = WorkLists.posKey(p)
                val toggle = { if (ss.picked.contains(key)) ss.picked.remove(key) else ss.picked.add(key); Unit }
                val scanned = if (OrderScan.enabled) OrderScan.scannedOf(ss, p) else 0
                val focused = OrderScan.enabled && ss.focusKey == key && ss.focusTick > 0
                Row(
                    Modifier.fillMaxWidth()
                        .background(
                            when {
                                focused -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                                scanned > 0 -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                                else -> Color.Transparent
                            }
                        )
                        .combinedClickable(
                            onClick = { if (OrderScan.enabled) toggle() else sel = p },
                            onLongClick = { sel = p }
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (OrderScan.enabled) androidx.compose.material3.Checkbox(checked = ss.picked.contains(key), onCheckedChange = { toggle() })
                    Column(Modifier.weight(1f).padding(vertical = 12.dp)) {
                        Text(WorkLists.posTitle(p), fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        val sub = WorkLists.posSub(p)
                        if (sub.isNotEmpty()) Text(sub, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (scanned > 0) Text(
                        "✓ $scanned", fontSize = 15.sp, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 6.dp)
                    )
                    if (OrderScan.enabled) IconButton(onClick = { sel = p }) {
                        Icon(Icons.Outlined.Info, contentDescription = "Информация о товаре")
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
            }
            item {
                if (!d.busy && d.err.isEmpty() && rows.isEmpty()) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                        Text(if (needle.isEmpty()) "Позиций нет" else "Ничего не найдено", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    sel?.let { p ->
        AlertDialog(
            onDismissRequest = { sel = null },
            confirmButton = { TextButton(onClick = { sel = null }) { Text("Закрыть") } },
            title = { Text(WorkLists.posTitle(p)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CgList.flat(p).forEach { (k, v) ->
                        Column {
                            Text(k.split('.').takeLast(2).joinToString(" · "), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(v, fontSize = 15.sp)
                        }
                    }
                }
            }
        )
    }
}

/** Большой экран после скана: сколько раз этот штрихкод отсканирован с начала сеанса; не найден — красный крестик. */
@Composable
internal fun BigScanCount() {
    val tick = OrderScan.bigTick
    // при открытии окна старое число не показываем
    val start = remember { OrderScan.bigTick }
    LaunchedEffect(tick) {
        if (tick == start) return@LaunchedEffect
        kotlinx.coroutines.delay(15_000)   // новый скан начинает отсчёт заново
        OrderScan.hideBig()
    }
    if (tick == start || !OrderScan.bigShown) return
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        androidx.compose.material3.Surface(
            shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
            color = Color(0xEE263238),
            shadowElevation = 10.dp
        ) {
            Box(Modifier.padding(horizontal = 48.dp, vertical = 20.dp), contentAlignment = Alignment.Center) {
                if (OrderScan.bigOk) Text("${OrderScan.bigNum}", fontSize = 140.sp, fontWeight = FontWeight.Bold, color = Color(0xFF66BB6A))
                else Text("✕", fontSize = 140.sp, fontWeight = FontWeight.Bold, color = Color(0xFFEF5350))
            }
        }
    }
}
