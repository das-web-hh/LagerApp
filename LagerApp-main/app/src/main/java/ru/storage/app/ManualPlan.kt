package ru.storage.app

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/** Одна позиция плана: из накладной (Lieferschein) или из заказа на сайте. Одинаковые позиции уже сложены. */
class PlanLine(val name: String, val article: String, val gtin: String, val qty: Double, val unit: String = "")

/** Плановое количество для «Приём вручную»: накладная и заказ на сайте; сопоставление со строками по коду, артикулу, названию. */
object ManualPlan {
    private const val EPS = 0.0005

    fun nameKey(n: String) = n.lowercase().filter { it.isLetterOrDigit() }
    fun zeroless(c: String) = c.trim().trimStart('0')

    /** Строка ещё ищет название (или не нашла): по названию её не сопоставляем. */
    fun isPlaceholder(n: String) = n.startsWith("Ищу на сайте") || n.startsWith("Нет в системе") || n.startsWith("Сайт не ответил")

    private fun keyOf(p: PlanLine): String = when {
        p.gtin.isNotBlank() -> "g:" + zeroless(p.gtin)
        p.article.isNotBlank() -> "a:" + SiteSearch.norm(p.article)
        else -> "n:" + nameKey(p.name)
    }

    /** Одинаковые позиции (30 + ещё 30) складываются. */
    fun aggregate(lines: List<PlanLine>): List<PlanLine> {
        val out = LinkedHashMap<String, PlanLine>()
        for (l in lines) {
            val k = keyOf(l)
            val ex = out[k]
            out[k] = if (ex == null) l else PlanLine(
                ex.name.ifBlank { l.name }, ex.article.ifBlank { l.article }, ex.gtin.ifBlank { l.gtin }, ex.qty + l.qty, ex.unit.ifBlank { l.unit }
            )
        }
        return out.values.toList()
    }

    /** Позиция плана для товара: штрих-код → артикул → то же название → одно похожее название. Нет — null. */
    fun find(lines: List<PlanLine>, name: String, barcode: String, article: String): PlanLine? {
        if (lines.isEmpty()) return null
        if (barcode.isNotBlank()) lines.firstOrNull { it.gtin.isNotBlank() && sameBarcode(barcode, it.gtin) }?.let { return it }
        if (article.isNotBlank()) {
            val a = SiteSearch.norm(article)
            lines.firstOrNull { it.article.isNotBlank() && SiteSearch.norm(it.article) == a }?.let { return it }
        }
        val nk = nameKey(name)
        if (nk.isEmpty()) return null
        lines.firstOrNull { nameKey(it.name) == nk }?.let { return it }
        val sig = ProductMatch.sigOf(name, null)
        val sim = lines.filter { ProductMatch.same(sig, ProductMatch.sigOf(it.name, null)) }
        if (sim.size == 1) return sim[0]
        if (sim.size > 1) return null
        // нестрогая сверка: тот же размер и название совпало на 40%+ (единственный подходящий — на 30%+)
        return ProductMatch.pickFuzzy(name, lines.map { it to it.name }) { nameKey(it.name) }
    }

    fun toJson(l: List<PlanLine>): JSONArray {
        val a = JSONArray()
        for (p in l) a.put(JSONObject().put("n", p.name).put("a", p.article).put("g", p.gtin).put("q", p.qty).put("u", p.unit))
        return a
    }

    fun fromJson(a: JSONArray?): List<PlanLine> {
        if (a == null) return emptyList()
        val out = ArrayList<PlanLine>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            out.add(PlanLine(o.optString("n"), o.optString("a"), o.optString("g"), o.optDouble("q", 0.0), o.optString("u")))
        }
        return out
    }

    /** Цвет планового числа рядом с фактом: совпало — зелёный, меньше плана — оранжевый, больше плана или нет в плане — красный. */
    fun colorFor(plan: String, fact: Double): Color {
        if (plan == "—") return Color(0xFFC62828)
        val d = parseQ(plan)
        return when {
            abs(fact - d) <= EPS -> Color(0xFF2E7D32)
            fact < d -> Color(0xFFEF6C00)
            else -> Color(0xFFC62828)
        }
    }
}

