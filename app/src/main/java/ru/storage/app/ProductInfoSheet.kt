package ru.storage.app

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Один приём товара: когда, сколько и в какой приёмке (для живого сеанса «Приёма товаров» live = true). */
class InfoEntry(val receiptId: String, val at: Long, val qty: Double, val qtyText: String, val live: Boolean)

/** Иконка «фото» (рамка, солнце, горы) — пока у товара нет картинки. */
@Composable
private fun PhotoPlaceholder(modifier: Modifier = Modifier) {
    val c = Color(0xFF7D838C)
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val sw = w * 0.05f
        val m = w * 0.18f
        drawRoundRect(c, Offset(m, h * 0.24f), Size(w - 2 * m, h * 0.52f), androidx.compose.ui.geometry.CornerRadius(w * 0.07f), style = Stroke(sw))
        drawCircle(c, w * 0.06f, Offset(w * 0.62f, h * 0.38f), style = Stroke(sw))
        val p = Path().apply {
            moveTo(m + sw, h * 0.76f - sw)
            lineTo(w * 0.40f, h * 0.50f)
            lineTo(w * 0.55f, h * 0.64f)
            lineTo(w * 0.66f, h * 0.55f)
            lineTo(w - m - sw, h * 0.76f - sw)
        }
        drawPath(p, c, style = Stroke(sw))
    }
}

/**
 * Информационная карточка товара (поверх размытого окна, закрывается нажатием на фон, кнопок нет).
 * Слева: название (до 3 строк), артикул (нажать — карточка товара), штрих-код (нажать — штрих-код на экране для другого сканера).
 * Справа: фото товара; пока его нет (или грузится) — значок фото.
 */
@Composable
fun ProductInfoSheet(
    product: Product, members: List<Product>, entries: List<InfoEntry>,
    onOpenCard: (String) -> Unit, onOpenEntry: (InfoEntry) -> Unit, onClose: () -> Unit
) {
    val ctx = LocalContext.current.applicationContext
    val article = product.shownArticle.ifBlank { members.firstNotNullOfOrNull { it.shownArticle.takeIf { a -> a.isNotBlank() } }.orEmpty() }
    val codes = remember(product.id, members.size) {
        members.flatMap { m -> Regex("\\d{8,14}").findAll(m.barcode).map { it.value }.toList() }.distinct()
    }
    val own = remember(product.id, members.size) { members.flatMap { it.photos } }
    var bmp by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(product.id, article, own.firstOrNull()) {
        bmp = SiteSearch.cardPhoto(ctx, article, own)
    }
    var shown by remember { mutableStateOf<String?>(null) }
    val none = remember { MutableInteractionSource() }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().clickable(interactionSource = none, indication = null) { onClose() }, contentAlignment = Alignment.Center) {
            Surface(
                shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 6.dp,
                modifier = Modifier.padding(horizontal = 20.dp).fillMaxWidth().clickable(interactionSource = none, indication = null) { }
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(product.name, fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            if (article.isNotBlank()) Text(
                                "Арт. $article", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium,
                                modifier = Modifier.clickable { onOpenCard(product.id) }.padding(vertical = 4.dp)
                            )
                            codes.forEach { c ->
                                Text(
                                    c, color = MaterialTheme.colorScheme.primary, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium,
                                    modifier = Modifier.clickable { shown = if (shown == c) null else c }.padding(vertical = 4.dp)
                                )
                            }
                        }
                        Box(
                            Modifier.size(104.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            val b = bmp
                            if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                            else PhotoPlaceholder(Modifier.fillMaxSize())
                        }
                    }
                    if (entries.isNotEmpty()) {
                        Spacer(Modifier.height(14.dp))
                        val fmt = remember { java.text.SimpleDateFormat("dd.MM.yyyy · EE · HH:mm", java.util.Locale("ru")) }
                        val top = entries.maxOf { it.qty }.coerceAtLeast(1e-9)
                        Column(Modifier.fillMaxWidth().heightIn(max = 240.dp).clip(RoundedCornerShape(10.dp)).verticalScroll(rememberScrollState())) {
                            entries.forEachIndexed { i, e ->
                                Box(
                                    Modifier.fillMaxWidth()
                                        .background(if (i % 2 == 0) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f) else Color.Transparent)
                                        .clickable { onOpenEntry(e) }
                                ) {
                                    Box(
                                        Modifier.matchParentSize().padding(vertical = 1.dp)
                                    ) {
                                        Box(
                                            Modifier.fillMaxHeight().fillMaxWidth((e.qty / top).toFloat().coerceIn(0.03f, 1f))
                                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f))
                                        )
                                    }
                                    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(fmt.format(java.util.Date(e.at)), Modifier.weight(1f), fontSize = 14.sp)
                                        Text(e.qtyText, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                    shown?.let { c ->
                        Spacer(Modifier.height(14.dp))
                        val pat = Ean.pattern(c)
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color.White).padding(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            if (pat != null) {
                                EanBarcodeView(c, Modifier.fillMaxWidth().height(120.dp))
                                Text(
                                    Ean.spaced(pat.third), color = Color.Black, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace, letterSpacing = 2.sp, textAlign = TextAlign.Center
                                )
                            } else Text(
                                c + "\nштрих-код нарисовать нельзя (не EAN-13/EAN-8 или контрольная цифра не сходится)",
                                color = Color(0xFFB00020), textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }
    }
}
