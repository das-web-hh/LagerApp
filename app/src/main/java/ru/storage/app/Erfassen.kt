package ru.storage.app

import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.webkit.WebView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import kotlin.coroutines.resume

/** Скан в окне «Vereinnahmung»: «Erfassen» -> код как с внешнего сканера; не встал -> клавиатура, поле, галочка. */
object Erfassen {
    private val scope = CoroutineScope(Dispatchers.Main)
    private var busy = false

    private suspend fun js(w: WebView, script: String): String = suspendCancellableCoroutine { c ->
        w.evaluateJavascript(script) { r -> if (c.isActive) c.resume(r.orEmpty().trim('"')) }
    }

    /** other() — это не окно «Vereinnahmung»: код идёт прежним путём. */
    fun scan(w: WebView?, code: String, other: () -> Unit) {
        if (w == null) { other(); return }
        if (busy) { CoglasWeb.siteToast("Ещё вводится предыдущий код, повторите скан."); return }
        busy = true
        val q = JSONObject.quote(code)
        scope.launch {
            try {
                if (js(w, "window.__cgErf ? window.__cgErf.open($q) : 'no'") != "ok") { other(); return@launch }
                var ready = false
                for (t in 0 until 12) {
                    delay(250)
                    ready = js(w, "window.__cgErf.ready()") == "yes"
                    if (ready) break
                    if (t == 4) js(w, "window.__cgErf.again()")   // обычное нажатие не подействовало: «пальцем»
                }
                if (!ready) { CoglasWeb.siteToast("Не открылось «Erfassen». Код: $code"); return@launch }
                // способ 1: как внешний сканер — сайт сам знает, куда поставить
                delay(300)
                js(w, "window.__cgErf.blur()")
                type(w, code)
                for (t in 0 until 8) {
                    delay(250)
                    if (js(w, "window.__cgErf.done($q)") == "yes") return@launch
                }
                // способ 2: значок клавиатуры -> поле -> галочка
                if (js(w, "window.__cgErf.ready()") != "yes") { js(w, "window.__cgErf.again()"); delay(1000) }
                if (js(w, "window.__cgErf.manual($q)") != "ok") {
                    CoglasWeb.siteToast("Не нашёл поле для кода: $code")
                    return@launch
                }
                for (t in 0 until 24) {
                    delay(300)
                    if (js(w, "window.__cgErf.done($q)") == "yes") return@launch
                }
                CoglasWeb.siteToast("Проверьте на сайте, встал ли код: $code")
            } finally { busy = false }
        }
    }

    /** Нажатия клавиш прямо в страницу, как у Bluetooth-сканера, с Enter в конце. */
    private fun type(w: WebView, code: String) {
        w.requestFocus()
        val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(code.toCharArray()) ?: return
        events.forEach { w.dispatchKeyEvent(it) }
        val now = SystemClock.uptimeMillis()
        w.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0))
        w.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0))
    }
}
