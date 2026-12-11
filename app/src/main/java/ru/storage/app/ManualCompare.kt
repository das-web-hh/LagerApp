package ru.storage.app

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** Одна строка сверки: факт (посчитали вручную), накладная, заказ на сайте. null — в этом источнике строки нет. */
class CmpLine(val name: String, val fact: Double?, val doc: Double?, val site: Double?, val note: String = "", val docName: String = "") {
    /** Источники, с которыми сверяем (есть данные): совпало, если во всех них число равно факту. */
    fun ok(hasDoc: Boolean, hasSite: Boolean): Boolean {
        val f = fact ?: 0.0
        if (hasDoc && abs((doc ?: 0.0) - f) > 0.0005) return false
        if (hasSite && abs((site ?: 0.0) - f) > 0.0005) return false
        return true
    }
}

object ManualCompare {
    private class Grp(var name: String, var fact: Double?, var doc: PlanLine?, var site: PlanLine?)

    /** Сверка на телефоне: строки списка (факт) ↔ накладная ↔ заказ на сайте; названия — по коду, артикулу, названию, нестрогому совпадению. */
    fun local(rows: List<ItemRow>, doc: List<PlanLine>, site: List<PlanLine>): List<CmpLine> {
        val gs = ArrayList<Grp>()
        for (r in rows) {
            if (ManualPlan.isPlaceholder(r.name)) continue
            val f = parseQ(r.fact)
            if (f <= 0.0) continue
            val d = ManualPlan.find(doc, r.name, r.barcode, r.article)
            val s = ManualPlan.find(site, r.name, r.barcode, r.article)
            val g = gs.firstOrNull { (d != null && it.doc === d) || (s != null && it.site === s) }
            if (g != null) {
                g.fact = (g.fact ?: 0.0) + f
                if (g.doc == null) g.doc = d
                if (g.site == null) g.site = s
            } else gs.add(Grp(r.name, f, d, s))
        }
        for (d in doc) {
            if (gs.any { it.doc === d }) continue
            val free = site.filter { sl -> gs.none { it.site === sl } }
            val s = ManualPlan.find(free, d.name, d.gtin, d.article)
            gs.add(Grp(s?.name ?: d.name, null, d, s))
        }
        for (s in site) if (gs.none { it.site === s }) gs.add(Grp(s.name, null, null, s))
        // название — с сайта (приоритет): из списка сканирования, затем из заказа; имя из накладной хранится отдельно и только подсказывает
        return gs.map { g ->
            val nm = g.name.takeIf { n -> g.fact != null && n.isNotBlank() } ?: g.site?.name?.ifBlank { null } ?: g.name.ifBlank { null } ?: g.doc?.name ?: "?"
            val dn = g.doc?.name.orEmpty()
            CmpLine(nm, g.fact, g.doc?.qty, g.site?.qty, "", if (dn.isNotBlank() && ManualPlan.nameKey(dn) != ManualPlan.nameKey(nm)) dn else "")
        }
    }

    private fun arr(rows: List<PlanLine>): JSONArray {
        val a = JSONArray()
        for (p in rows.take(150)) a.put(JSONObject().put("n", p.name.take(120)).put("g", p.gtin.take(20)).put("a", p.article.take(30)).put("q", p.qty))
        return a
    }

    private fun factLines(rows: List<ItemRow>): List<PlanLine> =
        rows.filter { !ManualPlan.isPlaceholder(it.name) && parseQ(it.fact) > 0.0 }
            .map { PlanLine(it.name, it.article, it.barcode, parseQ(it.fact)) }

    private fun fmt(l: List<PlanLine>): String = l.joinToString("\n") { "${it.name}|${it.gtin}|${it.article}|${fmtQ(it.qty)}" }

    private fun prompt(f: List<PlanLine>, d: List<PlanLine>, s: List<PlanLine>): String =
        "You compare three lists of ONE goods receipt. F = counted by hand in the warehouse, D = supplier delivery note / invoice, S = order on the website. " +
            "Each line is: name|barcode|article|quantity. Names may be written differently (word order, abbreviations, German/Czech/Dutch/Russian); " +
            "the same product has the same barcode or article, or the same size/weight/volume and similar words. Different sizes are different products.\n" +
            "Pair the lines of the three lists that are the same product. Every input line must appear in exactly one output row. " +
            "Answer with JSON only: {\"lines\":[{\"name\":\"...\",\"f\":number or null,\"d\":number or null,\"s\":number or null,\"note\":\"very short reason if unsure\"}]}. " +
            "Use null where the list has no such product. Use the name from list S if the product is there, otherwise from F, otherwise from D. Do not invent quantities.\n\nF:\n${fmt(f)}\n\nD:\n${fmt(d)}\n\nS:\n${fmt(s)}"

