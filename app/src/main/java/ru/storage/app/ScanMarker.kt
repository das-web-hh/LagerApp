package ru.storage.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

/*
 * Очередь отметок: скан считается сразу, а галочки на сайте ставятся потом, по одной.
 * Код уходит из очереди только после поставленной галочки (или если его нет в записи). Очередь переживает перезапуск.
 */
object ScanMarker {
    data class Task(val rec: String, val code: String)

    val queue = mutableStateListOf<Task>()
    var done by mutableIntStateOf(0)
        private set
    var waiting by mutableStateOf(false)
        private set
    /** Пауза: нажали ⏸ или сайт нашёл несколько одинаковых позиций. Дальше — только по ▶. */
    var paused by mutableStateOf(false)
        private set
    /** Почему пауза (что отметить вручную); пусто — нажали ⏸ сами. */
    var pauseText by mutableStateOf("")
        private set
    /** Сколько позиций записи приходится на товар, который сейчас отмечаем. */
    private var positions = 1

    private val main = Handler(Looper.getMainLooper())
    private var ctx: Context? = null
    private var active: Task? = null
    private var startedAt = 0L
    private var activeId = 0
    private var article = ""
    private var byArticle = false
    private var nextId = 1_000_000_000

    fun record(): String = SiteIndex.kind + ":" + SiteIndex.id

    private fun sp(c: Context) = c.getSharedPreferences("scan_marker", Context.MODE_PRIVATE)

    fun init(c: Context) {
        if (ctx != null) return
        ctx = c.applicationContext
        try {
            val a = JSONArray(sp(c).getString("queue", "[]"))
            for (i in 0 until a.length()) a.getJSONObject(i).let { queue.add(Task(it.getString("rec"), it.getString("code"))) }
        } catch (e: Exception) {
        }
        pump()
    }

    private fun save() {
        val a = JSONArray()
        queue.forEach { a.put(JSONObject().put("rec", it.rec).put("code", it.code)) }
        ctx?.let { sp(it).edit().putString("queue", a.toString()).apply() }
    }

    fun add(c: Context, code: String) {
        init(c)
        val t = Task(record(), code)
        if (queue.isEmpty()) done = 0
        if (t !in queue) { queue.add(t); save() }
        pump()
    }

    /** Убрать код из очереди открытой записи (человек сам снял галочку). */
    fun drop(c: Context, code: String) {
        init(c)
        if (queue.remove(Task(record(), code))) save()
    }

    /** «Продолжить подсчёт»: сайт сбросил галочки — ставим их заново по всем посчитанным кодам. */
    fun remark(c: Context, rec: String, codes: List<String>, tries: Int = 0) {
        init(c)
        if (ScanSession.openId != rec) return
        // список записи на сайте ещё не прочитан: ждём, чтобы не привязать коды к чужой записи
        if (!SiteIndex.ready) {
            if (tries < 60) main.postDelayed({ remark(c, rec, codes, tries + 1) }, 500)
            return
        }
        codes.forEach { add(c, it) }
    }

    /** Страницу обновили: ответа на начатую отметку уже не будет, берём очередь заново. */
    fun restart() {
        paused = false
        pauseText = ""
        active = null
        activeId = 0
        later(3000)
    }

    fun pause(text: String = "") {
        paused = true
        pauseText = text
    }

    fun play() {
        paused = false
        pauseText = ""
        later(100)
    }

    /** Одинаковых позиций несколько: программа не выбирает, ждёт, пока человек отметит сам и нажмёт ▶. */
    private fun holdForHand(name: String) {
        val t = active ?: return
        // другие отметки того же артикула человек ставит сейчас сам
        val base = t.code.substringBefore('\u001F')
        queue.removeAll { it.rec == t.rec && it.code.substringBefore('\u001F') == base }
        save()
        done++
        pause("Товар $name: несколько одинаковых позиций. Отметьте нужные и нажмите ▶.")
        release(100)
    }

    fun clear() {
        paused = false; pauseText = ""
        queue.clear(); active = null; done = 0; waiting = false
        save()
    }

    private fun later(ms: Long) {
        main.removeCallbacks(tick)
        main.postDelayed(tick, ms)
    }

    private val tick = Runnable { pump() }

