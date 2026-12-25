package io.github.nanomuse.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import org.junit.Assert.assertEquals
import org.junit.Test

/** 模拟后台运行、接力与空闲宽限期，避免真实等待。 */
@OptIn(ExperimentalCoroutinesApi::class)
class RunWakePolicyTest {
    /** 只看对话不加锁，其他任务接力时不松锁，最后一项结束两分钟才释放。 */
    @Test fun should_releaseAfterLastRun_when_idleAndRestart() = runTest {
        val chat = MutableStateFlow(emptySet<String>())
        val scheduled = MutableStateFlow(false)
        val events = mutableListOf<Boolean>()
        val watcher = launch { RunWakePolicy.observe(chat, scheduled, { events.add(true) }, { events.add(false) }) }
        runCurrent()
        assertEquals(emptyList<Boolean>(), events)
        chat.value = setOf("a", "b")
        runCurrent()
        scheduled.value = true
        chat.value = emptySet()
        advanceTimeBy(150_000)
        assertEquals(listOf(true), events)
        scheduled.value = false
        advanceTimeBy(119_999)
        chat.value = setOf("c")
        advanceTimeBy(10_000)
        assertEquals(listOf(true), events)
        chat.value = emptySet()
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(listOf(true, false), events)
        scheduled.value = true
        runCurrent()
        watcher.cancel()
        watcher.join()
        assertEquals(listOf(true, false, true, false), events)
    }
}
