package ru.storage.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import android.media.ExifInterface
import java.io.File
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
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
/** Настройка: печатать ли цветные фото товаров на последних листах документа «Проблемные товары». По умолчанию включено. */
object ProblemDocCfg {
    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("problem_doc", Context.MODE_PRIVATE)
    fun photosOn(ctx: Context): Boolean = sp(ctx).getBoolean("photos", true)
    fun setPhotos(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("photos", v).apply()
}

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
    private val line2 = Paint().apply { color = Color.rgb(120, 120, 120); strokeWidth = 0.9f }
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
        sender: String, order: String, qrUrl: String?, number: String,
        photos: List<Pair<ItemRow, File>> = emptyList(),
        scan: File? = null,
        docPhotos: List<File> = emptyList(),
        /** снимки накладной с красной отметкой строки товара: по листу на товар, сразу после «Фото документа» */
        markedDocs: List<Pair<ItemRow, File>> = emptyList(),
        /** метки строк на страницах отсканированного документа (scan): номер товара в отчёте и сама метка */
        pdfMarks: List<Pair<Int, PdfMark>> = emptyList()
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
            // причины под товаром (на немецком); у проблемы со штрихкодом — старый и новый код
            val rp = paint(9.5f, true, Color.rgb(150, 20, 40))
            val rw = W - 2 * M - colW[0] - 6f
            val rLines = ArrayList<String>()
            for (reason in ProblemReasons.sorted(r.reasons.toList())) {
                rLines.addAll(wrap("Grund: " + ProblemReasons.german(reason), rp, rw))
                if (reason == ProblemReasons.BARCODE && r.newBarcode.isNotBlank()) {
                    rLines.addAll(wrap("Barcode im System: ${r.barcode.ifBlank { "–" }}, neuer Barcode (Absender): ${r.newBarcode}", rp, rw))
                }
            }
            val reasonH = if (rLines.isEmpty()) 0f else rLines.size * 12f + 4f
            if (pg.y + rowH + reasonH > BOTTOM) newPage(pg, true)
            var x = M
            for (k in cells.indices) {
                wrapped[k].forEachIndexed { li, s -> pg.c.drawText(s, x + 2f, pg.y + 13f + li * 12.5f, tp10) }
                x += colW[k]
            }
            pg.y += rowH
            rLines.forEachIndexed { li, s -> pg.c.drawText(s, M + colW[0] + 2f, pg.y + 10f + li * 12f, rp) }
            pg.y += reasonH
            // горизонтальная линия после причины: дальше начинается следующий товар
            pg.c.drawLine(M, pg.y, W - M, pg.y, if (rLines.isEmpty()) thin else line2)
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
        // автоподпись (имя принявшего и дата, рукописные штрихи) над линией — если включена в настройках печати
        if (PrintCfg.sign) Signature.drawOn(pg.c, receiver, now.time, sx + 4f, by + 30f, 222f, 48f)
        pg.c.drawLine(sx, by + 70f, W - M, by + 70f, Paint().apply { color = INK; strokeWidth = 1f })
        pg.c.drawText("Unterschrift des Empfängers:", sx, by + 83f, paint(9f))
        wrap(receiver.trim(), paint(9f, true), 230f).take(2).forEachIndexed { i, s ->
            pg.c.drawText(s, sx, by + 95f + i * 11f, paint(9f, true))
        }

        pg.finish()

        var pageNo = pg.num

