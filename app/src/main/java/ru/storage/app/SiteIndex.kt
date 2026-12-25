package ru.storage.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/*
 * Заказ (Bestellung) или накладная (Lieferschein), открытые на сайте: приложение читает ВСЕ их позиции в фоне
 * (сайт показывает не больше 50 на странице, приложение берёт по 100 за запрос, все страницы подряд).
 * По этому списку скан находится сразу, без фильтра сайта: приложение показывает «Нашли», считает сканы,
 * а галочку на сайте ставит потом, в фоне, как и раньше.
 * Всё происходит в главном потоке (карты меняются и читаются только там).
 */
class IndexedPos(val article: String, val name: String, val gtin: String, val qty: Double)

class SiteIndexHit(val article: String, val name: String, val positions: Int)

object SiteIndex {
    private const val MAX_POS = 3000
    private const val FRESH_MS = 10 * 60 * 1000L
    private const val RETRY_MS = 20 * 1000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val main = Handler(Looper.getMainLooper())

    /** "orders" или "notes" и номер (Id) записи, чьи позиции прочитаны / читаются. */
    var kind = ""
        private set
    var id = 0L
        private set
    var ready = false
        private set
    var loading = false
        private set
    var total = 0
        private set

    private var loadedAt = 0L
    private var failedAt = 0L
    private var job: Job? = null
    private var byGtin = HashMap<String, MutableList<IndexedPos>>()
    private var byArticle = HashMap<String, MutableList<IndexedPos>>()

    /** Коды, которые приложение уже показало найденными по списку: вердикт сайта про них молчит (звук был). */
    private val quietCodes = HashSet<String>()

    fun takeQuiet(code: String): Boolean = quietCodes.remove(code.trim())
    fun markQuiet(code: String) { quietCodes.add(code.trim()) }

    private fun normG(x: String) = x.trim().trimStart('0')
    private fun normA(x: String) = x.trim().lowercase()

    /** Штрихкод товара по артикулу из прочитанного списка записи; пусто — не знаем. */
    fun gtinOf(article: String): String =
        byArticle[normA(article)]?.firstOrNull { it.gtin.isNotBlank() }?.gtin.orEmpty()

    /** Страница приложения («order» / «note» из scanctx.js) совпадает с прочитанной записью. */
    fun matches(pageKind: String): Boolean =
        ready && ((pageKind == "order" && kind == "orders") || (pageKind == "note" && kind == "notes"))

    /** Сайт открыл запись (первый запрос её позиций). Повторные запросы сайта (фильтр, другая страница) ничего не перечитывают. */
    fun opened(k: String, recId: Long) {
        val now = System.currentTimeMillis()
        val same = k == kind && recId == id
        if (same && (loading || (ready && now - loadedAt < FRESH_MS))) return
        if (same && !ready && now - failedAt < RETRY_MS) return
        if (!same) {
            ready = false
            byGtin = HashMap()
            byArticle = HashMap()
            quietCodes.clear()
            total = 0
        }
        kind = k
        id = recId
        load(k, recId)
    }

    private fun artOf(p: JSONObject): JSONObject? =
        p.optJSONObject("Calculated")?.optJSONObject("Article") ?: p.optJSONObject("Article")

    private fun load(k: String, recId: Long) {
        job?.cancel()
        loading = true
        job = scope.launch {
            try {
                val base = if (k == "orders") "GoodsInOrder.Forms.GoodsInOrder.LayoutItems" else "DeliveryNote.Forms.DeliveryNote.LayoutItems"
                val all = ArrayList<JSONObject>()
                var skip = 0
                var tot = 0
                while (skip < MAX_POS) {
                    val sr = JSONObject()
                        .put("SortConfigurationKey", if (k == "orders") "GoodsInOrder.SortConfigurations.Number" else JSONObject.NULL)
                        .put("PropertyFilters", JSONArray())
                        .put("InvertSorting", false)
                        .put("CancelSearchRequestIfAbortedByClient", true)
                        .put("Skip", skip)
                        .put("Top", 100)
                    val body = JSONObject().put("SearchRequest", sr).put("ParentId", recId)
                    if (k == "orders") body.put("AddOverdeliveryWarning", true).put("AddSinglePartRequirements", true).put("AddStockQualificationsRequiredFields", true)
                    val txt = CoglasData.call("$base.Positions.Actions.Search", body.toString(), retry = true)
                    val got = withContext(Dispatchers.Default) {
                        val pr = JSONObject(txt).optJSONObject("PageResult")
                        val arr = pr?.optJSONArray("Items")
                        tot = pr?.optInt("Total") ?: 0
                        var n = 0
                        if (arr != null) for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { all.add(it); n++ }
                        n
                    }
                    skip += got
                    if (got <= 0 || skip >= tot) break
                }
                // пока читали, на сайте могли открыть другую запись
                if (k != kind || recId != id) return@launch
                val g = HashMap<String, MutableList<IndexedPos>>()
                val a = HashMap<String, MutableList<IndexedPos>>()
                all.forEach { p ->
                    val art = artOf(p)
                    val pos = IndexedPos(
                        art?.optString("Number").orEmpty().trim(),
                        art?.optString("Name").orEmpty().trim(),
                        art?.optString("GTIN").orEmpty().trim(),
                        if (p.has("Quantity") && !p.isNull("Quantity")) p.optDouble("Quantity") else 0.0
                    )
                    if (pos.gtin.isNotEmpty()) g.getOrPut(normG(pos.gtin)) { ArrayList() }.add(pos)
                    if (pos.article.isNotEmpty()) a.getOrPut(normA(pos.article)) { ArrayList() }.add(pos)
                }
                byGtin = g
                byArticle = a
                total = all.size
                loadedAt = System.currentTimeMillis()
                ready = true
                try { CoglasWeb.siteToast("Прочитано позиций: ${all.size}") } catch (e: Exception) { }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                // не вышло (нет входа, сеть): всё работает как раньше, через сайт
                failedAt = System.currentTimeMillis()
                if (k == kind && recId == id) ready = false
            } finally {
                if (k == kind && recId == id) loading = false
            }
        }
    }

    private fun hit(list: List<IndexedPos>?): SiteIndexHit? {
        val f = list?.firstOrNull() ?: return null
        return SiteIndexHit(f.article, f.name, list.size)
    }

    private fun byArticleKey(article: String): SiteIndexHit? =
        if (article.isBlank()) null else hit(byArticle[normA(article)])

    /**
     * Ищет код среди позиций открытой записи: GTIN (ведущие нули не важны), «@A:артикул», потом артикул товара из каталога
     * приложения по этому штрихкоду. Ответ приходит в главном потоке. null — в записи такого товара нет (или список не прочитан).
     */
    fun lookup(ctx: Context, code: String, cb: (SiteIndexHit?) -> Unit) {
        if (!ready) { cb(null); return }
        val c = code.trim()
        if (c.startsWith("@A:")) { cb(byArticleKey(c.substring(3).substringBefore('\u001F'))); return }
        if (c.isNotEmpty() && c.all { it.isDigit() }) {
            val h = hit(byGtin[normG(c)])
            if (h != null) { cb(h); return }
        }
        val app = ctx.applicationContext
        Thread {
            val arts = try {
                val p = ProductDb.get(app).findByBarcode(c)
                if (p == null) emptyList() else listOf(p.shownArticle, p.webArticle, p.article)
            } catch (e: Exception) { emptyList() }
            main.post {
                var h: SiteIndexHit? = null
                for (a in arts) { h = byArticleKey(a); if (h != null) break }
                cb(h)
            }
        }.start()
    }
}
