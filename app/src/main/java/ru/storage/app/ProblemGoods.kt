package ru.storage.app

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/*
 * «Проблемные товары»: товары, которые приёмщик не может внести в систему (не заказаны, испорчены, лишнее количество, просрочены).
 * Этап 1: сканируем штрихкод или вводим артикул, приложение спрашивает сайт Coglas и само записывает в список
 * артикул, полное название и GTIN. Если сайт товар не нашёл — название вводится вручную.
 * Список хранится на телефоне.
 */

data class ProblemItem(val id: Long, val article: String, val name: String, val gtin: String, val qty: Int)

private object ProblemStore {
    private const val FILE = "problem_goods"
    private const val KEY = "items"

    fun load(c: Context): List<ProblemItem> = try {
        val arr = JSONArray(c.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]")
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            ProblemItem(o.optLong("id"), o.optString("article"), o.optString("name"), o.optString("gtin"), o.optInt("qty", 1))
        }
    } catch (e: Exception) {
        emptyList()
    }

    fun save(c: Context, list: List<ProblemItem>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject().put("id", it.id).put("article", it.article).put("name", it.name)
                    .put("gtin", it.gtin).put("qty", it.qty)
            )
        }
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }
}

@Composable
fun ProblemGoodsScreen(prefs: Prefs, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    var items by remember { mutableStateOf(ProblemStore.load(ctx)) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var candidates by remember { mutableStateOf<List<CgArticle>>(emptyList()) }
    var manual by remember { mutableStateOf(false) }
    var mName by remember { mutableStateOf("") }
    var mArticle by remember { mutableStateOf("") }
    var mGtin by remember { mutableStateOf("") }

    fun commit(list: List<ProblemItem>) {
        items = list
        ProblemStore.save(ctx, list)
    }

    /** Новая строка в начало списка; тот же товар (по GTIN или артикулу) не дублируется, а увеличивает количество. */
    fun addItem(article: String, name: String, gtin: String): String {
        val idx = items.indexOfFirst {
            (gtin.isNotEmpty() && it.gtin == gtin) || (article.isNotEmpty() && it.article == article)
        }
        return if (idx >= 0) {
            val old = items[idx]
            commit(items.toMutableList().also { it[idx] = old.copy(qty = old.qty + 1) })
            "Уже в списке, количество: ${old.qty + 1}"
        } else {
            commit(listOf(ProblemItem(System.currentTimeMillis(), article, name, gtin, 1)) + items)
            "Добавлено: " + name.ifEmpty { article }
        }
    }

    fun lookup(raw: String) {
        val c = raw.trim()
        if (c.isEmpty() || busy) return
        busy = true
        note = ""
        manual = false
        candidates = emptyList()
        scope.launch {
            try {
                val isCode = c.length >= 8 && c.all { it.isDigit() }
                var found: List<CgArticle> = emptyList()
                var searchErr: String? = null
                if (isCode) found = listOfNotNull(CoglasData.articleByBarcode(c))
                if (found.isEmpty()) {
                    try {
                        found = CoglasData.articleSearch(c)
                    } catch (e: CgError) {
                        if (e.needSite) throw e
                        searchErr = e.message
                    }
                }
                when {
                    found.size == 1 -> {
                        val a = found[0]
                        note = addItem(a.number, a.name, a.gtin)
                        query = ""
                    }
                    found.size > 1 -> {
                        candidates = found
                        note = "Найдено несколько товаров, выберите нужный"
                    }
                    else -> {
                        manual = true
                        mGtin = if (isCode) c else ""
                        mArticle = if (!isCode) c else ""
                        mName = ""
                        note = "На сайте товар не найден. Введите название вручную." +
                            (if (!isCode && searchErr != null) "\n$searchErr" else "")
                    }
                }
            } catch (e: CgError) {
                note = e.message ?: "Ошибка"
            } catch (e: Exception) {
                note = e.message ?: "Ошибка"
            } finally {
                busy = false
            }
        }
    }

    if (scanning) {
        ScannerScreen(
            prefs = prefs,
            onResult = { code ->
                scanning = false
                query = code
                lookup(code)
            },
            onClose = { scanning = false }
        )
        return
    }

    BackHandler {
        if (adding) adding = false else onBack()
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        if (!adding) {
            TextButton(onClick = onBack) { Text("‹ Назад") }
            Text("Проблемные товары", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = { adding = true; note = ""; manual = false; candidates = emptyList() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
            ) { Text("Добавить", style = MaterialTheme.typography.titleMedium) }
            Spacer(Modifier.height(8.dp))
        } else {
            TextButton(onClick = { adding = false }) { Text("‹ К списку") }
            Text("Поисковик", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            SearchBar(
                query = query,
                onChange = { query = it },
                onScan = { scanning = true },
                placeholder = "Штрихкод или артикул"
            )
            Spacer(Modifier.height(8.dp))
            FilledTonalButton(
                onClick = { focus.clearFocus(); lookup(query) },
                enabled = query.isNotBlank() && !busy,
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (busy) "Ищу на сайте…" else "Найти") }
            if (note.isNotBlank()) {
                Text(
                    note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            Spacer(Modifier.height(6.dp))
        }

        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            if (adding) {
                candidates.forEach { a ->
                    Column(
                        Modifier.fillMaxWidth().clickable {
                            note = addItem(a.number, a.name, a.gtin)
                            candidates = emptyList()
                            query = ""
                        }.padding(vertical = 8.dp)
                    ) {
                        Text(a.name.ifEmpty { "(без названия)" }, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOf(
                                a.number.takeIf { it.isNotEmpty() }?.let { "арт. $it" } ?: "",
                                a.gtin.takeIf { it.isNotEmpty() }?.let { "GTIN $it" } ?: ""
                            ).filter { it.isNotEmpty() }.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    HorizontalDivider()
                }
                if (manual) {
                    OutlinedTextField(
                        value = mName, onValueChange = { mName = it },
                        label = { Text("Название товара") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = mArticle, onValueChange = { mArticle = it },
                        label = { Text("Артикул") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = mGtin, onValueChange = { mGtin = it },
                        label = { Text("Штрихкод (GTIN)") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = {
                            note = addItem(mArticle.trim(), mName.trim(), mGtin.trim())
                            manual = false
                            query = ""
                            mName = ""; mArticle = ""; mGtin = ""
                        },
                        enabled = mName.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Добавить в список") }
                    Spacer(Modifier.height(12.dp))
                }
            }

            if (items.isEmpty()) {
                Text(
                    "Список пуст. Нажмите «Добавить» и отсканируйте штрихкод товара.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                Text(
                    "В списке: ${items.size}",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(vertical = 6.dp)
                )
                items.forEach { it ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                it.name.ifEmpty { "(без названия)" },
                                fontWeight = FontWeight.Medium, maxLines = 3, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                listOf(
                                    it.article.takeIf { a -> a.isNotEmpty() }?.let { a -> "арт. $a" } ?: "арт. не указан",
                                    it.gtin.takeIf { g -> g.isNotEmpty() }?.let { g -> "GTIN $g" } ?: "GTIN не указан"
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (it.qty > 1) Text("×${it.qty}", fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp))
                        IconButton(onClick = { commit(items.filter { x -> x.id != it.id }) }) {
                            Icon(Icons.Default.Close, contentDescription = "Удалить")
                        }
                    }
                    HorizontalDivider()
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}
