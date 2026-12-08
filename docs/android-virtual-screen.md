# Android virtual screen

Nivo uses the existing Hands settings, screen-model selection and chat tools to operate authorized apps on a virtual display. There is no second agent or separate product module. The app has to support launch on a secondary display; authorization alone does not establish compatibility.

## Setup and controls

1. Use Android11 or later and start Shizuku13 or later. Grant Nivo access through its existing Shizuku authorization.
2. Enable Nivo's accessibility service. In the original phone-operation page, choose a model that accepts images.
3. Read and accept the screen-content explanation, then select the apps the operator may use. Screenshots and relevant screen text reach the chosen provider during a task. App authorization is separate from Android permissions.
4. Enable the floating-window permission from the phone-operation page. Ask in the original chat: the service opens a floating preview above the chat, with pause, continue, takeover and stop controls. Drag its title or observation image, enlarge it or collapse it while reading. It does not take the chat's keyboard focus. Only explicit takeover enables taps and swipes on the preview.
5. If the task asks a question, answer in that page or ask the chat to continue with the answer. A chat-requested resume uses a real confirmation card; the model cannot declare a manual takeover itself.

Back, Enter and manual text entry remain on the phone-operation page during takeover. Return control explicitly. The large embedded preview has been removed from that page; leaving it no longer hides the floating preview. If the available screen area is too small, the window temporarily collapses and restores its requested size when space returns.

The floating preview uses a blue-grey frame in the light theme and a dark frame in the dark theme. Its header combines the title and current state, while its footer has separate pause or continue, takeover and stop actions with vector icons. Taking over highlights the screen border and changes the first action to hand control back. The collapsed capsule keeps the state visible. Short button labels have full accessibility descriptions, and expanded controls retain48dp touch targets; narrow spaces collapse the preview rather than squeezing the actions. The frame and icons do not run continuous decorative animations.

The app picker searches both app names and package names using partial matches, without case sensitivity. Leading and trailing spaces are ignored. Filtering does not change your app selections. If no app matches, clear the search to return to the full list.

Shizuku starts a limited Binder service. Nivo verifies display ownership, content-destruction policy and independent focus. An unsupported device, missing grant, protected image, or foreground-app conflict is reported. None enables primary-display fallback. Overlay permission is required for the floating preview, separately from the privileges that create and control the display. Without it, the task notification points to the missing permission and retains pause and stop controls.

Shizuku can run with ADB shell privileges without root. On Android11 and later, wireless debugging can start it on the phone; after a reboot, non-root Shizuku needs to be started again. Its permission grant does not prove that the vendor provides every display API. The current implementation also requires accessibility for fresh display-specific screenshots and editable-node text input. MediaProjection screen-sharing consent does not replace these display and input privileges.

Before opening a third-party app, the service sets the owned display's IME policy to hide the system keyboard and reads it back. A fallback, local, unknown or revoked policy blocks operation. This avoids relying on Android's secondary-display default, which may send the keyboard to the main display. Manual text entry remains available in the Nivo preview. This changes neither the chosen input method nor the main display's keyboard policy.

The preview keeps its controls above the chat keyboard when enlarged or dragged. If Android omits keyboard insets for the unfocused overlay, it uses the main display's input-method window bounds. This layout query reads window types and rectangles only, without reading input content or accessibility nodes.

## Device capability checks

Android11 is the minimum version for probing. There is no brand allowlist. Before creating a display, the service resolves the required trusted-display, independent-focus, touch and destroy-on-removal flags. It then verifies the actual display ownership, focus flags, removal behavior and hidden-keyboard policy. Missing or revoked capabilities produce a capability error rather than primary-screen operation. Standard older Android releases may lack these capabilities; allowing the probe does not claim they are supported. Android14 and later also require successful runtime checks.

## Service connection troubleshooting

A reproduced startup failure on the Android36.1 emulator with Shizuku13.6.0 occurred before the user-service constructor: Android rejected duplicate per-domain network rules during the provider's application initialization. Removing the redundant localhost rules kept the existing base HTTP policy and system certificate anchors unchanged. Instrumentation regression tests check those effective platform policies as well as real service connection and display creation. This fix does not establish the cause of every OEM timeout.

