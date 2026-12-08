package io.github.nanomuse.hands

import android.content.Context
import com.openminis.app.R
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.focus.lock.LockAutomation
import io.github.nanomuse.guard.*
import io.github.nanomuse.hands.task.RunCheckpoint
import io.github.nanomuse.hands.task.RunCheckpointStore
import io.github.nanomuse.hands.vscreen.ScreenCallRegistry
import io.github.nanomuse.hands.vscreen.ScreenPreferences
import io.github.nanomuse.identity.NanoMuseIdentity
import io.github.nanomuse.media.MediaOffloadHandler
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** 保留原CLI名称，任务启动、进度和结果分开，所有控制绑定真实宿主会话。 */
class HandsOffloadHandler(private val context: Context) : NativeOffloadHandler {
    /** 缺少可信来源的控制请求直接拒绝，不降级使用主屏。 */
    override fun handle(request: NativeOffloadRequest): NativeOffloadResult = try {
        val args = MediaOffloadHandler.Args(request.argv.drop(1))
        when (val command = args.positional.firstOrNull()) {
            null, "help", "--help", "-h" -> NativeOffloadResult(0, HELP)
            "status" -> ok(if (args.get("run-id").isNullOrBlank()) readiness() else details(request, args))
            "apps" -> ok(apps())
            "history" -> history(request)
            "run" -> start(request, args)
            "pause", "resume", "stop" -> control(request, args, command)
            "takeover" -> refused("USER_ACTION_REQUIRED", "Open the phone operation page and tap Take control.")
            else -> refused("INVALID_ARGUMENT", "Unknown subcommand: $command", 2)
        }
    } catch (failure: Exception) {
        refused(failure.message?.take(160) ?: "SCREEN_OPERATION_FAILED", "The operation was not confirmed. Check status before retrying.")
    }

    private fun readiness(): JSONObject {
        val ready = Hands.readiness(context)
        val blockers = buildList {
            if (!Hands.enabled(context)) add("HANDS_DISABLED")
            if (!ready.androidOk) add("INDEPENDENT_FOCUS_UNAVAILABLE")
            if (!ready.serviceOn) add("ACCESSIBILITY_REQUIRED")
            if (!ready.privilegedReady) add("SHIZUKU_REQUIRED")
            if (!ready.disclosureAccepted) add("SCREEN_DISCLOSURE_REQUIRED")
            if (ready.authorizedApps == 0) add("APP_AUTHORIZATION_REQUIRED")
            if (ready.model == null) add("VISION_MODEL_REQUIRED")
            if (LockAutomation.isBlocked(context)) add("focus_locked")
        }
        return JSONObject().put("enabled", Hands.enabled(context)).put("ready", blockers.isEmpty())
            .put("usable", blockers.isEmpty()).put("blockers", JSONArray(blockers))
            .put("android_14_or_newer", android.os.Build.VERSION.SDK_INT >= 34)
            .put("android_11_or_newer", ready.androidOk).put("display_capabilities", "verified_at_start")
            .put("backend", "virtual_display")
            .put("running", Hands.active.value).put("settings", Hands.DEEP_LINK).put("view_url", Hands.DEEP_LINK)
    }

    private fun apps(): JSONObject {
        val allowed = ScreenPreferences.allowedPackages(context)
        val apps = HandsApps.launchable(context)
        return JSONObject().put("count", apps.size).put("apps", JSONArray().apply {
            apps.forEach { put(JSONObject().put("name", it.label).put("package", it.packageName)
                .put("authorized", it.packageName in allowed)) }
        })
    }

