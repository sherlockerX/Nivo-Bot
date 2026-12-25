package com.openminis.app.service

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import io.github.nanomuse.status.FrostedCapsuleWindow
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.openminis.app.MinisApp
import com.openminis.app.R
import kotlin.math.abs

/**
 * T-bg-overlay phase 2: floating tool-status overlay.
 *
 * Adds a small draggable capsule via [WindowManager] using
 * TYPE_APPLICATION_OVERLAY (requires SYSTEM_ALERT_WINDOW). The capsule
 * shows the Minis launcher logo, the running tool's label, and a short
 * status — same data the FGS notification reads
 * (`SessionActivityTracker.currentToolName` / `currentToolStatus`).
 *
 * T-bg-overlay-polish: the per-tool icon was replaced with the Minis
 * launcher icon clipped to a circle, a thin stroke ring rotates around
 * the logo while a tool is running, and a small success/error glyph
 * sits next to the tool label once a tool finishes.
 *
 * Owned by [AgentForegroundService]; created on service start, destroyed
 * on service stop. Visibility is driven by the service's collector:
 *
 *   - Minis foreground OR no tool running OR user toggle OFF OR no perm → hidden
 *   - otherwise → shown, content updated on each tool-status change
 *
 * Position persists in [com.openminis.app.data.repository.BackgroundSettingsRepository]
 * across process restarts; 首次使用时放在上方居中位置。Tap dismisses to bring Minis back to the
 * foreground; drag moves the capsule.
 */
class ToolOverlayController(private val context: Context) {

    companion object {
        private const val TAG = "ToolOverlayController"
        private const val DRAG_SLOP_DP = 8f
        private const val LOGO_SIZE_DP = 26
        // [T-android-overlay-ring-tight] Ring view matches the logo
        // box exactly (inset = 0) so the rotating stroke hugs the
        // logo's visible edge. Earlier inset of 2dp produced a visible
        // gap between the ring and the launcher disc on small overlay
        // sizes; sitting at the edge eliminates that gap while still
        // keeping the stroke inside the logo bounding box (stroke is
        // centered, so half of it sits inside the box edge).
        private const val RING_INSET_DP = 0
        private const val RING_STROKE_DP = 1
        private const val STATUS_ICON_SIZE_DP = 12
        private const val EDGE_PADDING_DP = 10
        // nanoMuse: 两行文本和关闭按钮共用稳定的窗口高度。
        private const val CAPSULE_HEIGHT_DP = 56
        private const val CAPSULE_WIDTH_FRACTION = 0.58f
        private const val CAPSULE_WIDTH_FLOOR_DP = 232
        private const val CAPSULE_WIDTH_CAP_DP = 400
        private val RING_COLOR = Color.argb(230, 120, 200, 255)
        private val SUCCESS_COLOR = Color.parseColor("#4CAF50")
        private val FAILURE_COLOR = Color.parseColor("#E53935")
    }

    // nanoMuse: 通过独立窗口将背景模糊限制在胶囊轮廓内。
    private var capsule: FrostedCapsuleWindow? = null
    private val safeBounds = android.graphics.Rect()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val backgroundRepo =
        (context.applicationContext as MinisApp).backgroundSettingsRepository

    private var view: View? = null
    private var logoView: ImageView? = null
    private var ringView: RotatingRingView? = null
    private var ringAnimator: ObjectAnimator? = null
    private var labelView: TextView? = null
    private var statusView: TextView? = null
    private var replyView: TextView? = null
    private var statusIconView: StatusGlyphView? = null
    private var closeView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    // [T-android-overlay-reply-status-34599] Session ID associated with
    // the current overlay capsule. The whole-capsule tap builds a
    // `minis://session/<id>` deep-link to land back in the right chat;
    // null falls through to "just bring MainActivity forward" so we
    // never strand the user when no session id was published.
    private var pendingSessionId: String? = null
    /**
     * [T-android-overlay-reply-status-34599] Called when the user
     * dismisses the overlay (X button or tap-to-open). Lets the
     * service-level observer wipe the lingered completion state so the
     * AND-gate flips `shouldShow` to false on the next emission. Wired
     * by [AgentForegroundService] right after construction.
     */
    var onDismissByUser: (() -> Unit)? = null

