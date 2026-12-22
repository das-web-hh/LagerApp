package ru.storage.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Документ дня: скан накладной, снятый в рабочий день. Партия документов — на весь день, отправители в ней могут быть разные.
 * file — имя файла в медиа-папке (он же имя на Google Диске); sent — запись уже ушла в базу (Firebase).
 */
class DayDoc(val id: String, val file: String, val addedAt: Long, val receiver: String, var sent: Boolean = false,
    var order: String = "", var sender: String = "") {
    val day: String get() = ScanLog.dayKey(addedAt)
}

/**
 * Документы дня. Каждый скан сразу сохраняется на телефоне и ставится в очередь на Google Диск; запись о нём уходит в базу
 * вместе с журналом сканов (раз в 5 минут, см. ManualHolder.startSync).
 * Удалить документ можно только в день скана: на следующий день он остаётся в базе навсегда.
 */
object DayDocs {
    val items = mutableStateListOf<DayDoc>()
    private var app: Context? = null
    private var loaded = false
    /** Удалённые документы, о которых база ещё не знает. */
    private val gone = HashSet<String>()
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "day_docs.json")

    fun today(): String = ScanLog.dayKey(System.currentTimeMillis())

    /** Удалять можно только в день скана и только свой документ (администратор — любой). */
    fun canDelete(d: DayDoc): Boolean = d.day == today() &&
        (Session.isAdmin || d.receiver.isBlank() || d.receiver.trim().equals(Session.displayName.trim(), ignoreCase = true))

    // ---------------------------------------------------------------- документы других пользователей

    private var reg: com.google.firebase.firestore.ListenerRegistration? = null

    /** Пока человек в приложении, записи о документах всех пользователей приходят из базы сами; файл качается с Диска при открытии. */
    fun listen(ctx: Context) {
        unlisten()
        load(ctx)
        val sp = ctx.applicationContext.getSharedPreferences("daydocs_live", Context.MODE_PRIVATE)
        val mark = sp.getLong("mark", 0L)
        // в первый раз — все документы; потом только изменения, с запасом в 3 дня на телефоны без интернета
        val from = if (mark == 0L) 0L else mark - 3L * 24 * 3600 * 1000
        reg = FirebaseFirestore.getInstance().collection("daydocs")
            .whereGreaterThan("updatedAt", from)
            .addSnapshotListener { snap, _ ->
                if (snap == null) return@addSnapshotListener
                val changes = snap.documentChanges
                    .filter { it.type != com.google.firebase.firestore.DocumentChange.Type.REMOVED }
                    .map { it.document }
                val newest = if (snap.metadata.isFromCache) 0L else snap.documents
                    .filter { !it.metadata.hasPendingWrites() }
                    .maxOfOrNull { it.getLong("updatedAt") ?: 0L } ?: 0L
                // через main: после того как load() выложил свой список
                main.post {
                    var changed = false
                    for (x in changes) {
                        val i = items.indexOfFirst { it.id == x.id }
                        if (x.getBoolean("deleted") == true) {
                            if (i >= 0) { items.removeAt(i); changed = true }
                            continue
                        }
                        val name = x.getString("file").orEmpty()
                        // своя ещё не отправленная правка или своё удаление — главнее
                        if (name.isEmpty() || x.id in gone || (i >= 0 && !items[i].sent)) continue
                        val d = DayDoc(x.id, name, x.getLong("addedAt") ?: 0L, x.getString("receiver").orEmpty(), true,
                            x.getString("order").orEmpty(), x.getString("sender").orEmpty())
                        if (i >= 0) items[i] = d else items.add(d)
                        changed = true
                    }
                    if (changed) {
                        val sorted = items.sortedByDescending { it.addedAt }
                        items.clear(); items.addAll(sorted)
                        save()
                    }
                    val m = minOf(newest, System.currentTimeMillis())
                    if (m > sp.getLong("mark", 0L)) sp.edit().putLong("mark", m).apply()
                }
            }
    }

    fun unlisten() {
        reg?.remove()
        reg = null
    }

    @Synchronized
    fun load(ctx: Context) {
        app = ctx.applicationContext
        if (loaded) return
        loaded = true
        try {
            val f = file(ctx)
            if (!f.exists()) return
            val o = JSONObject(f.readText(Charsets.UTF_8))
            val a = o.optJSONArray("docs") ?: JSONArray()
            val list = ArrayList<DayDoc>()
            for (i in 0 until a.length()) {
                val j = a.getJSONObject(i)
                list.add(DayDoc(j.getString("id"), j.getString("f"), j.optLong("t"), j.optString("r"), j.optBoolean("s"), j.optString("o"), j.optString("n")))
            }
            val g = o.optJSONArray("gone") ?: JSONArray()
            for (i in 0 until g.length()) gone.add(g.getString(i))
            main.post { items.clear(); items.addAll(list.sortedByDescending { it.addedAt }) }
        } catch (e: Exception) {
        }
    }

    private fun save() {
        val ctx = app ?: return
        try {
            val a = JSONArray()
            items.toList().forEach { d -> a.put(JSONObject().put("id", d.id).put("f", d.file).put("t", d.addedAt).put("r", d.receiver).put("s", d.sent).put("o", d.order).put("n", d.sender)) }
            val o = JSONObject().put("docs", a).put("gone", JSONArray(gone.toList()))
            file(ctx).writeText(o.toString(), Charsets.UTF_8)
        } catch (e: Exception) {
        }
    }

    /** Новый документ в партии сегодняшнего дня. Можно вызывать из любого потока. */
    fun add(ctx: Context, mediaName: String, receiver: String) {
        load(ctx)
        val d = DayDoc(UUID.randomUUID().toString(), mediaName, System.currentTimeMillis(), receiver)
        main.post {
            if (items.none { it.file == mediaName }) {
                items.add(0, d)
                save()
                syncSoon()
                recognize(ctx.applicationContext, d)
            }
        }
    }

    /** Сразу после скана: номер заказа EB и отправитель. Не нашлось — в списке просто «Документ · время». */
    private fun recognize(ctx: Context, d: DayDoc) {
        scope.launch {
            try {
                val f = Media.load(ctx, d.file) ?: return@launch
                val h = recognizeDocHeader(ctx, android.net.Uri.fromFile(f))
                if (h.order.isBlank() && h.sender.isBlank()) return@launch
                main.post {
                    d.order = h.order; d.sender = h.sender
                    val i = items.indexOf(d)
                    if (i >= 0) items[i] = DayDoc(d.id, d.file, d.addedAt, d.receiver, false, h.order, h.sender)
                    save()
                    syncSoon()
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
    }

    /** Убрать документ из партии (только в день скана). Файл стирается, если он не нужен приёму как накладная. */
    fun delete(ctx: Context, d: DayDoc): Boolean {
        if (!canDelete(d)) return false
        items.remove(d)
        if (d.sent) gone.add(d.id)
        save()
        syncSoon()
        val app = ctx.applicationContext
        scope.launch {
            try {
                val db = ProductDb.get(app)
                val usedAsInvoice = db.allReceipts().any { d.file in it.invoices }
                if (!usedAsInvoice) Media.discard(app, db, listOf(d.file))
            } catch (e: Exception) {
            }
        }
        return true
    }

    @Volatile private var syncing = false

    /** Отправить в базу новые записи и пометки об удалении. Запускается каждые 5 минут и при сворачивании приложения. */
    fun syncSoon() {
        if (syncing || app == null) return
        scope.launch { sync() }
    }

    private suspend fun sync() {
        if (Session.user == null || syncing) return
        syncing = true
        try {
            val fs = FirebaseFirestore.getInstance()
            for (d in items.toList().filter { !it.sent }) {
                val doc = hashMapOf<String, Any>(
                    "day" to d.day, "file" to d.file, "addedAt" to d.addedAt, "receiver" to d.receiver, "order" to d.order, "sender" to d.sender,
                    "deleted" to false, "updatedAt" to System.currentTimeMillis()
                )
                withTimeout(25_000) { fs.collection("daydocs").document(d.id).set(doc, SetOptions.merge()).awaitIt() }
                d.sent = true
                main.post { save() }
            }
            for (id in gone.toList()) {
                val doc = hashMapOf<String, Any>("deleted" to true, "updatedAt" to System.currentTimeMillis())
                withTimeout(25_000) { fs.collection("daydocs").document(id).set(doc, SetOptions.merge()).awaitIt() }
                gone.remove(id)
                main.post { save() }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
        } finally {
            syncing = false
        }
    }

    // ---------------------------------------------------------------- список товаров за день (для PDF)

    private fun dayStart(day: String): Long =
        try { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(day)?.time ?: 0L } catch (e: Exception) { 0L }

    fun dayTitle(day: String): String = dayStart(day).let { if (it == 0L) day else ScanLog.dayTitle(it) }

    /**
     * Что принято за день, одним списком: приёмки дня + то, что ещё считается в открытом сеансе «Приём вручную».
     * Один и тот же товар от разных отправителей складывается в общее количество. Вызывать не в главном потоке.
     */
    suspend fun dayLines(ctx: Context, day: String, receiver: String = ""): List<ReportLine> {
        val from = dayStart(day)
        val cal = Calendar.getInstance().apply { timeInMillis = from; add(Calendar.DAY_OF_YEAR, 1) }
        val raw = ArrayList<ReportLine>()
        withContext(Dispatchers.IO) {
            for (r in ProductDb.get(ctx).receiptsBetween(from, cal.timeInMillis)) {
                for (ri in r.items) {
                    val q = parseQ(ri.qty)
                    if (q <= 0.0) continue
                    raw.add(ReportLine(ri.name.trim().ifBlank { ri.barcode.ifBlank { "–" } }, true, "", ri.barcode.trim(), q, parseQ(ri.defect), ScanLog.clock(r.receivedAt)))
                }
            }
        }
        for (s in ManualHolder.sessions.toList()) {
            if (s.removed || ScanLog.dayKey(s.createdAt) != day) continue
            raw.addAll(ManualReport.lines(s))
        }
        // время приёма: по журналу сканов (всё, что сканировал за день), иначе время приёмки
        val tm = try { ScanLog.timeMap(ScanLog.loadDay(day, receiver, ManualHolder.sessions.toList())) } catch (e: Exception) { if (e is CancellationException) throw e; emptyMap() }
        val out = LinkedHashMap<String, ReportLine>()
        val exp = HashMap<String, LinkedHashSet<String>>()
        for (l in raw) {
            val k = if (l.barcode.isNotBlank()) "b:" + ManualPlan.zeroless(l.barcode) else "n:" + ManualPlan.nameKey(l.name)
            if (l.time.isNotBlank()) exp.getOrPut(k) { LinkedHashSet() }.add(l.time)
            val ex = out[k]
            out[k] = if (ex == null) l else ReportLine(
                ex.name, ex.fromSite && l.fromSite, ex.article.ifBlank { l.article }, ex.barcode.ifBlank { l.barcode },
                ex.fact + l.fact, ex.defect + l.defect, ""
            )
        }
        return out.entries.map { (k, l) ->
            ReportLine(l.name, l.fromSite, l.article, l.barcode, l.fact, l.defect, tm[k] ?: exp[k]?.joinToString("; ") ?: l.time)
        }.sortedBy { it.name.lowercase() }
    }
}

/**
 * В карточке приёмки: «Скан накладной» того же дня того же человека, а также скан с тем же номером заказа (чей бы ни был).
 * Свёрнуто, чтобы не качать файлы без нужды.
 */
@Composable
fun ReceiptDayDocs(r: Receipt) {
    val ctx = LocalContext.current
    remember { DayDocs.load(ctx); 0 }
    val day = ScanLog.dayKey(r.receivedAt)
    val order = r.orderNo.trim().takeIf { it.isNotBlank() && it != "none" }
    fun sameOrder(d: DayDoc) = order != null && d.order.trim().equals(order, ignoreCase = true)
    val docs = DayDocs.items
        .filter { it.file !in r.invoices }
        .filter {
            sameOrder(it) || (it.day == day && (it.receiver.isBlank() || r.receiver.isBlank() ||
                it.receiver.trim().equals(r.receiver.trim(), ignoreCase = true)))
        }
        .sortedWith(compareByDescending<DayDoc> { sameOrder(it) }.thenBy { it.addedAt })
    if (docs.isEmpty()) return
    var open by remember(r.id) { mutableStateOf<String?>(null) }

    Spacer(Modifier.height(20.dp))
    Text("Сканы накладных (${docs.size})", style = MaterialTheme.typography.titleMedium)
    docs.forEach { d ->
        val title = listOf(d.order, d.sender).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "Документ" }
        TextButton(onClick = { open = if (open == d.id) null else d.id }, modifier = Modifier.fillMaxWidth()) {
            Text(
                "$title · ${ScanLog.dayTitle(d.addedAt)} ${ScanLog.clock(d.addedAt)}" +
                    (if (d.receiver.isNotBlank()) " · ${d.receiver}" else "") + if (open == d.id) "  ▲" else "  ▼",
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (open == d.id) InlineDoc(d.file)
    }
}

/**
 * Скан документа в партию сегодняшнего дня: камера документа → выравнивание → телефон, Диск и база.
 * Одна и та же функция у кнопки «Скан накладной» в «Приёме товаров», у «Сканировать документ» в документах дня
 * и у долгого нажатия на жёлто-оранжевую кнопку в шапке сайта. С товарами документ связывает дата приёма.
 */
@Composable
fun rememberDayDocScanner(receiver: String): () -> Unit {
    val ctx = LocalContext.current
    return rememberDocScannerFor { uri ->
        thread {
            val saved = try {
                // кривой скан выравнивается, как и при сканировании с главного экрана
                val pdf = ScanFix.fix(ctx, uri)
                val db = ProductDb.get(ctx)
                val name = Media.importUri(ctx, pdf, db, "IN")
                Media.uploadPending(ctx, db)
                if (name != null) { DayDocs.add(ctx, name, receiver); true } else false
            } catch (e: Exception) { false }
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(ctx.applicationContext, if (saved) "Документ сохранён" else "Документ не сохранён", Toast.LENGTH_LONG).show()
            }
        }
    }
}

/**
 * Окно «Документы дня»: сканы накладных за день (партия на весь день, отправители разные), открыть, удалить (только в день скана)
 * и отправить PDF через «Поделиться» (WhatsApp и др.): «список + накладные» или «только список».
 */
@Composable
fun DayDocsScreen(receiver: String, onBack: () -> Unit, initialDay: String? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    remember { DayDocs.load(ctx); 0 }
    BackHandler(onBack = onBack)
    val todayKey = DayDocs.today()
    var day by remember { mutableStateOf(initialDay ?: todayKey) }
    val days = (DayDocs.items.map { it.day } + todayKey + listOfNotNull(initialDay)).distinct().sortedDescending()
    val docs = DayDocs.items.filter { it.day == day }.sortedBy { it.addedAt }
    var askDelete by remember { mutableStateOf<DayDoc?>(null) }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf("") }
    val tf = remember { SimpleDateFormat("HH:mm", Locale.GERMANY) }

    val startScan = rememberDayDocScanner(receiver)

    fun sharePdf(withDocs: Boolean) {
        busy = true; err = ""
        scope.launch {
            try {
                val lines = DayDocs.dayLines(ctx, day, receiver)
                val files = if (withDocs) docs.mapIndexedNotNull { i, d ->
                    Media.load(ctx, d.file)?.let { f -> ManualReport.DayFile(f, "Anlage ${i + 1}/${docs.size} · ${tf.format(Date(d.addedAt))} Uhr") }
                } else emptyList()
                if (withDocs && files.size < docs.size) err = "Не все документы загружены (нет файла на телефоне и на Диске): ${docs.size - files.size}"
                val bytes = withContext(Dispatchers.Default) { ManualReport.buildDay(DayDocs.dayTitle(day), lines, receiver, docs.size, files) }
                ManualReport.shareDay(ctx, day, bytes, withDocs)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                err = "PDF не создан: " + (e.message ?: e.javaClass.simpleName)
            } finally { busy = false }
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("‹ Назад") }
            Text("Документы дня", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) {
            items(days) { k ->
                val label = (if (k == todayKey) "Сегодня · " else "") + DayDocs.dayTitle(k)
                if (k == day) FilledTonalButton(onClick = { day = k }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)) { Text(label) }
                else OutlinedButton(onClick = { day = k }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)) { Text(label) }
            }
        }
                if (day == todayKey) {
            Button(onClick = startScan, modifier = Modifier.fillMaxWidth()) { Text("Сканировать документ") }
            Spacer(Modifier.height(8.dp))
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(docs) { _, d ->
                val title = listOf(d.order, d.sender).filter { it.isNotBlank() }.joinToString(" · ")
                    .ifBlank { "Документ · ${tf.format(Date(d.addedAt))}" }
                Card(
                    Modifier.fillMaxWidth().clickable {
                        scope.launch {
                            val f = Media.load(ctx, d.file)
                            if (f != null) Media.open(ctx, d.file)
                            else Toast.makeText(ctx, "Файл не найден на телефоне и на Диске", Toast.LENGTH_LONG).show()
                        }
                    }
                ) {
                    Row(Modifier.padding(start = 14.dp, top = 6.dp, bottom = 6.dp, end = 4.dp).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(title, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        if (DayDocs.canDelete(d)) TextButton(onClick = { askDelete = d }) { Text("✕") }
                    }
                }
            }
        }
        if (err.isNotBlank()) Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(6.dp))
        Text("Отправить PDF (WhatsApp и др.)", style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(enabled = !busy, onClick = { sharePdf(true) }, modifier = Modifier.weight(1f)) { Text(if (busy) "PDF…" else "Список + накладные") }
            OutlinedButton(enabled = !busy, onClick = { sharePdf(false) }, modifier = Modifier.weight(1f)) { Text(if (busy) "PDF…" else "Только список") }
        }
    }
    askDelete?.let { d ->
        AlertDialog(
            onDismissRequest = { askDelete = null },
            title = { Text("Удалить документ?") },
            text = { Text("Документ от ${tf.format(Date(d.addedAt))} будет удалён. Это возможно только сегодня.") },
            confirmButton = { Button(onClick = { DayDocs.delete(ctx, d); askDelete = null }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { askDelete = null }) { Text("Отмена") } }
        )
    }
}
