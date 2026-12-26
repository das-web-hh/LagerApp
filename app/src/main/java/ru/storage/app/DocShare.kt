package ru.storage.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** PDF → системное меню «Поделиться» (мессенджер, почта и т. п.). Вызывать из главного потока. */
suspend fun sharePdfBytes(ctx: Context, title: String, pdf: ByteArray) {
    val app = ctx.applicationContext
    val safe = title.replace(Regex("[^\\p{L}\\p{N}_.-]+"), "_").take(60).ifBlank { "Документ" }
    val file = withContext(Dispatchers.IO) {
        val dir = File(app.cacheDir, "export").apply { mkdirs() }
        File(dir, "$safe.pdf").apply { writeBytes(pdf) }
    }
    val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri("", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(send, "Поделиться документом").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Сохранённый HTML-документ → PDF → «Поделиться». */
suspend fun shareHtmlDoc(ctx: Context, title: String, html: String) {
    try {
        val pdf = HtmlPdf.render(ctx.applicationContext, html) ?: throw RuntimeException("не удалось создать PDF")
        sharePdfBytes(ctx, title, pdf)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Toast.makeText(ctx, "Не удалось поделиться: ${e.message ?: e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
    }
}
