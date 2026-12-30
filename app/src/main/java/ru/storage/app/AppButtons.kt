package ru.storage.app

import android.content.Context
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
        AppButton("problem", "Товары с проблемами", BtnIcons.Problem, "sec", "Проблемные товары", 0),
        AppButton("manual", "Приём товаров", BtnIcons.Receive, "sec", "Ручной", 0),
        AppButton("byname", "Приём по имени", BtnIcons.ByInvoice, "old", "По наименованию", 0,
            count = { AutoReceiveHolder.jobs.count { it.nameMode && !it.saved } }),
        AppButton("scanlist", "Сканирование товаров", BtnIcons.Barcode, "old", "Сканирование товаров", 0,
            count = { ScanListStore.lists.size }),
        AppButton("worktime", "Рабочее время", BtnIcons.Clock, "sec", "Рабочее время", 0),
        AppButton("orders", "Заказы", BtnIcons.Bag, "sec", "Заказы", 1),
        AppButton("notes", "Накладные", BtnIcons.Doc, "sec", "Накладные", 1),
        AppButton("auto", "Автоприём", BtnIcons.Auto, "old", "Автоприём", 1,
            count = { AutoReceiveHolder.jobs.count { !it.nameMode && !it.saved } }),
        AppButton("invbw", "Инвентарь B-Ware", BtnIcons.Shelf, "old", "Инвентарь B-Ware", 1),
        AppButton("recbw", "Приём B-Ware", BtnIcons.ReceiveBW, "old", "Приём B-Ware", 1),
        AppButton("coglasapp", "COGLAS App", BtnIcons.CubeGrid, "old", "CoglasApp", 1, admin = true),
        AppButton("inv", "Инвентаризация", BtnIcons.Clipboard, "old", "Инвентаризация", 1),
        AppButton("send", "Отправка", BtnIcons.Truck, "old", "Отправка", 1),
        AppButton("unload", "Выгрузка", BtnIcons.Unload, "old", "Выгрузка", 1),
        AppButton("batches", "Партии", BtnIcons.Layers, "sec", "Партии", 1),
        AppButton("assembly", "Сборка", BtnIcons.CartBox, "sec", "Сборка", 1),
        AppButton("ios", "Список инв. товаров", BtnIcons.PhoneList, "sec", "Списки с iPhone", 1),
        AppButton("wms", "WMS Service", BtnIcons.CubeGrid, "sec", "WMS Service", 1),
        AppButton("invreport", "Отчёт инвентаризации", BtnIcons.Report, "sec", "Отчёт инвентаризации", 1, admin = true),
        AppButton("templates", "Шаблоны накладных", BtnIcons.Template, "sec", "Шаблоны накладных", 1, count = { InvoiceProfiles.newCount }),
        AppButton("catalog", "Каталог товаров", BtnIcons.Grid, "sec", "Каталог товаров", 1),
        AppButton("ean", "EAN", BtnIcons.Barcode, "sec", "EAN", 1),
        AppButton("register", "Регистр", BtnIcons.Register, "sec", "Регистр", 1),
        AppButton("history", "История", BtnIcons.History, "sec", "История", 1),
        AppButton("info", "Инфо", BtnIcons.Info, "sec", "Инфо", 1),
        AppButton("journal", "Журнал", BtnIcons.Journal, "sec", "Журнал", 1),
        AppButton("docs", "Документы", BtnIcons.Docs, "sec", "Документы", 1),
        AppButton("files", "Файлы", BtnIcons.Folder, "sec", "Файлы", 1),
        AppButton("bluetooth", "Bluetooth", BtnIcons.Bluetooth, "sec", "Bluetooth", 1),
        AppButton("qrphoto", "Фото по QR", BtnIcons.Qr, "sec", "Фото по QR", 1),
        AppButton("check", "Сверка товаров", BtnIcons.Scales, "sec", "Сверка товаров", 1),
        AppButton("total", "Итог приёма", BtnIcons.Total, "sec", "Итог приёма", 1),
        AppButton("waiting", "Ожидание", BtnIcons.Hourglass, "sec", "Ожидание", 1, count = { Waiting.count() })
    )

    /** Скрытые кнопки: их нет ни в окнах, ни в Настройки → Кнопки окон. Чтобы вернуть кнопку, уберите её id отсюда. */
    private val hidden = setOf("coglasapp", "notes", "orders", "batches", "invreport") // «Партии» и «Отчёт инвентаризации» — внутри WMS Service

    /** id кнопки → окно (0 — «Работа», 1 — «Прочее»); только то, что отличается от умолчания. */
    private val homes = mutableStateMapOf<String, Int>()
    /** Свой порядок кнопок (id); кнопки, которых здесь нет, идут после них в порядке списка all. */
    private val order = mutableStateListOf<String>()
    private var loaded = false

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load(c: Context) {
        Waiting.load(c)
        ScanListStore.load(c)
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
        return all.filter { it.id !in hidden && homeOf(it) == home && (!it.admin || admin) }.sortedBy { rank(it) }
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
            .map { b ->
                // включённый «Регистр» виден прямо на кнопке (version — чтобы кнопка обновлялась после изменения у других)
                val on = b.id == "register" && Register.version >= 0 && Register.isActive(c)
                TileSpec(if (on) "${b.title} · вкл" else b.title, b.icon, b.count()) { open(b) }
            }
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
