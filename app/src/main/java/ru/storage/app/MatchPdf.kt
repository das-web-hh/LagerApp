package ru.storage.app

import android.content.Context
import android.util.Base64
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Строка результата сверки. plan == null — товара нет в накладной. */
class MatchLine(
    val name: String, val invName: String, val barcode: String, val plan: Double?, val fact: Double,
    val defect: String, val expiry: String, val photos: List<String>
) {
    val group: Int
        get() = when {
            plan == null -> 3
            fact <= 0.0 && plan > 0.0 -> 2
            fact != plan -> 1
            else -> 0
        }
    val diff: String
        get() = (fact - (plan ?: 0.0)).let { if (it > 0) "+" + fmtQ(it) else if (it < 0) "−" + fmtQ(-it) else "0" }
}

val MATCH_GROUPS = listOf("Расхождения по количеству", "Есть в накладной, не отсканировано", "Отсканировано, нет в накладной")

/** Порядок разделов в окне и в PDF: сначала проблемы, потом совпавшее. */
private val ORDER_OF_GROUPS = listOf(1 to MATCH_GROUPS[0], 2 to MATCH_GROUPS[1], 3 to MATCH_GROUPS[2], 0 to "Совпало")

/** Результат сверки: PDF «результат → накладная → фото». Сохраняется сам в «Документы дня» и на Google Диск. */
object MatchPdf {
    private val lock = Mutex()

    fun lines(job: AutoJob): List<MatchLine> = job.items.toList().filter { it.name.isNotBlank() }.map { r ->
        MatchLine(
            r.name.trim(), r.invName, r.barcode, if (r.extra) null else parseQ(r.qty), parseQ(r.fact), r.defect, r.expiry,
            (listOf(r.photo) + r.defectPhotos.toList()).filter { it.isNotBlank() }
        )
    }

    fun fileName(job: AutoJob) = "IN-Sverka-" + job.bid.filter { it.isLetterOrDigit() }.take(12) + ".pdf"

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun img(bytes: ByteArray): String {
        val mime = if (bytes.size > 2 && bytes[0] == 0xFF.toByte()) "image/jpeg" else "image/png"
        return "data:$mime;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun html(app: Context, job: AutoJob, lines: List<MatchLine>): String {
        val h = StringBuilder(
            "<html><head><meta charset=\"utf-8\"><style>body{font-family:sans-serif;font-size:11px;margin:0}" +
                "h1{font-size:17px}h2{font-size:13px;margin:14px 0 4px}table{width:100%;border-collapse:collapse}" +
                "th,td{border:1px solid #888;padding:3px 4px;text-align:left;vertical-align:top}td.n{text-align:center}" +
                "tr{page-break-inside:avoid}.s{color:#555;font-size:9px}.page{page-break-before:always;text-align:center}" +
                ".page img{max-width:100%;max-height:255mm}.ph{display:inline-block;width:48%;margin:1%;vertical-align:top;" +
                "page-break-inside:avoid}.ph img{max-width:100%;max-height:110mm}</style></head><body>"
        )
        h.append("<h1>Результат сверки</h1><p>")
        h.append("Дата: ").append(SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(Date()))
        if (job.order != "none" && job.order.isNotBlank()) h.append("<br>Заказ: ").append(esc(job.order))
        if (job.sender != "none" && job.sender.isNotBlank()) h.append("<br>Отправитель: ").append(esc(job.sender))
        h.append("<br>Позиций: ${lines.size} · по накладной: ${fmtQ(lines.sumOf { it.plan ?: 0.0 })} шт. · по факту: ${fmtQ(lines.sumOf { it.fact })} шт.")
        h.append("<br>Совпало: ${lines.count { it.group == 0 }} · не совпало: ${lines.count { it.group != 0 }}</p>")
        for ((g, title) in ORDER_OF_GROUPS) {
            val part = lines.filter { it.group == g }
            if (part.isEmpty()) continue
            h.append("<h2>$title (${part.size})</h2><table><tr><th>№</th><th>Наименование</th><th>Штрих-код</th>")
            h.append("<th>Накладная</th><th>Факт</th><th>Разница</th></tr>")
            part.forEachIndexed { i, l ->
                h.append("<tr><td>${i + 1}</td><td>").append(esc(l.name))
                val extra = listOfNotNull(
                    l.invName.takeIf { it.isNotBlank() && !it.equals(l.name, true) }?.let { "в накладной: $it" },
                    l.expiry.takeIf { it.isNotBlank() }?.let { "срок: $it" },
                    l.defect.takeIf { parseQ(it) > 0 }?.let { "брак: $it" }
                )
                extra.forEach { h.append("<div class=\"s\">").append(esc(it)).append("</div>") }
                h.append("</td><td>").append(esc(l.barcode.ifBlank { "—" }))
                h.append("</td><td class=\"n\">").append(l.plan?.let { fmtQ(it) } ?: "—")
                h.append("</td><td class=\"n\">").append(fmtQ(l.fact))
                h.append("</td><td class=\"n\">").append(l.diff).append("</td></tr>")
            }
            h.append("</table>")
        }
        // накладная
        val invoice = File(job.file.path)
        if (invoice.exists() && (invoice.name.endsWith(".pdf", true) || isImageName(invoice.name))) {
            val doc = openPageSource(invoice)
            try {
                for (i in 0 until doc.count) h.append("<div class=\"page\"><img src=\"").append(img(doc.renderBw(i, 1600, false))).append("\"></div>")
            } finally {
                try { doc.close() } catch (e: Exception) { }
            }
        }
        // фото: чёрно-белые или цветные — как задано в настройках печати
        var first = true
        for (l in lines) for (n in l.photos) {
            val f = Media.file(app, n)
            if (!f.exists() && DriveCfg.ready(app)) try { DriveApi.downloadTo(app, n, f) } catch (e: Exception) { f.delete() }
            val b64 = if (f.exists()) PrintPhoto.base64(f) else null
            if (first) { h.append("<div style=\"page-break-before:always\"><h2>Фото</h2>"); first = false }
            h.append("<div class=\"ph\">")
            if (b64 != null) h.append("<img src=\"data:image/jpeg;base64,$b64\"><br>") else h.append("[фото ещё не загружено на Диск]<br>")
            h.append(esc(l.name)).append(" · ").append(esc(l.barcode)).append("</div>")
        }
        if (!first) h.append("</div>")
        return h.append("</body></html>").toString()
    }

