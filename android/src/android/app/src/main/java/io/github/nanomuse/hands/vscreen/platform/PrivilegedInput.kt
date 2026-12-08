package io.github.nanomuse.hands.vscreen.platform

import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent

/**
 * 所有输入都先写入明确displayId，停止时发送CANCEL而非完成点击的UP。
 * 反射输入与手势取消参考agent-vscreen的VScreenDisplayService.kt:1057-1067,1176-1249。
 * 上游Copyright (c) 2026 kilolonion，MIT许可，完整许可见NOTICE。
 */
internal class PrivilegedInput {
    private val manager: Any by lazy {
        runCatching {
            Class.forName("android.hardware.input.InputManagerGlobal").getMethod("getInstance").invoke(null)
        }.getOrNull() ?: Class.forName("android.hardware.input.InputManager").getMethod("getInstance").invoke(null)
        ?: throw ScreenFailure("INPUT_UNAVAILABLE")
    }
    private val setDisplayId by lazy {
        InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    }
    private val injectMethod by lazy {
        manager.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
    }

    /** 有界手势交由可测试时序器调度，每个事件仍使用明确副屏标识。 */
    fun gesture(
        displayId: Int, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long,
        isLive: () -> Unit, checkLease: () -> Unit,
    ) {
        // 反射初始化不能发生在按下之后，否则首次输入会把初始化耗时计入按压。
        prepareInjection()
        ScreenGestureSequence(
            nowMs = SystemClock::uptimeMillis,
            sleepMs = { Thread.sleep(it) },
            validateEvent = isLive,
            checkLease = checkLease,
            sendEvent = { event ->
                val action = when (event.action) {
                    ScreenGestureSequence.Action.DOWN -> MotionEvent.ACTION_DOWN
                    ScreenGestureSequence.Action.MOVE -> MotionEvent.ACTION_MOVE
                    ScreenGestureSequence.Action.UP -> MotionEvent.ACTION_UP
                    ScreenGestureSequence.Action.CANCEL -> MotionEvent.ACTION_CANCEL
                }
                val x = x1 + (x2 - x1) * event.progress
                val y = y1 + (y2 - y1) * event.progress
                motion(displayId, event.downTime, action, x, y, event.action == ScreenGestureSequence.Action.UP)
            },
        ).perform(durationMs, x1 != x2 || y1 != y2)
    }

    /** 提前解析输入入口，纯时序器取得按下时刻后只处理实际事件。 */
    private fun prepareInjection() {
        setDisplayId
        injectMethod
    }

    /** 仅允许定向Back和Enter；若控制权变化，发送带CANCELED标志的抬键。 */
    fun key(displayId: Int, keyCode: Int, isLive: () -> Unit) {
        requireScreenRule(ScreenServiceRules.key(keyCode))
        val downTime = SystemClock.uptimeMillis()
        var hasDown = false
        var hasCompleted = false
        try {
            isLive()
            hasDown = true
            inject(keyEvent(downTime, KeyEvent.ACTION_DOWN, keyCode, false), displayId, false)
            isLive()
            inject(keyEvent(downTime, KeyEvent.ACTION_UP, keyCode, false), displayId, true)
            hasCompleted = true
        } finally {
            if (hasDown && !hasCompleted) runCatching {
                inject(keyEvent(downTime, KeyEvent.ACTION_UP, keyCode, true), displayId, false)
            }
        }
    }

    private fun keyEvent(downTime: Long, action: Int, keyCode: Int, isCancelled: Boolean): KeyEvent =
        KeyEvent(downTime, SystemClock.uptimeMillis(), action, keyCode, 0, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, if (isCancelled) KeyEvent.FLAG_CANCELED else 0,
            InputDevice.SOURCE_KEYBOARD)

    private fun motion(displayId: Int, downTime: Long, action: Int, x: Float, y: Float, shouldWait: Boolean) {
        val properties = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coordinates = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f })
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, properties,
            coordinates, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { inject(event, displayId, shouldWait) } finally { event.recycle() }
    }

    private fun inject(event: InputEvent, displayId: Int, shouldWait: Boolean) {
        if (displayId <= 0) throw ScreenFailure("DISPLAY_TARGET_UNCONFIRMED")
        setDisplayId.invoke(event, displayId)
        val accepted = injectMethod.invoke(manager, event, if (shouldWait) 1 else 0) as? Boolean
        if (accepted != true) throw ScreenFailure("INPUT_NOT_DELIVERED")
    }
}
