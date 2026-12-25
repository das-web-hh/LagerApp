package ru.storage.app

import android.content.Context
import androidx.compose.runtime.remember
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Хранение списка «Ожидание» на телефоне (как связки накладных NoteLinks) и его окно. */
object Waiting {
    private const val KEY = "batches"
    private const val MAX = 200

    var batches by mutableStateOf<List<WaitBatch>>(emptyList())
        private set
    private var loaded = false

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("waiting_goods", Context.MODE_PRIVATE)

    private fun norm(n: String) = n.filter { !it.isWhitespace() }.lowercase()

    fun count(): Int = WaitLogic.visible(batches).size

    @Synchronized
    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        try {
            val a = JSONArray(prefs(ctx).getString(KEY, "[]") ?: "[]")
            batches = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { o ->
                val g = o.optJSONArray("goods") ?: JSONArray()
                WaitBatch(o.optString("num"), o.optLong("at"), (0 until g.length()).mapNotNull { g.optJSONObject(it) }.map { r ->
                    WaitGoods(r.optString("art"), r.optString("name"), r.optInt("cnt", 1), r.optString("mhd"), r.optBoolean("wait"), r.optBoolean("man"), r.optString("bc"))
                })
            }
        } catch (e: Exception) {
        }
    }

    private fun store(ctx: Context) {
        val a = JSONArray()
        batches.forEach { b ->
            val g = JSONArray()
            b.goods.forEach {
                g.put(JSONObject().put("art", it.article).put("name", it.name).put("cnt", it.count).put("mhd", it.mhd).put("wait", it.waiting).put("man", it.manual).put("bc", it.barcode))
            }
            a.put(JSONObject().put("num", b.number).put("at", b.changedAt).put("goods", g))
        }
        prefs(ctx).edit().putString(KEY, a.toString()).apply()
    }

    /** Меняет товары партии. Время партии обновляется, только когда меняется то, что видно в окне. */
    @Synchronized
    /** «Новый подсчёт»: убрать партию этого номера из «Ожидания». */
    fun forget(ctx: Context, number: String) {
        load(ctx)
        val next = batches.filter { norm(it.number) != norm(number) }
        if (next.size != batches.size) { batches = next; store(ctx) }
    }

    private fun update(ctx: Context, number: String, change: (List<WaitGoods>) -> List<WaitGoods>) {
        if (number.isBlank()) return
        load(ctx)
        val old = batches.firstOrNull { norm(it.number) == norm(number) }
        // штрихкод запоминаем сразу, пока список заказа прочитан
        val goods = change(old?.goods.orEmpty()).map {
            if (it.barcode.isNotBlank()) it else it.copy(barcode = SiteIndex.gtinOf(it.article))
        }
        if (goods.isEmpty() || goods == old?.goods) return
        fun seen(l: List<WaitGoods>) = l.filter { it.waiting }.map { listOf(it.article, it.name, it.count, it.mhd) }
        val at = if (old != null && seen(old.goods) == seen(goods)) old.changedAt else System.currentTimeMillis()
        val next = batches.filter { norm(it.number) != norm(number) } + WaitBatch(old?.number ?: number.trim(), at, goods)
        // лишнее отрезаем только среди партий, где ждать уже нечего
        val spare = next.filter { it.waiting.isEmpty() }.sortedBy { it.changedAt }.take((next.size - MAX).coerceAtLeast(0)).toSet()
        batches = next.filter { it !in spare }
        store(ctx)
    }

    private fun goodsOf(recs: List<NoteLinks.Rec>) = recs.map { WaitGoods(it.article, it.name, it.count) }

    /** Отмеченные галочкой товары этой накладной: запоминаем (в окно они попадут, только если количество не запишется). */
    fun track(ctx: Context, number: String, recs: List<NoteLinks.Rec>) = update(ctx, number) { WaitLogic.merge(it, goodsOf(recs)) }

    /** Накладная есть, а окно подсчёта не открылось: количество не записано ни у одного отмеченного товара. */
    fun notOpened(ctx: Context, number: String) {
        NoteLinks.get(ctx, number)?.let { track(ctx, number, it.items) }
        update(ctx, number) { l -> l.map { it.copy(waiting = true) } }
    }

    /** Прочитано окно сайта. canAdd — это окно подсчёта (см. WaitLogic.check). */
    fun check(ctx: Context, number: String, rows: List<WaitRow>, canAdd: Boolean, recs: List<NoteLinks.Rec>? = null) {
        val known = NoteLinks.get(ctx, number)?.items.orEmpty()
        // отмеченные галочкой: связка накладной и то, что передали (сканы окна или сайта)
        val ticked = WaitLogic.merge(WaitLogic.merge(emptyList(), goodsOf(known)), goodsOf(recs.orEmpty()))
        update(ctx, number) { old -> WaitLogic.check(WaitLogic.merge(old, ticked), rows, canAdd) }
        if (canAdd && number.isNotBlank() && rows.any { it.article.isNotBlank() }) {
            Skipped.openNumber = number
            val all = batches.firstOrNull { norm(it.number) == norm(number) }?.goods.orEmpty()
            Skipped.set(number, WaitLogic.missing(all, rows))
        }
    }

    /** Нажато «Verarbeiten» на сайте: что записано — уходит из «Ожидания», кнопка пропущенных снимается. */
    fun processed(ctx: Context, number: String, rows: List<WaitRow>) {
        update(ctx, number) { WaitLogic.processed(it, rows) }
        Skipped.clear(number)
    }

    /** Человек сам поставил количество этому артикулу, и сайт его принял. */
    fun manual(ctx: Context, number: String, article: String) = update(ctx, number) { l ->
        l.map { if (article.isNotBlank() && it.article.trim().equals(article.trim(), true)) it.copy(manual = true) else it }
    }
}

