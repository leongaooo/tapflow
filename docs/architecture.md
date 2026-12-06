# 实现说明

这份文档记录几个关键的实现取舍，以及踩过的坑。改动核心逻辑前建议先读一遍。

## 组件关系

```text
┌─────────────────────────────────────────────┐
│  MainActivity                               │
│  任务列表 / 权限入口 / 新建任务              │
└───────────────┬─────────────────────────────┘
                │ startForegroundService(task_id)
                ▼
┌─────────────────────────────────────────────┐
│  FloatService（前台服务）                    │
│                                             │
│  ┌────────────┐  ┌────────────┐  ┌────────┐ │
│  │ 控制面板    │  │ 录制层      │  │ 运行条  │ │
│  │ LinearLayout│ │ FrameLayout │  │ 计时   │ │
│  └────────────┘  └─────┬──────┘  └────────┘ │
│                        │ 手势回调            │
│                        ▼                    │
│              ┌──────────────────┐           │
│              │ 执行循环（协程）   │           │
│              └────────┬─────────┘           │
└───────────────────────┼─────────────────────┘
                        │
                        ▼
┌─────────────────────────────────────────────┐
│  TapAccessibilityService                    │
│  dispatchGesture(path, duration)            │
│  + 缓存 TYPE_WINDOW_STATE_CHANGED 的包名     │
└─────────────────────────────────────────────┘
```

三个窗口都挂在同一个 `WindowManager` 上，类型是 `TYPE_APPLICATION_OVERLAY`。

## 为什么用无障碍服务而不是别的方式

| 方案 | 结论 |
|---|---|
| `AccessibilityService.dispatchGesture` | ✅ 无需 root，官方接口，能注入任意坐标的手势 |
| `adb shell input tap` | ❌ 需要连接电脑，失去了「手机上自己跑」的意义 |
| `MediaProjection` + `Instrumentation` | ❌ 每次都要用户确认授权，无法无人值守 |
| root + `sendevent` | ❌ 需要解锁 Bootloader，多数国产机不支持 |
| 厂商自带的宏 / 连点器 | ❌ 只支持固定点位，不能录滑动 |

`dispatchGesture` 的限制是：注入的手势会被系统当成真实触摸，因此**同样受系统手势区、导航栏等系统级拦截影响**——这一点直接引出了下面「安全线」的设计。

## 坐标系统与安全线

所有坐标都是**屏幕绝对坐标**（物理像素），在 `PickerView` 的 `ACTION_UP` 里通过 `getLocationOnScreen` 换算得到。

关键的一条规则：

```kotlin
val guardY = displayMetrics.heightPixels - dp(50)
```

屏幕最下方约 150–180px 属于系统手势区，注入的触摸会被它吃掉。实测在 2156×2344 的设备上：`y = 2233` 点「立即沟通」纹丝不动，`y = 2180` 就能进下一页。

所以录制时做了两件事：

1. 用**原始坐标**判断这是点击还是滑动（`rawDist < dp(24)`），避免先 clamp 再判距离导致点击被误判成滑动；
2. 点击的落点、滑动的终点都 `coerceAtMost(guardY)`。

录制时的补发和循环执行共用同一套处理后坐标，保证「录的时候看到什么，跑的时候就发生什么」。

## 慢速滑动

`dispatchGesture` 的滑动如果太快，系统会把它识别成 fling，滚动距离由速度和惯性决定，跟手指位移对不上——用户没法预期「滑一下滚了多少」。

所以滑动时长按距离算，把速度压到约 800px/s：

```kotlin
fun slowSwipeDuration(distPx: Double): Long =
    (distPx / 0.8).toLong().coerceIn(260L, 2400L)
```

这个速度低于系统的 fling 阈值，滚动量基本等于手指位移。代价是滑动变慢（1100px 要 1.4 秒），但对于「可预期」这个目标，慢是可以接受的。

## 录制层的移除与重加

录制时需要让用户看到「身后那个 App 对这笔操作的真实反应」，所以录完一笔要把同样的手势补发给下层应用。

问题是：录制层是一个全屏的 `TYPE_APPLICATION_OVERLAY` 窗口，它会挡住手势。

