package io.github.nanomuse.hands

import io.github.nanomuse.account.AccountOperationGate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 任务卡不能跨越账号数据代次展示，也不能被旧任务的回调恢复。 */
class HandsTaskStateTest {
    private val accounts = AccountOperationGate()

    /** 每个测试结束时撤销所创建的内存状态。 */
    @After fun clear() { accounts.beginTransition() }

    /** 完成结果即使已经释放副屏，也需要在数据归属切换时清空。 */
    @Test fun should_clearFinishedResult_when_accountChanges() {
        HandsTaskState.begin("run-a", "chat-a", accounts.capture())
        HandsTaskState.finish(result("run-a"))
        assertEquals("done", HandsTaskState.snapshot.value?.status)
        accounts.beginTransition()
        assertNull(HandsTaskState.snapshot.value)
    }

    /** 失效的任务回调不能把已清除的界面重新填入旧内容。 */
    @Test fun should_rejectLateUpdates_when_previousAccountWasInvalidated() {
        HandsTaskState.begin("run-a", "chat-a", accounts.capture())
        accounts.beginTransition()
        accounts.finishTransition()
        HandsTaskState.publish("run-a", "chat-a", "running", 2, "old content")
        HandsTaskState.finish(result("run-a"))
        assertNull(HandsTaskState.snapshot.value)
    }

    /** 新任务只接受自己所属运行的发布与结束回调。 */
    @Test fun should_keepNewTask_when_previousRunFinishesLate() {
        HandsTaskState.begin("run-a", "chat-a", accounts.capture())
        HandsTaskState.begin("run-b", "chat-b", accounts.capture())
        HandsTaskState.finish(result("run-a"))
        assertEquals("run-b", HandsTaskState.snapshot.value?.runId)
        assertEquals("preparing", HandsTaskState.snapshot.value?.status)
    }

    /** 用户停止后迟到的成功结果不能把任务标成已完成。 */
    @Test fun should_remainStopped_when_successArrivesAfterStop() {
        HandsTaskState.begin("run-a", "chat-a", accounts.capture())
        HandsTaskState.stopped("run-a")
        HandsTaskState.finish(result("run-a"))
        assertEquals("stopped", HandsTaskState.snapshot.value?.status)
    }

    /** 控制请求尚未返回时任务可能已经完成，迟到错误不能把结果卡改为暂停。 */
    @Test fun should_keepCompletedResult_when_controlFailsAfterFinish() {
        HandsTaskState.begin("run-a", "chat-a", accounts.capture())
        HandsTaskState.publish("run-a", "chat-a", "running", 1, "working")
        HandsTaskState.finish(result("run-a"))
        val finished = HandsTaskState.snapshot.value

        HandsTaskState.publish("run-a", "chat-a", "paused", 1, "CONTROL_FAILED")

        assertEquals(finished, HandsTaskState.snapshot.value)
    }

    /** 异步控制失败也不能覆盖任务自身已经结束的失败原因和步数。 */
    @Test fun should_keepFailureResult_when_controlFailsAfterFinish() {
        HandsTaskState.begin("run-a", "chat-a", accounts.capture())
        HandsTaskState.finish(result("run-a").copy(outcome = HandsOperator.Outcome.Failed("TASK_FAILED"), steps = 3))
        val finished = HandsTaskState.snapshot.value

        HandsTaskState.publish("run-a", "chat-a", "paused", 1, "CONTROL_FAILED", "old question")

        assertEquals(finished, HandsTaskState.snapshot.value)
    }

    /** 正常暂停与继续仍需要发布进度，只有已经提交结果的运行才冻结状态。 */
    @Test fun should_publishProgress_when_activeTaskResumes() {
        HandsTaskState.begin("run-a", "chat-a", accounts.capture())
        HandsTaskState.publish("run-a", "chat-a", "paused", 1, "waiting", "continue?")
        assertEquals("paused", HandsTaskState.snapshot.value?.status)

        HandsTaskState.publish("run-a", "chat-a", "running", 2, "working")

        assertEquals("running", HandsTaskState.snapshot.value?.status)
        assertEquals(2, HandsTaskState.snapshot.value?.step)
        assertEquals("working", HandsTaskState.snapshot.value?.message)
        assertNull(HandsTaskState.snapshot.value?.question)
        assertNull(HandsTaskState.snapshot.value?.result)
    }

    private fun result(runId: String) = HandsOperator.Result(
        HandsOperator.Outcome.Done("result"), 1, runId, null, null, emptyList(), null,
    )
}