private fun waitDate(t: Long) = SimpleDateFormat("dd.MM.yyyy · HH:mm", Locale.GERMANY).format(Date(t))

/** «Прочее → Ожидание»: только просмотр. */
@Composable
fun WaitingScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    Waiting.load(ctx)
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    val list = WaitLogic.visible(Waiting.batches)
    // товар записался, пока партия была открыта, и партия опустела — возвращаемся к списку
    val batch = list.firstOrNull { it.number == opened }
    val back: () -> Unit = { if (batch != null) opened = null else onBack() }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = back, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("← Назад") }
            Text(batch?.number ?: "Ожидание", style = MaterialTheme.typography.titleLarge, maxLines = 1)
        }
        if (list.isEmpty()) {
            Text("Пусто", Modifier.padding(8.dp), style = MaterialTheme.typography.bodyLarge)
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize()) {
            if (batch == null) {
                items(list, key = { it.number }) { b ->
                    Column(Modifier.fillMaxWidth().clickable { opened = b.number }.padding(8.dp, 12.dp)) {
                        Text(b.number, style = MaterialTheme.typography.titleMedium)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(waitDate(b.changedAt), style = MaterialTheme.typography.bodyMedium)
                            Text("${b.waiting.size} поз. · ${b.pieces} шт.", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    HorizontalDivider()
                }
            } else {
                items(batch.waiting) { g ->
                    Column(Modifier.fillMaxWidth().padding(8.dp, 10.dp)) {
                        Text(g.article.ifBlank { "—" }, style = MaterialTheme.typography.titleMedium)
                        Text(g.name.ifBlank { "—" }, style = MaterialTheme.typography.bodyLarge)
                        val code = remember(g.article, g.barcode) { barcodeOf(ctx.applicationContext, g) }
                        Text("ШК: ${code.ifBlank { "—" }}", style = MaterialTheme.typography.titleMedium)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("${g.count} шт.", style = MaterialTheme.typography.bodyMedium)
                            Text("MHD: ${g.mhd.ifBlank { "—" }}", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

/** Штрихкод товара: сохранённый, из списка заказа, из каталога или из сканов; пусто — нигде нет. */
internal fun barcodeOf(app: Context, g: WaitGoods): String = g.barcode.ifBlank {
    if (g.article.isBlank()) "" else SiteIndex.gtinOf(g.article)
        .ifBlank { ProductDb.get(app).findByArticle(g.article)?.barcode.orEmpty() }
        .ifBlank { ScanSession.items.firstOrNull { it.article == g.article }?.code.orEmpty() }
}
