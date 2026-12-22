package ru.storage.app

import com.google.android.gms.tasks.Task
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

suspend fun <T> Task<T>.awaitIt(): T = suspendCoroutine { c ->
    addOnSuccessListener { c.resume(it) }
    addOnFailureListener { c.resumeWithException(it) }
}

class SyncState {
    var text by mutableStateOf("")
    var busy by mutableStateOf(false)
    var version by mutableIntStateOf(0)
}

/** Найденная ранее приёмка: by — по какому признаку совпало. */
class Dup(
    val by: String,
    val receipt: Receipt,
    /** true — признак точный (заказ, содержимое или имя файла): повторно не принимаем. false — только дата и время, можно подтвердить. */
    val hard: Boolean = false,
    /** "order", "hash", "file" или "stamp" */
    val kind: String = ""
)

/*
 * Firestore:
 *  products/{id}: name, article, barcode, weight, unit, pack, manufacturer, photos[], groupId, apart[], webArticle, updatedAt, deleted
 *  receipts/{id}: sender, orderNo, receivedAt, receiver, items[{productId,name,qty}], photos[], invoices[], updatedAt, deleted
 * Файлы фото/накладных: Firebase Storage, путь media/<имя файла>
 */
object Cloud {
    private val fs get() = FirebaseFirestore.getInstance()
    private const val PAGE = 10L
    private const val FULL_PAGE = 500L
    private const val PRODUCTS_INTERVAL = 10 * 60 * 1000L
    private const val RECEIPTS_INTERVAL = 2 * 60 * 1000L
    @Volatile private var lastProducts = 0L
    @Volatile private var lastReceipts = 0L

    // ---------- запись (локально сразу, в Firestore — в очередь, работает и без сети) ----------

    private fun productMap(p: Product): HashMap<String, Any> = hashMapOf(
        "name" to p.name,
        "article" to p.article,
        "barcode" to p.barcode,
        "weight" to p.weight,
        "unit" to p.unit,
        "pack" to p.pack,
        "manufacturer" to p.manufacturer,
        "photos" to p.photos,
        "groupId" to p.groupId,
        "apart" to p.apart,
        "webArticle" to p.webArticle,
        "updatedAt" to p.updatedAt,
        "deleted" to false
    )

    /** Email вошедшего (в нижнем регистре): так правила Firestore узнают автора. */
    private fun myEmail(): String = FirebaseAuth.getInstance().currentUser?.email?.lowercase().orEmpty()

    /**
     * Кто, когда и откуда завёл товар (пишется только при создании; правила Firestore потом не дают это менять).
     * source: import / receive / inventory / card / other; batchId — общий для товаров одной загрузки.
     */
    private fun originMap(source: String, batchId: String): HashMap<String, Any> = hashMapOf(
        "createdBy" to myEmail(),
        "createdAt" to System.currentTimeMillis(),
        "source" to source,
        "batchId" to batchId
    )

    fun saveProduct(
        db: ProductDb, p: Product, log: Boolean = true,
        source: String = "other", batchId: String = ""
    ): Product {
        val isNew = db.getProduct(p.id) == null
        val np = p.copy(updatedAt = System.currentTimeMillis())
        db.upsertProducts(listOf(np))
        val m = productMap(np)
        if (isNew) m.putAll(originMap(source, batchId))
        // merge: у уже существующего товара поля автора остаются прежними
        fs.collection("products").document(np.id).set(m, SetOptions.merge())
        if (log) Journal.log("Каталог", (if (isNew) "Добавлен товар: " else "Изменён товар: ") + np.name)
        return np
    }

    /** newIds — товары, которых раньше не было (им записывается автор); остальные только обновляются. */
    fun pushProducts(
        list: List<Product>, newIds: Set<String> = emptySet(),
        source: String = "import", batchId: String = ""
    ) {
        Journal.log("Каталог", "Импорт каталога: товаров ${list.size}, новых ${newIds.size}")
        list.chunked(400).forEach { chunk ->
            val b = fs.batch()
            chunk.forEach {
                val m = productMap(it)
                if (it.id in newIds) m.putAll(originMap(source, batchId))
                b.set(fs.collection("products").document(it.id), m, SetOptions.merge())
            }
            b.commit()
        }
    }

