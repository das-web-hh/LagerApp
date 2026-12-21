package ru.storage.app

/** Один товар из «Приёма вручную» в результатах главного поиска: сколько и когда принято по дням. */
class ManualDay(val day: String, val times: String, val qty: Double)

class ManualHit(
    val key: String, val name: String, val article: String, val barcode: String,
    val total: Double, val days: List<ManualDay>, val last: Long,
    /** открытый сеанс сегодняшнего дня с этим товаром (тап открывает его) */
    val sessionId: String?
)

/**
 * Поиск по «Приёму вручную» для главного окна: открытые сеансы телефона (названия, артикулы, штрих-коды строк)
 * и весь журнал сканов в базе. Ищет по штрих-коду, артикулу и словам названия.
 */
object ManualSearch {
    suspend fun search(query: String, catalogCodes: Set<String>, catalogArticles: Set<String>): List<ManualHit> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val local = ManualHolder.sessions.toList()
        val ql = q.lowercase()
        val words = ql.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val qa = ScanLog.normArt(q)
        val qDigits = q.all { it.isDigit() }
        val codes = HashSet<String>()
        catalogCodes.forEach { codes.add(ManualPlan.zeroless(it)) }
        if (qDigits && q.length >= 8) codes.add(ManualPlan.zeroless(q))
        val arts = HashSet<String>()
        catalogArticles.map { ScanLog.normArt(it) }.filter { it.length >= 3 }.forEach { arts.add(it) }
        if (qa.length >= 3) arts.add(qa)
        val term = words.filter { it.length >= 3 }.maxByOrNull { it.length }.orEmpty()

        fun match(e: ScanEvent): Boolean {
            if (e.code.isNotBlank()) {
                val z = ManualPlan.zeroless(e.code)
                if (z in codes || (qDigits && q.length >= 4 && e.code.contains(q))) return true
            }
            val ea = ScanLog.normArt(e.article)
            if (ea.isNotEmpty() && (ea in arts || (qa.length >= 3 && ea.contains(qa)))) return true
            if (words.isNotEmpty()) {
                val hay = (e.name + " " + e.article + " " + e.code).lowercase()
                if (words.all { hay.contains(it) }) return true
            }
            return false
        }

        val events = ScanLog.findAny(local, codes, arts, term, ::match)
        if (events.isEmpty()) return emptyList()
        // имена и артикулы, которых не было в момент скана, — из строк открытых сеансов
        val rowInfo = HashMap<String, ItemRow>()
        for (s in local) for (r in s.rows.toList()) if (!ManualPlan.isPlaceholder(r.name)) rowInfo.putIfAbsent(ScanLog.keyOf(r), r)
        val today = ScanLog.dayKey(System.currentTimeMillis())
        val out = ArrayList<ManualHit>()
        for ((k, list) in events.groupBy { ScanLog.keyOf(it) }) {
            val row = rowInfo[k]
            val name = list.map { it.name }.firstOrNull { it.isNotBlank() } ?: row?.name?.trim().orEmpty()
            val article = list.map { it.article }.firstOrNull { it.isNotBlank() } ?: row?.article?.trim().orEmpty()
            val code = list.map { it.code }.firstOrNull { it.isNotBlank() } ?: row?.barcode?.trim().orEmpty()
            val days = list.groupBy { ScanLog.dayKey(it.t) }.entries.sortedByDescending { it.key }
                .map { (d, l) -> ManualDay(d, ScanLog.timeText(l), l.sumOf { it.n }) }
            val sid = local.firstOrNull { s -> !s.removed && ScanLog.dayKey(s.createdAt) == today && s.rows.any { ScanLog.keyOf(it) == k } }?.id
            out.add(ManualHit(k, name, article, code, list.sumOf { it.n }, days, list.maxOf { it.t }, sid))
        }
        return out.sortedByDescending { it.last }.take(50)
    }
}

/**
 * Незавершённые сеансы «Приёма вручную» как приёмки — чтобы «Инфо» и Главная считали принятое сразу, не дожидаясь «Сохранить приём».
 * После сохранения сеанс исчезает из списка, а приёмка попадает в базу — один раз, без двойного счёта.
 */
object ManualLive {
    const val PREFIX = "manual:"

    fun isLive(id: String) = id.startsWith(PREFIX)
    fun sessionId(id: String) = id.removePrefix(PREFIX)

    /** Идущие сеансы + сохранённые приёмки: автосохранённый приём (id сеанса) не считается дважды — берётся живой. */
    fun merge(live: List<Receipt>, saved: List<Receipt>): List<Receipt> =
        live + saved.filter { r -> live.none { it.id == PREFIX + r.id } }

    /** Приёмка сеанса для базы (автосохранение): id = id сеанса; null — считать нечего. */
    fun autoReceipt(s: ManualSession): Receipt? {
        fun q(x: String) = normalizeQty(x).ifEmpty { "0" }
        val items = s.rows.toList()
            .filter { (normalizeQty(it.fact).toDoubleOrNull() ?: 0.0) > 0.0 || (normalizeQty(it.defect).toDoubleOrNull() ?: 0.0) > 0.0 }
            .map {
                ReceiptItem(
                    it.productId, it.name.trim().let { n -> if (ManualPlan.isPlaceholder(n)) it.barcode.trim() else n }, q(it.fact),
                    if (it.extra) "" else q(it.qty),
                    normalizeQty(it.defect).let { dft -> if ((dft.toDoubleOrNull() ?: 0.0) > 0.0) dft else "" },
                    it.expiry.trim(), it.barcode.trim()
                )
            }
        if (items.isEmpty()) return null
        return Receipt(
            id = s.id, sender = s.sender.trim(), orderNo = s.order.trim(), receivedAt = s.metaAt ?: s.createdAt,
            receiver = s.receiver, items = items, photos = s.rows.flatMap { it.defectPhotos }.distinct(), invoices = emptyList(),
            updatedAt = System.currentTimeMillis(), stamp = s.stamp
        )
    }

    fun receipts(): List<Receipt> {
        val out = ArrayList<Receipt>()
        for (s in ManualHolder.sessions.toList()) {
            if (s.removed) continue
            fun q(x: String) = normalizeQty(x).ifEmpty { "0" }
            val items = s.rows.toList()
                .filter { (normalizeQty(it.fact).toDoubleOrNull() ?: 0.0) > 0.0 || (normalizeQty(it.defect).toDoubleOrNull() ?: 0.0) > 0.0 }
                .map {
                    ReceiptItem(
                        it.productId, it.name.trim().let { n -> if (ManualPlan.isPlaceholder(n)) it.barcode.trim() else n }, q(it.fact),
                        if (it.extra) "" else q(it.qty),
                        normalizeQty(it.defect).let { dft -> if ((dft.toDoubleOrNull() ?: 0.0) > 0.0) dft else "" },
                        it.expiry.trim(), it.barcode.trim()
                    )
                }
            if (items.isEmpty()) continue
            val at = s.counter.scans.maxOfOrNull { it.t } ?: s.createdAt
            out.add(
                Receipt(
                    id = PREFIX + s.id, sender = s.sender.ifBlank { if (ScanLog.dayKey(s.createdAt) == ScanLog.dayKey(System.currentTimeMillis())) "Приём товаров (идёт)" else "Приём товаров" }, orderNo = s.order, receivedAt = at,
                    receiver = s.receiver, items = items, photos = emptyList(), invoices = emptyList(), updatedAt = at, stamp = s.stamp
                )
            )
        }
        return out
    }
}
