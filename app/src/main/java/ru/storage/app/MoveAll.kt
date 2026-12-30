package ru.storage.app

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/*
 * Кнопка «Переместить всё»: появляется сразу после успешного «Buchen» (зелёное уведомление сайта).
 * Нажимает на сайте три места: номер палеты → «Gesamten Bestand umlagern» → надпись «Klicken für Start Scan»; дальше человек сканирует сам.
 * После скана сам нажимает «Umlagern», как только сайт показывает эту кнопку.
 * Между шагами ждёт, пока сайт откроет следующее окно (опрос каждые 250 мс), без лишних пауз.
 * «Buchen» приложение здесь не нажимает.
 */
object MoveAll {
    var visible by mutableStateOf(false)
    var running by mutableStateOf(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    private suspend fun js(code: String): String = withTimeoutOrNull(5000L) {
        suspendCancellableCoroutine<String> { cont -> CoglasWeb.runJs(code) { if (cont.isActive) cont.resume(it) } }
    } ?: ""

    /** Повторяет шаг, пока сайт не ответит 'ok' (страница ещё открывается) или не выйдет время. */
    private suspend fun until(step: String, ms: Long): Boolean {
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < ms) {
            val r = js("(window.__cgMove ? window.__cgMove('$step') : 'nohook')")
            if (r == "ok") return true
            delay(250)
        }
        return false
    }

    fun start(ctx: Context) {
        if (running) return
        val app = ctx.applicationContext
        running = true
        job?.cancel()   // прошлое ожидание «Umlagern» больше не нужно
        job = scope.launch {
            try {
                js(CoglasWeb.asset(app, "moveall.js"))
                // уже на странице палеты (кнопка перемещения есть) — первый шаг пропускаем
                val onPalletPage = until("move", 400)
                if (!onPalletPage) {
                    if (!until("pallet", 6000)) { fail(app, "Не нашёл номер палеты в списке. Откройте её на сайте сами."); return@launch }
                    delay(200)
                    if (!until("move", 12000)) { fail(app, "Страница палеты не открылась: нет кнопки «Gesamten Bestand umlagern»."); return@launch }
                }
                if (!until("form", 12000)) { fail(app, "Форма перемещения не открылась."); return@launch }
                delay(200)
                // третье место: нажать по «Klicken für Start Scan» (станет «Bereit zum scannen») — камеру не открываем
                if (!until("ready", 10000)) fail(app, "Нажмите на «Klicken für Start Scan» сами.")
                visible = false
            } finally {
                running = false
            }
            finishAfterScan(app)
        }
    }

    /** Ждём, пока человек отсканирует код цели и появится «Umlagern», и нажимаем её (один раз). Не дольше 3 минут. */
    private suspend fun finishAfterScan(app: Context) {
        if (!until("arm", 3000)) return
        val t0 = System.currentTimeMillis()
        var noForm = 0
        while (System.currentTimeMillis() - t0 < 180_000L) {
            delay(250)
            when (js("(window.__cgMove ? window.__cgMove('finish') : 'nohook')")) {
                "ok" -> { CoglasWeb.homeMode = true; visible = false; fail(app, "«Umlagern» нажата — проверьте сообщение сайта."); return }
                // форму закрыли (или страницу перезагрузили) — больше не ждём
                "noform", "nohook" -> if (++noForm >= 8) return
                else -> noForm = 0
            }
        }
    }

    private fun fail(app: Context, msg: String) {
        Toast.makeText(app, msg, Toast.LENGTH_LONG).show()
    }
}
