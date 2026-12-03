package com.example.launcher

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("launcher", Context.MODE_PRIVATE)
    fun iconDp(c: Context) = sp(c).getInt("icon_dp", 64)
    fun labels(c: Context) = sp(c).getBoolean("labels", true)
    fun cols(c: Context) = sp(c).getInt("cols", 4)
    fun rows(c: Context) = sp(c).getInt("rows", 6)
    fun pack(c: Context) = sp(c).getString("pack", "") ?: ""
    fun rev(c: Context) = sp(c).getInt("rev", 0)
    fun items(c: Context): String? = sp(c).getString("items", null)
    fun setItems(c: Context, s: String) = sp(c).edit().putString("items", s).apply()
    fun parallax(c: Context) = sp(c).getBoolean("parallax", true)
    fun blur(c: Context) = sp(c).getBoolean("blur", true)
    fun speed(c: Context) = sp(c).getInt("speed", 100)
    fun pageFx(c: Context) = sp(c).getInt("page_fx", 0)
    fun glance(c: Context) = sp(c).getBoolean("glance", true)
    fun search(c: Context) = sp(c).getBoolean("search", true)
    fun tilt(c: Context) = sp(c).getBoolean("tilt", true)
    fun lockAuto(c: Context) = sp(c).getBoolean("lock_auto", false)
    fun clockSx(c: Context) = sp(c).getInt("clock_sx", 100) / 100f
    fun clockSy(c: Context) = sp(c).getInt("clock_sy", 130) / 100f
    fun clockWeight(c: Context) = sp(c).getInt("clock_weight", 700)
    fun clockStacked(c: Context) = sp(c).getBoolean("clock_stacked", true)
    fun setClock(c: Context, sx: Float, sy: Float) =
        sp(c).edit().putInt("clock_sx", (sx * 100).toInt()).putInt("clock_sy", (sy * 100).toInt()).apply()
    fun minPages(c: Context) = sp(c).getInt("min_pages", 1)
    fun setMinPages(c: Context, v: Int) = sp(c).edit().putInt("min_pages", v).apply()
    fun dockInit(c: Context) = sp(c).getBoolean("dock_init", false)
    fun setDockInit(c: Context, v: Boolean) = sp(c).edit().putBoolean("dock_init", v).apply()

    private fun put(c: Context, f: SharedPreferences.Editor.() -> Unit) {
        val e = sp(c).edit()
        e.f()
        e.putInt("rev", rev(c) + 1)
        e.apply()
    }
    fun setIconDp(c: Context, v: Int) = put(c) { putInt("icon_dp", v) }
    fun setLabels(c: Context, v: Boolean) = put(c) { putBoolean("labels", v) }
    fun setCols(c: Context, v: Int) = put(c) { putInt("cols", v) }
    fun setRows(c: Context, v: Int) = put(c) { putInt("rows", v) }
    fun setPack(c: Context, v: String) = put(c) { putString("pack", v) }
    fun setParallax(c: Context, v: Boolean) = put(c) { putBoolean("parallax", v) }
    fun setBlur(c: Context, v: Boolean) = put(c) { putBoolean("blur", v) }
    fun setSpeed(c: Context, v: Int) = put(c) { putInt("speed", v) }
    fun setPageFx(c: Context, v: Int) = put(c) { putInt("page_fx", v) }
    fun setGlance(c: Context, v: Boolean) = put(c) { putBoolean("glance", v) }
    fun setSearch(c: Context, v: Boolean) = put(c) { putBoolean("search", v) }
    fun setTilt(c: Context, v: Boolean) = put(c) { putBoolean("tilt", v) }
    fun setLockAuto(c: Context, v: Boolean) = put(c) { putBoolean("lock_auto", v) }
    fun setClockWeight(c: Context, v: Int) = put(c) { putInt("clock_weight", v) }
    fun setClockStacked(c: Context, v: Boolean) = put(c) { putBoolean("clock_stacked", v) }
    fun touch(c: Context) = put(c) { }
}

/**
 * type: 0 = приложение, 1 = виджет, 2 = папка.
 * page = -1 -> док. Для папки: name = название, kids = приложения внутри.
 */
data class Item(
    var id: Long, var type: Int, var page: Int, var x: Int, var y: Int,
    var sx: Int = 1, var sy: Int = 1, var cn: String = "", var widgetId: Int = -1,
    var name: String = "", var kids: MutableList<String> = mutableListOf()
)

object Store {
    fun load(c: Context): MutableList<Item> {
        val out = mutableListOf<Item>()
        val s = Prefs.items(c) ?: return out
        try {
            val a = JSONArray(s)
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val kids = mutableListOf<String>()
                o.optJSONArray("k")?.let { ka -> for (j in 0 until ka.length()) kids.add(ka.getString(j)) }
                out.add(Item(o.getLong("id"), o.getInt("t"), o.getInt("p"), o.getInt("x"), o.getInt("y"),
                    o.getInt("sx"), o.getInt("sy"), o.getString("cn"), o.getInt("w"), o.optString("n", ""), kids))
            }
        } catch (e: Exception) { }
        return out
    }

    fun save(c: Context, list: List<Item>) {
        val a = JSONArray()
        for (i in list) a.put(JSONObject().apply {
            put("id", i.id); put("t", i.type); put("p", i.page); put("x", i.x); put("y", i.y)
            put("sx", i.sx); put("sy", i.sy); put("cn", i.cn); put("w", i.widgetId)
            put("n", i.name); put("k", JSONArray(i.kids))
        })
        Prefs.setItems(c, a.toString())
    }
}

data class AppEntry(val label: String, val cn: ComponentName, val info: LauncherActivityInfo)

object Repo {
    var apps: List<AppEntry> = emptyList()
        private set
    private var byKey = mapOf<String, AppEntry>()

    fun reload(c: Context) {
        val la = c.getSystemService(LauncherApps::class.java)
        apps = la.getActivityList(null, Process.myUserHandle())
            .filter { it.componentName.packageName != c.packageName }
            .map { AppEntry(it.label.toString(), it.componentName, it) }
            .sortedBy { it.label.lowercase() }
        byKey = apps.associateBy { it.cn.flattenToString() }
    }

    fun find(flat: String): AppEntry? = byKey[flat]
}
