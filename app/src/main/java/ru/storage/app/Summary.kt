package ru.storage.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** Печать через системную службу печати Android (можно выбрать принтер или «Сохранить как PDF»). */
object Printer {
    private var current: WebView? = null

    /** Поля страницы в мм → «милы» (1/1000 дюйма). Принтер физически не печатает у самого края листа, поэтому поля 0 нельзя: обрезается верхняя строка и края. */
    private fun margins(mm: Int): PrintAttributes.Margins {
        val mils = (mm * 1000 / 25.4).toInt()
        return PrintAttributes.Margins(mils, mils, mils, mils)
    }

    /** record = true: копия напечатанного попадает в «Документы»; печать всегда пишется в «Журнал». */
    fun print(ctx: Context, jobName: String, html: String, record: Boolean = true, noMargins: Boolean = false, key: String = "") {
        var c: Context? = ctx
        while (c is ContextWrapper && c !is Activity) c = c.baseContext
        val activity = c as? Activity ?: return
        Journal.log("Печать", "Печать: " + jobName.replace('_', ' ').trim())
        if (record) DocStore.recordPrinted(ctx, jobName, html, key)
        val wv = WebView(activity)
        var done = false
        // альбомный документ (метка в HTML из редактора) печатается как альбомный
        val land = html.contains("name=\"x-landscape\"")
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                if (done) return
                done = true
                val pm = activity.getSystemService(Context.PRINT_SERVICE) as PrintManager
                pm.print(
                    jobName,
                    view.createPrintDocumentAdapter(jobName),
                    PrintAttributes.Builder().setMediaSize(
                        if (land) PrintAttributes.MediaSize.ISO_A4.asLandscape() else PrintAttributes.MediaSize.ISO_A4
                    )
                        .setMinMargins(margins(if (noMargins) 6 else 12))
                        .build()
                )
            }
        }
        current = wv
        wv.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
    }

    /** Печать готового PDF-файла как есть. */
    fun printPdf(ctx: Context, jobName: String, file: java.io.File) {
        var c: Context? = ctx
        while (c is ContextWrapper && c !is Activity) c = c.baseContext
        val activity = c as? Activity ?: return
        Journal.log("Печать", "Печать: " + jobName.replace('_', ' ').trim())
        val pm = activity.getSystemService(Context.PRINT_SERVICE) as PrintManager
        pm.print(jobName, object : android.print.PrintDocumentAdapter() {
            override fun onLayout(
                old: PrintAttributes?, new: PrintAttributes?, cancel: android.os.CancellationSignal?,
                cb: LayoutResultCallback, extras: android.os.Bundle?
            ) {
                if (cancel?.isCanceled == true) {
                    cb.onLayoutCancelled()
                    return
                }
                cb.onLayoutFinished(
                    android.print.PrintDocumentInfo.Builder(jobName.replace(Regex("[\\\\/:*?\"<>|]"), "_") + ".pdf")
                        .setContentType(android.print.PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                        .setPageCount(android.print.PrintDocumentInfo.PAGE_COUNT_UNKNOWN)
                        .build(),
                    true
                )
            }

            override fun onWrite(
                pages: Array<out android.print.PageRange>?, dest: android.os.ParcelFileDescriptor,
                cancel: android.os.CancellationSignal?, cb: WriteResultCallback
            ) {
                try {
                    java.io.FileInputStream(file).use { i ->
                        java.io.FileOutputStream(dest.fileDescriptor).use { o -> i.copyTo(o) }
                    }
                    cb.onWriteFinished(arrayOf(android.print.PageRange.ALL_PAGES))
                } catch (e: Exception) {
                    cb.onWriteFailed(e.message)
                }
            }
        }, null)
    }
}

private class Line(
    val name: String,
    val plan: Double,
    val fact: Double,
    val defect: Double,
    val extra: Boolean,
    val article: String = "",
    val barcode: String = "",
    val weight: String = ""
)

