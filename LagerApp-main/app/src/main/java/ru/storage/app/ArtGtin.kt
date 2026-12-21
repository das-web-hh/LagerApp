package ru.storage.app

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume

/*
 * Штрих-коды товаров с сайта Coglas «как человек»: меню System → Артикул → поиск → строка товара → поле GTIN.
 * Работает по кнопке «На сайт» в приёме по имени (когда три автоматические попытки через запросы к сайту
 * не нашли штрихкод у части строк). Сайт открывается поверх экрана подсчёта, скрипт assets/coglas/artgtin.js
 * сам проходит по меню и по товарам, а найденный GTIN сразу подставляется в строку.
 * Скрипт ничего не меняет на сайте: только ищет и читает.
 */
object CoglasArtGtin {
    class Req(val id: Int, val name: String, val article: String)
    class Hit(val id: Int, val gtin: String, val exact: Boolean, val why: String)

    /** Окно сайта поверх экрана подсчёта открыто. */
    var visible by mutableStateOf(false)
    var running by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var status by mutableStateOf("")
    var done by mutableIntStateOf(0)
    var total by mutableIntStateOf(0)
    var found by mutableIntStateOf(0)

    /** Кому принадлежит запуск (партия): окно рисует только её экран. */
    @Volatile var owner: Any? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private val log = StringBuilder()

    private fun note(s: String) {
        log.append(s).append('\n')
        if (log.length > 12000) log.delete(0, log.length - 9000)
    }

    private suspend fun js(code: String): String = withTimeoutOrNull(8000L) {
        suspendCancellableCoroutine<String> { cont ->
            CoglasWeb.runJs(code) { if (cont.isActive) cont.resume(it) }
        }
    } ?: ""

    /** Названия не найденных на сайте товаров и причина (для сообщения после работы). */
    class Report(val found: Int, val total: Int, val missed: List<Pair<String, String>>)