    private fun pump() {
        val c = ctx ?: return
        if (paused || active != null || queue.isEmpty()) return
        val t = queue.firstOrNull { it.rec == record() }
        if (t == null || !SiteIndex.ready) { waiting = !SiteIndex.loading; later(1000); return }
        active = t
        startedAt = System.currentTimeMillis()
        val id = nextId++
        activeId = id
        CoglasWeb.runJs("window.__cgScanCtx ? window.__cgScanCtx() : ''") { k ->
            if (activeId != id) return@runJs
            if (!SiteIndex.matches(k)) { waiting = true; release(1500); return@runJs }
            waiting = false
            SiteIndex.lookup(c, t.code) { h ->
                if (activeId != id) return@lookup
                if (h == null) {
                    queue.remove(t); save()
                    // «@A:…» — ручная отметка, а не скан: в «ненайденные штрихкоды» её не пишем
                    if (!t.code.startsWith("@A:")) CoglasWeb.notInRecord(c, t.code)
                    release(100)
                } else {
                    article = h.article
                    positions = h.positions
                    ScanSession.refineCode(c, t.code, h.article, h.name)
                    // одинаковых позиций несколько: показываем их поиском сайта, отмечает человек
                    if (h.positions > 1) {
                        byArticle = t.code.startsWith("@A:")
                        askSite(id, t.code)
                        main.postDelayed({ if (activeId == id && active != null) release(100) }, 120_000)
                        return@lookup
                    }
                    CoglasWeb.runJs("window.__cgMark ? window.__cgMark($id, ${JSONObject.quote(t.code)}, ${JSONObject.quote(h.article)}) : 'nohook'") { r ->
                        // страница занята или перезагружается — повторим; нет ответа дольше 2 минут — тоже
                        if (r != "started") release(700) else main.postDelayed({ if (activeId == id && active != null) release(100) }, 120_000)
                    }
                }
            }
        }
    }

    private fun release(ms: Long) {
        active = null
        activeId = 0
        later(ms)
    }

    private fun finish(ok: Boolean) {
        val t = active ?: return
        Diag.log("отметка", (if (ok) "готово" else "не вышло") + " за " + (System.currentTimeMillis() - startedAt) + " мс, код " + t.code)
        queue.remove(t)
        if (ok) done++ else queue.add(t)   // не получилось: в конец очереди, код не теряется
        save()
        release(if (ok) 100 else 3000)
    }

    /** Ответ страницы. Строки на экране нет (позиций больше 50) — код идёт в поиск самого сайта. */
    fun marked(id: Int, ok: Boolean) {
        val t = active ?: return
        if (id != activeId) return
        if (ok) finish(true)
        else {
            byArticle = false
            askSite(id, t.code)
        }
    }

    private fun askSite(id: Int, rawCode: String) {
        val code = rawCode.substringBefore('\u001F')   // поиск сайта номер строки не понимает
        CoglasWeb.runJs("window.__cgGtinScan ? window.__cgGtinScan($id, ${JSONObject.quote(code)}, ${JSONObject.quote(article)}) : 'nohook'") { r ->
            if (id == activeId && r != "started" && r != "ok") { if (r == "busy") release(700) else finish(false) }
        }
    }

    /** Сайт сам не может выбрать строку: повторять бесполезно, убираем из очереди и говорим человеку. */
    private fun giveUp(text: String) {
        Diag.log("отметка", text)
        val t = active ?: return
        queue.remove(t)
        save()
        OrderScan.big(0, false)
        ctx?.let { android.widget.Toast.makeText(it, text, android.widget.Toast.LENGTH_LONG).show() }
        release(100)
    }

    /** true — это ответ на запрос очереди. */
    fun gtinResult(json: String): Boolean {
        val o = try { JSONObject(json) } catch (e: Exception) { return false }
        val id = o.optInt("id")
        if (id < 1_000_000_000) return false
        val t = active
        if (id != activeId || t == null) return true
        val name = article.ifBlank { t.code }
        when (o.optString("v")) {
            "ok" -> finish(true)
            // по штрихкоду сайт не нашёл — пробуем артикул в строке поиска
            "zero" -> if (!byArticle && article.isNotBlank()) {
                byArticle = true
                askSite(id, "@A:$article")
            } else giveUp("Сайт не нашёл товар $name. Отметьте вручную.")
            "many" -> holdForHand(name)
            // все видимые позиции одинаковые: список после поиска не меняется и сайт «молчит»
            else -> if (positions > 1) holdForHand(name) else finish(false)
        }
        return true
    }
}

@Composable
fun ScanMarkerBar(modifier: Modifier = Modifier) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) { ScanMarker.init(ctx) }
    val left = ScanMarker.queue.size
    val paused = ScanMarker.paused
    if (left == 0 && !paused) return
    val all = ScanMarker.done + left
    Column(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(
                if (paused) ScanMarker.pauseText.ifEmpty { "Пауза. Осталось отметить: $left" }
                else (if (ScanMarker.waiting) "Пауза: откройте эту запись. " else "Отмечаю на сайте: ") + "${ScanMarker.done} из $all, осталось $left",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).padding(end = 8.dp)
            )
            Button(onClick = { if (paused) ScanMarker.play() else ScanMarker.pause() }) { Text(if (paused) "▶" else "⏸") }
        }
        if (!paused) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        if (all > 0) LinearProgressIndicator(progress = { ScanMarker.done.toFloat() / all }, modifier = Modifier.fillMaxWidth().padding(top = 3.dp))
    }
}
