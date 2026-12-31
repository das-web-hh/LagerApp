package ru.storage.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Один сеанс «Приём вручную»: свой список товаров, шапка и своё состояние подсчёта.
 * Живёт в ManualHolder, а не в окне: можно выйти на сайт или в настройки и вернуться на то же место.
 * Каждое изменение сразу пишется на телефон, после перезапуска приложения сеанс возвращается.
 */
class ManualSession(val id: String, val createdAt: Long, ctx: Context) {
    val rows = mutableStateListOf<ItemRow>()
    var sender by mutableStateOf("")
    var order by mutableStateOf("")
    var stamp by mutableStateOf("")
    var metaAt by mutableStateOf<Long?>(null)
    var linkedUnload by mutableStateOf<String?>(null)
    @Volatile var removed = false
    /** Кто принимает (для журнала в базе) и сколько событий журнала уже ушло в Firebase. */
    var receiver by mutableStateOf("")
    @Volatile var scanSent = 0
    /** Отпечаток последнего автосохранённого состояния приёма: не меняется — в базу не пишем. */
    @Volatile var autoHash = 0

    /** Плановые количества: накладная (из «Фото документа») и заказ с сайта. В списке видны только у отсканированных товаров. */
    val docPlan = mutableStateListOf<PlanLine>()
    val sitePlan = mutableStateListOf<PlanLine>()
    /** Номер заказа, по которому загружен план сайта; поставщик из заказа. */
    var siteOrder by mutableStateOf("")
    var supplierHint by mutableStateOf("")
    var docBusy by mutableStateOf(false)
    var docInfo by mutableStateOf("")
    var siteBusy by mutableStateOf(false)
    var siteInfo by mutableStateOf("")
    var siteCands by mutableStateOf<List<CgOrder>>(emptyList())

    val counter = ManualCounter(ctx.applicationContext, rows, ManualHolder.scope)

    /** Заголовок в списке сеансов: сегодняшняя дата (сеанс — на весь рабочий день). */
    fun title(): String = ScanLog.dayTitle(createdAt)

    fun countedUnits(): Double = rows.sumOf { parseQ(it.fact) }
    fun countedLines(): Int = rows.count { parseQ(it.fact) > 0.0 }

    fun toJson(): String {
        val arr = JSONArray()
        for (r in rows.toList()) {
            arr.put(
                JSONObject()
                    .put("n", r.name).put("q", r.qty).put("x", r.extra).put("pid", r.productId)
                    .put("b", r.barcode).put("bs", r.barcodeSoft).put("a", r.article)
                    .put("f", r.fact).put("d", r.defect).put("e", r.expiry).put("ph", r.photo)
                    .put("dp", JSONArray(r.defectPhotos.toList())).put("o", r.others).put("nt", r.note)
            )
        }
        return JSONObject()
            .put("id", id).put("t", createdAt).put("sender", sender).put("order", order).put("stamp", stamp)
            .put("at", metaAt ?: JSONObject.NULL).put("unload", linkedUnload ?: JSONObject.NULL)
            .put("rows", arr)
            .put("dpl", ManualPlan.toJson(docPlan.toList())).put("spl", ManualPlan.toJson(sitePlan.toList()))
            .put("sord", siteOrder)
            .put("rc", receiver).put("su", scanSent)
            .put("sc", JSONArray().also { a -> counter.scans.toList().forEach { a.put(it.toJson()) } })
            .toString()
    }

    fun loadRows(o: JSONObject) {
        sender = o.optString("sender"); order = o.optString("order"); stamp = o.optString("stamp")
        receiver = o.optString("rc"); scanSent = o.optInt("su")
        o.optJSONArray("sc")?.let { a -> for (i in 0 until a.length()) counter.scans.add(ScanEvent.fromJson(a.getJSONObject(i))) }
        metaAt = if (o.isNull("at")) null else o.optLong("at")
        linkedUnload = if (o.isNull("unload")) null else o.optString("unload")
        val arr = o.optJSONArray("rows") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val j = arr.getJSONObject(i)
            val r = ItemRow(j.optString("n"), j.optString("q"), j.optBoolean("x"), j.optString("pid"))
            r.barcode = j.optString("b"); r.barcodeSoft = j.optBoolean("bs"); r.article = j.optString("a")
            r.fact = j.optString("f"); r.defect = j.optString("d"); r.expiry = j.optString("e"); r.photo = j.optString("ph")
            val dp = j.optJSONArray("dp")
            if (dp != null) for (k in 0 until dp.length()) r.defectPhotos.add(dp.getString(k))
            r.others = j.optDouble("o", 0.0); r.note = j.optString("nt")
            rows.add(r)
        }
        counter.restoreFlags()
        docPlan.addAll(ManualPlan.fromJson(o.optJSONArray("dpl")))
        sitePlan.addAll(ManualPlan.fromJson(o.optJSONArray("spl")))
        siteOrder = o.optString("sord")
        if (docPlan.isNotEmpty()) docInfo = "Накладная: ${docPlan.size} поз."
        if (sitePlan.isNotEmpty()) siteInfo = "Заказ $siteOrder: ${sitePlan.size} поз."
        refreshPlans()
    }
}

/** Все сеансы «Приём вручную». Новые — сверху. */
object ManualHolder {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** Запросы к сайту из всех сеансов идут по одному: быстрые сканы не забивают канал. */
    val siteLock = kotlinx.coroutines.sync.Mutex()
    /** До этого момента сайт считается недоступным (после полной неудачи): новые запросы не ждут таймаутов. */
    @Volatile var siteDownUntil = 0L
    val sessions = mutableStateListOf<ManualSession>()
    /** Открытый сеанс; null — показан список. Не сбрасывается, пока приложение живо: вернулись на вкладку — то же окно. */
    var openId by mutableStateOf<String?>(null)

