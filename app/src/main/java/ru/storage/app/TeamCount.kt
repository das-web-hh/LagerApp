package ru.storage.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.concurrent.Executors

/**
 * Приёмки всех пользователей приходят сами: пока человек в приложении, оно «слушает» базу и сразу кладёт новое в телефон.
 * Отметка «докуда скачано» берётся только из того, что пришло с сервера (свои записи на неё не влияют),
 * и с запасом в 3 дня — чтобы не пропустить записи телефона, который долго был без интернета.
 */
object ReceiptsLive {
    /** Растёт, когда из базы пришли изменения: окна перечитывают приёмки. */
    var version by mutableIntStateOf(0)
        private set

    private const val OVERLAP_MS = 3L * 24 * 3600 * 1000
    private var reg: ListenerRegistration? = null
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("receipts_live", Context.MODE_PRIVATE)

    /** Отметка «докуда скачано» (читается при запуске). */
    @Volatile private var mark = 0L

    /** С какого времени изменения запрашивать у базы; 0 — ещё ни разу не скачивали. */
    fun since(): Long = if (mark == 0L) 0L else mark - OVERLAP_MS

    fun start(ctx: Context) {
        stop()
        val app = ctx.applicationContext
        mark = sp(app).getLong("mark", 0L)
        // в первый раз скачиваем всё с начала года — чтобы итоги за месяц и год были полными
        val from = since().takeIf { it > 0L } ?: Calendar.getInstance().apply {
            set(Calendar.DAY_OF_YEAR, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        reg = FirebaseFirestore.getInstance().collection("receipts")
            .whereGreaterThan("updatedAt", from)
            .addSnapshotListener { snap, _ ->
                if (snap == null) return@addSnapshotListener
                val docs = snap.documentChanges
                    .filter { it.type != com.google.firebase.firestore.DocumentChange.Type.REMOVED }
                    .map { it.document }
                val fromServer = !snap.metadata.isFromCache
                val newest = if (!fromServer) 0L else snap.documents
                    .filter { !it.metadata.hasPendingWrites() }
                    .maxOfOrNull { it.getLong("updatedAt") ?: 0L } ?: 0L
                io.execute {
                    try {
                        if (docs.isNotEmpty()) Cloud.applyRemote(ProductDb.get(app), docs)
                        // часы чужого телефона могут спешить: отметку дальше «сейчас» не двигаем
                        val m = minOf(newest, System.currentTimeMillis())
                        if (m > mark) { mark = m; sp(app).edit().putLong("mark", m).apply() }
                        if (docs.isNotEmpty()) main.post { version++ }
                    } catch (e: Exception) {
                    }
                }
            }
    }

    fun stop() {
        reg?.remove()
        reg = null
    }
}

/** Строка подробного списка: что, кто, когда и сколько. */
class GoodLine(val name: String, val who: String, val at: Long, val qty: Double, val key: String)

/** Итог одного человека (или всех вместе) за период. */
class PersonCount(val name: String, val units: Double, val positions: Int, val goods: List<GoodLine>)

object TeamCount {
    private fun num(s: String) = s.trim().replace(',', '.').toDoubleOrNull() ?: 0.0
    fun who(r: Receipt) = r.receiver.trim().ifEmpty { "Без имени" }
    fun key(code: String, name: String) =
        if (code.isNotBlank()) "b:" + code.trim().trimStart('0') else "n:" + name.trim().lowercase()
    private fun key(i: ReceiptItem) = key(i.barcode, i.name)

    fun isMe(name: String) = name.trim().equals(Session.displayName.trim(), ignoreCase = true)

    fun units(list: List<Receipt>): Double = list.sumOf { r -> r.items.sumOf { num(it.qty) } }

    /**
     * Проведённое на сайте (Buchen) записывается приёмкой «site-…» и ещё раз попадает в сеанс «Приём товаров» того же человека.
     * Чтобы не считать дважды, из «site-…» вычитается то, что уже есть у него в остальных приёмках этого дня.
     */
    fun countable(input: List<Receipt>): List<Receipt> {
        // идущий и автосохранённый «Приём товаров» тоже считаются: кнопки «Сохранить приём» для этого не нужно
        // (двойного счёта нет: ManualLive.merge оставляет одну запись на сеанс)
        val all = input
        fun slot(r: Receipt, i: ReceiptItem) = ScanLog.dayKey(r.receivedAt) + "|" + who(r).lowercase() + "|" + key(i)
        val (site, rest) = all.partition { it.id.startsWith("site-") }
        if (site.isEmpty()) return all
        val have = HashMap<String, Double>()
        rest.forEach { r -> r.items.forEach { i -> have.merge(slot(r, i), num(i.qty), Double::plus) } }
        val trimmed = site.mapNotNull { r ->
            val items = r.items.mapNotNull { i ->
                val k = slot(r, i)
                val q = num(i.qty)
                val used = minOf(q, have[k] ?: 0.0)
                if (used > 0.0) have[k] = (have[k] ?: 0.0) - used
                if (q - used > 0.0005) i.copy(qty = fmtQ(q - used)) else null
            }
            if (items.isEmpty()) null else r.copy(items = items)
        }
        return (rest + trimmed).sortedByDescending { it.receivedAt }
    }

    private fun countOf(name: String, list: List<Receipt>): PersonCount {
        val lines = list.flatMap { r ->
            r.items.filter { num(it.qty) > 0.0 }
                .map { GoodLine(it.name.ifBlank { it.barcode }, who(r), r.receivedAt, num(it.qty), key(it)) }
        }.sortedByDescending { it.at }
        return PersonCount(name, lines.sumOf { it.qty }, lines.map { it.key }.distinct().size, lines)
    }

    /** По людям (я — первым) и общий итог. list — уже без двойного счёта. */
    fun byPerson(list: List<Receipt>, from: Long, to: Long): Pair<List<PersonCount>, PersonCount> {
        val cur = list.filter { it.receivedAt >= from && it.receivedAt < to }
        val people = cur.groupBy { who(it).lowercase() }
            .map { (_, g) -> countOf(who(g.first()), g) }
            .filter { it.positions > 0 }
            .sortedWith(compareByDescending<PersonCount> { isMe(it.name) }.thenByDescending { it.units })
        return people to countOf("Все вместе", cur)
    }

    fun dayStart(shiftDays: Int = 0): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_YEAR, shiftDays)
    }.timeInMillis

