package ru.storage.app

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Плитка окна «Работа» / «Прочее»: count > 0 — круглая отметка с числом сверху слева. */
class TileSpec(val title: String, val icon: ImageVector, val count: Int = 0, val onClick: () -> Unit)

/** Значок кнопки окна. «COGLAS App» — движущиеся кубики, остальные — обычные неподвижные значки. */
@Composable
private fun TileIcon(icon: ImageVector, tint: Color, modifier: Modifier) {
    if (icon == BtnIcons.CubeGrid) CubeGridIcon(tint, modifier)
    else Icon(icon, contentDescription = null, tint = tint, modifier = modifier)
}

/**
 * Кубики как при загрузке сайта: девять квадратов по очереди уменьшаются и вырастают снова —
 * кубик «разбирается и собирается», волна идёт из левого нижнего угла в правый верхний.
 */
@Composable
private fun CubeGridIcon(tint: Color, modifier: Modifier) {
    val time by rememberInfiniteTransition(label = "cubes").animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "time"
    )
    Canvas(modifier) {
        val side = size.minDimension * 0.82f
        val cell = side / 3f
        val left = (size.width - side) / 2f
        val top = (size.height - side) / 2f
        for (row in 0..2) for (col in 0..2) {
            // сдвиг по фазе: левый нижний квадрат начинает первым
            val phase = (time - (col + 2 - row) * 0.1f / 1.3f + 1f) % 1f
            val scale = when {
                phase < 0.35f -> 1f - phase / 0.35f
                phase < 0.7f -> (phase - 0.35f) / 0.35f
                else -> 1f
            }
            val s = cell * 0.9f * scale
            drawRect(
                tint,
                topLeft = Offset(left + col * cell + (cell - s) / 2f, top + row * cell + (cell - s) / 2f),
                size = Size(s, s)
            )
        }
    }
}

@Composable
private fun Tile(t: TileSpec, modifier: Modifier) {
    val shape = RoundedCornerShape(28.dp)
    Card(
        onClick = t.onClick,
        modifier = modifier.height(100.dp),
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
    ) {
        Box(Modifier.fillMaxSize().clip(shape)) {
            // бледная картинка справа, часть которой уходит за край плитки
            TileIcon(
                t.icon,
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                modifier = Modifier.size(78.dp).align(Alignment.CenterEnd).offset(x = 18.dp)
            )
            Column(
                Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                if (t.count > 0) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                    ) {
                        Text(
                            t.count.toString(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                        )
                    }
                } else {
                    Spacer(Modifier.height(1.dp))
                }
                Text(
                    t.title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/** Как показывать кнопки окон «Работа» и «Прочее»: обычными строками (по умолчанию) или плитками. Переключается в Настройки → Вид кнопок. */
object TileStyle {
    var asList by mutableStateOf(true)
    private var loaded = false

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load(c: Context) {
        if (loaded) return
        loaded = true
        asList = sp(c).getBoolean("tilesAsList", true)
    }

    fun set(c: Context, v: Boolean) {
        loaded = true
        asList = v
        sp(c).edit().putBoolean("tilesAsList", v).apply()
    }
}

/** Кнопка окна в виде обычной строки: крупная серая иконка, название, число (если есть); без стрелки. */
@Composable
private fun TileListRow(t: TileSpec) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = t.onClick).padding(horizontal = 4.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TileIcon(t.icon, tint = Color(0xFF7D838C), modifier = Modifier.size(44.dp))
        Spacer(Modifier.width(22.dp))
        Text(
            t.title, Modifier.weight(1f),
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp), maxLines = 2, overflow = TextOverflow.Ellipsis
        )
        if (t.count > 0) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)) {
                Text(
                    t.count.toString(), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 3.dp)
                )
            }
            Spacer(Modifier.width(10.dp))
        }
    }
}

/** Кнопки окна: плитки по две в ряд или обычные строки — по настройке. */
@Composable
fun TileGrid(tiles: List<TileSpec>) {
    val ctx = LocalContext.current
    remember { TileStyle.load(ctx); 0 }
    if (TileStyle.asList) {
        tiles.forEachIndexed { i, tile ->
            TileListRow(tile)
            if (i < tiles.size - 1) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        }
        return
    }
    tiles.chunked(2).forEach { row ->
        Row(
            Modifier.fillMaxWidth().padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            row.forEach { Tile(it, Modifier.weight(1f)) }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

/** Строка списка окна «Еще»: круглая иконка, название, подпись, стрелка. */
@Composable
fun MoreRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 13.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.size(42.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(19.dp))
            }
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 13.sp), color = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f))
        }
        Text("›", style = MaterialTheme.typography.headlineMedium.copy(fontSize = 22.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Верхняя карточка окна «Еще»: кнопка «Профиль». */
@Composable
fun ProfileCard(name: String, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.size(48.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Default.Person, contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(26.dp)
                    )
                }
            }
            Spacer(Modifier.width(13.dp))
            Column(Modifier.weight(1f)) {
                Text("Профиль", style = MaterialTheme.typography.headlineSmall.copy(fontSize = 19.sp))
                Text(name, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 13.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("›", style = MaterialTheme.typography.headlineMedium.copy(fontSize = 22.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Широкая кнопка с рамкой внизу окна «Еще». */
@Composable
fun WideOutlinedButton(icon: ImageVector, text: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(48.dp),
        shape = CircleShape,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
    ) {
        Icon(icon, contentDescription = null)
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp), fontWeight = FontWeight.Normal)
    }
}