    private fun start(request: NativeOffloadRequest, args: MediaOffloadHandler.Args): NativeOffloadResult {
        val sessionId = ScreenCallRegistry.requireSession(request)
        LockAutomation.requireAllowed(context)
        val task = args.get("task")?.trim().orEmpty()
        require(task.isNotEmpty() && task.length <= 8_000) { "TASK_REQUIRED_OR_TOO_LONG" }
        if (!readiness().getBoolean("ready")) return ok(readiness().put("ok", false).put("outcome", "not_ready"))
        val maximum = args.get("max-steps")?.let { it.toIntOrNull()?.takeIf { value -> value in 0..500 }
            ?: error("INVALID_MAX_STEPS") } ?: HandsOperator.DEFAULT_MAX_STEPS
        val runId = HandsRuns.start(context, HandsOperator.Options(task, args.get("app"), maximum, sessionId,
            NanoMuseIdentity.name(context), Locale.getDefault().getDisplayLanguage(Locale.ENGLISH))) {
            ScreenCallRegistry.requireSession(request)
            Unit
        }
        return ok(JSONObject().put("ok", true).put("outcome", "started").put("run_id", runId)
            .put("view_url", Hands.DEEP_LINK).put("next", "Poll status --run-id. Started does not mean completed."))
    }

    private fun details(request: NativeOffloadRequest, args: MediaOffloadHandler.Args): JSONObject = AccountData.captureOperation().files {
        val sessionId = ScreenCallRegistry.requireSession(request)
        AccountData.requireAvailable()
        val runId = requiredRunId(args)
        val snapshot = HandsTaskState.snapshot.value?.takeIf { it.runId == runId && it.sessionId == sessionId }
        if (snapshot == null) {
            val saved = RunCheckpointStore.loadRun(traceDirectory(sessionId), runId, sessionId) ?: error("RUN_NOT_FOUND")
            return@files checkpoint(saved)
        }
        val json = JSONObject().put("run_id", runId).put("status", snapshot.status).put("outcome", snapshot.status)
            .put("steps", snapshot.step).put("message", snapshot.message).put("question", snapshot.question ?: JSONObject.NULL)
            .put("running", Hands.active.value && snapshot.status !in TERMINAL).put("view_url", Hands.DEEP_LINK)
        snapshot.result?.let { result ->
            json.put("trace", result.tracePath ?: JSONObject.NULL).put("model", result.model ?: JSONObject.NULL)
                .put("log", JSONArray(result.log))
            when (val outcome = result.outcome) {
                is HandsOperator.Outcome.Done -> if (snapshot.status != "stopped") json.put("answer", outcome.answer)
                is HandsOperator.Outcome.NeedsUser -> json.put("question", outcome.question)
                is HandsOperator.Outcome.Failed -> json.put("message", outcome.message)
                is HandsOperator.Outcome.Infeasible -> json.put("message", outcome.message)
                is HandsOperator.Outcome.Stopped -> json.put("message", outcome.message)
                is HandsOperator.Outcome.FocusLocked -> json.put("message", outcome.message).put("error", "focus_locked")
            }
        }
        json.put("ok", true).put("completed", snapshot.status == "done")
    }

    private fun control(request: NativeOffloadRequest, args: MediaOffloadHandler.Args, command: String): NativeOffloadResult {
        val sessionId = ScreenCallRegistry.requireSession(request)
        val runId = requiredRunId(args)
        val snapshot = HandsTaskState.snapshot.value
        check(snapshot?.runId == runId && snapshot.sessionId == sessionId && Hands.active.value) { "RUN_NOT_ACTIVE" }
        val answer = args.get("answer")?.takeIf { it.isNotBlank() }
        require(answer == null || answer.length <= 8_000) { "ANSWER_TOO_LONG" }
        if (command == "resume") {
            check(snapshot.status in setOf("paused", "needs_user", "human")) { "RUN_NOT_PAUSED" }
            if (snapshot.question != null) check(answer != null) { "ANSWER_REQUIRED" }
            confirmResume(request, sessionId, runId, answer)
        }
        HandsRuns.control(runId, command, answer)
        return ok(JSONObject().put("ok", true).put("run_id", runId).put("outcome", "control_requested")
            .put("action", command).put("next", "Read status for the actual state."))
    }

