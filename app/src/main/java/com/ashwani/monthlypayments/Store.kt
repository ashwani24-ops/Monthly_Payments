package com.ashwani.monthlypayments

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth

/** The app's data lives here (the screen sends every change); notifications and the widget read it too. */
object Store {
    const val PREFS = "payments"
    private const val KEY_STATE = "state"

    data class Entry(
        val id: String,
        val name: String,
        val key: String,          // month, "2026-12"
        val due: LocalDate?,      // null when the item has no due day
        val amount: Double,
        val lead: Int,            // reminder days before due; -1 = no reminder
        val varies: Boolean
    ) {
        val monthEnd: LocalDate get() = YearMonth.parse(key).atEndOfMonth()
    }

    fun prefs(ctx: Context): SharedPreferences = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun raw(ctx: Context): String? = prefs(ctx).getString(KEY_STATE, null)

    fun load(ctx: Context): JSONObject? = try {
        raw(ctx)?.let { JSONObject(it) }
    } catch (e: Exception) {
        null
    }

    @Synchronized
    fun save(ctx: Context, json: String) {
        prefs(ctx).edit().putString(KEY_STATE, json).commit()
    }

    fun settings(s: JSONObject?): JSONObject = s?.optJSONObject("settings") ?: JSONObject()

    fun isPaid(s: JSONObject, id: String, key: String): Boolean =
        s.optJSONObject("months")?.optJSONObject(key)?.has(id) == true

    fun schedule(s: JSONObject): List<Entry> {
        val arr = s.optJSONArray("schedule") ?: return emptyList()
        val out = ArrayList<Entry>()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val key = e.optString("key", "")
            if (key.length != 7) continue
            val dueStr = e.optString("due", "")
            val due = try {
                if (dueStr.isEmpty()) null else LocalDate.parse(dueStr)
            } catch (x: Exception) {
                null
            }
            val amt = e.optDouble("amount", 0.0)
            out.add(
                Entry(
                    e.optString("id", ""), e.optString("name", "Payment"), key, due,
                    if (amt.isNaN()) 0.0 else amt, e.optInt("lead", -1), e.optBoolean("varies", false)
                )
            )
        }
        return out
    }

    /** Used by the notification's "Mark paid" button. Returns the item name if something changed. */
    @Synchronized
    fun markPaid(ctx: Context, id: String, key: String): String? {
        val s = load(ctx) ?: return null
        val months = s.optJSONObject("months") ?: JSONObject().also { s.put("months", it) }
        val m = months.optJSONObject(key) ?: JSONObject().also { months.put(key, it) }
        if (m.has(id)) return null
        val entry = schedule(s).firstOrNull { it.id == id && it.key == key }
        val rec = JSONObject()
            .put("date", LocalDate.now().toString())
            .put("via", "")
            .put("ref", "")
        if (entry != null && !entry.varies && entry.amount > 0) rec.put("amount", entry.amount) else rec.put("amount", "")
        m.put(id, rec)
        save(ctx, s.toString())
        return entry?.name ?: "Payment"
    }
}
