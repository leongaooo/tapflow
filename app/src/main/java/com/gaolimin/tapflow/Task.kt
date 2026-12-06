package com.gaolimin.tapflow

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * 一个任务 = 一套动作 + 一个名字 + 录制时所在的应用。
 * 所有任务存在本地 SharedPreferences 里，不联网。
 */
data class Task(
    val id: String,
    var name: String,
    var pkg: String,
    var intervalMs: Long,
    var screenW: Int,
    var screenH: Int,
    var createdAt: Long,
    var updatedAt: Long,
    /** 用户手动改过名字，录制时不再自动覆盖 */
    var nameManual: Boolean,
    var actions: MutableList<AutoAction> = mutableListOf()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("pkg", pkg)
        put("intervalMs", intervalMs)
        put("w", screenW)
        put("h", screenH)
        put("createdAt", createdAt)
        put("updatedAt", updatedAt)
        put("nameManual", nameManual)
        val arr = JSONArray()
        actions.forEach { arr.put(it.toJson()) }
        put("actions", arr)
    }

    companion object {
        fun fromJson(o: JSONObject): Task {
            val list = mutableListOf<AutoAction>()
            val arr = o.optJSONArray("actions") ?: JSONArray()
            for (i in 0 until arr.length()) {
                runCatching { list.add(AutoAction.fromJson(arr.getJSONObject(i))) }
            }
            return Task(
                id = o.optString("id").ifEmpty { UUID.randomUUID().toString() },
                name = o.optString("name", "未命名"),
                pkg = o.optString("pkg", ""),
                intervalMs = o.optLong("intervalMs", 300L),
                screenW = o.optInt("w", 0),
                screenH = o.optInt("h", 0),
                createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                updatedAt = o.optLong("updatedAt", System.currentTimeMillis()),
                nameManual = o.optBoolean("nameManual", false),
                actions = list
            )
        }
    }
}

object TaskStore {

