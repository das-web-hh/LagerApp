package ru.storage.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Метка строки товара на странице УЖЕ отсканированного документа (PDF сессии «Проблемных товаров»).
 * Координаты — доли ширины и высоты страницы (0..1), поэтому не зависят от разрешения.
 * Хранится в ItemRow.docPhoto строкой "mark:страница:x:y:w:h" (страницы с нуля) и сохраняется вместе с сессией.
 */
class PdfMark(val page: Int, val x: Float, val y: Float, val w: Float, val h: Float) {
    fun encode(): String = String.format(Locale.US, "mark:%d:%.4f:%.4f:%.4f:%.4f", page, x, y, w, h)

    fun rect() = RectF(x, y, x + w, y + h)

    companion object {
        const val PREFIX = "mark:"

        fun isMark(s: String) = s.startsWith(PREFIX)

        fun parse(s: String): PdfMark? {
            if (!isMark(s)) return null
            return try {
                val p = s.removePrefix(PREFIX).split(":")
                if (p.size != 5) null else {
                    val m = PdfMark(p[0].toInt(), p[1].toFloat(), p[2].toFloat(), p[3].toFloat(), p[4].toFloat())
                    if (m.page < 0 || m.w <= 0f || m.h <= 0f) null else m
                }
            } catch (e: Exception) {
                null
            }
        }

        fun of(page: Int, r: RectF) = PdfMark(page, r.left, r.top, r.width(), r.height())
    }
}

/** Работа со страницами скана: показ, распознавание строк на телефоне, поиск строки товара, рисование отметки. */
object PdfMarker {
    /** Строка текста на странице (прямоугольник — доли страницы). */
    class Line(val text: String, val r: RectF)

    /** lines — все строки текста; bands — «строки документа» (линии одной высоты слиты в одну полосу), сверху вниз. */
    class PageData(val lines: List<Line>, val bands: List<Band>)

    class Band(val r: RectF, val text: String, val digits: List<String>)

