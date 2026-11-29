package ru.storage.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/*
 * Окна «Заказы» и «Накладные» на вкладке «Работа» (новые, с нуля):
 *  — сверху строка поиска, внутри неё кнопка сканера штрихкодов; отсканированный код вставляется в строку поиска;
 *  — под строкой поиска список заказов / накладных, как его показывает сайт COGLAS.
 * Список берётся прямо у сайта (общая сессия входа), поиск по тексту делает сам сайт.
 */
object WorkLists {
    private const val ORDERS = "GoodsInOrder.Forms.GoodsInOrderList.LayoutItems.GoodsInOrderList.Actions.Search"
    private const val NOTES = "DeliveryNote.Forms.DeliveryNoteList.LayoutItems.DeliveryNoteList.Actions.Search"

    class St {
        var items by mutableStateOf<List<JSONObject>>(emptyList())
        var total by mutableIntStateOf(0)
        var busy by mutableStateOf(false)
        var err by mutableStateOf("")
        var query by mutableStateOf("")
        /** Текст, по которому показан результат поиска сайта; "" — показан обычный список. */
        var searched by mutableStateOf("")
        var searching by mutableStateOf(false)
        var searchErr by mutableStateOf("")
        var autoTries = 0
    }

    private val map = HashMap<String, St>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun st(kind: String): St = map.getOrPut(kind) { St() }
    private fun action(kind: String) = if (kind == "orders") ORDERS else NOTES
    fun de(kind: String) = if (kind == "orders") "Bestellungen" else "Lieferscheine"
    fun ru(kind: String) = if (kind == "orders") "Заказы" else "Накладные"

    /** Отсканированный код попадает в строку поиска. */
    fun setQuery(kind: String, code: String) { st(kind).query = code.trim() }

    /** Обычный список (без поиска): первые 30, потом «Показать ещё». */
    fun load(kind: String, more: Boolean = false) {
        val s = st(kind)
        if (s.busy) return
        s.busy = true
        s.err = ""
        val skip = if (more) s.items.size else 0
        scope.launch {
            try {
                val body = JSONObject().put(
                    "SearchRequest", JSONObject()
                        .put("SortConfigurationKey", JSONObject.NULL)
                        .put("PropertyFilters", JSONArray())
                        .put("InvertSorting", false)
                        .put("CancelSearchRequestIfAbortedByClient", true)
                        .put("Skip", skip)
                        .put("Top", 30)
                ).toString()
                val txt = CoglasData.call(action(kind), body, retry = true)
                val pr = JSONObject(txt).optJSONObject("PageResult")
                val arr = pr?.optJSONArray("Items")
                val got = ArrayList<JSONObject>()
                if (arr != null) for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { got.add(it) }
                s.total = pr?.optInt("Total") ?: got.size
                s.items = if (more) s.items + got else got
                s.searched = ""
                s.searchErr = ""
            } catch (x: CgError) {
                s.err = x.message ?: "Ошибка"
            } catch (x: Exception) {
                s.err = "Не удалось разобрать ответ сайта"
            } finally {
                s.busy = false
            }
        }
    }

    /** Поиск: текст вводится в строку поиска сайта, список показывается тот, что вернул сайт. */
    fun search(kind: String, text: String) {
        val s = st(kind)
        s.searching = true
        s.searchErr = ""
        CoglasWeb.siteSearch("work-$kind", de(kind), ru(kind), text) { ok, resp, err ->
            s.searching = false
            if (!ok) { s.searchErr = err; return@siteSearch }
            try {
                val pr = JSONObject(resp).optJSONObject("PageResult")
                val arr = pr?.optJSONArray("Items")
                val got = ArrayList<JSONObject>()
                if (arr != null) for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { got.add(it) }
                s.items = got
                s.total = pr?.optInt("Total") ?: got.size
                s.searched = text
            } catch (x: Exception) {
                s.searchErr = "Не удалось разобрать ответ сайта"
            }
        }
    }

    fun reload(kind: String) {
        val s = st(kind)
        val q = s.query.trim()
        if (q.isEmpty()) load(kind) else search(kind, q)
    }
}

@Composable
fun WorkListScreen(kind: String, onScan: () -> Unit) {
    val st = WorkLists.st(kind)
    var sel by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    val q = st.query

    // первый показ: список сделанных заказов / накладных
    LaunchedEffect(kind) { if (st.items.isEmpty() && !st.busy && st.query.isBlank()) WorkLists.load(kind) }
    // сайт мог ещё не войти: пробуем несколько раз
    LaunchedEffect(st.err) {
        if (st.err.isNotEmpty() && st.items.isEmpty() && st.autoTries < 5) {
            st.autoTries++
            kotlinx.coroutines.delay(3000)
            if (st.err.isNotEmpty() && !st.busy) WorkLists.load(kind)
        }
    }
    // текст в строке поиска (набран или отсканирован): сайт ищет, потом показываем его ответ
    LaunchedEffect(q) {
        val t = q.trim()
        if (t.isEmpty()) {
            if (st.searched.isNotEmpty()) { st.searched = ""; WorkLists.load(kind) }
            return@LaunchedEffect
        }
        if (t == st.searched) return@LaunchedEffect
        kotlinx.coroutines.delay(700)
        WorkLists.search(kind, t)
    }

    val rows = st.items.map { CgList.flat(it) }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        OutlinedTextField(
            value = q, onValueChange = { st.query = it }, singleLine = true,
            placeholder = { Text("Поиск") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            shape = MaterialTheme.shapes.large,
            trailingIcon = {
                IconButton(onClick = onScan) { CgBarcodeIcon(MaterialTheme.colorScheme.primary) }
            }
        )
        when {
            st.searching -> Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("  Поиск на сайте…", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            st.searchErr.isNotEmpty() -> Text(
                st.searchErr + ". Показаны загруженные записи.", fontSize = 13.sp,
                color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)
            )
            st.searched.isNotEmpty() -> Text(
                "Результат поиска на сайте: ${st.total}", fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp)
            )
        }
        if (st.err.isNotEmpty()) {
            Text(st.err, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
            OutlinedButton(onClick = { WorkLists.reload(kind) }) { Text("Повторить") }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(rows) { r ->
                Column(Modifier.fillMaxWidth().clickable { sel = r }.padding(vertical = 12.dp)) {
                    Text(CgList.titleOf(r), fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    val sub = CgList.subOf(r)
                    if (sub.isNotEmpty()) Text(sub, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
            }
            item {
                Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                    when {
                        st.busy -> CircularProgressIndicator(Modifier.size(28.dp))
                        st.searched.isEmpty() && st.items.isNotEmpty() && st.items.size < st.total ->
                            OutlinedButton(onClick = { WorkLists.load(kind, more = true) }) { Text("Показать ещё (${st.items.size} из ${st.total})") }
                        st.items.isNotEmpty() -> Text("Всего: ${st.total}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        st.err.isEmpty() && !st.searching -> Text("Список пуст", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    sel?.let { r ->
        AlertDialog(
            onDismissRequest = { sel = null },
            confirmButton = { TextButton(onClick = { sel = null }) { Text("Закрыть") } },
            title = { Text(CgList.titleOf(r)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    r.forEach { (k, v) ->
                        Column {
                            Text(k.split('.').takeLast(2).joinToString(" · "), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(v, fontSize = 15.sp)
                        }
                    }
                }
            }
        )
    }
}
