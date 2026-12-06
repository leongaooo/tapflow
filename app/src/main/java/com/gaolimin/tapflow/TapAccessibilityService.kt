package com.gaolimin.tapflow

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import kotlin.coroutines.resume
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.suspendCoroutine

/**
 * 只做一件事：在屏幕坐标上注入手势。
 * 使用 dispatchGesture，不需要 root，但需要用户在系统设置里手动开启本服务。
 */
class TapAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: TapAccessibilityService? = null
            private set

        /** 最近一次切到的前台应用包名，用于给任务自动命名 */
        @Volatile
        var currentPackage: String? = null
            private set

        private const val SELF_PKG = "com.gaolimin.tapflow"

        fun isReady(): Boolean = instance != null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 只在窗口切换时记一下前台是哪个应用（用于给任务自动命名），不做别的判断。
        if (event == null) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == SELF_PKG) return
        currentPackage = pkg
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    suspend fun tapAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        return withTimeoutOrNull(1200L) { dispatchStroke(path, 60L) } ?: false
    }

    /**
     * 按录制时的起点、终点和时长原样复现滑动。
     * durationMs 是手指实际按压时长，做防抖裁剪。
     */
    suspend fun swipeFrom(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long
    ): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        return withTimeoutOrNull(durationMs.coerceIn(80L, 2000L) + 1200L) {
            dispatchStroke(path, durationMs.coerceIn(80L, 2000L))
        } ?: false
    }

    private suspend fun dispatchStroke(path: Path, durationMs: Long): Boolean =
        suspendCoroutine { cont ->
            var resumed = false
            fun finish(result: Boolean) {
                if (!resumed) {
                    resumed = true
                    cont.resume(result)
                }
            }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
                .build()
            val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) = finish(true)
                override fun onCancelled(gestureDescription: GestureDescription?) = finish(false)
            }, null)
            if (!accepted) finish(false)
        }
}