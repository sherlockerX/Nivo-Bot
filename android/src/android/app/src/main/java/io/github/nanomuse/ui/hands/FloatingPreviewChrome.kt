package io.github.nanomuse.ui.hands

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.openminis.app.R
import io.github.nanomuse.hands.vscreen.policy.ScreenControl

/** 原生悬浮窗的视觉层，不持有任务、账号或副屏输入权限。 */
internal class FloatingPreviewChrome(private val context: Context, private val dark: Boolean) {
    private val density = context.resources.displayMetrics.density
    private val surface = if (dark) 0xFF1C1C1E.toInt() else 0xFFF6F8FC.toInt()
    private val ink = if (dark) Color.WHITE else 0xFF202124.toInt()
    private val muted = if (dark) 0xFF9D9DA4.toInt() else 0xFF626976.toInt()
    private val line = if (dark) 0xFF3A3A3C.toInt() else 0xFFDEE5EF.toInt()
    private val accent = if (dark) 0xFF58A6FF.toInt() else 0xFF015CFB.toInt()
    private val tint = if (dark) 0xFF20344B.toInt() else 0xFFE4EEFF.toInt()
    private val danger = if (dark) 0xFFFF453A.toInt() else 0xFFD70015.toInt()
    private val warning = if (dark) 0xFFFFD60A.toInt() else 0xFFB25000.toInt()
    private var previousState: List<Any>? = null
    private var previousMode: Pair<Boolean, PreviewWindowMode>? = null