    private fun dir(ctx: Context) = File(ctx.applicationContext.filesDir, "manual_sessions").also { it.mkdirs() }

    fun get(id: String): ManualSession? = sessions.firstOrNull { it.id == id }

    /** Сеанс на сегодня: один на весь рабочий день. Есть — открываем его, нет — создаём. */
    fun today(ctx: Context): ManualSession {
        val key = ScanLog.dayKey(System.currentTimeMillis())
        return sessions.firstOrNull { ScanLog.dayKey(it.createdAt) == key } ?: create(ctx)
    }

    private var syncStarted = false

    /** Раз в 5 минут журнал сканов уходит в базу (то, что ещё не ушло). */
    fun startSync() {
        if (syncStarted) return
        syncStarted = true
        scope.launch {
            while (true) {
                delay(5 * 60 * 1000L)
                syncScans()
                autoSave()
            }
        }
    }

    private var appCtx: Context? = null

    /**
     * Автосохранение: раз в 5 минут (и когда приложение уходит в фон) посчитанное в сеансе записывается в базу как приёмка.
     * Не изменилось с прошлого раза — не пишем. Кнопки «Сохранить» для этого не нужно.
     */
    fun autoSave() {
        val ctx = appCtx ?: return
        scope.launch(Dispatchers.IO) {
            val db = ProductDb.get(ctx)
            for (s in sessions.toList()) {
                if (s.removed) continue
                try {
                    val r = ManualLive.autoReceipt(s) ?: continue
                    val h = listOf(r.items, r.sender, r.orderNo, r.receivedAt, r.photos).hashCode()
                    if (h == s.autoHash) continue
                    Cloud.saveReceipt(db, r.copy(docHash = DRAFT_MARK), auto = true)
                    Media.uploadPending(ctx, db)
                    s.autoHash = h
                } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e }
            }
        }
    }

    private var soon: kotlinx.coroutines.Job? = null

    /** Скан ушёл в очередь: через минуту (не ждём 5 минут) журнал отправляется в базу. Серия сканов — одна отправка. */
    fun syncSoon() {
        if (soon?.isActive == true) return
        soon = scope.launch {
            delay(60_000L)
            syncScans()
            autoSave() // через минуту после скана приём виден и на других телефонах
        }
    }

    fun syncScans() {
        DayDocs.syncSoon() // документы дня уходят в базу вместе с журналом сканов
        scope.launch {
            for (s in sessions.toList()) {
                if (s.removed) continue
                ScanLog.reconcile(s)
                if (s.counter.scans.size > s.scanSent) ScanLog.upload(s)
            }
        }
    }

    fun create(ctx: Context): ManualSession {
        appCtx = ctx.applicationContext
        val s = ManualSession(UUID.randomUUID().toString(), System.currentTimeMillis(), ctx)
        sessions.add(0, s)
        track(ctx, s)
        write(ctx, s)
        startSync()
        return s
    }

    fun remove(ctx: Context, s: ManualSession) {
        s.removed = true
        sessions.remove(s)
        if (openId == s.id) openId = null
        // журнал сканов остаётся в базе: досылаем то, что не успело уйти (приём сохранён или сеанс удалён раньше, чем сработала отправка)
        scope.launch {
            try { ScanLog.upload(s) } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e }
        }
        scope.launch(Dispatchers.IO) {
            try { File(dir(ctx), s.id + ".json").delete() } catch (e: Exception) { }
        }
    }

    /** Следим за сеансом: любое изменение списка, количеств, шапки — на диск через 0,3 с. */
    private fun track(ctx: Context, s: ManualSession) {
        scope.launch {
            snapshotFlow { s.toJson() }.collectLatest { js ->
                delay(300)
                if (s.removed) return@collectLatest
                withContext(Dispatchers.IO) { writeText(ctx, s.id, js) }
            }
        }
    }

    private fun writeText(ctx: Context, id: String, js: String) {
        try {
            val d = dir(ctx)
            val tmp = File(d, "$id.json.tmp")
            tmp.writeText(js)
            val target = File(d, "$id.json")
            if (!tmp.renameTo(target)) { target.writeText(js); tmp.delete() }
        } catch (e: Exception) { }
    }

    private fun write(ctx: Context, s: ManualSession) = writeText(ctx, s.id, s.toJson())

    /** Вернуть сеансы с телефона (один раз при запуске). */
    fun restore(ctx: Context) {
        DayDocs.load(ctx)
        appCtx = ctx.applicationContext
        startSync()
        if (sessions.isNotEmpty()) return
        val found = (dir(ctx).listFiles() ?: emptyArray()).filter { it.name.endsWith(".json") }.mapNotNull {
            try { JSONObject(it.readText()) } catch (e: Exception) { null }
        }.sortedBy { it.optLong("t") }
        for (o in found) {
            try {
                val s = ManualSession(o.optString("id"), o.optLong("t"), ctx)
                s.loadRows(o)
                sessions.add(0, s) // старые добавляются первыми, поэтому новые окажутся сверху
                track(ctx, s)
            } catch (e: Exception) { }
        }
    }

    /** Приложение уходит в фон: записать всё сейчас. */
    fun flushAll(ctx: Context) {
        syncScans()
        autoSave()
        scope.launch {
            val list = sessions.toList().map { it.id to it.toJson() }
            withContext(Dispatchers.IO) { list.forEach { writeText(ctx, it.first, it.second) } }
        }
    }
}
