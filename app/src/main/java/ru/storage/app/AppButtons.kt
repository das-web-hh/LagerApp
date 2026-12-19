package ru.storage.app

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.vector.ImageVector
import org.json.JSONObject

/**
 * Кнопка окон «Работа» / «Прочее». kind: "old" — окно приёма (arg — имя режима), "sec" — раздел (arg — имя в общем списке окон,
 * см. SectionDestination). homeDefault: 0 — «Работа», 1 — «Прочее». Где кнопка стоит на самом деле — выбирается в Настройки → Кнопки окон.
 */
class AppButton(
    val id: String, val title: String, val icon: ImageVector, val kind: String, val arg: String, val homeDefault: Int,
    val admin: Boolean = false, val count: () -> Int = { 0 }, val pre: (() -> Unit)? = null
)

object AppButtons {
    /** Порядок кнопок в окне — как в этом списке. */
    val all: List<AppButton> = listOf(
        AppButton("problem", "Проблемные товары", Icons.Default.Warning, "sec", "Проблемные товары", 0),
        AppButton("manual", "Ручной", Icons.Default.Edit, "sec", "Ручной", 0),
        AppButton("byname", "По наименованию", Icons.Default.Search, "old", "По наименованию", 0,
            count = { AutoReceiveHolder.jobs.count { it.nameMode && !it.saved } }),
        AppButton("worktime", "Рабочее время", Icons.Default.DateRange, "sec", "Рабочее время", 0),
        AppButton("coglas", "COGLAS", Icons.Default.Place, "sec", "COGLAS", 1, pre = { CoglasWeb.pendingMenu = null }),
        AppButton("orders", "Заказы", Icons.Default.ShoppingCart, "sec", "Заказы", 1),
        AppButton("notes", "Накладные", Icons.Default.Done, "sec", "Накладные", 1),
        AppButton("auto", "Автоприём", Icons.Default.Refresh, "old", "Автоприём", 1,
            count = { AutoReceiveHolder.jobs.count { !it.nameMode && !it.saved } }),
        AppButton("invbw", "Инвентарь B-Ware", Icons.Default.Warning, "old", "Инвентарь B-Ware", 1),
        AppButton("recbw", "Приём B-Ware", Icons.Default.Add, "old", "Приём B-Ware", 1),
        AppButton("coglasapp", "COGLAS App", Icons.Default.Menu, "old", "CoglasApp", 1, admin = true),
        AppButton("inv", "Инвентаризация", Icons.Default.Done, "old", "Инвентаризация", 1),
        AppButton("send", "Отправка", Icons.AutoMirrored.Filled.Send, "old", "Отправка", 1),
        AppButton("unload", "Выгрузка", Icons.Default.ShoppingCart, "old", "Выгрузка", 1),
        AppButton("batches", "Партии", Icons.Default.Add, "sec", "Партии", 1),
        AppButton("assembly", "Сборка", Icons.Default.ShoppingCart, "sec", "Сборка", 1),
        AppButton("ios", "Списки с iPhone", Icons.Default.Share, "sec", "Списки с iPhone", 1),
        AppButton("invreport", "Отчёт инвентаризации", Icons.Default.Done, "sec", "Отчёт инвентаризации", 1, admin = true),
        AppButton("templates", "Шаблоны накладных", Icons.Default.Edit, "sec", "Шаблоны накладных", 1, count = { InvoiceProfiles.newCount }),
        AppButton("catalog", "Каталог товаров", Icons.Default.Menu, "sec", "Каталог товаров", 1),
        AppButton("ean", "EAN", Icons.Default.Search, "sec", "EAN", 1),
        AppButton("history", "История", Icons.Default.DateRange, "sec", "История", 1),
        AppButton("info", "Инфо", Icons.Default.Info, "sec", "Инфо", 1),
        AppButton("journal", "Журнал", Icons.AutoMirrored.Filled.List, "sec", "Журнал", 1),
        AppButton("docs", "Документы", Icons.Default.Create, "sec", "Документы", 1),
        AppButton("files", "Файлы", Icons.Default.Share, "sec", "Файлы", 1),
        AppButton("bluetooth", "Bluetooth", Icons.Default.Settings, "sec", "Bluetooth", 1),
        AppButton("qrphoto", "Фото по QR", Icons.Default.Info, "sec", "Фото по QR", 1),
        AppButton("total", "Итог приёма", Icons.Default.Check, "sec", "Итог приёма", 1)
    )

    /** id кнопки → окно (0 — «Работа», 1 — «Прочее»); только то, что отличается от умолчания. */
    private val homes = mutableStateMapOf<String, Int>()
    private var loaded = false

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load(c: Context) {
        if (loaded) return
        loaded = true
        try {
            val o = JSONObject(sp(c).getString("buttonHomes", "{}") ?: "{}")
            o.keys().forEach { k -> homes[k] = o.optInt(k, -1).takeIf { it == 0 || it == 1 } ?: return@forEach }
        } catch (e: Exception) { }
    }

    private fun save(c: Context) {
        val o = JSONObject()
        homes.forEach { (k, v) -> o.put(k, v) }
        sp(c).edit().putString("buttonHomes", o.toString()).apply()
    }

    fun homeOf(b: AppButton): Int = homes[b.id] ?: b.homeDefault

    fun setHome(c: Context, b: AppButton, home: Int) {
        loaded = true
        if (home == b.homeDefault) homes.remove(b.id) else homes[b.id] = home
        save(c)
    }

    fun reset(c: Context) {
        loaded = true
        homes.clear()
        save(c)
    }

    /** Плитки окна: кнопки, которые стоят в этом окне (0 — «Работа», 1 — «Прочее»). */
    fun tiles(c: Context, home: Int, open: (AppButton) -> Unit): List<TileSpec> {
        load(c)
        return all.filter { homeOf(it) == home && (!it.admin || Session.isAdmin) }
            .map { b -> TileSpec(b.title, b.icon, b.count()) { open(b) } }
    }

    /** Открыть кнопку в окне «Работа». */
    fun openInWork(b: AppButton) {
        b.pre?.invoke()
        if (b.kind == "old") { TabNav.oldJob = b.arg; TabNav.jobAction = "old" } else TabNav.jobAction = "sec:" + b.arg
    }

    /** Открыть кнопку в окне «Прочее». */
    fun openInOther(b: AppButton) {
        b.pre?.invoke()
        if (b.kind == "old") TabNav.work = b.arg else TabNav.other = b.arg
    }
}