/** Подставить плановые количества (накладная / сайт) в строки списка. Вызывать в главном потоке. */
fun ManualSession.refreshPlans() {
    val dl = docPlan.toList()
    val sl = sitePlan.toList()
    for (r in rows.toList()) {
        val wait = ManualPlan.isPlaceholder(r.name)
        val name = if (wait) "" else r.name
        val own = if (!r.extra) parseQ(r.qty) else 0.0 // план из вставки (#LAGER) считаем планом накладной
        r.planDoc = when {
            dl.isNotEmpty() -> ManualPlan.find(dl, name, r.barcode, r.article)?.let { fmtQ(it.qty) }
                ?: (if (own > 0.0) fmtQ(own) else "—")
            own > 0.0 -> fmtQ(own)
            else -> ""
        }
        r.planSite = if (sl.isEmpty()) "" else (ManualPlan.find(sl, name, r.barcode, r.article)?.let { fmtQ(it.qty) } ?: "—")
    }
}

private class DocRead(val lines: List<PlanLine>, val order: String, val sender: String, val error: String, val pages: Int = 0, val failed: List<Int> = emptyList())

/** Накладная → список позиций (название, количество, штрих-код, если напечатан) + номер заказа и отправитель. Не в главном потоке. */
private suspend fun readDocPlan(app: Context, pdf: Uri, progress: (String) -> Unit): DocRead = withContext(Dispatchers.IO) {
    if (!AiCfg.ready(app)) return@withContext DocRead(emptyList(), "", "", "ИИ не настроен")
    progress("Ищу номер заказа…")
    val hdr = try { recognizeDocHeader(app, pdf) } catch (e: Exception) { if (e is CancellationException) throw e; DocHeader("", "", "") }
    val src = try { ScanFix.fix(app, pdf) } catch (e: Exception) { pdf }
    val file = File(app.cacheDir, "man_doc_${System.nanoTime()}.pdf")
    val items = ArrayList<AiItem>()
    var err = ""
    var pages = 0
    val failed = ArrayList<Int>()
    try {
        val input = app.contentResolver.openInputStream(src)
            ?: return@withContext DocRead(emptyList(), hdr.order, hdr.sender, "файл скана не открылся")
        input.use { i -> file.outputStream().use { o -> i.copyTo(o) } }
        val doc = openPageSource(file)
        try {
            val n = doc.count
            pages = n
            for (i in 0 until n) {
                progress("Читаю документ: страница ${i + 1} из $n…")
                var done = false
                for (attempt in 0..2) {
                    try {
                        val png = doc.renderBw(i)
                        val r = AutoReceiveHolder.aiLock.withLock { Ai.recognize(app, png, i + 1, n, "", false) }
                        items.addAll(r.items)
                        done = true
                        break
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        err = e.message ?: e.javaClass.simpleName
                    }
                }
                if (!done) failed.add(i + 1)
            }
        } finally {
            try { doc.close() } catch (e: Exception) { }
        }
    } finally {
        try { file.delete() } catch (e: Exception) { }
    }
    val db = ProductDb.get(app)
    val lines = items.map { ai ->
        var g = ai.barcode
        if (g.isBlank()) {
            val p = try { db.findByName(ai.name.trim()) } catch (e: Exception) { null }
            if (p != null) g = p.barcode
        }
        PlanLine(ai.name.trim(), "", g, parseQ(ai.qty))
    }
    DocRead(ManualPlan.aggregate(lines), hdr.order, hdr.sender, if (lines.isEmpty()) err else "", pages, failed)
}

