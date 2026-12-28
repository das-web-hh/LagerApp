package ru.storage.app

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Список сканера + накладная: ИИ читает накладную, затем сопоставляет названия накладной с названиями сайта
 * (они могут отличаться). Количества складывает и сравнивает само приложение, а не ИИ.
 */
object InvoiceMatch {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    var status by mutableStateOf("")
    /** пути партий, для которых надо сразу открыть окно результата */
    val fresh = mutableStateListOf<String>()

    private class Line(val name: String, val qty: Double, val barcode: String)

    private fun prompt(inv: JSONArray, fact: JSONArray) = """
        Match the lines of a supplier invoice to the list of goods actually scanned in our warehouse.
        The same product may be named differently (other language, word order, abbreviations, supplier's own naming).
        Size, colour, variant and weight must be the same product; never match different sizes or colours.
        Quantities are only a hint: they may differ. If unsure, leave the line unmatched.
        Several invoice lines may match one scanned line; one invoice line matches at most one scanned line.
        Answer ONLY with JSON: {"m":[[invoiceIndex,scannedIndex],...]}
        INVOICE [index,name,qty]: $inv
        SCANNED [index,name,qty]: $fact
    """.trimIndent()

    fun run(ctx: Context, job: AutoJob, pdf: Uri) {
        if (status.isNotEmpty()) return
        status = "Читаю накладную…"
        val app = ctx.applicationContext
        scope.launch {
            try {
                merge(app, job, pdf)
            } catch (e: Exception) {
                Toast.makeText(app, "ИИ: ${e.message ?: e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            } finally {
                status = ""
            }
        }
    }

    private suspend fun merge(app: Context, job: AutoJob, pdf: Uri) {
        val db = ProductDb.get(app)
        val dir = File(app.filesDir, "handoff/${job.bid}").also { it.mkdirs() }
        val file = File(dir, "Накладная ${System.currentTimeMillis()}.pdf")
        withContext(Dispatchers.IO) {
            val input = app.contentResolver.openInputStream(pdf) ?: throw RuntimeException("Не удалось открыть скан")
            input.use { i -> file.outputStream().use { o -> i.copyTo(o) } }
        }
        var order = "none"
        var sender = "none"
        val inv = ArrayList<Line>()
        val doc = withContext(Dispatchers.IO) { openPageSource(file) }
        try {
            val n = doc.count
            for (i in 0 until n) {
                status = "ИИ читает лист ${i + 1} из $n…"
                AutoReceiveHolder.aiLock.withLock {
                    withContext(Dispatchers.IO) {
                        val png = doc.renderBw(i)
                        if (i == 0) try {
                            val id = Ai.identify(app, png, 1, n)
                            order = id.order
                            sender = id.sender
                        } catch (e: Exception) {
                        }
                        if (i > 0 && isBlankPage(png)) return@withContext
                        Ai.recognize(app, png, i + 1, n, "", false).items.forEach {
                            inv.add(Line(it.name, parseQ(it.qty), it.barcode))
                        }
                    }
                }
            }
        } finally {
            try { doc.close() } catch (e: Exception) { }
        }
        if (inv.isEmpty()) throw RuntimeException("В накладной не найдено ни одного товара")

        val rows = job.items.toList()
        // сначала по штрих-коду (точно), остальное — ИИ по названию
        val match = HashMap<Int, Int>()
        inv.forEachIndexed { i, l ->
            if (l.barcode.isNotBlank()) {
                val k = rows.indexOfFirst { it.barcode.isNotBlank() && sameBarcode(it.barcode, l.barcode) }
                if (k >= 0) match[i] = k
            }
        }
        val rest = inv.indices.filter { it !in match }
        if (rest.isNotEmpty()) {
            status = "ИИ сверяет названия…"
            val a = JSONArray()
            rest.forEach { a.put(JSONArray().put(it).put(inv[it].name).put(inv[it].qty)) }
            val b = JSONArray()
            rows.forEachIndexed { k, r -> b.put(JSONArray().put(k).put(r.name).put(r.fact)) }
            val text = withContext(Dispatchers.IO) {
                Ai.task(app, "match", JSONObject().put("invoice", a).put("scanned", b), null, true) { prompt(a, b) }
            }
            val s = text.indexOf('{')
            val e = text.lastIndexOf('}')
            if (s < 0 || e <= s) throw RuntimeException("неверный ответ при сверке, повторите")
            val m = JSONObject(text.substring(s, e + 1)).optJSONArray("m") ?: throw RuntimeException("неверный ответ при сверке, повторите")
            for (i in 0 until m.length()) {
                val pair = m.optJSONArray(i) ?: continue
                val x = pair.optInt(0, -1)
                val y = pair.optInt(1, -1)
                if (x in rest && y in rows.indices) match[x] = y
            }
        }

        status = "Заполняю список…"
        // названия — с сайта; чего на сайте нет, называется как в накладной
        val site = try {
            withContext(Dispatchers.IO) { CoglasData.articleIndex() }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Toast.makeText(app, "Сайт Coglas недоступен: названия взяты из накладной", Toast.LENGTH_LONG).show()
            emptyList()
        }
        val items = JSONArray()
        fun put(name: String, inName: String, fromSite: Boolean, qty: String, extra: Boolean, fact: String, r: ItemRow?) {
            items.put(
                JSONObject().put("n", name).put("in", inName).put("sn", fromSite).put("q", qty).put("x", extra).put("f", fact)
                    .put("p", r?.productId ?: "").put("e", r?.expiry ?: "").put("b", r?.barcode ?: "")
                    .put("ph", r?.photo ?: "").put("d", r?.defect ?: "").put("dph", JSONArray(r?.defectPhotos?.toList() ?: emptyList<String>()))
            )
        }
        rows.forEachIndexed { k, r ->
            val mine = match.filterValues { it == k }.keys.sorted()
            val inName = mine.joinToString(" + ") { inv[it].name }
            val hit = site.firstOrNull { it.gtin.isNotBlank() && r.barcode.isNotBlank() && sameBarcode(it.gtin, r.barcode) }
            val name = when {
                hit != null && hit.name.isNotBlank() -> hit.name
                r.fromSite || mine.isEmpty() -> r.name
                else -> inv[mine.first()].name
            }
            val fromSite = hit != null || r.fromSite
            if (mine.isEmpty()) put(name, "", fromSite, "", true, r.fact, r)
            else put(name, inName, fromSite, fmtQ(mine.sumOf { inv[it].qty }), false, r.fact, r)
        }
        inv.forEachIndexed { i, l ->
            if (i !in match) put(l.name, l.name, false, fmtQ(l.qty), false, "0", null)
        }

        // партия пересоздаётся с накладной в качестве документа: при сохранении приёма к нему приложится именно она
        val driveName = withContext(Dispatchers.IO) { Media.importFile(app, file, db, "IN").orEmpty() }
        Media.uploadPending(app, db)
        if (job.removed || job.saved) return
        val o = JSONObject(job.draftJson())
        o.remove("h")
        o.put("sl", false).put("mt", true).put("items", items).put("order", order).put("sender", sender).put("dn", driveName)
        val next = AutoJob(app, IncomingFile(file.name, file.path, driveName), true)
        next.applyDraft(o)
        next.draftId = java.util.UUID.randomUUID().toString()
        val wasOpen = Incoming.openPath == job.file.path
        job.sent = true
        AutoReceiveHolder.remove(job)
        AutoReceiveHolder.jobs.add(next)
        next.flushDraft()
        fresh.add(file.path)
        if (wasOpen) Incoming.openPath = file.path
        // PDF сохраняется сразу, даже если партию уже закрыли
        MatchPdf.build(app, next)
    }

    /** Фото, снятые на другом телефоне, скачиваются с Google Диска (если ещё не дошли — в следующий раз). */
    fun fetchPhotos(ctx: Context, job: AutoJob) {
        val app = ctx.applicationContext
        if (!DriveCfg.ready(app)) return
        val names = job.items.map { it.photo }.filter { it.isNotBlank() && !Media.file(app, it).exists() }
        if (names.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            names.forEach { n ->
                val part = File(Media.file(app, n).path + ".part")
                try {
                    if (DriveApi.downloadTo(app, n, part)) part.renameTo(Media.file(app, n))
                } catch (e: Exception) {
                }
                part.delete()
            }
        }
    }
}

/** Низ «Приёма по имени» для списка сканера: «Сканировать накладную» → «Далее» → сверка ИИ. */
@Composable
fun InvoiceMatchButton(job: AutoJob) {
    val ctx = LocalContext.current
    var pdf by remember(job.bid) { mutableStateOf<Uri?>(null) }
    val scan = rememberBatchScanner(onPdf = { pdf = it }, onCancel = {})
    var show by remember(job.bid) { mutableStateOf(false) }
    if (!Session.isAdmin) return
    if (job.matched) {
        LaunchedEffect(job.file.path) { if (InvoiceMatch.fresh.remove(job.file.path)) show = true }
        OutlinedButton(onClick = { show = true }, modifier = Modifier.fillMaxWidth()) { Text("Результат сверки и PDF") }
        if (show) MatchResultDialog(job) { show = false }
    }
    if (job.saved || !job.scanList) return
    Button(
        onClick = {
            if (!AiCfg.ready(ctx)) Toast.makeText(ctx, "ИИ не настроен: укажите ключ ИИ в настройках", Toast.LENGTH_LONG).show()
            else scan()
        },
        enabled = InvoiceMatch.status.isEmpty(),
        modifier = Modifier.fillMaxWidth().height(56.dp)
    ) { Text("Сканировать накладную") }
    pdf?.let { p ->
        AlertDialog(
            onDismissRequest = { pdf = null },
            title = { Text("Накладная отсканирована") },
            text = { Text("«Далее» — ИИ сверит накладную со списком товаров (${job.items.size}).") },
            confirmButton = { Button(onClick = { pdf = null; InvoiceMatch.run(ctx, job, p) }) { Text("Далее") } },
            dismissButton = { TextButton(onClick = { pdf = null; scan() }) { Text("Переснять") } }
        )
    }
    if (InvoiceMatch.status.isNotEmpty()) {
        AlertDialog(onDismissRequest = {}, title = { Text("Сверка") }, text = { Text(InvoiceMatch.status) }, confirmButton = {})
    }
}