    /** Администратор: удалить сразу много товаров (мягко, как deleteProduct; у остальных исчезнут при синхронизации). */
    fun deleteProducts(db: ProductDb, ids: List<String>, note: String) {
        if (ids.isEmpty()) return
        Journal.log("Каталог", "Удалено товаров: ${ids.size}" + if (note.isNotBlank()) " ($note)" else "")
        val now = System.currentTimeMillis()
        ids.chunked(400).forEach { chunk ->
            chunk.forEach { db.deleteProduct(it) }
            val b = fs.batch()
            chunk.forEach {
                b.set(
                    fs.collection("products").document(it),
                    hashMapOf<String, Any>("deleted" to true, "updatedAt" to now), SetOptions.merge()
                )
            }
            b.commit()
        }
    }

    fun deleteProduct(db: ProductDb, id: String) {
        val oldName = db.getProduct(id)?.name ?: ""
        db.deleteProduct(id)
        Journal.log("Каталог", "Удалён товар" + if (oldName.isNotBlank()) ": $oldName" else "")
        fs.collection("products").document(id).set(
            hashMapOf<String, Any>("deleted" to true, "updatedAt" to System.currentTimeMillis()),
            SetOptions.merge()
        )
    }

    private fun receiptMap(r: Receipt): HashMap<String, Any> = hashMapOf(
        "sender" to r.sender,
        "orderNo" to r.orderNo,
        "receivedAt" to r.receivedAt,
        "receiver" to r.receiver,
        "items" to r.items.map {
            hashMapOf(
                "productId" to it.productId, "name" to it.name, "qty" to it.qty,
                "plan" to it.plan, "defect" to it.defect, "expiry" to it.expiry,
                "barcode" to it.barcode
            )
        },
        "photos" to r.photos,
        "invoices" to r.invoices,
        "fileName" to r.fileName,
        "stamp" to r.stamp,
        "docHash" to r.docHash,
        "updatedAt" to r.updatedAt,
        "deleted" to false
    )

    /** auto = true: автосохранение приёма вручную (или его итоговое сохранение): обновляет уже записанную приёмку того же сеанса, в журнал не пишет. */
    fun saveReceipt(db: ProductDb, r: Receipt, auto: Boolean = false): Receipt {
        val existing = db.getReceipt(r.id)
        val isNew = existing == null
        // уже записанную в базу приёмку сотрудник изменить не может — только администратор
        if (existing != null && !Session.isAdmin && !auto) return existing
        // номер заказа всегда пишется латиницей: «ЕБ1234567» (кириллица) → «EB1234567»
        val nr = r.copy(orderNo = Ai.latinOrder(r.orderNo), updatedAt = System.currentTimeMillis())
        db.upsertReceipts(listOf(nr))
        fs.collection("receipts").document(nr.id).set(receiptMap(nr))
        SendState.version++ // «Инфо» и другие окна перечитывают данные
        if (isNew) Tasks.onAction("receive")
        val who = listOf(nr.sender, if (nr.orderNo.isNotBlank() && nr.orderNo != "none") "заказ ${nr.orderNo}" else "")
            .filter { it.isNotBlank() }.joinToString(" · ")
        if (!auto || isNew) Journal.log(
            "Приём",
            (if (isNew) "Принята партия" else "Изменена партия") +
                (if (who.isNotEmpty()) ": $who" else "") + " · позиций ${nr.items.size}"
        )
        // после записи в историю смотрим каталог: новые товары попадают в каталог
        return linkCatalog(db, nr)
    }

    /** Проверка каталога после записи приёмки: товары, которых там нет, добавляются; строки приёмки привязываются к товарам каталога. */
    private fun linkCatalog(db: ProductDb, r: Receipt): Receipt {
        var changed = false
        var added = 0
        val bid = java.util.UUID.randomUUID().toString()   // все товары, заведённые этой приёмкой, — одна партия
        val items = r.items.map { item ->
            val name = item.name.trim()
            if (name.isEmpty() || (item.productId.isNotEmpty() && db.getProduct(item.productId) != null)) {
                item
            } else {
                val code = item.barcode.trim()
                val found = (if (code.isNotEmpty()) db.findByBarcode(code) else null) ?: db.findByName(name)
                changed = true
                if (found != null) {
                    if (code.isNotEmpty() && found.barcode.isBlank()) saveProduct(db, found.copy(barcode = code), log = false)
                    item.copy(productId = found.id)
                } else {
                    val p = Product(
                        id = java.util.UUID.randomUUID().toString(), name = name, article = "", barcode = code,
                        weight = "", unit = "", pack = "", manufacturer = "", photos = emptyList(),
                        updatedAt = System.currentTimeMillis()
                    )
                    saveProduct(db, p, source = "receipt", batchId = bid)
                    added++
                    item.copy(productId = p.id)
                }
            }
        }
        if (!changed) return r
        val nr = r.copy(items = items)
        db.upsertReceipts(listOf(nr))
        fs.collection("receipts").document(nr.id).set(receiptMap(nr))
        if (added > 0) {
            Journal.log("Каталог", "Из приёмки добавлено в каталог новых товаров: $added")
            ProductGroups.link(db) // новая запись названия может оказаться тем же товаром, что уже есть в каталоге
        }
        return nr
    }

