package ru.storage.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume

/*
 * «Автоматика заказов», этап 1: сканирование в открытом заказе / накладной окон «Заказы» и «Накладные».
 * Первый скан штрихкода идёт на сайт (скрипт hook.js: фильтр «Artikel GTIN» / «Suche», ровно одна позиция → галочка).
 * Повторный скан того же кода только увеличивает счётчик в приложении, сайт не трогается.
 * Если по коду нашлось несколько позиций, ничего не отмечается: человек выбирает нужную в списке приложения.
 * Кнопку «Провести» (Buchen) этот код не нажимает никогда.
 */
object OrderScan {
    class Item(val code: String, var article: String, var name: String, var gtin: String, c: Int, var manual: Boolean) {
        var count by mutableIntStateOf(c)
    }

    class Cand(val idx: Int, val article: String, val name: String, val gtin: String, val done: Boolean)

    class Sess(val kind: String, val id: Long, val number: String) {
        val items = mutableStateListOf<Item>()
        var busy by mutableStateOf("")
        var banner by mutableStateOf("")
        var bannerTick by mutableIntStateOf(0)
        var warn by mutableStateOf("")
        var error by mutableStateOf("")
        var cands by mutableStateOf<List<Cand>>(emptyList())
        var candCode = ""
        val queue = ArrayDeque<String>()
        val extra = HashMap<String, Int>()
        // код (штрихкод) -> артикул из списка приложения: по нему позиция ищется в списке на сайте, если по GTIN не нашлась
        val arts = HashMap<String, String>()
        // позиции, выбранные галочками в списке окна (ключ позиции); живут, пока жив сеанс окна
        val picked = androidx.compose.runtime.mutableStateListOf<String>()
        // строка списка окна, на которую только что навели скан (ключ позиции): окно ставит её на середину экрана
        var focusKey by mutableStateOf("")
        var focusTick by mutableIntStateOf(0)
        var working = false
        // этап 2: создание накладной (OrderNote)
        var noteRunning by mutableStateOf(false)
        var noteBusy by mutableStateOf("")
        var noteError by mutableStateOf("")
        var noteDone by mutableStateOf("")
        var noteWb by mutableStateOf("")
        var noteTruck by mutableStateOf("")
        var noteDate by mutableStateOf("")
        // порядок «Оприходование»: форма накладной открыта на сайте, номер прочитан, ждём мини-окно
        var noteAsk by mutableStateOf(false)
        var noteNumber by mutableStateOf("")
        @Volatile var noteGo = false
        @Volatile var noteCancel = false
        fun total(): Int = items.sumOf { it.count }
    }

    var enabled by mutableStateOf(false)
        private set
    private var loaded = false

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("order_auto", Context.MODE_PRIVATE)

    fun init(ctx: Context) {
        if (loaded) return
        loaded = true
        enabled = prefs(ctx).getBoolean("on", false)
    }

    fun isOn(ctx: Context): Boolean { init(ctx); return enabled }

    fun setEnabled(ctx: Context, v: Boolean) {
        init(ctx)
        enabled = v
        prefs(ctx).edit().putBoolean("on", v).apply()
    }

    private val map = HashMap<String, Sess>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Артикул → GTIN по всем отсканированным в окнах «Заказы» / «Накладные» товарам (для записи партии после «Buchen»). */
    fun gtinByArticle(): Map<String, String> {
        val m = HashMap<String, String>()
        map.values.toList().forEach { s -> s.items.toList().forEach { if (it.article.isNotBlank() && it.gtin.isNotBlank()) m[it.article.trim().lowercase()] = it.gtin } }
        return m
    }

    /** Артикул → сколько раз отсканирован в окнах «Заказы» / «Накладные» (один товар может быть и в заказе, и в накладной: берём большее). */
    fun countsByArticle(): Map<String, Int> {
        val m = HashMap<String, Int>()
        map.values.toList().forEach { s ->
            s.items.toList().filter { it.article.isNotBlank() }.groupBy { it.article.trim().lowercase() }
                .forEach { (a, l) -> m[a] = maxOf(m[a] ?: 0, l.sumOf { it.count }) }
        }
        return m
    }

    /** Есть ли запомненные сканы в окнах «Заказы» / «Накладные». */
    fun hasScans(): Boolean = map.values.any { it.items.isNotEmpty() }

