package ru.storage.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal fun Context.pgActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/**
 * Сканер документа для окна «Проблемные товары»: возвращает PDF в onPdf (в очередь автоприёма скан НЕ попадает).
 * Тот же сканер, что в главном поиске (или свой, если включён в настройках «Сканер документов»).
 */
@Composable
fun rememberDocScannerFor(onPdf: (Uri) -> Unit): () -> Unit {
    val ctx = LocalContext.current
    val cb = rememberUpdatedState(onPdf)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            GmsDocumentScanningResult.fromActivityResultIntent(res.data)?.pdf?.uri?.let { cb.value(it) }
        }
    }
    val ownLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val pdf = if (res.resultCode == Activity.RESULT_OK) OwnScan.pdfFrom(res.data) else null
        if (pdf != null) cb.value(pdf)
    }
    return start@{
        val act = ctx.pgActivity() ?: return@start
        if (OwnScan.enabled(ctx)) {
            ownLauncher.launch(OwnScan.intent(act))
            return@start
        }
        val opts = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(false)
            .setPageLimit(10)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        GmsDocumentScanning.getClient(opts).getStartScanIntent(act)
            .addOnSuccessListener { sender -> launcher.launch(IntentSenderRequest.Builder(sender).build()) }
            .addOnFailureListener {
                Toast.makeText(ctx, "Сканер недоступен: " + (it.message ?: ""), Toast.LENGTH_LONG).show()
            }
    }
}

/** Отправитель и номер нашего заказа (EB…) из документа; пустая строка — не найдено. error — последняя ошибка ИИ. */
class DocHeader(val sender: String, val order: String, val error: String)

/**
 * Сразу после скана: первые листы уходят на ИИ (Ai.identify, как в автоприёме), если ключ ИИ настроен.
 * Чего ИИ не нашёл (или ИИ недоступен) — дополнительно ищется распознаванием на телефоне (DocIds).
 */
suspend fun recognizeDocHeader(ctx: Context, pdf: Uri): DocHeader = withContext(Dispatchers.IO) {
    val app = ctx.applicationContext
    val src = try { ScanFix.fix(app, pdf) } catch (e: Exception) { pdf }
    val file = File(app.cacheDir, "pg_doc_${System.nanoTime()}.pdf")
    try {
        val input = app.contentResolver.openInputStream(src) ?: return@withContext DocHeader("", "", "файл скана не открылся")
        input.use { i -> file.outputStream().use { o -> i.copyTo(o) } }
        val doc = openPageSource(file)
        var s = "none"
        var o = "none"
        var err = ""
        try {
            val n = doc.count
            if (AiCfg.ready(app)) {
                for (i in 0 until minOf(n, 4)) {
                    val png = try { doc.renderBw(i) } catch (e: Exception) { continue }
                    try {
                        val r = Ai.identify(app, png, i + 1, n)
                        if (s == "none" && r.sender != "none") s = r.sender
                        if (o == "none" && r.order != "none") o = r.order
                    } catch (e: Exception) {
                        err = e.message ?: e.javaClass.simpleName
                    }
                    if (s != "none" && o != "none") break
                }
            } else {
                err = "ИИ не настроен"
            }
            if (s == "none" || o == "none") {
                try {
                    val ids = DocIds.find(doc)
                    if (s == "none" && !InvoiceCheck.isNone(ids.sender)) s = ids.sender
                    if (o == "none" && !InvoiceCheck.isNone(ids.order)) o = ids.order
                } catch (e: Exception) {
                }
            }
        } finally {
            try { doc.close() } catch (e: Exception) { }
        }
        val sender = if (InvoiceCheck.isNone(s)) "" else cleanSenderName(s)
        val order = if (InvoiceCheck.isNone(o)) "" else Ai.normalizeOrder(o).let { if (InvoiceCheck.isNone(it)) "" else it }
        DocHeader(sender, order, err)
    } finally {
        try { file.delete() } catch (e: Exception) { }
    }
}
