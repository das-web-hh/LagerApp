package ru.storage.app

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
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
 * «Автоматика заказов», этапы 4 и 5.
 * Этап 4: окно «Оприходование» (GoodsInCollection). Для каждой палеты в приложении: срок годности (календарь приложения),
 * количество, «Разделить», штрихкод палеты (значок сканера сайта + сканер приложения), тип EURO, высота 1,4 м.
 * «Далее» заблокирована, пока не заполнено количество, срок годности (если поле есть) и штрихкод. Потом нажимается «Обработать».
 * Этап 5: сводка «Приход товара» (GoodsInReceipt) и окно «Изменить» (GoodsInReceiptPosition).
 * Кнопку «Провести» (Buchen / Register) приложение само не нажимает НИКОГДА: ни в цепочке, ни после «Далее», ни по таймеру.
 * Единственное место — book(): только по тапу пользователя на кнопке «Провести» в сводке «Приход товара» и после подтверждения.
 * Один тап = одно нажатие на сайте, повторно не нажимается. Учёт после успешного «Провести» ведёт BuchenLog через hook.js
 * (нажатие и зелёное уведомление сайта), здесь он не вызывается, поэтому запись одна, без дублей.
 * Все команды сайту идут через window.__cgRecv (assets/coglas/recv.js).
 */
private fun JSONObject.str(k: String): String = if (isNull(k)) "" else optString(k)

object OrderRecv {
    class Row(val idx: Int, val pos: String, val article: String, val name: String) {
        var qty by mutableStateOf("")        // что сейчас на сайте
        var qtyIn by mutableStateOf("")      // что набрал человек (уходит на сайт при «Разделить» / «Далее»)
        var hasMhd by mutableStateOf(false)
        var mhd by mutableStateOf("")
        var unit by mutableStateOf("")
        var type by mutableStateOf("")
        var typeManual by mutableStateOf(false) // тип выбран человеком вручную: автоматика его не меняет
        var height by mutableStateOf("")
        var barcode by mutableStateOf("")
        var canScan by mutableStateOf(true)
        var canSplit by mutableStateOf(true)
        var canUnsplit by mutableStateOf(false)
    }

    class RItem(val idx: Int, val article: String, val name: String, val qty: String, val mhd: String, val barcode: String, val type: String)

    class Edit(val item: RItem) {
        var hasMhd by mutableStateOf(false)
        var mhd by mutableStateOf("")
        var qty by mutableStateOf("")
        var barcode by mutableStateOf("")
        var height by mutableStateOf("")
        var euro by mutableStateOf(false)
        var typeText by mutableStateOf("")
        var origMhd = ""
        var origQty = ""
        var origBarcode = ""
        var origHeight = ""
    }

    var open by mutableStateOf(false)
    var phase by mutableStateOf("idle")          // idle | collect | receipt | edit
    var busy by mutableStateOf("")
    var error by mutableStateOf("")
    var warn by mutableStateOf("")
    var info by mutableStateOf("")
    val rows = mutableStateListOf<Row>()
    val items = mutableStateListOf<RItem>()
    var edit by mutableStateOf<Edit?>(null)
    var docNumber by mutableStateOf("")
    var scanReq by mutableIntStateOf(0)          // запрос сканера приложения для окна «Изменить»
    // «Провести» (только по тапу пользователя в приложении)
    var bookMsg by mutableStateOf("")
    var bookOk by mutableStateOf(false)
    var bookedDoc by mutableStateOf("")          // документ, по которому «Провести» уже нажато: повторно не нажимаем
    private var pendingRecs: List<NoteLinks.Rec>? = null
    private var pendingNote = ""                 // накладная, для которой ждём открытия окна подсчёта

    private var docKey = ""
    private val openByArt = HashMap<String, Int>()
    private var pendingRow = -1
    private var pendingAt = 0L
    private var pendingMhd = ""
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var working = false

    private fun q(s: String) = JSONObject.quote(s)
    private fun norm(s: String) = s.lowercase().filter { !it.isWhitespace() }

    // ---------------------------------------------------------------- связь со скриптом сайта

    private suspend fun call(app: Context, cmd: String, args: JSONObject = JSONObject()): JSONObject? {
        val script = "(window.__cgRecvVer === 4 && window.__cgRecv ? window.__cgRecv(" + q(cmd) + "," + q(args.toString()) + ") : 'nohook')"
        var raw = OrderScan.js(script)
        if (raw == "nohook") {
            OrderScan.js(CoglasWeb.asset(app, "recv.js"))
            raw = OrderScan.js(script)
        }
        if (raw.isEmpty() || raw == "null" || raw == "nohook") return null
        var o = try { JSONObject(raw) } catch (e: Exception) { null }
        if (o != null && o.str("msg").startsWith("неизвестная команда")) {
            // на странице осталась старая версия скрипта: ставим новую и повторяем
            OrderScan.js("delete window.__cgRecv")
            OrderScan.js(CoglasWeb.asset(app, "recv.js"))
            raw = OrderScan.js(script)
            o = try { JSONObject(raw) } catch (e: Exception) { null }
        }
        return o
    }

    /** Что сейчас открыто на сайте: collect | receipt | position | other (пусто — сайт не ответил). */
    internal suspend fun siteKind(app: Context): String = call(app, "kind")?.str("kind").orEmpty()

    private suspend fun waitKind(app: Context, want: Set<String>, ms: Long): String {
        val t0 = System.currentTimeMillis()
        var k = ""
        while (System.currentTimeMillis() - t0 < ms) {
            k = call(app, "kind")?.str("kind").orEmpty()
            if (k in want) return k
            delay(600)
        }
        return k
    }

    private suspend fun alerts(app: Context): String = call(app, "alerts")?.str("text").orEmpty()

