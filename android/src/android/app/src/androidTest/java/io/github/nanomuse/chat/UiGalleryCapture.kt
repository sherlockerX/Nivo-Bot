package io.github.nanomuse.chat

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Window
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.MainActivity
import com.openminis.app.MinisApp
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.ModelEntry
import com.openminis.app.data.model.ProviderCredential
import com.openminis.app.data.model.ProviderInstance
import com.openminis.app.data.model.ProviderType
import com.openminis.app.ui.chat.ChatViewModel
import com.openminis.app.ui.chat.ChatViewModelStore
import io.github.nanomuse.home.MainChat
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith

/**
 * nanoMuse: 界面审查用的截图集，不是回归测试（类名不以Test结尾，全量运行不会选中）。
 * 用回环夹具模型跑两轮真实对话，再逐个打开底栏页面、抽屉和设置，截下当前窗口。
 * 截图写到外部文件目录的 gallery/ 下，由主机用 adb pull 取回。
 */
@RunWith(AndroidJUnit4::class)
class UiGalleryCapture {
    private val app: MinisApp = ApplicationProvider.getApplicationContext()
    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var vm: ChatViewModel
    private val prefix = InstrumentationRegistry.getArguments().getString("galleryPrefix", "light")

    @Test fun capture() = runBlocking {
        check(app.packageName.endsWith(".uitest")) { "只允许隔离.uitest包" }
        withTimeout(15_000) {
            while (!app.subsystemsReady()) delay(50)
            app.providerRepository.awaitConfigLoaded()
        }
        app.getSharedPreferences("nanomuse", Context.MODE_PRIVATE).edit()
            .putBoolean("feed.first_day", true).putBoolean("setup.done", true).commit()
        PersonalRecordsLoopbackProvider().use { server ->
            val id = "gallery-${UUID.randomUUID()}"
            app.providerRepository.addInstance(ProviderInstance(id, "Gallery", ProviderType.openAI,
                ProviderCredential.apiKey, customBaseURL = server.baseUrl, appendV1Suffix = false))
            app.providerRepository.addEntry(ModelEntry(id, LLMModel("fixture-personal-records",
                "Gallery model", "Fixture", contextWindow = 131_072, maxOutputTokens = 256)))
            val entry = app.providerRepository.config.value.modelEntries.single { it.providerInstanceId == id }
            app.providerRepository.lastUsedEntryId = entry.id
            scenario = ActivityScenario.launch(MainActivity::class.java)
            val mainId = withTimeout(15_000) { MainChat.sessionId.first { it != null } }!!
            vm = withContext(Dispatchers.Main) {
                withTimeout(15_000) {
                    var found = ChatViewModelStore.existingViewModel(mainId)
                    while (found == null) { delay(100); found = ChatViewModelStore.existingViewModel(mainId) }
                    found
                }
            }
            withContext(Dispatchers.Main) {
                withTimeout(15_000) { vm.nmAwaitSessionReady() }
                vm.selectEntry(entry.id)
            }
            delay(1_500)
            shot("01-chat-empty")

            server.enqueueText(FIRST_REPLY)
            send("帮我把明天的安排整理一下，按优先级排")
            shot("02-chat-reply")

            server.enqueueText(SECOND_REPLY)
            send("怎么看当前在哪个分支？")
            shot("03-chat-two-turns")

            withContext(Dispatchers.Main) { vm.setInputText("明天上午的组会改到十点了") }
            delay(800)
            shot("04-composer-text")
            withContext(Dispatchers.Main) {
                vm.setInputText("第一行：组会改到十点\n第二行：论文第三节先写方法部分\n第三行：晚上跑步改成游泳")
            }
            delay(800)
            shot("05-composer-multiline")
            withContext(Dispatchers.Main) { vm.setInputText("") }
            delay(500)

            if (click("nm_open_drawer")) {
                delay(1_200)
                shot("06-drawer")
                if (click("nm_drawer_settings")) {
                    delay(1_200)
                    shot("07-settings")
                    back()
                } else back()
                delay(1_000)
            }
            for ((name, label) in listOf("08-todo" to "nm_todo_title", "09-focus" to "nm_focus_title",
                    "10-mosaic" to "nm_tab_mosaic", "11-coach" to "nm_tab_coach")) {
                if (click(label)) {
                    delay(1_500)
                    shot(name)
                }
            }
            click("nm_tab_chat")
            delay(800)
            scenario.close()
            app.providerRepository.removeInstance(id)
        }
    }

    private suspend fun send(text: String) {
        scenario.onActivity { vm.sendMessage(text) }
        withContext(Dispatchers.Main) {
            withTimeout(30_000) { vm.isStreaming.first { it } }
            withTimeout(30_000) { vm.isStreaming.first { !it } }
        }
        delay(1_500)
        // 直接调用ViewModel发送不会让列表回到底部；有“回到最新”按钮就点一下，截到用户发送后的样子。
        if (click("nm_a11y_scroll_bottom", waitMs = 600)) delay(1_000)
    }

    /** 按资源名找标签，找不到（旧版没有这个页面）就跳过。 */
    private suspend fun click(resourceName: String, waitMs: Long = 5_000): Boolean {
        val res = app.resources.getIdentifier(resourceName, "string", app.packageName)
        if (res == 0) return false
        val label = app.getString(res)
        val deadline = System.currentTimeMillis() + waitMs
        while (System.currentTimeMillis() < deadline) {
            if (Build.VERSION.SDK_INT >= 33) automation.clearCache()
            val node = find(label)
            if (node != null) return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            delay(150)
        }
        return false
    }

    private fun find(label: String): AccessibilityNodeInfo? {
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        automation.rootInActiveWindow?.let(pending::add)
        while (pending.isNotEmpty()) {
            val node = pending.removeFirst()
            if (node.isVisibleToUser && (node.text?.toString() == label || node.contentDescription?.toString() == label)) {
                var current: AccessibilityNodeInfo? = node
                while (current != null && !current.isClickable) current = current.parent
                if (current != null) return current
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(pending::add)
        }
        return null
    }

    private fun back() {
        automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
    }

    private suspend fun shot(name: String) {
        delay(700)
        var window: Window? = null
        scenario.onActivity { window = it.window }
        val target = checkNotNull(window)
        var bitmap: Bitmap? = null
        scenario.onActivity {
            val view = target.decorView
            bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        }
        val latch = CountDownLatch(1)
        var result = -1
        PixelCopy.request(target, checkNotNull(bitmap), { code -> result = code; latch.countDown() },
            Handler(Looper.getMainLooper()))
        check(latch.await(5, TimeUnit.SECONDS) && result == PixelCopy.SUCCESS) { "截图失败：$name $result" }
        val dir = File(app.getExternalFilesDir(null), "gallery").apply { mkdirs() }
        File(dir, "$prefix-$name.png").outputStream().use { checkNotNull(bitmap).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        val FIRST_REPLY = """
            好的，按优先级排成三件事：

            1. **上午 9:00 组会**：带上上周实验的三张图。
            2. **下午写论文第三节**，目标 800 字。
            3. **晚上 8:00 跑步 30 分钟**。

            这两件可以放到后天：

            - 回复导师的邮件
            - 整理参考文献

            需要的话，我可以把它们加进待办。
        """.trimIndent()

        val SECOND_REPLY = """
            用这条命令：

            ```bash
            git branch --show-current
            ```

            它只输出当前分支的名字。
        """.trimIndent()
    }
}