    fun start(
        ctx: Context,
        owner: Any,
        reqs: List<Req>,
        onHit: (Hit) -> Unit,
        onFinish: (Report) -> Unit
    ) {
        if (reqs.isEmpty()) return
        stop()
        val app = ctx.applicationContext
        this.owner = owner
        log.setLength(0)
        failed = false
        running = true
        visible = true
        done = 0
        found = 0
        total = reqs.size
        status = "Открываю сайт…"
        val names = reqs.associate { it.id to it.name }
        val missed = ArrayList<Pair<String, String>>()
        val payload = JSONObject().put(
            "items",
            JSONArray().also { a -> reqs.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("article", it.article)) } }
        ).toString()

        job = scope.launch {
            var st = "{\"i\":0,\"ph\":\"search\",\"s\":{}}"
            var lastProgress = System.currentTimeMillis()
            var menuTries = 0
            var menuWaitUntil = 0L
            var lastLine = ""
            while (isActive) {
                delay(600)
                val now = System.currentTimeMillis()
                if (now < menuWaitUntil) continue
                val raw = js(
                    "(window.__cgGtinTick ? window.__cgGtinTick(" + JSONObject.quote(payload) + "," +
                        JSONObject.quote(st) + ") : 'nohook')"
                )
                if (raw == "nohook") {
                    // страница загрузилась без скрипта (или перезагрузилась): вставляем его
                    try { js(CoglasWeb.asset(app, "artgtin.js")) } catch (e: Exception) { }
                    if (now - lastProgress > 60000) { fail("Сайт не отвечает. Войдите в Coglas и нажмите «На сайт» снова."); return@launch }
                    continue
                }
                if (!raw.startsWith("{")) {
                    // «Сайт ещё не открыт.» — окно только открывается
                    status = if (raw.isBlank()) "Жду сайт…" else raw.take(120)
                    if (now - lastProgress > 60000) {
                        fail("Сайт не открылся. Войдите в Coglas на этой странице и нажмите «На сайт» снова.")
                        return@launch
                    }
                    continue
                }
                val o = try { JSONObject(raw) } catch (e: Exception) { continue }
                o.optJSONObject("st")?.let { st = it.toString() }
                val msg = o.optString("msg")
                val state = o.optString("status")
                val line = "$state | $msg"
                if (line != lastLine) { lastLine = line; note(line) }
                if (msg.isNotBlank()) status = msg
                when (state) {
                    "acted" -> lastProgress = now
                    "need_menu" -> {
                        if (menuTries >= 4) {
                            fail("Не удалось открыть System → Артикул. Откройте раздел «Артикул» на сайте вручную и нажмите «На сайт» снова.")
                            return@launch
                        }
                        menuTries++
                        lastProgress = now
                        CoglasWeb.openMenu("Artikel", "Артикул")
                        menuWaitUntil = now + 5000
                    }
                    "item" -> {
                        lastProgress = now
                        menuTries = 0
                        val itm = o.optJSONObject("item")
                        if (itm != null) {
                            val h = Hit(itm.optInt("id"), itm.optString("gtin"), itm.optBoolean("exact"), itm.optString("why"))
                            done++
                            if (h.gtin.isNotBlank()) {
                                found++
                                try { onHit(h) } catch (e: Exception) { }
                            } else {
                                missed.add((names[h.id] ?: "") to h.why)
                            }
                        }
                    }
                    "done" -> {
                        status = "Готово: найдено $found из $total"
                        running = false
                        note("готово")
                        delay(900)
                        visible = false
                        try { onFinish(Report(found, total, missed)) } catch (e: Exception) { }
                        return@launch
                    }
                    "error" -> { fail(msg); return@launch }
                }
                if (now - lastProgress > 60000) {
                    fail("Нет движения 60 секунд. " + msg)
                    return@launch
                }
            }
        }
    }

    private suspend fun fail(msg: String) {
        status = msg.ifBlank { "Остановлено." }
        failed = true
        running = false
        note("ОШИБКА: $status")
        // что видно на странице — в отчёт, чтобы можно было поправить скрипт
        try {
            val p = js("(window.__cgGtinProbe ? window.__cgGtinProbe() : '')")
            if (p.isNotBlank()) note("страница: " + p.take(1200))
        } catch (e: Exception) { }
    }

    fun stop() {
        job?.cancel()
        job = null
        if (running) { status = "Остановлено."; failed = true }
        running = false
    }

    /** Закрыть окно сайта (и остановить поиск, если он ещё идёт). */
    fun close() {
        stop()
        visible = false
    }

    fun report(): String = "Поиск штрихкодов на сайте\n$status\n\n$log"
}

/** Плашка внизу окна сайта: что сейчас делает поиск штрихкодов, сколько найдено, «Стоп». */
@Composable
fun CoglasArtGtinBanner(modifier: Modifier = Modifier) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val g = CoglasArtGtin
    Card(
        modifier = modifier.fillMaxWidth().padding(8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (g.running) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.5.dp)
                Text(
                    when {
                        g.running -> "Ищу штрихкоды на сайте: ${g.done} из ${g.total} · найдено ${g.found}"
                        g.failed -> "Поиск остановлен — найдено ${g.found} из ${g.total}"
                        else -> "Готово: найдено ${g.found} из ${g.total}"
                    },
                    style = MaterialTheme.typography.titleSmall
                )
            }
            if (g.running) {
                LinearProgressIndicator(
                    progress = { if (g.total > 0) g.done / g.total.toFloat() else 0f },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (g.status.isNotBlank()) Text(g.status, style = MaterialTheme.typography.bodyMedium, maxLines = 3)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (g.running) {
                    Button(onClick = { g.stop() }) { Text("Стоп") }
                } else {
                    Button(onClick = { g.close() }) { Text("Закрыть") }
                }
                if (!g.running && g.failed) {
                    OutlinedButton(onClick = {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("coglas_gtin", g.report()))
                        Toast.makeText(ctx, "Отчёт скопирован", Toast.LENGTH_SHORT).show()
                    }) { Text("Копировать отчёт") }
                }
            }
        }
    }
}