    private const val TAG = "TapFlow"
    private const val PREF = "tapflow_tasks"
    private const val KEY_TASKS = "tasks"
    private const val KEY_CURRENT = "current_id"
    private const val SELF_PKG = "com.gaolimin.tapflow"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun loadAll(ctx: Context): MutableList<Task> {
        val raw = prefs(ctx).getString(KEY_TASKS, "[]") ?: "[]"
        val list = mutableListOf<Task>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) list.add(Task.fromJson(arr.getJSONObject(i)))
        }.onFailure { Log.w(TAG, "load tasks failed", it) }
        return list
    }

    fun saveAll(ctx: Context, list: List<Task>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs(ctx).edit().putString(KEY_TASKS, arr.toString()).apply()
    }

    fun currentId(ctx: Context): String? = prefs(ctx).getString(KEY_CURRENT, null)

    fun setCurrentId(ctx: Context, id: String) {
        prefs(ctx).edit().putString(KEY_CURRENT, id).apply()
    }

    fun current(ctx: Context): Task? {
        val all = loadAll(ctx)
        if (all.isEmpty()) return null
        val id = currentId(ctx)
        return all.firstOrNull { it.id == id } ?: all.first()
    }

    fun byId(ctx: Context, id: String?): Task? {
        if (id == null) return null
        return loadAll(ctx).firstOrNull { it.id == id }
    }

    fun saveTask(ctx: Context, task: Task) {
        val all = loadAll(ctx)
        task.updatedAt = System.currentTimeMillis()
        val idx = all.indexOfFirst { it.id == task.id }
        if (idx >= 0) all[idx] = task else all.add(task)
        saveAll(ctx, all)
    }

    fun create(ctx: Context, pkg: String?): Task {
        val all = loadAll(ctx)
        val now = System.currentTimeMillis()
        val safePkg = pkg?.takeIf { it.isNotEmpty() && it != SELF_PKG } ?: ""
        val t = Task(
            id = UUID.randomUUID().toString(),
            name = autoName(ctx, safePkg, all),
            pkg = safePkg,
            intervalMs = 300L,
            screenW = 0,
            screenH = 0,
            createdAt = now,
            updatedAt = now,
            nameManual = false
        )
        all.add(t)
        saveAll(ctx, all)
        setCurrentId(ctx, t.id)
        return t
    }

    fun delete(ctx: Context, id: String) {
        val all = loadAll(ctx)
        all.removeAll { it.id == id }
        saveAll(ctx, all)
        if (currentId(ctx) == id) {
            val next = all.firstOrNull()
            if (next != null) setCurrentId(ctx, next.id)
            else prefs(ctx).edit().remove(KEY_CURRENT).apply()
        }
    }

    fun duplicate(ctx: Context, id: String): Task? {
        val all = loadAll(ctx)
        val src = all.firstOrNull { it.id == id } ?: return null
        val now = System.currentTimeMillis()
        val copy = src.copy(
            id = UUID.randomUUID().toString(),
            name = uniqueName(all.map { it.name }.toSet(), src.name + " 副本"),
            actions = src.actions.toMutableList(),
            createdAt = now,
            updatedAt = now
        )
        all.add(copy)
        saveAll(ctx, all)
        return copy
    }

    fun rename(ctx: Context, id: String, newName: String) {
        val all = loadAll(ctx)
        val t = all.firstOrNull { it.id == id } ?: return
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        t.name = trimmed
        t.nameManual = true
        t.updatedAt = System.currentTimeMillis()
        saveAll(ctx, all)
    }

    /**
     * 录制过程中自动命名为「应用名 12-06」。用户手动改过名的不动；
     * 同一个应用不重复改（跨天除外，靠 updatedAt 判断）。
     */
    fun autoRenameIfNeeded(ctx: Context, task: Task, pkg: String?) {
        if (task.nameManual) return
        val safePkg = pkg?.takeIf { it.isNotEmpty() && it != SELF_PKG } ?: return
        if (task.pkg == safePkg) return
        task.pkg = safePkg
        val others = loadAll(ctx).filter { it.id != task.id }
        task.name = autoName(ctx, safePkg, others)
        saveTask(ctx, task)
    }

    fun autoName(ctx: Context, pkg: String, existing: List<Task>): String {
        val date = SimpleDateFormat("MM-dd", Locale.getDefault()).format(Date())
        val base = if (pkg.isEmpty()) {
            "新任务 $date"
        } else {
            // 取不到应用名时用包名最后一段，比整串 com.xxx.yyy 好认
            val label = appLabel(ctx, pkg) ?: pkg.substringAfterLast('.').ifEmpty { pkg }
            "$label $date"
        }
        val samePkgNames = existing.filter { it.pkg == pkg }.map { it.name }.toSet()
        return uniqueName(samePkgNames, base)
    }

    private fun uniqueName(existing: Set<String>, base: String): String {
        if (base !in existing) return base
        var i = 2
        while ("$base ($i)" in existing) i++
        return "$base ($i)"
    }

    fun appLabel(ctx: Context, pkg: String): String? = runCatching {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrNull()

    fun appIcon(ctx: Context, pkg: String): Drawable? = runCatching {
        ctx.packageManager.getApplicationIcon(pkg)
    }.getOrNull()

    /**
     * 首次启动迁移：老版本只存了一套 actions，把它包成一张「默认任务」。
     * 全新安装、没有任何老数据时，也建一个空任务兜底，保证服务永远有当前任务。
     */
    fun migrateIfNeeded(ctx: Context) {
        if (prefs(ctx).contains(KEY_TASKS)) return
        val oldPrefs = ctx.getSharedPreferences("tapflow_prefs", Context.MODE_PRIVATE)
        val oldActions = ActionStore.load(ctx)
        val now = System.currentTimeMillis()
        val t = Task(
            id = UUID.randomUUID().toString(),
            name = if (oldActions.isEmpty()) autoName(ctx, "", emptyList()) else "默认任务",
            pkg = "",
            intervalMs = runCatching { oldPrefs.getLong("interval_ms", 300L) }.getOrDefault(300L),
            screenW = oldPrefs.getInt("screen_w", 0),
            screenH = oldPrefs.getInt("screen_h", 0),
            createdAt = now,
            updatedAt = now,
            nameManual = oldActions.isNotEmpty(),
            actions = oldActions.toMutableList()
        )
        saveAll(ctx, listOf(t))
        setCurrentId(ctx, t.id)
    }
}