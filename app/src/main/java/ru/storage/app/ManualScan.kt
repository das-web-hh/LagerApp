package ru.storage.app

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Похоже ли на штрих-код то, что «напечатал» сканер в поле поиска. */
internal fun manualLooksLikeBarcode(c: String) =
    c.length in 6..24 && c.all { it.isLetterOrDigit() || it in "-._" } && c.count { it.isDigit() } >= 5

/**
 * «Приём вручную»: подсчёт сканером с пустого листа.
 *  - каждый код сразу даёт строку или +1 (сайт не ждём);
 *  - название и артикул подтягиваются в фоне: сначала каталог телефона, потом сайт (поиск по штрих-коду);
 *  - первый скан товара — сигнал и окно срока годности (счёт при этом не останавливается);
 *  - товар, которого нет в системе, — отдельный сигнал и пометка;
 *  - у товара может быть несколько строк с разными сроками: сканы идут в «активную» строку.
 * Все методы вызываются из главного потока.
 */
class ManualCounter(
    private val ctx: Context,
    private val rows: SnapshotStateList<ItemRow>,
    private val scope: CoroutineScope
) {
    /** Журнал сканов: когда и какой код (+1); уходит в базу раз в 5 минут. */
    val scans = mutableStateListOf<ScanEvent>()
    /** Строки, которые ждут ввода срока годности (первый скан товара). */
    val expiryQueue = mutableStateListOf<ItemRow>()
    /** Плашка вверху: текст и «хорошо / плохо». */
    var banner by mutableStateOf<Pair<String, Boolean>?>(null)
    var jumpTo by mutableStateOf<ItemRow?>(null)
        private set
    var jumpTick by mutableIntStateOf(0)
        private set
    /** Строки, где идёт поиск названия. */
    val searching = mutableStateListOf<ItemRow>()
    /** Сайт такой код не знает. */
    val unknown = mutableStateListOf<ItemRow>()
    /** Сайт не ответил (нет сети / не выполнен вход). */
    val offline = mutableStateListOf<ItemRow>()
    /** Последняя причина, по которой сайт не ответил (показывается под счётчиком). */
    var lastError by mutableStateOf("")
    /** Строка, для которой открыто окно «Другой срок». */
    var splitRow by mutableStateOf<ItemRow?>(null)
    var splitPicking by mutableStateOf(false)

    /** Палеты, которые ждут 20 секунд (круг-таймер с отменой): потом их товары добавятся сами. */
    val pallets = mutableStateListOf<PendingPallet>()

    /** Палеты, отсканированные сегодня повторно: ждут ответа «добавить ещё раз?». */
    val repeatPallets = mutableStateListOf<Pair<PalletInfo, PalletPlan>>()
    /** Коды, которые сейчас читаются с сайта: быстрый второй скан той же палеты не добавит её дважды. */
    private val loadingPallets = HashSet<String>()

    /** Активная строка каждого товара (по штрих-коду): сюда идут сканы. */
    private val active = HashMap<String, ItemRow>()

    private fun keyOf(code: String): String = code.trim().trimStart('0').ifEmpty { "0" }

    private fun show(text: String, ok: Boolean) { banner = text to ok }

    private fun jump(row: ItemRow) { jumpTo = row; jumpTick++ }

    private fun siblings(row: ItemRow): List<ItemRow> =
        if (row.barcode.isBlank()) listOf(row) else rows.filter { sameBarcode(it.barcode, row.barcode) }

    /** Сумма по всем строкам товара (разные сроки годности). */
    private fun total(row: ItemRow): Double = siblings(row).sumOf { parseQ(it.fact) }

    /** Подсветка строки: жёлтая — нет в системе, серая — сайт не ответил, зелёная — активная из нескольких строк товара. */
    fun tintFor(row: ItemRow): Color? = when {
        row in unknown -> Color(0x55FFC107)
        row in offline -> Color(0x449E9E9E)
        row.barcode.isNotBlank() && active[keyOf(row.barcode)] === row && siblings(row).size > 1 -> Color(0x3300A650)
        else -> null
    }

    /** После возврата сеанса с телефона: метки «нет в системе» / «сайт не ответил» и активные строки восстанавливаются по названиям. */
    fun restoreFlags() {
        for (r in rows) {
            val n = r.name
            when {
                n.startsWith("Нет в системе ·") -> unknown.add(r)
                n.startsWith("Сайт не ответил ·") -> offline.add(r)
                n.startsWith("Ищу на сайте…") -> { r.name = "Сайт не ответил · " + r.barcode.trim(); offline.add(r) }
            }
            if (r.barcode.isNotBlank()) active[keyOf(r.barcode)] = r
        }
    }

    val pendingNames: Int get() = searching.size
    val unresolved: Int get() = unknown.size + offline.size

    /** Код от сканера (Bluetooth, поле поиска, камера). */
    /**
     * palletOnly — номер набран руками и подтверждён Enter: проверяем палету/коробку; если такой нет на сайте, строку товара не заводим.
     * done(true) — код принят (строка поиска очищается), done(false) — не найден (поиск остаётся как был).
     */
    fun onScan(raw: String, external: Boolean = false, palletOnly: Boolean = false, quiet: Boolean = false, done: ((Boolean) -> Unit)? = null) {
        val code = raw.trim()
        if (code.isEmpty()) return
        val k = keyOf(code)
        val same = rows.filter { sameBarcode(it.barcode, code) }
        if (same.isNotEmpty()) {
            val row = active[k]?.takeIf { it in same } ?: same.last()
            active[k] = row
            count(row, external)
            scans.add(ScanEvent(System.currentTimeMillis(), code, 1.0, ScanLog.nameOf(row), article = row.article.trim()))
            ManualHolder.syncSoon()
            done?.invoke(true)
            return
        }
        // не штрих-код товара (не 8/12/13/14 цифр) — возможно, палета или коробка: спросим InfoScan
        if (!gtinLike(code)) { scope.launch { routeNonGtin(code, external, palletOnly, done, quiet) }; return }
        newProduct(code, external)
        done?.invoke(true)
    }

    private fun gtinLike(c: String): Boolean = c.all { it.isDigit() } && c.length in listOf(8, 12, 13, 14)

    /** Новый товар в этом приёме: строка сразу, название — потом. */
    private fun newProduct(code: String, external: Boolean) {
        if (rows.any { sameBarcode(it.barcode, code) }) { onScan(code, external); return }
        val k = keyOf(code)
        val row = ItemRow("Ищу на сайте… $code", "", extra = true)
        row.barcode = code
        row.fact = "1"
        rows.add(row)
        active[k] = row
        searching.add(row)
        scans.add(ScanEvent(System.currentTimeMillis(), code, 1.0, ""))
        ManualHolder.syncSoon()
        show("Новый товар · $code", true)
        jump(row)
        Haptics.pulse(ctx, Haptics.TAP)
        // новый товар: один сигнал (раньше было два); крупная цифра — итог по этому товару (1)
        ScanFeedback.beep(true)
        try { CountAnnouncer.scanTotal(ctx, "1", external) } catch (e: Exception) { }
        scope.launch { lookup(code) }
    }

    private fun count(row: ItemRow, external: Boolean = false) {
        row.fact = fmtQ(parseQ(row.fact) + 1)
        Haptics.pulse(ctx, Haptics.TAP)
        ScanFeedback.beep(true)
        val sum = total(row)
        val multi = siblings(row).size > 1
        show(row.name.trim() + " · " + row.fact + (if (multi) " (всего ${fmtQ(sum)})" else ""), true)
        // крупная цифра от сканера — итоговое количество товара (а не серия подряд), крупнее обычной в 1,5 раза
        try { CountAnnouncer.scanTotal(ctx, fmtQ(sum), external) } catch (e: Exception) { }
        jump(row)
    }

    /** Код не похож на штрих-код товара: товар из каталога телефона — обычный путь; иначе читаем палету с сайта. */
    private suspend fun routeNonGtin(code: String, external: Boolean, palletOnly0: Boolean = false, done: ((Boolean) -> Unit)? = null, quiet: Boolean = false) {
        val palletOnly = palletOnly0 || (external && code.length <= 7)   // короткий код со сканера — это палета, не товар
        val db = ProductDb.get(ctx)
        val known = withContext(Dispatchers.IO) { try { db.findByBarcode(code) != null } catch (e: Exception) { false } }
        if (known && quiet) { done?.invoke(false); return }   // номер набран руками: это код товара из каталога, не палета
        if (known) { newProduct(code, external); done?.invoke(true); return }
        if (pallets.any { it.info.code == code }) { show("Палета $code · уже ждёт", true); done?.invoke(true); return }
        if (repeatPallets.any { it.first.code == code }) { done?.invoke(true); return }
        if (!loadingPallets.add(code)) { done?.invoke(false); return }
        show("Палета $code …", true)
        try {
        var info: PalletInfo? = null
        var err = ""
        ManualHolder.siteLock.withLock {
            for (attempt in 0..1) {
                try {
                    info = withContext(Dispatchers.IO) { CoglasData.pallet(code) }
                    err = ""
                    break
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    err = e.message ?: "Ошибка связи с сайтом"
                    if (attempt == 0) { CoglasWeb.wake(); delay(1000) }
                }
            }
        }
        val inf = info
        if (inf == null) {
            if (err.isNotEmpty()) {
                lastError = err
                show("Сайт не ответил · $code", false)
                ScanFeedback.beep(false)
                done?.invoke(false)
            } else if (palletOnly) {
                if (!quiet) show("Палета $code не найдена", false)
                done?.invoke(false)
            } else { newProduct(code, external); done?.invoke(true) } // такого контейнера на сайте нет: это обычный код товара
            return
        }
        handlePallet(inf)
        done?.invoke(true)
        } finally { loadingPallets.remove(code) }
    }

    /** Палета прочитана: догадываемся, что в ней новое. Круг-таймер — только если есть прошлое состояние и оно частично совпало. */
    private fun handlePallet(info: PalletInfo) {
        val now = System.currentTimeMillis()
        val snap0 = PalletMemory.get(ctx, info.code)
        if (pallets.any { it.info.code == info.code } || repeatPallets.any { it.first.code == info.code }) return
        val plan = PalletGuess.plan(info, snap0, PalletMemory.others(ctx, info.code), now)
        // эту палету сегодня уже добавляли: по умолчанию — одна палета один раз в день, второй раз только по ответу человека
        if (snap0 != null && ScanLog.dayKey(snap0.t) == ScanLog.dayKey(now)) {
            repeatPallets.add(info to plan)
            Haptics.pulse(ctx, Haptics.TAP)
            ScanFeedback.beep(false)
            return
        }
        if (plan.add.isEmpty()) {
            PalletMemory.put(ctx, PalletSnap(info.code, now, info.arrival, plan.baseline))
            show("Палета ${info.code} · нового нет", true)
            ScanFeedback.beep(true)
            return
        }
        if (!plan.ring) { commitPallet(info, plan); return }
        val p = PendingPallet(info, plan, now)
        pallets.add(p)
        Haptics.pulse(ctx, Haptics.TAP)
        ScanFeedback.beep(true)
        p.job = scope.launch {
            delay(PALLET_WAIT_MS)
            if (pallets.remove(p)) commitPallet(info, plan)
        }
    }

    /** Ответ на «Палета уже сканирована»: add = null — не добавлять. */
    fun answerRepeat(add: PalletPlan?) {
        val p = repeatPallets.removeFirstOrNull() ?: return
        if (add != null) commitPallet(p.first, add) else show("Палета ${p.first.code} · не добавлена", true)
    }

    /** Кнопка «✕» в круге: эта палета не добавляется и в память не попадает. */
    fun cancelPallet(p: PendingPallet) {
        p.job?.cancel()
        pallets.remove(p)
        show("Палета ${p.info.code} · отменено", false)
    }

    /** Добавить товары палеты в список (одна строка на товар и срок), записать в журнал сканов и в память палет. */
    private fun commitPallet(info: PalletInfo, plan: PalletPlan) {
        // сразу в память: повторный скан, пока товары добавляются, уже считается повторным
        PalletMemory.put(ctx, PalletSnap(info.code, System.currentTimeMillis(), info.arrival, plan.baseline))
        scope.launch {
            val db = ProductDb.get(ctx)
            val hits = withContext(Dispatchers.IO) {
                plan.add.map { l -> try { if (l.gtin.isBlank()) null else db.findByBarcode(l.gtin) } catch (e: Exception) { null } }
            }
            val now = System.currentTimeMillis()
            var last: ItemRow? = null
            for ((i, l) in plan.add.withIndex()) {
                val prod = hits[i]
                val name = prod?.name ?: l.name.ifBlank { l.article }
                val article = prod?.let { it.shownArticle.ifBlank { it.article } } ?: l.article
                val cands = rows.filter {
                    (l.gtin.isNotBlank() && sameBarcode(it.barcode, l.gtin)) ||
                        (l.article.isNotBlank() && it.article.trim().equals(l.article.trim(), true))
                }
                val target = cands.firstOrNull { it.expiry.trim() == l.expiry.trim() }
                val row: ItemRow
                if (target != null) {
                    target.fact = fmtQ(parseQ(target.fact) + l.qty)
                    row = target
                } else {
                    row = ItemRow(name, "", extra = true, productId = prod?.id ?: "")
                    row.barcode = l.gtin
                    row.article = article
                    row.expiry = l.expiry
                    row.fact = fmtQ(l.qty)
                    rows.add(row)
                    if (l.gtin.isNotBlank()) active[keyOf(l.gtin)] = row
                }
                scans.add(ScanEvent(now, l.gtin.ifBlank { info.code }, l.qty, name, article = article))
                last = row
            }
            ManualHolder.syncSoon()
            Haptics.pulse(ctx, Haptics.TAP)
            ScanFeedback.beep(true)
            show("Палета ${info.code} · добавлено ${plan.add.size}", true)
            // товары с палеты не сканируются по одному — сверяем с «Регистром» все сразу
            plan.add.forEach { if (it.gtin.isNotBlank()) Register.check(ctx, it.gtin) }
            last?.let { jump(it) }
        }
    }

    private suspend fun lookup(code: String) {
        val db = ProductDb.get(ctx)
        var name = ""
        var article = ""
        var pid = ""
        var state = 0 // 0 найден, 1 нет в системе, 2 сайт не ответил
        val p = withContext(Dispatchers.IO) { try { db.findByBarcode(code) } catch (e: Exception) { null } }
        if (p != null) {
            name = p.name; article = p.shownArticle.ifBlank { p.article }; pid = p.id
        } else {
            // запросы к сайту идут по одному (очередь), при обрыве связи — несколько попыток: будим страницу сайта, потом перезагружаем её
            state = 2
            ManualHolder.siteLock.withLock {
                // связь только что не получилась у предыдущего кода: не ждём заново, строка проверится сама (автоповтор)
                if (System.currentTimeMillis() < ManualHolder.siteDownUntil) return@withLock
                for (attempt in 0..2) {
                    try {
                        val a = withContext(Dispatchers.IO) { CoglasData.articleByBarcode(code) }
                        if (a != null) {
                            name = a.name; article = a.number
                            withContext(Dispatchers.IO) { try { db.findByName(a.name) } catch (e: Exception) { null } }?.let { pid = it.id }
                            state = 0
                        } else state = 1
                        lastError = ""
                        ManualHolder.siteDownUntil = 0L
                        break
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        lastError = e.message ?: "Ошибка связи с сайтом"
                        if (attempt == 2) { ManualHolder.siteDownUntil = System.currentTimeMillis() + 15_000L; break }
                        CoglasWeb.wake()
                        if (attempt == 1 && (e as? CgError)?.needSite == true) {
                            CoglasWeb.ensure(ctx)
                            if (CoglasWeb.reloadIfStuck()) delay(6000)
                        }
                        delay(1200L * (attempt + 1))
                    }
                }
            }
        }
        val targets = rows.filter { it in searching && sameBarcode(it.barcode, code) }
        if (targets.isEmpty()) return
        for (r in targets) {
            searching.remove(r)
            when (state) {
                0 -> {
                    r.name = name
                    if (article.isNotBlank()) r.article = article
                    if (pid.isNotEmpty()) r.productId = pid
                }
                1 -> { r.name = "Нет в системе · $code"; unknown.add(r) }
                else -> { r.name = "Сайт не ответил · $code"; offline.add(r) }
            }
        }
        if (state == 1) {
            // не найден: сильный сигнал, отличный от «нового товара»
            show("НЕТ В СИСТЕМЕ · $code", false)
            ScanFeedback.beep(false)
            scope.launch {
                repeat(3) { Haptics.pulse(ctx, Haptics.TAP); delay(180) }
            }
        } else if (state == 0) {
            show(name.trim(), true)
            mergeIntoExisting(targets, code, name, pid)
        }
    }

    /**
     * Товар уже стоит в списке без штрих-кода (добавлен по названию или вставкой): строка от скана не дублируется,
     * её количество и срок переходят в существующую, код привязывается к ней.
     */
    private fun mergeIntoExisting(targets: List<ItemRow>, code: String, name: String, pid: String) {
        if (targets.size != 1) return
        val t = targets[0]
        val ex = rows.firstOrNull {
            it !== t && it.barcode.isBlank() &&
                ((pid.isNotEmpty() && it.productId == pid) || it.name.trim().equals(name.trim(), true))
        } ?: return
        ex.barcode = code
        ex.fact = fmtQ(parseQ(ex.fact) + parseQ(t.fact))
        val needDate = ex.expiry.isBlank()
        if (needDate && t.expiry.isNotBlank()) ex.expiry = t.expiry
        val wasQueued = t in expiryQueue
        expiryQueue.remove(t)
        rows.remove(t)
        active[keyOf(code)] = ex
        if (needDate && ex.expiry.isBlank() && wasQueued) expiryQueue.add(ex)
        jump(ex)
    }

    /** «Проверить снова»: код мог появиться в системе (внесли в Alpha-план) или вернулась сеть. onlyOffline — только «сайт не ответил». */
    fun recheck(onlyOffline: Boolean = false) {
        val todo = (if (onlyOffline) offline.toList() else unknown + offline).filter { it in rows }
        if (todo.isEmpty()) return
        val codes = todo.map { it.barcode.trim() }.filter { it.isNotEmpty() }.distinct()
        for (r in todo) {
            unknown.remove(r); offline.remove(r)
            r.name = "Ищу на сайте… ${r.barcode.trim()}"
            searching.add(r)
        }
        for (c in codes) scope.launch { lookup(c) }
    }

    /** Отделить товары с другим сроком годности: новая строка того же товара, дальше сканы идут в неё. */
    fun split(row: ItemRow, expiry: String) {
        val n = ItemRow(row.name, "", extra = true, productId = row.productId)
        n.barcode = row.barcode
        n.article = row.article
        n.expiry = expiry
        n.fact = "0"
        val i = rows.indexOf(row)
        if (i >= 0) rows.add(i + 1, n) else rows.add(n)
        if (row.barcode.isNotBlank()) active[keyOf(row.barcode)] = n
        if (row in searching) searching.add(n)
        if (row in unknown) unknown.add(n)
        if (row in offline) offline.add(n)
        show("Новая партия: срок $expiry — считаю сюда", true)
        jump(n)
    }

    /** Считать дальше в эту строку. */
    fun makeActive(row: ItemRow) {
        if (row.barcode.isNotBlank()) active[keyOf(row.barcode)] = row
        show((if (row.expiry.isBlank()) "без срока" else "срок ${row.expiry}") + " — считаю сюда", true)
        jump(row)
    }

    fun isActive(row: ItemRow): Boolean =
        row.barcode.isBlank() || (active[keyOf(row.barcode)]?.let { it === row } ?: (siblings(row).firstOrNull() === row))

    /** Убрать из очередей строки, которых больше нет в списке. */
    fun cleanup() {
        expiryQueue.removeAll { it !in rows }
        searching.removeAll { it !in rows }
        unknown.removeAll { it !in rows }
        offline.removeAll { it !in rows }
        active.entries.removeAll { it.value !in rows }
    }

    fun productRows(row: ItemRow): List<ItemRow> = siblings(row)
}