/** kind: 0 — совпало, 1 — недостача, 2 — излишек, 3 — нет в плане. */
private class Status(val kind: Int, val diff: Double)

private fun num(s: String): Double = normalizeQty(s).toDoubleOrNull() ?: 0.0

private fun fmtNum(d: Double): String =
    if (d == Math.floor(d)) d.toLong().toString()
    else String.format(Locale.ROOT, "%.2f", d).trimEnd('0').trimEnd('.')

private fun lines(job: AutoJob): List<Line> = job.items.filter { it.name.trim().isNotEmpty() }.map {
    val info = ArticleLookup.app?.let { c -> ArticleLookup.info(ProductDb.get(c), it) } ?: ArticleLookup.Info(it.article.trim(), it.barcode.trim(), "")
    Line(it.name.trim(), if (it.extra) 0.0 else num(it.qty), num(it.fact), num(it.defect), it.extra, info.article, info.barcode, info.weight)
}

private fun statusOf(l: Line): Status = when {
    l.extra && l.fact > 0 -> Status(3, l.fact)
    l.extra -> Status(0, 0.0)
    l.fact < l.plan -> Status(1, l.plan - l.fact)
    l.fact > l.plan -> Status(2, l.fact - l.plan)
    else -> Status(0, 0.0)
}

/** Штрихкода нет ни в накладной, ни в каталоге, ни на сайте COGLAS: строка остаётся как есть (код не придумывается) и идёт в расхождения. */
private fun noCode(l: Line): Boolean = l.name.isNotBlank() && l.barcode.isBlank()

private fun art(l: Line) = ArticleLookup.subHtml(l.article, l.barcode, l.weight) + eanSvg(l.barcode)

/** Штрихкод EAN-13 (UPC-A как EAN-13) полосами, чтобы его можно было сканировать с листа или экрана. Неверный код — пусто. */
private fun eanSvg(code: String): String {
    val c = code.trim().let { if (it.length == 12) "0$it" else it }
    if (c.length != 13 || c.any { it !in '0'..'9' }) return ""
    val d = c.map { it - '0' }
    if ((10 - (0..11).sumOf { d[it] * if (it % 2 == 0) 1 else 3 } % 10) % 10 != d[12]) return ""
    val l = listOf("0001101", "0011001", "0010011", "0111101", "0100011", "0110001", "0101111", "0111011", "0110111", "0001011")
    val parity = listOf("LLLLLL", "LLGLGG", "LLGGLG", "LLGGGL", "LGLLGG", "LGGLLG", "LGGGLL", "LGLGLG", "LGLGGL", "LGGLGL")[d[0]]
    fun r(n: Int) = l[n].map { if (it == '1') '0' else '1' }.joinToString("")
    val bits = "101" + (1..6).joinToString("") { if (parity[it - 1] == 'L') l[d[it]] else r(d[it]).reversed() } +
        "01010" + (7..12).joinToString("") { r(d[it]) } + "101"
    val bars = bits.indices.filter { bits[it] == '1' }.joinToString("") { "M${it + 10} 0h1v40h-1z" }
    // белые поля по бокам нужны сканеру
    return "<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 115 40' preserveAspectRatio='none' " +
        "style='display:block;width:32mm;height:10mm;background:#fff'><path fill='#000' d='$bars'/></svg>"
}

