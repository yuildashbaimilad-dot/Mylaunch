package com.example.launcher

import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.core.content.res.ResourcesCompat
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File

/** Иконки: своя картинка > иконпак (ADW/Nova appfilter.xml) > системная. */
object Icons {
    private var packKey = "\u0000"
    private var packRes: Resources? = null
    private var map: Map<String, String> = emptyMap()

    fun customFile(c: Context, e: AppEntry) =
        File(File(c.filesDir, "icons"), "${e.cn.packageName}_${e.cn.className}.png")

    fun clearCustom(c: Context) { File(c.filesDir, "icons").deleteRecursively() }

    fun availablePacks(c: Context): List<Pair<String, String>> {
        val pm = c.packageManager
        val out = LinkedHashMap<String, String>()
        for (a in listOf("org.adw.launcher.THEMES", "com.novalauncher.THEME"))
            for (ri in pm.queryIntentActivities(Intent(a), 0))
                out[ri.activityInfo.packageName] = ri.loadLabel(pm).toString()
        return out.map { it.key to it.value }
    }

    fun ensure(c: Context) {
        val p = Prefs.pack(c)
        if (p == packKey) return
        packKey = p; packRes = null; map = emptyMap()
        if (p.isEmpty()) return
        try {
            val res = c.packageManager.getResourcesForApplication(p)
            val xid = res.getIdentifier("appfilter", "xml", p)
            val parser: XmlPullParser = if (xid != 0) res.getXml(xid) else
                XmlPullParserFactory.newInstance().newPullParser().apply {
                    setInput(res.assets.open("appfilter.xml"), null)
                }
            val m = HashMap<String, String>()
            var ev = parser.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && parser.name == "item") {
                    val comp = parser.getAttributeValue(null, "component")
                    val dr = parser.getAttributeValue(null, "drawable")
                    if (comp != null && dr != null && comp.startsWith("ComponentInfo{") && comp.endsWith("}"))
                        m[comp.substring(14, comp.length - 1)] = dr
                }
                ev = parser.next()
            }
            packRes = res; map = m
        } catch (ex: Exception) { packRes = null; map = emptyMap() }
    }

    fun load(c: Context, e: AppEntry): Drawable {
        ensure(c)
        val f = customFile(c, e)
        if (f.exists()) BitmapFactory.decodeFile(f.path)?.let { return BitmapDrawable(c.resources, it) }
        val name = map["${e.cn.packageName}/${e.cn.className}"]
        val r = packRes
        if (name != null && r != null) {
            val id = r.getIdentifier(name, "drawable", packKey)
            if (id != 0) try {
                ResourcesCompat.getDrawable(r, id, null)?.let { return it }
            } catch (ex: Exception) { }
        }
        return e.info.getBadgedIcon(0)
    }
}