    fun deleteReceipt(db: ProductDb, id: String) {
        val old = db.getReceipt(id)
        db.deleteReceipt(id)
        Journal.log("Приём", "Удалена партия" + if (old != null && old.sender.isNotBlank()) ": ${old.sender}" else "")
        fs.collection("receipts").document(id).set(
            hashMapOf<String, Any>("deleted" to true, "updatedAt" to System.currentTimeMillis()),
            SetOptions.merge()
        )
    }

    // ---------- чтение ----------

    private fun strList(v: Any?): List<String> = (v as? List<*>)?.map { it.toString() } ?: emptyList()

    private fun DocumentSnapshot.toProduct(): Product? {
        val name = getString("name") ?: return null
        return Product(
            id = id,
            name = name,
            article = get("article")?.toString() ?: "",
            barcode = get("barcode")?.toString() ?: "",
            weight = get("weight")?.toString() ?: "",
            unit = get("unit")?.toString() ?: "",
            pack = get("pack")?.toString() ?: "",
            manufacturer = get("manufacturer")?.toString() ?: "",
            photos = strList(get("photos")),
            updatedAt = getLong("updatedAt") ?: 0L,
            groupId = get("groupId")?.toString() ?: "",
            apart = strList(get("apart")),
            webArticle = get("webArticle")?.toString() ?: ""
        )
    }

    private fun DocumentSnapshot.toReceipt(): Receipt? {
        if (!exists()) return null
        val items = (get("items") as? List<*>)?.mapNotNull { raw ->
            (raw as? Map<*, *>)?.let { m ->
                ReceiptItem(
                    m["productId"]?.toString() ?: "",
                    m["name"]?.toString() ?: "",
                    m["qty"]?.toString() ?: "",
                    m["plan"]?.toString() ?: "",
                    m["defect"]?.toString() ?: "",
                    m["expiry"]?.toString() ?: "",
                    m["barcode"]?.toString() ?: ""
                )
            }
        } ?: emptyList()
        return Receipt(
            id = id,
            sender = get("sender")?.toString() ?: "",
            orderNo = Ai.latinOrder(get("orderNo")?.toString() ?: ""), // «ЕБ» кириллицей из старых записей читаем как латинское «EB"
            receivedAt = getLong("receivedAt") ?: 0L,
            receiver = get("receiver")?.toString() ?: "",
            items = items,
            photos = strList(get("photos")),
            invoices = strList(get("invoices")),
            updatedAt = getLong("updatedAt") ?: 0L,
            fileName = get("fileName")?.toString() ?: "",
            stamp = get("stamp")?.toString() ?: "",
            docHash = get("docHash")?.toString() ?: ""
        )
    }

    /** Изменения приёмок, пришедшие из базы сами (см. ReceiptsLive). Более новую запись телефона старой не затираем. */
    fun applyRemote(db: ProductDb, docs: List<DocumentSnapshot>) {
        applyReceipts(db, docs.filter { d ->
            val local = db.getReceipt(d.id)
            local == null || local.updatedAt <= (d.getLong("updatedAt") ?: 0L)
        })
    }

    private fun applyProducts(db: ProductDb, docs: List<DocumentSnapshot>) {
        val upserts = ArrayList<Product>()
        for (d in docs) {
            if (d.getBoolean("deleted") == true) db.deleteProduct(d.id)
            else d.toProduct()?.let { upserts.add(it) }
        }
        db.upsertProducts(upserts)
    }

