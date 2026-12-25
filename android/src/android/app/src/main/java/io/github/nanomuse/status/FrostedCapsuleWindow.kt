package io.github.nanomuse.status

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.WindowManager
import java.util.function.Consumer

/** 只在胶囊的圆角轮廓内请求系统模糊，其他应用和系统栏保持原样。 */
internal class FrostedCapsuleWindow(private val context: Context) {
    private val dialog = Dialog(context, android.R.style.Theme_Translucent_NoTitleBar)
    private val window = requireNotNull(dialog.window)
    private val manager = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private val listener = Consumer<Boolean> { enabled -> if (dialog.isShowing) tint(enabled) }
    private var listening = false

    /** 先显示高对比背景，窗口支持局部模糊后才降低不透明度。 */
    fun show(content: View, params: WindowManager.LayoutParams) {
        dialog.setCancelable(false)
        window.setType(params.type)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND or WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        window.addFlags(params.flags)
        window.setGravity(params.gravity)
        window.setFormat(params.format)
        dialog.setContentView(content)
        move(params)
        tint(false)
        dialog.show()
        if (Build.VERSION.SDK_INT >= 31) {
            runCatching {
                manager.addCrossWindowBlurEnabledListener(context.mainExecutor, listener)
                listening = true
                tint(manager.isCrossWindowBlurEnabled)
            }.onFailure { tint(false) }
        }
    }

    private fun tint(enabled: Boolean) {
        val blurred = Build.VERSION.SDK_INT >= 31 && runCatching {
            window.setBackgroundBlurRadius(if (enabled) (22 * density).toInt() else 0)
            enabled
        }.getOrDefault(false)
        val colors = if (blurred) intArrayOf(0xB523354C.toInt(), 0xCF111926.toInt())
            else intArrayOf(0xF3293547.toInt(), 0xFA121925.toInt())
        window.setBackgroundDrawable(GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
            cornerRadius = window.attributes.height / 2f
            setStroke(density.toInt().coerceAtLeast(1), Color.argb(72, 212, 232, 255))
        })
    }

    /** 保留系统分配的窗口标识，只更新胶囊的尺寸和位置。 */
    fun move(params: WindowManager.LayoutParams) {
        window.attributes = window.attributes.apply {
            width = params.width
            height = params.height
            x = params.x
            y = params.y
        }
    }

    /** 服务退出时解除模糊监听，避免后续系统回调持有旧窗口。 */
    fun dismiss() {
        if (Build.VERSION.SDK_INT >= 31 && listening) {
            listening = false
            runCatching { manager.removeCrossWindowBlurEnabledListener(listener) }
        }
        dialog.dismiss()
    }
}
