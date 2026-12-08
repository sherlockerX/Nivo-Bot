package io.github.nanomuse.ui.hands

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import com.openminis.app.ui.settings.getThemeMode
import io.github.nanomuse.hands.vscreen.policy.ScreenControl
import kotlin.math.abs

/** 原生小窗的真实用户事件，窗口本身不持有副屏的执行权限。 */
internal interface FloatingPreviewActions {
    /** 暂停、恢复、接管或停止仍交给原有控制链。 */
    fun control(action: String)
    /** 人工手势携带按下时的代次，不能借用后来获得的控制权。 */
    fun gesture(start: PreviewPoint, end: PreviewPoint, durationMs: Long, epoch: Long, isSwipe: Boolean)
    /** 获取手势开始时的当前控制代次。 */
    fun epoch(): Long
}

/** 服务拥有的独立系统小窗，不获取聊天输入焦点，也不铺设全屏触摸遮罩。 */
internal class FloatingPreviewWindow(
    private val context: Context,
    private val state: FloatingPreviewState,
    private val actions: FloatingPreviewActions,
) : AutoCloseable {
    private val manager = context.getSystemService(WindowManager::class.java)
    private val density get() = context.resources.displayMetrics.density
    private var root: LinearLayout? = null
    private var image: ImageView? = null
    private var chrome: FloatingPreviewChrome? = null
    private var params: WindowManager.LayoutParams? = null
    private var position: PreviewPosition? = null
    private var lastFrame: PreviewWindowFrame? = null
    private var keyboardBounds: PreviewBounds? = null
    private var control = ScreenControl.OBSERVING
    private var isBusy = false
    private var isDark = false
    private var fontScale = 1f
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var dragStart: PreviewPosition? = null
    private var downX = 0f
    private var downY = 0f
    private var hasDragged = false
    private var imageStart: PreviewPoint? = null
    private var imageStartedAt = 0L
    private var imageEpoch = 0L

    /** 当前系统中是否确实已经添加窗口。 */
    val isAttached: Boolean get() = root?.isAttachedToWindow == true

    /** 空间不足自动收起时也停止复制图片。 */
    val isExpanded: Boolean get() = isAttached && lastFrame?.isCollapsed == false

    /** 首次授权后添加小窗，后续刷新只更新状态和必要的布局。 */
    fun show(keyboardBounds: PreviewBounds?) {
        this.keyboardBounds = keyboardBounds
        val dark = when (getThemeMode(context)) {
            1 -> false
            2 -> true
            else -> context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        }
        if (root != null && (dark != isDark || fontScale != context.resources.configuration.fontScale)) close()
        if (root == null) create(dark)
        updateLayout()
    }

    private fun create(dark: Boolean) {
        isDark = dark
        fontScale = context.resources.configuration.fontScale
        val visual = FloatingPreviewChrome(context, dark)
        chrome = visual
        val panel = visual.root
        root = panel
        visual.dragHandle.apply {
            setOnClickListener { if (lastFrame?.isCollapsed == true) changeMode(PreviewWindowMode.NORMAL) }
            setOnTouchListener { view, event -> drag(view, event) }
        }
        visual.resize.setOnClickListener {
            changeMode(if (lastFrame?.isCollapsed == false && state.mode == PreviewWindowMode.NORMAL)
                PreviewWindowMode.LARGE else PreviewWindowMode.NORMAL)
        }
        visual.minimize.setOnClickListener { changeMode(PreviewWindowMode.COLLAPSED) }
        image = visual.image.apply {
            setOnTouchListener { view, event -> imageTouch(view, event) }
        }
        visual.pause.setOnClickListener {
            actions.control(if (control in setOf(ScreenControl.PAUSED, ScreenControl.HUMAN_TAKEOVER)) "resume" else "pause")
        }
        visual.takeover.setOnClickListener { actions.control("takeover") }
        visual.stop.setOnClickListener { actions.control("stop") }
        val layout = WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            setFitInsetsTypes(0)
            setTitle("Nivo virtual screen preview")
        }
        params = layout
        applyGeometry(layout)
        try { manager.addView(panel, layout) } catch (problem: Exception) { close(); throw problem }
    }

    /** 保持原始图片比例；已交给渲染器的位图由其生命周期回收，不提前recycle。 */
    fun display(bitmap: Bitmap) { image?.setImageBitmap(bitmap); chrome?.frameReady() }

    /** 控制状态来自当前运行，暂停与人工接管都不会改变窗口可见性。 */
    fun update(control: ScreenControl, stateText: String, busy: Boolean, waitingForAnswer: Boolean) {
        this.control = control
        isBusy = busy
        chrome?.update(control, stateText, busy, waitingForAnswer)
    }

    private fun changeMode(next: PreviewWindowMode) {
        state.changeMode(next)
        if (next == PreviewWindowMode.COLLAPSED) image?.setImageDrawable(null)
        updateLayout()
    }

    private fun updateLayout() {
        val layout = params ?: return
        val hasChanged = applyGeometry(layout)
        if (hasChanged) root?.takeIf { it.isAttachedToWindow }?.let { manager.updateViewLayout(it, layout) }
    }

    private fun applyGeometry(layout: WindowManager.LayoutParams): Boolean {
        val metrics = manager.currentWindowMetrics
        val system = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val keyboard = root?.rootWindowInsets?.getInsets(WindowInsets.Type.ime())?.bottom ?: 0
        val bounds = metrics.bounds
        val available = FloatingPreviewLayout.avoidKeyboard(PreviewBounds(bounds.left + system.left, bounds.top + system.top,
            bounds.right - system.right, bounds.bottom - system.bottom), (keyboard - system.bottom).coerceAtLeast(0), keyboardBounds)
        val frame = FloatingPreviewLayout.place(available, density, state.mode, position)
        chrome?.layout(frame, state.mode)
        if (frame == lastFrame) return false
        layout.width = frame.width
        layout.height = frame.height
        layout.x = frame.x
        layout.y = frame.y
        lastFrame = frame
        position = PreviewPosition(frame.x, frame.y)
        return true
    }

    private fun drag(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX; downY = event.rawY; dragStart = position; hasDragged = false
            }
            MotionEvent.ACTION_MOVE -> {
                val origin = dragStart ?: return true
                val deltaX = event.rawX - downX; val deltaY = event.rawY - downY
                hasDragged = hasDragged || abs(deltaX) + abs(deltaY) > touchSlop
                if (hasDragged) {
                    position = PreviewPosition(origin.x + deltaX.toInt(), origin.y + deltaY.toInt())
                    updateLayout()
                }
            }
            MotionEvent.ACTION_UP -> { if (!hasDragged) view.performClick(); dragStart = null }
            MotionEvent.ACTION_CANCEL -> dragStart = null
        }
        return true
    }

    private fun imageTouch(view: View, event: MotionEvent): Boolean {
        if (event.pointerCount > 1) { imageStart = null; dragStart = null; return true }
        if (control != ScreenControl.HUMAN_TAKEOVER) { imageStart = null; return drag(view, event) }
        if (isBusy || image?.drawable == null) { imageStart = null; return true }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                imageStart = mapPoint(event.x, event.y)
                imageStartedAt = SystemClock.elapsedRealtime()
                imageEpoch = actions.epoch()
            }
            MotionEvent.ACTION_UP -> {
                val start = imageStart
                val end = mapPoint(event.x, event.y)
                imageStart = null
                if (start != null && end != null) {
                    val swipe = abs(start.x - end.x) + abs(start.y - end.y) > 24
                    actions.gesture(start, end, (SystemClock.elapsedRealtime() - imageStartedAt).coerceIn(80, 2_000), imageEpoch, swipe)
                    if (!swipe) view.performClick()
                }
            }
            MotionEvent.ACTION_CANCEL -> imageStart = null
        }
        return true
    }

    private fun mapPoint(x: Float, y: Float): PreviewPoint? = image?.let {
        HandsPreviewCoordinates.map(x, y, it.width, it.height, 720, 1280)
    }

    /** 立即移除窗口并释放位图引用，不等待退出动画或持有旧任务画面。 */
    override fun close() {
        val previous = root
        image?.setImageDrawable(null)
        root = null; image = null; chrome = null; params = null; lastFrame = null
        imageStart = null; dragStart = null
        previous?.let { runCatching { manager.removeViewImmediate(it) } }
    }
}