    fun monthStart(): Long = Calendar.getInstance().apply {
        timeInMillis = dayStart(); set(Calendar.DAY_OF_MONTH, 1)
    }.timeInMillis
}

/** Главная: кто сколько принял — сегодня, вчера, за месяц. */
@Composable
fun TeamCountCard(list: List<Receipt>) {
    var period by remember { mutableIntStateOf(0) }
    val from = when (period) { 0 -> TeamCount.dayStart(); 1 -> TeamCount.dayStart(-1); else -> TeamCount.monthStart() }
    val to = if (period == 1) TeamCount.dayStart() else TeamCount.dayStart(1)
    TeamPeople(list, from, to) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Сегодня", "Вчера", "Месяц").forEachIndexed { i, t ->
                FilterChip(selected = period == i, onClick = { period = i }, label = { Text(t) })
            }
        }
    }
}

/**
 * Карточка «Кто сколько принял»: каждый человек и общий итог за [from, to). list — уже после TeamCount.countable.
 * Нажатие на строку открывает: товар, количество, кто и во сколько.
 */
@Composable
fun TeamPeople(list: List<Receipt>, from: Long, to: Long, chips: @Composable () -> Unit = {}) {
    var open by remember { mutableStateOf<String?>(null) }
    var times by remember { mutableStateOf(emptyMap<String, String>()) }
    val (people, total) = TeamCount.byPerson(list, from, to)

    // за один день время берём по сканам каждого товара; иначе (и для проведённого на сайте) — время приёмки
    val oneDay = to - from <= 26L * 3600 * 1000
    LaunchedEffect(open != null, from, oneDay) {
        times = emptyMap()
        if (open != null && oneDay) {
            times = withContext(Dispatchers.IO) {
                ScanLog.loadDay(ScanLog.dayKey(from), "", ManualHolder.sessions.toList())
                    .groupBy { it.who.trim().lowercase() + "|" + TeamCount.key(it.code, it.name) }
                    .mapValues { ScanLog.timeText(it.value) }
            }
        }
    }

    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text("Кто сколько принял", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            chips()
            if (people.isEmpty()) Text("Проведённых приёмок нет", style = MaterialTheme.typography.bodyMedium)
            else (people + total).forEach { p ->
                val isTotal = p === total
                val me = !isTotal && TeamCount.isMe(p.name)
                if (isTotal) HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth().clickable { open = if (isTotal) "" else p.name }.padding(vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            p.name + if (me) " (вы)" else "",
                            fontWeight = if (isTotal || me) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        Text("позиций: ${p.positions}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(fmtQ(p.units) + " шт ›", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    val shown = open?.let { n -> if (n.isEmpty()) total else people.firstOrNull { it.name == n } }
    if (shown != null) {
        AlertDialog(
            onDismissRequest = { open = null },
            title = { Text("${shown.name}: ${fmtQ(shown.units)} шт") },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(shown.goods) { g ->
                        val time = times[g.who.lowercase() + "|" + g.key]
                            ?: if (oneDay) ScanLog.clock(g.at) else fmtTime(g.at)
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(g.name, style = MaterialTheme.typography.bodyMedium)
                                Text("$time · ${g.who}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(fmtQ(g.qty), fontWeight = FontWeight.Bold)
                        }
                        HorizontalDivider()
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = null }) { Text("Закрыть") } }
        )
    }
}
