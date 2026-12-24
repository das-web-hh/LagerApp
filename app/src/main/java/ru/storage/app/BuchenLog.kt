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

    private class Snap(val at: Long, val positions: Int, val pieces: Double, val ref: String, val sender: String = "", val order: String = "", val items: List<ReceiptItem> = emptyList(), val arts: Map<String, String> = emptyMap(), val doc: String = "")

    private class PageItem(val article: String, val name: String, val barcode: String, val qty: Double, val expiry: String)
    @Volatile private var page: List<PageItem> = emptyList()
    @Volatile private var pageAt = 0L

    @Volatile private var pageComplete = false   // прочитаны все страницы списка

    @Volatile private var pageStrict = false     // только позеленевшие после Buchen палеты

    /** Позиции окна (читает hook.js). */
    fun pageItems(json: String) {
        val root = JSONObject(json)
        val a = root.getJSONArray("rows")
        pageComplete = root.optBoolean("complete")
        pageStrict = root.optBoolean("strict")
        val out = ArrayList<PageItem>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            out.add(PageItem(o.optString("article"), o.optString("name"), o.optString("barcode"), parseQ(o.optString("qty")), o.optString("expiry")))
        }
        page = out
        pageAt = System.currentTimeMillis()
    }

    // ---- количества с сайта: то, что стояло в окне приёма при «Verarbeiten» (человек мог изменить число) ----
    @Volatile private var pageDoc = ""   // «EB1234567» открытой при Buchen записи

    fun setPageDoc(doc: String) { pageDoc = doc }

    private fun siteStore(c: Context) = c.applicationContext.getSharedPreferences("site_qty", Context.MODE_PRIVATE)

    /** Нажато «Verarbeiten»: doc — номер накладной (EB1234567-03), rows — [{article,qty,expiry}]. */
    fun processed(c: Context, doc: String, json: String) {
        if (doc.length < 9) return
        val o = JSONObject().put("doc", doc).put("at", System.currentTimeMillis()).put("rows", JSONArray(json))
        siteStore(c).edit().putString(doc.take(9), o.toString()).apply()
    }

    private fun captured(c: Context, base: String): List<PageItem> {
        if (base.isEmpty()) return emptyList()
        val s = siteStore(c).getString(base, null) ?: return emptyList()
        val o = JSONObject(s)
        if (System.currentTimeMillis() - o.optLong("at") > 12L * 60L * 60L * 1000L) return emptyList()
        val a = o.getJSONArray("rows")
        return (0 until a.length()).map { i ->
            val r = a.getJSONObject(i)
            PageItem(r.optString("article"), "", "", parseQ(r.optString("qty")), r.optString("expiry"))
        }.filter { it.article.isNotBlank() && it.qty > 0 }
    }

    /**
     * Количество из приложения (сканы) заменяется количеством с сайта: один скан и «17» на сайте — записывается 17.
     * Главнее числа из окна «Verarbeiten», затем строки страницы при «Buchen»; товары, которых там нет, остаются как были.
     */
    private fun withSiteQty(c: Context, s: Snap): Snap {
        val fresh = System.currentTimeMillis() - pageAt < 60_000L
        val done = captured(c, s.doc)
        val doneArts = done.map { key(it.article).lowercase() }.toSet()
        val site = done + (if (fresh) page.filter { it.qty > 0 && it.article.isNotBlank() && key(it.article).lowercase() !in doneArts } else emptyList())
        if (site.isEmpty()) return s

        val scans = ScanSession.items.toList()
        val scanByArt = scans.filter { it.article.isNotBlank() }.associateBy { key(it.article).lowercase() }
        val codeByArt = HashMap<String, String>()
        try { OrderScan.gtinByArticle().forEach { (a, code) -> codeByArt[key(a).lowercase()] = code } } catch (e: Exception) { }
        scanByArt.forEach { (a, e) -> codeByArt[a] = e.code }
        s.arts.forEach { (code, a) -> codeByArt[key(a).lowercase()] = code }
        val pageByArt = (if (fresh) page else emptyList()).associateBy { key(it.article).lowercase() }

        val used = HashSet<ReceiptItem>()
        val arts = HashMap(s.arts)
        val items = ArrayList<ReceiptItem>()
        site.groupBy { key(it.article).lowercase() to it.expiry.trim() }.forEach { (k, g) ->
            val a = k.first
            val article = g.first().article.trim()
            val code = g.first().barcode.trim().ifBlank { pageByArt[a]?.barcode?.trim().orEmpty() }.ifBlank { codeByArt[a].orEmpty() }
            val name = g.first().name.trim().ifBlank { pageByArt[a]?.name?.trim().orEmpty() }.ifBlank { scanByArt[a]?.name?.trim().orEmpty() }
            // та же позиция в прежнем списке: берём из неё название, срок, брак
            val old = s.items.filter { i ->
                i !in used && ((code.isNotEmpty() && key(i.barcode) == key(code)) || (name.isNotEmpty() && i.name.trim().equals(name, ignoreCase = true)))
            }
            used.addAll(old)
            val prev = old.firstOrNull()
            val title = prev?.name?.trim()?.ifBlank { null } ?: name.ifBlank { article }
            val expiry = k.second.ifBlank { prev?.expiry.orEmpty() }
            val qty = fmtQ(g.sumOf { it.qty })
            items.add(prev?.copy(name = title, qty = qty, expiry = expiry) ?: ReceiptItem("", title, qty, "", "", expiry, code))
            if (code.isNotEmpty()) arts[code] = article
        }
        // позиции, которых в числах сайта нет (например, другая страница списка); сканы без артикула не добавляем, чтобы не задвоить
        val siteArts = site.map { key(it.article).lowercase() }.toSet()
        s.items.filter { it !in used }.forEach { i ->
            val a = key(arts[i.barcode.trim()] ?: scans.firstOrNull { it.code == i.barcode.trim() }?.article.orEmpty()).lowercase()
            if (a.isNotEmpty() && a !in siteArts) items.add(i)
        }
        return Snap(s.at, items.size, items.sumOf { parseQ(it.qty) }, s.ref, s.sender, s.order, items, arts, s.doc)
    }

    /**
     * Записываются только товары окна (все страницы): сколько их там, столько и принимаем.
     * Сканы и окно приёма лишь дополняют штрих-код, название и брак. Если окно прочитано не полностью — null.
     */
    private fun onlyWindow(c: Context, s: Snap): Snap? {
        val rows = page
        if (!pageComplete || rows.isEmpty() || System.currentTimeMillis() - pageAt >= 60_000L) return null
        val done = (if (pageStrict) emptyList() else captured(c, s.doc)).groupBy { key(it.article).lowercase() }
        val scans = ScanSession.items.toList()
        val codeByArt = HashMap<String, String>()
        try { OrderScan.gtinByArticle().forEach { (a, code) -> codeByArt[key(a).lowercase()] = code } } catch (e: Exception) { }
        scans.filter { it.article.isNotBlank() }.forEach { codeByArt[key(it.article).lowercase()] = it.code }
        s.arts.forEach { (code, a) -> codeByArt[key(a).lowercase()] = code }

        val arts = HashMap<String, String>()
        val items = ArrayList<ReceiptItem>()
        val used = HashSet<ReceiptItem>()
        rows.groupBy { key(it.article).lowercase().ifBlank { it.barcode.ifBlank { it.name.lowercase() } } }.forEach { (a, shown) ->
            val first = shown.first()
            // числа из «Verarbeiten» главнее, но только для товаров, которые есть в окне
            (done[a] ?: shown).groupBy { it.expiry.trim() }.forEach { (exp, g) ->
                val qty = g.sumOf { it.qty }
                if (qty <= 0) {
                    if (pageStrict) return@forEach   // непринятые палеты из сканов не добавляем
                    return null
                }
                val code = first.barcode.trim().ifBlank { codeByArt[a].orEmpty() }
                val name = first.name.trim().ifBlank { first.article }
                val prev = s.items.firstOrNull { i ->
                    i !in used && ((code.isNotEmpty() && key(i.barcode) == key(code)) || i.name.trim().equals(name, ignoreCase = true))
                }
                if (prev != null) used.add(prev)
                val expiry = exp.ifBlank { first.expiry.trim() }
                items.add(prev?.copy(qty = fmtQ(qty), expiry = expiry) ?: ReceiptItem("", name, fmtQ(qty), "", "", expiry, code))
                if (code.isNotEmpty()) arts[code] = first.article.trim()
            }
        }
        return Snap(s.at, items.size, items.sumOf { parseQ(it.qty) }, s.ref, s.sender, s.order, items, arts, s.doc)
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
        return Snap(System.currentTimeMillis(), pos, pcs, ref, sender, order, items, arts, pageDoc)
    }

    /** Нажата кнопка «Провести» / Buchen: запоминаем, сколько товаров в партии. Главный поток. */
    fun snapshot(ctx: Context?, pageRows: Int) {
        snap = try {
            val m = measure(pageRows)
            if (ctx == null) m else try { onlyWindow(ctx, m) ?: withSiteQty(ctx, m) } catch (e: Exception) { m }
        } catch (e: Exception) { null }
    }

    /** Сайт показал зелёное «накладная проведена»: записываем. Главный поток. */
    fun posted(ctx: Context, pageText: String) {
        val now = System.currentTimeMillis()
        if (now - lastPostedAt < 8000L) return
        lastPostedAt = now
        val s = snap?.takeIf { now - it.at < SNAP_TTL } ?: try { withSiteQty(ctx, measure(0)) } catch (e: Exception) { null }
        snap = null
        s?.doc?.takeIf { it.isNotEmpty() }?.let { siteStore(ctx).edit().remove(it).apply() }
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
