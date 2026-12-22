package ru.storage.app

import android.content.Context
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/*
 * «Провести» (Buchen) на сайте Coglas: сколько позиций и штук было в партии в момент нажатия.
 * При нажатии кнопки приложение запоминает цифры (снимок), а когда сайт показывает зелёное уведомление об успехе
 * (по-немецки «gebucht» или по-русски «проведено») — записывает их в журнал приложения и в файл buchen_log.json.
 * Если Buchen не удался (красное уведомление) — ничего не пишется.
 */
object BuchenLog {
    private const val MAX = 300
    private const val SNAP_TTL = 10L * 60L * 1000L

    private class Snap(val at: Long, val positions: Int, val pieces: Double, val ref: String, val sender: String = "", val order: String = "", val items: List<ReceiptItem> = emptyList(), val arts: Map<String, String> = emptyMap())

    private class PageItem(val article: String, val name: String, val barcode: String, val qty: Double, val expiry: String)
    @Volatile private var page: List<PageItem> = emptyList()
    @Volatile private var pageAt = 0L

    /** Позиции со страницы сайта (читает hook.js в момент нажатия «Провести»). */
    fun pageItems(json: String) {
        val a = JSONArray(json)
        val out = ArrayList<PageItem>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            out.add(PageItem(o.optString("article"), o.optString("name"), o.optString("barcode"), parseQ(o.optString("qty")), o.optString("expiry")))
        }
        page = out
        pageAt = System.currentTimeMillis()
    }

    @Volatile private var snap: Snap? = null
    private var lastPostedAt = 0L

    private fun file(c: Context) = File(c.applicationContext.filesDir, "buchen_log.json")

    private fun measure(pageRows: Int): Snap {
        var pos = 0
        var pcs = 0.0
        var ref = ""
        var sender = ""
        var order = ""
        var items: List<ReceiptItem> = emptyList()
        val arts = HashMap<String, String>()   // штрих-код → артикул из окна приёма
        val job = CoglasAuto.lastJob
        if (job != null) {
            sender = job.supplier.trim()
            order = job.orderNumber.trim()
            // что приняли: название, количество, срок годности, штрих-код (одинаковые строки складываются)
            items = job.rows.filter { parseQ(it.fact) > 0 }.groupBy { Triple(it.name.trim().lowercase(), it.expiry.trim(), it.barcode.trim()) }.map { (_, g) ->
                val f = g.first()
                ReceiptItem(f.productId, f.name.trim().ifBlank { f.barcode.trim() }, fmtQ(g.sumOf { parseQ(it.fact) }), "", fmtQ(g.sumOf { parseQ(it.defect) }).takeIf { g.sumOf { x -> parseQ(x.defect) } > 0 }.orEmpty(), f.expiry.trim(), f.barcode.trim())
            }
            job.rows.forEach { if (it.barcode.isNotBlank() && it.article.isNotBlank()) arts[it.barcode.trim()] = it.article.trim() }
            val counted = job.rows.filter { parseQ(it.fact) > 0 }
            pos = counted.size
            pcs = counted.sumOf { parseQ(it.fact) }
            ref = job.orderNumber.trim()
            if (job.waybill.isNotBlank()) ref = (if (ref.isEmpty()) "" else "$ref / ") + job.waybill.trim()
        }
        if (pos == 0 && ScanSession.items.isNotEmpty()) {
            pos = ScanSession.items.size
            pcs = ScanSession.totalScans().toDouble()
            items = ScanSession.items.toList().map { ReceiptItem("", it.name.trim().ifBlank { it.code }, it.count.toString(), "", "", "", it.code) }
        }
        // «Приход товара» в приложении (окна «Заказы» / «Накладные»): артикул, название, количество и срок годности с сайта; GTIN — из сканов
        if (pos == 0) {
            val gt = try { OrderScan.gtinByArticle() } catch (e: Exception) { emptyMap() }
            val rs = OrderRecv.items.toList().filter { parseQ(it.qty) > 0 }
            if (rs.isNotEmpty()) {
                items = rs.groupBy { Triple(it.article.trim().lowercase(), it.mhd.trim(), it.name.trim().lowercase()) }.map { (_, g) ->
                    val f = g.first()
                    ReceiptItem("", f.name.trim().ifBlank { f.article }, fmtQ(g.sumOf { parseQ(it.qty) }), "", "", f.mhd.trim(), gt[f.article.trim().lowercase()].orEmpty())
                }
                rs.forEach { r -> val c = gt[r.article.trim().lowercase()].orEmpty(); if (c.isNotBlank() && r.article.isNotBlank()) arts[c] = r.article.trim() }
                pos = items.size
                pcs = rs.sumOf { parseQ(it.qty) }
            }
        }
        // окно приёма ничего не дало — берём позиции, которые показывала страница сайта при «Провести»
        if (pos == 0 && System.currentTimeMillis() - pageAt < SNAP_TTL) {
            val ps = page.filter { it.qty > 0 }
            if (ps.isNotEmpty()) {
                items = ps.groupBy { Triple(it.name.trim().lowercase(), it.expiry.trim(), it.barcode.trim()) }.map { (_, g) ->
                    val f = g.first()
                    ReceiptItem("", f.name.trim().ifBlank { f.barcode.trim().ifBlank { f.article } }, fmtQ(g.sumOf { it.qty }), "", "", f.expiry.trim(), f.barcode.trim())
                }
                ps.forEach { if (it.barcode.isNotBlank() && it.article.isNotBlank()) arts[it.barcode.trim()] = it.article.trim() }
                pos = items.size
                pcs = ps.sumOf { it.qty }
            }
        }
        if (pos == 0 && pageRows > 0) pos = pageRows
        return Snap(System.currentTimeMillis(), pos, pcs, ref, sender, order, items, arts)
    }

    /** Нажата кнопка «Провести» / Buchen: запоминаем, сколько товаров в партии. Главный поток. */
    fun snapshot(pageRows: Int) {
        snap = try { measure(pageRows) } catch (e: Exception) { null }
    }

    /** Сайт показал зелёное «накладная проведена»: записываем. Главный поток. */
    fun posted(ctx: Context, pageText: String) {
        val now = System.currentTimeMillis()
        if (now - lastPostedAt < 8000L) return
        lastPostedAt = now
        val s = snap?.takeIf { now - it.at < SNAP_TTL } ?: try { measure(0) } catch (e: Exception) { null }
        snap = null
        CoglasAuto.lastJob = null
        val app = ctx.applicationContext
        val pos = s?.positions ?: 0
        val pcs = s?.pieces ?: 0.0
        val ref = s?.ref.orEmpty()
        val text = "Проведено (Buchen): " + pos + " поз." + (if (pcs > 0) ", " + fmtQ(pcs) + " шт" else "") +
            (if (ref.isNotEmpty()) " · $ref" else "")
        try { Journal.log("Приём", text) } catch (e: Exception) { }
        Thread {
            synchronized(this) {
                try {
                    val f = file(app)
                    val a = try { if (f.exists()) JSONArray(f.readText(Charsets.UTF_8)) else JSONArray() } catch (e: Exception) { JSONArray() }
                    a.put(JSONObject().put("at", now).put("positions", pos).put("pieces", pcs).put("ref", ref).put("site", pageText.take(120)))
                    val out = JSONArray()
                    for (i in maxOf(0, a.length() - MAX) until a.length()) out.put(a.get(i))
                    f.writeText(out.toString(), Charsets.UTF_8)
                } catch (e: Exception) {
                }
            }
        }.start()
        // товары партии сразу попадают в историю приёмов (и в базу); повторное «проведено» того же заказа в тот же день не дублирует запись
        val its = s?.items.orEmpty()
        if (its.isNotEmpty()) {
            val sender = s?.sender.orEmpty()
            val order = s?.order.orEmpty()
            val arts = s?.arts.orEmpty()
            Thread {
                try {
                    val db = ProductDb.get(app)
                    // новый товар сразу попадает в каталог с названием, штрих-кодом и артикулом — тогда его находит главный поиск
                    its.forEach { i ->
                        val code = i.barcode.trim()
                        val art = arts[code].orEmpty()
                        val p = (if (code.isNotEmpty()) db.findByBarcode(code) else null) ?: db.findByName(i.name.trim())
                        if (p == null && i.name.isNotBlank()) {
                            Cloud.saveProduct(db, Product(id = java.util.UUID.randomUUID().toString(), name = i.name.trim(), article = art, barcode = code, weight = "", unit = "", pack = "", manufacturer = "", photos = emptyList(), updatedAt = now), source = "receipt")
                        } else if (p != null && art.isNotEmpty() && p.article.isBlank() && p.webArticle.isBlank()) {
                            Cloud.saveProduct(db, p.copy(article = art), log = false)
                        }
                    }
                    val day = ScanLog.dayKey(now)
                    val id = "site-" + (if (order.isNotBlank()) order else ref).ifBlank { now.toString() }.replace(Regex("[^A-Za-z0-9А-Яа-я_-]"), "") + "-" + day +
                        "-" + Integer.toHexString((Session.login + its.joinToString { it.name + "|" + it.qty + "|" + it.expiry }).hashCode())
                    Cloud.saveReceipt(
                        db,
                        Receipt(id = id, sender = sender, orderNo = order, receivedAt = now, receiver = Session.displayName, items = its, photos = emptyList(), invoices = emptyList(), updatedAt = now),
                        auto = true
                    )
                } catch (e: Exception) {
                }
            }.start()
        }
        // те же товары — в сегодняшний сеанс «Приём товаров»
        if (its.isNotEmpty()) try { addToToday(app, its, s?.arts.orEmpty()) } catch (e: Exception) { }
        try { Toast.makeText(app, "Записано: $pos поз." + (if (pcs > 0) ", " + fmtQ(pcs) + " шт" else ""), Toast.LENGTH_SHORT).show() } catch (e: Exception) { }
    }

    private fun key(code: String) = code.trim().trimStart('0')

    /**
     * Проведённые («Buchen») товары попадают в сегодняшний сеанс «Приём товаров» (его создаём, если ещё нет).
     * Такой товар уже есть в сеансе с тем же сроком годности: если посчитано не меньше — не трогаем, если меньше — ставим проведённое количество.
     */
    private fun addToToday(app: Context, its: List<ReceiptItem>, arts: Map<String, String>) {
        val sess = ManualHolder.today(app)
        if (sess.receiver.isBlank()) sess.receiver = Session.displayName   // чтобы было видно, кто принял
        for (i in its) {
            val q = parseQ(i.qty)
            if (q <= 0) continue
            val code = i.barcode.trim()
            val name = i.name.trim()
            val exp = i.expiry.trim()
            val same = sess.rows.toList().filter { r ->
                r.expiry.trim() == exp && ((code.isNotEmpty() && key(r.barcode) == key(code)) || (name.isNotEmpty() && r.name.trim().equals(name, ignoreCase = true)))
            }
            if (same.isNotEmpty()) {
                val have = same.sumOf { parseQ(it.fact) }
                if (have < q) same.first().fact = fmtQ(parseQ(same.first().fact) + (q - have))
                continue
            }
            val row = ItemRow(name.ifBlank { code }, "", extra = true, productId = i.productId)
            row.barcode = code
            row.article = arts[code].orEmpty()
            row.fact = fmtQ(q)
            row.expiry = exp
            sess.rows.add(row)
        }
    }
}
