package ru.storage.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * PDF «Problemmeldung / Wareneingang (Warenannahme)» без WebView: страницы рисуются напрямую (android.graphics.pdf.PdfDocument),
 * поэтому документ создаётся всегда и сразу. Оформление как у документов приёма: шапка LAGER / WARENEINGANG с адресом,
 * данные слева, название справа, таблица, внизу QR на фото и место для подписи. Срок годности — только если указан.
 */
object ProblemPdf {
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

    private val line = Paint().apply { color = INK; strokeWidth = 1.5f }
    private val thin = Paint().apply { color = Color.rgb(190, 190, 190); strokeWidth = 0.6f }

    private class Pg(val doc: PdfDocument) {
        var num = 0
        var page: PdfDocument.Page? = null
        var y = 0f
        val c: Canvas get() = page!!.canvas
        fun start() {
            num++
            page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, num).create())
        }
        fun finish() {
            val p = page ?: return
            val cv = p.canvas
            cv.drawLine(M, H - 38f, W - M, H - 38f, thin)
            cv.drawText("Dies ist ein internes Dokument und kein offizieller Beleg.", M, H - 24f, paint(8f, color = GRAY))
            cv.drawText("Seite $num", W - M, H - 24f, paint(8f, color = GRAY, right = true))
            doc.finishPage(p)
            page = null
        }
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

    private fun header(pg: Pg) {
        val c = pg.c
        c.drawText("LAGER", M, 62f, paint(26f, true))
        c.drawText("WARENEINGANG", M, 84f, paint(16f, true))
        val addr = PrintCfg.address.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val ap = paint(9f, color = GRAY, right = true)
        addr.take(5).forEachIndexed { i, s -> c.drawText(s, W - M, 40f + i * 12f, ap) }
        c.drawLine(M, 98f, W - M, 98f, line)
        pg.y = 120f
    }

    private val colW = floatArrayOf(26f, 72f, 205f, 92f, 44f, 76f)
    private val colH = arrayOf("Nr.", "Artikel-Nr.", "Artikel", "GTIN", "Menge", "Haltbar bis")

    private fun tableHeader(pg: Pg) {
        val c = pg.c
        val hp = paint(10f, true)
        var x = M
        for (i in colW.indices) { c.drawText(colH[i], x + 2f, pg.y + 10f, hp); x += colW[i] }
        pg.y += 16f
        c.drawLine(M, pg.y, W - M, pg.y, line)
        pg.y += 4f
    }

    private fun newPage(pg: Pg, withTable: Boolean) {
        pg.finish()
        pg.start()
        header(pg)
        if (withTable) tableHeader(pg)
    }

    private fun drawQr(c: Canvas, text: String, x: Float, y: Float, size: Float) {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf<EncodeHintType, Any>(EncodeHintType.MARGIN to 0))
        val n = m.width
        val cell = size / n
        val ink = Paint().apply { color = Color.BLACK }
        for (yy in 0 until m.height) for (xx in 0 until n) {
            if (m.get(xx, yy)) c.drawRect(x + xx * cell, y + yy * cell, x + (xx + 1) * cell + 0.3f, y + (yy + 1) * cell + 0.3f, ink)
        }
    }

    fun build(
        items: List<ItemRow>, receiver: String, now: Date,
        sender: String, order: String, qrUrl: String?, number: String
    ): ByteArray {
        val doc = PdfDocument()
        val pg = Pg(doc)
        pg.start()
        header(pg)
        val c0 = pg.c

        // верхний блок: слева данные, справа название документа
        val label = paint(9f, color = GRAY)
        val value = paint(11f, true)
        val top = pg.y
        var ly = top
        val rows = listOf(
            "Absender" to sender,
            "Bestellnummer" to order,
            "Angenommen von" to receiver,
            "Datum, Uhrzeit" to SimpleDateFormat("dd.MM.yyyy, HH:mm", Locale.GERMANY).format(now) + " Uhr"
        )
        for ((l, v) in rows) {
            c0.drawText("$l:", M, ly + 9f, label)
            ly += 12f
            for (s in wrap(v.trim().ifBlank { "–" }, value, 250f)) { c0.drawText(s, M, ly + 11f, value); ly += 14f }
            ly += 6f
        }
        val tp = paint(16f, true, right = true)
        c0.drawText("PROBLEMMELDUNG —", W - M, top + 14f, tp)
        c0.drawText("Wareneingang (Warenannahme)", W - M, top + 34f, paint(12f, true, right = true))
        c0.drawText("INTERN – FÜR BÜRO", W - M, top + 54f, paint(10f, true, GRAY, right = true))
        pg.y = maxOf(ly, top + 70f) + 14f

        tableHeader(pg)
        val tp10 = paint(10f)
        val tb10 = paint(10f, true)
        var total = 0.0
        items.forEachIndexed { i, r ->
            val q = bwQty(r.fact.ifBlank { "1" })
            total += q
            val cells = listOf(
                "${i + 1}.", r.article.trim(), r.name.trim().ifBlank { "–" }, r.barcode.trim(),
                bwFmt(q), r.expiry.trim()
            )
            val wrapped = cells.mapIndexed { k, s -> wrap(s, tp10, colW[k] - 6f) }
            val lines = wrapped.maxOf { it.size }
            val rowH = lines * 12.5f + 8f
            if (pg.y + rowH > BOTTOM) newPage(pg, true)
            var x = M
            for (k in cells.indices) {
                wrapped[k].forEachIndexed { li, s -> pg.c.drawText(s, x + 2f, pg.y + 13f + li * 12.5f, tp10) }
                x += colW[k]
            }
            pg.y += rowH
            pg.c.drawLine(M, pg.y, W - M, pg.y, thin)
        }
        // итого
        if (pg.y + 30f > BOTTOM) newPage(pg, true)
        pg.y += 6f
        pg.c.drawText("Summe", M + colW[0] + colW[1] + 2f, pg.y + 12f, tb10)
        pg.c.drawText(bwFmt(total), M + colW[0] + colW[1] + colW[2] + colW[3] + 2f, pg.y + 12f, tb10)
        pg.y += 24f

        // низ: слева QR на фото, справа подпись
        if (pg.y + 140f > BOTTOM) newPage(pg, false)
        val by = pg.y + 24f
        if (!qrUrl.isNullOrBlank()) {
            try {
                drawQr(pg.c, qrUrl, M, by, 90f)
                pg.c.drawLine(M, by + 96f, M + 96f, by + 96f, line)
                pg.c.drawText("Fotos (QR-Code)", M, by + 109f, paint(9f, true))
                pg.c.drawText("Nr. $number", M, by + 121f, paint(9f))
            } catch (e: Exception) {
            }
        }
        val sx = W - M - 230f
        pg.c.drawLine(sx, by + 70f, W - M, by + 70f, Paint().apply { color = INK; strokeWidth = 1f })
        pg.c.drawText("Unterschrift des Empfängers:", sx, by + 83f, paint(9f))
        wrap(receiver.trim(), paint(9f, true), 230f).take(2).forEachIndexed { i, s ->
            pg.c.drawText(s, sx, by + 95f + i * 11f, paint(9f, true))
        }

        pg.finish()
        val out = ByteArrayOutputStream()
        doc.writeTo(out)
        doc.close()
        return out.toByteArray()
    }
}
