package ru.storage.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Подсказки, как в строке поиска Google (открытый адрес без ключа). Нет сети — пустой список. */
@Composable
fun rememberGoogleSuggest(query: String, enabled: Boolean): List<String> {
    var items by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(query, enabled) {
        items = emptyList()
        val t = query.trim()
        // только цифры (штрих-код, артикул) в Google не отправляются
        if (!enabled || t.length < MIN_SEARCH_CHARS || t.all { it.isDigit() }) return@LaunchedEffect
        delay(400)
        items = withContext(Dispatchers.IO) {
            try {
                val url = "https://suggestqueries.google.com/complete/search?client=firefox&hl=de&ie=utf-8&oe=utf-8&q=" +
                    URLEncoder.encode(t, "UTF-8")
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 4000
                c.readTimeout = 4000
                try {
                    val a = JSONArray(c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }).getJSONArray(1)
                    (0 until minOf(a.length(), 6)).map { a.getString(it) }
                } finally {
                    c.disconnect()
                }
            } catch (e: Exception) {
                emptyList()
            }
        }
    }
    return items
}
