package ru.storage.app

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** Одна строка сверки: товар, сколько заказано, что в накладной, сколько посчитано. */
class ReconLine(
    val name: String,
    val article: String,
    val unit: String,
    /** заказано (null — товара нет в заказе) */
    val order: Double?,
    /** по накладной (null — накладной нет или товара в ней нет) */
    val doc: Double?,
    val fact: Double,
    val note: String
)

/** Итог сверки, четыре группы. */
class ReconResult(
    val orderNumber: String,
    val supplier: String,
    /** расхождения: факт не равен накладной, больше заказа, в накладной есть, а посчитано 0 */
    val check: List<ReconLine>,
    /** посчитан товар, которого нет в заказе */
    val extra: List<ReconLine>,
    /** всё совпало */
    val ok: List<ReconLine>,
    /** есть в заказе, не приехало и в накладной его нет — обычная частичная поставка */
    val notArrived: List<ReconLine>,
    val hasDoc: Boolean
)

object Recon {
    private const val EPS = 0.0005

    private class Agg(val key: String, var article: String, var name: String, var gtin: String, var unit: String) {
        var order = 0.0
    }

    private fun nameKey(n: String) = n.lowercase().filter { it.isLetterOrDigit() }
    private fun zeroless(c: String) = c.trim().trimStart('0')

    /**
     * Строки для автоприёма на сайте (CoglasAuto): только посчитанные и только те, что есть в заказе; артикул берётся из позиции заказа,
     * чтобы скрипт нашёл её на сайте. Остальное (нет в заказе) возвращается списком названий. Вызывать не в главном потоке.
     */
    fun jobRows(ctx: Context, rows: List<ItemRow>, d: CgOrderDetail): Pair<List<ItemRow>, List<String>> {
        val db = ProductDb.get(ctx)
        val aggs = LinkedHashMap<String, Agg>()
        for (p in d.positions) {
            val key = when {
                p.gtin.isNotBlank() -> "g:" + zeroless(p.gtin)
                p.article.isNotBlank() -> "a:" + SiteSearch.norm(p.article)
                else -> "n:" + nameKey(p.name.ifBlank { p.title })
            }
            aggs.getOrPut(key) { Agg(key, p.article, p.name.ifBlank { p.title }, p.gtin, p.unit) }
        }
        val byGtin = aggs.values.filter { it.gtin.isNotBlank() }
        val byArt = aggs.values.filter { it.article.isNotBlank() }.groupBy { SiteSearch.norm(it.article) }
        val byName = aggs.values.groupBy { nameKey(it.name) }
        val out = ArrayList<ItemRow>()
        val skipped = ArrayList<String>()
        for (r in rows) {
            if (parseQ(r.fact) <= 0.0) continue
            val art = r.article.trim().ifEmpty {
                try { ArticleLookup.info(db, r).article.trim() } catch (e: Exception) { "" }
            }
            var agg: Agg? = null
            if (r.barcode.isNotBlank()) agg = byGtin.firstOrNull { sameBarcode(r.barcode, it.gtin) }
            if (agg == null && art.isNotEmpty()) agg = byArt[SiteSearch.norm(art)]?.firstOrNull()
            if (agg == null) agg = byName[nameKey(r.name)]?.firstOrNull()
            if (agg == null) { skipped.add(r.name.trim()); continue }
            val n = ItemRow(agg.name.ifBlank { r.name }, "")
            n.barcode = r.barcode
            n.article = agg.article
            n.fact = r.fact
            n.defect = r.defect
            n.expiry = r.expiry
            out.add(n)
        }
        return out to skipped
    }

