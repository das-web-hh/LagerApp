package ru.storage.app

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Один скан: время, штрих-код, сколько штук (+1; при ручной правке количества — разница), название на момент записи. */
class ScanEvent(val t: Long, val code: String, val n: Double, var name: String = "", val manual: Boolean = false, var article: String = "") {
    /** Кто сканировал — заполняется при загрузке журнала за день. */
    var who: String = ""

    fun toJson(): JSONObject = JSONObject().put("t", t).put("c", code).put("n", n).put("q", name).put("m", manual).put("a", article)

    companion object {
        fun fromJson(j: JSONObject) = ScanEvent(j.optLong("t"), j.optString("c"), j.optDouble("n", 1.0), j.optString("q"), j.optBoolean("m"), j.optString("a"))
    }
}

/** Журнал сканов за день: свёртка по товарам, отправка в Firebase, загрузка за выбранный день. */
object ScanLog {
    private const val CHUNK = 100
    private const val GAP_MS = 15 * 60 * 1000L

    /** Артикул для сравнения: без пробелов, дефисов и точек, строчными. */
    fun normArt(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }

    /** Слова названия для поиска в базе (строчные, от 3 символов). */
    fun terms(name: String): List<String> =
        name.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }.distinct()

    fun dayKey(t: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(t))
    fun dayTitle(t: Long): String = SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY).format(Date(t))
    fun clock(t: Long): String = SimpleDateFormat("HH:mm", Locale.GERMANY).format(Date(t))

    fun keyOf(r: ItemRow): String =
        if (r.barcode.isNotBlank()) "b:" + ManualPlan.zeroless(r.barcode) else "n:" + ManualPlan.nameKey(r.name)

    fun keyOf(e: ScanEvent): String =
        if (e.code.isNotBlank()) "b:" + ManualPlan.zeroless(e.code) else "n:" + ManualPlan.nameKey(e.name)

    /**
     * Приводит журнал к тому, что в списке: если количество поменяли руками (барабан, ввод), разница записывается
     * отдельной строкой журнала «ручная правка» с текущим временем.
     */
    fun reconcile(s: ManualSession) {
        val facts = LinkedHashMap<String, Double>()
        val sample = HashMap<String, ItemRow>()
        for (r in s.rows.toList()) {
            if (ManualPlan.isPlaceholder(r.name) && r.barcode.isBlank()) continue
            val k = keyOf(r)
            facts[k] = (facts[k] ?: 0.0) + parseQ(r.fact)
            sample.putIfAbsent(k, r)
        }
        val logged = HashMap<String, Double>()
        for (e in s.counter.scans.toList()) logged[keyOf(e)] = (logged[keyOf(e)] ?: 0.0) + e.n
        val now = System.currentTimeMillis()
        for ((k, f) in facts) {
            val diff = f - (logged[k] ?: 0.0)
            if (Math.abs(diff) < 0.0005) continue
            val r = sample[k] ?: continue
            s.counter.scans.add(ScanEvent(now, r.barcode.trim(), diff, nameOf(r), manual = true, article = r.article.trim()))
        }
        // имя, которое подтянулось позже скана
        for (e in s.counter.scans.toList()) {
            if (e.name.isNotBlank() && e.article.isNotBlank()) continue
            val r = s.rows.firstOrNull { keyOf(it) == keyOf(e) && !ManualPlan.isPlaceholder(it.name) } ?: continue
            if (e.name.isBlank()) e.name = nameOf(r)
            if (e.article.isBlank()) e.article = r.article.trim()
        }
    }

    fun nameOf(r: ItemRow): String = if (ManualPlan.isPlaceholder(r.name)) "" else r.name.trim()

    // ------------------------------------------------------------ отправка в Firebase

    private fun fs() = FirebaseFirestore.getInstance()

    /** Не отправленные события уходят порциями по CHUNK: scanlog/{сеанс}_{номер}. Повторная запись той же порции безопасна. */
    suspend fun upload(s: ManualSession): Boolean {
        if (Session.user == null) return false
        reconcile(s)
        val all = s.counter.scans.toList()
        if (all.size <= s.scanSent) return true
        val first = s.scanSent / CHUNK
        val last = (all.size - 1) / CHUNK
        return try {
            for (i in first..last) {
                val part = all.subList(i * CHUNK, minOf(all.size, (i + 1) * CHUNK))
                val arr = part.map { e ->
                    hashMapOf<String, Any>("t" to e.t, "c" to e.code, "n" to e.n, "q" to e.name, "m" to e.manual, "a" to e.article)
                }
                val doc = hashMapOf<String, Any>(
                    "session" to s.id, "chunk" to i, "day" to dayKey(s.createdAt), "receiver" to s.receiver,
                    "events" to arr, "updatedAt" to System.currentTimeMillis(),
                    "codes" to part.map { it.code }.filter { it.isNotBlank() }.map { ManualPlan.zeroless(it) }.distinct(),
                    "articles" to part.map { normArt(it.article) }.filter { it.isNotBlank() }.distinct(),
                    "terms" to part.flatMap { terms(it.name) }.distinct().take(80)
                )
                withTimeout(25_000) { fs().collection("scanlog").document("${s.id}_$i").set(doc).awaitIt() }
            }
            s.scanSent = all.size
            true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            false
        }
    }

    /** События выбранного дня: из Firebase (все порции за день) плюс то, что ещё не успело уйти. */
    suspend fun loadDay(day: String, receiver: String, local: List<ManualSession>): List<ScanEvent> {
        val out = ArrayList<ScanEvent>()
        val seenSessions = HashSet<String>()
        try {
            val docs = withTimeout(20_000) { fs().collection("scanlog").whereEqualTo("day", day).get().awaitIt().documents }
            for (d in docs) {
                if (receiver.isNotBlank() && d.getString("receiver").orEmpty() != receiver) continue
                val sid = d.getString("session").orEmpty()
                seenSessions.add(sid)
                val ev = d.get("events") as? List<*> ?: continue
                for (x in ev) {
                    val m = x as? Map<*, *> ?: continue
                    out.add(ScanEvent((m["t"] as? Number)?.toLong() ?: 0L, m["c"]?.toString().orEmpty(),
                        (m["n"] as? Number)?.toDouble() ?: 1.0, m["q"]?.toString().orEmpty(), m["m"] as? Boolean ?: false, m["a"]?.toString().orEmpty())
                        .also { it.who = d.getString("receiver").orEmpty() })
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
        }
        // свои, ещё не отправленные события (и всё, если сети нет)
        for (s in local) {
            reconcile(s)
            val all = s.counter.scans.toList()
            val tail = if (s.id in seenSessions) all.drop(s.scanSent) else all
            for (e in tail) if (dayKey(e.t) == day) { e.who = s.receiver; out.add(e) }
        }
        return out.filter { dayKey(it.t) == day }.sortedBy { it.t }
    }


    // ------------------------------------------------------------ время сканов (для PDF) и поиск на Главной

    /** «09:12» или «09:12–09:20»: один заход на товар; новый начинается, если между сканами больше GAP_MS. */
    private fun stintTimes(sorted: List<ScanEvent>): List<String> {
        val out = ArrayList<String>()
        var from = sorted[0].t
        var last = sorted[0].t
        fun put() { out.add(if (clock(from) == clock(last)) clock(from) else clock(from) + "–" + clock(last)) }
        for (e in sorted) {
            if (e.t - last > GAP_MS) { put(); from = e.t }
            last = e.t
        }
        put()
        return out
    }

    /** Время приёма товара для PDF: «09:12; 15:03–15:20». Ручные правки количества в счёт не идут, если сканы были. */
    fun timeText(events: List<ScanEvent>): String {
        if (events.isEmpty()) return ""
        val real = events.filter { !it.manual }
        val src = (if (real.isEmpty()) events else real).sortedBy { it.t }
        return stintTimes(src).joinToString("; ")
    }

    /** Ключ товара («b:код» или «n:название») → время приёма. */
    fun timeMap(events: List<ScanEvent>): Map<String, String> =
        events.groupBy { keyOf(it) }.mapValues { timeText(it.value) }

    /** События по штрих-кодам за все дни: из Firebase (поле codes) плюс свои, ещё не ушедшие. Для поиска на Главной. */
    suspend fun findEvents(codes: Set<String>, local: List<ManualSession>): List<ScanEvent> {
        val want = codes.map { ManualPlan.zeroless(it) }.filter { it.isNotBlank() }.toSet()
        if (want.isEmpty()) return emptyList()
        val out = ArrayList<ScanEvent>()
        val seenSessions = HashSet<String>()
        try {
            val docs = withTimeout(15_000) {
                fs().collection("scanlog").whereArrayContainsAny("codes", want.take(30)).limit(300).get().awaitIt().documents
            }
            for (d in docs) {
                seenSessions.add(d.getString("session").orEmpty())
                val ev = d.get("events") as? List<*> ?: continue
                for (x in ev) {
                    val m = x as? Map<*, *> ?: continue
                    val c = m["c"]?.toString().orEmpty()
                    if (c.isBlank() || ManualPlan.zeroless(c) !in want) continue
                    out.add(ScanEvent((m["t"] as? Number)?.toLong() ?: 0L, c, (m["n"] as? Number)?.toDouble() ?: 1.0,
                        m["q"]?.toString().orEmpty(), m["m"] as? Boolean ?: false))
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
        }
        for (s in local) {
            if (s.removed) continue
            val all = s.counter.scans.toList()
            val tail = if (s.id in seenSessions) all.drop(s.scanSent) else all
            for (e in tail) if (e.code.isNotBlank() && ManualPlan.zeroless(e.code) in want) out.add(e)
        }
        return out.sortedByDescending { it.t }
    }

    /**
     * События по любому из признаков — штрих-код, артикул, слово названия: из Firebase (поля codes / articles / terms)
     * плюс свои, ещё не ушедшие (они проверяются по match целиком). Для поиска на Главной.
     */
    suspend fun findAny(local: List<ManualSession>, codes: Set<String>, articles: Set<String>, term: String, match: (ScanEvent) -> Boolean): List<ScanEvent> {
        val out = ArrayList<ScanEvent>()
        val seenSessions = HashSet<String>()
        suspend fun run(field: String, values: List<String>, any: Boolean) {
            if (values.isEmpty()) return
            try {
                val col = fs().collection("scanlog")
                val q = if (any) col.whereArrayContainsAny(field, values.take(30)) else col.whereArrayContains(field, values[0])
                val docs = withTimeout(15_000) { q.limit(300).get().awaitIt().documents }
                for (d in docs) {
                    seenSessions.add(d.getString("session").orEmpty())
                    val ev = d.get("events") as? List<*> ?: continue
                    for (x in ev) {
                        val m = x as? Map<*, *> ?: continue
                        val e = ScanEvent((m["t"] as? Number)?.toLong() ?: 0L, m["c"]?.toString().orEmpty(), (m["n"] as? Number)?.toDouble() ?: 1.0,
                            m["q"]?.toString().orEmpty(), m["m"] as? Boolean ?: false, m["a"]?.toString().orEmpty())
                        if (match(e)) out.add(e)
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
        run("codes", codes.map { ManualPlan.zeroless(it) }.filter { it.isNotBlank() }.distinct(), true)
        run("articles", articles.filter { it.isNotBlank() }.distinct(), true)
        if (term.isNotBlank()) run("terms", listOf(term), false)
        for (s in local) {
            if (s.removed) continue
            reconcile(s)
            val all = s.counter.scans.toList()
            val tail = if (s.id in seenSessions) all.drop(s.scanSent) else all
            for (e in tail) if (match(e)) out.add(e)
        }
        return out.distinctBy { "${it.t}|${it.code}|${it.n}|${it.manual}" }.sortedByDescending { it.t }
    }

    /** События, у которых название содержит все слова запроса (для сегодняшних сканов товаров без штрих-кода в каталоге). */
    fun localByName(words: List<String>, local: List<ManualSession>): List<ScanEvent> {
        if (words.isEmpty()) return emptyList()
        val out = ArrayList<ScanEvent>()
        for (s in local) {
            if (s.removed) continue
            for (e in s.counter.scans.toList()) {
                val hay = (e.name + " " + e.code).lowercase()
                if (words.all { hay.contains(it) }) out.add(e)
            }
        }
        return out
    }

    /** Приём по дням: день → товар → время. Для строк «Принято сканером» в поиске. */
    class DayHit(val day: String, val name: String, val code: String, val total: Double, val times: String, val last: Long)

    fun dayHits(events: List<ScanEvent>): List<DayHit> {
        val out = ArrayList<DayHit>()
        for ((_, byKey) in events.groupBy { dayKey(it.t) }.entries.sortedByDescending { it.key }.map { it.key to it.value.groupBy { e -> keyOf(e) } }) {
            for ((_, list) in byKey) {
                val day = dayKey(list[0].t)
                val name = list.map { it.name }.lastOrNull { it.isNotBlank() } ?: ""
                val code = list.map { it.code }.firstOrNull { it.isNotBlank() } ?: ""
                out.add(DayHit(day, name, code, list.sumOf { it.n }, timeText(list), list.maxOf { it.t }))
            }
        }
        return out.sortedByDescending { it.last }
    }

    // ------------------------------------------------------------ свёртка по товарам

    class Stint(val from: Long, val to: Long, val qty: Double)
    class LogItem(val name: String, val code: String, val total: Double, val stints: List<Stint>)

    /** По товару: интервалы «с … по …» (между сканами не больше 15 минут) и сколько штук принято в каждом. */
    fun group(events: List<ScanEvent>): List<LogItem> {
        val by = LinkedHashMap<String, MutableList<ScanEvent>>()
        for (e in events) by.getOrPut(keyOf(e)) { ArrayList() }.add(e)
        val out = ArrayList<LogItem>()
        for ((_, list) in by) {
            val sorted = list.sortedBy { it.t }
            val stints = ArrayList<Stint>()
            var from = sorted[0].t
            var last = sorted[0].t
            var q = 0.0
            for (e in sorted) {
                if (e.t - last > GAP_MS && !e.manual) { stints.add(Stint(from, last, q)); from = e.t; q = 0.0 }
                q += e.n; last = e.t
            }
            stints.add(Stint(from, last, q))
            val name = sorted.map { it.name }.lastOrNull { it.isNotBlank() } ?: ""
            val code = sorted.map { it.code }.firstOrNull { it.isNotBlank() } ?: ""
            out.add(LogItem(name, code, sorted.sumOf { it.n }, stints.filter { Math.abs(it.qty) > 0.0005 }))
        }
        return out.sortedBy { (it.name.ifBlank { it.code }).lowercase() }
    }

    fun shareText(day: String, items: List<LogItem>): String = buildString {
        append("Приём за ").append(day).append('\n')
        for (p in items) {
            append('\n').append(p.name.ifBlank { p.code }).append(" — ").append(fmtQ(p.total)).append(" шт\n")
            for (s in p.stints) {
                append("  ").append(clock(s.from))
                if (clock(s.to) != clock(s.from)) append("–").append(clock(s.to))
                append(": ").append(fmtQ(s.qty)).append('\n')
            }
        }
    }
}

/** «Журнал»: что и когда принято за день; поиск по названию, штрих-коду. */
@Composable
fun ScanJournalScreen(receiver: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    BackHandler(onBack = onBack)
    var dayMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var events by remember { mutableStateOf(emptyList<ScanEvent>()) }
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(dayMs, tick) {
        busy = true
        val local = ManualHolder.sessions.toList()
        events = ScanLog.loadDay(ScanLog.dayKey(dayMs), receiver, local)
        busy = false
    }
    val q = query.trim().lowercase()
    val list = remember(events, q) {
        ScanLog.group(events).filter { q.isEmpty() || it.name.lowercase().contains(q) || it.code.contains(q) }
    }
    fun shift(d: Int) { dayMs = Calendar.getInstance().apply { timeInMillis = dayMs; add(Calendar.DAY_OF_YEAR, d) }.timeInMillis }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Назад") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { shift(-1) }) { Text("‹") }
            Text(ScanLog.dayTitle(dayMs), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { shift(1) }) { Text("›") }
        }
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true, label = { Text("Поиск") },
            keyboardOptions = KeyboardOptions.Default, modifier = Modifier.fillMaxWidth()
        )
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (busy) CircularProgressIndicator(Modifier.padding(end = 8.dp), strokeWidth = 2.dp)
            Text("Товаров: ${list.size} · штук: ${fmtQ(list.sumOf { it.total })}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { tick++ }) { Text("Обновить") }
            TextButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, ScanLog.shareText(ScanLog.dayTitle(dayMs), list))
                }
                ctx.startActivity(Intent.createChooser(send, "Поделиться").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }, enabled = list.isNotEmpty()) { Text("Поделиться") }
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list, key = { it.code + "|" + it.name }) { p ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.Top) {
                            Text(p.name.ifBlank { p.code }, Modifier.weight(1f), fontWeight = FontWeight.Medium, maxLines = 3)
                            Text(fmtQ(p.total) + " шт", fontWeight = FontWeight.Bold)
                        }
                        if (p.code.isNotBlank()) Text(p.code, style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(4.dp))
                        for (s in p.stints) {
                            val t = if (ScanLog.clock(s.to) != ScanLog.clock(s.from)) ScanLog.clock(s.from) + "–" + ScanLog.clock(s.to) else ScanLog.clock(s.from)
                            Row {
                                Text(t, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                Text(fmtQ(s.qty) + " шт", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}
