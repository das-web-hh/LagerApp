package ru.storage.app

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

/*
 * Пропущенные товары: отмечены галочкой, а в окне подсчёта сайт их не показал. Уведомление — один раз на такой набор,
 * кнопка «Список пропущенных» висит, пока не нажато «Verarbeiten».
 */
object Skipped {
    var number by mutableStateOf("")
        private set
    var list by mutableStateOf<List<WaitGoods>>(emptyList())
        private set
    var notice by mutableStateOf(false)
    var listOpen by mutableStateOf(false)
    /** Номер накладной открытого сейчас окна подсчёта; пусто — окно подсчёта не открыто. */
    var openNumber by mutableStateOf("")
    /** Кнопка и список видны только в окне той накладной, где товары пропущены. */
    val visible: Boolean get() = list.isNotEmpty() && norm(openNumber) == norm(number)
    private var told = ""

    private fun norm(n: String) = n.filter { !it.isWhitespace() }.lowercase()

    fun totals(): String = "Позиций: ${list.size} · штук: ${list.sumOf { it.count }}"

    fun set(num: String, missing: List<WaitGoods>) {
        if (missing.isEmpty()) { clear(num); return }
        number = num
        list = missing
        val sig = norm(num) + missing.joinToString { WaitLogic.key(it) + "=" + it.count }
        if (sig != told) { told = sig; notice = true }
    }

    fun clear(num: String) {
        if (norm(num) != norm(number)) return
        list = emptyList()
        notice = false
        listOpen = false
    }
}

/**
 * Следит за окном подсчёта на видимом сайте (когда с ним работают руками, без окна приложения).
 * Крутится, пока открыта вкладка «Сайт».
 */
suspend fun watchSiteCount(app: Context) {
    var last = ""
    try { while (true) {
        delay(1500)
        if (OrderRecv.open || CoglasAuto.running) continue
        try {
            val kind = siteRecv(app, "kind")?.optString("kind").orEmpty()
            if (kind == "collect") {
                val r = siteRecv(app, "read") ?: continue
                val number = r.optString("number")
                Skipped.openNumber = number
                val rows = waitRows(r.optJSONArray("rows"), "qty", "qtyShown")
                // страница может дорисовываться: верим только двум одинаковым чтениям подряд
                val sig = number + rows.joinToString { it.article + ":" + it.qty }
                if (sig == last) Waiting.check(app, number, rows, canAdd = true, recs = siteTicked(app, number))
                last = sig
            } else if (kind == "receipt") {
                Skipped.openNumber = ""
                val r = siteRecv(app, "receiptRead") ?: continue
                val number = r.optString("number")
                Waiting.check(app, number, waitRows(r.optJSONArray("items"), "qty", "qty"), canAdd = false)
                Skipped.clear(number)
            }
            if (kind.isNotEmpty() && kind != "collect") Skipped.openNumber = ""
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
        }
    } } finally { Skipped.openNumber = "" }
}

private fun waitRows(a: JSONArray?, qty: String, shown: String): List<WaitRow> =
    (0 until (a?.length() ?: 0)).mapNotNull { a?.optJSONObject(it) }.map { o ->
        fun str(k: String) = if (o.isNull(k)) "" else o.optString(k)
        val q = str(qty).ifEmpty { str(shown) }
        WaitRow(str("article"), str("name"), Regex("\\d+").find(q)?.value?.toIntOrNull(), str("mhd"))
    }

/** Товары, отсканированные на сайте в открытой записи (кроме тех, что сайт не нашёл), если запись — эта накладная. */
private fun siteTicked(app: Context, number: String): List<NoteLinks.Rec> {
    ScanSession.load(app)
    val cur = ScanSession.openId
    if (cur.isEmpty() || !number.startsWith(cur, true)) return emptyList()
    return ScanSession.items.toList()
        .filter { it.article.isNotBlank() && !ScanSession.rejected(it.code) }
        .map { NoteLinks.Rec(it.code, it.article, it.name, "", it.count, false) }
}

private suspend fun siteRecv(app: Context, cmd: String): JSONObject? {
    val script = "(window.__cgRecvVer === 4 && window.__cgRecv ? window.__cgRecv('$cmd','{\"passive\":1}') : 'nohook')"
    var raw = siteJs(script)
    if (raw == "nohook") {
        siteJs(CoglasWeb.asset(app, "recv.js"))
        raw = siteJs(script)
    }
    return try { JSONObject(raw) } catch (e: Exception) { null }
}

/** Именно видимый сайт (OrderScan.js может работать в фоновой вкладке). */
private suspend fun siteJs(code: String): String = kotlinx.coroutines.withTimeoutOrNull(6000L) {
    kotlinx.coroutines.suspendCancellableCoroutine<String> { cont ->
        CoglasWeb.runJs(code) { if (cont.isActive) cont.resumeWith(Result.success(it)) }
    }
} ?: ""

@Composable
fun SkippedButton(modifier: Modifier = Modifier) {
    if (!Skipped.visible) return
    Button(onClick = { Skipped.listOpen = true }, modifier = modifier.height(44.dp)) { Text("Список пропущенных") }
}

/** Уведомление и мини-окно со списком. */
@Composable
fun SkippedDialogs() {
    if (!Skipped.visible) return
    if (Skipped.notice) {
        AlertDialog(
            onDismissRequest = { Skipped.notice = false },
            title = { Text("Пропущены товары") },
            text = { Text(Skipped.totals()) },
            confirmButton = { TextButton(onClick = { Skipped.notice = false }) { Text("Понятно") } }
        )
    }
    val app = LocalContext.current.applicationContext
    if (Skipped.listOpen) {
        AlertDialog(
            onDismissRequest = { Skipped.listOpen = false },
            title = { Text("Пропущенные · ${Skipped.number}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(Skipped.totals(), style = MaterialTheme.typography.titleSmall)
                    Skipped.list.forEachIndexed { i, g ->
                        HorizontalDivider()
                        Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                            Text("${i + 1}. ${g.article}", style = MaterialTheme.typography.titleSmall)
                            Text(g.name.ifBlank { "—" })
                            Text("ШК: ${barcodeOf(app, g).ifBlank { "—" }}", style = MaterialTheme.typography.titleMedium)
                            Text("${g.count} шт.", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { Skipped.listOpen = false }) { Text("Закрыть") } }
        )
    }
}