    private fun guard(block: suspend () -> Unit) {
        if (working) return
        working = true
        error = ""
        scope.launch {
            try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Ошибка автоматики: " + (e.message ?: "неизвестно")
            } finally {
                working = false
                busy = ""
            }
        }
    }

    // ---------------------------------------------------------------- открытие / закрытие

    fun openDialog(ctx: Context) {
        pendingRecs = null
        pendingNote = ""
        open = true
        refresh(ctx)
    }

    /**
     * После создания накладной или кнопки в окне «Накладные»: окно оприходования открывается само.
     * recs — товары сеанса окна (у них приоритет над связкой накладной при расчёте количества).
     */
    fun armAfterNote(ctx: Context, recs: List<NoteLinks.Rec>? = null, note: String = "") {
        pendingRecs = recs
        pendingNote = note
        open = true
        refresh(ctx, waitMs = 25000L)
    }

    fun close() {
        open = false
        typePick = null
        scope.launch { try { OrderScan.js("window.__cgRecvActive=false") } catch (e: Exception) { } }
    }

    fun refresh(ctx: Context, waitMs: Long = 0L) {
        val app = ctx.applicationContext
        guard {
            info = ""
            busy = "Читаю окно сайта…"
            var k = if (waitMs > 0) waitKind(app, setOf("collect", "receipt", "position"), waitMs) else call(app, "kind")?.str("kind").orEmpty()
            if (k.isEmpty() && waitMs == 0L) k = waitKind(app, setOf("collect", "receipt", "position"), 3000L)
            when (k) {
                "collect" -> {
                    OrderScan.js("window.__cgRecvActive=true")
                    loadCollect(app)
                }
                "receipt" -> loadReceipt(app)
                "position" -> loadEdit(app, null)
                else -> {
                    if (waitMs > 0 && pendingNote.isNotEmpty()) Waiting.notOpened(app, pendingNote)
                    phase = "idle"
                    error = "На сайте не открыто окно «Оприходование» или «Приход товара». Откройте его на вкладке «Сайт» и нажмите «Обновить»."
                }
            }
        }
    }

    // ---------------------------------------------------------------- этап 4: окно «Оприходование»

    private suspend fun readCollect(app: Context): JSONObject? {
        val codes = JSONArray()
        rows.forEach { if (it.barcode.isNotBlank()) codes.put(it.barcode) }
        return call(app, "read", JSONObject().put("codes", codes))
    }

    private fun applyRead(r: JSONObject) {
        val arr = r.optJSONArray("rows") ?: JSONArray()
        val old = rows.toList()
        val fresh = ArrayList<Row>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val prev = old.getOrNull(i)?.takeIf { it.article == o.str("article") }
            val row = Row(i, o.str("pos"), o.str("article"), o.str("name"))
            row.qty = o.str("qty").ifEmpty { o.str("qtyShown") }
            row.qtyIn = if (prev != null && prev.qtyIn != prev.qty) prev.qtyIn else row.qty
            row.hasMhd = o.optBoolean("hasMhd")
            row.mhd = o.str("mhd")
            row.unit = o.str("unit")
            row.type = o.str("type")
            row.typeManual = prev?.typeManual == true
            row.height = o.str("height")
            row.barcode = o.str("code")
            row.canScan = o.optBoolean("canScan", true)
            row.canSplit = o.optBoolean("canSplit", true)
            row.canUnsplit = o.optBoolean("canUnsplit", false)
            fresh.add(row)
        }
        rows.clear()
        rows.addAll(fresh)
    }

    private suspend fun loadCollect(app: Context) {
        phase = "collect"
        var r = readCollect(app)
        if (r == null) { error = "Сайт не ответил. Проверьте связь и нажмите «Обновить»."; return }
        if (r.str("kind") != "collect") { error = "Окно оприходования закрылось. Нажмите «Обновить»."; return }
        val num = r.str("number")
        val firstTime = num.isEmpty() || num != docKey || rows.isEmpty()
        applyRead(r)
        docNumber = num
        if (firstTime) {
            docKey = num
            openByArt.clear()
            rows.forEach { openByArt[it.article] = (openByArt[it.article] ?: 0) + (it.qty.toIntOrNull() ?: 0) }
            warn = ""
            prefillQty(app, num)
        }
        prepareAll(app)
        r = readCollect(app)
        if (r != null && r.str("kind") == "collect") {
            applyRead(r)
            checkWaiting(app)
        }
    }

    /** «Ожидание»: сверяем отмеченные товары накладной с тем, что сейчас стоит в окне подсчёта. */
    private fun checkWaiting(app: Context) {
        val list = rows.map { WaitRow(it.article, it.name, it.qty.toIntOrNull(), it.mhd) }
        Waiting.check(app, docNumber, list, canAdd = true, recs = pendingRecs)
    }

    /** Количество: товар отсканирован больше одного раза — число сканов, иначе как предлагает сайт. */
    private suspend fun prefillQty(app: Context, num: String) {
        val link = if (num.isNotEmpty()) NoteLinks.get(app, num) else null
        val recs: List<NoteLinks.Rec>? = pendingRecs?.takeIf { it.isNotEmpty() } ?: link?.items
        if (recs == null) {
            info = "Связку накладной с отсканированными товарами не нашёл: количества как на сайте."
            return
        }
        val seen = HashSet<String>()
        val notes = ArrayList<String>()
        for (r in rows.toList()) {
            if (!seen.add(r.article)) continue
            val rec = recs.firstOrNull { norm(it.article) == norm(r.article) } ?: continue
            if (rec.count <= 1) continue
            val openQty = openByArt[r.article] ?: 0
            if (rec.count != (r.qty.toIntOrNull() ?: 0)) {
                busy = "Ставлю количество «${r.name.take(30)}»…"
                if (!setQtyVerified(app, r, rec.count)) continue
            }
            if (openQty > 0 && rec.count > openQty) notes.add("«${r.name.take(40)}»: отсканировано ${rec.count}, а открытое количество на сайте $openQty. Поставлено ${rec.count}, проверьте.")
        }
        if (notes.isNotEmpty()) warn = notes.joinToString("\n")
    }

    /** Грузовая единица (только если не выбрана), тип EURO, высота 1,4 м. Повторный вызов безопасен: уже верное не трогается. */
    private suspend fun prepareAll(app: Context) {
        val notes = ArrayList<String>()
        for (row in rows.toList()) {
            busy = "Готовлю палеты (${row.idx + 1}/${rows.size})…"
            val a = JSONObject().put("i", row.idx).put("article", row.article).put("manualType", row.typeManual)
            val p = call(app, "prep", a)
            if (p == null) { notes.add("Сайт не ответил при подготовке строки ${row.idx + 1}."); continue }
            if (!p.optBoolean("ok")) { val m = p.str("msg"); if (m.isNotEmpty()) notes.add(m) }
            delay(350)
            var h = call(app, "height", JSONObject().put("i", row.idx).put("article", row.article).put("stage", 0))
            if (h != null && !h.optBoolean("ok")) { notes.add(h.str("msg")); continue }
            if (h != null && h.optInt("next", 0) == 1) {
                var tries = 0
                while (tries < 8) {
                    delay(500)
                    h = call(app, "height", JSONObject().put("i", row.idx).put("article", row.article).put("stage", 1))
                    if (h == null || !h.optBoolean("ok") || h.optBoolean("done")) break
                    tries++
                }
                if (h == null || !h.optBoolean("ok") || !h.optBoolean("done")) notes.add("Не удалось выставить высоту 1,4 м в строке ${row.idx + 1}: ${h?.str("msg").orEmpty()}")
                delay(700)
            }
        }
        val r = readCollect(app)
        if (r != null && r.str("kind") == "collect") {
            applyRead(r)
            rows.forEach { if (it.height.isNotEmpty() && it.height != "1,4") notes.add("Палета ${it.idx + 1}: высота на сайте ${it.height} м, нужно 1,4.") }
            rows.forEach {
                if (isNoType(it.type)) notes.add("Палета ${it.idx + 1}: тип не выбран. Нажмите «Тип палеты» и выберите.")
                else if (!it.typeManual && !it.type.lowercase().contains("euro") && !it.type.lowercase().contains("евро")) notes.add("Палета ${it.idx + 1}: тип «${it.type}», нужен EURO.")
            }
        }
        if (notes.isNotEmpty()) {
            val extra = notes.filter { it.isNotBlank() }.distinct().joinToString("\n")
            warn = if (warn.isEmpty()) extra else warn + "\n" + extra
        }
    }

    private suspend fun siteQty(app: Context, idx: Int): Int? {
        val r = call(app, "read", JSONObject().put("codes", JSONArray())) ?: return null
        val arr = r.optJSONArray("rows") ?: return null
        val o = arr.optJSONObject(idx) ?: return null
        return o.str("qty").ifEmpty { o.str("qtyShown") }.replace(Regex("[^0-9\\-]"), "").toIntOrNull()
    }

    private suspend fun setQtyVerified(app: Context, row: Row, v: Int): Boolean {
        val a = JSONObject().put("i", row.idx).put("article", row.article).put("value", v)
        val s = call(app, "setQty", a)
        if (s == null || !s.optBoolean("ok")) { error = s?.str("msg").orEmpty().ifEmpty { "Сайт не ответил при вводе количества." }; return false }
        delay(900)
        if (siteQty(app, row.idx) == v) return true
        val f = call(app, "fixQty", a)
        if (f == null || !f.optBoolean("ok")) { error = f?.str("msg").orEmpty().ifEmpty { "Не удалось выставить количество $v." }; return false }
        delay(300L + 100L * f.optInt("clicks", 1) + 500L)
        if (siteQty(app, row.idx) == v) return true
        error = "Сайт не принял количество $v в строке ${row.idx + 1}. Проверьте на вкладке «Сайт»."
        return false
    }

    private suspend fun flushQty(app: Context): Boolean {
        for (r in rows.toList()) {
            val v = r.qtyIn.trim().toIntOrNull()
            if (v == null || v < 1) continue
            if (v != (r.qty.toIntOrNull() ?: -1)) {
                busy = "Записываю количество (${r.idx + 1}/${rows.size})…"
                if (!setQtyVerified(app, r, v)) return false
                Waiting.manual(app, docNumber, r.article)
            }
        }
        val rr = readCollect(app)
        if (rr != null && rr.str("kind") == "collect") {
            applyRead(rr)
            checkWaiting(app)
        }
        return true
    }

    /** Тип не выбран: пусто или «Bitte wählen…» / «Выберите…». */
    fun isNoType(t: String): Boolean = t.trim().isEmpty() || isPlaceholderType(t)

    /** Явная заглушка списка («Bitte wählen…» / «Выберите…»): «Далее» ждёт, пока тип не выбран. */
    fun isPlaceholderType(t: String): Boolean {
        val x = t.trim().lowercase()
        return x.startsWith("bitte w") || x.startsWith("выберите")
    }

    // ручной выбор типа палеты (кнопка «Тип палеты»)
    var typePick by mutableStateOf<Int?>(null)    // номер строки, для которой открыт список
    val typeOptions = mutableStateListOf<String>()

    fun openTypePicker(ctx: Context, row: Row) {
        val app = ctx.applicationContext
        guard {
            busy = "Читаю типы палет…"
            val r = call(app, "typeOpts", JSONObject().put("i", row.idx).put("article", row.article))
            if (r == null || !r.optBoolean("ok")) { error = r?.str("msg").orEmpty().ifEmpty { "Сайт не ответил." }; return@guard }
            val arr = r.optJSONArray("options") ?: JSONArray()
            typeOptions.clear()
            for (i in 0 until arr.length()) typeOptions.add(arr.optString(i))
            if (typeOptions.isEmpty()) { error = "В списке «Тип» на сайте нет вариантов."; return@guard }
            typePick = row.idx
        }
    }

    /** text == null — вернуть автовыбор (EURO), иначе поставить выбранный тип и больше его не менять. */
    fun setType(ctx: Context, row: Row, text: String?) {
        val app = ctx.applicationContext
        guard {
            busy = "Ставлю тип палеты…"
            val a = JSONObject().put("i", row.idx).put("article", row.article)
            if (text == null) {
                row.typeManual = false
                val p = call(app, "prep", a.put("manualType", false))
                if (p == null) { error = "Сайт не ответил."; return@guard }
                if (!p.optBoolean("ok")) warn = p.str("msg")
            } else {
                val s = call(app, "setType", a.put("value", text))
                if (s == null || !s.optBoolean("ok")) { error = s?.str("msg").orEmpty().ifEmpty { "Сайт не ответил." }; return@guard }
                row.typeManual = true
            }
            delay(700)
            val r = readCollect(app)
            if (r != null && r.str("kind") == "collect") applyRead(r)
            val now = rows.getOrNull(row.idx)
            if (text != null && now != null && !now.type.trim().equals(text.trim(), ignoreCase = true))
                error = "Сайт не принял тип «$text» в строке ${row.idx + 1}. Проверьте на вкладке «Сайт»."
            else if (now != null && !isNoType(now.type)) warn = warn.lines().filter { !it.contains("тип") }.joinToString("\n")
        }
    }

    fun setMhd(ctx: Context, row: Row, date: String) {
        val app = ctx.applicationContext
        guard {
            busy = "Ставлю срок годности…"
            var ok = false
            for (attempt in 0 until 2) {
                val s = call(app, "setMhd", JSONObject().put("i", row.idx).put("article", row.article).put("value", date))
                if (s == null || !s.optBoolean("ok")) { error = s?.str("msg").orEmpty().ifEmpty { "Сайт не ответил." }; return@guard }
                delay(600)
                val r = readCollect(app)
                if (r != null && r.str("kind") == "collect") {
                    applyRead(r)
                    if (rows.getOrNull(row.idx)?.mhd == date) { ok = true; break }
                }
            }
            if (!ok) error = "Сайт не принял срок годности $date в строке ${row.idx + 1}. Проверьте на вкладке «Сайт»."
        }
    }

    fun split(ctx: Context, row: Row) {
        val app = ctx.applicationContext
        guard {
            if (!flushQty(app)) return@guard
            busy = "Делю на палеты…"
            val before = rows.size
            val s = call(app, "split", JSONObject().put("i", row.idx).put("article", row.article))
            if (s == null || !s.optBoolean("ok")) { error = s?.str("msg").orEmpty().ifEmpty { "Сайт не ответил." }; return@guard }
            var grown = false
            for (t in 0 until 12) {
                delay(600)
                val r = readCollect(app)
                if (r != null && r.str("kind") == "collect") {
                    val n = r.optJSONArray("rows")?.length() ?: 0
                    if (n > before) { applyRead(r); grown = true; break }
                }
            }
            if (!grown) { error = "После «Разделить» новая палета на сайте не появилась. Проверьте вкладку «Сайт»."; return@guard }
            prepareAll(app)
        }
    }

    /** «Удалить разделение»: корзина в строке сайта. Количество этой палеты сайт возвращает в первую палету. */
    fun unsplit(ctx: Context, row: Row) {
        val app = ctx.applicationContext
        guard {
            if (!flushQty(app)) return@guard
            busy = "Удаляю разделение…"
            val before = rows.size
            val art = row.article
            val s = call(app, "unsplit", JSONObject().put("i", row.idx).put("article", art))
            if (s == null || !s.optBoolean("ok")) { error = s?.str("msg").orEmpty().ifEmpty { "Сайт не ответил." }; return@guard }
            var shrunk = false
            for (t in 0 until 12) {
                delay(600)
                val r = readCollect(app)
                if (r != null && r.str("kind") == "collect") {
                    val n = r.optJSONArray("rows")?.length() ?: 0
                    if (n < before) { applyRead(r); shrunk = true; break }
                }
            }
            if (!shrunk) { error = "После удаления палета на сайте не исчезла. Проверьте вкладку «Сайт»."; return@guard }
            // правду показывает сайт: набранные ранее числа этого товара сбрасываем на значения сайта
            rows.filter { it.article == art }.forEach { it.qtyIn = it.qty }
            info = "Разделение удалено, количество вернулось в первую палету."
        }
    }

    /** Приложение сейчас ждёт штрихкод ПАЛЕТЫ (после значка сканера в строке): такой код нельзя считать сканом товара. */
    fun expectsPalletCode(): Boolean = pendingRow >= 0 && System.currentTimeMillis() - pendingAt <= 120000L

    /** Запускает сканер сайта для палеты: нажимается значок сканера именно в этой строке, дальше всё идёт обычным путём. */
    fun scanRow(ctx: Context, row: Row) {
        val app = ctx.applicationContext
        guard {
            busy = "Открываю сканер для палеты ${row.idx + 1}…"
            pendingRow = row.idx
            pendingAt = System.currentTimeMillis()
            pendingMhd = row.mhd
            val s = call(app, "bcClick", JSONObject().put("i", row.idx).put("article", row.article))
            if (s == null || !s.optBoolean("ok")) {
                pendingRow = -1
                error = s?.str("msg").orEmpty().ifEmpty { "Сайт не ответил." }
            }
        }
    }

    /** Штрихкод палеты, набранный на клавиатуре: сайт получает его так же, как от сканера, но камера не открывается. */
    fun typeCode(ctx: Context, row: Row, code: String) {
        val app = ctx.applicationContext
        val clean = code.filter { !it.isWhitespace() }
        if (clean.isEmpty()) { error = "Введите номер штрихкода."; return }
        guard {
            busy = "Ввожу штрихкод палеты ${row.idx + 1}…"
            pendingRow = row.idx
            pendingAt = System.currentTimeMillis()
            pendingMhd = row.mhd
            val s = call(app, "bcOpen", JSONObject().put("i", row.idx).put("article", row.article))
            if (s == null || !s.optBoolean("ok")) {
                pendingRow = -1
                error = s?.str("msg").orEmpty().ifEmpty { "Сайт не ответил." }
                return@guard
            }
            // как человек: значок штрихкода -> значок клавиатуры -> поле -> набрать номер -> галочка
            if (s.optBoolean("reopened")) delay(1000) // панель была включена: сначала выключается и включается заново
            var st: JSONObject? = null
            var kbdDbg = ""
            for (t in 0 until 12) {
                delay(500)
                st = call(app, "bcKbd", JSONObject().put("i", row.idx).put("article", row.article).put("fallback", t >= 4).put("retoggle", t == 6).put("n", t))
                if (st == null || !st.optBoolean("ok")) break
                if (!st.optBoolean("wait")) break
                kbdDbg = st.str("dbg")
            }
            if (st == null || !st.optBoolean("ok") || st.optBoolean("wait")) {
                pendingRow = -1
                error = st?.str("msg").orEmpty().ifEmpty {
                    "Не нашёл на сайте значок клавиатуры у палеты ${row.idx + 1}. Введите код на вкладке «Сайт»." +
                        (if (kbdDbg.isNotEmpty()) " [$kbdDbg]" else if (st == null) " [сайт не ответил]" else "")
                }
                return@guard
            }
            var ty: JSONObject? = null
            for (t in 0 until 10) {
                delay(400)
                ty = call(app, "bcType", JSONObject().put("i", row.idx).put("article", row.article).put("value", clean))
                if (ty == null || !ty.optBoolean("ok")) break
                if (!ty.optBoolean("wait")) break
            }
            if (ty == null || !ty.optBoolean("ok") || ty.optBoolean("wait")) {
                pendingRow = -1
                error = ty?.str("msg").orEmpty().ifEmpty { "На сайте не появилось поле для ввода кода палеты ${row.idx + 1}. Проверьте вкладку «Сайт»." }
                return@guard
            }
            delay(500) // галочка появляется после набора номера
            var cf: JSONObject? = null
            for (t in 0 until 8) {
                cf = call(app, "bcConfirm", JSONObject().put("i", row.idx).put("article", row.article).put("fallback", t >= 3))
                if (cf == null || !cf.optBoolean("ok") || !cf.optBoolean("wait")) break
                delay(400)
            }
            if (cf == null || !cf.optBoolean("ok") || cf.optBoolean("wait")) {
                pendingRow = -1
                error = cf?.str("msg").orEmpty().ifEmpty { "Не нашёл галочку для подтверждения кода. Нажмите её на вкладке «Сайт»." }
                return@guard
            }
            afterSiteScan(app, clean)
        }
    }

    /** Код пришёл со сканера, открытого по значку сайта: проверяем, что он попал именно в штрихкод нужной палеты. */
    fun afterSiteScan(ctx: Context, code: String) {
        if (pendingRow < 0 || System.currentTimeMillis() - pendingAt > 120000L) { pendingRow = -1; return }
        val idx = pendingRow
        val mhdBefore = pendingMhd
        pendingRow = -1
        val app = ctx.applicationContext
        val clean = code.filter { !it.isWhitespace() }
        scope.launch {
            try {
                // сайт ставит код не мгновенно: читаем окно до 8 секунд, пока код не появится в строке
                var hit: Row? = null
                var lastRead: JSONObject? = null
                for (t in 0 until 10) {
                    delay(if (t == 0) 1500L else 700L)
                    val codes = JSONArray()
                    rows.forEach { if (it.barcode.isNotBlank()) codes.put(it.barcode) }
                    codes.put(clean)
                    val r = call(app, "read", JSONObject().put("codes", codes))
                    if (r == null || r.str("kind") != "collect") continue
                    lastRead = r
                    applyRead(r)
                    hit = rows.firstOrNull { it.barcode == clean }
                    if (hit != null) break
                }
                if (lastRead == null) { error = "После скана не удалось прочитать окно сайта."; return@launch }
                val dup = rows.count { it.barcode == clean }
                val hit2 = hit
                when {
                    hit2 == null -> error = "Код $clean не появился ни в одной строке. Проверьте на вкладке «Сайт» и отсканируйте ещё раз."
                    hit2.idx != idx -> error = "Код $clean попал в палету ${hit2.idx + 1}, а не в палету ${idx + 1}. Проверьте на вкладке «Сайт»."
                    dup > 1 -> error = "Код $clean стоит сразу у нескольких палет. У каждой палеты должен быть свой штрихкод."
                    hit2.hasMhd && mhdBefore.isNotEmpty() && hit2.mhd != mhdBefore -> error = "После скана изменился срок годности (было $mhdBefore, стало ${hit2.mhd}). Проверьте на вкладке «Сайт»."
                    else -> { error = ""; info = "Палета ${idx + 1}: штрихкод $clean принят." }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Ошибка проверки штрихкода: " + (e.message ?: "неизвестно")
            }
        }
    }

    fun missing(): List<String> {
        val out = ArrayList<String>()
        rows.forEach { r ->
            val label = "Палета ${r.idx + 1} (поз. ${r.pos})"
            val v = r.qtyIn.trim().toIntOrNull()
            if (v == null || v < 1) out.add("$label: количество")
            if (r.hasMhd && r.mhd.isBlank()) out.add("$label: срок годности")
            if (r.barcode.isBlank()) out.add("$label: штрихкод")
            if (isPlaceholderType(r.type)) out.add("$label: тип палеты")
        }
        val codes = rows.map { it.barcode }.filter { it.isNotBlank() }
        if (codes.size != codes.toSet().size) out.add("есть палеты с одинаковым штрихкодом")
        return out
    }

    /** «Далее»: последняя проверка на сайте и «Обработать». «Провести» не нажимается. */
    fun next(ctx: Context) {
        val app = ctx.applicationContext
        guard {
            if (missing().isNotEmpty()) { error = "Заполнены не все данные."; return@guard }
            if (!flushQty(app)) return@guard
            busy = "Проверяю данные на сайте…"
            val r = readCollect(app)
            if (r == null || r.str("kind") != "collect") { error = "Окно оприходования на сайте закрылось."; return@guard }
            applyRead(r)
            val bad = ArrayList<String>()
            rows.forEach {
                if (it.qty.toIntOrNull() != it.qtyIn.trim().toIntOrNull()) bad.add("палета ${it.idx + 1}: количество на сайте «${it.qty}»")
                if (it.hasMhd && it.mhd.isBlank()) bad.add("палета ${it.idx + 1}: нет срока годности")
                if (it.barcode.isBlank()) bad.add("палета ${it.idx + 1}: нет штрихкода")
            }
            if (bad.isNotEmpty()) { error = "На сайте не всё совпадает: " + bad.joinToString("; ") + "."; return@guard }
            busy = "Нажимаю «Обработать»…"
            val p = call(app, "process")
            if (p == null || !p.optBoolean("ok")) { error = p?.str("msg").orEmpty().ifEmpty { "Сайт не ответил." }; return@guard }
            busy = "Жду страницу «Приход товара»…"
            val k = waitKind(app, setOf("receipt"), 25000L)
            if (k != "receipt") {
                val al = alerts(app)
                error = "После «Обработать» страница прихода не открылась." + (if (al.isNotEmpty()) " Сайт пишет: $al" else "")
                return@guard
            }
            OrderScan.js("window.__cgRecvActive=false")
            Skipped.clear(docNumber)
            warn = ""
            loadReceipt(app)
        }
    }

    // ---------------------------------------------------------------- этап 5: «Приход товара»

    private suspend fun loadReceipt(app: Context) {
        phase = "receipt"
        edit = null
        busy = "Читаю «Приход товара»…"
        val r = call(app, "receiptRead")
        if (r == null) { error = "Сайт не ответил. Нажмите «Обновить»."; return }
        if (r.str("kind") != "receipt") { error = "Страница «Приход товара» на сайте закрылась. Нажмите «Обновить»."; return }
        docNumber = r.str("number")
        if (bookedDoc != bookKey()) { bookMsg = ""; bookOk = false }
        val arr = r.optJSONArray("items") ?: JSONArray()
        items.clear()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            items.add(RItem(o.optInt("idx", i), o.str("article"), o.str("name"), o.str("qty"), o.str("mhd"), o.str("barcode"), o.str("type")))
        }
        val list = items.map { WaitRow(it.article, it.name, Regex("\\d+").find(it.qty)?.value?.toIntOrNull(), it.mhd) }
        Waiting.check(app, docNumber, list, canAdd = false)
        if (items.isEmpty()) warn = "Позиций в списке не нашёл. Проверьте вкладку «Сайт»."
    }

    // ---------------------------------------------------------------- «Провести» (только по тапу пользователя)

    private fun bookKey() = docNumber.ifEmpty { "?" }

    fun canBook(): Boolean = phase == "receipt" && busy.isEmpty() && !working && items.isNotEmpty() && bookedDoc != bookKey()

    /**
     * Единственное место, где приложение нажимает «Провести / Buchen» на сайте. Зовётся только после тапа пользователя
     * и подтверждения. Нажимает один раз, потом читает ответ сайта и ничего больше не нажимает.
     * Учёт в BuchenLog делает hook.js (нажатие и зелёное уведомление): запись одна.
     */
    fun book(ctx: Context) {
        val app = ctx.applicationContext
        if (!canBook()) return
        guard {
            bookMsg = ""
            bookOk = false
            busy = "Проверяю страницу «Приход товара»…"
            if (siteKind(app) != "receipt") {
                error = "На сайте сейчас не страница «Приход товара». «Провести» не нажато. Нажмите «Обновить»."
                return@guard
            }
            busy = "Нажимаю «Провести» на сайте…"
            val b = call(app, "book")
            if (b == null) {
                // непонятно, нажалось ли: повторно не нажимаем
                bookedDoc = bookKey()
                bookMsg = "Сайт не ответил на «Провести». Проверьте на вкладке «Сайт» и не нажимайте повторно."
                return@guard
            }
            if (!b.optBoolean("ok")) {
                error = b.str("msg").ifEmpty { "«Провести» не нажато." }
                return@guard
            }
            bookedDoc = bookKey()
            busy = "Жду ответ сайта…"
            val t0 = System.currentTimeMillis()
            var kindNow = "receipt"
            while (System.currentTimeMillis() - t0 < 25000L) {
                delay(600)
                val st = call(app, "bookState") ?: continue
                kindNow = st.str("kind")
                val errs = st.optJSONArray("err")
                val oks = st.optJSONArray("ok")
                if (errs != null && errs.length() > 0) {
                    // сайт явно отказал: проводки нет, можно исправить данные и нажать ещё раз
                    bookedDoc = ""
                    error = "Сайт не провёл приход: " + errs.optString(0) + ". Исправьте данные и попробуйте ещё раз."
                    return@guard
                }
                if (oks != null && oks.length() > 0) {
                    bookOk = true
                    bookMsg = "Приход проведён. Сайт пишет: " + oks.optString(0)
                    return@guard
                }
                val modal = st.str("modal")
                if (modal.isNotEmpty()) {
                    bookMsg = "Сайт показал окно: «$modal». Откройте вкладку «Сайт» и ответьте там, приложение само ничего больше не нажимает."
                    return@guard
                }
            }
            bookMsg = if (kindNow != "receipt") {
                "Страница «Приход товара» закрылась, но сообщения сайта я не увидел. Проверьте на вкладке «Сайт»."
            } else {
                "Ответа сайта нет. Не нажимайте повторно, проверьте на вкладке «Сайт»."
            }
        }
    }

    fun openEdit(ctx: Context, item: RItem) {
        val app = ctx.applicationContext
        guard { loadEdit(app, item) }
    }

    private suspend fun loadEdit(app: Context, item: RItem?) {
        if (item != null) {
            busy = "Открываю позицию…"
            val o = call(app, "openPos", JSONObject().put("idx", item.idx).put("article", item.article))
            if (o == null || !o.optBoolean("ok")) { error = o?.str("msg").orEmpty().ifEmpty { "Сайт не ответил." }; return }
        }
        busy = "Жду форму позиции…"
        val k = waitKind(app, setOf("position"), 12000L)
        if (k != "position") { error = "Форма позиции на сайте не открылась. " + alerts(app); return }
        val r = call(app, "posRead")
        if (r == null || r.str("kind") != "position") { error = "Не удалось прочитать форму позиции."; return }
        val it = item ?: RItem(-1, r.str("article"), "", "", "", "", "")
        val e = Edit(it)
        e.hasMhd = r.optBoolean("hasMhd")
        e.mhd = r.str("mhd"); e.origMhd = e.mhd
        e.qty = r.str("qty"); e.origQty = e.qty
        e.barcode = r.str("barcode"); e.origBarcode = e.barcode
        e.height = r.str("height"); e.origHeight = e.height
        e.euro = r.optBoolean("euro")
        e.typeText = r.str("type")
        edit = e
        phase = "edit"
    }

    fun onEditBarcode(code: String) {
        val e = edit ?: return
        val c = code.filter { !it.isWhitespace() }
        if (Regex("^\\d{1,2}[./-]\\d{1,2}[./-]\\d{2,4}$").matches(c)) { error = "Это дата, а не штрихкод. Не вписано."; return }
        e.barcode = c
        error = ""
    }

    private suspend fun verifyEdit(app: Context): JSONObject? = call(app, "posRead")

    fun saveEdit(ctx: Context) {
        val app = ctx.applicationContext
        val e = edit ?: return
        guard {
            val bad = ArrayList<String>()
            // 1) штрихкод
            if (e.barcode.isNotBlank() && e.barcode != e.origBarcode) {
                busy = "Вписываю штрихкод…"
                var done = false
                var tried = 0
                for (t in 0 until 8) {
                    val s = call(app, "posSet", JSONObject().put("field", "barcode").put("value", e.barcode).put("tried", tried))
                    if (s == null || !s.optBoolean("ok")) { error = s?.str("msg").orEmpty().ifEmpty { "Сайт не ответил." }; return@guard }
                    tried = s.optInt("tried", tried)
                    if (s.optBoolean("done")) { done = true; break }
                    delay(600)
                }
                if (!done) { error = "Поле «Barcode» на сайте не открылось. Ничего не вписано."; return@guard }
                delay(500)
                if (verifyEdit(app)?.str("barcode") != e.barcode) bad.add("штрихкод")
            }
            // 2) высота
            if (e.height.isNotBlank() && e.height != e.origHeight) {
                busy = "Ставлю высоту…"
                val s = call(app, "posSet", JSONObject().put("field", "height").put("value", e.height))
                if (s == null || !s.optBoolean("ok")) { error = s?.str("msg").orEmpty().ifEmpty { "Сайт не ответил." }; return@guard }
                delay(500)
                if (verifyEdit(app)?.str("height") != e.height) bad.add("высота")
            }
            // 3) срок годности
            if (e.hasMhd && e.mhd.isNotBlank() && e.mhd != e.origMhd) {
                busy = "Ставлю срок годности…"
                val s = call(app, "posSet", JSONObject().put("field", "mhd").put("value", e.mhd))
                if (s == null || !s.optBoolean("ok")) { error = s?.str("msg").orEmpty().ifEmpty { "Сайт не ответил." }; return@guard }
                delay(500)
                if (verifyEdit(app)?.str("mhd") != e.mhd) bad.add("срок годности")
            }
            // 4) количество
            if (e.qty.isNotBlank() && e.qty != e.origQty) {
                busy = "Ставлю количество…"
                val s = call(app, "posSet", JSONObject().put("field", "qty").put("value", e.qty))
                if (s == null || !s.optBoolean("ok")) { error = s?.str("msg").orEmpty().ifEmpty { "Сайт не ответил." }; return@guard }
                delay(700)
                if (verifyEdit(app)?.str("qty") != e.qty) bad.add("количество")
                else Waiting.manual(app, docNumber, e.item.article)
            }
            // 5) тип: нужен EURO
            if (!e.euro) {
                busy = "Выбираю тип EURO…"
                var stage = 0
                var typed = 0
                var done = false
                for (t in 0 until 12) {
                    val s = call(app, "posType", JSONObject().put("stage", stage).put("typed", typed))
                    if (s == null || !s.optBoolean("ok")) { error = s?.str("msg").orEmpty().ifEmpty { "Сайт не ответил." }; return@guard }
                    if (s.optInt("next", 0) == 1) stage = 1
                    if (s.optInt("typed", 0) == 1) typed = 1
                    if (s.optBoolean("done")) { done = true; break }
                    delay(600)
                }
                delay(700)
                val v = verifyEdit(app)
                if (!done || v == null || !v.optBoolean("euro")) bad.add("тип EURO")
            }
            if (bad.isNotEmpty()) {
                error = "Сайт не принял: " + bad.joinToString(", ") + ". «Обновить позицию» не нажата. Проверьте форму на вкладке «Сайт»."
                return@guard
            }
            busy = "Обновляю позицию…"
            val u = call(app, "posUpdate")
            if (u == null || !u.optBoolean("ok")) { error = u?.str("msg").orEmpty().ifEmpty { "Сайт не ответил." }; return@guard }
            busy = "Жду сводку «Приход товара»…"
            val k = waitKind(app, setOf("receipt"), 15000L)
            if (k != "receipt") { error = "Сайт не вернулся к сводке. " + alerts(app); return@guard }
            warn = ""
            loadReceipt(app)
        }
    }

    fun cancelEdit(ctx: Context) {
        val app = ctx.applicationContext
        guard {
            busy = "Закрываю форму…"
            val c = call(app, "posCancel")
            if (c == null || !c.optBoolean("ok")) { error = c?.str("msg").orEmpty().ifEmpty { "Сайт не ответил." }; return@guard }
            val k = waitKind(app, setOf("receipt"), 12000L)
            if (k != "receipt") { error = "Сайт не вернулся к сводке."; return@guard }
            loadReceipt(app)
        }
    }
}

