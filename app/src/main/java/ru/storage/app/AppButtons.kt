package ru.storage.app

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Create
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Done
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.vector.ImageVector
import org.json.JSONArray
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
    /** Порядок кнопок по умолчанию — как в этом списке; свой порядок задаётся перетаскиванием в Настройки → Кнопки окон. */
    val all: List<AppButton> = listOf(
        AppButton("problem", "Товары с проблемами", Icons.Outlined.Warning, "sec", "Проблемные товары", 0),
        AppButton("manual", "Приём товаров", Icons.Outlined.Edit, "sec", "Ручной", 0),
        AppButton("byname", "По накладной", Icons.Outlined.Search, "old", "По наименованию", 0,
            count = { AutoReceiveHolder.jobs.count { it.nameMode && !it.saved } }),
        AppButton("worktime", "Рабочее время", Icons.Outlined.DateRange, "sec", "Рабочее время", 0),
        AppButton("coglas", "COGLAS", Icons.Outlined.Place, "sec", "COGLAS", 1, pre = { CoglasWeb.pendingMenu = null }),
        AppButton("orders", "Заказы", Icons.Outlined.ShoppingCart, "sec", "Заказы", 1),
        AppButton("notes", "Накладные", Icons.Outlined.Done, "sec", "Накладные", 1),
        AppButton("auto", "Автоприём", Icons.Outlined.Refresh, "old", "Автоприём", 1,
            count = { AutoReceiveHolder.jobs.count { !it.nameMode && !it.saved } }),
        AppButton("invbw", "Инвентарь B-Ware", Icons.Outlined.Warning, "old", "Инвентарь B-Ware", 1),
        AppButton("recbw", "Приём B-Ware", Icons.Outlined.Add, "old", "Приём B-Ware", 1),
        AppButton("coglasapp", "COGLAS App", Icons.Outlined.Menu, "old", "CoglasApp", 1, admin = true),
        AppButton("inv", "Инвентаризация", Icons.Outlined.Done, "old", "Инвентаризация", 1),
        AppButton("send", "Отправка", Icons.AutoMirrored.Outlined.Send, "old", "Отправка", 1),
        AppButton("unload", "Выгрузка", Icons.Outlined.ShoppingCart, "old", "Выгрузка", 1),
        AppButton("batches", "Партии", Icons.Outlined.Add, "sec", "Партии", 1),
        AppButton("assembly", "Сборка", Icons.Outlined.ShoppingCart, "sec", "Сборка", 1),
        AppButton("ios", "Списки с iPhone", Icons.Outlined.Share, "sec", "Списки с iPhone", 1),
        AppButton("invreport", "Отчёт инвентаризации", Icons.Outlined.Done, "sec", "Отчёт инвентаризации", 1, admin = true),
        AppButton("templates", "Шаблоны накладных", Icons.Outlined.Edit, "sec", "Шаблоны накладных", 1, count = { InvoiceProfiles.newCount }),
        AppButton("catalog", "Каталог товаров", Icons.Outlined.Menu, "sec", "Каталог товаров", 1),
        AppButton("ean", "EAN", Icons.Outlined.Search, "sec", "EAN", 1),
        AppButton("history", "История", Icons.Outlined.DateRange, "sec", "История", 1),
        AppButton("info", "Инфо", Icons.Outlined.Info, "sec", "Инфо", 1),
        AppButton("journal", "Журнал", Icons.AutoMirrored.Outlined.List, "sec", "Журнал", 1),
        AppButton("docs", "Документы", Icons.Outlined.Create, "sec", "Документы", 1),
        AppButton("files", "Файлы", Icons.Outlined.Share, "sec", "Файлы", 1),
        AppButton("bluetooth", "Bluetooth", Icons.Outlined.Settings, "sec", "Bluetooth", 1),
        AppButton("qrphoto", "Фото по QR", Icons.Outlined.Info, "sec", "Фото по QR", 1),
        AppButton("total", "Итог приёма", Icons.Outlined.Check, "sec", "Итог приёма", 1)
    )

    /** id кнопки → окно (0 — «Работа», 1 — «Прочее»); только то, что отличается от умолчания. */
    private val homes = mutableStateMapOf<String, Int>()
    /** Свой порядок кнопок (id); кнопки, которых здесь нет, идут после них в порядке списка all. */
    private val order = mutableStateListOf<String>()
    private var loaded = false

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load(c: Context) {
        if (loaded) return
        loaded = true
        try {
            val o = JSONObject(sp(c).getString("buttonHomes", "{}") ?: "{}")
            o.keys().forEach { k -> homes[k] = o.optInt(k, -1).takeIf { it == 0 || it == 1 } ?: return@forEach }
        } catch (e: Exception) { }
        try {
            val a = JSONArray(sp(c).getString("buttonOrder", "[]") ?: "[]")
            order.clear()
            for (i in 0 until a.length()) order.add(a.getString(i))
        } catch (e: Exception) { }
    }

    private fun saveOrder(c: Context) {
        val a = JSONArray()
        order.forEach { a.put(it) }
        sp(c).edit().putString("buttonOrder", a.toString()).apply()
    }

    private fun rank(b: AppButton): Int {
        val i = order.indexOf(b.id)
        return if (i >= 0) i else 1000 + all.indexOf(b)
    }

    /** Кнопки окна (0 — «Работа», 1 — «Прочее») в выбранном пользователем порядке. */
    fun inWindow(c: Context, home: Int, admin: Boolean = Session.isAdmin): List<AppButton> {
        load(c)
        return all.filter { homeOf(it) == home && (!it.admin || admin) }.sortedBy { rank(it) }
    }

    /** Переставить кнопку окна с позиции from на позицию to. */
    fun move(c: Context, home: Int, from: Int, to: Int) {
        load(c)
        val list = inWindow(c, home).toMutableList()
        if (from !in list.indices || to !in list.indices || from == to) return
        list.add(to, list.removeAt(from))
        val ids = list.map { it.id }
        val rest = all.filter { it.id !in ids }.sortedBy { rank(it) }.map { it.id }
        order.clear()
        order.addAll(ids + rest)
        saveOrder(c)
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
        order.clear()
        saveOrder(c)
    }

    /** Плитки окна: кнопки, которые стоят в этом окне (0 — «Работа», 1 — «Прочее»). */
    fun tiles(c: Context, home: Int, open: (AppButton) -> Unit): List<TileSpec> {
        return inWindow(c, home)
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