最初的做法是把窗口 flags 加上 `FLAG_NOT_TOUCHABLE` 再 `updateViewLayout`。这在部分厂商的系统上不生效——窗口看起来变透明了，但手势仍然被它吞掉。

现在的做法是直接 `removeView` → 等 60–70ms → 注入手势 → 等 60–90ms → `addView` 回来。移除窗口后手势必然落到下层应用，没有歧义。

代价是这一瞬间屏幕会闪一下。可以接受。

## 重复事件抑制

早期版本有一个隐蔽的 bug：点「录一笔」进入录制态的那一指，`ACTION_DOWN` 会同时被面板按钮和新建的 `PickerView` 收到，导致一次点击被记成两条动作。7 笔录成 13 条，循环执行时就会点到面板自身。

现在有三道防线：

1. 面板按钮点击后 `postDelayed(220ms)` 才进入录制态；
2. `PickerView` 初始化时设 `ignoreUntil = now + 450ms`；
3. `ACTION_DOWN` 时如果距上一笔不足 500ms，用 `ignoreSeq` 把整个手势序列吞掉。

`ignoreSeq` 必须在 `ACTION_DOWN` 时判定一次并保持到 `ACTION_UP`，不能每帧重新判断——否则序列中途解禁，会录下半截动作。

## 面板高度必须固定

面板的按钮位置是用户肌肉记忆的一部分。如果列表区高度随动作条数变化，按钮会上下漂移一百多像素，用户按习惯点下去就点错了。

解决方式：列表 `TextView` 用固定的 `dp(78)` 高度 + `maxLines = 5`。

> 试过 `minLines = 5`，不生效——`minLines` 只保证最少行数，不会固定视图高度。必须给 `LayoutParams` 一个确定的高度。

## 数据模型

```kotlin
data class AutoAction(
    val type: ActionType,          // TAP / SWIPE / WAIT
    val x1: Float, val y1: Float,  // 起点（WAIT 时无意义）
    val x2: Float, val y2: Float,  // 终点
    val durationMs: Long           // 点击 60ms / 滑动为慢速时长 / 等待为停顿
)

data class Task(
    val id: String,
    var name: String,
    var pkg: String,               // 录制时所在应用，用于命名和显示图标
    var actions: MutableList<AutoAction>,
    var intervalMs: Long,          // 动作之间的间隔
    var screenW: Int, var screenH: Int,
    var nameManual: Boolean        // 用户改过名，不再自动覆盖
)
```

存储用 `SharedPreferences`，两个 key：`tasks`（JSON 数组）和 `current_id`。没有数据库，没有文件 IO，规模小到几千条动作都没问题。

老版本只有一套动作，存在另一个 prefs（`tapflow_prefs`）的 `actions` 键里。首次启动时 `TaskStore.migrateIfNeeded()` 会把它包成一张「默认任务」。旧 key 保留不删，方便回滚。

## 输入通道的两个坑

**坑一：注入的手势和注入的手势会互相抢**

循环执行中，如果用户同时点停止按钮，那次点击可能落空。目前的处理是允许这种情况发生，多点两下即可。没有做「暂停注入、让出通道」的复杂调度。

**坑二：厂商会隐藏后台应用的悬浮窗**

部分国产系统（实测荣耀 MagicOS 10）会在应用退到后台后，把第三方 `TYPE_APPLICATION_OVERLAY` 窗口标记为不可见 / 不可触摸。表现为：截图能看到面板，但点击穿透到下层应用。

`dumpsys window` 里此时 `mInputWindowHandle` 的 `frame` 是 `[Rect(0,0-0,0)]`、`alpha=0.0`。注意这个字段在这类系统上对**普通 Activity 也会显示 0×0**，不能单独用来判断窗口是否正常，要以实际点击行为为准。

缓解方式：把应用切回前台，或在系统的应用管理里允许它后台运行 / 显示悬浮窗。

## 已知但未解决的问题

- **滚动漂移**：滑动距离与列表项高度不是整数倍时，多次循环后点位会累积偏移。通用工具无法知道目标列表的项高，只能靠使用者把滑动距离调到合适值。
- **无法判断页面状态**：纯坐标重放，不知道按钮加载完了没有、文案变没变。需要等就手动插「等待」。
- **注入失败不重试**：某一步被系统拒绝时只提示一次，然后继续。