        // порядок документа: 1) сам документ (отчёт) → 2) фото документа (снятые кнопкой «Фото») → 3) отсканированный документ (накладная) → 4) фото товаров
        val per = PrintCfg.photosPerSheet
        if (per > 1) {
            pageNo = gridPages(doc, pageNo, per, docPhotos.mapIndexed { i, file ->
                file to "Foto Dokument  ·  ${i + 1} von ${docPhotos.size}"
            })
        } else docPhotos.forEachIndexed { i, file ->
            val bmp = loadBitmap(file) ?: return@forEachIndexed
            try {
                pageNo++
                photoPage(doc, pageNo, bmp, "Foto Dokument  ·  ${i + 1} von ${docPhotos.size}")
            } finally {
                bmp.recycle()
            }
        }
        if (per > 1) {
            pageNo = gridPages(doc, pageNo, per, markedDocs.mapIndexed { i, (row, file) ->
                val cap = "Foto Dokument (markiert)  ·  ${i + 1} von ${markedDocs.size}  ·  " +
                    listOf(row.article.trim().takeIf { it.isNotEmpty() }?.let { "Artikel-Nr. $it" } ?: "", row.name.trim())
                        .filter { it.isNotEmpty() }.joinToString("  ·  ")
                file to cap
            })
        } else markedDocs.forEachIndexed { i, (row, file) ->
            val bmp = loadBitmap(file, 2000) ?: return@forEachIndexed
            try {
                pageNo++
                val cap = "Foto Dokument (markiert)  ·  ${i + 1} von ${markedDocs.size}  ·  " +
                    listOf(row.article.trim().takeIf { it.isNotEmpty() }?.let { "Artikel-Nr. $it" } ?: "", row.name.trim())
                        .filter { it.isNotEmpty() }.joinToString("  ·  ")
                photoPage(doc, pageNo, bmp, cap)
            } finally {
                bmp.recycle()
            }
        }
        if (scan != null) pageNo = appendScan(doc, pageNo, scan, pdfMarks)

        // фото: каждое цветное фото — отдельный лист в самом конце документа и занимает больше 80% листа
        if (per > 1) {
            pageNo = gridPages(doc, pageNo, per, photos.mapIndexed { i, (row, file) ->
                val cap = "Foto ${i + 1} von ${photos.size}  ·  " +
                    listOf(row.article.trim().takeIf { it.isNotEmpty() }?.let { "Artikel-Nr. $it" } ?: "", row.name.trim())
                        .filter { it.isNotEmpty() }.joinToString("  ·  ")
                file to cap
            })
        } else photos.forEachIndexed { i, (row, file) ->
            val bmp = loadBitmap(file) ?: return@forEachIndexed
            try {
                pageNo++
                val cap = "Foto ${i + 1} von ${photos.size}  ·  " +
                    listOf(row.article.trim().takeIf { it.isNotEmpty() }?.let { "Artikel-Nr. $it" } ?: "", row.name.trim())
                        .filter { it.isNotEmpty() }.joinToString("  ·  ")
                photoPage(doc, pageNo, bmp, cap)
            } finally {
                bmp.recycle()
            }
        }

