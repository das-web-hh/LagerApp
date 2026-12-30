package ru.storage.app

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Мини-окно сканера после «Buchen»: поверх сайта, без списка.
 * Всё отсканированное (камера, внешний сканер, номер вручную) идёт в сегодняшний «Приём товаров».
 */
object BuchenScan {
    var open by mutableStateOf(false)
    var lastCode by mutableStateOf("")
    var scans by mutableStateOf(0)

    fun scan(ctx: Context, code: String, external: Boolean) {
        lastCode = code.trim()
        val s = ManualHolder.today(ctx)
        s.receiver = Session.displayName
        s.counter.onScan(lastCode, external = external)
        scans++
    }

    fun close() {
        open = false
        lastCode = ""
        scans = 0
        ManualHolder.autoSave()
    }
}

@Composable
fun BuchenScanOverlay(onCamera: () -> Unit) {
    val ctx = LocalContext.current
    val session = remember { ManualHolder.today(ctx) }
    val counter = session.counter
    var query by remember { mutableStateOf("") }
    BackHandler { BuchenScan.close() }
    // после скана окно закрывается само через 2 секунды, без скана (и пока человек печатает) — через 20 секунд;
    // новый скан или ввод начинает отсчёт заново. Пока палета ждёт или нужен ответ о повторной палете — не закрываем.
    val waiting = counter.pallets.size + counter.repeatPallets.size
    LaunchedEffect(BuchenScan.scans, waiting, query) {
        if (waiting == 0) { delay(if (BuchenScan.scans > 0 && query.isEmpty()) 2000L else 20_000L); BuchenScan.close() }
    }
    LaunchedEffect(session.rows.size, counter.searching.size) { session.refreshPlans() }
    LaunchedEffect(counter.banner) { if (counter.banner != null) { delay(2500); counter.banner = null } }
    // затемнение забирает касания: нажатие мимо окна только закрывает его, сайт при этом не нажимается
    Box(
        Modifier.fillMaxSize().background(Color(0x66000000))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { if (waiting == 0) BuchenScan.close() }
    ) {
        Column(
            Modifier.align(Alignment.TopCenter).padding(10.dp).widthIn(max = 420.dp).fillMaxWidth(0.85f)
                // нажатия по самому окну не должны его закрывать
                .pointerInput(Unit) { detectTapGestures { } }
        ) {
            Surface(shape = RoundedCornerShape(18.dp), shadowElevation = 10.dp, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Приём · сегодня · позиций ${session.rows.size}", style = MaterialTheme.typography.titleMedium)
                    SearchBar(
                        query = query,
                        onChange = { query = it },
                        onScan = onCamera,
                        placeholder = BuchenScan.lastCode.ifEmpty { "Палета или штрих-код" },
                        onSubmit = {
                            if (query.isNotBlank()) { BuchenScan.scan(ctx, query, external = false); query = "" }
                        }
                    )
                    Button(onClick = onCamera, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Сканировать") }
                }
            }
            counter.banner?.let { (text, ok) ->
                Spacer(Modifier.height(8.dp))
                Surface(
                    color = if (ok) Color(0xFF2E7D32) else Color(0xFFC62828),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        (if (ok) "✓ " else "✕ ") + text, color = Color.White, fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(14.dp)
                    )
                }
            }
        }
    }
    PalletPendingUi(counter)
}
