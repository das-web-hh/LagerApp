package ru.storage.app

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Строка отчёта: название строго с сайта (fromSite = false — сайт название не дал, взято из списка). */
class ReportLine(
    val name: String, val fromSite: Boolean, val article: String, val barcode: String,
    val fact: Double, val defect: Double, val expiry: String
)

/** Строка отчёта «Расхождения»: по накладной / по заказу / посчитано (null — в источнике товара нет). */
class DiffLine(
    val name: String, val fromSite: Boolean, val article: String,
    val doc: Double?, val site: Double?, val fact: Double, val defect: Double, val expiry: String
)

/**
 * PDF-отчёт ручного приёма: шапка (заказ, отправитель, кто принял, начало / конец / сколько прошло) и таблица
 * «название — количество — срок годности». Название товара берётся с сайта COGLAS (позиция заказа, а если её нет —
 * запрос по штрих-коду), как при создании строки; только если сайт не ответил — название из списка, с пометкой *.
 */
object ManualReport {
    private const val W = 595
    private const val H = 842
    private const val M = 40f
    private const val BOTTOM = 792f
    private val INK = Color.rgb(17, 17, 17)
    private val GRAY = Color.rgb(90, 90, 90)

    private fun paint(size: Float, bold: Boolean = false, color: Int = INK, right: Boolean = false) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = size
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            if (right) textAlign = Paint.Align.RIGHT
        }

    private val lineP = Paint().apply { color = INK; strokeWidth = 1.5f }
    private val thin = Paint().apply { color = Color.rgb(190, 190, 190); strokeWidth = 0.6f }

    /** «1 Std. 25 Min.» / «12 Min.» */
    fun duration(ms: Long): String {
        val min = (ms / 60000L).coerceAtLeast(0L)
        val h = min / 60
        val m = min % 60
        return if (h > 0) "$h Std. $m Min." else "$m Min."
    }

    private class NameCache { val m = HashMap<String, String?>(); var art = HashMap<String, String>() }

    /** Название с сайта: позиция заказа → запрос сайта по штрих-коду. null — сайт названия не дал. */
    private suspend fun siteName(sl: List<PlanLine>, cache: NameCache, own: String, barcode: String, article: String): Pair<String, String>? {
        if (sl.isNotEmpty()) {
            val p = ManualPlan.find(sl, own, barcode, article)
            if (p != null && p.name.isNotBlank()) return p.name.trim() to p.article.trim()
        }
        if (barcode.isBlank()) return null
        val k = ManualPlan.zeroless(barcode)
        if (!cache.m.containsKey(k)) {
            cache.m[k] = try {
                ManualHolder.siteLock.withLock {
                    withContext(Dispatchers.IO) { CoglasData.articleByBarcode(barcode.trim()) }
                }?.let { a -> cache.art[k] = a.number.trim(); a.name.trim().ifBlank { null } }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                null
            }
        }
        val n = cache.m[k] ?: return null
        return n to (cache.art[k] ?: "")
    }

    /** Полный список: всё, что посчитано за сеанс. Названия строго с сайта. Вызывать не в главном потоке. */
    suspend fun lines(s: ManualSession): List<ReportLine> {
        val sl = s.sitePlan.toList()
        val cache = NameCache()
        val out = ArrayList<ReportLine>()
        for (r in s.rows.toList()) {
            val fact = parseQ(r.fact)
            if (fact <= 0.0) continue
            val own = if (ManualPlan.isPlaceholder(r.name)) "" else r.name.trim()
            val hit = siteName(sl, cache, own, r.barcode, r.article)
            val art = r.article.trim().ifEmpty { hit?.second.orEmpty() }
            val name = hit?.first ?: own.ifBlank { r.barcode.trim().ifBlank { "–" } }
            out.add(ReportLine(name, hit != null, art, r.barcode.trim(), fact, parseQ(r.defect), r.expiry.trim()))
        }
        return out
    }

    /** Только расхождения (и «не приехало» из заказа / накладной). Названия с сайта. */
    suspend fun diffLines(s: ManualSession): List<DiffLine> {
        val sl = s.sitePlan.toList()
        val cache = NameCache()
        val out = ArrayList<DiffLine>()
        for (l in buildCheck(s)) {
            if (l.status == 0) continue
            val own = if (ManualPlan.isPlaceholder(l.name)) "" else l.name.trim()
            val hit = siteName(sl, cache, own, l.barcode, l.article)
            val name = hit?.first ?: own.ifBlank { l.barcode.ifBlank { "–" } }
            out.add(DiffLine(name, hit != null, l.article.ifBlank { hit?.second.orEmpty() }, l.doc, l.site, l.fact, l.defect, l.expiry))
        }
        return out
    }

    private fun wrap(text: String, p: Paint, maxW: Float): List<String> {
        val t = text.replace('\n', ' ').trim()
        if (t.isEmpty()) return listOf("")
        val out = ArrayList<String>()
        var cur = ""
        for (word0 in t.split(' ').filter { it.isNotEmpty() }) {
            var word = word0
            while (p.measureText(word) > maxW && word.length > 1) {
                var cut = word.length - 1
                while (cut > 1 && p.measureText(word.substring(0, cut)) > maxW) cut--
                if (cur.isNotEmpty()) { out.add(cur); cur = "" }
                out.add(word.substring(0, cut))
                word = word.substring(cut)
            }
            val cand = if (cur.isEmpty()) word else "$cur $word"
            if (p.measureText(cand) <= maxW) cur = cand else { out.add(cur); cur = word }
        }
        if (cur.isNotEmpty()) out.add(cur)
        return out
    }

    private class Pg(val doc: PdfDocument) {
        var num = 0
        var page: PdfDocument.Page? = null
        var y = 0f
        val c: Canvas get() = page!!.canvas
        fun start() { num++; page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, num).create()) }
        fun finish() {
            val p = page ?: return
            p.canvas.drawLine(M, H - 38f, W - M, H - 38f, thin)
            p.canvas.drawText("Dies ist ein internes Dokument und kein offizieller Beleg.", M, H - 24f, paint(8f, color = GRAY))
            p.canvas.drawText("Seite $num", W - M, H - 24f, paint(8f, color = GRAY, right = true))
            doc.finishPage(p)
            page = null
        }
    }

    private val colW = floatArrayOf(26f, 74f, 255f, 50f, 110f)
    private val colH = arrayOf("Nr.", "Artikel-Nr.", "Artikel (laut Website)", "Menge", "Haltbar bis")

    private fun header(pg: Pg) {
        val c = pg.c
        c.drawText("LAGER", M, 62f, paint(26f, true))
        c.drawText("WARENEINGANG", M, 84f, paint(16f, true))
        val ap = paint(9f, color = GRAY, right = true)
        PrintCfg.address.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(5)
            .forEachIndexed { i, t -> c.drawText(t, W - M, 40f + i * 12f, ap) }
        c.drawLine(M, 98f, W - M, 98f, lineP)
        pg.y = 120f
    }

    private fun tableHeader(pg: Pg) {
        val hp = paint(10f, true)
        var x = M
        for (i in colW.indices) { pg.c.drawText(colH[i], x + 2f, pg.y + 10f, hp); x += colW[i] }
        pg.y += 16f
        pg.c.drawLine(M, pg.y, W - M, pg.y, lineP)
        pg.y += 4f
    }

    private fun newPage(pg: Pg) { pg.finish(); pg.start(); header(pg); tableHeader(pg) }

    private fun german(l: DiffLine, hasDoc: Boolean, hasSite: Boolean): List<String> {
        val n = ArrayList<String>()
        fun q(d: Double?) = d?.let { fmtQ(it) } ?: "–"
        if (hasDoc) {
            if (l.doc == null) { if (l.fact > 0.0) n.add("nicht im Lieferschein") }
            else if (Math.abs(l.fact - l.doc) > 0.0005) n.add("Lieferschein ${q(l.doc)}, gezählt ${fmtQ(l.fact)}")
        }
        if (hasSite) {
            if (l.site == null) { if (l.fact > 0.0) n.add("nicht in der Bestellung") }
            else if (l.fact > l.site + 0.0005) n.add("mehr als bestellt: +${fmtQ(l.fact - l.site)}")
            else if (l.fact < l.site - 0.0005) n.add("weniger als bestellt: −${fmtQ(l.site - l.fact)}")
        }
        if (l.defect > 0.0) n.add("beschädigt: ${fmtQ(l.defect)}")
        if (l.fact <= 0.0) n.add("nicht gezählt / nicht angekommen")
        return n
    }

    private val dColW = floatArrayOf(24f, 215f, 52f, 52f, 52f, 120f)
    private val dColH = arrayOf("Nr.", "Artikel (laut Website)", "Lief.", "Best.", "Gez.", "Haltbar bis")

    /** Отчёт «Расхождения»: только строки, где не совпали накладная / заказ / посчитанное, брак, не приехало. */
    fun buildDiff(s: ManualSession, lines: List<DiffLine>, receiver: String, start: Long, end: Long): ByteArray {
        val dt = SimpleDateFormat("dd.MM.yyyy, HH:mm", Locale.GERMANY)
        val hasDoc = s.docPlan.isNotEmpty() || s.rows.any { !it.extra && parseQ(it.qty) > 0.0 }
        val hasSite = s.sitePlan.isNotEmpty()
        val doc = PdfDocument()
        val pg = Pg(doc)
        pg.start(); header(pg)
        val label = paint(9f, color = GRAY)
        val value = paint(11f, true)
        val top = pg.y
        var ly = top
        val meta = listOf(
            "Absender" to s.sender, "Bestellnummer" to s.order, "Angenommen von" to receiver,
            "Beginn" to dt.format(Date(start)) + " Uhr", "Ende" to dt.format(Date(end)) + " Uhr", "Dauer" to duration(end - start)
        )
        for ((l, v) in meta) {
            pg.c.drawText("$l:", M, ly + 9f, label); ly += 12f
            for (t in wrap(v.trim().ifBlank { "–" }, value, 250f)) { pg.c.drawText(t, M, ly + 11f, value); ly += 14f }
            ly += 4f
        }
        pg.c.drawText("ABWEICHUNGEN", W - M, top + 14f, paint(16f, true, right = true))
        pg.c.drawText("Wareneingang — Manuelle Annahme", W - M, top + 34f, paint(10f, true, right = true))
        pg.y = maxOf(ly, top + 50f) + 12f

        fun th() {
            val hp = paint(10f, true); var x = M
            for (i in dColW.indices) { pg.c.drawText(dColH[i], x + 2f, pg.y + 10f, hp); x += dColW[i] }
            pg.y += 16f; pg.c.drawLine(M, pg.y, W - M, pg.y, lineP); pg.y += 4f
        }
        fun np() { pg.finish(); pg.start(); header(pg); th() }
        if (lines.isEmpty()) {
            pg.c.drawText("Keine Abweichungen.", M, pg.y + 14f, paint(13f, true, Color.rgb(46, 125, 50)))
            pg.y += 30f
        } else th()
        val tp = paint(10f); val tb = paint(10f, true); val rp = paint(9.5f, true, Color.rgb(150, 20, 40))
        var anyNotSite = false
        lines.forEachIndexed { i, l ->
            if (!l.fromSite) anyNotSite = true
            fun q(d: Double?) = d?.let { fmtQ(it) } ?: "–"
            val cells = listOf("${i + 1}.", l.name + (if (l.fromSite) "" else " *") + (if (l.article.isNotBlank()) "\nArt. ${l.article}" else ""),
                if (hasDoc) q(l.doc) else "", if (hasSite) q(l.site) else "", fmtQ(l.fact), l.expiry.ifBlank { "–" })
            val wrapped = cells.mapIndexed { k, t -> t.split('\n').flatMap { wrap(it, tp, dColW[k] - 6f) } }
            val notes = german(l, hasDoc, hasSite).flatMap { wrap("• $it", rp, W - 2 * M - dColW[0] - 6f) }
            val rowH = wrapped.maxOf { it.size } * 12.5f + 6f
            val noteH = notes.size * 12f + 4f
            if (pg.y + rowH + noteH > BOTTOM) np()
            var x = M
            for (k in cells.indices) {
                val p = if (k == 4) tb else tp
                wrapped[k].forEachIndexed { li, t -> pg.c.drawText(t, x + 2f, pg.y + 13f + li * 12.5f, p) }
                x += dColW[k]
            }
            pg.y += rowH
            notes.forEachIndexed { li, t -> pg.c.drawText(t, M + dColW[0] + 2f, pg.y + 9f + li * 12f, rp) }
            pg.y += noteH
            pg.c.drawLine(M, pg.y, W - M, pg.y, thin)
        }
        if (pg.y + 40f > BOTTOM) np()
        pg.y += 8f
        pg.c.drawText("Abweichungen: ${lines.size}", M + 2f, pg.y + 12f, tb)
        pg.y += 22f
        if (anyNotSite) pg.c.drawText("* Website hat den Namen nicht geliefert — Name aus der Zählliste.", M, pg.y + 10f, paint(8.5f, color = GRAY))
        pg.finish()
        val out = java.io.ByteArrayOutputStream()
        doc.writeTo(out); doc.close()
        return out.toByteArray()
    }

    /** Полный отчёт: всё, что посчитано за сеанс. */
    fun build(s: ManualSession, lines: List<ReportLine>, receiver: String, start: Long, end: Long): ByteArray {
        val de = Locale.GERMANY
        val dt = SimpleDateFormat("dd.MM.yyyy, HH:mm", de)
        val doc = PdfDocument()
        val pg = Pg(doc)
        pg.start()
        header(pg)
        val label = paint(9f, color = GRAY)
        val value = paint(11f, true)
        val top = pg.y
        var ly = top
        val meta = listOf(
            "Absender" to s.sender,
            "Bestellnummer" to s.order,
            "Angenommen von" to receiver,
            "Beginn" to dt.format(Date(start)) + " Uhr",
            "Ende" to dt.format(Date(end)) + " Uhr",
            "Dauer" to duration(end - start)
        )
        for ((l, v) in meta) {
            pg.c.drawText("$l:", M, ly + 9f, label)
            ly += 12f
            for (t in wrap(v.trim().ifBlank { "–" }, value, 250f)) { pg.c.drawText(t, M, ly + 11f, value); ly += 14f }
            ly += 4f
        }
        pg.c.drawText("VOLLSTÄNDIGER BERICHT", W - M, top + 14f, paint(16f, true, right = true))
        pg.c.drawText("Wareneingang — Manuelle Annahme", W - M, top + 34f, paint(10f, true, right = true))
        pg.y = maxOf(ly, top + 50f) + 12f

        tableHeader(pg)
        val tp = paint(10f)
        val tb = paint(10f, true)
        val dp = paint(9.5f, true, Color.rgb(150, 20, 40))
        var total = 0.0
        var anyNotSite = false
        lines.forEachIndexed { i, l ->
            total += l.fact
            if (!l.fromSite) anyNotSite = true
            val cells = listOf(
                "${i + 1}.", l.article, l.name + if (l.fromSite) "" else " *", fmtQ(l.fact), l.expiry.ifBlank { "–" }
            )
            val wrapped = cells.mapIndexed { k, t -> wrap(t, tp, colW[k] - 6f) }
            val rowH = wrapped.maxOf { it.size } * 12.5f + 8f
            val extra = if (l.defect > 0.0) 12f else 0f
            if (pg.y + rowH + extra > BOTTOM) newPage(pg)
            var x = M
            for (k in cells.indices) {
                val p = if (k == 3) tb else tp
                wrapped[k].forEachIndexed { li, t -> pg.c.drawText(t, x + 2f, pg.y + 13f + li * 12.5f, p) }
                x += colW[k]
            }
            pg.y += rowH
            if (l.defect > 0.0) { pg.c.drawText("davon beschädigt: ${fmtQ(l.defect)}", M + colW[0] + 2f, pg.y + 8f, dp); pg.y += extra }
            pg.c.drawLine(M, pg.y, W - M, pg.y, thin)
        }
        if (pg.y + 50f > BOTTOM) newPage(pg)
        pg.y += 8f
        pg.c.drawText("Positionen: ${lines.size}", M + colW[0] + 2f, pg.y + 12f, tb)
        pg.c.drawText("Summe: ${fmtQ(total)}", M + colW[0] + colW[1] + colW[2] + 2f, pg.y + 12f, tb)
        pg.y += 22f
        if (anyNotSite) {
            pg.c.drawText("* Website hat den Namen nicht geliefert — Name aus der Zählliste.", M, pg.y + 10f, paint(8.5f, color = GRAY))
        }
        pg.finish()
        val out = java.io.ByteArrayOutputStream()
        doc.writeTo(out)
        doc.close()
        return out.toByteArray()
    }

    /** Файл → системное «Поделиться». Вызывать в главном потоке после build. */
    fun share(ctx: Context, s: ManualSession, pdf: ByteArray, kind: String = "Vollstaendig") {
        val dir = File(ctx.cacheDir, "export").also { it.mkdirs() }
        val tag = (s.order.ifBlank { "Annahme" }).replace(Regex("[^\\p{L}\\p{N}_-]+"), "_").trim('_').take(30).ifBlank { "Annahme" }
        val f = File(dir, "Wareneingang_${kind}_$tag.pdf")
        f.writeBytes(pdf)
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f))
            putExtra(Intent.EXTRA_SUBJECT, "Wareneingang " + s.order)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(i, "Поделиться").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