    private fun confirmResume(request: NativeOffloadRequest, sessionId: String, runId: String, answer: String?) = runBlocking {
        val watcher = launch {
            while (isActive) {
                delay(500)
                val stillTrusted = runCatching { ScreenCallRegistry.requireSession(request) == sessionId }.getOrDefault(false)
                if (!stillTrusted || HandsTaskState.snapshot.value?.runId != runId || !Hands.active.value) {
                    this@runBlocking.cancel("CONTROL_CHANGED")
                }
            }
        }
        try {
            val description = if (answer == null) context.getString(R.string.nm_screen_continue_request)
                else context.getString(R.string.nm_screen_reply_request, answer)
            val decision = RiskGate.ask(RiskRequest(sessionId = sessionId, kind = GuardKind.SCREEN,
                assessment = RiskAssessment(RiskClass.SAFE, description,
                    warnings = listOf(context.getString(R.string.nm_screen_explicit_control))), preview = description))
            check(decision == RiskDecision.ALLOW_ONCE) { "USER_ACTION_REQUIRED" }
            ScreenCallRegistry.requireSession(request)
        } finally { watcher.cancel() }
    }

    private fun history(request: NativeOffloadRequest): NativeOffloadResult = AccountData.captureOperation().files {
        val sessionId = ScreenCallRegistry.requireSession(request)
        AccountData.requireAvailable()
        val entries = RunCheckpointStore.recent(traceDirectory(sessionId), sessionId)
        ok(JSONObject().put("runs", JSONArray().apply { entries.forEach { put(checkpoint(it)) } }).put("count", entries.size))
    }

    private fun traceDirectory(sessionId: String): File {
        require(sessionId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "SCREEN_CALL_UNTRUSTED" }
        return File(context.filesDir, "minis-sessions/$sessionId/attachments/hands")
    }

    private fun checkpoint(saved: RunCheckpoint) = JSONObject().put("run_id", saved.runId)
        .put("status", saved.status).put("steps", saved.step).put("goal", saved.goal.summary)
        .put("checkpoints", JSONArray(saved.checkpoints.map { it.summary }))
        .put("evidence", JSONArray(saved.evidence.map { it.summary })).put("can_resume", false)
        .put("view_url", Hands.DEEP_LINK).put("ok", true)

    private fun requiredRunId(args: MediaOffloadHandler.Args): String = args.get("run-id")?.takeIf(RunCheckpointStore::isRunId)
        ?: error("RUN_ID_REQUIRED")

    private fun refused(code: String, message: String, exitCode: Int = 3) = NativeOffloadResult(exitCode,
        JSONObject().put("ok", false).put("error", code).put("message", message).put("view_url", Hands.DEEP_LINK)
            .put("tell_user", "Explain the limitation. Never retry through the primary screen or a privileged shell.").toString() + "\n")

    private fun ok(body: JSONObject) = NativeOffloadResult(0, body.toString(2) + "\n")

    companion object {
        private val TERMINAL = setOf("done", "stopped", "failed", "infeasible", "focus_locked", "interrupted")
        const val HELP = """nanomuse-hands: the existing phone operator, using an authorized virtual display
Usage:
  nanomuse-hands status
  nanomuse-hands apps
  nanomuse-hands run --task "<goal>" [--app "<authorized app>"] [--max-steps N]
  nanomuse-hands status --run-id ID
  nanomuse-hands pause --run-id ID
  nanomuse-hands resume --run-id ID [--answer "<user clarification>"]
  nanomuse-hands stop --run-id ID
  nanomuse-hands history

run returns started, not done. Poll status for actual progress. Resume through chat requires a real approval card.
Take control in the original phone-operation page. Missing permissions, focus lock, unsupported apps or
primary-screen conflicts never fall back to main-screen automation. Restarted tasks remain interrupted.
Exit codes: 0 accepted/read; 2 invalid syntax; 3 refused. Read status for task outcomes.
"""
    }
}