    @Volatile
    var isShown: Boolean = false
        private set

    fun hasOverlayPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

    /**
     * Show or update the overlay. Safe to call repeatedly — content
     * updates if already shown, no-ops on permission denial.
     *
     * @param isRunning true while the tool is actively executing
     *        (drives the rotating ring + hides the success/error glyph).
     * @param outcome typed outcome of the most recently finished tool.
     *        Only consulted when [isRunning] = false:
     *          - Success → green ✓
     *          - Error / Timeout → red ✗
     *          - Cancelled / Unknown → glyph hidden (we don't have a
     *            confident signal to render).
     *        [T-overlay-glyph-typed-outcome] Replaces the previous
     *        [looksLikeFailure] text heuristic which always rendered
     *        green because it scanned the stale "Running: foo" status.
     */
    fun show(
        toolName: String?,
        statusText: String,
        isRunning: Boolean = true,
        outcome: ToolOutcome = ToolOutcome.Unknown,
        replyExcerpt: String? = null,
        targetSessionId: String? = null,
        toolTitle: String? = null,
    ) {
        if (!hasOverlayPermission()) {
            if (isShown) hide()
            return
        }
        onMain {
            try {
                pendingSessionId = targetSessionId
                if (view == null) {
                    Log.d(TAG, "show() attach() — view was null")
                    attach()
                }
                updateContent(toolName, statusText, isRunning, outcome, replyExcerpt, toolTitle)
            } catch (e: Throwable) {
                hide()
                Log.w(TAG, "show failed: ${e.message}", e)
            }
        }
    }

