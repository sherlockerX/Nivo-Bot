package io.github.nanomuse.hands.vscreen

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 守住宿主屏幕入口边界，防止旧主屏能力重新接回AI执行路径。 */
class ScreenEntryPointFenceTest {
    private val sourceRoot = File("src/main/java")

    @Test
    fun `legacy main display helpers have no production callers`() {
        assertTrue("找不到Android源码目录：${sourceRoot.absolutePath}", sourceRoot.isDirectory)
        val retiredDeclarations = setOf("HandsCapsule.kt", "ScreenWords.kt")
        val forbidden = Regex("HandsApps\\s*\\.\\s*open\\s*\\(|\\bScreenWords\\b|\\bHandsCapsule\\b")
        val offenders = sourceRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name !in retiredDeclarations }
            .filter { forbidden.containsMatchIn(withoutComments(it.readText())) }
            .map { it.relativeTo(sourceRoot).path }
            .toList()
        assertTrue("旧主屏入口不应有调用者：$offenders", offenders.isEmpty())
    }

    @Test
    fun `task and compatibility router cannot invoke default display APIs`() {
        val files = listOf(
            "io/github/nanomuse/hands/HandsOperator.kt",
            "io/github/nanomuse/hands/HandsRuns.kt",
            "io/github/nanomuse/hands/HandsOffloadHandler.kt",
            "io/github/nanomuse/hands/vscreen/ScreenOffloadRouter.kt",
        )
        val forbidden = listOf(
            "MinisAccessibilityService", "ScreenWords", "HandsCapsule", "HandsApps.open",
            "context.startActivity(", "performGlobalAction(", "dispatchGesture(",
            ".performAction(", "ShizukuManager.runProcess(",
        )
        files.forEach { relativePath ->
            val source = withoutComments(source(relativePath))
            forbidden.forEach { operation ->
                assertFalse("${relativePath}越过控制器调用了$operation", source.contains(operation))
            }
        }
    }

    @Test
    fun `accessibility dispatch exposes only diagnostics and the virtual screen router`() {
        val body = method(
            "com/openminis/app/sandbox/offload/AccessibilityOffloadHandler.kt", "override fun handle(")
        assertTrue(body.contains("ScreenCallRegistry.requireSession(request)"))
        assertTrue(body.contains("ScreenOffloadRouter.accessibility(context, request)"))
        listOf("uiSub(", "tapSub(", "inputSub(", "scrollSub(", "gestureSub(", "waitSub(",
            "eventSub(", "notifySub(", "dialogSub(", "extractSub(", "ensureReady(").forEach {
            assertFalse("无障碍分发重新接回旧实现：$it", body.contains(it))
        }
    }

    @Test
    fun `privileged dispatch must classify every group before utility execution`() {
        val body = method("com/openminis/app/sandbox/offload/ShizukuOffloadHandler.kt", "override fun handle(")
        assertTrue(body.contains("ScreenLegacyAccess.shizuku(group, rest.firstOrNull())"))
        assertTrue(body.contains("ScreenOffloadRouter.shizuku(context, request)"))
        assertTrue(body.contains("ScreenOffloadRouter.unsupported(request)"))
        listOf("handleInput(", "handleActivity(", "handleDisplay(", "handleSettings(",
            "handlePermission(", "handleNotification(", "handleFile(", "handleUser(",
            "handleNetwork(", "handleExec(").forEach {
            assertFalse("特权分发重新接回未授权命令：$it", body.contains(it))
        }
    }

    @Test
    fun `external open and clock UI stay inside the virtual display`() {
        val open = source("com/openminis/app/sandbox/offload/OpenOffloadHandler.kt")
        val clock = method("com/openminis/app/sandbox/offload/AlarmOffloadHandler.kt", "private fun handleOpen(")
        listOf(open, clock).forEach { body ->
            assertTrue(body.contains("ScreenOffloadRouter.open(context, request, intent)"))
            assertFalse(body.contains("context.startActivity("))
        }
    }

    @Test
    fun `screen prompt cannot advertise a launcher or main display fallback`() {
        val prompt = source("io/github/nanomuse/hands/HandsPrompt.kt")
        assertFalse(prompt.contains("navigate_home"))
        assertTrue(prompt.contains("## Authorized apps"))
        assertTrue(prompt.contains("Never replay the action automatically"))
        assertTrue(prompt.contains("Only a real user action can return control"))
    }

    @Test
    fun `model app launch retains the epoch issued with its screenshot`() {
        val path = "io/github/nanomuse/hands/HandsOperator.kt"
        val observation = method(path, "private fun observe(")
        val navigation = method(path, "private fun performNavigation(")
        assertTrue("截图必须携带签发时的控制权版本", observation.contains("controlEpoch = observation.controlEpoch"))
        assertFalse("不能用新控制权为旧截图补签", observation.contains("session.controller.controlEpoch"))
        assertTrue("旧模型打开应用必须通过原控制权版本验证",
            navigation.contains("openApp(app.packageName, frame.controlEpoch)"))
    }

    @Test
    fun `manual input captures its epoch before joining the IO queue`() {
        val ui = source("io/github/nanomuse/ui/hands/HandsScreenControls.kt")
        val manual = ui.substringAfter("fun manual(").substringBefore("    SettingsSection(")
        val beforeQueue = manual.substringBefore("perform {")
        assertTrue("人工触发时必须固定控制权版本，不能等后台执行时读取新版本",
            beforeQueue.contains("val expectedEpoch = expected?.controlEpoch"))
        assertTrue("后台操作必须收到原版本", manual.contains("operation(current, expectedEpoch)"))
        assertFalse("后台不得为旧手势读取新版本", manual.substringAfter("perform {").contains(".controlEpoch"))
    }

    @Test
    fun `every manual gesture key and text input forwards the captured epoch`() {
        val ui = source("io/github/nanomuse/ui/hands/HandsScreenControls.kt") +
            source("io/github/nanomuse/ui/hands/FloatingScreenPreview.kt")
        val calls = Regex("\\.human(?:Tap|Swipe|Key|Text)\\([^)]*\\)").findAll(ui).map { it.value }.toList()
        assertTrue("应同时覆盖点击、滑动、返回、确认和文字输入", calls.size == 5)
        calls.forEach { call ->
            assertTrue("人工输入遗漏原控制权版本：$call", call.contains("expectedEpoch = epoch"))
        }
    }

    @Test
    fun `floating gesture retains the epoch captured at touch down`() {
        val window = source("io/github/nanomuse/ui/hands/FloatingPreviewWindow.kt")
        val gesture = method("io/github/nanomuse/ui/hands/FloatingPreviewWindow.kt", "private fun imageTouch(")
        val down = gesture.substringAfter("MotionEvent.ACTION_DOWN ->").substringBefore("MotionEvent.ACTION_UP ->")
        val up = gesture.substringAfter("MotionEvent.ACTION_UP ->").substringBefore("MotionEvent.ACTION_CANCEL ->")
        assertTrue("按下时固定控制代次", down.contains("imageEpoch = actions.epoch()"))
        assertTrue("抬起时传递原代次", up.contains("imageEpoch, swipe"))
        assertFalse("抬起时不能为旧手势补签", up.contains("actions.epoch()"))
        assertTrue("观察模式触摸只移动小窗", window.contains("control != ScreenControl.HUMAN_TAKEOVER"))
    }

    @Test
    fun `operator persistence cannot recapture a new account after invalidation`() {
        val path = "io/github/nanomuse/hands/HandsOperator.kt"
        val source = source(path)
        assertTrue(source.contains("private val accountOperation = AccountData.captureOperation()"))
        assertTrue(Regex("AccountData\\.captureOperation\\(\\)").findAll(source).count() == 1)
        listOf("private fun traceDir(", "private fun trace(", "private fun persist(").forEach { signature ->
            assertTrue("持久化必须持有原账号文件门禁：$signature", method(path, signature).contains("accountOperation.files {"))
        }
    }

    private fun source(relativePath: String): String {
        val file = File(sourceRoot, relativePath)
        assertTrue("找不到受检查源码：${file.absolutePath}", file.isFile)
        return file.readText()
    }

    private fun method(relativePath: String, signature: String): String {
        val source = source(relativePath)
        val start = source.indexOf(signature)
        assertTrue("方法签名已改变，需要重新审核入口：$signature", start >= 0)
        val end = source.indexOf("\n    private fun ", start + signature.length).takeIf { it >= 0 } ?: source.length
        return withoutComments(source.substring(start, end))
    }

    private fun withoutComments(source: String): String = source
        .replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
        .lineSequence().joinToString("\n") { it.substringBefore("//") }
}
