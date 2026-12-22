package ru.storage.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Product(
    val id: String,
    val name: String,
    val article: String,
    val barcode: String,
    val weight: String,
    val unit: String,
    val pack: String,
    val manufacturer: String,
    val photos: List<String>,
    val updatedAt: Long,
    /** Общий код группы: товары с одинаковым кодом — один и тот же товар под разными названиями ("" — товар сам по себе). */
    val groupId: String = "",
    /** Товары, от которых этот отделили вручную: автоматически они больше не объединяются. */
    val apart: List<String> = emptyList(),
    /**
     * Артикул со stroeh.de — ВТОРОЙ уровень. Используется только пока нет своего артикула (article):
     * введённого вручную, отсканированного, из накладной или Excel. Появился свой — он главнее, этот остаётся запасным.
     */
    val webArticle: String = ""
) {
    /** Артикул для показа и печати: по настройке «Приоритетный артикул» — из системы или с сайта; нет главного — второй. */
    val shownArticle: String get() = SiteCfg.pick(article, webArticle)
}

/** qty — фактическое количество; plan — по документу ("" если плана нет), defect — брак ("" если нет). */
data class ReceiptItem(
    val productId: String,
    val name: String,
    val qty: String,
    val plan: String = "",
    val defect: String = "",
    /** срок годности дд.мм.гггг ("" — не указан) */
    val expiry: String = "",
    /** штрих-код товара ("" — не привязан) */
    val barcode: String = ""
)

/** Пометка в docHash: автосохранение идущего приёма вручную, ещё не проведён. */
const val DRAFT_MARK = "draft"

data class Receipt(
    val id: String,
    val sender: String,
    val orderNo: String,
    val receivedAt: Long,
    val receiver: String,
    val items: List<ReceiptItem>,
    val photos: List<String>,
    val invoices: List<String>,
    val updatedAt: Long,
    val fileName: String = "",
    val stamp: String = "",
    /** SHA-256 содержимого файла накладной: один и тот же документ нельзя принять дважды, даже под другим именем. */
    val docHash: String = ""
) {
    fun allMedia(): List<String> = photos + invoices
}

fun fmtTime(ms: Long): String =
    SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(ms))

fun parseTime(s: String): Long? = try {
    SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).apply { isLenient = false }
        .parse(s.trim())?.time
} catch (e: Exception) {
    null
}

fun listToJson(l: List<String>): String = JSONArray(l).toString()

fun jsonToList(s: String?): List<String> {
    if (s.isNullOrBlank()) return emptyList()
    return try {
        val a = JSONArray(s)
        List(a.length()) { a.getString(it) }
    } catch (e: Exception) {
        emptyList()
    }
}

fun itemsToJson(l: List<ReceiptItem>): String {
    val a = JSONArray()
    l.forEach {
        a.put(
            JSONObject().put("id", it.productId).put("name", it.name).put("qty", it.qty)
                .put("plan", it.plan).put("defect", it.defect).put("expiry", it.expiry)
                .put("barcode", it.barcode)
        )
    }
    return a.toString()
}

fun jsonToItems(s: String?): List<ReceiptItem> {
    if (s.isNullOrBlank()) return emptyList()
    return try {
        val a = JSONArray(s)
        List(a.length()) {
            val o = a.getJSONObject(it)
            ReceiptItem(
                o.optString("id"), o.optString("name"), o.optString("qty"),
                o.optString("plan"), o.optString("defect"), o.optString("expiry"), o.optString("barcode")
            )
        }
    } catch (e: Exception) {
        emptyList()
    }
}

