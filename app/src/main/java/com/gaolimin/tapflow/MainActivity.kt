package com.gaolimin.tapflow

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private var statusView: TextView? = null
    private var taskContainer: LinearLayout? = null
    private var receiverOn = false

    private val taskReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshTasks()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        TaskStore.migrateIfNeeded(this)

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(48), dp(20), dp(32))
        }
        scroll.addView(root)
        setContentView(scroll)

        root.addView(TextView(this).apply {
            text = "循迹"
            textSize = 26f
            setTypeface(null, Typeface.BOLD)
        })

        root.addView(TextView(this).apply {
            text = "把几笔操作存成一个任务，让它循环重放"
            textSize = 13f
            setPadding(0, dp(4), 0, dp(16))
            setTextColor(0xFF888888.toInt())
        })

        statusView = TextView(this).apply {
            textSize = 13f
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(0xFFF5F5F5.toInt())
            }
        }
        root.addView(statusView)

        root.addView(rowOf(
            action("① 悬浮窗权限", 0xFF1565C0.toInt()) {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            },
            action("② 无障碍服务", 0xFF1565C0.toInt()) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                Toast.makeText(this, "找到「循迹自动点击」并开启", Toast.LENGTH_LONG).show()
            }
        ), topMargin(dp(10)))

        root.addView(TextView(this).apply {
            text = "我的任务"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(24), 0, dp(10))
        })

        taskContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(
            taskContainer,
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )

        root.addView(action("＋ 新建任务", 0xFF2E7D32.toInt()) { newTask() }, topMargin(dp(10)))

        root.addView(action("关闭悬浮面板", 0xFF9E9E9E.toInt()) {
            stopService(Intent(this, FloatService::class.java))
            Toast.makeText(this, "已关闭悬浮面板", Toast.LENGTH_SHORT).show()
        }, topMargin(dp(10)))

        root.addView(TextView(this).apply {
            text = "用法：点一张任务卡 → 悬浮面板启动 → 点「● 录一笔」，在屏幕上层短按＝点击、按住拖动＝滑动。每笔录完都会立刻在身后的 App 里执行一次，照着真实界面继续录下一步 → 点右上角小胶囊展开「完成」→ 回面板点「开始循环」。\n\n任务名会自动按「应用名 + 日期」生成，想改成自己的叫法，点卡片右边的 ⋯ 就行。"
            textSize = 12f
            setPadding(0, dp(24), 0, 0)
            setTextColor(0xFF888888.toInt())
        })

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshTasks()
        if (!receiverOn) {
            val filter = IntentFilter(FloatService.ACTION_TASKS_CHANGED)
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(taskReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(taskReceiver, filter)
            }
            receiverOn = true
        }
    }

    override fun onPause() {
        if (receiverOn) {
            runCatching { unregisterReceiver(taskReceiver) }
            receiverOn = false
        }
        super.onPause()
    }

    private fun refreshStatus() {
        val overlay = Settings.canDrawOverlays(this)
        val acc = TapAccessibilityService.isReady()
        statusView?.text = buildString {
            append(if (overlay) "✅ 悬浮窗权限已开" else "❌ 悬浮窗权限未开")
            append("　")
            append(if (acc) "✅ 无障碍已开" else "❌ 无障碍未开")
        }
    }

    private fun refreshTasks() {
        val box = taskContainer ?: return
        box.removeAllViews()

        val all = TaskStore.loadAll(this)
        if (all.isEmpty()) {
            box.addView(TextView(this).apply {
                text = "还没有任务，点下面「＋ 新建任务」开始"
                textSize = 13f
                setTextColor(0xFF999999.toInt())
                setPadding(dp(4), dp(14), dp(4), dp(14))
            })
            return
        }

        val curId = TaskStore.currentId(this)
        all.sortedByDescending { it.updatedAt }.forEach { t ->
            box.addView(
                taskCard(t, t.id == curId),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            )
        }
    }

    private fun taskCard(t: Task, isCurrent: Boolean): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(6), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(if (isCurrent) 0xFFFFF4F3.toInt() else 0xFFF5F5F5.toInt())
                if (isCurrent) setStroke(dp(1), 0xFFE53935.toInt())
            }
            isClickable = true
            setOnClickListener { onTaskClick(t) }
        }

        val icon = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            val d = if (t.pkg.isNotEmpty()) TaskStore.appIcon(this@MainActivity, t.pkg) else null
            if (d != null) {
                setImageDrawable(d)
            } else {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xFFCFCFCF.toInt())
                }
            }
        }
        card.addView(
            icon,
            LinearLayout.LayoutParams(dp(36), dp(36)).apply { rightMargin = dp(12) }
        )

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            text = t.name
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        col.addView(TextView(this).apply {
            text = "${t.actions.size} 个动作 · ${fmtTime(t.updatedAt)}"
            textSize = 12f
            setTextColor(0xFF888888.toInt())
            setPadding(0, dp(3), 0, 0)
        })
        card.addView(
            col,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        val more = TextView(this).apply {
            text = "⋯"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(0xFF777777.toInt())
            setPadding(dp(12), dp(2), dp(12), dp(2))
            isClickable = true
            setOnClickListener { showMenu(it, t) }
        }
        card.addView(more)

        return card
    }

    private fun showMenu(anchor: View, t: Task) {
        val pop = PopupMenu(this, anchor)
        pop.menu.add("改名")
        pop.menu.add("复制")
        pop.menu.add("删除")
        pop.setOnMenuItemClickListener { item ->
            when (item.title.toString()) {
                "改名" -> askRename(t)
                "复制" -> {
                    TaskStore.duplicate(this, t.id)
                    refreshTasks()
                    Toast.makeText(this, "已复制一份", Toast.LENGTH_SHORT).show()
                }
                "删除" -> confirmDelete(t)
            }
            true
        }
        pop.show()
    }

    private fun askRename(t: Task) {
        val et = EditText(this).apply {
            setText(t.name)
            setSelection(t.name.length)
            setSingleLine()
        }
        val wrap = LinearLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(et, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        AlertDialog.Builder(this)
            .setTitle("任务名")
            .setView(wrap)
            .setPositiveButton("保存") { _, _ ->
                TaskStore.rename(this, t.id, et.text.toString())
                refreshTasks()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmDelete(t: Task) {
        AlertDialog.Builder(this)
            .setTitle("删除「${t.name}」？")
            .setMessage("这套动作会一起删掉，不能恢复。")
            .setPositiveButton("删除") { _, _ ->
                if (t.id == TaskStore.currentId(this) && FloatService.isRunning) {
                    Toast.makeText(this, "这个任务正在跑，先停止", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                TaskStore.delete(this, t.id)
                refreshTasks()
                Toast.makeText(this, "已删除", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun onTaskClick(t: Task) {
        if (FloatService.isRunning) {
            Toast.makeText(this, "先停止当前循环，再切换任务", Toast.LENGTH_SHORT).show()
            return
        }
        launchPanel(t.id)
    }

    private fun newTask() {
        if (FloatService.isRunning) {
            Toast.makeText(this, "先停止当前循环", Toast.LENGTH_SHORT).show()
            return
        }
        val t = TaskStore.create(this, foregroundPkg())
        refreshTasks()
        launchPanel(t.id)
    }

    private fun launchPanel(taskId: String) {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "先给悬浮窗权限（上面的①）", Toast.LENGTH_SHORT).show()
            return
        }
        TaskStore.setCurrentId(this, taskId)
        val i = Intent(this, FloatService::class.java)
            .putExtra(FloatService.EXTRA_TASK_ID, taskId)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
        moveTaskToBack(true)
    }

    /** 新建任务时尽量猜一下目标应用：拿不到（在桌面、或在循迹自己里）就留空，录完第一笔再回填 */
    private fun foregroundPkg(): String? {
        val p = TapAccessibilityService.currentPackage ?: return null
        if (p == packageName) return null
        if (p.contains("launcher", ignoreCase = true)) return null
        return p
    }

    private fun fmtTime(ms: Long): String {
        val now = System.currentTimeMillis()
        val fmt = if (now - ms < 24 * 3600 * 1000L) "HH:mm" else "MM-dd HH:mm"
        return SimpleDateFormat(fmt, Locale.getDefault()).format(Date(ms))
    }

    private fun action(text: String, color: Int, onClick: () -> Unit): TextView =
        TextView(this).apply {
            this.text = text
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(13), dp(6), dp(13))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(color)
            }
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun rowOf(vararg views: View): LinearLayout {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        views.forEachIndexed { i, v ->
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            if (i > 0) lp.leftMargin = dp(8)
            row.addView(v, lp)
        }
        return row
    }

    private fun topMargin(px: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = px }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}