    val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(surface, 22, line)
        elevation = dp(7).toFloat()
        clipToOutline = true
        contentDescription = context.getString(R.string.nm_screen_floating)
    }
    private val header = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), 0, dp(4), 0)
    }
    private val title = label(R.string.nm_screen_floating_short, 13f, ink).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val status = label(R.string.nm_screen_preview_empty, 10f, muted)
    val dragHandle = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        contentDescription = context.getString(R.string.nm_screen_floating_drag)
        addView(title)
        addView(status)
        minimumHeight = dp(48)
        isFocusable = false
    }
    val resize = iconButton(PreviewIcon.EXPAND, R.string.nm_screen_floating_resize)
    val minimize = iconButton(PreviewIcon.MINIMIZE, R.string.nm_screen_floating_minimize)
    val image = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = context.getString(R.string.nm_screen_preview)
    }
    private val preview = FrameLayout(context).apply {
        background = rounded(if (dark) Color.BLACK else 0xFF12151C.toInt(), 13)
        clipToOutline = true
        addView(image, FrameLayout.LayoutParams(-1, -1))
    }
    private val empty = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(12), 0, dp(12), 0)
        addView(ImageView(context).apply {
            setImageDrawable(FloatingPreviewIcon(PreviewIcon.SCREEN, 0xFFB7C6DC.toInt()))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(28), dp(28)))
        addView(label(R.string.nm_screen_preview_empty, 12f, 0xFFCED8E5.toInt()).apply {
            gravity = Gravity.CENTER
            maxLines = 2
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }
    val pause = actionButton(R.string.nm_screen_pause)
    val takeover = actionButton(R.string.nm_screen_takeover)
    val stop = actionButton(R.string.nm_screen_stop)
    private val footer = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), dp(8), dp(8), dp(8))
        addView(pause, LinearLayout.LayoutParams(0, -1, 1f))
        addView(takeover, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(4); marginEnd = dp(4) })
        addView(stop, LinearLayout.LayoutParams(0, -1, 1f))
    }

    init {
        header.addView(dragHandle, LinearLayout.LayoutParams(0, -1, 1f))
        header.addView(resize, LinearLayout.LayoutParams(dp(48), dp(48)))
        header.addView(minimize, LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(header, LinearLayout.LayoutParams(-1, dp(52)))
        preview.addView(empty, FrameLayout.LayoutParams(-1, -1))
        root.addView(preview, LinearLayout.LayoutParams(-1, 0).apply { leftMargin = dp(8); rightMargin = dp(8) })
        root.addView(footer, LinearLayout.LayoutParams(-1, dp(64)))
    }

    /** 保留图片留白和原比例，收起时不保留无用位图。 */
    fun layout(frame: PreviewWindowFrame, mode: PreviewWindowMode) {
        val pair = frame.isCollapsed to mode
        if (previousMode != pair) {
            val collapsed = frame.isCollapsed
            preview.visibility = if (collapsed) View.GONE else View.VISIBLE
            footer.visibility = if (collapsed) View.GONE else View.VISIBLE
            minimize.visibility = if (collapsed) View.GONE else View.VISIBLE
            header.layoutParams = LinearLayout.LayoutParams(-1, dp(if (collapsed) 48 else 52))
            resize.setImageDrawable(FloatingPreviewIcon(
                if (!collapsed && mode == PreviewWindowMode.LARGE) PreviewIcon.SHRINK else PreviewIcon.EXPAND, muted))
            previousMode = pair
        }
        if (preview.layoutParams.height != frame.previewHeight) {
            preview.layoutParams = (preview.layoutParams as LinearLayout.LayoutParams).apply { height = frame.previewHeight }
        }
        if (frame.isCollapsed) { image.setImageDrawable(null); empty.visibility = View.VISIBLE }
    }

    /** 首帧到达后才撤下空画面说明。 */
    fun frameReady() { empty.visibility = View.GONE }

    /** 只在状态变化时重绘按钮，避免每次刷新画面都重建背景。 */
    fun update(control: ScreenControl, stateText: String, busy: Boolean, waiting: Boolean) {
        val next = listOf(control, stateText, busy, waiting)
        if (previousState == next) return
        previousState = next
        val isHuman = control == ScreenControl.HUMAN_TAKEOVER
        val canResume = isHuman || control == ScreenControl.PAUSED
        val statusColor = if (waiting || control == ScreenControl.PAUSED) warning else accent
        status.text = if (isHuman && stateText == context.getString(R.string.nm_screen_status_takeover))
            context.getString(R.string.nm_screen_floating_manual_short) else stateText
        // 状态行不设置长按提示，避免子View吞掉整条标题栏的拖动；完整状态由无障碍描述提供。
        status.setTextColor(muted)
        status.setCompoundDrawables(rounded(statusColor, 3).apply { setBounds(0, 0, dp(5), dp(5)) }, null, null, null)
        status.compoundDrawablePadding = dp(4)
        dragHandle.stateDescription = stateText
        val pauseLabel = when {
            isHuman -> R.string.nm_screen_return
            canResume -> R.string.nm_screen_resume
            else -> R.string.nm_screen_pause
        }
        paintAction(pause, if (canResume) PreviewIcon.PLAY else PreviewIcon.PAUSE, pauseLabel,
            if (isHuman) R.string.nm_screen_floating_return_short else pauseLabel,
            if (canResume) Color.WHITE else accent, if (canResume) 0xFF015CFB.toInt() else tint, !busy && !waiting)
        paintAction(takeover, PreviewIcon.TOUCH, R.string.nm_screen_takeover, R.string.nm_screen_floating_takeover_short,
            accent, if (isHuman) tint else Color.TRANSPARENT, !busy && !isHuman)
        paintAction(stop, PreviewIcon.STOP, R.string.nm_screen_stop, R.string.nm_screen_stop,
            danger, Color.TRANSPARENT, true)
        preview.foreground = rounded(Color.TRANSPARENT, 13, if (isHuman) accent else line)
    }

    private fun paintAction(view: LinearLayout, icon: PreviewIcon, label: Int, shortLabel: Int,
        color: Int, fill: Int, enabled: Boolean) {
        (view.getChildAt(0) as ImageView).setImageDrawable(FloatingPreviewIcon(icon, color))
        (view.getChildAt(1) as TextView).apply { setText(shortLabel); setTextColor(color) }
        view.contentDescription = context.getString(label)
        view.tooltipText = context.getString(label)
        view.background = ripple(fill, color, 12)
        view.isEnabled = enabled
        view.alpha = if (enabled) 1f else 0.45f
    }

    private fun actionButton(description: Int) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        isFocusable = false
        contentDescription = context.getString(description)
        addView(ImageView(context).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
            LinearLayout.LayoutParams(dp(18), dp(18)))
        addView(label(description, 10f, ink).apply {
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
    }

    private fun iconButton(icon: PreviewIcon, description: Int) = ImageView(context).apply {
        setImageDrawable(FloatingPreviewIcon(icon, muted))
        setPadding(dp(14), dp(14), dp(14), dp(14))
        contentDescription = context.getString(description)
        tooltipText = contentDescription
        background = ripple(Color.TRANSPARENT, accent, 16)
        isFocusable = false
    }

    private fun label(resource: Int, size: Float, color: Int) = TextView(context).apply {
        setText(resource)
        textSize = size
        setTextColor(color)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        isFocusable = false
    }

    private fun rounded(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        stroke?.let { setStroke(dp(1).coerceAtLeast(1), it) }
    }

    private fun ripple(fill: Int, color: Int, radius: Int) = RippleDrawable(
        ColorStateList.valueOf((color and 0x00FFFFFF) or 0x24000000), rounded(fill, radius), rounded(Color.WHITE, radius))

    private fun dp(value: Int) = (value * density).toInt()
}