    /** «Сбросить сканы» в настройках: коды и количества из окон «Заказы» / «Накладные». */
    fun clearScans() {
        map.values.forEach { s ->
            if (s.noteRunning) return@forEach   // идёт создание накладной: список сейчас нужен
            s.queue.clear()
            s.items.clear()
            s.arts.clear()
            s.extra.clear()
            s.picked.clear()
            s.cands = emptyList()
            s.candCode = ""
        }
    }

    fun sess(kind: String, id: Long, number: String): Sess = map.getOrPut("$kind:$id") { Sess(kind, id, number) }

    private fun q(s: String) = JSONObject.quote(s)

    // ---------------------------------------------------------------- скан

    fun scan(ctx: Context, s: Sess, raw: String) {
        val code = raw.filter { !it.isWhitespace() }
        if (code.isEmpty()) return
        if (s.noteRunning) {
            s.warn = "Идёт создание накладной, подождите: скан сейчас не принимается."
            return
        }
        if (s.cands.isNotEmpty()) {
            s.warn = "Сначала выберите товар из списка (или отмените выбор)."
            return
        }
        s.error = ""
        // позиций 50 и меньше: приложение само находит строку в списке (не ждёт сайт) и ставит её посередине экрана
        localKey(s, code, s.arts[code].orEmpty())?.let { s.focusKey = it; s.focusTick++ }
        val ex = s.items.firstOrNull { it.code == code }
        if (ex != null) {
            ex.count++
            big(ex.count, true)
            announce(s, ex)
            return
        }
        if (s.queue.contains(code) || curCode[s.kind + ":" + s.id] == code) {
            s.extra[code] = (s.extra[code] ?: 0) + 1
            return
        }
        s.queue.addLast(code)
        pump(ctx, s)
    }

    private val curCode = HashMap<String, String>()

    // большой экран после скана: сколько раз этот товар отсканирован с начала сеанса (ok = false — крестик и звук ошибки)
    var bigTick by mutableIntStateOf(0)
    var bigNum by mutableIntStateOf(0)
    var bigOk by mutableStateOf(true)
    var bigShown by mutableStateOf(false)
    /** Убрать большое число: коснулись экрана или сканируют следующий код. */
    fun hideBig() { bigShown = false }
    internal fun big(n: Int, ok: Boolean) {
        bigNum = n; bigOk = ok; bigShown = true; bigTick++
        // найден — обычный гудок (из «Звук скана»), не найден — другой, «ошибка»
        try { ScanFeedback.beep(ok) } catch (e: Exception) { }
    }

    /** Если в записи не больше стольких позиций, список окна целиком на экране и строку по скану находит само приложение. */
    const val LOCAL_MAX = 50

    private fun normCode(x: String) = x.trim().trimStart('0').lowercase()

    /**
     * Ключ строки списка окна, которой соответствует код (GTIN, ведущие нули не важны; нет — артикул).
     * null — позиций больше LOCAL_MAX, список ещё не загружен или строка не одна: тогда работает сайт, как раньше.
     */
    fun localKey(s: Sess, rawCode: String, article: String = ""): String? {
        val d = WorkLists.st(s.kind).detail?.takeIf { it.id == s.id } ?: return null
        val list = d.items
        if (list.isEmpty() || list.size > LOCAL_MAX) return null
        val byArticle = rawCode.startsWith("@A:")
        val code = rawCode.removePrefix("@A:")
        val wantG = if (!byArticle && code.isNotEmpty() && code.all { it.isDigit() }) normCode(code) else ""
        val wantA = (if (byArticle) code else article).trim().lowercase()
        var hit = if (wantG.isNotEmpty()) list.filter { normCode(WorkLists.gtinOf(it)) == wantG } else emptyList()
        if (hit.isEmpty() && wantA.isNotEmpty()) hit = list.filter { WorkLists.articleOf(it).lowercase() == wantA }
        return if (hit.size == 1) WorkLists.posKey(hit[0]) else null
    }

