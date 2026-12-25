package ru.storage.app

import android.content.Context
import android.content.Intent
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Журнал сбоев и времени отметок. Хранится на телефоне, никуда сам не отправляется. */
object Diag {
    private var file: File? = null
    private val secret = Regex("(?i)(bearer\\s+\\S+|(password|passwort|token|authorization|cookie)[\"']?\\s*[:=]\\s*\\S+|[A-Za-z0-9_\\-.]{40,}|[\\w.+-]+@[\\w-]+\\.\\w+)")

    fun init(ctx: Context) { if (file == null) file = File(ctx.applicationContext.filesDir, "diag.txt") }

    @Synchronized
    fun log(tag: String, message: String) {
        val f = file ?: return
        try {
            if (f.length() > 200_000) f.writeText(f.readText().takeLast(100_000))
            val time = SimpleDateFormat("dd.MM HH:mm:ss", Locale.US).format(Date())
            val clean = message.replace(secret, "…").replace('\n', ' ').take(300)
            f.appendText("$time $tag: $clean\n")
        } catch (e: Exception) {
        }
    }

    /** Отправить журнал через «Поделиться»: получателя выбирает человек. */
    fun share(ctx: Context) {
        init(ctx)
        val text = file?.takeIf { it.exists() }?.readText()?.takeLast(60_000) ?: "Журнал пуст."
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        ctx.startActivity(Intent.createChooser(send, "Отчёт о сбоях"))
    }
}