private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/** full = общий акт (все позиции); иначе только расхождения. null — расхождений нет. Язык(и) — по настройкам печати. */
private fun buildReport(ctx: Context, job: AutoJob, f: IncomingFile, receiver: String, full: Boolean, qrHtml: String = ""): String? {
    val ls = lines(job)
    val short = ls.filter { statusOf(it).kind == 1 }
    val excess = ls.filter { statusOf(it).kind == 2 }
    val extra = ls.filter { statusOf(it).kind == 3 }
    val defects = ls.filter { it.defect > 0 }
    val noCodes = ls.filter { noCode(it) }
    if (!full && short.isEmpty() && excess.isEmpty() && extra.isEmpty() && defects.isEmpty() && noCodes.isEmpty()) return null

    val now = System.currentTimeMillis()
    val (truck, trailer) = job.vehicle()
    val info = DocLayout.info(
        buildList {
            add(tr("sender") to job.sender)
            add(tr("order") to job.order)
            if (truck.isNotEmpty()) add(tr("truck") to truck)
            if (trailer.isNotEmpty()) add(tr("trailer") to trailer)
            add(tr("doc_time") to job.stamp)
            add(tr("received_by") to receiver)
            add(tr("printed") to fmtTime(now))
        }
    )
    val top = DocLayout.top(info, DocLayout.title(if (full) "title_full" else "title_diff"))
    val sb = StringBuilder()

    if (full) {
        sb.append("<h2>${tr("state_h")}</h2><table class='dt'><tr><th>${trb("th_no")}</th><th>${trb("th_item")}</th><th>${trb("th_plan")}</th><th>${trb("th_fact")}</th>")
        sb.append("<th>${trb("th_defect")}</th><th>${trb("th_good")}</th><th>${trb("th_diff")}</th><th>${trb("th_status")}</th></tr>")
        var tp = 0.0
        var tf = 0.0
        var td = 0.0
        ls.forEachIndexed { i, l ->
            val st = statusOf(l)
            val diff = l.fact - l.plan
            val (cls, text) = when (st.kind) {
                1 -> "bad" to tr("st_short")
                2 -> "warn" to tr("st_excess")
                3 -> "bad" to tr("st_extra")
                else -> "ok" to tr("st_ok")
            }
            tp += l.plan
            tf += l.fact
            td += l.defect
            sb.append("<tr><td>${i + 1}</td><td>${esc(l.name)}${art(l)}</td><td class='n'>${fmtNum(l.plan)}</td>")
            sb.append("<td class='n'>${fmtNum(l.fact)}</td><td class='n'>${fmtNum(l.defect)}</td>")
            sb.append("<td class='n'>${fmtNum(l.fact - l.defect)}</td>")
            sb.append("<td class='n'>${if (diff > 0) "+" else ""}${fmtNum(diff)}</td>")
            sb.append("<td class='$cls'>$text${if (l.defect > 0) ", " + tr("th_defect") else ""}${if (noCode(l)) ", " + tr("th_nocode_note") else ""}</td></tr>")
        }
        sb.append("<tr class='tot'><th></th><th>${trb("total")}</th><th class='n'>${fmtNum(tp)}</th><th class='n'>${fmtNum(tf)}</th>")
        sb.append("<th class='n'>${fmtNum(td)}</th><th class='n'>${fmtNum(tf - td)}</th><th></th><th></th></tr>")
        sb.append("</table>")
    } else {
        if (short.isNotEmpty()) {
            sb.append("<h2>${tr("h_short")}</h2><table class='dt'><tr><th>${trb("th_item")}</th><th>${trb("th_plan")}</th><th>${trb("th_fact")}</th><th>${trb("th_missing")}</th></tr>")
            short.forEach {
                sb.append("<tr><td>${esc(it.name)}${art(it)}</td><td class='n'>${fmtNum(it.plan)}</td><td class='n'>${fmtNum(it.fact)}</td>")
                sb.append("<td class='n bad'>${fmtNum(it.plan - it.fact)}</td></tr>")
            }
            sb.append("</table>")
        }
        if (excess.isNotEmpty()) {
            sb.append("<h2>${tr("h_excess")}</h2><table class='dt'><tr><th>${trb("th_item")}</th><th>${trb("th_plan")}</th><th>${trb("th_fact")}</th><th>${trb("th_surplus")}</th></tr>")
            excess.forEach {
                sb.append("<tr><td>${esc(it.name)}${art(it)}</td><td class='n'>${fmtNum(it.plan)}</td><td class='n'>${fmtNum(it.fact)}</td>")
                sb.append("<td class='n warn'>${fmtNum(it.fact - it.plan)}</td></tr>")
            }
            sb.append("</table>")
        }
        if (extra.isNotEmpty()) {
            sb.append("<h2>${tr("h_extra")}</h2><table class='dt'><tr><th>${trb("th_item")}</th><th>${trb("th_arrived")}</th></tr>")
            extra.forEach { sb.append("<tr><td>${esc(it.name)}${art(it)}</td><td class='n bad'>${fmtNum(it.fact)}</td></tr>") }
            sb.append("</table>")
        }
        if (defects.isNotEmpty()) {
            sb.append("<h2>${tr("h_defects")}</h2><table class='dt'><tr><th>${trb("th_item")}</th><th>${trb("th_recv_total")}</th><th>${trb("th_defect")}</th></tr>")
            defects.forEach {
                sb.append("<tr><td>${esc(it.name)}${art(it)}</td><td class='n'>${fmtNum(it.fact)}</td><td class='n bad'>${fmtNum(it.defect)}</td></tr>")
            }
            sb.append("</table>")
        }
    }
    if (noCodes.isNotEmpty()) {
        sb.append("<h2>${tr("h_nocode")}</h2><table class='dt'><tr><th>${trb("th_no")}</th><th>${trb("th_item")}</th><th>${trb("th_fact")}</th></tr>")
        noCodes.forEachIndexed { i, l ->
            sb.append("<tr><td>${i + 1}</td><td>${esc(l.name)}${art(l)}</td><td class='n'>${fmtNum(l.fact)}</td></tr>")
        }
        sb.append("</table>")
    }
    return DocLayout.page(top, sb.toString(), (if (qrHtml.isNotBlank()) "<div>$qrHtml</div>" else "<div></div>") + DocLayout.signBlock(receiver, now), after = itemPhotosHtml(ctx, job))
}

