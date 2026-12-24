package ru.storage.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import java.util.UUID
import kotlin.concurrent.thread

/** driveName — имя файла в медиа-папке, если накладную уже поставили в очередь на Google Диск при сканировании (повторно не грузим). */
/** fromWidget — скан сделан кнопкой виджета: после «Приём товаров» приложение сворачивается обратно. */
data class IncomingFile(val name: String, val path: String, val driveName: String = "", val fromWidget: Boolean = false)

/** Файлы, пришедшие через «Поделиться» / «Открыть через приложение» / выбор из «Приёма». */
object Incoming {
    /** Файлы, которым ещё не выбран способ приёма (спрашиваем по очереди). */
    val pending = mutableStateListOf<IncomingFile>()

    /** Партия, открытая на экране сейчас. null — обычный интерфейс; все партии при этом продолжают жить в AutoReceiveHolder. */
    var openPath by mutableStateOf<String?>(null)

    /** Запомнить открытую партию на телефоне: после сворачивания и выгрузки из памяти приложение откроется на ней же. */
    fun persistOpen(ctx: Context) {
        ctx.applicationContext.getSharedPreferences("open_batch", Context.MODE_PRIVATE)
            .edit().putString("path", openPath ?: "").apply()
    }

    /** Вернуть открытую партию после запуска (партии уже восстановлены из черновиков). */
    fun restoreOpen(ctx: Context) {
        if (openPath != null) return
        val p = ctx.applicationContext.getSharedPreferences("open_batch", Context.MODE_PRIVATE)
            .getString("path", "") ?: ""
        if (p.isNotEmpty() && AutoReceiveHolder.find(p) != null) openPath = p
    }

    /** Создать партию (или вернуться к уже существующей) и, если open, открыть её. */
    fun start(ctx: Context, f: IncomingFile, mode: String, open: Boolean = true) {
        pending.remove(f)
        AutoReceiveHolder.create(ctx.applicationContext, f, mode == "name")
        if (open) openPath = f.path
    }

    fun discardPending(f: IncomingFile) {
        pending.remove(f)
        try {
            File(f.path).delete()
        } catch (e: Exception) {
        }
    }

    /**
     * «Приём товаров» в окне выбора: документ только сохраняется, как скан в «Приёме товаров» (телефон, Диск, база,
     * «Документы дня»), партия не создаётся. Скан с камеры уже записан — тогда повторной копии не будет.
     */
    fun saveAsDocument(ctx: Context, f: IncomingFile, onDone: (Boolean) -> Unit) {
        pending.remove(f)
        val app = ctx.applicationContext
        thread {
            val saved = try {
                val db = ProductDb.get(app)
                val name = f.driveName.ifBlank { Media.importFile(app, File(f.path), db, "IN").orEmpty() }
                if (name.isNotBlank()) {
                    Media.uploadPending(app, db)
                    DayDocs.add(app, name, Session.displayName) // то же имя второй раз не добавляется
                    File(f.path).delete()
                }
                name.isNotBlank()
            } catch (e: Exception) {
                false
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                // не сохранилось: файл остаётся, окно выбора появится снова
                if (!saved) pending.add(f)
                Toast.makeText(app, if (saved) "Документ сохранён" else "Документ не сохранён", Toast.LENGTH_LONG).show()
                onDone(saved)
            }
        }
    }

    private fun displayName(ctx: Context, uri: Uri): String? = try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (e: Exception) {
        null
    } ?: uri.lastPathSegment?.substringAfterLast('/')

