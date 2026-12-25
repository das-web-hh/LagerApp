package ru.storage.app

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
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
import org.json.JSONObject
import kotlin.coroutines.resume

/**
 * «→» без действия на странице: снова открывает заказ / накладную, из которых вышли по «←».
 * Запоминаются только заказы и накладные с номером (у сайта нет своей истории «вперёд»).
 */
object SiteForward {
    /** (вид: "orders" / "notes", номер); последний — тот, из которого вышли только что. */
    val stack = mutableStateListOf<Pair<String, String>>()
    var running by mutableStateOf(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    /** Запомнить открытую запись и только потом выполнить уход из неё. */
    fun remember(then: () -> Unit) {
        job?.cancel()
        running = false
        CoglasWeb.runJs("window.__cgRec && window.__cgScanCtx ? window.__cgScanCtx() + '|' + window.__cgRec() : ''") { res ->
            val kind = when (res.substringBefore('|')) { "order" -> "orders"; "note" -> "notes"; else -> "" }
            val num = res.substringAfter('|', "")
            if (kind.isNotEmpty() && num.isNotEmpty() && num != "-") {
                val rec = kind to num
                stack.remove(rec)
                stack.add(rec)
                if (stack.size > 20) stack.removeAt(0)
            }
            then()
        }
    }

    private suspend fun js(code: String): String = withTimeoutOrNull(6000L) {
        suspendCancellableCoroutine<String> { cont -> CoglasWeb.runJs(code) { if (cont.isActive) cont.resume(it) } }
    } ?: ""

    fun open(ctx: Context) {
        if (running) return
        val rec = stack.lastOrNull() ?: return
        val app = ctx.applicationContext
        running = true
        job = scope.launch {
            try {
                val err = run(app, rec.first, rec.second)
                if (err == null) stack.remove(rec) else Toast.makeText(app, err, Toast.LENGTH_LONG).show()
            } finally {
                running = false
            }
        }
    }

    private suspend fun run(app: Context, kind: String, num: String): String? {
        var st = "{\"s\":{}}"
        var menuTries = 0
        var injected = false
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < 30_000L) {
            delay(300)
            val raw = js("((window.__cgAutoVer | 0) >= 5 && window.__cgOpenDocTick ? window.__cgOpenDocTick(" +
                JSONObject.quote(num) + "," + JSONObject.quote(kind) + "," + JSONObject.quote(st) + ") : 'nohook')")
            if (raw == "nohook") {
                if (injected) return "Скрипт сайта не загрузился."
                injected = true
                js(CoglasWeb.asset(app, "auto.js"))
                continue
            }
            val o = try { JSONObject(raw) } catch (e: Exception) { continue }
            o.optJSONObject("st")?.let { st = it.toString() }
            when (o.optString("status")) {
                "ready" -> return null
                "error" -> return o.optString("msg").ifEmpty { "Не удалось открыть $num." }
                "otherform" -> return "На сайте открыта другая форма. Сначала закройте её."
                "need_menu" -> {
                    if (menuTries >= 2) return "Не удалось открыть $num."
                    menuTries++
                    CoglasWeb.openMenu(WorkLists.de(kind), WorkLists.ru(kind))
                    delay(2500)
                }
            }
        }
        return "Сайт не открыл $num за 30 секунд."
    }
}