/** «Фото документа»: накладная распознаётся (ИИ), список позиций прячется до скана; номер заказа сам идёт на сайт. */
fun ManualSession.recognizeDoc(ctx: Context, pdf: Uri) {
    if (docBusy) return
    val app = ctx.applicationContext
    docBusy = true
    docInfo = "Читаю документ…"
    ManualHolder.scope.launch {
        try {
            val res = readDocPlan(app, pdf) { m -> docInfo = m }
            if (res.lines.isEmpty()) {
                docInfo = "Документ не распознан" + (if (res.error.isNotBlank()) ": " + res.error else "")
            } else {
                docPlan.clear()
                docPlan.addAll(res.lines)
                docInfo = "Накладная: ${res.lines.size} поз., прочитано ${res.pages - res.failed.size} из ${res.pages} стр." +
                    (if (res.failed.isNotEmpty()) ". НЕ прочитаны листы: ${res.failed.joinToString(", ")} — отсканируйте заново" else ". Список появится по мере скана.")
                if (sender.isBlank() && res.sender.isNotBlank()) sender = res.sender
            }
            refreshPlans()
            if (res.order.isNotBlank()) {
                if (order.isBlank()) order = res.order
                if (Ai.latinOrder(order) == Ai.latinOrder(res.order) && siteOrder != res.order) findOrder(app, res.order)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            docInfo = "Ошибка: " + (e.message ?: e.javaClass.simpleName)
        } finally {
            docBusy = false
        }
    }
}

/** Номер заказа → заказ на сайте → плановые количества. Несколько заказов — список на выбор. */
fun ManualSession.findOrder(ctx: Context, eb: String) {
    val q = Ai.latinOrder(eb).trim()
    if (q.length < 4) { siteInfo = "Введите номер заказа, например EB1234567"; return }
    if (siteBusy) return
    val app = ctx.applicationContext
    siteBusy = true
    siteInfo = "Ищу заказ $q на сайте…"
    siteCands = emptyList()
    ManualHolder.scope.launch {
        try {
            var found: List<CgOrder>? = null
            var last: Exception? = null
            for (attempt in 0..1) {
                try {
                    found = CoglasData.findOrders(q)
                    break
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    last = e
                    if ((e as? CgError)?.needSite == true) break
                    CoglasWeb.wake()
                    delay(1500)
                }
            }
            val list = found
            when {
                list == null -> {
                    val e = last
                    siteInfo = (e?.message ?: "Ошибка связи с сайтом") + (if ((e as? CgError)?.needSite == true) " Откройте окно Coglas и войдите." else "")
                }
                list.isEmpty() -> siteInfo = "Среди открытых заказов нет «$q». Проверьте номер."
                list.size == 1 -> loadOrderNow(list[0])
                else -> { siteCands = list.take(20); siteInfo = "Найдено несколько заказов — выберите" }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            siteInfo = e.message ?: "Ошибка"
        } finally {
            siteBusy = false
        }
    }
}

fun ManualSession.loadOrder(ctx: Context, o: CgOrder) {
    if (siteBusy) return
    siteBusy = true
    siteCands = emptyList()
    siteInfo = "Читаю заказ ${o.number}…"
    ManualHolder.scope.launch {
        try {
            loadOrderNow(o)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            siteInfo = (e.message ?: "Ошибка") + (if ((e as? CgError)?.needSite == true) " Откройте окно Coglas и войдите." else "")
        } finally {
            siteBusy = false
        }
    }
}

private suspend fun ManualSession.loadOrderNow(o: CgOrder) {
    val d = CoglasData.order(o.id, o.number)
    val lines = d.positions.map { p ->
        PlanLine(p.name.ifBlank { p.title }, p.article, p.gtin, p.qty, p.unit)
    }
    val agg = ManualPlan.aggregate(lines)
    sitePlan.clear()
    sitePlan.addAll(agg)
    siteOrder = o.number
    order = o.number
    if (supplierHint.isBlank()) supplierHint = o.supplier
    siteInfo = "Заказ ${o.number}: ${agg.size} поз." + (if (o.supplier.isNotBlank()) " · " + o.supplier else "")
    refreshPlans()
}

/** Окно «Документ»: «Фото документа», номер заказа (сразу сверяем с сайтом) и привязка разгрузки. */
@Composable
fun ManualDocDialog(s: ManualSession, unloadText: String, onScanDoc: () -> Unit, onPickUnload: () -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var eb by remember(s.id) { mutableStateOf(s.order) }
    LaunchedEffect(s.order) { if (s.order.isNotBlank()) eb = s.order }
    fun go() {
        s.order = Ai.latinOrder(eb)
        s.findOrder(ctx, eb)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Документ") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onScanDoc, enabled = !s.docBusy, modifier = Modifier.fillMaxWidth()) {
                    Text(if (s.docBusy) "Читаю…" else "Фото документа")
                }
                OutlinedTextField(
                    value = eb, onValueChange = { eb = it }, label = { Text("Заказ EB…") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { go() }),
                    trailingIcon = {
                        if (s.siteBusy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else TextButton(onClick = { go() }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("OK") }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(onClick = onPickUnload, modifier = Modifier.fillMaxWidth()) { Text(unloadText, maxLines = 2) }
                if (s.docInfo.isNotBlank()) Text(s.docInfo, style = MaterialTheme.typography.bodySmall)
                if (s.siteInfo.isNotBlank()) Text(s.siteInfo, style = MaterialTheme.typography.bodySmall)
                s.siteCands.forEach { o ->
                    TextButton(onClick = { s.loadOrder(ctx, o) }) { Text(o.number + " · " + o.supplier + " · " + o.planned, maxLines = 2) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } }
    )
}

// ---------------------------------------------------------------- «Сверка товаров»

/** Строка итоговой таблицы: по накладной, по заказу, посчитано. status: 0 совпало, 1 расхождение, 2 справка (не приехало). */
class CheckLine(
    val name: String, val article: String, val unit: String,
    val doc: Double?, val site: Double?, val fact: Double, val defect: Double,
    val expiry: String, val status: Int, val note: String,
    val barcode: String = ""
)

private const val CHECK_EPS = 0.0005

fun buildCheck(s: ManualSession): List<CheckLine> {
    val dl = s.docPlan.toList()
    val sl = s.sitePlan.toList()
    val rows = s.rows.toList().filter { !ManualPlan.isPlaceholder(it.name) || it.barcode.isNotBlank() }
    val legacyDoc = dl.isEmpty() && rows.any { !it.extra && parseQ(it.qty) > 0.0 }
    val docOn = dl.isNotEmpty() || legacyDoc
    val groups = LinkedHashMap<String, MutableList<ItemRow>>()
    for (r in rows) {
        val k = if (r.barcode.isNotBlank()) "b:" + ManualPlan.zeroless(r.barcode) else "n:" + ManualPlan.nameKey(r.name)
        groups.getOrPut(k) { ArrayList() }.add(r)
    }
    val usedDoc = HashSet<PlanLine>()
    val usedSite = HashSet<PlanLine>()
    val out = ArrayList<CheckLine>()
    for ((_, g) in groups) {
        val r0 = g.firstOrNull { it.barcode.isNotBlank() } ?: g[0]
        val name = g.map { it.name.trim() }.firstOrNull { it.isNotEmpty() && !ManualPlan.isPlaceholder(it) } ?: r0.name.trim()
        val article = g.map { it.article.trim() }.firstOrNull { it.isNotEmpty() } ?: ""
        val fact = g.sumOf { parseQ(it.fact) }
        val defect = g.sumOf { parseQ(it.defect) }
        val exp = g.map { it.expiry.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(", ")
        val dLine = if (dl.isNotEmpty()) ManualPlan.find(dl, name, r0.barcode, article) else null
        val sLine = if (sl.isNotEmpty()) ManualPlan.find(sl, name, r0.barcode, article) else null
        dLine?.let { usedDoc.add(it) }
        sLine?.let { usedSite.add(it) }
        val ownDoc = g.filter { !it.extra }.sumOf { parseQ(it.qty) }
        val doc: Double? = when {
            dLine != null -> dLine.qty
            legacyDoc && ownDoc > 0.0 -> ownDoc
            else -> null
        }
        val site: Double? = sLine?.qty
        val notes = ArrayList<String>()
        var diff = false
        if (docOn) {
            if (doc == null) {
                if (fact > CHECK_EPS) { notes.add("нет в накладной"); diff = true }
            } else if (abs(fact - doc) > CHECK_EPS) {
                notes.add("по накладной ${fmtQ(doc)}, посчитано ${fmtQ(fact)}"); diff = true
            }
        }
        if (sl.isNotEmpty()) {
            if (site == null) {
                if (fact > CHECK_EPS) { notes.add("нет в заказе"); diff = true }
            } else if (fact > site + CHECK_EPS) {
                notes.add("больше заказа на ${fmtQ(fact - site)}"); diff = true
            } else if (fact < site - CHECK_EPS) {
                notes.add("меньше заказа на ${fmtQ(site - fact)}"); diff = true
            }
        }
        if (defect > CHECK_EPS) { notes.add("брак ${fmtQ(defect)}"); diff = true }
        out.add(CheckLine(name, article, sLine?.unit ?: dLine?.unit ?: "", doc, site, fact, defect, exp, if (diff) 1 else 0, notes.joinToString("; "), r0.barcode))
    }
    for (l in dl) {
        if (l in usedDoc) continue
        val s2 = if (sl.isNotEmpty()) ManualPlan.find(sl, l.name, l.gtin, l.article) else null
        s2?.let { usedSite.add(it) }
        if (l.qty <= CHECK_EPS) continue
        out.add(CheckLine(l.name, l.article.ifBlank { s2?.article ?: "" }, l.unit, l.qty, s2?.qty, 0.0, 0.0, "", 1, "в накладной ${fmtQ(l.qty)}, не посчитано", l.gtin))
    }
    for (l in sl) {
        if (l in usedSite) continue
        out.add(CheckLine(l.name, l.article, l.unit, null, l.qty, 0.0, 0.0, "", 2,
            if (docOn) "нет в накладной, не приехало" else "не посчитано (есть в заказе)"))
    }
    return out
}

private fun checkText(s: ManualSession, lines: List<CheckLine>): String {
    fun n(d: Double?) = d?.let { fmtQ(it) } ?: "—"
    val sb = StringBuilder()
    sb.append("Сверка товаров").append(if (s.order.isNotBlank()) " · " + s.order else "").append('\n')
    sb.append("Накладная / Сайт / Посчитано\n")
    for (l in lines.filter { it.status != 0 }) {
        sb.append(if (l.status == 1) "! " else "· ")
            .append(l.name).append(": ").append(n(l.doc)).append(" / ").append(n(l.site)).append(" / ").append(fmtQ(l.fact))
        if (l.note.isNotBlank()) sb.append(" — ").append(l.note)
        sb.append('\n')
    }
    val ok = lines.count { it.status == 0 }
    sb.append("Совпало: ").append(ok)
    return sb.toString()
}

/** «Сверка товаров»: полный список таблицей, без изменений; расхождения сверху. Отсюда — сверка с сайтом и сохранение приёма. */
@Composable
fun ManualCheckScreen(s: ManualSession, receiver: String, onBack: () -> Unit, onRecon: () -> Unit, onSave: () -> Unit) {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var pdfBusy by remember { mutableStateOf(false) }
    var pdfErr by remember { mutableStateOf("") }
    val lines = remember { buildCheck(s) }
    fun sharePdf(diffOnly: Boolean) {
        pdfBusy = true; pdfErr = ""
        val start = s.createdAt
        val end = System.currentTimeMillis()
        scope.launch {
            try {
                val bytes = if (diffOnly) {
                    val ds = ManualReport.diffLines(s)
                    withContext(Dispatchers.Default) { ManualReport.buildDiff(s, ds, receiver, start, end) }
                } else {
                    val ls = ManualReport.lines(s)
                    withContext(Dispatchers.Default) { ManualReport.build(s, ls, receiver, start, end) }
                }
                ManualReport.share(ctx, s, bytes, if (diffOnly) "Abweichungen" else "Vollstaendig")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                pdfErr = "PDF не создан: " + (e.message ?: e.javaClass.simpleName) + ". Отправляю текстом."
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_TEXT, checkText(s, lines))
                }
                ctx.startActivity(android.content.Intent.createChooser(send, "Поделиться").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            } finally { pdfBusy = false }
        }
    }
    var onlyDiff by remember { mutableStateOf(false) }
    val diffs = lines.count { it.status == 1 }
    val oks = lines.count { it.status == 0 }
    val infos = lines.count { it.status == 2 }
    val shown = (if (onlyDiff) lines.filter { it.status == 1 } else lines).sortedBy { if (it.status == 1) 0 else if (it.status == 0) 1 else 2 }
    val red = Color(0xFFC62828)
    val green = Color(0xFF2E7D32)
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("‹ Назад") }
            Text("Сверка товаров", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        }
        Text(
            (if (s.order.isNotBlank()) s.order + " · " else "") + "Расхождений: $diffs · Совпало: $oks" + (if (infos > 0) " · Не приехало: $infos" else ""),
            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = if (diffs > 0) red else green
        )
        if (s.docPlan.isEmpty() && s.sitePlan.isEmpty() && lines.none { it.doc != null }) {
            Text("Плана нет: ни накладной, ни заказа с сайта. Вернитесь назад и нажмите «Фото документа» или введите номер заказа.",
                style = MaterialTheme.typography.bodySmall)
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
            Switch(checked = onlyDiff, onCheckedChange = { onlyDiff = it })
            Text("  Только расхождения", style = MaterialTheme.typography.bodyMedium)
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Text("Товар", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 12.sp)
            Text("Накл.", Modifier.width(48.dp), fontWeight = FontWeight.Bold, fontSize = 12.sp, textAlign = TextAlign.End)
            Text("Сайт", Modifier.width(48.dp), fontWeight = FontWeight.Bold, fontSize = 12.sp, textAlign = TextAlign.End)
            Text("Факт", Modifier.width(48.dp), fontWeight = FontWeight.Bold, fontSize = 12.sp, textAlign = TextAlign.End)
        }
        HorizontalDivider()
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(shown) { l ->
                val bg = when (l.status) {
                    1 -> Color(0x22E53935)
                    2 -> Color(0x229E9E9E)
                    else -> Color.Transparent
                }
                Column(Modifier.fillMaxWidth().background(bg).padding(vertical = 6.dp, horizontal = 2.dp)) {
                    Row(verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f)) {
                            Text(l.name.ifBlank { "—" }, maxLines = 2, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                            val det = buildList {
                                if (l.article.isNotBlank()) add("арт. ${l.article}")
                                if (l.expiry.isNotBlank()) add("срок ${l.expiry}")
                                if (l.unit.isNotBlank()) add(l.unit)
                            }.joinToString(" · ")
                            if (det.isNotEmpty()) Text(det, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(l.doc?.let { fmtQ(it) } ?: "—", Modifier.width(48.dp), textAlign = TextAlign.End, fontSize = 14.sp)
                        Text(l.site?.let { fmtQ(it) } ?: "—", Modifier.width(48.dp), textAlign = TextAlign.End, fontSize = 14.sp)
                        Text(fmtQ(l.fact), Modifier.width(48.dp), textAlign = TextAlign.End, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                            color = if (l.status == 1) red else MaterialTheme.colorScheme.onSurface)
                    }
                    if (l.note.isNotBlank()) Text(l.note, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        color = if (l.status == 1) red else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider()
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(enabled = !pdfBusy, onClick = { sharePdf(true) }, modifier = Modifier.weight(1f)) { Text(if (pdfBusy) "PDF…" else "PDF: расхождения") }
            OutlinedButton(enabled = !pdfBusy, onClick = { sharePdf(false) }, modifier = Modifier.weight(1f)) { Text(if (pdfBusy) "PDF…" else "PDF: полный") }
            OutlinedButton(onClick = onRecon, modifier = Modifier.weight(1f)) { Text("С сайтом") }
        }
        if (pdfErr.isNotBlank()) Text(pdfErr, color = red, fontSize = 12.sp)
        Spacer(Modifier.height(6.dp))
        Button(onClick = onSave, modifier = Modifier.fillMaxWidth()) { Text("Сохранить приём") }
    }
}
