package com.veera.tamilplayer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class Hist(val uri: String, val name: String, var pos: Long, var dur: Long, var ts: Long)

/** Recently played videos + resume position (kept in SharedPreferences). */
object History {
    private const val PREF = "veera_hist"
    private const val KEY = "items"
    private const val MAX = 30

    fun load(ctx: Context): List<Hist> {
        val out = ArrayList<Hist>()
        try {
            val a = JSONArray(ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Hist(o.getString("uri"), o.optString("name", "video"), o.optLong("pos"), o.optLong("dur"), o.optLong("ts")))
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun save(ctx: Context, l: List<Hist>) {
        val a = JSONArray()
        for (h in l.take(MAX)) {
            a.put(JSONObject().put("uri", h.uri).put("name", h.name).put("pos", h.pos).put("dur", h.dur).put("ts", h.ts))
        }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, a.toString()).apply()
    }

    fun find(ctx: Context, uri: String): Hist? = load(ctx).firstOrNull { it.uri == uri }

    fun upsert(ctx: Context, uri: String, name: String, pos: Long, dur: Long) {
        val l = load(ctx).toMutableList()
        l.removeAll { it.uri == uri }
        l.add(0, Hist(uri, name, pos, dur, System.currentTimeMillis()))
        save(ctx, l)
    }

    fun remove(ctx: Context, uri: String) {
        save(ctx, load(ctx).filter { it.uri != uri })
    }
}