    /** Создать (или обновить) PDF и сразу сохранить. null — не получилось. */
    suspend fun build(ctx: Context, job: AutoJob): File? = lock.withLock {
        val app = ctx.applicationContext
        try {
            val lines = lines(job)
            val page = withContext(Dispatchers.IO) { html(app, job, lines) }
            val pdf = HtmlPdf.render(app, page) ?: return@withLock null
            withContext(Dispatchers.IO) {
                val name = fileName(job)
                val file = Media.file(app, name)
                file.writeBytes(pdf)
                val db = ProductDb.get(app)
                db.addUpload(name)
                Media.uploadPending(app, db)
                DayDocs.add(app, name, Session.displayName) // то же имя второй раз в список не добавляется
                file
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        }
    }
}

/** Окно результата: что совпало и что нет; снизу «Отправить» и «Напечатать». */
@Composable
fun MatchResultDialog(job: AutoJob, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(true) }
    var saved by remember { mutableStateOf(false) }
    val lines = MatchPdf.lines(job)

    // сразу при открытии документ создаётся и сохраняется
    LaunchedEffect(job.bid) {
        saved = MatchPdf.build(ctx, job) != null
        busy = false
    }

    fun withPdf(action: suspend (File) -> Unit) {
        busy = true
        scope.launch {
            val f = MatchPdf.build(ctx, job)
            saved = f != null
            if (f == null) Toast.makeText(ctx, "Не удалось создать PDF", Toast.LENGTH_LONG).show() else action(f)
            busy = false
        }
    }
    val title = "Сверка " + job.order.takeIf { it != "none" }.orEmpty()

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(12.dp)) {
                Text("Результат сверки", style = MaterialTheme.typography.headlineSmall)
                Text("Совпало: ${lines.count { it.group == 0 }} · не совпало: ${lines.count { it.group != 0 }}")
                Text(
                    if (busy) "Создаю PDF…" else if (saved) "PDF сохранён в «Документы дня»" else "PDF не сохранён",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (!busy && !saved) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    for ((g, head) in ORDER_OF_GROUPS) {
                        val part = lines.filter { it.group == g }
                        if (part.isEmpty()) continue
                        item {
                            Text(
                                "$head (${part.size})", fontWeight = FontWeight.Bold,
                                color = if (g == 0) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
                            )
                        }
                        items(part) { l ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                Text(l.name)
                                if (l.invName.isNotBlank() && !l.invName.equals(l.name, true))
                                    Text("в накладной: ${l.invName}", style = MaterialTheme.typography.bodySmall)
                                if (l.barcode.isNotBlank()) Text(l.barcode, style = MaterialTheme.typography.bodySmall)
                                if (l.expiry.isNotBlank()) Text("срок: ${l.expiry}", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    "накладная ${l.plan?.let { fmtQ(it) } ?: "—"} · факт ${fmtQ(l.fact)} · разница ${l.diff}",
                                    fontWeight = FontWeight.Medium
                                )
                                HorizontalDivider(Modifier.padding(top = 6.dp))
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { withPdf { f -> sharePdfBytes(ctx, title, withContext(Dispatchers.IO) { f.readBytes() }) } },
                        enabled = !busy, modifier = Modifier.weight(1f)
                    ) { Text("Отправить") }
                    Button(onClick = { withPdf { f -> Printer.printPdf(ctx, title, f) } }, enabled = !busy, modifier = Modifier.weight(1f)) {
                        Text("Напечатать")
                    }
                }
                TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("Закрыть") }
            }
        }
    }
}
