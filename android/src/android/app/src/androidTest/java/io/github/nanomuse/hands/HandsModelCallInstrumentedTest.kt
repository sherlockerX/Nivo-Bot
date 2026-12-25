package io.github.nanomuse.hands

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** 在Android运行时模拟不响应取消的模型，验证等待期限和两次请求的隔离。 */
@RunWith(AndroidJUnit4::class)
class HandsModelCallInstrumentedTest {
    /** 第一轮阻塞到第二轮开始后才返回，第二轮只能收到自己的回复。 */
    @Test
    fun should_ignoreLateReply_when_previousRequestTimedOut() {
        val parent = Job()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val startTime = SystemClock.elapsedRealtime()
        try {
            try {
                HandsModelCall.await(parent, timeoutMs = 800L, graceMs = 200L) {
                    started.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    returned.countDown()
                    "旧回复"
                }
                fail("阻塞的模型请求超过截止时间仍被采纳")
            } catch (_: TimeoutException) {
                assertEquals(0L, started.count)
                assertEquals(1L, returned.count)
                val elapsed = SystemClock.elapsedRealtime() - startTime
                assertTrue("等待耗时${elapsed}ms", elapsed in 950L..5_000L)
            }

            val reply = HandsModelCall.await(parent, timeoutMs = 5_000L) {
                release.countDown()
                assertTrue(returned.await(3, TimeUnit.SECONDS))
                "新回复"
            }
            assertEquals("新回复", reply)
            assertTrue(parent.isActive)
        } finally {
            release.countDown()
            parent.cancel()
        }
    }
}