/** Плашка, окно срока годности для нового товара и окно «Другой срок». */
@Composable
fun ManualCounterUi(c: ManualCounter, rows: SnapshotStateList<ItemRow>) {
    ScanBanner(c.banner)
    PalletPendingUi(c)
    LaunchedEffect(c.banner) { if (c.banner != null) { delay(1600); c.banner = null } }
    LaunchedEffect(rows.size) { c.cleanup() }

    // «Другой срок»: список строк товара (переключить, куда считать) и новая партия
    val sr = c.splitRow
    if (sr != null && !c.splitPicking) {
        val list = c.productRows(sr)
        AlertDialog(
            onDismissRequest = { c.splitRow = null },
            title = { Text(sr.name.trim(), maxLines = 2) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    list.forEach { r ->
                        val label = (if (c.isActive(r)) "● " else "○ ") +
                            (if (r.expiry.isBlank()) "без срока" else "срок ${r.expiry}") + " · ${fmtQ(parseQ(r.fact))} шт"
                        OutlinedButton(onClick = { c.makeActive(r); c.splitRow = null }, modifier = Modifier.fillMaxWidth()) { Text(label) }
                    }
                }
            },
            confirmButton = { Button(onClick = { c.splitPicking = true }) { Text("＋ Другой срок") } },
            dismissButton = { TextButton(onClick = { c.splitRow = null }) { Text("Закрыть") } }
        )
    }
    if (sr != null && c.splitPicking) {
        ExpiryPickerDialog(
            initial = "",
            title = "Другой срок: " + sr.name.trim(),
            onPick = { c.split(sr, it); c.splitPicking = false; c.splitRow = null },
            onDismiss = { c.splitPicking = false; c.splitRow = null }
        )
    }
}
