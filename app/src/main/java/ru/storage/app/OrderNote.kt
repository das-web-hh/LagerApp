package ru.storage.app

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/*
 * «Автоматика заказов», этап 2: создание накладной из открытого заказа (окно «Заказы»).
 * Порядок: кнопка «Оприходование / Приход товара» → приложение проверяет, что отмечены запомненные товары, на фоне нажимает
 * «Добавить накладную … (поз.)» (скрипт __cgNoteTick в auto.js), ждёт открытия формы и читает номер (EB…-NN, не меняет),
 * ТОЛЬКО ПОТОМ показывает мини-окно; «Далее» вписывает «Накладная» (Ext. Nummer), «Номер грузовика» (LKW-Kennzeichen),
 * «Дата приёма» (Anlieferdatum), перечитывает значения и нажимает «Добавить накладную». Успех — сайт сам открыл накладную.
 * Закрытие мини-окна = «Отмена» на форме сайта. В окне «Накладные» кнопка отмечает запомненные товары и нажимает
 * «Ручное оприходование (поз.)». Кнопку «Провести» (Buchen) этот код не нажимает никогда.
 */

/** Связка «номер накладной ↔ запомненные товары» для этапа 3. Хранится в SharedPreferences (JSON), переживает закрытие окна. */
object NoteLinks {
    class Rec(val code: String, val article: String, val name: String, val gtin: String, val count: Int, val manual: Boolean)
    class Link(val number: String, val order: String, val createdAt: Long, val items: List<Rec>)

    private const val KEY = "links"
    private const val MAX = 200

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("order_notes", Context.MODE_PRIVATE)

    private fun key(n: String) = n.filter { !it.isWhitespace() }.lowercase()

    @Synchronized
    fun all(ctx: Context): List<Link> {
        val out = ArrayList<Link>()
        try {
            val a = JSONArray(prefs(ctx).getString(KEY, "[]") ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                val its = ArrayList<Rec>()
                val ia = o.optJSONArray("items")
                if (ia != null) for (k in 0 until ia.length()) {
                    val r = ia.optJSONObject(k) ?: continue
                    its.add(
                        Rec(
                            r.optString("code"), r.optString("art"), r.optString("name"), r.optString("gtin"),
                            r.optInt("cnt", 1), r.optString("src") == "manual"
                        )
                    )
                }
                out.add(Link(o.optString("num"), o.optString("order"), o.optLong("at"), its))
            }
        } catch (e: Exception) {
        }
        return out
    }

    /** Забыть прежние товары накладной («Новый подсчёт»). */
    @Synchronized
    fun remove(ctx: Context, number: String) {
        val p = prefs(ctx)
        try {
            val a = JSONArray(p.getString(KEY, "[]") ?: "[]")
            val out = JSONArray()
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { if (key(it.optString("num")) != key(number)) out.put(it) }
            if (out.length() != a.length()) p.edit().putString(KEY, out.toString()).apply()
        } catch (e: Exception) {
        }
    }

    /** Связка по номеру накладной (например «EB2614423-05») или null. */
    fun get(ctx: Context, number: String): Link? = all(ctx).lastOrNull { key(it.number) == key(number) }

    @Synchronized
    fun save(ctx: Context, number: String, order: String, items: List<OrderScan.Item>) {
        try {
            val list = all(ctx).filter { key(it.number) != key(number) }.toMutableList()
            list.add(
                Link(
                    number, order, System.currentTimeMillis(),
                    items.map { Rec(it.code, it.article, it.name, it.gtin, it.count, it.manual) }
                )
            )
            val keep = if (list.size > MAX) list.takeLast(MAX) else list
            val a = JSONArray()
            keep.forEach { l ->
                val ia = JSONArray()
                l.items.forEach { r ->
                    ia.put(
                        JSONObject().put("code", r.code).put("art", r.article).put("name", r.name).put("gtin", r.gtin)
                            .put("cnt", r.count).put("src", if (r.manual) "manual" else "scan")
                    )
                }
                a.put(JSONObject().put("num", l.number).put("order", l.order).put("at", l.createdAt).put("items", ia))
            }
            prefs(ctx).edit().putString(KEY, a.toString()).apply()
        } catch (e: Exception) {
        }
    }
}

object OrderNote {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private fun q(s: String) = JSONObject.quote(s)