    /** Сколько раз отсканирована позиция списка (по GTIN или артикулу). */
    fun scannedOf(s: Sess, p: org.json.JSONObject): Int {
        val g = normCode(WorkLists.gtinOf(p))
        val a = WorkLists.articleOf(p).lowercase()
        return s.items.toList().filter {
            (g.isNotEmpty() && normCode(it.gtin) == g) || (a.isNotEmpty() && it.article.trim().lowercase() == a)
        }.sumOf { it.count }
    }

    private fun announce(s: Sess, item: Item) {
        val name = item.name.ifEmpty { item.code }
        val art = if (item.article.isNotEmpty()) " · ${item.article}" else ""
        s.banner = "$name$art — отсканировано ${item.count} шт."
        s.bannerTick++
    }

    private fun pump(ctx: Context, s: Sess) {
        if (s.working) return
        s.working = true
        val app = ctx.applicationContext
        scope.launch {
            try {
                while (s.queue.isNotEmpty() && s.cands.isEmpty()) {
                    val code = s.queue.removeFirst()
                    curCode[s.kind + ":" + s.id] = code
                    process(app, s, code)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                s.error = "Ошибка автоматики: " + (e.message ?: "неизвестно")
            } finally {
                curCode.remove(s.kind + ":" + s.id)
                s.working = false
                s.busy = ""
            }
        }
    }

    private suspend fun process(app: Context, s: Sess, code: String) {
        s.warn = ""
        s.busy = if (s.kind == "orders") "Открываю заказ…" else "Открываю накладную…"
        val err = ensurePage(app, s)
        if (err != null) { s.error = err; s.extra.remove(code); s.busy = ""; return }
        s.busy = "Ищу товар на сайте…"
        var r: JSONObject? = null
        var tries = 0
        while (tries < 4) {
            r = askSite(s, "window.__cgGtinScan ? window.__cgGtinScan(%ID%, ${q(code)}, ${q(s.arts[code].orEmpty())}) : 'nohook'")
            if (r?.optString("v") != "busy") break
            tries++
            delay(1200)
        }
        handle(s, code, r, manual = false)
    }

    private fun handle(s: Sess, code: String, r: JSONObject?, manual: Boolean) {
        s.busy = ""
        val shown = code.removePrefix("@A:")
        when (r?.optString("v").orEmpty()) {
            "ok" -> addItem(s, code, r!!, manual)
            "zero" -> { big(0, false); s.error = "Товар с кодом $shown на сайте не найден."; s.extra.remove(code) }
            "many" -> {
                val a = r!!.optJSONArray("cands")
                val list = ArrayList<Cand>()
                if (a != null) for (i in 0 until a.length()) {
                    val o = a.optJSONObject(i) ?: continue
                    list.add(Cand(o.optInt("idx", i), o.optString("article"), o.optString("name"), o.optString("gtin"), o.optBoolean("done")))
                }
                s.candCode = code
                s.cands = list
                s.warn = "По коду $shown найдено позиций: ${r.optInt("total", list.size)}. Ничего не отмечено, выберите нужную."
            }
            "timeout" -> { s.error = "Сайт не успел найти товар по коду $shown. Ничего не отмечено."; s.extra.remove(code) }
            "nocheck", "nopick" -> { s.error = "Не удалось поставить галочку у найденного товара (код $shown). Проверьте на вкладке «Сайт»."; s.extra.remove(code) }
            "noinput" -> { s.error = "На сайте нет ни фильтра «Artikel GTIN», ни строки поиска. Откройте вкладку «Позиции» на сайте."; s.extra.remove(code) }
            "busy" -> { s.error = "Сайт занят другой операцией. Повторите скан."; s.extra.remove(code) }
            else -> {
                val m = r?.optString("msg").orEmpty()
                s.error = if (r == null) "Сайт не ответил за 30 секунд. Проверьте связь и повторите скан." else "Сбой на сайте${if (m.isNotEmpty()) ": $m" else ""}."
                s.extra.remove(code)
            }
        }
    }

    private fun addItem(s: Sess, code: String, r: JSONObject, manual: Boolean) {
        val extra = s.extra.remove(code) ?: 0
        val art = r.optString("article")
        val item = Item(code, art, r.optString("name"), r.optString("gtin").ifEmpty { if (code.startsWith("@A:")) "" else code }, 1 + extra, manual)
        s.items.add(item)
        big(item.count, true)
        announce(s, item)
        // сайт нашёл товар по артикулу или вручную выбрали: строку всё равно ставим на середину экрана
        localKey(s, code, art)?.let { if (it != s.focusKey) { s.focusKey = it; s.focusTick++ } }
        val warns = ArrayList<String>()
        if (art.isEmpty()) warns.add("Галочка поставлена, но карточку позиции прочитать не удалось. Артикул неизвестен.")
        if (r.optBoolean("done")) warns.add("Эта позиция уже принята полностью (статус «Выполнено»). Проверьте.")
        val sel = if (r.has("selected") && !r.isNull("selected")) r.optInt("selected", -1) else -1
        if (sel in 0 until s.items.size) warns.add("На сайте отмечено: $sel, а в приложении товаров: ${s.items.size}. Прошлые отметки могли сняться, проверьте на вкладке «Сайт».")
        s.warn = warns.joinToString("\n")
    }

    // ---------------------------------------------------------------- выбор из нескольких

    fun pick(ctx: Context, s: Sess, c: Cand) {
        val code = s.candCode
        s.cands = emptyList()
        s.warn = ""
        s.error = ""
        s.working = true
        scope.launch {
            try {
                s.busy = "Отмечаю выбранную позицию…"
                val r = askSite(s, "window.__cgGtinPick ? window.__cgGtinPick(%ID%, ${c.idx}) : 'nohook'")
                handle(s, code, r, manual = true)
            } finally {
                s.working = false
                s.busy = ""
            }
            if (s.queue.isNotEmpty()) pump(ctx, s)
        }
    }

    fun cancelPick(s: Sess) {
        s.extra.remove(s.candCode)
        s.cands = emptyList()
        s.warn = "Выбор отменён. Ничего не отмечено."
    }

    /**
     * Выбранные галочками позиции → оприходование. Каждый выбранный код проходит тот же путь, что и скан
     * (сайт находит позицию и ставит галочку), количество = количество позиции из списка.
     * Когда все найдены без ошибок, сразу нажимается обычная кнопка «Оприходование / Приход товара».
     * Если хоть один код не найден или нужен выбор из нескольких — останавливаемся и показываем причину, оприходование не начинаем.
     */
    fun receiveSelected(ctx: Context, s: Sess, picks: List<Pair<String, Int>>) {
        if (s.noteRunning) return
        if (s.cands.isNotEmpty()) { s.warn = "Сначала выберите товар из списка (или отмените выбор)."; return }
        s.error = ""
        s.warn = ""
        s.noteError = ""
        s.noteDone = ""
        for ((code, qty) in picks) {
            val ex = s.items.firstOrNull { it.code == code }
            if (ex != null) { if (qty > ex.count) ex.count = qty; continue }
            if (s.queue.contains(code) || curCode[s.kind + ":" + s.id] == code) continue
            if (qty > 1) s.extra[code] = qty - 1
            s.queue.addLast(code)
        }
        pump(ctx, s)
        scope.launch {
            while (s.working || (s.queue.isNotEmpty() && s.cands.isEmpty())) delay(300)
            if (s.cands.isNotEmpty()) return@launch
            if (s.error.isNotEmpty()) {
                s.error = s.error + " Оприходование не начато: исправьте и нажмите кнопку ещё раз."
                return@launch
            }
            if (s.items.isEmpty()) { s.noteError = "Нет выбранных товаров для оприходования."; return@launch }
            OrderNote.press(ctx, s)
        }
    }

    // ---------------------------------------------------------------- правка счёта

    fun plus(item: Item) { item.count++ }

    fun minus(s: Sess, item: Item) {
        if (item.count > 1) item.count-- else s.items.remove(item)
    }

    // ---------------------------------------------------------------- работа с сайтом

    internal suspend fun js(code: String): String = withTimeoutOrNull(6000L) {
        suspendCancellableCoroutine<String> { cont ->
            CoglasWeb.runJsAuto(code) { if (cont.isActive) cont.resume(it) }
        }
    } ?: ""

    /**
     * null — нужная страница открыта; иначе текст ошибки по-русски.
     * Сначала работаем в фоновой вкладке. Если в ней открыть документ не вышло, на 10 минут возвращаемся на видимый сайт
     * (как было раньше) и пробуем ещё раз: дальше все шаги идут уже на нём.
     */
    internal suspend fun ensurePage(app: Context, s: Sess): String? {
        val onBg = CoglasWeb.bgUsable()
        val first = ensurePageOnce(app, s)
        if (first == null || !onBg) return first
        CoglasWeb.bgPause(10 * 60 * 1000L)
        val second = ensurePageOnce(app, s) ?: return null
        return second + " Фоновая вкладка тоже не смогла: " + first.takeLast(120)
    }

    private suspend fun ensurePageOnce(app: Context, s: Sess): String? {
        val where = if (CoglasWeb.bgUsable()) "фон" else "сайт"
        var dbg = ""
        val r = ensurePageRun(app, s) { dbg = it }
        return if (r == null) null else if (dbg.isEmpty()) r else "$r [$where: $dbg]"
    }

    private suspend fun ensurePageRun(app: Context, s: Sess, onDbg: (String) -> Unit): String? {
        var st = "{\"s\":{}}"
        var menuTries = 0
        var waitUntil = 0L
        var injected = false
        var homeTries = 0
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < 60000L) {
            delay(500)
            val now = System.currentTimeMillis()
            if (now < waitUntil) continue
            val raw = js("((window.__cgAutoVer | 0) >= 5 && window.__cgOpenDocTick ? window.__cgOpenDocTick(${q(s.number)},${q(s.kind)},${q(st)}) : 'nohook')")
            if (raw == "nohook") {
                if (injected) return "Скрипт сайта не загрузился. Откройте вкладку «Сайт» и повторите."
                injected = true
                js(CoglasWeb.asset(app, "auto.js"))
                continue
            }
            if (raw.isEmpty() || raw == "null") continue
            val o = try { JSONObject(raw) } catch (e: Exception) { return raw.take(160) }
            o.optJSONObject("st")?.let { st = it.toString() }
            o.optString("dbg").takeIf { it.isNotEmpty() }?.let(onDbg)
            when (o.optString("status")) {
                "otherform" -> {
                    // на сайте открыта другая форма: сами уходим на главную и заходим заново через меню
                    if (homeTries >= 2) return "На сайте остаётся открытой другая форма. Закройте её на сайте (кнопка «Отмена» или «Назад») и повторите."
                    homeTries++
                    CoglasWeb.homeAuto()
                    st = "{\"s\":{}}"
                    menuTries = 0
                    injected = false
                    waitUntil = now + 6000
                }
                "ready" -> return null
                "error" -> return o.optString("msg").ifEmpty { "Не удалось открыть документ на сайте." }
                "need_menu" -> {
                    if (menuTries >= 2) {
                        return "Не удалось открыть ${if (s.kind == "orders") "заказ" else "накладную"} ${s.number} на сайте. Откройте его на сайте вручную и повторите скан."
                    }
                    menuTries++
                    CoglasWeb.openMenuAuto(WorkLists.de(s.kind), WorkLists.ru(s.kind))
                    waitUntil = now + 5000
                }
            }
        }
        return "Сайт не открыл ${if (s.kind == "orders") "заказ" else "накладную"} за 60 секунд. Проверьте связь и повторите."
    }

    private val waiters = HashMap<Int, (JSONObject) -> Unit>()
    private var seq = 0

    fun onSiteResult(json: String) {
        try {
            val o = JSONObject(json)
            waiters.remove(o.optInt("id", -1))?.invoke(o)
        } catch (e: Exception) { }
    }

    /** %ID% в скрипте заменяется номером запроса. Итог приходит из страницы через gtinResult. null — сайт не ответил. */
    private suspend fun askSite(s: Sess, script: String): JSONObject? {
        val id = ++seq
        val out = withTimeoutOrNull(30000L) {
            suspendCancellableCoroutine<JSONObject> { c ->
                waiters[id] = { if (c.isActive) c.resume(it) }
                c.invokeOnCancellation { waiters.remove(id) }
                CoglasWeb.runJsAuto(script.replace("%ID%", id.toString())) { res ->
                    if (res != "ok") {
                        waiters.remove(id)
                        if (c.isActive) c.resume(JSONObject().put("v", if (res == "busy") "busy" else "error").put("msg", if (res == "nohook") "скрипт сайта не загружен" else res))
                    }
                }
            }
        }
        waiters.remove(id)
        return out
    }
}