        val out = ByteArrayOutputStream()
        doc.writeTo(out)
        doc.close()
        return out.toByteArray()
    }

    /** Листы отсканированного документа (PDF) — каждый лист страницей PDF-отчёта. Возвращает номер последней страницы. */
    private fun appendScan(doc: PdfDocument, startNo: Int, file: File, marks: List<Pair<Int, PdfMark>> = emptyList()): Int {
        var no = startNo
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd)
            val n = renderer.pageCount
            for (i in 0 until n) {
                val page = renderer.openPage(i)
                var bmp: Bitmap? = null
                try {
                    val scale = 1800f / maxOf(page.width, page.height)
                    val w = (page.width * scale).toInt().coerceAtLeast(1)
                    val h = (page.height * scale).toInt().coerceAtLeast(1)
                    bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                } finally {
                    page.close()
                }
                // красные метки товаров, поставленные на этой странице скана (в одном PDF-отчёте — один скан со всеми метками)
                val here = marks.filter { it.second.page == i }
                try { here.forEach { (num, m) -> PdfMarker.drawOn(bmp!!, m, num) } } catch (e: Throwable) { }
                try {
                    no++
                    val cap = "Gescanntes Dokument  ·  Seite ${i + 1} von $n" +
                        if (here.isEmpty()) "" else "  ·  markiert: " + here.map { it.first }.sorted().joinToString(", ")
                    val shown = PrintPhoto.tone(bmp!!)
                    try { photoPage(doc, no, shown, cap) } finally { if (shown !== bmp) shown.recycle() }
                } finally {
                    bmp?.recycle()
                }
            }
        } catch (e: Throwable) {
            // скан не читается — отчёт всё равно создаётся
        } finally {
            try { renderer?.close() } catch (e: Exception) { }
            try { pfd?.close() } catch (e: Exception) { }
        }
        return no
    }

    /** Фото по размеру: длинная сторона не больше maxSide (PDF не раздувается), поворот по EXIF учтён. */
    private fun loadBitmap(f: File, maxSide: Int = 1400): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) null else {
            var ss = 1
            while (maxOf(o.outWidth, o.outHeight) / (ss * 2) >= maxSide) ss *= 2
            var b = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = ss })
            if (b == null) null else {
                val rot = try {
                    when (ExifInterface(f.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                } catch (e: Exception) { 0f }
                val m = Matrix()
                if (rot != 0f) m.postRotate(rot)
                val big = maxOf(b.width, b.height)
                if (big > maxSide) { val k = maxSide.toFloat() / big; m.postScale(k, k) }
                if (!m.isIdentity) {
                    val nb = Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
                    if (nb !== b) b.recycle()
                    b = nb
                }
                if (PrintCfg.colorPhotos) b else PrintPhoto.prepare(b).also { if (it !== b) b.recycle() }
            }
        }
    } catch (e: Throwable) {
        null
    }

    /**
     * Лист с одним фото: альбомное фото — альбомный лист, книжное — книжный, поля 6 pt и узкая строка подписи сверху;
     * фото вписывается без обрезки (для обычного кадра 4:3 это 84–90% площади листа).
     */
    /** Фото по per штук на книжном листе A4, вписаны без обрезки. Возвращает номер последней страницы. */
    private fun gridPages(doc: PdfDocument, startNo: Int, per: Int, items: List<Pair<File, String>>): Int {
        var no = startNo
        val (cols, rows) = photoGrid(per)
        val mg = 18f
        val gap = 8f
        val capH = 14f
        val cw = (W - 2 * mg - (cols - 1) * gap) / cols
        val ch = (H - 2 * mg - (rows - 1) * gap) / rows
        for (sheet in items.chunked(cols * rows)) {
            no++
            val page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, no).create())
            val c = page.canvas
            sheet.forEachIndexed { i, (file, caption) ->
                val bmp = loadBitmap(file) ?: return@forEachIndexed
                val x = mg + (i % cols) * (cw + gap)
                val y = mg + (i / cols) * (ch + gap)
                c.drawText(wrap(caption, paint(8f), cw).first(), x, y + 9f, paint(8f, color = GRAY))
                val sc = minOf(cw / bmp.width, (ch - capH) / bmp.height)
                val dw = bmp.width * sc
                val dh = bmp.height * sc
                val dx = x + (cw - dw) / 2f
                val dy = y + capH + (ch - capH - dh) / 2f
                c.drawBitmap(bmp, null, RectF(dx, dy, dx + dw, dy + dh), Paint(Paint.FILTER_BITMAP_FLAG))
                bmp.recycle()
            }
            doc.finishPage(page)
        }
        return no
    }

    private fun photoPage(doc: PdfDocument, no: Int, bmp: Bitmap, caption: String) {
        val land = bmp.width >= bmp.height
        val pw = if (land) H else W
        val ph = if (land) W else H
        val page = doc.startPage(PdfDocument.PageInfo.Builder(pw, ph, no).create())
        val c = page.canvas
        val mg = 6f
        val capH = 20f
        c.drawText(wrap(caption, paint(9f), pw - 2 * mg - 4f).first(), mg + 2f, mg + 11f, paint(9f, color = GRAY))
        val bw = pw - 2 * mg
        val bh = ph - 2 * mg - capH
        val sc = minOf(bw / bmp.width, bh / bmp.height)
        val dw = bmp.width * sc
        val dh = bmp.height * sc
        val dx = mg + (bw - dw) / 2f
        val dy = mg + capH + (bh - dh) / 2f
        c.drawBitmap(bmp, null, RectF(dx, dy, dx + dw, dy + dh), Paint(Paint.FILTER_BITMAP_FLAG))
        doc.finishPage(page)
    }
}
