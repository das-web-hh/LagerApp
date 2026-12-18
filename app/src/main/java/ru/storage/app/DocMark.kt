package ru.storage.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.CornerPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.media.ExifInterface
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * «Фото документа» у строки проблемного товара: снимок накладной, на котором красным «маркером» обведена строка этого товара.
 * Строку находит сам телефон (распознавание текста на устройстве: штрихкод, затем название); если не нашёл — ИИ по картинке.
 * Отметка рисуется на самом снимке, он идёт в PDF отдельным листом.
 */
object DocMark {
    class Result(val marked: Boolean, val message: String)

    private val PACK_WORDS = setOf("beutel", "eimer", "sack", "karton", "kanister", "flasche", "dose", "stück", "packung")

    internal fun digits(s: String) = s.filter { it.isDigit() }

    internal fun nameTokens(name: String): List<String> =
        name.lowercase().split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 4 && !it.all { c -> c.isDigit() } && it !in PACK_WORDS }
            .distinct()

    /** Снимок с учётом поворота по EXIF, длинная сторона не больше maxSide. */
    private fun loadBitmap(f: File, maxSide: Int): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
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
            if (rot != 0f) {
                val nb = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(rot) }, true)
                if (nb !== b) b.recycle()
                b = nb
            }
            b
        }
    } catch (e: Throwable) {
        null
    }

    /** Строка на бумаге: четыре угла (в пикселях снимка). */
    internal class Hit(val poly: List<PointF>, val score: Int)

    /** Поиск строки товара на самом телефоне: штрихкод (старый или новый) → название → артикул. */
    private suspend fun findOnPhone(bmp: Bitmap, row: ItemRow): Hit? {
        val codes = listOf(row.barcode, row.newBarcode).map { digits(it) }.filter { it.length >= 8 }
        val art = digits(row.article).takeIf { it.length >= 5 }
        val tokens = nameTokens(row.name)
        if (codes.isEmpty() && art == null && tokens.isEmpty()) return null
        val rec = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val text = rec.process(InputImage.fromBitmap(bmp, 0)).awaitIt()
            var best: Hit? = null
            var bestName = -1
            for (block in text.textBlocks) for (line in block.lines) {
                val t = line.text.lowercase()
                val d = digits(line.text)
                val nameScore = tokens.count { t.contains(it) }
                var s = nameScore
                if (codes.any { d.contains(it) }) s += 3
                else if (codes.any { d.contains(it.takeLast(9)) }) s += 2
                if (art != null && d.contains(art)) s += 2
                if (s < 2) continue
                val pts = line.cornerPoints?.takeIf { it.size == 4 }?.map { PointF(it.x.toFloat(), it.y.toFloat()) }
                    ?: line.boundingBox?.let { r ->
                        listOf(PointF(r.left.toFloat(), r.top.toFloat()), PointF(r.right.toFloat(), r.top.toFloat()),
                            PointF(r.right.toFloat(), r.bottom.toFloat()), PointF(r.left.toFloat(), r.bottom.toFloat()))
                    } ?: continue
                val better = best == null || s > best.score ||
                    (s == best.score && (nameScore > bestName || (nameScore == bestName && pts.minOf { it.y } < best.poly.minOf { p -> p.y })))
                if (better) { best = Hit(pts, s); bestName = nameScore }
            }
            return best
        } finally {
            rec.close()
        }
    }

    /** Запасной путь: ИИ показывает рамку строки (доли ширины и высоты снимка). Нет ключа/ответа — null. */
    internal fun findByAi(ctx: Context, bmp: Bitmap, row: ItemRow): Hit? {
        if (!AiCfg.ready(ctx)) return null
        return try {
            val k = 1600f / maxOf(bmp.width, bmp.height)
            val small = if (k < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt(), (bmp.height * k).toInt(), true) else bmp
            val bos = ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.JPEG, 82, bos)
            if (small !== bmp) small.recycle()
            val codes = listOf(row.barcode, row.newBarcode).filter { it.isNotBlank() }.joinToString(", ")
            val params = JSONObject().put("name", row.name).put("article", row.article).put("codes", codes)
            val txt = Ai.task(ctx, "docmark", params, bos.toByteArray(), true) {
                "This is a photo of a delivery note (German). Find the printed line of ONE item: name \"${row.name}\"" +
                    (if (codes.isNotEmpty()) ", EAN/barcode $codes" else "") +
                    (if (row.article.isNotBlank()) ", article ${row.article}" else "") +
                    ". Return ONLY JSON {\"found\":true,\"x\":0.1,\"y\":0.2,\"w\":0.8,\"h\":0.03} where x,y,w,h is the box around that item's line " +
                    "as fractions (0..1) of image width and height (x,y = top-left). If the item is not visible: {\"found\":false}."
            }
            val a = txt.indexOf('{')
            val b = txt.lastIndexOf('}')
            if (a < 0 || b <= a) return null
            val o = JSONObject(txt.substring(a, b + 1))
            if (!o.optBoolean("found")) return null
            val x = o.getDouble("x").toFloat(); val y = o.getDouble("y").toFloat()
            val w = o.getDouble("w").toFloat(); val h = o.getDouble("h").toFloat()
            if (w <= 0f || h <= 0f || x < 0f || y < 0f || x + w > 1.02f || y + h > 1.02f) return null
            val W = bmp.width.toFloat(); val H = bmp.height.toFloat()
            Hit(listOf(PointF(x * W, y * H), PointF((x + w) * W, y * H), PointF((x + w) * W, (y + h) * H), PointF(x * W, (y + h) * H)), 1)
        } catch (e: Exception) {
            null
        }
    }

    /** Красная отметка «маркером»: полупрозрачная заливка и двойной неровный контур вокруг строки. */
    internal fun draw(bmp: Bitmap, hit: Hit) {
        val c = Canvas(bmp)
        val side = maxOf(bmp.width, bmp.height).toFloat()
        val stroke = maxOf(4f, side / 240f)
        val cx = hit.poly.map { it.x }.average().toFloat()
        val cy = hit.poly.map { it.y }.average().toFloat()
        // отступ от текста: чуть больше высоты строки
        val lineH = minOf(
            hypot(hit.poly[0], hit.poly[3]), hypot(hit.poly[1], hit.poly[2])
        ).coerceAtLeast(stroke * 3f)
        val pad = lineH * 0.45f + stroke
        val big = hit.poly.map { p ->
            val dx = p.x - cx; val dy = p.y - cy
            val len = Math.sqrt((dx * dx + dy * dy).toDouble()).toFloat().coerceAtLeast(1f)
            PointF(p.x + dx / len * pad, p.y + dy / len * pad)
        }
        fun path(ox: Float, oy: Float) = Path().apply {
            big.forEachIndexed { i, p -> if (i == 0) moveTo(p.x + ox, p.y + oy) else lineTo(p.x + ox, p.y + oy) }
            close()
        }
        val red = 0xFFE53935.toInt()
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = red; alpha = 45 }
        c.drawPath(path(0f, 0f), fill)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; color = red; strokeWidth = stroke
            strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
            pathEffect = CornerPathEffect(lineH * 0.5f)
        }
        c.drawPath(path(0f, 0f), pen)
        pen.alpha = 170
        pen.strokeWidth = stroke * 0.8f
        c.drawPath(path(stroke * 0.8f, stroke * 0.6f), pen)
    }

    private fun hypot(a: PointF, b: PointF): Float {
        val dx = a.x - b.x; val dy = a.y - b.y
        return Math.sqrt((dx * dx + dy * dy).toDouble()).toFloat()
    }

    /** Ищет строку товара на снимке и рисует отметку; снимок перезаписывается. Если строка не найдена, снимок остаётся как есть. */
    suspend fun apply(ctx: Context, photoName: String, row: ItemRow): Result = withContext(Dispatchers.IO) {
        val f = Media.file(ctx, photoName)
        val bmp0 = loadBitmap(f, 2400) ?: return@withContext Result(false, "Фото сохранено без отметки: не удалось открыть снимок")
        val bmp = if (bmp0.isMutable) bmp0 else bmp0.copy(Bitmap.Config.ARGB_8888, true).also { bmp0.recycle() }
        try {
            var how = "телефон"
            var hit = try { findOnPhone(bmp, row) } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; null }
            if (hit == null) { how = "ИИ"; hit = findByAi(ctx, bmp, row) }
            if (hit == null) return@withContext Result(false, "Строку на бумаге не нашёл — фото сохранено без отметки. Снимите ближе и ровнее")
            draw(bmp, hit)
            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            Result(true, "Строка отмечена красным ($how)")
        } finally {
            bmp.recycle()
        }
    }
}