    /**
     * Копия файла во внутреннем кэше (доступ по content:// может пропасть). Вызывать не в главном потоке.
     * У каждого файла своя папка — два файла с одинаковым именем не затирают друг друга, партии не путаются.
     * startMode == null — спросить способ приёма; "auto"/"name" — сразу создать партию (open — открыть её на экране).
     */
    fun accept(ctx: Context, uri: Uri, startMode: String? = null, open: Boolean = true, driveName: String = "", fromWidget: Boolean = false) {
        try {
            val app = ctx.applicationContext
            val name = displayName(app, uri) ?: "file.pdf"
            val dir = File(app.cacheDir, "incoming/" + UUID.randomUUID().toString()).also { it.mkdirs() }
            val target = File(dir, name.replace(Regex("[\\\\/:*?\"<>|]"), "_"))
            val ins = app.contentResolver.openInputStream(uri) ?: return
            ins.use { i -> target.outputStream().use { o -> i.copyTo(o) } }
            val f = IncomingFile(name, target.path, driveName, fromWidget)
            if (startMode == null) pending.add(f) else start(app, f, startMode, open)
        } catch (e: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun streamExtra(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)

    @Suppress("DEPRECATION")
    private fun streamList(intent: Intent): List<Uri> =
        (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)) ?: emptyList()

    /**
     * Присланный файл партии (HTML со встроенными данными): база загружается из самого файла, интернет не нужен.
     * true — это был файл партии (дальше как PDF/фото его обрабатывать не надо).
     */
    private fun batchFromHtml(ctx: Context, uri: Uri): Boolean {
        val app = ctx.applicationContext
        val isHtml = (app.contentResolver.getType(uri) ?: "").startsWith("text/html") ||
            (displayName(app, uri) ?: "").lowercase().let { it.endsWith(".html") || it.endsWith(".htm") }
        if (!isHtml) return false
        return try {
            val text = app.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return true
            val m = Regex("<script[^>]*id=['\"]lager-batch['\"][^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL).find(text)
            if (m == null) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(app, "В этом файле нет данных партии Warehouse", Toast.LENGTH_LONG).show()
                }
                return true
            }
            val o = org.json.JSONObject(m.groupValues[1].replace("<\\/", "</"))
            android.os.Handler(android.os.Looper.getMainLooper()).post { AsmStore.receiveJson(app, o) }
            true
        } catch (e: Exception) {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                Toast.makeText(app, "Не удалось прочитать файл партии", Toast.LENGTH_LONG).show()
            }
            true
        }
    }

    fun handleIntent(ctx: Context, intent: Intent?) {
        if (intent == null) return
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(streamExtra(intent))
            Intent.ACTION_SEND_MULTIPLE -> streamList(intent)
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            else -> emptyList()
        }
        // ссылка на партию текстом («Поделиться» из WhatsApp и др.): партия скачивается и открывается «Сборка»
        if (uris.isEmpty() && intent.action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true) {
            val t = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            if (BatchShare.codeFrom(t) != null) {
                AsmStore.receive(ctx, t) { Toast.makeText(ctx.applicationContext, it, Toast.LENGTH_LONG).show() }
            }
            return
        }
        if (uris.isNotEmpty()) thread { uris.forEach { if (!IosLists.takeUri(ctx, it) && !batchFromHtml(ctx, it)) accept(ctx, it) } }
    }
}

@Composable
fun IncomingChoiceDialog(f: IncomingFile) {
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = { Incoming.discardPending(f) },
        title = { Text("Что сделать с файлом?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(f.name, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(4.dp))
                Button(onClick = { Incoming.start(ctx, f, "auto") }, modifier = Modifier.fillMaxWidth()) {
                    Text("Автоприём")
                }
                OutlinedButton(onClick = { Incoming.start(ctx, f, "name") }, modifier = Modifier.fillMaxWidth()) {
                    Text("Приём по имени")
                }
                OutlinedButton(
                    onClick = {
                        var c: Context? = ctx
                        while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
                        val act = c as? android.app.Activity
                        Incoming.saveAsDocument(ctx, f) { ok -> if (ok && f.fromWidget) act?.moveTaskToBack(true) }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Приём товаров") }
            }
        },
        confirmButton = { TextButton(onClick = { Incoming.discardPending(f) }) { Text("Отмена") } }
    )
}

@Composable
fun NameReceiveScreen(f: IncomingFile, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Приём по имени", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(16.dp))
        Text("Файл:", style = MaterialTheme.typography.labelMedium)
        Text(f.name, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text("Дата и время из имени: ${Stamp.parse(f.name)}", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(16.dp))
        Text("Приём по имени в разработке.")
        Spacer(Modifier.height(16.dp))
        Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("Закрыть") }
    }
}