/** Фото документа: новых товаров и брака (они же печатаются на последних листах). */
private fun photosOf(job: AutoJob): List<String> =
    job.items.flatMap { listOf(it.photo) + (if (num(it.defect) > 0) it.defectPhotos.toList() else emptyList()) }.filter { it.isNotBlank() }

/** Номер документа для QR: из штампа времени накладной, а без него короткий код по имени файла. */
private fun qrNumberOf(job: AutoJob): String {
    val st = job.stamp.filter { it.isLetterOrDigit() }
    return if (st.length >= 8) "R$st" else "R" + Integer.toHexString(job.file.name.hashCode()).uppercase().padStart(8, '0')
}

/** Данные одного фото для листов по N штук: (base64, подпись); null — файла нет. */
private fun photoData(ctx: Context, photo: String, caption: String): Pair<String, String>? = try {
    val f = Media.file(ctx, photo)
    if (!f.exists() || f.length() == 0L) null else PrintPhoto.base64(f)?.let { it to caption }
} catch (e: Exception) {
    null
}

/** Одна фото-карточка 6×8 см с подписью; null — файла нет. */
private fun photoCardHtml(ctx: Context, photo: String, caption: String): String? {
    return try {
        val f = Media.file(ctx, photo)
        if (!f.exists() || f.length() == 0L) return null
        val b64 = PrintPhoto.base64(f) ?: return null
        "<div class='ip'><div class='im'><img src='data:image/jpeg;base64,$b64'></div><div class='cp'>${esc(caption)}</div></div>"
    } catch (e: Exception) {
        null
    }
}