class ProductDb private constructor(context: Context) :
    SQLiteOpenHelper(context, "catalog.db", null, 6) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE products (" +
                "id TEXT PRIMARY KEY, name TEXT NOT NULL, article TEXT NOT NULL, " +
                "barcode TEXT NOT NULL, name_lc TEXT NOT NULL, search_lc TEXT NOT NULL, " +
                "weight TEXT NOT NULL DEFAULT '', unit TEXT NOT NULL DEFAULT '', " +
                "pack TEXT NOT NULL DEFAULT '', manufacturer TEXT NOT NULL DEFAULT '', " +
                "photos TEXT NOT NULL DEFAULT '', updated_at INTEGER NOT NULL, " +
                "group_id TEXT NOT NULL DEFAULT '', apart TEXT NOT NULL DEFAULT '', " +
                "web_article TEXT NOT NULL DEFAULT '')"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_products_name ON products(name_lc)")
        createExtra(db)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_products_group ON products(group_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            listOf("weight", "unit", "pack", "manufacturer", "photos").forEach {
                db.execSQL("ALTER TABLE products ADD COLUMN $it TEXT NOT NULL DEFAULT ''")
            }
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_products_name ON products(name_lc)")
            createExtra(db)
        } else {
            if (oldVersion == 2) {
                db.execSQL("ALTER TABLE receipts ADD COLUMN file_name TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE receipts ADD COLUMN stamp TEXT NOT NULL DEFAULT ''")
            }
            if (oldVersion < 4) {
                db.execSQL("ALTER TABLE receipts ADD COLUMN doc_hash TEXT NOT NULL DEFAULT ''")
            }
        }
        if (oldVersion < 5) {
            db.execSQL("ALTER TABLE products ADD COLUMN group_id TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE products ADD COLUMN apart TEXT NOT NULL DEFAULT ''")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_products_group ON products(group_id)")
        }
        if (oldVersion < 6) {
            db.execSQL("ALTER TABLE products ADD COLUMN web_article TEXT NOT NULL DEFAULT ''")
        }
    }

    private fun createExtra(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_products_barcode ON products(barcode)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_products_article ON products(article)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS receipts (" +
                "id TEXT PRIMARY KEY, sender TEXT NOT NULL, order_no TEXT NOT NULL, " +
                "received_at INTEGER NOT NULL, receiver TEXT NOT NULL, items TEXT NOT NULL, " +
                "photos TEXT NOT NULL, invoices TEXT NOT NULL, updated_at INTEGER NOT NULL, " +
                "file_name TEXT NOT NULL DEFAULT '', stamp TEXT NOT NULL DEFAULT '', " +
                "doc_hash TEXT NOT NULL DEFAULT '')"
        )
        db.execSQL("CREATE TABLE IF NOT EXISTS uploads (name TEXT PRIMARY KEY)")
    }

    // ---------- товары ----------

    private val pcols = "id, name, article, barcode, weight, unit, pack, manufacturer, photos, updated_at, group_id, apart, web_article"

    private fun readProducts(sql: String, args: Array<String>): List<Product> =
        readableDatabase.rawQuery(sql, args).use { c ->
            val out = ArrayList<Product>()
            while (c.moveToNext()) {
                out.add(
                    Product(
                        c.getString(0), c.getString(1), c.getString(2), c.getString(3),
                        c.getString(4), c.getString(5), c.getString(6), c.getString(7),
                        jsonToList(c.getString(8)), c.getLong(9),
                        c.getString(10), jsonToList(c.getString(11)), c.getString(12)
                    )
                )
            }
            out
        }

    fun countProducts(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM products", null).use {
        if (it.moveToFirst()) it.getInt(0) else 0
    }

    fun maxProductUpdated(): Long =
        readableDatabase.rawQuery("SELECT MAX(updated_at) FROM products", null).use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else 0L
        }

    fun upsertProducts(list: List<Product>) {
        if (list.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (p in list) {
                val v = ContentValues().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("article", p.article)
                    put("barcode", p.barcode)
                    put("name_lc", p.name.lowercase())
                    put("search_lc", "${p.name} ${p.article} ${p.webArticle} ${p.barcode}".lowercase())
                    put("web_article", p.webArticle)
                    put("weight", p.weight)
                    put("unit", p.unit)
                    put("pack", p.pack)
                    put("manufacturer", p.manufacturer)
                    put("photos", listToJson(p.photos))
                    put("updated_at", p.updatedAt)
                    put("group_id", p.groupId)
                    put("apart", listToJson(p.apart))
                }
                db.insertWithOnConflict("products", null, v, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun deleteProduct(id: String) {
        writableDatabase.delete("products", "id = ?", arrayOf(id))
    }

    fun getProduct(id: String): Product? =
        readProducts("SELECT $pcols FROM products WHERE id = ?", arrayOf(id)).firstOrNull()

    /** Точное совпадение; затем тот же код в другой записи (UPC-A 12 цифр = EAN-13 с нулём впереди и т. п.). */
    fun findByBarcode(code: String): Product? {
        val c = code.trim()
        readProducts("SELECT $pcols FROM products WHERE barcode = ? LIMIT 1", arrayOf(c)).firstOrNull()?.let { return it }
        val v = barcodeVariants(c).filter { it != c }
        if (v.isEmpty()) return null
        val ph = v.joinToString(",") { "?" }
        return readProducts("SELECT $pcols FROM products WHERE barcode IN ($ph) LIMIT 1", v.toTypedArray()).firstOrNull()
    }

    fun findByName(name: String): Product? =
        readProducts("SELECT $pcols FROM products WHERE name_lc = ? LIMIT 1", arrayOf(name.trim().lowercase())).firstOrNull()

    /** Сначала по своему артикулу (первый уровень), затем по артикулу с сайта (второй). */
    fun findByArticle(article: String): Product? =
        readProducts("SELECT $pcols FROM products WHERE article = ? LIMIT 1", arrayOf(article)).firstOrNull()
            ?: readProducts("SELECT $pcols FROM products WHERE web_article = ? AND article = '' LIMIT 1", arrayOf(article)).firstOrNull()

    /** Все названия одного и того же товара (с общим кодом группы). */
    fun byGroup(groupId: String): List<Product> =
        if (groupId.isBlank()) emptyList()
        else readProducts("SELECT $pcols FROM products WHERE group_id = ? ORDER BY name_lc", arrayOf(groupId))

    fun allProducts(): List<Product> =
        readProducts("SELECT $pcols FROM products ORDER BY name_lc", emptyArray())

    /**
     * Поиск по названию, артикулу и штрих-коду; каждое слово запроса должно встретиться.
     * Немецкие буквы ищутся обычными латинскими: Kase / Kaese находят Käse, Strasse находит Straße.
     */
    fun search(query: String, limit: Int, newestFirst: Boolean = false): List<Product> {
        val words = foldDe(query.trim()).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        class Hit(val id: String, val nameFold: String, val nameLc: String, val updated: Long)
        val hits = ArrayList<Hit>()
        readableDatabase.rawQuery("SELECT id, name_lc, search_lc, updated_at FROM products", null).use { c ->
            while (c.moveToNext()) {
                val sf = foldDe(c.getString(2))
                if (words.all { sf.contains(it) }) hits.add(Hit(c.getString(0), foldDe(c.getString(1)), c.getString(1), c.getLong(3)))
            }
        }
        val first = words.first()
        val sorted = if (newestFirst) hits.sortedWith(compareByDescending<Hit> { it.updated }.thenBy { it.nameLc })
        else hits.sortedWith(compareByDescending<Hit> { it.nameFold.startsWith(first) }.thenBy { it.nameLc })
        val ids = sorted.take(limit).map { it.id }
        if (ids.isEmpty()) return emptyList()
        val byId = HashMap<String, Product>()
        ids.chunked(500).forEach { chunk ->
            val ph = chunk.joinToString(",") { "?" }
            readProducts("SELECT $pcols FROM products WHERE id IN ($ph)", chunk.toTypedArray()).forEach { byId[it.id] = it }
        }
        return ids.mapNotNull { byId[it] }
    }

    // ---------- приёмки ----------

    private val rcols = "id, sender, order_no, received_at, receiver, items, photos, invoices, updated_at, file_name, stamp, doc_hash"

    private fun readReceipts(sql: String, args: Array<String>): List<Receipt> =
        readableDatabase.rawQuery(sql, args).use { c ->
            val out = ArrayList<Receipt>()
            while (c.moveToNext()) {
                out.add(
                    Receipt(
                        c.getString(0), c.getString(1), c.getString(2), c.getLong(3), c.getString(4),
                        jsonToItems(c.getString(5)), jsonToList(c.getString(6)),
                        jsonToList(c.getString(7)), c.getLong(8), c.getString(9), c.getString(10), c.getString(11)
                    )
                )
            }
            out
        }

    fun countReceipts(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM receipts", null).use {
        if (it.moveToFirst()) it.getInt(0) else 0
    }

    fun maxReceiptUpdated(): Long =
        readableDatabase.rawQuery("SELECT MAX(updated_at) FROM receipts", null).use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else 0L
        }

    fun upsertReceipts(list: List<Receipt>) {
        if (list.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (r in list) {
                val v = ContentValues().apply {
                    put("id", r.id)
                    put("sender", r.sender)
                    put("order_no", r.orderNo)
                    put("received_at", r.receivedAt)
                    put("receiver", r.receiver)
                    put("items", itemsToJson(r.items))
                    put("photos", listToJson(r.photos))
                    put("invoices", listToJson(r.invoices))
                    put("updated_at", r.updatedAt)
                    put("file_name", r.fileName)
                    put("stamp", r.stamp)
                    put("doc_hash", r.docHash)
                }
                db.insertWithOnConflict("receipts", null, v, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun deleteReceipt(id: String) {
        writableDatabase.delete("receipts", "id = ?", arrayOf(id))
    }

    fun getReceipt(id: String): Receipt? =
        readReceipts("SELECT $rcols FROM receipts WHERE id = ?", arrayOf(id)).firstOrNull()

    /** Приёмки, принятые в промежутке [from, to) — для проверки накладных и повторов за один день. */
    fun receiptsBetween(from: Long, to: Long): List<Receipt> =
        readReceipts(
            "SELECT $rcols FROM receipts WHERE received_at >= ? AND received_at < ? ORDER BY received_at DESC",
            arrayOf(from.toString(), to.toString())
        )

    /** column: order_no, file_name, stamp или doc_hash — внутренние имена столбцов. */
    fun findReceiptBy(column: String, value: String): Receipt? =
        readReceipts("SELECT $rcols FROM receipts WHERE $column = ? ORDER BY received_at DESC LIMIT 1", arrayOf(value))
            .firstOrNull()

    fun allReceipts(): List<Receipt> =
        readReceipts("SELECT $rcols FROM receipts ORDER BY received_at DESC", emptyArray())

    // ---------- файлы, ожидающие отправки в Firebase Storage ----------

    fun addUpload(name: String) {
        val v = ContentValues().apply { put("name", name) }
        writableDatabase.insertWithOnConflict("uploads", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun removeUpload(name: String) {
        writableDatabase.delete("uploads", "name = ?", arrayOf(name))
    }

    fun pendingUploads(): List<String> =
        readableDatabase.rawQuery("SELECT name FROM uploads", null).use { c ->
            val out = ArrayList<String>()
            while (c.moveToNext()) out.add(c.getString(0))
            out
        }

    companion object {
        @Volatile private var instance: ProductDb? = null
        fun get(context: Context): ProductDb = instance ?: synchronized(this) {
            instance ?: ProductDb(context.applicationContext).also { instance = it }
        }
    }
}
