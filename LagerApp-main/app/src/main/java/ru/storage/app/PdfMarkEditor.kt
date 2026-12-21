package ru.storage.app

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * «Фото док.» в сессии «Проблемных товаров»: камера НЕ открывается. Берётся уже отсканированный документ сессии
 * (кнопка «Скан документа» вверху), телефон сам находит на нём строку товара и ставит красную метку.
 * Если метка встала не на ту строку — нажмите на нужную строку документа (или «Выше»/«Ниже»), метка переставится.
 * Метки всех товаров рисуются на страницах этого же скана, поэтому в итоговом PDF скан один, и на нём стоят все метки.
 *
 * scan — файл скана сессии; rowNo — номер товара в отчёте; others — метки остальных товаров (показываются синим).
 * onSave(null) — метку убрать.
 */
@Composable
fun PdfMarkEditor(
    scan: File,
    row: ItemRow,
    rowNo: Int,
    others: List<Pair<Int, PdfMark>>,
    onSave: (PdfMark?) -> Unit,
    onClose: () -> Unit
) {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val existing = remember { PdfMark.parse(row.docPhoto) }

    var pageCount by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(existing?.page ?: 0) }
    var mark by remember { mutableStateOf(existing) }
    var bmp by remember { mutableStateOf<Bitmap?>(null) }
    var bands by remember { mutableStateOf<List<PdfMarker.Band>>(emptyList()) }
    var busy by remember { mutableStateOf(true) }
    var msg by remember { mutableStateOf("") }
    var findTick by remember { mutableIntStateOf(0) }
    val cache = remember { java.util.concurrent.ConcurrentHashMap<Int, PdfMarker.PageData>() }
    var scale by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    BackHandler { onClose() }

    LaunchedEffect(Unit) {
        pageCount = withContext(Dispatchers.IO) { PdfMarker.pageCount(scan) }
        if (pageCount == 0) { msg = "Не удалось открыть скан документа"; busy = false }
        else if (page >= pageCount) page = 0
    }

    // автопоиск строки: при первом открытии (если метки ещё нет) и по кнопке «Найти заново»
    LaunchedEffect(findTick, pageCount) {
        if (pageCount == 0) return@LaunchedEffect
        if (findTick == 0 && existing != null) { busy = false; return@LaunchedEffect }
        busy = true
        msg = "Ищу строку товара на документе…"
        val m = try { PdfMarker.autoFind(ctx, scan, row, cache) } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            null
        }
        if (m != null) {
            mark = m
            page = m.page
            msg = "Строка найдена. Если метка стоит не на той строке — нажмите на нужную строку документа."
        } else {
            msg = "Строку не нашёл. Нажмите на нужную строку документа — метка встанет на неё."
        }
        busy = false
    }

    // картинка и строки текста текущей страницы
    LaunchedEffect(page, pageCount) {
        if (pageCount == 0) return@LaunchedEffect
        scale = 1f; pan = Offset.Zero
        val b = withContext(Dispatchers.IO) { PdfMarker.renderPage(scan, page) }
        bmp = b
        bands = cache[page]?.bands ?: if (b != null) {
            val d = withContext(Dispatchers.Default) { PdfMarker.ocr(b) }
            cache[page] = d
            d.bands
        } else emptyList()
    }

    fun placeAt(fx: Float, fy: Float) {
        val near = bands.minByOrNull { abs((it.r.top + it.r.bottom) / 2f - fy) }
        val r: RectF = if (near != null && fy >= near.r.top - near.r.height() * 0.6f && fy <= near.r.bottom + near.r.height() * 0.6f) {
            RectF(near.r)
        } else {
            val h = 0.028f
            val top = (fy - h / 2f).coerceIn(0f, 1f - h)
            RectF(0.04f, top, 0.96f, top + h)
        }
        mark = PdfMark.of(page, r)
    }

    fun nudge(dir: Int) {
        val m = mark
        if (m == null || bands.isEmpty() || m.page != page) { msg = "Сначала нажмите на строку документа"; return }
        val cy = m.y + m.h / 2f
        var idx = 0
        var bestD = Float.MAX_VALUE
        bands.forEachIndexed { i, b ->
            val d = abs((b.r.top + b.r.bottom) / 2f - cy)
            if (d < bestD) { bestD = d; idx = i }
        }
        val t = idx + dir
        if (t < 0 || t >= bands.size) { msg = if (dir < 0) "Выше строк на этой странице нет" else "Ниже строк на этой странице нет"; return }
        mark = PdfMark.of(page, bands[t].r)
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onClose, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("‹ Назад") }
            Spacer(Modifier.weight(1f))
            if (pageCount > 1) {
                TextButton(onClick = { if (page > 0) page-- }, enabled = page > 0, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("‹") }
                Text("Стр. ${page + 1} из $pageCount", style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { if (page < pageCount - 1) page++ }, enabled = page < pageCount - 1, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("›") }
            }
        }
        Text(
            "Метка для товара $rowNo: " + row.name.ifBlank { row.article.ifBlank { "—" } },
            style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis
        )
        Text(
            if (msg.isNotBlank()) msg else "Нажмите на строку документа, чтобы поставить метку. Двумя пальцами — увеличить.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 4.dp)
        )
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())

        BoxWithConstraints(
            Modifier.fillMaxWidth().weight(1f).clipToBounds().background(Color(0xFF2B2B2B))
        ) {
            val b = bmp
            if (b != null) {
                val boxW = constraints.maxWidth.toFloat()
                val boxH = constraints.maxHeight.toFloat()
                val fit = minOf(boxW / b.width, boxH / b.height)
                val iw = b.width * fit
                val ih = b.height * fit
                val tlx = (boxW - iw) / 2f
                val tly = (boxH - ih) / 2f
                val pageNow by rememberUpdatedState(page)
                // обработчик нажатия живёт дольше одной перекомпоновки — берём всегда свежую версию (строки и страница меняются)
                val placeCb = rememberUpdatedState<(Float, Float) -> Unit>({ fx, fy -> placeAt(fx, fy) })

                Box(
                    Modifier.fillMaxSize()
                        .pointerInput(b, tlx, tly, iw, ih) {
                            detectTransformGestures { centroid, panChange, zoom, _ ->
                                val ns = (scale * zoom).coerceIn(1f, 6f)
                                // точка страницы под пальцами остаётся на месте
                                val px = (centroid.x - tlx - pan.x) / scale
                                val py = (centroid.y - tly - pan.y) / scale
                                var nx = centroid.x + panChange.x - tlx - px * ns
                                var ny = centroid.y + panChange.y - tly - py * ns
                                nx = nx.coerceIn(-tlx - iw * ns + boxW * 0.3f, boxW - tlx - boxW * 0.3f)
                                ny = ny.coerceIn(-tly - ih * ns + boxH * 0.3f, boxH - tly - boxH * 0.3f)
                                scale = ns
                                pan = Offset(nx, ny)
                            }
                        }
                        .pointerInput(b, tlx, tly, iw, ih) {
                            detectTapGestures { tap ->
                                val lx = (tap.x - tlx - pan.x) / scale
                                val ly = (tap.y - tly - pan.y) / scale
                                if (lx in 0f..iw && ly in 0f..ih) placeCb.value(lx / iw, ly / ih)
                            }
                        }
                ) {
                    Box(
                        Modifier
                            .offset { IntOffset(tlx.roundToInt(), tly.roundToInt()) }
                            .size(with(density) { iw.toDp() }, with(density) { ih.toDp() })
                            .graphicsLayer {
                                transformOrigin = TransformOrigin(0f, 0f)
                                scaleX = scale; scaleY = scale
                                translationX = pan.x; translationY = pan.y
                            }
                    ) {
                        Image(b.asImageBitmap(), contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                        Canvas(Modifier.fillMaxSize()) {
                            val w = size.width
                            val h = size.height
                            val sw = 2.5.dp.toPx() / scale
                            val blue = Color(0xFF1E88E5)
                            val red = Color(0xFFE53935)
                            others.filter { it.second.page == pageNow }.forEach { (_, m) ->
                                val pad = m.h * h * 0.3f
                                val tl = Offset(m.x * w - pad, m.y * h - pad)
                                val sz = Size(m.w * w + 2 * pad, m.h * h + 2 * pad)
                                drawRect(blue.copy(alpha = 0.12f), tl, sz)
                                drawRect(blue.copy(alpha = 0.8f), tl, sz, style = Stroke(sw * 0.7f))
                            }
                            mark?.takeIf { it.page == pageNow }?.let { m ->
                                val pad = m.h * h * 0.3f
                                val tl = Offset(m.x * w - pad, m.y * h - pad)
                                val sz = Size(m.w * w + 2 * pad, m.h * h + 2 * pad)
                                // как в PDF: подсветка маркером (текст виден) и тонкая рамка с зазором
                                drawRect(Color(0xFFFFCA28).copy(alpha = 0.40f), tl, sz)
                                drawRect(red, tl, sz, style = Stroke(sw * 0.7f))
                            }
                        }
                    }
                }
            } else if (!busy) {
                Text("Страница не открылась", color = Color.White, modifier = Modifier.align(Alignment.Center))
            }
        }

        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { nudge(-1) }, enabled = !busy, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp)) { Text("▲ Строка выше") }
            FilledTonalButton(onClick = { nudge(1) }, enabled = !busy, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp)) { Text("▼ Строка ниже") }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { findTick++ }, enabled = !busy, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Найти заново") }
            OutlinedButton(
                onClick = { onSave(null); onClose() },
                enabled = !busy && (mark != null || row.docPhoto.isNotBlank()),
                modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp)
            ) { Text("Убрать метку") }
        }
        Spacer(Modifier.height(6.dp))
        Button(
            onClick = { onSave(mark); onClose() },
            enabled = mark != null && !busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
        ) { Text("Сохранить метку", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium) }
        Spacer(Modifier.height(8.dp))
    }
}