    /**
     * Сопоставление строк приёма с позициями заказа: по штрих-коду, затем по артикулу, затем по названию.
     * Одинаковые позиции заказа (30 + ещё 30) складываются; строки одного товара с разными сроками годности тоже.
     * Вызывать не в главном потоке (артикулы берутся из каталога).
     */
    fun build(ctx: Context, rows: List<ItemRow>, d: CgOrderDetail, supplier: String): ReconResult {
        val db = ProductDb.get(ctx)
        // позиции заказа → по товару
        val aggs = LinkedHashMap<String, Agg>()
        for (p in d.positions) {
            val key = when {
                p.gtin.isNotBlank() -> "g:" + zeroless(p.gtin)
                p.article.isNotBlank() -> "a:" + SiteSearch.norm(p.article)
                else -> "n:" + nameKey(p.name.ifBlank { p.title })
            }
            val a = aggs.getOrPut(key) { Agg(key, p.article, p.name.ifBlank { p.title }, p.gtin, p.unit) }
            a.order += p.qty
        }
        val byGtin = aggs.values.filter { it.gtin.isNotBlank() }
        val byArt = aggs.values.filter { it.article.isNotBlank() }.groupBy { SiteSearch.norm(it.article) }
        val byName = aggs.values.groupBy { nameKey(it.name) }

        // строки приёма → позиции
        class Hit(var fact: Double = 0.0, var doc: Double = 0.0, var docKnown: Boolean = false)
        val hits = LinkedHashMap<Agg, Hit>()
        class Loose(val name: String, var article: String, var fact: Double, var doc: Double, var docKnown: Boolean)
        val loose = LinkedHashMap<String, Loose>()
        for (r in rows) {
            val fact = parseQ(r.fact)
            val doc = if (r.extra) 0.0 else parseQ(r.qty)
            if (fact <= 0.0 && doc <= 0.0) continue
            val art = r.article.trim().ifEmpty {
                try { ArticleLookup.info(db, r).article.trim() } catch (e: Exception) { "" }
            }
            var agg: Agg? = null
            if (r.barcode.isNotBlank()) agg = byGtin.firstOrNull { sameBarcode(r.barcode, it.gtin) }
            if (agg == null && art.isNotEmpty()) agg = byArt[SiteSearch.norm(art)]?.firstOrNull()
            if (agg == null) agg = byName[nameKey(r.name)]?.firstOrNull()
            if (agg != null) {
                val h = hits.getOrPut(agg) { Hit() }
                h.fact += fact
                if (!r.extra) { h.doc += doc; h.docKnown = true }
            } else {
                val k = if (r.barcode.isNotBlank()) "b:" + zeroless(r.barcode) else "n:" + nameKey(r.name)
                val l = loose.getOrPut(k) { Loose(r.name.trim(), art, 0.0, 0.0, false) }
                l.fact += fact
                if (!r.extra) { l.doc += doc; l.docKnown = true }
            }
        }

        val check = ArrayList<ReconLine>()
        val ok = ArrayList<ReconLine>()
        val notArrived = ArrayList<ReconLine>()
        for (a in aggs.values) {
            val h = hits[a]
            val fact = h?.fact ?: 0.0
            val docKnown = h?.docKnown == true
            val doc = h?.doc ?: 0.0
            val unit = a.unit
            fun line(note: String) = ReconLine(a.name, a.article, unit, a.order, if (docKnown) doc else null, fact, note)
            when {
                h == null -> notArrived.add(line("не приехало"))
                docKnown && abs(fact - doc) > EPS && fact <= 0.0 -> check.add(line("в накладной ${fmtQ(doc)}, посчитано 0"))
                docKnown && abs(fact - doc) > EPS -> check.add(line("накладная ${fmtQ(doc)}, посчитано ${fmtQ(fact)}"))
                fact > a.order + EPS -> check.add(line("больше заказа на ${fmtQ(fact - a.order)}"))
                else -> ok.add(line(if (fact < a.order - EPS) "недопоставка ${fmtQ(a.order - fact)}" else ""))
            }
        }
        val extra = loose.values.map {
            ReconLine(it.name, it.article, "", null, if (it.docKnown) it.doc else null, it.fact, "нет в заказе")
        }
        val hasDoc = rows.any { !it.extra && parseQ(it.qty) > 0.0 }
        return ReconResult(d.number, supplier, check, extra, ok, notArrived, hasDoc)
    }
}

/**
 * «Сверить с заказом»: номер EB → заказ с сайта (через API) → таблица «заказано / накладная / посчитано».
 * Кнопка «Обновить» пересчитывает по текущему списку (после докупки сканов) без нового запроса к сайту.
 */