Waiting for the Shizuku user-service connection callback has a fixed30-second budget, including dispatch time. After connecting, the protocol handshake retains its separate4-second RPC timeout. A connection timeout occurs before a virtual display is created. It does not by itself establish that the target app, keyboard or display configuration failed. If the service cannot connect, the page asks you to restart Shizuku, confirm Nivo's authorization and try again.

Each connection attempt has its own SDK tag. Binding and callback cleanup are dispatched on the main thread, while the connection wait remains on a worker thread. Cancellation invalidates that attempt, and a queued bind that has already expired cannot start a service. Cleanup detaches the callback before requesting service destruction; a failed detach still requests destruction. A late callback from an old attempt cannot publish a new usable connection. There is no automatic replay of the failed task.

The host records connection stages and elapsed time for diagnosis without recording task text, screenshots or the authorized app list. Logs can distinguish delayed dispatch from a missing service callback. A phone log is still needed to establish whether a particular failure was caused by service startup, Shizuku availability or vendor restrictions; successful unit tests do not establish device recovery.

App launch waits for Activity Manager to accept the request and then checks the actual task on the intended display. It does not wait for the target app to finish rendering its first frame inside the short input lease. A fresh screenshot remains required before automated input; a launch receipt is not a completed task.

## Task and tool contract

`nanomuse-hands` remains the compatibility command name. Its control contract is now asynchronous:

```sh
nanomuse-hands run --task "Read the saved list" --app "an authorized app"
nanomuse-hands status --run-id RUN_ID
nanomuse-hands pause --run-id RUN_ID
nanomuse-hands resume --run-id RUN_ID --answer "the user's clarification"
nanomuse-hands stop --run-id RUN_ID
nanomuse-hands history
```

`started` means accepted, not completed. `status` returns the current stage, question or final outcome. `history` reads at most20 local checkpoints from the authenticated chat. Checkpoints use a versioned summary format, contain no replayable display lease and never resume actions after process restart. Incomplete stored runs read as `interrupted`. Raw screenshots are not saved in the default trace.

New summary records are limited to200 runs per chat, ordered by their actual checkpoint and trace modification times. File access is bound to the account-data generation that started the task. The current task remains protected during cleanup. Result-image saving and dedicated Todo or Mosaic shortcut buttons are not provided by this build; the original chat tools can read the summary and organize it with their existing confirmation rules.

The host binds screen calls to an active shell process and chat. A caller-supplied session string is insufficient. Other chats cannot control a run. While Hands owns the display, legacy direct screen commands cannot compete with it, even from the same chat. Legacy accessibility and Shizuku screen commands route to the same controller; unsupported global keys, arbitrary privileged shell commands and unrestricted intents are rejected. Dedicated non-UI tools remain available. Alarm creation retains its dedicated skip-UI request; alarm UI needs manual handling.

The loop creates a bounded subgoal plan, retains at most20 turns of text and the last2 images, and has a30-minute monotonic total budget including pauses. A second model call checks proposed completion against the goal and a fresh screenshot. This is additional model verification, not a guarantee of real-world success. Unknown action results require inspection before continuing; they are not automatically replayed. The task does not mark Todos done or add Focus duration.

## Lifecycle and limits

