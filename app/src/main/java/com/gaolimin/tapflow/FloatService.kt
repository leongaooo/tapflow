package com.gaolimin.tapflow

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

class FloatService : Service() {

    private lateinit var wm: WindowManager

    private var panelRoot: LinearLayout? = null
    private var pickerRoot: FrameLayout? = null
    private var runningBar: LinearLayout? = null
    private var runningBarText: TextView? = null

    private var countLabel: TextView? = null
    private var listLabel: TextView? = null
    private var intervalLabel: TextView? = null
    private var headerLabel: TextView? = null

    private var task: Task? = null
    private val actions = mutableListOf<AutoAction>()
    private var intervalMs = 800L
    private var running = false
    private var job: Job? = null
    private var tickJob: Job? = null
    private var runningStartAt = 0L
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    companion object {
        private const val DEFAULT_INTERVAL = 300L
        const val EXTRA_TASK_ID = "task_id"
        const val ACTION_TASKS_CHANGED = "com.gaolimin.tapflow.TASKS_CHANGED"

        /** 主界面用它判断能不能切任务 */
        @Volatile
        var isRunning = false
            private set
    }

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        TaskStore.migrateIfNeeded(this)
        loadTask(TaskStore.currentId(this))
        startInForeground()
        showPanel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // START_STICKY 被系统拉起时 intent 为 null，这时保持当前任务即可
        val wanted = intent?.getStringExtra(EXTRA_TASK_ID)
        if (wanted != null && wanted != task?.id) {
            if (running) {
                toast("先停止当前循环")
            } else {
                loadTask(wanted)
                refreshPanel()
            }
        }
        return START_STICKY
    }

    private fun loadTask(id: String?) {
        val t = TaskStore.byId(this, id) ?: TaskStore.current(this) ?: TaskStore.create(this, null)
        task = t
        actions.clear()
        actions.addAll(t.actions)
        intervalMs = t.intervalMs
    }

    /** 把当前内存里的动作写回任务，统一出口 */
    private fun persist() {
        val t = task ?: return
        t.actions = actions
        t.intervalMs = intervalMs
        TaskStore.saveTask(this, t)
        // 通知主界面刷新卡片（录制层是悬浮窗，不会触发 Activity 的生命周期）
        sendBroadcast(Intent(ACTION_TASKS_CHANGED).setPackage(packageName))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running = false
        isRunning = false
        job?.cancel()
        tickJob?.cancel()
        scope.cancel()
        removePanel()
        removeRunningBar()
        exitPicker()
        super.onDestroy()
    }

    // ---------------- 通知 ----------------

    private fun startInForeground() {
        val channelId = "tapflow"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(channelId, "循迹", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notif: Notification = Notification.Builder(this, channelId)
            .setContentTitle("循迹运行中")
            .setContentText("悬浮面板已就绪")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .build()
        startForeground(1, notif)
    }

    // ---------------- 主面板 ----------------

    private fun showPanel() {
        if (panelRoot != null) return

        val panelW = dp(168)
        val lp = WindowManager.LayoutParams(
            panelW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - panelW - dp(8)
            y = dp(180)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(0xF21C1C1E.toInt())
                setStroke(dp(1), 0x33FFFFFF)
            }
            setPadding(dp(10), dp(6), dp(10), dp(10))
        }

        val header = TextView(this).apply {
            text = task?.name ?: "循迹"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        headerLabel = header
        root.addView(header, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

        countLabel = TextView(this).apply {
            setTextColor(0xFF9E9E9E.toInt())
            textSize = 11f
            setPadding(dp(2), 0, 0, dp(4))
        }
        root.addView(countLabel, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

        listLabel = TextView(this).apply {
            setTextColor(0xFF7FD1FF.toInt())
            textSize = 11f
            setPadding(dp(2), 0, dp(2), dp(6))
            maxLines = 5
            minLines = 5   // 固定 5 行，按钮位置不随动作数跳动
        }
        root.addView(listLabel, LinearLayout.LayoutParams.MATCH_PARENT, dp(78))

        root.addView(rowOf(
            btn("● 录一笔", 0xFFC62828.toInt()) { root.postDelayed({ enterPicker() }, 220L) },
            btn("等待", 0xFF2F6E4F.toInt()) { addWait() }
        ))

        root.addView(rowOf(
            btn("开始循环", 0xFF1565C0.toInt()) { start() },
            btn("清空", 0xFF6D4C41.toInt()) { clearAll() }
        ))

        intervalLabel = btn("间隔 ${intervalMs}ms", 0xFF333333.toInt()) { cycleInterval() }
        root.addView(intervalLabel, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

        var dragDx = 0f
        var dragDy = 0f
        header.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    dragDx = e.rawX - lp.x
                    dragDy = e.rawY - lp.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = (e.rawX - dragDx).toInt()
                    lp.y = (e.rawY - dragDy).toInt()
                    wm.updateViewLayout(root, lp)
                    true
                }
                else -> false
            }
        }

        wm.addView(root, lp)
        panelRoot = root
        refreshPanel()
    }

    private fun removePanel() {
        panelRoot?.let { runCatching { wm.removeView(it) } }
        panelRoot = null
    }

    private fun rowOf(vararg views: View): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(3), 0, dp(3))
        }
        views.forEach { v ->
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.rightMargin = dp(3)
            row.addView(v, lp)
        }
        return row
    }

    private fun btn(text: String, color: Int = 0xFF3A3A3C.toInt(), onClick: () -> Unit): TextView =
        TextView(this).apply {
            this.text = text
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(9), dp(4), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(color)
            }
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun refreshPanel() {
        headerLabel?.text = task?.name ?: "循迹"
        countLabel?.text = "共 ${actions.size} 个动作"
        listLabel?.text = if (actions.isEmpty()) {
            "点「录一笔」，\n在屏幕上按住拖动"
        } else {
            val shown = minOf(5, actions.size)
            val base = actions.size - shown
            (0 until shown).joinToString("\n") { i ->
                "${base + i + 1}. ${actions[base + i].label()}"
            }
        }
        intervalLabel?.text = "间隔 ${intervalMs}ms"
    }

    // ---------------- 录制 ----------------

    private fun enterPicker() {
        if (pickerRoot != null) return
        if (running) {
            toast("先停止当前循环")
            return
        }

        // 录制期间主面板让位
        removePanel()

        val baseCount = actions.size
        val container = FrameLayout(this)

        val canvas = PickerView(this)
        container.addView(canvas, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        // 右上角胶囊
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(0xF21C1C1E.toInt())
                setStroke(dp(1), 0xFFE53935.toInt())
            }
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            minimumWidth = dp(92)
        }
        headerRow.addView(TextView(this).apply {
            text = "●"
            setTextColor(0xFFE53935.toInt())
            textSize = 11f
        })
        val countView = TextView(this).apply {
            text = "0"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(6), 0, dp(8), 0)
        }
        headerRow.addView(countView)
        val arrow = TextView(this).apply {
            text = "▾"
            setTextColor(0xFFBDBDBD.toInt())
            textSize = 11f
        }
        headerRow.addView(arrow)
        card.addView(headerRow)

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(12), dp(12))
            visibility = View.GONE
        }
        val titleView = TextView(this).apply {
            text = "录制中 · 已录 0 条"
            setTextColor(0xFFBDBDBD.toInt())
            textSize = 11f
            setPadding(0, 0, 0, dp(8))
        }
        body.addView(titleView)

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val doneBtn = miniBtn("✓ 完成", 0xFF2E7D32.toInt())
        val cancelBtn = miniBtn("✕ 取消", 0xFF424242.toInt())
        btnRow.addView(doneBtn)
        btnRow.addView(cancelBtn)
        body.addView(btnRow)
        card.addView(body)

        val cardLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END
        ).apply {
            topMargin = dp(44)
            rightMargin = dp(10)
        }
        container.addView(card, cardLp)

        // 拖动 + 点击展开
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startTop = 0
        var startRight = 0
        var dragging = false

        val touchHandler = View.OnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = e.rawX
                    downRawY = e.rawY
                    startTop = cardLp.topMargin
                    startRight = cardLp.rightMargin
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downRawX
                    val dy = e.rawY - downRawY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                    if (dragging) {
                        cardLp.topMargin = (startTop + dy).toInt().coerceAtLeast(0)
                        cardLp.rightMargin = (startRight - dx).toInt().coerceAtLeast(0)
                        card.layoutParams = cardLp
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging) {
                        body.visibility = if (body.visibility == View.GONE) View.VISIBLE else View.GONE
                        arrow.text = if (body.visibility == View.GONE) "▾" else "▴"
                    }
                    true
                }
                else -> true
            }
        }
        card.setOnTouchListener(touchHandler)
        headerRow.setOnTouchListener(touchHandler)

        var lpRef: WindowManager.LayoutParams? = null
        var undoAction: AutoAction? = null
        var undoJob: Job? = null

        val undoBtn = TextView(this).apply {
            text = "↩ 回退这次滑动"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(10), dp(20), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(0xF21C1C1E.toInt())
                setStroke(dp(1), 0xFFFFB74D.toInt())
            }
            visibility = View.GONE
        }
        container.addView(
            undoBtn,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply { bottomMargin = dp(150) }
        )

        canvas.onPicked = { sx, sy0, ex, ey0, rawDur ->
            // 屏幕最下面一条是系统手势区，注入的触摸会被它吃掉（实测 y=2233 点不动、y=2180 能点）。
            // 所以把录制点整体上移到安全线，录制补发和循环执行都用这个坐标，保持一致。
            val guardY = (resources.displayMetrics.heightPixels - dp(50)).toFloat()
            val rawDist = Math.hypot((ex - sx).toDouble(), (ey0 - sy0).toDouble())
            val isTap = rawDist < dp(24)
            // 点击整体上移到安全线；滑动的终点也做同样保护，避免手指落到手势区
            val sy = if (isTap) sy0.coerceAtMost(guardY) else sy0
            val ey = if (isTap) sy0.coerceAtMost(guardY) else ey0.coerceAtMost(guardY)
            val dist = if (isTap) 0.0 else Math.hypot((ex - sx).toDouble(), (ey - sy).toDouble())
            val action = if (isTap) {
                AutoAction(ActionType.TAP, sx, sy, sx, sy, 60L)
            } else {
                AutoAction(ActionType.SWIPE, sx, sy, ex, ey, slowSwipeDuration(dist))
            }
            replayUnderneath(container, lpRef, sx, sy, ex, ey, action.durationMs, isTap)

            if (!isTap) {
                undoAction = action
                undoBtn.visibility = View.VISIBLE
                undoJob?.cancel()
                undoJob = scope.launch {
                    delay(3500)
                    undoBtn.visibility = View.GONE
                    undoAction = null
                }
            }

            actions.add(action)
            task?.let {
                it.screenW = resources.displayMetrics.widthPixels
                it.screenH = resources.displayMetrics.heightPixels
            }
            persist()
            // 录第一笔时前台已经切到目标 App，这时候把任务名回填成「应用名 + 日期」
            task?.let { TaskStore.autoRenameIfNeeded(this, it, TapAccessibilityService.currentPackage) }
            persist()
            headerLabel?.text = task?.name ?: "循迹"
            val n = actions.size - baseCount
            countView.text = "$n"
            titleView.text = "录制中 · 已录 $n 条"
        }

        undoBtn.setOnClickListener {
            val a = undoAction ?: return@setOnClickListener
            undoAction = null
            undoJob?.cancel()
            undoBtn.visibility = View.GONE

            val idx = actions.indexOf(a)
            if (idx >= 0) {
                actions.removeAt(idx)
                persist()
                val n = actions.size - baseCount
                countView.text = "$n"
                titleView.text = "录制中 · 已录 $n 条"
            }

            val svc = TapAccessibilityService.instance
            val lpU = lpRef
            if (svc == null || lpU == null) return@setOnClickListener
            val notTouchable = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            scope.launch {
                lpU.flags = lpU.flags or notTouchable
                runCatching { wm.updateViewLayout(container, lpU) }
                delay(45)
                svc.swipeFrom(a.x2, a.y2, a.x1, a.y1, a.durationMs)
                delay(55)
                lpU.flags = lpU.flags and notTouchable.inv()
                runCatching { wm.updateViewLayout(container, lpU) }
            }
            toast("已回退这次滑动")
        }

        doneBtn.setOnClickListener { container.postDelayed({ finishPicker() }, 180L) }
        cancelBtn.setOnClickListener {
            container.postDelayed({
                while (actions.size > baseCount) actions.removeAt(actions.size - 1)
                persist()
                finishPicker()
                toast("已取消本次录制")
            }, 180L)
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }

        wm.addView(container, lp)
        lpRef = lp
        pickerRoot = container
    }

    /**
     * 慢速匀速滑动的时长：按屏幕像素算，速度压到约 800px/s，
     * 低于系统 fling 阈值，滚动量基本等于手指位移，不会甩飞。
     */
    private fun slowSwipeDuration(distPx: Double): Long =
        (distPx / 0.8).toLong().coerceIn(260L, 2400L)

    /**
     * 录完一笔后，让下层页面立刻执行同样的动作。
     * 做法：把录制层临时设为不可触摸 → 注入同一段手势 → 恢复。
     * 这样录制时看到的就是真实界面，后面的点位才能按实际画面来定。
     */
    private fun replayUnderneath(
        view: View,
        lpRef: WindowManager.LayoutParams?,
        sx: Float,
        sy: Float,
        ex: Float,
        ey: Float,
        dur: Long,
        isTap: Boolean
    ) {
        val svc = TapAccessibilityService.instance ?: run {
            toast("无障碍没开，这次只记了点、没带动页面")
            return
        }
        val lp = lpRef ?: return
        val notTouchable = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        scope.launch {
            // 直接摘掉录制层：改窗口 flags 在本机（荣耀）上不一定能让下层立刻收到注入的手势，
            // 移除窗口最稳，手势必然落到下面的 App 上。
            runCatching { wm.removeView(view) }
            delay(if (isTap) 60L else 70L)
            val r = if (isTap) {
                svc.tapAt(sx, sy)
            } else {
                svc.swipeFrom(sx, sy, ex, ey, dur.coerceIn(260L, 2400L))
            }
            android.util.Log.i("Tapflow", "replay: dispatched=$r at ($sx,$sy)->($ex,$ey)")
            delay(if (isTap) 90L else 60L)
            val lpNow = lpRef ?: return@launch
            runCatching { wm.addView(view, lpNow) }
        }
    }

    private fun finishPicker() {
        exitPicker()
        showPanel()
        refreshPanel()
    }

    private fun exitPicker() {
        pickerRoot?.let { runCatching { wm.removeView(it) } }
        pickerRoot = null
    }

    private fun miniBtn(text: String, color: Int): TextView =
        TextView(this).apply {
            this.text = text
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(color)
            }
            isClickable = true
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.rightMargin = dp(6)
            layoutParams = lp
        }

    private fun addWait() {
        if (running) {
            toast("先停止当前循环")
            return
        }
        actions.add(AutoAction(ActionType.WAIT, durationMs = 1000L))
        persist()
        refreshPanel()
        toast("已加入 1000ms 等待")
    }

    private fun clearAll() {
        if (running) {
            toast("先停止当前循环")
            return
        }
        val n = actions.size
        actions.clear()
        intervalMs = DEFAULT_INTERVAL
        persist()
        refreshPanel()
        toast("已清空 $n 个动作，间隔复原 300ms")
    }

    private fun cycleInterval() {
        val steps = listOf(300L, 500L, 800L, 1200L, 2000L, 3000L)
        val idx = steps.indexOf(intervalMs)
        intervalMs = steps[(idx + 1) % steps.size]
        persist()
        refreshPanel()
    }

    // ---------------- 执行 ----------------

    private fun start() {
        if (running) return
        if (!TapAccessibilityService.isReady()) {
            toast("请先在设置里开启「循迹自动点击」无障碍服务")
            return
        }
        if (actions.isEmpty()) {
            toast("还没有动作，先录一笔")
            return
        }
        val w = resources.displayMetrics.widthPixels
        val h = resources.displayMetrics.heightPixels
        val sw = task?.screenW ?: 0
        val sh = task?.screenH ?: 0
        if (sw > 0 && (abs(sw - w) > 16 || abs(sh - h) > 16)) {
            toast("屏幕尺寸和录制时不同（折叠/展开？），点位会偏")
        }

        running = true
        isRunning = true
        removePanel()
        showRunningBar()

        job = scope.launch {
            val svc = TapAccessibilityService.instance ?: return@launch
            var warned = false
            while (running) {
                for (a in actions) {
                    if (!running) break
                    val ok = when (a.type) {
                        ActionType.TAP -> svc.tapAt(a.x1, a.y1)
                        ActionType.SWIPE -> svc.swipeFrom(a.x1, a.y1, a.x2, a.y2, a.durationMs)
                        ActionType.WAIT -> true
                    }
                    if (!ok && !warned) {
                        warned = true
                        toast("第 ${actions.indexOf(a) + 1} 笔注入没成功（系统拒绝或超时）")
                    }
                    delay(if (a.type == ActionType.WAIT) a.durationMs else intervalMs)
                }
            }
        }
    }

    private fun stop() {
        running = false
        isRunning = false
        job?.cancel()
        job = null
        tickJob?.cancel()
        tickJob = null
        removeRunningBar()
        showPanel()
        toast("已停止")
    }

    private fun showRunningBar() {
        if (runningBar != null) return
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(0xF21C1C1E.toInt())
                setStroke(dp(1), 0xFFE53935.toInt())
            }
            setPadding(dp(14), dp(8), dp(8), dp(8))
        }
        bar.addView(TextView(this).apply {
            text = "●"
            setTextColor(0xFFE53935.toInt())
            textSize = 14f
        })
        runningBarText = TextView(this).apply {
            text = "运行中 00:00"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(8), 0, dp(12), 0)
        }
        bar.addView(runningBarText)
        bar.addView(TextView(this).apply {
            text = "停止"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(0xFFE53935.toInt())
            }
            setOnClickListener { stop() }
        })
        bar.setOnClickListener { stop() }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(56)
        }
        wm.addView(bar, lp)
        runningBar = bar

        runningStartAt = SystemClock.uptimeMillis()
        tickJob = scope.launch {
            while (true) {
                val sec = (SystemClock.uptimeMillis() - runningStartAt) / 1000
                runningBarText?.text = "运行中 %02d:%02d".format(sec / 60, sec % 60)
                delay(500)
            }
        }
    }

    private fun removeRunningBar() {
        runningBar?.let { runCatching { wm.removeView(it) } }
        runningBar = null
        runningBarText = null
    }

    // ---------------- 工具 ----------------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    /** 取点画布：几乎全透明，只画轨迹和准星 */
    private class PickerView(ctx: Context) : View(ctx) {

        var onPicked: ((Float, Float, Float, Float, Long) -> Unit)? = null

        private var sx = -1f
        private var sy = -1f
        private var ex = -1f
        private var ey = -1f
        private var downAt = 0L

        /** 刚显示时吞掉"点录一笔"那一指的残留事件，避免被录成一次点击 */
        private val ignoreUntil = SystemClock.uptimeMillis() + 450L
        private var ignoreSeq = false

        /** 上一笔的时间：补发时会临时改窗口 flags，会引诱系统重投递同一次按下，这里做冷却去重 */
        private var lastPickAt = 0L

        private val stroke = Paint().apply {
            color = Color.parseColor("#FF3B30")
            strokeWidth = 3f
            style = Paint.Style.STROKE
            isAntiAlias = true
        }
        private val fill = Paint().apply {
            color = Color.parseColor("#FF3B30")
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        private val textPaint = Paint().apply {
            color = Color.WHITE
            textSize = 32f
            isAntiAlias = true
            setShadowLayer(4f, 0f, 0f, Color.BLACK)
        }

        init {
            setBackgroundColor(0x14000000)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.action == MotionEvent.ACTION_DOWN) {
                val now = SystemClock.uptimeMillis()
                ignoreSeq = now < ignoreUntil || now - lastPickAt < 500L
                if (ignoreSeq) return true
            }
            if (ignoreSeq) return true
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.x
                    sy = e.y
                    ex = e.x
                    ey = e.y
                    downAt = SystemClock.uptimeMillis()
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    ex = e.x
                    ey = e.y
                    invalidate()
                }
                MotionEvent.ACTION_UP -> {
                    val loc = IntArray(2)
                    getLocationOnScreen(loc)
                    val dur = SystemClock.uptimeMillis() - downAt
                    lastPickAt = SystemClock.uptimeMillis()
                    onPicked?.invoke(loc[0] + sx, loc[1] + sy, loc[0] + e.x, loc[1] + e.y, dur)
                    sx = -1f
                    invalidate()
                }
            }
            return true
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (sx < 0) return

            val thin = Paint(stroke).apply {
                strokeWidth = 1.5f
                color = 0x88FF3B30.toInt()
            }
            canvas.drawLine(0f, ey, width.toFloat(), ey, thin)
            canvas.drawLine(ex, 0f, ex, height.toFloat(), thin)

            if (Math.hypot((ex - sx).toDouble(), (ey - sy).toDouble()) > 8) {
                canvas.drawLine(sx, sy, ex, ey, stroke)
                canvas.drawCircle(sx, sy, 14f, stroke)
            }
            canvas.drawCircle(ex, ey, 26f, stroke)
            canvas.drawCircle(ex, ey, 8f, fill)

            val dist = Math.hypot((ex - sx).toDouble(), (ey - sy).toDouble()).toInt()
            val tapThresh = 24 * resources.displayMetrics.density
            val label = if (dist < tapThresh) {
                "点击"
            } else {
                val dyPx = abs(ey - sy).toInt()
                val upDown = if (ey < sy) "↑ 上滚" else "↓ 下滚"
                "$upDown ≈ ${dyPx}px"
            }
            canvas.drawText(label, ex + 34f, ey - 30f, textPaint)
        }
    }
}