// ==================================================================== окна приложения

@Composable
private fun DateButton(date: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().height(52.dp)) {
        Text(date.ifBlank { "Выбрать дату" }, fontSize = 16.sp)
    }
}

/** Мини-окно «Оприходование» (этап 4), «Приход товара» (сводка) и «Изменить» (этап 5). Всё состояние лежит в OrderRecv. */
@Composable
fun RecvDialog() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val s = OrderRecv
    var pickRow by remember { mutableStateOf<Int?>(null) }
    var typeRow by remember { mutableStateOf<Int?>(null) }
    var typeText by remember { mutableStateOf("") }
    var pickEdit by remember { mutableStateOf(false) }
    var confirmBook by remember { mutableStateOf(false) }
    val title = when (s.phase) {
        "collect" -> "Оприходование" + (if (s.docNumber.isNotEmpty()) " · ${s.docNumber}" else "")
        "receipt" -> "Приход товара" + (if (s.docNumber.isNotEmpty()) " · ${s.docNumber}" else "")
        "edit" -> "Изменить позицию"
        else -> "Оприходование"
    }
    val miss = if (s.phase == "collect") s.missing() else emptyList()
    AlertDialog(
        onDismissRequest = { if (s.busy.isEmpty()) s.close() },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (s.busy.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text("  " + s.busy + " Не закрывайте окно.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (s.phase == "collect") SkippedButton(Modifier.fillMaxWidth())
                if (s.error.isNotEmpty()) Text(s.error, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                if (s.warn.isNotEmpty()) Text(s.warn, fontSize = 13.sp, color = Color(0xFFB26A00))
                if (s.info.isNotEmpty() && s.error.isEmpty()) Text(s.info, fontSize = 13.sp, color = Color(0xFF2E7D32))
                when (s.phase) {
                    "collect" -> {
                        val groups = s.rows.toList().groupBy { it.pos + "|" + it.article }
                        groups.values.forEach { list ->
                            val first = list.first()
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Поз. ${first.pos} · ${first.article}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(first.name.ifEmpty { "Товар" }, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                    val sum = list.sumOf { it.qtyIn.trim().toIntOrNull() ?: 0 }
                                    if (list.size > 1) Text("Сумма по палетам: $sum шт.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    list.forEachIndexed { k, r ->
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(
                                                "Палета ${k + 1}" + (if (r.unit.isNotEmpty()) " · ${r.unit}" else "") + " · " + (if (r.type.isNotEmpty()) r.type else "тип?") + " · высота " + (r.height.ifEmpty { "?" }) + " м",
                                                fontSize = 13.sp, fontWeight = FontWeight.Medium
                                            )
                                            OutlinedButton(
                                                onClick = { s.openTypePicker(ctx, r) },
                                                enabled = s.busy.isEmpty(),
                                                modifier = Modifier.fillMaxWidth().height(48.dp)
                                            ) {
                                                Text(
                                                    if (s.isNoType(r.type)) "Тип палеты: выбрать"
                                                    else "Тип палеты: ${r.type}" + (if (r.typeManual) " (вручную)" else " (авто)") + " — изменить",
                                                    fontSize = 15.sp
                                                )
                                            }
                                            OutlinedTextField(
                                                value = r.qtyIn, onValueChange = { v -> r.qtyIn = v.filter { c -> c.isDigit() }.take(6) },
                                                singleLine = true, label = { Text("Количество") },
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                                modifier = Modifier.fillMaxWidth(), enabled = s.busy.isEmpty()
                                            )
                                            if (r.hasMhd) {
                                                DateButton(if (r.mhd.isBlank()) "Срок годности: выбрать" else "Срок годности: ${r.mhd}", s.busy.isEmpty()) { pickRow = r.idx }
                                                if (k > 0 && list.first().mhd.isNotBlank() && r.mhd != list.first().mhd) {
                                                    TextButton(onClick = { s.setMhd(ctx, r, list.first().mhd) }, enabled = s.busy.isEmpty()) { Text("Срок как у первой палеты (${list.first().mhd})") }
                                                }
                                            } else {
                                                Text("Срок годности: без срока", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            OutlinedButton(
                                                onClick = { s.scanRow(ctx, r) },
                                                enabled = s.busy.isEmpty() && r.canScan,
                                                modifier = Modifier.fillMaxWidth().height(52.dp)
                                            ) { Text(if (r.barcode.isBlank()) "Сканировать штрихкод палеты" else "Штрихкод: ${r.barcode} (пересканировать)", fontSize = 15.sp) }
                                            OutlinedButton(
                                                onClick = { typeRow = r.idx; typeText = "" },
                                                enabled = s.busy.isEmpty() && r.canScan,
                                                modifier = Modifier.fillMaxWidth().height(48.dp)
                                            ) { Text("Ввести код с клавиатуры", fontSize = 15.sp) }
                                            if (k > 0) {
                                                OutlinedButton(
                                                    onClick = { s.unsplit(ctx, r) },
                                                    enabled = s.busy.isEmpty() && r.canUnsplit,
                                                    modifier = Modifier.fillMaxWidth().height(48.dp)
                                                ) { Text("Удалить разделение (палета ${k + 1})", fontSize = 15.sp, color = MaterialTheme.colorScheme.error) }
                                            }
                                        }
                                        if (k < list.size - 1) androidx.compose.material3.HorizontalDivider()
                                    }
                                    OutlinedButton(
                                        onClick = { s.split(ctx, list.firstOrNull { it.canSplit } ?: list.last()) },
                                        enabled = s.busy.isEmpty() && list.any { it.canSplit },
                                        modifier = Modifier.fillMaxWidth().height(48.dp)
                                    ) { Text("Разделить на палеты", fontSize = 15.sp) }
                                }
                            }
                        }
                        if (s.rows.isEmpty() && s.busy.isEmpty()) Text("Строк оприходования не найдено.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (miss.isNotEmpty()) {
                            Text("Для «Далее» не хватает:", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Color(0xFFB26A00))
                            Text(miss.joinToString("\n"), fontSize = 12.sp, color = Color(0xFFB26A00))
                        }
                    }
                    "receipt" -> {
                        if (s.items.isEmpty() && s.busy.isEmpty()) Text("Позиции не прочитаны.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        s.items.toList().forEach { it0 ->
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("${it0.article} · ${it0.name}", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                    Text(
                                        listOf(
                                            if (it0.qty.isNotEmpty()) "Количество: ${it0.qty}" else "",
                                            if (it0.mhd.isNotEmpty()) "Срок годности: ${it0.mhd}" else "без срока",
                                            if (it0.barcode.isNotEmpty()) "Штрихкод: ${it0.barcode}" else "штрихкода нет",
                                            it0.type
                                        ).filter { x -> x.isNotEmpty() }.joinToString("\n"),
                                        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    OutlinedButton(onClick = { s.openEdit(ctx, it0) }, enabled = s.busy.isEmpty(), modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Изменить") }
                                }
                            }
                        }
                        if (s.bookMsg.isNotEmpty()) {
                            Text(
                                s.bookMsg, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                color = if (s.bookOk) Color(0xFF2E7D32) else Color(0xFFB26A00)
                            )
                        }
                        Button(
                            onClick = { confirmBook = true },
                            enabled = s.canBook(),
                            modifier = Modifier.fillMaxWidth().height(56.dp)
                        ) { Text("Провести", fontSize = 18.sp) }
                        Text(
                            "Приложение нажимает «Провести» на сайте только после вашего тапа здесь и подтверждения.",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    "edit" -> {
                        val e = s.edit
                        if (e != null) {
                            Text("${e.item.article} ${e.item.name}".trim(), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            if (e.hasMhd) DateButton(if (e.mhd.isBlank()) "Срок годности: выбрать" else "Срок годности: ${e.mhd}", s.busy.isEmpty()) { pickEdit = true }
                            else Text("Срок годности: без срока", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedTextField(
                                value = e.qty, onValueChange = { v -> e.qty = v.filter { c -> c.isDigit() }.take(6) },
                                singleLine = true, label = { Text("Количество") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth(), enabled = s.busy.isEmpty()
                            )
                            OutlinedButton(
                                onClick = { s.scanReq++ }, enabled = s.busy.isEmpty(),
                                modifier = Modifier.fillMaxWidth().height(52.dp)
                            ) { Text(if (e.barcode.isBlank()) "Сканировать штрихкод" else "Штрихкод: ${e.barcode} (пересканировать)", fontSize = 15.sp) }
                            OutlinedTextField(
                                value = e.height, onValueChange = { v -> e.height = v.filter { c -> c.isDigit() || c == ',' }.take(5) },
                                singleLine = true, label = { Text("Высота, м") }, modifier = Modifier.fillMaxWidth(), enabled = s.busy.isEmpty()
                            )
                            Text(
                                "Тип: " + (if (e.euro) "EURO" else "${e.typeText.ifEmpty { "не EURO" }} → будет выбран EURO"),
                                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    else -> {
                        if (s.busy.isEmpty() && s.error.isEmpty()) Text("Откройте окно оприходования на сайте.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = {
            when (s.phase) {
                "collect" -> Button(onClick = { s.next(ctx) }, enabled = s.busy.isEmpty() && s.rows.isNotEmpty() && miss.isEmpty(), modifier = Modifier.height(52.dp)) { Text("Далее", fontSize = 16.sp) }
                "edit" -> Button(onClick = { s.saveEdit(ctx) }, enabled = s.busy.isEmpty(), modifier = Modifier.height(52.dp)) { Text("Сохранить", fontSize = 16.sp) }
                else -> TextButton(onClick = { s.refresh(ctx) }, enabled = s.busy.isEmpty(), modifier = Modifier.height(52.dp)) { Text("Обновить", fontSize = 16.sp) }
            }
        },
        dismissButton = {
            if (s.phase == "edit") TextButton(onClick = { s.cancelEdit(ctx) }, enabled = s.busy.isEmpty(), modifier = Modifier.height(52.dp)) { Text("Отмена", fontSize = 16.sp) }
            else TextButton(onClick = { s.close() }, enabled = s.busy.isEmpty(), modifier = Modifier.height(52.dp)) { Text("Закрыть", fontSize = 16.sp) }
        }
    )
    if (confirmBook) {
        AlertDialog(
            onDismissRequest = { confirmBook = false },
            title = { Text("Провести приход?") },
            text = { Text("Провести приход? Отменить будет нельзя.") },
            confirmButton = {
                Button(
                    onClick = { confirmBook = false; s.book(ctx) },
                    modifier = Modifier.height(52.dp)
                ) { Text("Провести", fontSize = 16.sp) }
            },
            dismissButton = {
                TextButton(onClick = { confirmBook = false }, modifier = Modifier.height(52.dp)) { Text("Отмена", fontSize = 16.sp) }
            }
        )
    }
    val pr = pickRow
    if (pr != null) {
        val r = s.rows.firstOrNull { it.idx == pr }
        ExpiryPickerDialog(
            initial = r?.mhd.orEmpty(),
            onPick = { d -> pickRow = null; if (r != null) s.setMhd(ctx, r, d) },
            onDismiss = { pickRow = null }
        )
    }
    val tp = s.typePick
    if (tp != null) {
        val r = s.rows.firstOrNull { it.idx == tp }
        AlertDialog(
            onDismissRequest = { s.typePick = null },
            title = { Text("Тип палеты ${tp + 1}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { s.typePick = null; if (r != null) s.setType(ctx, r, null) },
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) { Text("Как обычно: EURO (авто)", fontSize = 15.sp) }
                    s.typeOptions.toList().forEach { opt ->
                        val cur = r != null && r.type.trim().equals(opt.trim(), ignoreCase = true)
                        OutlinedButton(
                            onClick = { s.typePick = null; if (r != null) s.setType(ctx, r, opt) },
                            modifier = Modifier.fillMaxWidth().height(48.dp)
                        ) { Text(opt + (if (cur) "  ✓" else ""), fontSize = 15.sp) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { s.typePick = null }, modifier = Modifier.height(52.dp)) { Text("Отмена", fontSize = 16.sp) }
            }
        )
    }
    val tr = typeRow
    if (tr != null) {
        val r = s.rows.firstOrNull { it.idx == tr }
        AlertDialog(
            onDismissRequest = { typeRow = null },
            title = { Text("Штрихкод палеты ${tr + 1}") },
            text = {
                OutlinedTextField(
                    value = typeText, onValueChange = { v -> typeText = v.filter { c -> !c.isWhitespace() }.take(40) },
                    singleLine = true, label = { Text("Номер штрихкода") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = { typeRow = null; if (r != null) s.typeCode(ctx, r, typeText) },
                    enabled = typeText.isNotBlank(),
                    modifier = Modifier.height(52.dp)
                ) { Text("Готово", fontSize = 16.sp) }
            },
            dismissButton = {
                TextButton(onClick = { typeRow = null }, modifier = Modifier.height(52.dp)) { Text("Отмена", fontSize = 16.sp) }
            }
        )
    }
    if (pickEdit) {
        val e = s.edit
        ExpiryPickerDialog(
            initial = e?.mhd.orEmpty(),
            onPick = { d -> pickEdit = false; e?.mhd = d },
            onDismiss = { pickEdit = false }
        )
    }
}