- Foreground notification controls are bound to the run. A stale notification cannot stop a later run. The service is not sticky and does not replay a task after process death.
- Startup reserves one host-owned slot before waiting for the foreground service. Stopping during startup invalidates that slot too. Cancellation immediately refuses new local actions and stops renewal; an event already submitted to Android cannot be retracted. Service revocation and its short lease bound the remaining in-flight work.
- A short service lease expires without host renewal. Pause, stop, authorization changes and account invalidation revoke it. Returning from manual control changes the epoch, invalidating old human gestures too.
- The privileged service also fixes its own30-minute resource deadline when creating the display. It checks expiry on input, observation and renewal and during periodic cleanup. A frozen host with a live Binder cannot extend that deadline; pauses do not reset it. Cleanup still depends on the system allowing the service to run, so vendor freezing needs phone testing.
- Automatic actions use a new screenshot from the exact display, task/component checks, view geometry and a compact image-change check. A changed or outdated page requires another observation. These checks do not create an atomic transaction across Android services.
- The existing foreground service owns the floating preview independently of the settings Activity. Collapsing it stops bitmap copying while the image consumer keeps draining buffers. Ending the run, changing account, locking the screen or losing overlay permission removes the window and its image references. Late frames cannot restore a closed or replaced run. Unlocking may restore the preview, but does not resume automation.
- Screen-off pauses automation. This build does not claim locked-screen or screen-off execution. It does not wake the phone. A temporary legacy-tool display expires after60seconds idle, except during manual takeover or pause; every run still has a30-minute limit.
- The current display is720×1280 at240dpi with a fixed orientation. Runtime rotation or resize is rejected. Some apps refuse secondary displays or route a singleton task back to the main display. Such behaviour must be tested on the actual device.
- Chinese and multiline input uses the currently verified editable accessibility node on that display. There is no global-clipboard fallback. Node actions and task migration are separate Android operations, so they require device testing; unsupported fields ask for manual input.
- The legacy CLI sends `--double` as one continuous gesture without another screenshot between taps. Combining it with `--long` or `--duration` is rejected before input. Late pause or resume errors cannot move a completed task back to an active state.
- Explicit legacy CLI screenshot saving checks the original account and request before writing or cleanup. Existing directory symlinks are rejected. Cleanup retains at most12 conventionally named screenshots and preserves unrelated images and files. Path checks do not provide atomic protection against concurrent replacement of ancestor directories.

## System thermal status

The thermal status reported by Android is a system protection level, not a temperature reading in degrees. Nivo previously paused at `SEVERE` (`3`) or above. The current policy reduces its own screen workload at that level and pauses at `CRITICAL` (`4`) or above:

|Android thermal status|Virtual-screen behavior|
|---|---|
|`0` to `2`, `NONE` through `MODERATE`|Normal preview refresh interval of250ms and a minimum400ms between screenshots.|
|`3`, `SEVERE`|Preview refresh and screenshot intervals increase to1000ms. A performance-limit message appears, without a hard pause for this level alone.|
|`4` to `6`, `CRITICAL` through `SHUTDOWN`|Automation pauses and reports system thermal protection.|
|Unknown value or failed status read|Operation is blocked with a separate thermal-status-unavailable error, rather than being reported as overheating.|

Nivo adjusts only its own screenshot and preview workload; it does not change Android thermal controls. A pause reason records the condition that triggered the pause and may no longer describe the current system status. Continuing reads the status again and requires an explicit action; recovery never resumes a task automatically. If the task has already ended, start a new task.

Continuing or taking over must pass both status checks and service renewal. A failure returns control to paused, so a later heartbeat cannot silently complete the failed action. Diagnostics under `VirtualScreenThermal` record status changes and error types, without screenshot contents or input text.

The thermal value from the reported phone incident is unknown. This policy and its wording do not establish the cause of that incident or prove that the revised behavior works on a particular OEM device; phone testing is still required.

## Screenshot conversion

The accessibility callback hands the hardware buffer to one bounded background worker. Bitmap conversion no longer blocks the main thread. A busy worker rejects another conversion without queuing buffers; timeout, interruption and late results release their owned resources. The five-second capture limit remains in force. An emulator with insufficient memory can still time out and is not evidence of phone performance.

## Validation status

Gesture timing uses a fixed monotonic deadline. Full display, keyboard-policy and target checks still run before every DOWN, MOVE and UP event; short waiting slices check the live lease without repeating platform queries when no event is sent. Reflection initialization and the first complete check finish before the press starts. Slow steps consume the requested duration instead of adding it again, and overdue intermediate positions are skipped while the final position is retained. More than100ms of lateness beyond the requested end cancels the gesture and reports an unknown action result without automatic retry. Cancellation cannot retract events Android has already delivered, and vendor input latency still requires phone testing.

Pure tests cover ownership, control epochs, expiry, duplicate and uncertain actions, observations, bounded history, checkpoints and preview coordinate mapping. Gradle unit tests and an APK build validate compilation and resource wiring. Neither substitutes for a phone test.

The phone acceptance checklist is in [the Chinese guide](zh/android-virtual-screen.md). Main-screen isolation during real app transitions, input focus, Shizuku recovery, vendor background freezing, incoming calls, screen-off, rotation and battery use remain unverified until tested on the target device. The MIT attribution for adapted agent-vscreen code is retained in `NOTICE`.
