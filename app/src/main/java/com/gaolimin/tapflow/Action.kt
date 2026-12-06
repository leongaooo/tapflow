package com.gaolimin.tapflow

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

enum class ActionType { TAP, SWIPE, WAIT }

data class AutoAction(
    val type: ActionType,
    val x1: Float = 0f,
    val y1: Float = 0f,
    val x2: Float = 0f,
    val y2: Float = 0f,
    val durationMs: Long = 0L
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("type", type.name)
        put("x1", x1.toDouble())
        put("y1", y1.toDouble())
        put("x2", x2.toDouble())
        put("y2", y2.toDouble())
        put("durationMs", durationMs)
    }

    fun label(): String = when (type) {
        ActionType.TAP -> "点击 (${x1.toInt()}, ${y1.toInt()})"
        ActionType.SWIPE -> "滑动 (${x1.toInt()}, ${y1.toInt()}) → (${x2.toInt()}, ${y2.toInt()})"
        ActionType.WAIT -> "等待 ${durationMs}ms"
    }

    companion object {
        fun fromJson(o: JSONObject) = AutoAction(
            type = ActionType.valueOf(o.getString("type")),
            x1 = o.optDouble("x1", 0.0).toFloat(),
            y1 = o.optDouble("y1", 0.0).toFloat(),
            x2 = o.optDouble("x2", 0.0).toFloat(),
            y2 = o.optDouble("y2", 0.0).toFloat(),
            durationMs = o.optLong("durationMs", 0L)
        )
    }
}

object ActionStore {
    private const val TAG = "TapFlow"
    private const val PREF = "tapflow_prefs"
    private const val KEY_ACTIONS = "actions"
    private const val KEY_INTERVAL = "interval_ms"
    private const val KEY_W = "screen_w"
    private const val KEY_H = "screen_h"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun load(ctx: Context): MutableList<AutoAction> {
        val raw = prefs(ctx).getString(KEY_ACTIONS, "[]") ?: "[]"
        val list = mutableListOf<AutoAction>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) list.add(AutoAction.fromJson(arr.getJSONObject(i)))
        } catch (e: Exception) {
            Log.w(TAG, "load actions failed", e)
        }
        return list
    }

    fun save(ctx: Context, list: List<AutoAction>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs(ctx).edit().putString(KEY_ACTIONS, arr.toString()).apply()
    }

    fun interval(ctx: Context): Long = prefs(ctx).getLong(KEY_INTERVAL, 800L)

    fun setInterval(ctx: Context, ms: Long) {
        prefs(ctx).edit().putLong(KEY_INTERVAL, ms).apply()
    }

    fun saveScreen(ctx: Context, w: Int, h: Int) {
        prefs(ctx).edit().putInt(KEY_W, w).putInt(KEY_H, h).apply()
    }

    fun screenW(ctx: Context): Int = prefs(ctx).getInt(KEY_W, 0)

    fun screenH(ctx: Context): Int = prefs(ctx).getInt(KEY_H, 0)
}