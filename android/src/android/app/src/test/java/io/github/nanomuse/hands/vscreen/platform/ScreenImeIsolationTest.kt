package io.github.nanomuse.hands.vscreen.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证副屏输入法不会因默认回退策略而在主屏弹出键盘。 */
class ScreenImeIsolationTest {
    @Test
    fun should_refusePrimaryAndInvalidDisplay_when_configuringKeyboard() {
        val backend = FakeBackend(listOf(2))
        val isolation = ScreenImeIsolation(backend::write, backend::read, backend::waitForPolicy)
        assertFalse(isolation.configure(0))
        assertFalse(isolation.configure(-1))
        assertFalse(isolation.isIsolated(0))
        assertTrue(backend.events.isEmpty())
    }

    @Test
    fun should_applyAndVerifyOnlyOwnedDisplay_when_keyboardPolicyIsAvailable() {
        val backend = FakeBackend(listOf(2))
        val isolation = ScreenImeIsolation(backend::write, backend::read, backend::waitForPolicy)
        assertTrue(isolation.configure(7))
        assertEquals(listOf("write:7:2", "read:7"), backend.events)
    }

    @Test
    fun should_refuseFallbackLocalAndUnknownPolicy_when_systemIgnoresWrite() {
        listOf(0, 1, -1, 99).forEach { policy ->
            val backend = FakeBackend(listOf(policy))
            val isolation = ScreenImeIsolation(backend::write, backend::read, backend::waitForPolicy)
            assertFalse(isolation.configure(7))
            assertEquals(1, backend.events.count { it.startsWith("write:") })
            assertEquals(3, backend.events.count { it == "read:7" })
            assertEquals(2, backend.events.count { it == "wait" })
        }
    }

    @Test
    fun should_allowBoundedCachePropagation_when_firstReadStillHasOldPolicy() {
        val backend = FakeBackend(listOf(1, 1, 2))
        val isolation = ScreenImeIsolation(backend::write, backend::read, backend::waitForPolicy)
        assertTrue(isolation.configure(7))
        assertEquals(2, backend.events.count { it == "wait" })
    }

    @Test
    fun should_refuseChangedPolicyWithoutRepairingGlobalState_when_checkingBeforeInput() {
        val backend = FakeBackend(listOf(2, 1))
        val isolation = ScreenImeIsolation(backend::write, backend::read, backend::waitForPolicy)
        assertTrue(isolation.configure(7))
        assertFalse(isolation.isIsolated(7))
        assertEquals(1, backend.events.count { it.startsWith("write:") })
    }

    /** 模拟系统异步更新策略，但不依赖Android运行环境。 */
    private class FakeBackend(private val policies: List<Int>) {
        val events = mutableListOf<String>()
        private var readCount = 0

        /** 记录写入目标，供主屏隔离断言使用。 */
        fun write(displayId: Int, policy: Int) { events.add("write:$displayId:$policy") }

        /** 每次读取返回一次系统状态，不因请求写入就假定生效。 */
        fun read(displayId: Int): Int {
            events.add("read:$displayId")
            return policies[readCount++.coerceAtMost(policies.lastIndex)]
        }

        /** 记录重试间隔，防止把失败实现成无限等待。 */
        fun waitForPolicy() { events.add("wait") }
    }
}
