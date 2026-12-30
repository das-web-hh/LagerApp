package ru.storage.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/*
 * Сканы на сайте Coglas, пока открыт заказ или накладная.
 * Пока идёт партия (до «Провести» / Buchen) приложение запоминает каждый отсканированный штрих-код: сколько раз он отсканирован,
 * артикул и название. В окне подсчёта количество у такого товара ставится равным числу сканов (один код × 3 скана = 3).
 * Партия закрывается сама, когда сайт сообщает, что накладная проведена.
 */
data class ScanEntry(val code: String, val article: String, val name: String, val count: Int, val lastAt: Long)

object ScanSession {
    val items = mutableStateListOf<ScanEntry>()
    /** Растёт при каждом изменении — по нему окно подсчёта понимает, что надо подтянуть новые количества. */
    var version by mutableIntStateOf(0)
    private var loaded = false
    private var lastCode = ""
    private var lastAt = 0L
    private val main = Handler(Looper.getMainLooper())

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "scan_session.json")

    /** Номер открытой записи (EB1234567 или EB1234567-01); пусто — запись закрыта. items — только её сканы. */
    var current = ""
        private set
    private class Saved(val day: String, val items: List<ScanEntry>, val manual: List<String> = emptyList())
    /** Артикулы позиций открытой записи, отмеченных на сайте вручную (пальцем). На количество сканов не влияют. */
    private val manual = LinkedHashSet<String>()
    /** Названия отмеченных вручную товаров: для списка в вопросе «Продолжить подсчёт?». */
    private val names = HashMap<String, String>()
    /** Отложенные подсчёты закрытых записей: живут до конца дня. */
    private val archive = HashMap<String, Saved>()
    /** Номер записи, по которой сейчас спрашиваем «Продолжить подсчёт?». */
    var resumeAsk by mutableStateOf<String?>(null)
        private set
    /** Код из поиска, поставленный в новый подсчёт до ответа на вопрос. */
    private var seeded = ""
    private var lastClosed = ""
    private var lastClosedAt = 0L

    /** Запись, в которой нажали «Провести» / Buchen: её подсчёт больше не откладывается ("" — такой нет). */
    private var booked = ""

    /** Номер Lieferschein из формы создания → номер заказа. Сканы заказа переходят в эту накладную. */
    private val links = HashMap<String, String>()

    fun link(ctx: Context, order: String, note: String) {
        load(ctx)
        if (links[note] == order) return
        // пока номер набирают, остаётся только последний вариант
        links.entries.removeAll { it.value == order }
        links[note] = order
        save(ctx)
    }

    private fun orderOf(note: String): String? =
        links[note] ?: Regex("^(EB\\d{7})-\\d{2,3}$").find(note)?.groupValues?.get(1)

    private fun today() = ScanLog.dayKey(System.currentTimeMillis())

    private fun toJson(list: List<ScanEntry>): JSONArray {
        val a = JSONArray()
        list.forEach { e ->
            a.put(JSONObject().put("code", e.code).put("article", e.article).put("name", e.name).put("count", e.count).put("lastAt", e.lastAt))
        }
        return a
    }

    private fun fromJson(a: JSONArray): List<ScanEntry> = (0 until a.length()).map { i ->
        val o = a.getJSONObject(i)
        ScanEntry(o.getString("code"), o.optString("article"), o.optString("name"), o.optInt("count", 1), o.optLong("lastAt"))
    }

    private fun strings(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { a.getString(it) }

    @Synchronized
    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        try {
            val f = file(ctx)
            if (!f.exists()) return
            val o = JSONObject(f.readText(Charsets.UTF_8))
            val day = today()
            if (o.optString("day") == day) {
                current = o.optString("current")
                items.clear()
                items.addAll(fromJson(o.getJSONArray("items")))
                manual.clear()
                manual.addAll(strings(o.optJSONArray("manual")))
            }
            val ar = o.optJSONObject("archive") ?: JSONObject()
            ar.keys().forEach { id ->
                val r = ar.getJSONObject(id)
                if (r.optString("day") == day) archive[id] = Saved(day, fromJson(r.getJSONArray("items")), strings(r.optJSONArray("manual")))
            }
            val nm = o.optJSONObject("names") ?: JSONObject()
            nm.keys().forEach { names[it] = nm.getString(it) }
            val ln = o.optJSONObject("links") ?: JSONObject()
            ln.keys().forEach { links[it] = ln.getString(it) }
            // приложение запустили заново: прошлый подсчёт откладываем, при входе в заказ спросим «Продолжить?»
            booked = o.optString("booked")
            if (current.isNotEmpty()) {
                if (current != booked && (items.isNotEmpty() || manual.isNotEmpty())) archive[current] = Saved(day, items.toList(), manual.toList())
                items.clear()
                manual.clear()
                current = ""
            }
            version++
        } catch (e: Exception) {
        }
    }

    private fun save(ctx: Context) {
        try {
            val ar = JSONObject()
            archive.forEach { (id, r) -> ar.put(id, JSONObject().put("day", r.day).put("items", toJson(r.items)).put("manual", JSONArray(r.manual))) }
            val o = JSONObject().put("day", today()).put("current", current).put("booked", booked).put("items", toJson(items)).put("manual", JSONArray(manual.toList())).put("archive", ar)
                .put("links", JSONObject(links as Map<*, *>)).put("names", JSONObject(names as Map<*, *>))
            file(ctx).writeText(o.toString(), Charsets.UTF_8)
        } catch (e: Exception) {
        }
    }

    private fun reset() {
        items.clear()
        manual.clear()
        sentToSite.clear()
        seeded = ""
        lastCode = ""
        batch++
        version++
    }

    /** На сайте открыта запись с номером id. */
    private var openedAt = 0L

    fun open(ctx: Context, id: String) {
        load(ctx)
        if (id == current) return
        if (current.isNotEmpty()) close(ctx)
        booked = ""
        archive.entries.removeAll { it.value.day != today() }
        current = id
        openedAt = System.currentTimeMillis()
        // подсчёт заказа уже переехал в Lieferschein, а открыли снова заказ: возвращаем его, чтобы спросить «Продолжить?»
        if (!archive.containsKey(id)) {
            archive.keys.firstOrNull { it != id && orderOf(it) == id }?.let { note ->
                archive.remove(note)?.let { archive[id] = it }
            }
        }
        val fromOrder = orderOf(id)?.let { archive.remove(it) }
        if (fromOrder != null) {
            // сканы заказа переносятся (не копируются) в накладную: следующая накладная их повторно не получит
            val own = archive.remove(id)
            val merged = (own?.items ?: emptyList()).toMutableList()
            manual.addAll(own?.manual.orEmpty())
            manual.addAll(fromOrder.manual)
            fromOrder.items.forEach { e ->
                val i = merged.indexOfFirst { it.code == e.code }
                if (i < 0) merged.add(e) else merged[i] = merged[i].copy(count = merged[i].count + e.count)
            }
            items.clear()
            if (own != null) {
                // эту накладную уже считали: спрашиваем «Продолжить подсчёт?» вместе с тем, что пришло из заказа
                archive[id] = Saved(today(), merged, manual.toList())
                manual.clear()
                resumeAsk = id
            } else {
                items.addAll(merged)
                resumeAsk = null
            }
            version++
        } else resumeAsk = if (archive.containsKey(id)) id else null
        save(ctx)
    }

    /** Запись закрыли: подсчёт откладывается, следующая начинается с нуля. */
    fun close(ctx: Context) {
        load(ctx)
        if (current.isEmpty()) return
        // на вопрос не ответили: старый отложенный подсчёт не затираем
        if (current != booked && resumeAsk == null && (items.isNotEmpty() || manual.isNotEmpty())) archive[current] = Saved(today(), items.toList(), manual.toList())
        lastClosed = current
        lastClosedAt = System.currentTimeMillis()
        current = ""
        resumeAsk = null
        ScanMarker.init(ctx)
        ScanMarker.clear()
        reset()
        save(ctx)
    }

    /**
     * Нажали «Провести» / Buchen: всё отсканированное по этой записи забывается — при следующем открытии вопроса
     * «Продолжить подсчёт?» не будет. Пока окно открыто, числа на нём остаются (если сайт ответит ошибкой).
     */
    fun buchenPressed(ctx: Context) {
        load(ctx)
        if (current.isEmpty()) return
        booked = current
        archive.remove(current)
        orderOf(current)?.let { archive.remove(it) }
        links.remove(current)
        resumeAsk = null
        save(ctx)
    }

    /** Сайт подтвердил Buchen. Если уже открыта другая запись, её сканы не трогаем. */
    fun posted(ctx: Context) {
        load(ctx)
        val rec = booked
        booked = ""
        if (rec.isNotEmpty() && current.isNotEmpty() && current != rec) {
            archive.remove(rec)
            save(ctx)
        } else {
            forgetAfterPost(ctx)
            clear(ctx)
        }
    }

    /** Ответ «Продолжить»: старые количества плюс то, что отсканировано уже после открытия. */
    fun resume(ctx: Context) {
        val old = archive.remove(current)
        resumeAsk = null
        if (old != null) {
            val fresh = items.toList()
            items.clear()
            items.addAll(old.items)
            manual.addAll(old.manual)
            fresh.forEach { e ->
                val i = items.indexOfFirst { it.code == e.code }
                if (i < 0) items.add(e)
                else items[i] = items[i].copy(count = items[i].count + e.count - (if (e.code == seeded) 1 else 0))
            }
        }
        seeded = ""
        version++
        save(ctx)
        ScanMarker.remark(ctx, current, markCodes())
    }

    /** Что отметить на сайте: сначала отсканированные, потом отмеченные вручную (по артикулу), кроме уже отсканированных. */
    private fun markCodes(): List<String> {
        val scanned = items.map { it.article.lowercase() }.toSet()
        return items.map { it.code } + manual.filter { it.lowercase() !in scanned }.map { "@A:$it" }
    }

    /** Запись, которую восстанавливаем после обновления страницы: вопрос «Продолжить подсчёт?» по ней не задаётся. */
    var reloadRec by mutableStateOf("")

    /** Обновлённая страница снова показывает запись: продолжаем подсчёт без вопроса и ставим галочки заново. */
    fun restoreAfterReload(ctx: Context, rec: String) {
        open(ctx, rec)
        if (resumeAsk == rec) resume(ctx) else ScanMarker.remark(ctx, rec, markCodes())
    }

    /** Галочку на позиции поставили или сняли пальцем. */
    fun manualMark(ctx: Context, key: String, name: String, on: Boolean) {
        load(ctx)
        val a = key.trim()
        if (current.isEmpty() || a.isEmpty()) return
        if (on && name.isNotBlank()) names[a] = name.trim()
        val changed = if (on) manual.add(a) else manual.remove(a)
        // сняли галочку: не ставить её снова из очереди отметок
        if (!on) ScanMarker.drop(ctx, "@A:$a")
        if (changed) save(ctx)
    }

    /** Текст для вопроса «Продолжить подсчёт?»: что отложено по записи. */
    fun savedSummary(id: String): String {
        val r = archive[id] ?: return ""
        val list = r.manual.joinToString("") { key ->
            val article = key.substringBefore('\u001F')
            val row = key.substringAfter('\u001F', "").toIntOrNull()
            "\n✓ $article" + (if (row != null) " (строка ${row + 1})" else "") + names[key]?.let { " · $it" }.orEmpty()
        }
        return "Отсканировано позиций: ${r.items.size}, отмечено вручную: ${r.manual.size}." + list
    }

    fun hasManual(): Boolean = manual.isNotEmpty()

    /** Номер открытой записи. */
    val openId: String get() = current

    /** Ответ «Новый подсчёт»: старое стираем. */
    fun startNew(ctx: Context) {
        archive.remove(current)
        // «Новый подсчёт»: прежние сканы этого номера забываем везде — и перенесённые из заказа,
        // и связь накладной, и список пропущенных; остаются только сканы, сделанные после открытия
        if (items.removeAll { it.lastAt < openedAt }) version++
        sentToSite.retainAll(items.map { it.code }.toSet())
        if (current.isNotEmpty()) {
            NoteLinks.remove(ctx, current)
            Waiting.forget(ctx, current)
            Skipped.clear(current)
        }
        resumeAsk = null
        seeded = ""
        manual.clear()
        save(ctx)
        // на сайте галочки остаются от прошлого раза: снимаем их, а сделанные уже после открытия сканы отмечаем заново
        ScanMarker.init(ctx)
        ScanMarker.clear()
        CoglasWeb.runJs("window.__cgUncheckRows && window.__cgUncheckRows()") { }
        val rec = current
        if (rec.isNotEmpty() && items.isNotEmpty()) main.postDelayed({
            if (current == rec) ScanMarker.remark(ctx.applicationContext, rec, markCodes())
        }, 4500L)
    }

    /** Скан из поиска пришёл в только что открытую запись. */
    fun seed(code: String) { if (resumeAsk != null) seeded = code.trim() }

    /** Сайт подтвердил Buchen, а окно уже успело закрыться: убираем отложенный подсчёт этой записи. */
    fun forgetAfterPost(ctx: Context) {
        if (current.isEmpty() && System.currentTimeMillis() - lastClosedAt < 10_000L && archive.remove(lastClosed) != null) save(ctx)
    }

    /** «Сбросить сканы» в настройках: всё, включая отложенные подсчёты. */
    fun clearAll(ctx: Context) {
        load(ctx)
        archive.clear()
        clear(ctx)
    }

    fun savedCount(): Int = archive.size

    fun savedItems(id: String): Int = archive[id]?.let { maxOf(it.items.size, it.manual.size) } ?: 0

    /** Один скан кода на странице заказа / накладной. Вызывать в главном потоке. */
    fun record(ctx: Context, code: String) {
        val c = code.trim()
        if (c.isEmpty()) return
        load(ctx)
        if (current == booked) booked = ""   // после Buchen снова сканируют (например, он не прошёл): считаем как обычно
        val i = items.indexOfFirst { it.code == c }
        val now = System.currentTimeMillis()
        if (i >= 0) items[i] = items[i].copy(count = items[i].count + 1, lastAt = now)
        else items.add(ScanEntry(c, "", "", 1, now))
        lastCode = c
        lastAt = now
        version++
        save(ctx)
        // артикул и название берём из каталога приложения (в фоне)
        if (i < 0 || items[i].name.isBlank()) {
            val app = ctx.applicationContext
            Thread {
                try {
                    val p = ProductDb.get(app).findByBarcode(c)
                    if (p != null) main.post { refine(app, c, p.shownArticle, p.name) }
                } catch (e: Exception) {
                }
            }.start()
        }
    }

    /** Артикул и название кода известны из прочитанного списка записи. */
    fun refineCode(ctx: Context, code: String, article: String, name: String) = refine(ctx, code.trim(), article, name)

    /** Сайт нашёл товар: «артикул, название» — уточняем последний отсканированный код (если скан был недавно). */
    fun refineLast(ctx: Context, text: String) {
        if (lastCode.isEmpty() || System.currentTimeMillis() - lastAt > 20000) return
        val m = Regex("^([A-Za-z0-9._\\-]+)\\s*,\\s*(.*)$").find(text.trim()) ?: return
        refine(ctx, lastCode, m.groupValues[1], m.groupValues[2])
    }

    private fun refine(ctx: Context, code: String, article: String, name: String) {
        val i = items.indexOfFirst { it.code == code }
        if (i < 0) return
        val e = items[i]
        val n = e.copy(article = article.ifBlank { e.article }, name = name.ifBlank { e.name })
        if (n != e) {
            items[i] = n
            version++
            save(ctx)
        }
    }

    /** Коды, уже отправленные на сайт в этой партии и принятые им: повторный скан такого кода на сайт не уходит, только считается. */
    private val sentToSite = HashSet<String>()
    /** Номер партии: растёт при закрытии, по нему окно подсчёта отличает новую партию от старой. */
    var batch = 0
        private set

    fun wasSent(code: String): Boolean = sentToSite.contains(code.trim())
    fun markSent(code: String) { sentToSite.add(code.trim()); notTaken.remove(code.trim()) }
    fun unmarkSent(code: String) { sentToSite.remove(code.trim()); notTaken.add(code.trim()) }

    /** Коды, которые сайт не нашёл или не обработал: галочки у них нет. */
    private val notTaken = HashSet<String>()
    fun rejected(code: String): Boolean = notTaken.contains(code.trim())

    /** Buchen, «Сбросить» на сайте или «Очистить»: забываем подсчёт только открытой записи. */
    fun clear(ctx: Context) {
        load(ctx)
        ScanMarker.init(ctx)
        ScanMarker.clear()
        if (current.isNotEmpty()) archive.remove(current)
        resumeAsk = null
        reset()
        save(ctx)
    }

    fun totalScans(): Int = items.sumOf { it.count }
}
