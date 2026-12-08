package io.github.nanomuse.ui

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.MainActivity
import com.openminis.app.ui.theme.ChatColors
import com.openminis.app.ui.theme.MinisTheme
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue

/** 读取实际Compose语义与TextLayoutResult，不添加测试专用生产状态或新依赖。 */
@OptIn(androidx.compose.ui.InternalComposeUiApi::class)
internal class UiCardFixture : AutoCloseable {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context get() = instrumentation.targetContext
    val density get() = context.resources.displayMetrics.density
    val scenario: ActivityScenario<MainActivity>

    init {
        check(context.packageName.endsWith(".uitest")) { "仅允许隔离应用" }
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    fun show(dark: Boolean = false, fontScale: Float = 1f, appScale: Float = 1f,
        content: @Composable () -> Unit) {
        scenario.onActivity { activity -> activity.setContent {
            MinisTheme(darkTheme = dark, fontScale = appScale) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    Box(Modifier.fillMaxSize().background(ChatColors.background).padding(top = 32.dp)) {
                        Box(Modifier.width(320.dp)) { content() }
                    }
                }
            }
        } }
        settle()
    }

    fun <T> onUi(block: (List<SemanticsNode>) -> T): T {
        var result: T? = null
        scenario.onActivity { activity ->
            val roots = mutableListOf<ViewRootForTest>()
            fun visit(view: View) {
                if (view is ViewRootForTest) roots += view
                if (view is ViewGroup) repeat(view.childCount) { visit(view.getChildAt(it)) }
            }
            visit(activity.window.decorView)
            val nodes = mutableListOf<SemanticsNode>()
            fun descend(node: SemanticsNode) { nodes += node; node.children.forEach(::descend) }
            roots.forEach { descend(it.semanticsOwner.unmergedRootSemanticsNode) }
            result = block(nodes)
        }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    fun waitFor(text: String) {
        val end = android.os.SystemClock.uptimeMillis() + 10_000
        while (android.os.SystemClock.uptimeMillis() < end) {
            if (onUi { nodes -> nodes.any { it.text() == text } }) return
            android.os.SystemClock.sleep(50)
        }
        error("未找到文本$text，实际=${onUi { nodes -> nodes.mapNotNull { it.text() } }}")
    }

    fun node(text: String): Node = onUi { all ->
        val found = all.firstOrNull { it.text() == text } ?: error("未找到$text")
        val layout = mutableListOf<TextLayoutResult>()
        found.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layout)
        var target = found
        while (target.config.getOrNull(SemanticsActions.OnClick) == null && target.parent != null) target = target.parent!!
        Node(found.boundsInWindow, target.boundsInWindow, target.touchBoundsInRoot, target.config.getOrNull(SemanticsProperties.Selected),
            layout.singleOrNull(), target.id)
    }

    fun taggedBounds(tag: String): Rect = onUi { nodes ->
        nodes.first { it.config.getOrNull(SemanticsProperties.TestTag) == tag }.boundsInWindow
    }

    fun actionBounds(description: String): Rect = onUi { nodes ->
        var node = nodes.first { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(description) == true }
        while (node.config.getOrNull(SemanticsActions.OnClick) == null) node = checkNotNull(node.parent)
        node.boundsInWindow
    }

    fun clickText(text: String) {
        val id = node(text).clickId
        assertTrue("点击必须有有效回调", onUi { nodes ->
            nodes.first { it.id == id }.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke() == true
        })
        settle()
    }

    fun clickDescription(description: String) {
        assertTrue(onUi { nodes ->
            var node = nodes.first { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(description) == true }
            while (node.config.getOrNull(SemanticsActions.OnClick) == null) node = checkNotNull(node.parent)
            node.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke() == true
        })
        settle()
    }

    fun scrollFirstRowTo(index: Int) {
        assertTrue(onUi { nodes -> nodes.first { it.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null }
            .config.getOrNull(SemanticsActions.ScrollToIndex)?.action?.invoke(index) == true })
        settle()
    }

    fun bitmap(): Bitmap {
        val latch = CountDownLatch(1)
        var bitmap: Bitmap? = null
        var status = -1
        scenario.onActivity { activity ->
            val view = activity.window.decorView
            bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            PixelCopy.request(activity.window, checkNotNull(bitmap), { status = it; latch.countDown() }, Handler(Looper.getMainLooper()))
        }
        check(latch.await(10, TimeUnit.SECONDS) && status == PixelCopy.SUCCESS)
        return checkNotNull(bitmap)
    }

    fun shot(name: String) {
        val directory = File(context.getExternalFilesDir(null), "ui-r5").apply { mkdirs() }
        bitmap().let { image -> try { File(directory, "$name.png").outputStream().use {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        } } finally { image.recycle() } }
    }

    fun settle() {
        val latch = CountDownLatch(1)
        scenario.onActivity { activity ->
            val view = activity.window.decorView
            var remaining = 8
            val callback = object : Runnable {
                override fun run() { if (--remaining == 0) latch.countDown() else view.postOnAnimation(this) }
            }
            view.postOnAnimation(callback)
        }
        check(latch.await(10, TimeUnit.SECONDS)) { "布局未完成" }
        instrumentation.waitForIdleSync()
    }

    override fun close() { scenario.close() }
    data class Node(val bounds: Rect, val clickBounds: Rect, val touchBounds: Rect, val selected: Boolean?,
        val layout: TextLayoutResult?, val clickId: Int)
}

internal fun SemanticsNode.text(): String? = config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
