package ru.storage.app

import java.util.Locale
import kotlin.math.abs

/**
 * Поиск «того же товара» под другой записью названия: совпадают вес/объём одной упаковки, вид упаковки
 * и название (без производителя, веса и слов-упаковок) — полностью или с небольшими отличиями.
 * Производитель/отправитель не учитывается: тот же товар от другой фирмы получает тот же штрих-код.
 */
object ProductMatch {
    /** Не меньше такой похожести названий (при совпавшем весе и упаковке) считаем товар тем же. */
    const val THRESHOLD = 0.7

    /**
     * tokens — слова названия без производителя; all — все слова (производитель тоже), brand — производитель (нижний регистр).
     * all и brand нужны, чтобы «AG Kraftpaket» и «AGROBS Kraftpaket» узнавались как один товар.
     */
    class Sig(
        val tokens: List<String>,
        val size: String?,
        val pack: String,
        val all: List<String> = emptyList(),
        val brand: String = ""
    )

    private val SIZE = Regex("(\\d+(?:[.,]\\d+)?)\\s*(kg|ml|mg|g|lt|ltr|liter|l|t|кг|мл|мг|г|л|т)(?![\\p{L}])", RegexOption.IGNORE_CASE)
    private val SPLIT = Regex("[^\\p{L}\\p{N}]+")
    private val PACKWORDS = setOf(
        "sack", "säcke", "sacke", "sak", "eimer", "flasche", "fla", "bottle", "dose", "tin", "kanister", "kan",
        "karton", "beutel", "tüte", "tute", "ballen", "tube", "tubus", "packung", "pack"
    )

    /** Вес/объём одной упаковки в базовых единицах (граммы, миллилитры, штуки); null — размера нет. */
    private fun canonSize(size: String, unitRu: String): String? {
        val v = size.replace(',', '.').toDoubleOrNull() ?: return null
        val (k, mul) = when (unitRu.trim().lowercase()) {
            "кг" -> "m" to 1000.0
            "г" -> "m" to 1.0
            "т" -> "m" to 1_000_000.0
            "л" -> "v" to 1000.0
            "мл" -> "v" to 1.0
            "шт" -> "p" to 1.0
            else -> return null
        }
        return k + String.format(Locale.ROOT, "%.3f", v * mul)
    }

    private fun rawTokens(name: String): List<String> =
        SIZE.replace(name.lowercase(), " ").split(SPLIT)
            .filter { it.length >= 2 && it !in PACKWORDS }
            .distinct() // «Galopp … Beutel Galopp»: повторное слово не должно ронять похожесть

    private fun tokens(name: String, manufacturer: String): List<String> {
        val man = manufacturer.trim().lowercase()
        return rawTokens(name).filter { it != man }
    }

    /** Подпись строки накладной; parts — разбор названия (если уже есть), иначе разбираем на телефоне. */
    fun sigOf(name: String, parts: ProductParts?): Sig {
        val p = parts ?: ProductParse.parseLocal(listOf(name)).firstOrNull()
        val man = (p?.manufacturer ?: "").trim().lowercase()
        return Sig(
            tokens = tokens(name, man),
            size = if (p == null) null else canonSize(p.size, p.unit),
            pack = p?.pack ?: "",
            all = rawTokens(name),
            brand = man
        )
    }

    /** Подпись карточки каталога: вес/единица/упаковка из полей, а если они пустые — из названия. */
    fun sigOfProduct(p: Product): Sig {
        val local = ProductParse.parseLocal(listOf(p.name)).firstOrNull()
        val hasFields = p.weight.isNotBlank() && p.unit.isNotBlank()
        val size = if (hasFields) canonSize(p.weight, p.unit) else local?.let { canonSize(it.size, it.unit) }
        val pack = p.pack.ifBlank { local?.pack ?: "" }
        val man = p.manufacturer.ifBlank { local?.manufacturer ?: "" }.trim().lowercase()
        return Sig(tokens(p.name, man), size, pack, rawTokens(p.name), man)
    }

    private fun lev1(a: String, b: String): Boolean {
        if (a == b) return true
        if (a.length < 5 || b.length < 5 || abs(a.length - b.length) > 1) return false
        // расстояние Левенштейна не больше 1
        var i = 0
        while (i < a.length && i < b.length && a[i] == b[i]) i++
        return when {
            a.length == b.length -> a.substring(i + 1) == b.substring(i + 1)
            a.length > b.length -> a.substring(i + 1) == b.substring(i)
            else -> a.substring(i) == b.substring(i + 1)
        }
    }