/** Последний лист документа: фото добавленных вручную товаров и фото брака, под каждым фото — название товара (6×8 см). */
private fun itemPhotosHtml(ctx: Context, job: AutoJob): String {
    val list = job.items.filter { it.photo.isNotBlank() && it.name.isNotBlank() }
    // фото брака печатаются только у товаров, где брак действительно записан
    val bad = job.items.filter { it.name.isNotBlank() && num(it.defect) > 0 && it.defectPhotos.isNotEmpty() }
    if (list.isEmpty() && bad.isEmpty()) return ""
    val per = PrintCfg.photosPerSheet
    if (per > 0) {
        val goods = list.mapNotNull { photoData(ctx, it.photo, it.name.trim()) }
        val defects = bad.flatMap { r ->
            val cap = r.name.trim() + " — " + tr("th_defect") + " " + fmtNum(num(r.defect))
            r.defectPhotos.mapNotNull { photoData(ctx, it, cap) }
        }
        return listOf("photos" to goods, "defect_photos" to defects)
            .filter { it.second.isNotEmpty() }
            .joinToString(SHEET_BREAK) { photoSheetsHtml(esc(trList(it.first).joinToString(" / ")), it.second, per) }
    }
    val sb = StringBuilder()
    sb.append("<style>.ip{display:inline-block;width:60mm;vertical-align:top;margin:0 4mm 4mm 0;page-break-inside:avoid}.ip .im{width:60mm;height:80mm;overflow:hidden}.ip img{width:100%;height:100%;object-fit:cover;display:block}.ip .cp{font-size:10px;margin-top:2px}.pgb{break-before:page;page-break-before:always}.pgb.first{break-before:auto;page-break-before:auto}</style>")
    // фото новых товаров и фото брака — каждое на своём листе
    if (list.isNotEmpty()) {
        sb.append("<div class='pgb first'><h2>").append(esc(trList("photos").joinToString(" / "))).append("</h2>")
        for (r in list) photoCardHtml(ctx, r.photo, r.name.trim())?.let { sb.append(it) }
        sb.append("</div>")
    }
    if (bad.isNotEmpty()) {
        sb.append(if (list.isNotEmpty()) "<div class='pgb'><h2>" else "<div class='pgb first'><h2>").append(esc(trList("defect_photos").joinToString(" / "))).append("</h2>")
        for (r in bad) {
            val cap = r.name.trim() + " — " + tr("th_defect") + " " + fmtNum(num(r.defect))
            for (p in r.defectPhotos) photoCardHtml(ctx, p, cap)?.let { sb.append(it) }
        }
        sb.append("</div>")
    }
    return sb.toString()
}

/** Отправка не привязана к экрану: если выйти назад, пока готовится PDF, она всё равно дойдёт до меню «Поделиться». */
private val shareScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/** Текст расхождений — запасной вариант, если PDF не получился. */
private fun diffText(job: AutoJob, f: IncomingFile): String {
    val ls = lines(job)
    val sb = StringBuilder()
    sb.append("Расхождения · ").append(batchTitle(job, f)).append('\n')
    ls.filter { statusOf(it).kind == 1 }.forEach { sb.append("Недостача: ${it.name} — план ${fmtNum(it.plan)}, факт ${fmtNum(it.fact)}\n") }
    ls.filter { statusOf(it).kind == 2 }.forEach { sb.append("Излишек: ${it.name} — план ${fmtNum(it.plan)}, факт ${fmtNum(it.fact)}\n") }
    ls.filter { statusOf(it).kind == 3 }.forEach { sb.append("Нет в плане: ${it.name} — ${fmtNum(it.fact)}\n") }
    ls.filter { it.defect > 0 }.forEach { sb.append("Брак: ${it.name} — ${fmtNum(it.defect)} из ${fmtNum(it.fact)}\n") }
    ls.filter { noCode(it) }.forEach { sb.append("Штрихкод не найден: ${it.name}\n") }
    return sb.toString().trim()
}

/**
 * Общий акт (все позиции) со штрихкодами → PDF → системное меню «Поделиться».
 * QR с фото не создаётся (он ждёт загрузки на Диск и тормозит отправку). Не получился PDF за 40 секунд — уходит текст.
 */