    // nanoMuse: 服务本身就在主线程，避免延迟挂载导致紧接着的隐藏请求落空。
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post { block() }
    }

    /** 释放窗口和动画，也清理未完成挂载时创建的控件。 */
    fun hide() {
        onMain {
            try {
                ringAnimator?.cancel()
                ringAnimator = null
                capsule?.dismiss()
            } catch (e: Throwable) {
                Log.w(TAG, "removeView failed: ${e.message}")
            }
            capsule = null
            pendingSessionId = null
            view = null
            logoView = null
            ringView = null
            labelView = null
            statusView = null
            replyView = null
            statusIconView = null
            closeView = null
            layoutParams = null
            isShown = false
        }
    }

    private fun attach() {
        refreshBounds()
        val container = buildView()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            // [T-android-overlay-fixed-half-width] Pin width to half the
            // screen (floored on tiny screens) so the capsule no longer
            // expands/shrinks with content. Previously WRAP_CONTENT,
            // which let the box jitter as labels swapped between
            // states. Text rows inside ellipsize within this envelope —
            // see updateContent maxWidth assignment.
            fixedCapsuleWidthPx(),
            // [T-android-overlay-dimensions-stable] Fixed height so the
            // capsule doesn't jitter as content cycles through spinner /
            // completed / reply / error states.
            dpToPx(CAPSULE_HEIGHT_DP),
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val savedX = backgroundRepo.getOverlayX()
            val savedY = backgroundRepo.getOverlayY()
            // nanoMuse: 旧位置可能来自横屏，首次显示和拖拽共用同一套边界。
            val screen = context.resources.displayMetrics
            x = if (savedX >= 0) savedX else (screen.widthPixels - width) / 2
            y = if (savedY >= 0) savedY else dpToPx(EDGE_PADDING_DP)
            clamp(this)
        }
        layoutParams = params
        attachTouchListener(container, params)
        capsule = FrostedCapsuleWindow(context)
        capsule?.show(container, params)
        view = container
        isShown = true
    }

    private fun buildView(): View {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPaddingRelative(dpToPx(12), 0, dpToPx(4), 0)
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { onTap() }
        }

        // [T-bg-overlay-polish] Logo + rotating ring stacked in a
        // FrameLayout. The logo is clipped to a circle via
        // ViewOutlineProvider; the ring is a custom View drawing a thin
        // arc that we rotate with an ObjectAnimator.
        val logoSize = dpToPx(LOGO_SIZE_DP)
        val ringInset = dpToPx(RING_INSET_DP)
        // Ring view matches the logo box; with a centered stroke this
        // puts the ring perimeter right at the logo's visible edge so
        // the spinner appears to hug the icon rather than float inside.
        val ringTotal = (logoSize - ringInset * 2).coerceAtLeast(dpToPx(8))
        val logoStack = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(logoSize, logoSize).apply {
                gravity = Gravity.CENTER_VERTICAL
                rightMargin = dpToPx(6)
            }
        }

        val logo = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(logoSize, logoSize).apply {
                gravity = Gravity.CENTER
            }
            // nanoMuse: 新建工具悬浮标时沿用当前Nivo图标。
            setImageResource(com.openminis.app.data.repository.AppIconRepository.current(context).launcherRes)
            scaleType = ImageView.ScaleType.CENTER_CROP
            // Clip to a circle. `clipToOutline = true` + a circular
            // outline provider is the standard API-21+ recipe and avoids
            // having to allocate a BitmapShader for the launcher.
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, outline: Outline) {
                    outline.setOval(0, 0, v.width, v.height)
                }
            }
            clipToOutline = true
        }
        logoView = logo
        logoStack.addView(logo)

        val ring = RotatingRingView(
            context,
            strokeWidthPx = dpToPx(RING_STROKE_DP).toFloat(),
            ringColor = RING_COLOR,
        ).apply {
            layoutParams = FrameLayout.LayoutParams(ringTotal, ringTotal).apply {
                gravity = Gravity.CENTER
            }
            visibility = View.GONE
        }
        ringView = ring
        logoStack.addView(ring)

        container.addView(logoStack)

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            // weight=1 + width=0 makes this column eat all horizontal
            // space between the logo and the trailing X button. Without
            // this, short labels (e.g. "Done") let the column shrink
            // and the X is dragged inward; weight pins X to the right
            // edge regardless of text length.
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply { gravity = Gravity.CENTER_VERTICAL }
        }

        val labelRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val label = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, (13f * resources.configuration.fontScale).coerceIn(12f, 17f))
            includeFontPadding = false
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            text = ""
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        labelView = label
        labelRow.addView(label)

        val statusIcon = StatusGlyphView(context).apply {
            val s = dpToPx(STATUS_ICON_SIZE_DP)
            layoutParams = LinearLayout.LayoutParams(s, s).apply {
                leftMargin = dpToPx(4)
                gravity = Gravity.CENTER_VERTICAL
            }
            visibility = View.GONE
        }
        statusIconView = statusIcon
        labelRow.addView(statusIcon)

        textCol.addView(labelRow)

        val status = TextView(context).apply {
            setTextColor(Color.rgb(215, 231, 250))
            includeFontPadding = false
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, (12f * resources.configuration.fontScale).coerceIn(11f, 15f))
            text = ""
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        statusView = status
        textCol.addView(status)

        // [T-android-overlay-reply-status-34599] Third row: the last
        // assistant reply excerpt. Hidden by default — only made
        // visible when the agent loop has completed and we have a
        // non-blank excerpt to show. Color is a touch softer than the
        // status row so the two rows are visually distinguishable.
        val reply = TextView(context).apply {
            setTextColor(Color.rgb(215, 231, 250))
            includeFontPadding = false
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, (12f * resources.configuration.fontScale).coerceIn(11f, 15f))
            text = ""
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        replyView = reply
        textCol.addView(reply)

        container.addView(textCol)

        // [T-android-overlay-reply-status-34599] Trailing X button to
        // let the user dismiss the overlay without having to wait for
        // a foreground transition. Sized small so it doesn't dominate
        // the capsule; tap area widened by padding. Lives outside the
        // drag listener (separate setOnClickListener) so tapping it
        // doesn't initiate a drag.
        val closeBtn = CloseGlyphView(context).apply {
            val size = dpToPx(48)
            layoutParams = LinearLayout.LayoutParams(size, size)
            setOnClickListener { onUserDismiss() }
            contentDescription = context.getString(R.string.overlay_dismiss)
        }
        closeView = closeBtn
        container.addView(closeBtn)

        return container
    }

    private fun updateContent(
        toolName: String?,
        statusText: String,
        isRunning: Boolean,
        outcome: ToolOutcome,
        replyExcerpt: String?,
        toolTitle: String?,
    ) {
        // nanoMuse: 最多两行，结束时优先显示结果和回复，不沿用旧工具的运行状态。
        val tool = toolTitle?.takeIf { it.isNotBlank() } ?: toolName?.let { toolDisplayLabel(it) }
        val label = if (isRunning) tool ?: context.getString(R.string.nm_steps_title_thinking)
            else context.getString(when (outcome) {
                ToolOutcome.Success -> R.string.overlay_completion_completed
                ToolOutcome.Error -> R.string.overlay_completion_failed
                ToolOutcome.Timeout -> R.string.overlay_completion_timeout
                ToolOutcome.Cancelled -> R.string.overlay_completion_cancelled
                ToolOutcome.Unknown -> R.string.nm_notif_ready
            })
        val status = statusText.takeIf { isRunning && it.isNotBlank() && !it.equals("Idle", true) && it != label }
        val reply = if (isRunning) null else replyExcerpt?.takeIf { it.isNotBlank() } ?: tool
        labelView?.text = label
        statusView?.apply { text = status; visibility = if (status == null) View.GONE else View.VISIBLE }
        replyView?.apply { text = reply; visibility = if (reply == null) View.GONE else View.VISIBLE }
        closeView?.visibility = if (isRunning) View.GONE else View.VISIBLE

        val ring = ringView
        if (ring != null) {
            if (isRunning) {
                if (ring.visibility != View.VISIBLE) ring.visibility = View.VISIBLE
                if (ringAnimator?.isStarted != true) startRingAnimation(ring)
            } else {
                if (ring.visibility != View.GONE) ring.visibility = View.GONE
                ringAnimator?.cancel()
                ringAnimator = null
            }
        }

        val glyph = statusIconView
        if (glyph != null) {
            // [T-overlay-glyph-typed-outcome] Render the glyph from the
            // typed outcome rather than scanning the (stale) status
            // string. Cancelled / Unknown hide the glyph entirely so we
            // don't render a guess.
            if (isRunning) {
                glyph.visibility = View.GONE
            } else {
                when (outcome) {
                    ToolOutcome.Success -> {
                        glyph.setState(StatusGlyphView.State.Success, SUCCESS_COLOR)
                        glyph.visibility = View.VISIBLE
                    }
                    ToolOutcome.Error, ToolOutcome.Timeout -> {
                        glyph.setState(StatusGlyphView.State.Error, FAILURE_COLOR)
                        glyph.visibility = View.VISIBLE
                    }
                    ToolOutcome.Cancelled, ToolOutcome.Unknown -> {
                        glyph.visibility = View.GONE
                    }
                }
            }
        }
    }

    private fun startRingAnimation(target: View) {
        ringAnimator?.cancel()
        ringAnimator = ObjectAnimator.ofFloat(target, View.ROTATION, 0f, 360f).apply {
            duration = 1100L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = android.view.animation.LinearInterpolator()
            start()
        }
    }

    private fun attachTouchListener(target: View, params: WindowManager.LayoutParams) {
        val slopPx = (DRAG_SLOP_DP * context.resources.displayMetrics.density).toInt()
        var downX = 0f
        var downY = 0f
        var startParamX = 0
        var startParamY = 0
        var dragging = false
        target.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    startParamX = params.x
                    startParamY = params.y
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downX).toInt()
                    val dy = (ev.rawY - downY).toInt()
                    if (!dragging && (abs(dx) > slopPx || abs(dy) > slopPx)) dragging = true
                    if (dragging) {
                        params.x = startParamX + dx
                        params.y = startParamY + dy
                        clamp(params)
                        try {
                            capsule?.move(params)
                        } catch (e: Throwable) {
                            Log.w(TAG, "updateViewLayout failed: ${e.message}")
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        backgroundRepo.setOverlayPosition(params.x, params.y)
                    } else {
                        target.performClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    true
                }
                else -> false
            }
        }
    }

    private fun onTap() {
        try {
            val sid = pendingSessionId
            val launchIntent = Intent(
                context,
                Class.forName("com.openminis.app.MainActivity"),
            ).apply {
                // [T-android-overlay-reply-status-34599] When we have a
                // tracked session, route the tap through the existing
                // `minis://session/<id>` deep-link so MainActivity's
                // DeepLinkHandler navigates to that chat. When sid is
                // null (e.g. completion observed before any session was
                // pushed), fall back to plain "bring to front".
                if (!sid.isNullOrBlank()) {
                    data = Uri.parse("minis://session/$sid")
                }
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            context.startActivity(launchIntent)
        } catch (e: Throwable) {
            Log.w(TAG, "tap-to-foreground failed: ${e.message}")
        }
        onUserDismiss()
    }

    /**
     * [T-android-overlay-reply-status-34599] Shared dismissal path used
     * by both the X button and the tap-to-open-chat tap. Tears down
     * the window immediately for snappy feedback, then nudges the
     * service-level observer to clear lingered completion state so
     * `shouldShow` flips to false on the next emission and we don't
     * accidentally re-show during a future tool turn that has the
     * same outcome.
     */
    private fun onUserDismiss() {
        try { onDismissByUser?.invoke() } catch (_: Throwable) {}
        hide()
    }

    // nanoMuse: 紧凑屏幕也要为标题和关闭按钮留出空间。
    private fun fixedCapsuleWidthPx(): Int {
        val width = context.resources.displayMetrics.widthPixels
        return (width * CAPSULE_WIDTH_FRACTION).toInt().coerceAtLeast(dpToPx(CAPSULE_WIDTH_FLOOR_DP))
            .coerceAtMost(minOf(dpToPx(CAPSULE_WIDTH_CAP_DP), (safeBounds.width() - dpToPx(12)).coerceAtLeast(1)))
    }

    private fun refreshBounds() {
        val display = context.resources.displayMetrics
        // nanoMuse: 以实际系统栏和挖孔安全区为准，不把状态栏背景画在胶囊上。
        val safe = if (Build.VERSION.SDK_INT >= 30) runCatching {
            context.getSystemService(WindowManager::class.java).currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
        }.getOrNull() else null
        val top = (safe?.top ?: dpToPx(32)) + dpToPx(6)
        val left = safe?.left ?: 0
        safeBounds.set(left, top, display.widthPixels - (safe?.right ?: 0), display.heightPixels - (safe?.bottom ?: dpToPx(48)))
    }

    private fun clamp(params: WindowManager.LayoutParams) = with(safeBounds) {
        params.x = params.x.coerceIn(left, (right - params.width).coerceAtLeast(left))
        params.y = params.y.coerceIn(top, (bottom - params.height).coerceAtLeast(top))
    }

    /** 旋转时只移动窗口，不把横屏的临时位置覆盖到原来的拖动偏好中。 */
    fun onConfigurationChanged() {
        mainHandler.post {
            val params = layoutParams ?: return@post
            refreshBounds()
            params.width = fixedCapsuleWidthPx()
            params.height = dpToPx(CAPSULE_HEIGHT_DP)
            clamp(params)
            runCatching { capsule?.move(params) }
        }
    }

    private fun dpToPx(dp: Int): Int =
        (dp * context.resources.displayMetrics.density + 0.5f).toInt()

    /**
     * Mirrors [AgentForegroundService.toolDisplayLabel] but trims the
     * "nanoMuse is using " prefix — the overlay capsule is tight, so we just
     * show the tool kind ("Shell", "Browser", …).
     */
    private fun toolDisplayLabel(toolName: String?): String = when (toolName) {
        // nanoMuse: 可见名称读取本地化品牌或助手身份，保留底层标识。
        null -> context.getString(com.openminis.app.R.string.app_name)
        "shell_execute" -> "Shell"
        "file_read" -> "File"
        "file_write" -> "Editor"
        "file_edit" -> "Edit"
        "browser_use" -> "Browser"
        "read_image" -> "Image"
        "memory_write", "memory_get" -> "Memory"
        "web_search" -> "Search"
        else -> toolName
    }

    /**
     * Custom view drawing a single thin arc segment that spans ~180° of
     * the ring (a half circle). Rotating the view itself (via
     * ObjectAnimator on View.ROTATION) gives the spinning effect without
     * per-frame invalidation.
     */
    private class RotatingRingView(
        context: Context,
        private val strokeWidthPx: Float,
        ringColor: Int,
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = ringColor
            strokeWidth = strokeWidthPx
        }
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            val inset = strokeWidthPx / 2f
            rect.set(inset, inset, width - inset, height - inset)
            // Draw a 180° arc (half circle) starting at the top. The
            // 180° gap is what makes the spinning visually obvious.
            canvas.drawArc(rect, -90f, 180f, false, paint)
        }
    }

    /**
     * [T-android-overlay-reply-status-34599] Tiny close-X glyph used
     * as the manual-dismiss button at the right edge of the capsule.
     * Drawn via Path for parity with [StatusGlyphView] (no new vector
     * drawable resource needed) and uses a lighter color so the user
     * reads it as a chrome control rather than a status indicator.
     */
    private class CloseGlyphView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = Color.argb(220, 200, 200, 200)
        }
        private val path = Path()
        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            // nanoMuse: 点击区48dp，交叉线保持12dp。
            val half = 6f * resources.displayMetrics.density
            paint.strokeWidth = 1.8f * resources.displayMetrics.density
            path.reset()
            path.moveTo(w / 2 - half, h / 2 - half)
            path.lineTo(w / 2 + half, h / 2 + half)
            path.moveTo(w / 2 - half, h / 2 + half)
            path.lineTo(w / 2 + half, h / 2 - half)
            canvas.drawPath(path, paint)
        }
    }

    /**
     * Lightweight ✓ / ✗ glyph rendered via Path so we don't need to
     * ship a new vector drawable resource. Color is provided by
     * [setState] so callers can swap success/failure tinting.
     */
    private class StatusGlyphView(context: Context) : View(context) {

        enum class State { Success, Error }

        private var state: State = State.Success
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.parseColor("#4CAF50")
        }
        private val path = Path()

        fun setState(newState: State, color: Int) {
            state = newState
            paint.color = color
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            paint.strokeWidth = (w * 0.16f).coerceAtLeast(2f)
            path.reset()
            when (state) {
                State.Success -> {
                    path.moveTo(w * 0.18f, h * 0.52f)
                    path.lineTo(w * 0.42f, h * 0.74f)
                    path.lineTo(w * 0.82f, h * 0.30f)
                }
                State.Error -> {
                    path.moveTo(w * 0.22f, h * 0.22f)
                    path.lineTo(w * 0.78f, h * 0.78f)
                    path.moveTo(w * 0.78f, h * 0.22f)
                    path.lineTo(w * 0.22f, h * 0.78f)
                }
            }
            canvas.drawPath(path, paint)
        }
    }
}