    private fun nameSim(a: List<String>, b: List<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val pool = b.toMutableList()
        var hit = 0
        for (t in a) {
            val j = pool.indexOfFirst { lev1(t, it) }
            if (j >= 0) { hit++; pool.removeAt(j) }
        }
        return hit.toDouble() / (a.size + b.size - hit)
    }

    /** 0 — не тот же товар; иначе похожесть названий (1.0 — одинаковые). */
    fun score(a: Sig, b: Sig): Double {
        if (a.size != b.size) return 0.0 // вес/объём упаковки должен совпасть (оба без размера тоже подходит)
        if (a.pack.isNotEmpty() && b.pack.isNotEmpty() && a.pack != b.pack) return 0.0
        val sim = nameSim(a.tokens, b.tokens)
        // без размера в названиях достаточно только почти одинаковых названий
        val need = if (a.size == null) 0.9 else THRESHOLD
        return if (sim >= need) sim else 0.0
    }

    /** Короткое имя производителя — начало длинного (не короче двух букв): «ag» ≈ «agrobs». */
    fun brandAlias(x: String, y: String): Boolean {
        if (x == y) return true
        val (s, l) = if (x.length <= y.length) x to y else y to x
        return s.length >= 2 && l.startsWith(s)
    }

    /**
     * Как score, но с учётом того, что у одной карточки производитель записан отдельным полем (и убран из слов названия),
     * а у другой — просто первым словом названия («AGROBS Kraftpaket 20 kg» и «AG Kraftpaket 20kg»).
     * Первое слово (или производитель) убирается с обеих сторон, только если оно похоже на производителя другой карточки:
     * указан явно или короткое имя (до 4 букв) — иначе «Mineral Pellets» склеилось бы с «Mineralfutter Pellets».
     */
    fun scoreBrandAware(a: Sig, b: Sig): Double {
        val direct = score(a, b)
        if (direct > 0.0) return direct
        if (a.all.isEmpty() || b.all.isEmpty()) return 0.0
        val declared = a.brand.isNotEmpty() || b.brand.isNotEmpty()
        fun brandsOf(s: Sig): List<String> = listOf(s.brand, s.all.first()).filter { it.isNotEmpty() }
        fun strip(s: Sig, others: List<String>): List<String> = s.all.filterIndexed { i, t ->
            val brandPlace = i == 0 || t == s.brand
            val hit = brandPlace && others.any { o -> brandAlias(t, o) && (declared || minOf(t.length, o.length) <= 4) }
            !hit
        }
        val ta = strip(a, brandsOf(b))
        val tb = strip(b, brandsOf(a))
        if (ta.size == a.all.size && tb.size == b.all.size) return 0.0 // производитель тут ни при чём
        return score(Sig(ta, a.size, a.pack), Sig(tb, b.size, b.pack))
    }

    fun same(a: Sig, b: Sig): Boolean = scoreBrandAware(a, b) > 0.0

    // ---------------- нестрогая сверка: размер главнее названия ----------------

    /** Название совпало не меньше чем на столько (при совпавшем размере) — берём. */
    const val FUZZY_NAME = 0.40
    /** Если подходящий по размеру товар в списке один-единственный — хватает и такого совпадения названия. */
    const val FUZZY_ALONE = 0.30

    private val UNIT_RX = "kg|mg|ml|cl|cm|mm|ltr|liter|litre|lt|zoll|inch|in|g|l|m|stk|pcs|кг|мг|мл|см|мм|л|г|шт|дюйм\\p{L}*|литр\\p{L}*"
    private val SIZE_ANY = Regex(
        "((?:\\d+(?:[.,]\\d+)?\\s*[x×*]\\s*)*\\d+(?:[.,]\\d+)?)\\s*(" + UNIT_RX + "|\"|″|”)(?![\\p{L}])",
        RegexOption.IGNORE_CASE
    )

    private fun unitKind(u: String): Pair<String, Double>? = when (u.lowercase()) {
        "kg", "кг" -> "m" to 1000.0
        "g", "г" -> "m" to 1.0
        "mg", "мг" -> "m" to 0.001
        "l", "lt", "ltr", "liter", "litre", "л" -> "v" to 1000.0
        "ml", "мл" -> "v" to 1.0
        "cl" -> "v" to 10.0
        "cm", "см" -> "d" to 10.0
        "mm", "мм" -> "d" to 1.0
        "m" -> "d" to 1000.0
        "zoll", "inch", "in", "\"", "″", "”" -> "d" to 25.4
        "stk", "pcs", "шт" -> "p" to 1.0
        else -> when {
            u.lowercase().startsWith("дюйм") -> "d" to 25.4
            u.lowercase().startsWith("литр") -> "v" to 1000.0
            else -> null
        }
    }