private suspend fun shareDiffReport(ctx: Context, job: AutoJob, f: IncomingFile, receiver: String, name: String) {
    // отправляется тот же документ, что «Печать → Всё»
    val html = buildReport(ctx, job, f, receiver, true, "") ?: return
    val pdf = withTimeoutOrNull(40_000L) { HtmlPdf.render(ctx, html) }
    DocStore.recordPrinted(ctx, name, html, "rcv:${f.path}:all")
    val send = Intent(Intent.ACTION_SEND)
    if (pdf != null) {
        val file = withContext(Dispatchers.IO) {
            val dir = File(ctx.cacheDir, "export").apply { mkdirs() }
            File(dir, name.replace(Regex("[\\\\/:*?\"<>|]"), "_") + ".pdf").also { it.writeBytes(pdf) }
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        send.type = "application/pdf"
        send.putExtra(Intent.EXTRA_STREAM, uri)
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    } else {
        Toast.makeText(ctx, "PDF не получился — отправляю текстом", Toast.LENGTH_SHORT).show()
        send.type = "text/plain"
        send.putExtra(Intent.EXTRA_TEXT, diffText(job, f))
    }
    send.putExtra(Intent.EXTRA_SUBJECT, name)
    ctx.startActivity(Intent.createChooser(send, "Поделиться").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Сверка товаров одной партии: печать (мини-окно), сохранение и список «совпало / не совпало». */
@Composable
fun NameSummaryScreen(job: AutoJob, f: IncomingFile, receiver: String, onBack: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val db = remember { ProductDb.get(ctx) }
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onBack)
    var printOpen by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var dupList by remember { mutableStateOf<List<SameDay>>(emptyList()) }
    val ls = lines(job)
    val withDiff = ls.count { statusOf(it).kind != 0 || it.defect > 0 || noCode(it) }
    val jobName = "Приёмка_" + f.name.substringBeforeLast('.')

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Сверка товаров", style = MaterialTheme.typography.headlineSmall)
        Text(batchTitle(job, f), style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(12.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { printOpen = !printOpen }, modifier = Modifier.weight(1f)) {
                Text("🖨 Печать")
            }
            Button(
                enabled = !job.saving && !job.saved,
                modifier = Modifier.weight(1f),
                onClick = {
                    scope.launch {
                        // сначала — не принимался ли такой же товар с тем же количеством за этот день
                        val pend = job.pendingSameDay()
                        if (pend.isNotEmpty()) dupList = pend
                        else error = saveJob(ctx, db, job, f, receiver, true) ?: ""
                    }
                }
            ) {
                Text(if (job.saved) "Сохранено ✓" else if (job.saving) "Сохранение…" else "Сохранить")
            }
        }
        Spacer(Modifier.height(8.dp))
        var sharing by remember { mutableStateOf(false) }
        OutlinedButton(
            enabled = !sharing,
            onClick = {
                sharing = true
                Toast.makeText(ctx, "Готовлю отправку…", Toast.LENGTH_SHORT).show()
                shareScope.launch {
                    try { shareDiffReport(ctx, job, f, receiver, jobName) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { Toast.makeText(ctx, "Ошибка: " + (e.message ?: ""), Toast.LENGTH_LONG).show() }
                    finally { sharing = false }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (sharing) "Готовлю…" else "Поделиться расхождениями") }
        if (error.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(error, color = MaterialTheme.colorScheme.error)
        }
        if (job.saved) {
            Spacer(Modifier.height(8.dp))
            Text(
                job.attachedNote.ifBlank { "Приём сохранён в историю. Исходный файл отправляется на Google Диск." },
                color = MaterialTheme.colorScheme.primary
            )
        }

        Spacer(Modifier.height(16.dp))
        // «Расхождение» — отдельная строка
        Text(
            if (withDiff == 0) "Расхождений нет" else "Расхождения: $withDiff",
            style = MaterialTheme.typography.titleMedium,
            color = if (withDiff == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
        )
        Spacer(Modifier.height(8.dp))
        // список товаров свёрнут под кнопкой
        var listOpen by rememberSaveable { mutableStateOf(false) }
        OutlinedButton(onClick = { listOpen = !listOpen }, modifier = Modifier.fillMaxWidth()) {
            Text((if (listOpen) "▲ " else "▼ ") + "Список товаров (${ls.size})")
        }
        if (listOpen) {
            Spacer(Modifier.height(4.dp))
            val green = Color(0xFF2E7D32)
            ls.forEach { l ->
                // справа два числа: план (серый) и факт (зелёный — совпало с планом, красный — нет)
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        l.name, style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        fmtNum(l.plan), style = MaterialTheme.typography.bodyMedium,
                        color = Color.Gray, textAlign = TextAlign.End,
                        modifier = Modifier.width(52.dp)
                    )
                    Text(
                        fmtNum(l.fact), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold,
                        color = if (l.fact == l.plan) green else MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.End, modifier = Modifier.width(52.dp)
                    )
                }
                HorizontalDivider(thickness = 0.5.dp)
            }
        }

        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("← К вводу количества") }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) {
            Text(if (job.saved) "Закрыть" else "Свернуть (партия останется в работе)")
        }
    }

    if (dupList.isNotEmpty()) {
        SameDayDialog(
            list = dupList,
            onConfirm = { m ->
                m.forEach { (k, v) -> job.dupDecision[k] = v }
                dupList = emptyList()
                scope.launch { error = saveJob(ctx, db, job, f, receiver, true) ?: "" }
            },
            onDismiss = { dupList = emptyList() }
        )
    }

    val printScope = rememberCoroutineScope()
    if (printOpen) {
        AlertDialog(
            onDismissRequest = { printOpen = false },
            confirmButton = {},
            text = {
                Column(Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            printOpen = false
                            printScope.launch {
                                val qr = PhotoQr.html(ctx, qrNumberOf(job), photosOf(job))
                                val html = buildReport(ctx, job, f, receiver, false, qr)
                                if (html == null) {
                                    Toast.makeText(ctx, "Расхождений нет", Toast.LENGTH_SHORT).show()
                                } else {
                                    Printer.print(ctx, jobName + "_расхождения", html, key = "rcv:${f.path}:diff")
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Расхождения") }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            printOpen = false
                            printScope.launch {
                                val qr = PhotoQr.html(ctx, qrNumberOf(job), photosOf(job))
                                buildReport(ctx, job, f, receiver, true, qr)?.let { Printer.print(ctx, jobName, it, key = "rcv:${f.path}:all") }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Всё") }
                }
            }
        )
    }
}

private fun batchTitle(job: AutoJob, f: IncomingFile): String {
    val sender = job.sender.takeIf { !it.equals("none", true) && it.isNotBlank() }
    val order = job.order.takeIf { !it.equals("none", true) && it.isNotBlank() }
    return listOfNotNull(sender, order?.let { "заказ $it" }).joinToString(" · ").ifBlank { "Партия" }
}

/** «Итог приёма»: все партии в работе одним списком; нажатие на партию открывает её «Сверку товаров». */
@Composable
fun ReceiveTotalScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val jobs = AutoReceiveHolder.jobs.toList()
    var positions = 0
    var diffs = 0
    jobs.forEach { j ->
        val ls = lines(j)
        positions += ls.size
        diffs += ls.count { statusOf(it).kind != 0 || it.defect > 0 || noCode(it) }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Итог приёма", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        if (jobs.isEmpty()) {
            Text("Партий нет")
        } else {
            Text(
                "Партий: ${jobs.size} · позиций: $positions · с расхождениями: $diffs",
                style = MaterialTheme.typography.titleSmall
            )
            jobs.forEach { j ->
                val ls = lines(j)
                val d = ls.count { statusOf(it).kind != 0 || it.defect > 0 }
                Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(batchTitle(j, j.file), fontWeight = FontWeight.Medium)
                        Text(
                            "Позиций: ${ls.size} · расхождений: $d · ${j.statusLine}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        TextButton(onClick = { if (j.nameMode) j.step = 1; Incoming.openPath = j.file.path }) { Text("Сверка товаров") }
                    }
                }
            }
        }
    }
}
