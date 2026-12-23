package ru.storage.app

/*
 * «Ожидание»: правила. Сюда попадает только товар с галочкой, которому в окне подсчёта на сайте не поставилось
 * посчитанное количество (строки нет или число не записалось). Здесь нет ничего от Android: только расчёт.
 */

/** Товар с галочкой. count — сколько посчитано; manual — количество на сайт поставил сам человек. */
data class WaitGoods(
    val article: String, val name: String, val count: Int,
    val mhd: String = "", val waiting: Boolean = false, val manual: Boolean = false,
    val barcode: String = ""
)

/** Партия — один номер Lieferschein (EB…-02). changedAt — когда список ожидания этой партии менялся в последний раз. */
data class WaitBatch(val number: String, val changedAt: Long, val goods: List<WaitGoods>) {
    val waiting: List<WaitGoods> get() = goods.filter { it.waiting }
    val pieces: Int get() = waiting.sumOf { it.count }
}

/** Строка окна сайта: qty == null — числа нет. */
data class WaitRow(val article: String, val name: String, val qty: Int?, val mhd: String)

object WaitLogic {
    private fun norm(s: String) = s.lowercase().filter { !it.isWhitespace() }

    fun key(g: WaitGoods): String = norm(g.article).ifEmpty { "n:" + norm(g.name) }

    private fun rowsOf(g: WaitGoods, rows: List<WaitRow>): List<WaitRow> =
        if (g.article.isNotBlank()) rows.filter { norm(it.article) == norm(g.article) }
        else rows.filter { norm(it.name) == norm(g.name) }

    /** Добавить отмеченные товары к уже известным. Один артикул — одна запись, количество берётся большее. */
    fun merge(old: List<WaitGoods>, ticked: List<WaitGoods>): List<WaitGoods> {
        val out = LinkedHashMap<String, WaitGoods>()
        old.forEach { out[key(it)] = it }
        ticked.filter { it.article.isNotBlank() || it.name.isNotBlank() }.groupBy { key(it) }.forEach { (k, list) ->
            val n = list.sumOf { it.count }
            val prev = out[k]
            out[k] = when {
                prev == null -> list.first().copy(count = n)
                n > prev.count -> prev.copy(count = n, manual = false)
                else -> prev
            }
        }
        return out.values.toList()
    }

    /**
     * Записано ли количество. Посчитано больше одного — на сайте должно стоять именно оно (в одной строке или суммой по палетам).
     * Посчитано один раз — приложение оставляет открытое количество сайта, поэтому достаточно любого числа больше нуля.
     * Если человек поставил количество сам, тоже достаточно любого числа больше нуля.
     */
    private fun written(g: WaitGoods, hit: List<WaitRow>): Boolean {
        val q = hit.mapNotNull { it.qty }
        if (q.none { it > 0 }) return false
        if (g.count <= 1 || g.manual) return true
        return q.sum() == g.count || g.count in q
    }

    private fun mhdOf(g: WaitGoods, hit: List<WaitRow>): String =
        hit.map { it.mhd.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(", ").ifEmpty { g.mhd }

    /** Товары с галочкой, для которых в окне подсчёта нет строки. Пустое окно (не догрузилось) не считается. */
    fun missing(goods: List<WaitGoods>, rows: List<WaitRow>): List<WaitGoods> =
        if (rows.none { it.article.isNotBlank() }) emptyList() else goods.filter { rowsOf(it, rows).isEmpty() }

    /** Нажато «Verarbeiten»: у этих артикулов число записано (его видел и подтвердил человек). */
    fun processed(goods: List<WaitGoods>, rows: List<WaitRow>): List<WaitGoods> = goods.map { g ->
        val hit = rowsOf(g, rows)
        if (hit.any { (it.qty ?: 0) > 0 }) g.copy(waiting = false, manual = true, mhd = mhdOf(g, hit)) else g
    }

    /**
     * canAdd = true — окно подсчёта («Оприходование»): товар может и попасть в список, и уйти из него.
     * canAdd = false — сводка «Приход товара»: только убирает из списка то, что уже записалось.
     */
    fun check(goods: List<WaitGoods>, rows: List<WaitRow>, canAdd: Boolean): List<WaitGoods> {
        // пустое или нечитаемое окно (страница не догрузилась) ничего не меняет
        if (rows.none { it.article.isNotBlank() }) return goods
        return goods.map { g ->
            val hit = rowsOf(g, rows)
            val ok = written(g, hit)
            val waiting = if (canAdd) !ok else g.waiting && !ok
            g.copy(waiting = waiting, mhd = mhdOf(g, hit))
        }
    }

    /** Новые и изменённые партии сверху; партии без ожидающих товаров не показываются. */
    fun visible(all: List<WaitBatch>): List<WaitBatch> = all
        // только накладные вида EB1234567-02; заказы без тире в «Ожидании» не показываются
        .filter { it.waiting.isNotEmpty() && Regex("EB\\d{7}-\\d+").matches(it.number.filter { c -> !c.isWhitespace() }.uppercase()) }.sortedByDescending { it.changedAt }
}