    private fun applyReceipts(db: ProductDb, docs: List<DocumentSnapshot>) {
        val upserts = ArrayList<Receipt>()
        for (d in docs) {
            if (d.getBoolean("deleted") == true) db.deleteReceipt(d.id)
            else d.toReceipt()?.let { upserts.add(it) }
        }
        db.upsertReceipts(upserts)
    }

    /** Последние 10 по updatedAt; если среди них есть новые — ещё 10, и так далее. */
    private suspend fun incremental(
        col: CollectionReference,
        localMax: Long,
        maxPages: Int,
        apply: (List<DocumentSnapshot>) -> Unit
    ): Int {
        var total = 0
        var pages = 0
        var last: DocumentSnapshot? = null
        while (true) {
            var q: Query = col.orderBy("updatedAt", Query.Direction.DESCENDING).limit(PAGE)
            if (last != null) q = q.startAfter(last)
            val docs = q.get().awaitIt().documents
            val fresh = docs.filter { (it.getLong("updatedAt") ?: 0L) > localMax }
            withContext(Dispatchers.IO) { apply(fresh) }
            total += fresh.size
            pages++
            if (fresh.size < docs.size || docs.size < PAGE || pages >= maxPages) break
            last = docs.last()
        }
        return total
    }

    private suspend fun full(col: CollectionReference, st: SyncState, apply: (List<DocumentSnapshot>) -> Unit): Int {
        var total = 0
        var last: DocumentSnapshot? = null
        while (true) {
            var q: Query = col.orderBy(FieldPath.documentId()).limit(FULL_PAGE)
            if (last != null) q = q.startAfter(last)
            val docs = q.get().awaitIt().documents
            if (docs.isEmpty()) break
            withContext(Dispatchers.IO) { apply(docs) }
            total += docs.size
            st.text = "Загрузка каталога… $total"
            last = docs.last()
            if (docs.size < FULL_PAGE) break
        }
        return total
    }

    private fun errorText(e: Exception): String =
        if (e is FirebaseFirestoreException && e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED)
            "Нет доступа к Firebase (проверьте правила Firestore)"
        else if (e is FirebaseFirestoreException) "Нет связи с Firebase: ${e.code}"
        else "Ошибка синхронизации: ${e.message}"

    private const val CATALOG_CHECK_MS = 30 * 60 * 1000L
    private val periodicStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    private val bgSync = SyncState()