    /** Все данные уходят ИИ, он сводит строки и возвращает таблицу; число расхождений считаем на телефоне заново. Не в главном потоке. */
    fun viaAi(ctx: Context, rows: List<ItemRow>, doc: List<PlanLine>, site: List<PlanLine>): List<CmpLine> {
        val f = factLines(rows)
        val p = JSONObject().put("f", arr(f)).put("d", arr(doc)).put("s", arr(site))
        val text = Ai.task(ctx, "compare", p, null, true) { prompt(f, doc, site) }
        val a = text.indexOf('{')
        val b = text.lastIndexOf('}')
        if (a < 0 || b <= a) throw RuntimeException("ИИ вернул ответ без JSON")
        val cut = text.substring(a, b + 1)
        var o: JSONObject? = null
        for (tail in listOf("", "]}", "}")) {
            try { o = JSONObject(cut + tail); break } catch (e: Exception) { }
        }
        val arr = o?.optJSONArray("lines") ?: throw RuntimeException("ИИ вернул неполный JSON")
        val out = ArrayList<CmpLine>()
        fun num(x: JSONObject, k: String): Double? = if (x.isNull(k) || !x.has(k)) null else x.optDouble(k, Double.NaN).takeIf { !it.isNaN() }
        for (i in 0 until arr.length()) {
            val x = arr.optJSONObject(i) ?: continue
            out.add(CmpLine(x.optString("name"), num(x, "f"), num(x, "d"), num(x, "s"), x.optString("note")))
        }
        if (out.isEmpty()) throw RuntimeException("ИИ не вернул строк")
        return out
    }
}

@Composable
fun CompareDialog(session: ManualSession, onDismiss: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val hasDoc = session.docPlan.isNotEmpty()
    val hasSite = session.sitePlan.isNotEmpty()
    var lines by remember { mutableStateOf(ManualCompare.local(session.rows.toList(), session.docPlan.toList(), session.sitePlan.toList())) }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf("") }
    var byAi by remember { mutableStateOf(false) }
    val bad = lines.filter { !it.ok(hasDoc, hasSite) }
    val good = lines.filter { it.ok(hasDoc, hasSite) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.padding(12.dp)) {
                Text("Сверка: факт ↔ накладная ↔ сайт" + if (byAi) " (ИИ)" else "", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Источники: факт" + (if (hasDoc) ", накладная" else "") + (if (hasSite) ", сайт" else "") + ".",
                    style = MaterialTheme.typography.bodySmall
                )
                if (session.docInfo.isNotBlank()) Text(session.docInfo, style = MaterialTheme.typography.bodySmall)
                if (!hasDoc && !hasSite) Text("Нет данных для сверки: отсканируйте накладную или укажите заказ.", color = Color(0xFFC62828))
                Spacer(Modifier.height(4.dp))
                Row {
                    Text("Совпало: ${good.size}", color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold)
                    Spacer(Modifier.padding(horizontal = 8.dp))
                    Text("Не совпало: ${bad.size}", color = if (bad.isEmpty()) Color(0xFF2E7D32) else Color(0xFFC62828), fontWeight = FontWeight.Bold)
                }
                if (err.isNotBlank()) Text(err, color = Color(0xFFC62828), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(4.dp))
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    items(bad + good) { l ->
                        val okLine = l.ok(hasDoc, hasSite)
                        Column(Modifier.padding(vertical = 4.dp)) {
                            Text((if (okLine) "✓ " else "✕ ") + l.name, color = if (okLine) Color(0xFF2E7D32) else Color(0xFFC62828), fontWeight = FontWeight.Medium)
                            fun v(x: Double?) = if (x == null) "—" else fmtQ(x)
                            Text(
                                "факт ${v(l.fact)}" + (if (hasDoc) " · накладная ${v(l.doc)}" else "") + (if (hasSite) " · сайт ${v(l.site)}" else ""),
                                style = MaterialTheme.typography.bodySmall
                            )
                            if (l.docName.isNotBlank()) Text("в накладной: ${l.docName}", style = MaterialTheme.typography.bodySmall)
                            if (l.note.isNotBlank()) Text(l.note, style = MaterialTheme.typography.bodySmall)
                        }
                        HorizontalDivider()
                    }
                }
                if (busy) Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.height(20.dp))
                    Text("  ИИ сверяет…")
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = !busy && (hasDoc || hasSite),
                        onClick = {
                            busy = true; err = ""
                            val rs = session.rows.toList(); val dl = session.docPlan.toList(); val sl = session.sitePlan.toList()
                            scope.launch {
                                try {
                                    lines = withContext(Dispatchers.IO) { ManualCompare.viaAi(ctx.applicationContext, rs, dl, sl) }
                                    byAi = true
                                } catch (e: Exception) {
                                    if (e is CancellationException) throw e
                                    err = "ИИ: " + (e.message ?: e.javaClass.simpleName)
                                } finally { busy = false }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Сверить через ИИ") }
                    Button(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("Закрыть") }
                }
            }
        }
    }
}