    fun pageCount(file: File): Int {
        var pfd: ParcelFileDescriptor? = null
        var rd: PdfRenderer? = null
        return try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            rd = PdfRenderer(pfd)
            rd.pageCount
        } catch (e: Throwable) {
            0
        } finally {
            try { rd?.close() } catch (e: Exception) { }
            try { pfd?.close() } catch (e: Exception) { }
        }
    }

    /** Страница [index] (с нуля) как цветная картинка, длинная сторона — maxSide. */
    fun renderPage(file: File, index: Int, maxSide: Int = 1700): Bitmap? {
        var pfd: ParcelFileDescriptor? = null
        var rd: PdfRenderer? = null
        return try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            rd = PdfRenderer(pfd)
            if (index < 0 || index >= rd.pageCount) return null
            val page = rd.openPage(index)
            try {
                val k = maxSide.toFloat() / maxOf(page.width, page.height)
                val w = (page.width * k).toInt().coerceAtLeast(1)
                val h = (page.height * k).toInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            } finally {
                page.close()
            }
        } catch (e: Throwable) {
            null
        } finally {
            try { rd?.close() } catch (e: Exception) { }
            try { pfd?.close() } catch (e: Exception) { }
        }
    }

    /** Распознавание текста на странице (на телефоне) → строки и полосы. Не удалось — пустая страница. */
    suspend fun ocr(bmp: Bitmap): PageData {
        val rec = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val text = rec.process(InputImage.fromBitmap(bmp, 0)).awaitIt()
            val bw = bmp.width.toFloat()
            val bh = bmp.height.toFloat()
            val lines = ArrayList<Line>()
            for (block in text.textBlocks) for (ln in block.lines) {
                val b = ln.boundingBox ?: continue
                val r = RectF(
                    (b.left / bw).coerceIn(0f, 1f), (b.top / bh).coerceIn(0f, 1f),
                    (b.right / bw).coerceIn(0f, 1f), (b.bottom / bh).coerceIn(0f, 1f)
                )
                if (r.width() > 0f && r.height() > 0f) lines.add(Line(ln.text, r))
            }
            return PageData(lines, bands(lines))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            return PageData(emptyList(), emptyList())
        } finally {
            try { rec.close() } catch (e: Exception) { }
        }
    }

    /** Строки, стоящие на одной высоте (ячейки таблицы), объединяются в одну полосу — «строка документа». */
    private fun bands(lines: List<Line>): List<Band> {
        val sorted = lines.sortedBy { (it.r.top + it.r.bottom) / 2f }
        val groups = ArrayList<MutableList<Line>>()
        for (l in sorted) {
            val g = groups.lastOrNull()
            val ref = g?.first()?.r
            val same = ref != null && run {
                val ov = minOf(ref.bottom, l.r.bottom) - maxOf(ref.top, l.r.top)
                ov > 0.5f * minOf(ref.height(), l.r.height())
            }
            if (same) g!!.add(l) else groups.add(mutableListOf(l))
        }
        return groups.map { g ->
            val r = RectF(g.minOf { it.r.left }, g.minOf { it.r.top }, g.maxOf { it.r.right }, g.maxOf { it.r.bottom })
            Band(r, g.joinToString(" ") { it.text }.lowercase(), g.map { DocMark.digits(it.text) })
        }
    }

    /** Насколько полоса похожа на строку товара: штрихкод (старый/новый) → название → артикул. */
    private fun score(b: Band, codes: List<String>, art: String?, tokens: List<String>): Pair<Int, Int> {
        val nameScore = tokens.count { b.text.contains(it) }
        var s = nameScore
        if (codes.any { c -> b.digits.any { it.contains(c) } }) s += 3
        else if (codes.any { c -> b.digits.any { it.contains(c.takeLast(9)) } }) s += 2
        if (art != null && b.digits.any { it.contains(art) }) s += 2
        return s to nameScore
    }

    /** Лучшая полоса на одной странице (счёт ≥ 2) или null. */
    private fun bestBand(data: PageData, row: ItemRow): Triple<Band, Int, Int>? {
        val codes = listOf(row.barcode, row.newBarcode).map { DocMark.digits(it) }.filter { it.length >= 8 }
        val art = DocMark.digits(row.article).takeIf { it.length >= 5 }
        val tokens = DocMark.nameTokens(row.name)
        if (codes.isEmpty() && art == null && tokens.isEmpty()) return null
        var best: Triple<Band, Int, Int>? = null
        for (b in data.bands) {
            val (s, ns) = score(b, codes, art, tokens)
            if (s < 2) continue
            val cur = best
            if (cur == null || s > cur.second || (s == cur.second && ns > cur.third)) best = Triple(b, s, ns)
        }
        return best
    }

    /**
     * Сам ищет строку товара по всем страницам скана: на телефоне (текст), если не нашёл — ИИ по картинке страницы.
     * cache заполняется распознанным текстом страниц (редактор использует его для «Выше/Ниже» и для нажатия на строку).
     */
    suspend fun autoFind(ctx: Context, file: File, row: ItemRow, cache: MutableMap<Int, PageData>): PdfMark? =
        withContext(Dispatchers.IO) {
            val n = pageCount(file)
            var best: PdfMark? = null
            var bestScore = -1
            var bestName = -1
            for (i in 0 until n) {
                val bmp = renderPage(file, i) ?: continue
                try {
                    val data = cache.getOrPut(i) { ocr(bmp) }
                    val hit = bestBand(data, row) ?: continue
                    if (hit.second > bestScore || (hit.second == bestScore && hit.third > bestName)) {
                        bestScore = hit.second; bestName = hit.third
                        best = PdfMark.of(i, hit.first.r)
                    }
                } finally {
                    bmp.recycle()
                }
            }
            if (best != null) return@withContext best
            if (!AiCfg.ready(ctx)) return@withContext null
            // запасной путь: ИИ показывает рамку строки на странице (первые 4 листа)
            for (i in 0 until minOf(n, 4)) {
                val bmp = renderPage(file, i, 1600) ?: continue
                try {
                    val hit = DocMark.findByAi(ctx, bmp, row) ?: continue
                    val xs = hit.poly.map { it.x / bmp.width }
                    val ys = hit.poly.map { it.y / bmp.height }
                    return@withContext PdfMark(i, xs.min(), ys.min(), xs.max() - xs.min(), ys.max() - ys.min())
                } finally {
                    bmp.recycle()
                }
            }
            null
        }

    /**
     * Отметка строки на картинке страницы так, чтобы текст оставался читаемым и отметка была видна и при чёрно-белой печати:
     *  1) подсветка маркером «умножением» — буквы остаются чёрными, строка чуть темнее (на ч/б печати — светло-серая полоса);
     *  2) тонкая рамка С ЗАЗОРОМ вокруг строки — не перечёркивает текст;
     *  3) сбоку от строки — тёмная стрелка и значок с номером товара из отчёта (белая цифра на тёмном: контраст и в ч/б).
     */
    fun drawOn(bmp: Bitmap, m: PdfMark, number: Int) {
        val w = bmp.width.toFloat()
        val h = bmp.height.toFloat()
        val side = maxOf(w, h)
        val c = Canvas(bmp)
        val lineH = (m.h * h).coerceAtLeast(side / 120f)
        val t = maxOf(2.5f, side / 650f)                       // толщина рамки
        val gapV = maxOf(t * 1.5f, lineH * 0.16f)             // зазор рамки сверху/снизу от текста
        val gapH = maxOf(t * 2f, lineH * 0.35f)
        val x1 = (m.x * w - gapH).coerceAtLeast(t)
        val y1 = (m.y * h - gapV).coerceAtLeast(t)
        val x2 = ((m.x + m.w) * w + gapH).coerceAtMost(w - t)
        val y2 = ((m.y + m.h) * h + gapV).coerceAtMost(h - t)
        val box = RectF(x1, y1, x2, y2)
        val rr = minOf(box.height() * 0.25f, t * 4f)

        // 1) подсветка (умножение): текст остаётся чёрным
        c.drawRoundRect(box, rr, rr, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFCA28.toInt(); style = Paint.Style.FILL
            xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.MULTIPLY)
        })
        // 2) рамка по краю зазора: тонкая, тёмно-красная
        c.drawRoundRect(box, rr, rr, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFC62828.toInt(); style = Paint.Style.STROKE; strokeWidth = t
        })
        if (number <= 0) return

        // 3) стрелка и номер сбоку: слева, а если слева нет места — справа
        val dark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB71C1C.toInt(); style = Paint.Style.FILL }
        val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        val ts = maxOf(22f, side / 70f)
        val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = ts; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
        }
        val label = number.toString()
        val bw = maxOf(ts * 1.5f, txt.measureText(label) + ts * 0.8f)
        val bh = ts * 1.4f
        val aw = ts * 0.9f                                   // длина стрелки
        val need = bw + aw + t * 2f
        val cy = ((y1 + y2) / 2f).coerceIn(bh / 2f + 2f, h - bh / 2f - 2f)
        val left = x1 - 2f >= need
        val right = !left && (w - x2 - 2f >= need)
        val bx: Float
        val path = Path()
        if (right) {
            val ax = x2 + t                                   // стрелка ◀ упирается в рамку
            path.moveTo(ax, cy); path.lineTo(ax + aw, cy - bh * 0.5f); path.lineTo(ax + aw, cy + bh * 0.5f); path.close()
            bx = ax + aw
        } else {
            val ax = x1 - t                                   // стрелка ▶ упирается в рамку
            path.moveTo(ax, cy); path.lineTo(ax - aw, cy - bh * 0.5f); path.lineTo(ax - aw, cy + bh * 0.5f); path.close()
            bx = (ax - aw - bw).coerceAtLeast(2f)
        }
        val badge = RectF(bx, cy - bh / 2f, bx + bw, cy + bh / 2f)
        // белая подложка вокруг значка, чтобы он не сливался с текстом под ним
        c.drawRoundRect(RectF(badge.left - t, badge.top - t, badge.right + t, badge.bottom + t), ts * 0.35f, ts * 0.35f, halo)
        c.drawPath(path, dark)
        c.drawRoundRect(badge, ts * 0.3f, ts * 0.3f, dark)
        c.drawText(label, badge.centerX(), badge.centerY() + ts * 0.35f, txt)
    }
}