@Composable
fun ReconcileDialog(rows: List<ItemRow>, initialEb: String, onDismiss: () -> Unit, onOrder: (String) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var eb by remember { mutableStateOf(initialEb) }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf("") }
    var cands by remember { mutableStateOf<List<CgOrder>>(emptyList()) }
    var detail by remember { mutableStateOf<CgOrderDetail?>(null) }
    var supplier by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<ReconResult?>(null) }
    var showOk by remember { mutableStateOf(false) }
    var showNot by remember { mutableStateOf(false) }
    var curOrder by remember { mutableStateOf<CgOrder?>(null) }
    var sendDlg by remember { mutableStateOf(false) }

    fun rebuild() {
        val d = detail ?: return
        scope.launch {
            result = withContext(Dispatchers.IO) { Recon.build(ctx, rows.toList(), d, supplier) }
        }
    }

    fun load(o: CgOrder) {
        busy = true; err = ""; cands = emptyList()
        scope.launch {
            try {
                val d = CoglasData.order(o.id, o.number)
                detail = d
                curOrder = o
                supplier = o.supplier
                result = withContext(Dispatchers.IO) { Recon.build(ctx, rows.toList(), d, o.supplier) }
                onOrder(o.number)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                err = e.message ?: "Ошибка"
            } finally {
                busy = false
            }
        }
    }

    fun startSearch() {
        val q = Ai.latinOrder(eb).trim()
        if (q.length < 4 || busy) { err = "Введите номер заказа, например EB1234567"; return }
        busy = true; err = ""; cands = emptyList(); result = null; detail = null
        scope.launch {
            var single: CgOrder? = null
            try {
                val found = CoglasData.findOrders(q)
                when {
                    found.isEmpty() -> err = "Среди открытых заказов нет «$q». Проверьте номер."
                    found.size == 1 -> single = found[0]
                    else -> cands = found.take(20)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                err = (e.message ?: "Ошибка") + (if ((e as? CgError)?.needSite == true) " Откройте окно Coglas и войдите." else "")
            } finally {
                busy = false
            }
            single?.let { load(it) }
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().padding(8.dp), shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Сверка с заказом", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Закрыть") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        eb, { eb = it }, label = { Text("Номер заказа (EB)") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { startSearch() }),
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = { startSearch() }, enabled = !busy, modifier = Modifier.padding(start = 8.dp)) { Text("Сверять") }
                }
                if (busy) {
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.padding(end = 8.dp), strokeWidth = 2.dp)
                        Text("Читаю заказ с сайта…", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (err.isNotBlank()) Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 6.dp))
                if (cands.isNotEmpty()) {
                    Text("Найдено несколько заказов, выберите:", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                    LazyColumn {
                        items(cands, key = { it.id }) { o ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                                TextButton(onClick = { load(o) }) {
                                    Text(o.number + " · " + o.supplier + " · " + o.planned, maxLines = 2)
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
                val res = result
                if (res != null) {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            res.orderNumber + (if (res.supplier.isNotBlank()) " · " + res.supplier else ""),
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f), maxLines = 2
                        )
                        OutlinedButton(onClick = { rebuild() }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)) { Text("Обновить") }
                    }
                    Button(onClick = { sendDlg = true }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text("Принять на сайте")
                    }
                    Text(
                        "Проверить: ${res.check.size} · Не в заказе: ${res.extra.size} · Совпало: ${res.ok.size} · Не приехало: ${res.notArrived.size}" +
                            (if (!res.hasDoc) " · накладной нет, сверка только с заказом" else ""),
                        style = MaterialTheme.typography.bodySmall
                    )
                    // цвета темы берём здесь, в @Composable: внутри LazyColumn { } их читать нельзя
                    val cErr = MaterialTheme.colorScheme.error
                    val cExtra = MaterialTheme.colorScheme.tertiary
                    val cOk = MaterialTheme.colorScheme.onSurface
                    val cGray = MaterialTheme.colorScheme.onSurfaceVariant
                    LazyColumn(Modifier.fillMaxWidth().weight(1f).padding(top = 6.dp)) {
                        section("Проверить", res.check, cErr)
                        section("Нет в заказе", res.extra, cExtra)
                        item {
                            TextButton(onClick = { showOk = !showOk }) { Text((if (showOk) "▾ " else "▸ ") + "Совпало (${res.ok.size})") }
                        }
                        if (showOk) lines(res.ok, cOk)
                        item {
                            TextButton(onClick = { showNot = !showNot }) { Text((if (showNot) "▾ " else "▸ ") + "Не приехало (${res.notArrived.size})") }
                        }
                        if (showNot) lines(res.notArrived, cGray)
                    }
                }
                val d0 = detail
                val o0 = curOrder
                if (sendDlg && d0 != null && o0 != null) {
                    SendToSiteDialog(rows, d0, o0, onClose = { sendDlg = false }, onStarted = { sendDlg = false; onDismiss() })
                }
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.section(title: String, list: List<ReconLine>, color: androidx.compose.ui.graphics.Color) {
    if (list.isEmpty()) return
    item { Text("$title (${list.size})", fontWeight = FontWeight.Bold, color = color, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)) }
    lines(list, color)
}