    /** Размеры из названия в базовых единицах: вес (г), объём (мл), длина (мм), штуки. «25 kg» = «25000 g», «1 литр» = «1000 ml», «6,6 дюйм» ≈ «168 мм». */
    fun sizesOf(name: String): Set<String> {
        val out = HashSet<String>()
        for (m in SIZE_ANY.findAll(name)) {
            val (k, mul) = unitKind(m.groupValues[2]) ?: continue
            for (part in m.groupValues[1].split(Regex("[x×*]"))) {
                val v = part.trim().replace(',', '.').toDoubleOrNull() ?: continue
                // длина: округляем до 2 мм, чтобы 6,6 дюйма (167,6 мм) и 168 мм считались одним размером
                val base = v * mul
                out.add(k + (if (k == "d") String.format(Locale.ROOT, "%.0f", Math.round(base / 2.0) * 2.0) else String.format(Locale.ROOT, "%.3f", base)))
            }
        }
        return out
    }

    private fun looseTokens(name: String): List<String> =
        SIZE_ANY.replace(name.lowercase(), " ").split(SPLIT)
            .filter { it.length >= 2 && it !in PACKWORDS }
            .distinct()

    private fun tokHit(a: String, b: String): Boolean {
        if (lev1(a, b)) return true
        // составные слова: «kraftpaket» ⊂ «agrobskraftpaket»
        val (s, l) = if (a.length <= b.length) a to b else b to a
        return s.length >= 4 && l.contains(s)
    }

    /** Доля совпавших слов (Dice): 1.0 — одинаковые наборы слов, 0 — ничего общего. Вес, объём и размеры в расчёт не входят. */
    fun looseNameSim(a: String, b: String): Double {
        val ta = looseTokens(a)
        val tb = looseTokens(b).toMutableList()
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        var hit = 0
        for (t in ta) {
            val j = tb.indexOfFirst { tokHit(t, it) }
            if (j >= 0) { hit++; tb.removeAt(j) }
        }
        return 2.0 * hit / (ta.size + looseTokens(b).size)
    }

    /**
     * Лучший по смыслу вариант из списка, когда точного названия нет.
     *  1. Размер (вес/объём/длина) должен совпасть. Если в названии есть размер, а у варианта его нет или он другой — вариант не подходит.
     *  2. Название совпало не меньше чем на 40% — берём лучший (если два разных кода подходят почти одинаково — не угадываем).
     *  3. Подходящий по размеру вариант один-единственный и название совпало хотя бы на 30% — берём его.
     * Если в названии размера нет, нужно почти полное совпадение слов (70%).
     * key — код/артикул варианта: два варианта с одним key считаются одним товаром.
     */
    fun <T> pickFuzzy(name: String, cands: List<Pair<T, String>>, key: (T) -> String): T? {
        val sa = sizesOf(name)
        val scored = ArrayList<Pair<T, Double>>()
        for ((c, n) in cands) {
            val sb = sizesOf(n)
            val sizeOk = if (sa.isEmpty()) true else sb.isNotEmpty() && sa.any { it in sb }
            if (!sizeOk) continue
            val sim = looseNameSim(name, n)
            if (sim > 0.0) scored.add(c to sim)
        }
        if (scored.isEmpty()) return null
        val need = if (sa.isEmpty()) 0.7 else FUZZY_NAME
        val alone = if (sa.isEmpty()) 0.7 else FUZZY_ALONE
        val keys = scored.map { key(it.first) }.distinct()
        if (keys.size == 1) {
            val best = scored.maxByOrNull { it.second }!!
            return if (best.second >= alone) best.first else null
        }
        val ok = scored.filter { it.second >= need }
        if (ok.isEmpty()) return null
        val top = ok.maxByOrNull { it.second }!!
        val rival = ok.any { key(it.first) != key(top.first) && it.second >= top.second - 0.05 }
        return if (rival) null else top.first
    }

    /** Лучший товар каталога; если два разных кода почти одинаково подходят — ничего (не рискуем). */
    fun best(row: Sig, catalog: List<Pair<Product, Sig>>): Product? {
        var top: Product? = null
        var topScore = 0.0
        var rival = false
        for ((p, s) in catalog) {
            val sc = scoreBrandAware(row, s)
            if (sc <= 0.0) continue
            if (sc > topScore + 0.05) { top = p; topScore = sc; rival = false }
            else if (sc >= topScore - 0.05 && top != null && !sameBarcode(top.barcode, p.barcode)) rival = true
        }
        return if (rival) null else top
    }
}