    /**
     * Пока приложение работает, каталог проверяется на Firebase каждые 30 минут: новые и изменённые товары
     * (добавленные на других телефонах) скачиваются в телефон. Запускается один раз.
     */
    fun startPeriodic(app: android.content.Context) {
        if (!periodicStarted.compareAndSet(false, true)) return
        val db = ProductDb.get(app)
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
            while (true) {
                kotlinx.coroutines.delay(CATALOG_CHECK_MS)
                if (Session.user == null) continue
                try { runProducts(db, bgSync, true) } catch (e: Exception) { }
            }
        }
    }

    suspend fun runProducts(db: ProductDb, st: SyncState, force: Boolean) {
        if (st.busy) return
        val empty = withContext(Dispatchers.IO) { db.countProducts() } == 0
        if (!force && !empty && System.currentTimeMillis() - lastProducts < PRODUCTS_INTERVAL) return
        st.busy = true
        KeepAlive.begin(null, "Загрузка каталога…")
        try {
            val col = fs.collection("products")
            val added = if (empty) full(col, st) { applyProducts(db, it) }
            else incremental(col, withContext(Dispatchers.IO) { db.maxProductUpdated() }, Int.MAX_VALUE) { applyProducts(db, it) }
            lastProducts = System.currentTimeMillis()
            withContext(Dispatchers.IO) { if (added > 0) ProductGroups.link(db) else ProductGroups.linkOnce(db) }
            val total = withContext(Dispatchers.IO) { db.countProducts() }
            st.text = if (empty) "Загружено товаров: $total"
            else if (added > 0) "Обновлено: $added, всего $total" else "Каталог актуален ($total)"
            st.version++
        } catch (e: Exception) {
            st.text = errorText(e)
        } finally {
            st.busy = false
            KeepAlive.end()
        }
    }

    /**
     * Старые приёмки могли сохраниться с номером заказа, написанным кириллицей («ЕБ1234567»).
     * Администратор один раз переписывает их латиницей («EB1234567») — у себя и в Firebase; у остальных они подтянутся при синхронизации.
     * Возвращает, сколько приёмок исправлено.
     */
    suspend fun migrateOrdersToLatin(db: ProductDb): Int {
        if (!Session.isAdmin) return 0
        val bad = withContext(Dispatchers.IO) {
            db.allReceipts().filter { it.orderNo.isNotBlank() && Ai.latinOrder(it.orderNo) != it.orderNo }
        }
        var n = 0
        for (r in bad) {
            try {
                val now = System.currentTimeMillis()
                val fixed = r.copy(orderNo = Ai.latinOrder(r.orderNo), updatedAt = now)
                fs.collection("receipts").document(r.id).update(mapOf("orderNo" to fixed.orderNo, "updatedAt" to now)).awaitIt()
                withContext(Dispatchers.IO) { db.upsertReceipts(listOf(fixed)) }
                n++
            } catch (e: Exception) {
                // нет связи или записи нет в Firebase — попробуем при следующем запуске
            }
        }
        if (n > 0) SendState.version++
        return n
    }

    suspend fun runReceipts(db: ProductDb, st: SyncState, force: Boolean) {
        if (st.busy) return
        if (!force && System.currentTimeMillis() - lastReceipts < RECEIPTS_INTERVAL) return
        st.busy = true
        KeepAlive.begin(null, "Загрузка истории приёмок…")
        try {
            // не по самой новой записи телефона: своя приёмка «перепрыгивала» чужие, ещё не скачанные
            val since = ReceiptsLive.since()
            val localMax = if (since > 0L) since else withContext(Dispatchers.IO) { db.maxReceiptUpdated() }
            // при пустой истории берём только последние 50 приёмок (5 страниц по 10)
            val pages = if (localMax == 0L) 5 else Int.MAX_VALUE
            val added = incremental(fs.collection("receipts"), localMax, pages) { applyReceipts(db, it) }
            lastReceipts = System.currentTimeMillis()
            st.text = if (added > 0) "Обновлено: $added" else ""
            st.version++
        } catch (e: Exception) {
            st.text = errorText(e)
        } finally {
            st.busy = false
            KeepAlive.end()
        }
    }

    /**
     * Проверка на повторную обработку. Приоритет признаков: 1) номер заказа, 2) содержимое файла (хэш),
     * 3) имя файла, 4) дата и время. Первые три — точные (повторно не принимаем), дата и время — только предупреждение.
     * Пустые значения пропускаются. Сначала локальная история, потом Firebase (1 чтение на признак).
     */
    suspend fun findDuplicate(db: ProductDb, order: String, fileName: String, stamp: String, docHash: String = ""): Dup? {
        class Check(val label: String, val field: String, val column: String, val value: String, val kind: String, val hard: Boolean)
        val checks = ArrayList<Check>()
        if (order.isNotBlank() && order != "none") {
            checks.add(Check("номер заказа", "orderNo", "order_no", order, "order", true))
            // старые записи хранят номер с кириллическим «ЕБ»
            val legacy = Ai.legacyOrder(order)
            if (legacy != order) checks.add(Check("номер заказа", "orderNo", "order_no", legacy, "order", true))
        }
        if (docHash.isNotBlank()) checks.add(Check("тот же файл (содержимое)", "docHash", "doc_hash", docHash, "hash", true))
        if (fileName.isNotBlank()) checks.add(Check("имя файла", "fileName", "file_name", fileName, "file", true))
        if (stamp.length == 16) checks.add(Check("дата и время", "stamp", "stamp", stamp, "stamp", false))
        for (c in checks) {
            val local = withContext(Dispatchers.IO) { db.findReceiptBy(c.column, c.value) }
            if (local != null) return Dup(c.label, local, c.hard, c.kind)
            try {
                val docs = fs.collection("receipts").whereEqualTo(c.field, c.value).limit(5).get().awaitIt().documents
                val r = docs.firstOrNull { it.getBoolean("deleted") != true }?.toReceipt()
                if (r != null) {
                    withContext(Dispatchers.IO) { db.upsertReceipts(listOf(r)) }
                    return Dup(c.label, r, c.hard, c.kind)
                }
            } catch (e: Exception) {
                // нет связи — остаёмся с проверкой по локальной истории
            }
        }
        return null
    }
}