    /**
     * Кнопка «Оприходование / Приход товара» в окнах «Заказы» и «Накладные».
     *  — на сайте уже открыто «Оприходование», «Приход товара» или форма позиции: просто открывается окно приложения;
     *  — открыт заказ: нажимается «Добавить накладную … (поз.)», после открытия формы читается номер и показывается мини-окно;
     *  — открыта накладная: отмечаются запомненные товары и нажимается «Ручное оприходование (поз.)».
     */
    fun press(ctx: Context, s: OrderScan.Sess) {
        if (s.noteRunning) return
        s.noteError = ""
        s.noteDone = ""
        s.noteAsk = false
        s.noteGo = false
        s.noteCancel = false
        if (s.working || s.queue.isNotEmpty() || s.cands.isNotEmpty()) {
            s.noteError = "Сначала дождитесь конца поиска товара или выберите товар в списке."
            return
        }
        val app = ctx.applicationContext
        s.noteRunning = true
        s.noteBusy = "Смотрю, что открыто на сайте…"
        scope.launch {
            try {
                val k = OrderRecv.siteKind(app)
                if (k == "collect" || k == "receipt" || k == "position") {
                    OrderRecv.openDialog(app)
                } else if (s.kind == "orders") {
                    if (s.items.isEmpty()) {
                        s.noteError = "Нет отсканированных товаров. Отсканируйте товар в заказе, потом нажмите кнопку."
                    } else {
                        s.noteBusy = "Открываю форму накладной…"
                        driveForm(app, s)
                    }
                } else {
                    s.noteBusy = "Отмечаю товары…"
                    driveManual(app, s)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                s.noteError = "Ошибка автоматики: " + (e.message ?: "неизвестно")
            } finally {
                s.noteRunning = false
                s.noteBusy = ""
                s.noteAsk = false
            }
        }
    }

    /**
     * Кнопка «Далее» в окне «Накладные»: на фоне нажимается «Ручное оприходование (поз.)» (Manuelle Vereinnahmung (Pos) offener Menge)
     * с теми позициями, что уже отмечены на сайте. Никакого поиска и сверки артикулов. Следующее окно открывается и на сайте, и в приложении.
     * Если на сайте уже открыто окно оприходования / приход товара / форма позиции — просто открывается окно приложения.
     */
    fun next(ctx: Context, s: OrderScan.Sess) {
        if (s.noteRunning) return
        s.noteError = ""
        s.noteDone = ""
        s.noteAsk = false
        s.noteGo = false
        s.noteCancel = false
        s.warn = ""
        s.error = ""
        val app = ctx.applicationContext
        s.noteRunning = true
        s.noteBusy = "Открываю следующее окно…"
        scope.launch {
            try {
                val k = OrderRecv.siteKind(app)
                if (k == "collect" || k == "receipt" || k == "position") {
                    OrderRecv.openDialog(app)
                } else {
                    val recs = s.items.toList().filter { it.article.isNotBlank() }
                        .map { NoteLinks.Rec(it.code, it.article, it.name, it.gtin, it.count, it.manual) }
                    drive(app, s, true, recs, emptyList(), null, direct = true)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                s.noteError = "Ошибка автоматики: " + (e.message ?: "неизвестно")
            } finally {
                s.noteRunning = false
                s.noteBusy = ""
                s.noteAsk = false
            }
        }
    }

    private suspend fun abort() {
        try { OrderScan.js("window.__cgNoteAbort ? window.__cgNoteAbort() : 'none'") } catch (e: Exception) { }
    }

    private fun phaseText(p: String) = when (p) {
        "hold" -> "Читаю номер накладной…"
        "fill" -> "Заполняю данные…"
        "submit" -> "Создаю накладную…"
        "select" -> "Отмечаю товары…"
        else -> "Открываю форму накладной…"
    }

    private fun payload(s: OrderScan.Sess, manual: Boolean, recs: List<NoteLinks.Rec>, go: Boolean, direct: Boolean = false): String {
        val its = JSONArray()
        recs.forEach { its.put(JSONObject().put("article", it.article).put("name", it.name)) }
        return JSONObject().put("order", s.number).put("number", s.number).put("mode", if (direct) "next" else if (manual) "manual" else "form")
            .put("count", recs.size).put("items", its).put("go", go)
            .put("waybill", s.noteWb.trim()).put("truck", s.noteTruck.trim()).put("date", s.noteDate.trim()).toString()
    }

    private suspend fun driveForm(app: Context, s: OrderScan.Sess) {
        val snapshot = s.items.toList()
        val recs = snapshot.map { NoteLinks.Rec(it.code, it.article, it.name, it.gtin, it.count, it.manual) }
        drive(app, s, false, recs, snapshot, null)
    }

    private suspend fun driveManual(app: Context, s: OrderScan.Sess) {
        // приоритет у сеанса окна (что отсканировано), потом связка накладной
        var recs = s.items.toList().map { NoteLinks.Rec(it.code, it.article, it.name, it.gtin, it.count, it.manual) }
        var fromSession = true
        if (recs.isEmpty()) {
            val link = NoteLinks.get(app, s.number)
            if (link != null && link.items.isNotEmpty()) { recs = link.items; fromSession = false }
        }
        drive(app, s, true, recs, emptyList(), if (fromSession && recs.isNotEmpty()) recs else null)
    }

    /** Общий цикл: страница нужного документа должна быть открыта на сайте; дальше команды скрипта auto.js (__cgNoteTick). */
    private suspend fun drive(
        app: Context, s: OrderScan.Sess, manual: Boolean, recs: List<NoteLinks.Rec>,
        snapshot: List<OrderScan.Item>, sessionRecs: List<NoteLinks.Rec>?, direct: Boolean = false
    ) {
        s.warn = ""
        val err = OrderScan.ensurePage(app, s)
        if (err != null) { s.noteError = err; return }
        if (manual && !direct && recs.isEmpty()) s.warn = "Запомненных товаров нет: беру то, что вы уже отметили на сайте."
        var st = "{\"s\":{}}"
        var t0 = System.currentTimeMillis()
        var lastProgress = t0
        var injected = false
        var submitted = false
        var created = false
        var createdNumber = ""
        var lastPhase = ""
        var go = false
        val warns = LinkedHashSet<String>()
        if (s.warn.isNotEmpty()) warns.add(s.warn)
        var lastDbg = ""
        suspend fun fail(msg0: String) {
            val msg = if (lastDbg.isEmpty()) msg0 else "$msg0 [страница: $lastDbg]"
            if (!submitted) abort()
            // накладная уже создана, а до окна подсчёта не дошли
            if (created) Waiting.notOpened(app, createdNumber)
            s.noteError = when {
                created -> "Накладная создана, но товары не отмечены автоматически: $msg Откройте её на вкладке «Сайт» и продолжите вручную."
                submitted -> "$msg Накладная могла создаться: проверьте список накладных этого заказа на сайте, прежде чем повторять."
                else -> msg
            }
        }
        while (true) {
            delay(600)
            val now = System.currentTimeMillis()
            if (now - t0 > 240000L) { fail("Работа заняла больше четырёх минут."); return }
            val raw = OrderScan.js("((window.__cgAutoVer | 0) >= 5 && window.__cgNoteTick ? window.__cgNoteTick(" + q(payload(s, manual, recs, go, direct)) + "," + q(st) + ") : 'nohook')")
            if (raw == "nohook") {
                if (injected) { fail("Скрипт сайта не загрузился. Откройте вкладку «Сайт» и повторите."); return }
                injected = true
                OrderScan.js(CoglasWeb.asset(app, "auto.js"))
                continue
            }
            if (raw.isEmpty() || raw == "null") {
                if (now - lastProgress > 40000L) { fail("Сайт не отвечает. Проверьте связь."); return }
                continue
            }
            val o = try { JSONObject(raw) } catch (e: Exception) { fail(raw.take(160)); return }
            o.optJSONObject("st")?.let { st = it.toString() }
            o.optString("dbg").takeIf { it.isNotEmpty() }?.let { lastDbg = it }
            submitted = o.optBoolean("submitted", submitted)
            if (!created && o.optBoolean("created")) {
                // накладная создана: запоминаем связку сразу, дальше идёт отметка товаров
                created = true
                createdNumber = o.optString("number")
                NoteLinks.save(app, createdNumber, s.number, snapshot)
                s.items.clear()
                s.extra.clear()
                s.banner = ""
            }
            val phase = o.optString("phase")
            if (phase != lastPhase) { lastPhase = phase; lastProgress = now }
            if (phase.isNotEmpty() && phase != "hold") s.noteBusy = phaseText(phase)
            val wa = o.optJSONArray("warn")
            if (wa != null) {
                for (i in 0 until wa.length()) { val w = wa.optString(i); if (w.isNotBlank()) warns.add(w) }
                s.warn = warns.joinToString("\n")
            }
            when (o.optString("status")) {
                "acted" -> lastProgress = now
                "error" -> { fail(o.optString("msg").ifEmpty { "Не удалось выполнить." }); return }
                "form" -> {
                    // форма открыта на сайте, номер прочитан: показываем мини-окно и ждём пользователя
                    s.noteNumber = o.optString("number")
                    s.noteBusy = ""
                    s.noteAsk = true
                    val tw = System.currentTimeMillis()
                    while (!s.noteGo && !s.noteCancel && System.currentTimeMillis() - tw < 20L * 60L * 1000L) delay(300)
                    s.noteAsk = false
                    if (!s.noteGo) {
                        abort()
                        s.noteError = "Накладная не создана: мини-окно закрыто, форма на сайте закрыта кнопкой «Отмена»."
                        return
                    }
                    go = true
                    s.noteBusy = "Заполняю данные…"
                    t0 = System.currentTimeMillis()
                    lastProgress = t0
                    continue
                }
                "done" -> {
                    val number = o.optString("number")
                    if (!manual) {
                        if (!created) NoteLinks.save(app, number, s.number, snapshot)
                        s.noteDone = "Накладная $number создана, товары отмечены, на сайте открыто окно оприходования."
                        s.items.clear()
                        s.extra.clear()
                        s.banner = ""
                        Waiting.track(app, number, recs)
                        try { OrderRecv.armAfterNote(app, null, number) } catch (e: Exception) { }
                    } else {
                        s.noteDone = if (direct) "Открыто окно оприходования." else "Товары отмечены, на сайте открыто окно оприходования."
                        Waiting.track(app, s.number, recs)
                        try { OrderRecv.armAfterNote(app, sessionRecs, s.number) } catch (e: Exception) { }
                    }
                    return
                }
            }
            if (now - lastProgress > 40000L) {
                fail("Нет движения 40 секунд (этап «${phaseText(phase).trimEnd('…')}»).")
                return
            }
        }
    }
}

/**
 * Мини-окно «Новая накладная»: Накладная, Номер грузовика, Дата приёма. Показывается ПОСЛЕ того, как приложение нажало
 * «Добавить накладную … (поз.)» на сайте, форма открылась и номер (EB…-NN) прочитан. «Далее» вписывает значения в форму сайта;
 * «Закрыть» закрывает форму на сайте кнопкой «Отмена», накладная не создаётся.
 */
@Composable
fun NoteDialog(s: OrderScan.Sess) {
    var wb by remember { mutableStateOf(s.noteWb) }
    var tr by remember { mutableStateOf(s.noteTruck) }
    var date by remember { mutableStateOf(s.noteDate.ifBlank { ReceiveStore.today() }) }
    var datePick by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val keep: () -> Unit = { s.noteWb = wb; s.noteTruck = tr; s.noteDate = date }
    val dateOk = Regex("""^\d{2}\.\d{2}\.\d{4}$""").matches(date.trim())
    val missing = buildList {
        if (wb.isBlank()) add("номер накладной")
        if (tr.isBlank()) add("номер грузовика")
    }
    val go: () -> Unit = {
        keep()
        s.noteGo = true
        s.noteAsk = false
    }
    val close: () -> Unit = {
        keep()
        s.noteCancel = true
        s.noteAsk = false
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Новая накладная") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Заказ ${s.number} · товаров: ${s.items.size}",
                    fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "Номер накладной: ${s.noteNumber.ifEmpty { "—" }}",
                    fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium
                )
                OutlinedTextField(
                    value = wb, onValueChange = { wb = it }, singleLine = true,
                    label = { Text("Накладная") }, modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = tr, onValueChange = { tr = it }, singleLine = true,
                    label = { Text("Номер грузовика") }, modifier = Modifier.fillMaxWidth()
                )
                Text("Дата приёма", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = { datePick = true }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                    Text(date.ifBlank { "Выбрать дату" }, fontSize = 17.sp)
                }
                Text(
                    "Номер накладной (EB…-NN) сайт подставил сам, приложение его не меняет. Кнопку «Провести» приложение само не нажимает.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { if (missing.isEmpty()) go() else confirm = true },
                enabled = dateOk,
                modifier = Modifier.height(52.dp)
            ) { Text("Далее", fontSize = 16.sp) }
        },
        dismissButton = {
            TextButton(onClick = close, modifier = Modifier.height(52.dp)) { Text("Закрыть", fontSize = 16.sp) }
        }
    )
    if (datePick) {
        ExpiryPickerDialog(
            initial = date,
            onPick = { date = it; datePick = false },
            onDismiss = { datePick = false }
        )
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Не всё заполнено") },
            text = { Text("Не заполнено: ${missing.joinToString(", ")}. Создать накладную всё равно?") },
            confirmButton = {
                Button(onClick = { confirm = false; go() }, modifier = Modifier.height(52.dp)) { Text("Создать", fontSize = 16.sp) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }, modifier = Modifier.height(52.dp)) { Text("Назад", fontSize = 16.sp) }
            }
        )
    }
}