private fun androidx.compose.foundation.lazy.LazyListScope.lines(list: List<ReconLine>, color: androidx.compose.ui.graphics.Color) {
    items(list) { l ->
        Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
            Text(l.name.ifBlank { "—" }, maxLines = 2, fontWeight = FontWeight.Medium)
            val parts = buildList {
                if (l.article.isNotBlank()) add("арт. ${l.article}")
                add("заказано " + (l.order?.let { fmtQ(it) + (if (l.unit.isNotBlank()) " " + l.unit else "") } ?: "—"))
                if (l.doc != null) add("накладная ${fmtQ(l.doc)}")
                add("посчитано ${fmtQ(l.fact)}")
            }
            Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            if (l.note.isNotBlank()) Text(l.note, style = MaterialTheme.typography.bodySmall, color = color, fontWeight = FontWeight.SemiBold)
        }
        HorizontalDivider()
    }
}

/**
 * «Принять на сайте»: посчитанное уходит в готовую автоматику приёма (CoglasAuto, как «Прием товаров»): скрипт сам вносит
 * количество и срок годности по артикулам заказа. На кнопке «Провести» он останавливается — её нажимаете вы на сайте.
 */
@Composable
private fun SendToSiteDialog(rows: List<ItemRow>, d: CgOrderDetail, o: CgOrder, onClose: () -> Unit, onStarted: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var wb by remember { mutableStateOf("") }
    var truck by remember { mutableStateOf("") }
    var date by remember { mutableStateOf(ReceiveStore.today()) }
    var info by remember { mutableStateOf("Считаю…") }
    var err by remember { mutableStateOf("") }
    var ready by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        val (jr, skipped) = withContext(Dispatchers.IO) { Recon.jobRows(ctx, rows.toList(), d) }
        val noExp = jr.count { it.expiry.isBlank() }
        info = buildString {
            append("На сайт уйдёт позиций: ${jr.size}")
            if (noExp > 0) append("\nБез срока годности: $noExp")
            if (skipped.isNotEmpty()) append("\nНет в заказе, не уйдёт (${skipped.size}): " + skipped.take(5).joinToString("; ") + (if (skipped.size > 5) "…" else ""))
        }
        ready = jr.isNotEmpty()
        if (jr.isEmpty()) err = "Нет посчитанных позиций из этого заказа"
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Принять на сайте · " + o.number) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(info, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(wb, { wb = it }, label = { Text("Номер накладной") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(truck, { truck = it }, label = { Text("Номер грузовика") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(date, { date = it }, label = { Text("Дата приёма (дд.мм.гггг)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (err.isNotBlank()) Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Text("Откроется окно сайта, количество и сроки внесутся сами. Проверьте и нажмите «Провести» на сайте.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Button(enabled = ready, onClick = {
                scope.launch {
                    val (jr, _) = withContext(Dispatchers.IO) { Recon.jobRows(ctx, rows.toList(), d) }
                    if (jr.isEmpty()) { err = "Нет посчитанных позиций из этого заказа"; return@launch }
                    val j = RecvJob(o.id, o.number, o.supplier)
                    j.waybill = wb.trim(); j.truck = truck.trim(); j.date = date.trim().ifBlank { ReceiveStore.today() }
                    jr.forEach { j.rows.add(it) }
                    CoglasAuto.start(ctx, j)
                    if (CoglasAuto.running) {
                        CoglasState.tab = 1
                        TabNav.jobAction = "coglas"
                        onStarted()
                    } else err = "Не удалось запустить. Откройте окно Coglas и войдите на сайт."
                }
            }) { Text("Начать") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } }
    )
}
