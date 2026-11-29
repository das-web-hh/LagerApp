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
 * Приложение: проверяет, что на сайте открыт этот заказ и отмечено не меньше позиций, чем запомнено,
 * на фоне нажимает «Добавить накладную … (поз.)» (скрипт __cgNoteTick в auto.js), читает номер накладной с формы
 * (его не меняет), вписывает «Накладная» (Ext. Nummer), «Номер грузовика» (LKW-Kennzeichen), «Дата приёма» (Anlieferdatum),
 * перечитывает значения и нажимает «Добавить накладную». Успех — сайт сам открыл страницу созданной накладной.
 * Кнопку «Провести» (Buchen) этот код не нажимает никогда.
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

    fun create(ctx: Context, s: OrderScan.Sess, waybill: String, truck: String, date: String) {
        if (s.noteRunning || s.kind != "orders") return
        s.noteError = ""
        s.noteDone = ""
        if (s.items.isEmpty()) { s.noteError = "Нет отсканированных товаров."; return }
        if (s.working || s.queue.isNotEmpty() || s.cands.isNotEmpty()) {
            s.noteError = "Сначала дождитесь конца поиска товара или выберите товар в списке."
            return
        }
        val app = ctx.applicationContext
        s.noteRunning = true
        s.noteBusy = "Открываю форму накладной…"
        scope.launch {
            try {
                run(app, s, waybill.trim(), truck.trim(), date.trim())
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                s.noteError = "Ошибка создания накладной: " + (e.message ?: "неизвестно")
            } finally {
                s.noteRunning = false
                s.noteBusy = ""
            }
        }
    }

    private suspend fun abort() {
        try { OrderScan.js("window.__cgNoteAbort ? window.__cgNoteAbort() : 'none'") } catch (e: Exception) { }
    }

    private fun phaseText(p: String) = when (p) {
        "fill" -> "Заполняю данные…"
        "submit" -> "Создаю накладную…"
        "select" -> "Отмечаю товары…"
        else -> "Открываю форму накладной…"
    }

    private suspend fun run(app: Context, s: OrderScan.Sess, waybill: String, truck: String, date: String) {
        s.warn = ""
        // нужный заказ должен быть открыт на сайте
        val err = OrderScan.ensurePage(app, s)
        if (err != null) { s.noteError = err; return }
        val its = JSONArray()
        s.items.toList().forEach { its.put(JSONObject().put("article", it.article).put("name", it.name)) }
        val snapshot = s.items.toList()
        val payload = JSONObject().put("order", s.number).put("count", s.items.size).put("items", its)
            .put("waybill", waybill).put("truck", truck).put("date", date).toString()
        var st = "{\"s\":{}}"
        val t0 = System.currentTimeMillis()
        var lastProgress = t0
        var injected = false
        var submitted = false
        var created = false
        var lastPhase = ""
        val warns = LinkedHashSet<String>()
        suspend fun fail(msg: String) {
            if (!submitted) abort()
            s.noteError = when {
                created -> "Накладная создана, но товары не отмечены автоматически: $msg Откройте её на вкладке «Сайт» и продолжите вручную."
                submitted -> "$msg Накладная могла создаться: проверьте список накладных этого заказа на сайте, прежде чем повторять."
                else -> msg
            }
        }
        while (true) {
            delay(600)
            val now = System.currentTimeMillis()
            if (now - t0 > 240000L) { fail("Создание накладной заняло больше четырёх минут."); return }
            val raw = OrderScan.js("(window.__cgNoteTick ? window.__cgNoteTick(" + q(payload) + "," + q(st) + ") : 'nohook')")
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
            submitted = o.optBoolean("submitted", submitted)
            if (!created && o.optBoolean("created")) {
                // накладная создана: запоминаем связку сразу, дальше идёт отметка товаров
                created = true
                NoteLinks.save(app, o.optString("number"), s.number, snapshot)
                s.items.clear()
                s.extra.clear()
                s.banner = ""
            }
            val phase = o.optString("phase")
            if (phase != lastPhase) { lastPhase = phase; lastProgress = now }
            if (phase.isNotEmpty()) s.noteBusy = phaseText(phase)
            val wa = o.optJSONArray("warn")
            if (wa != null) {
                for (i in 0 until wa.length()) { val w = wa.optString(i); if (w.isNotBlank()) warns.add(w) }
                s.warn = warns.joinToString("\n")
            }
            when (o.optString("status")) {
                "acted" -> lastProgress = now
                "error" -> { fail(o.optString("msg").ifEmpty { "Не удалось создать накладную." }); return }
                "done" -> {
                    val number = o.optString("number")
                    if (!created) NoteLinks.save(app, number, s.number, snapshot)
                    s.noteDone = "Накладная $number создана, товары отмечены, на сайте открыто окно оприходования. Продолжайте на вкладке «Сайт»."
                    s.items.clear()
                    s.extra.clear()
                    s.banner = ""
                    try { OrderRecv.armAfterNote(app) } catch (e: Exception) { }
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

/** Мини-окно «Новая накладная»: Накладная, Номер грузовика, Дата приёма. «Далее» запускает создание на сайте. */
@Composable
fun NoteDialog(s: OrderScan.Sess, onClose: () -> Unit) {
    val ctx = LocalContext.current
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
        onClose()
        OrderNote.create(ctx, s, wb.trim(), tr.trim(), date.trim())
    }
    AlertDialog(
        onDismissRequest = { keep(); onClose() },
        title = { Text("Новая накладная") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Заказ ${s.number} · товаров: ${s.items.size}",
                    fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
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
                    "Номер накладной (EB…-NN) сайт подставит сам, приложение его не меняет. Кнопку «Провести» приложение не нажимает.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { if (missing.isEmpty()) go() else confirm = true },
                enabled = dateOk && s.items.isNotEmpty(),
                modifier = Modifier.height(52.dp)
            ) { Text("Далее", fontSize = 16.sp) }
        },
        dismissButton = {
            TextButton(onClick = { keep(); onClose() }, modifier = Modifier.height(52.dp)) { Text("Закрыть", fontSize = 16.sp) }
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
