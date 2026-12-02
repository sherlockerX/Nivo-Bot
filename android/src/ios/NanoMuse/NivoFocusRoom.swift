import SwiftUI

/// 专注入口复用应用房间布局，右上角进入记录、统计及背景图库。
struct NivoFocusRoom: View {
    var chrome: NanoMuseRoomChrome
    @ObservedObject private var model = NivoLifeModel.shared
    @ObservedObject private var navigation = NivoLifeNavigation.shared
    @Environment(\.scenePhase) private var scenePhase
    @State private var backgroundID = ""
    @State private var section = "timer"
    // 开始和提醒都用携带账户的请求呈现sheet：内容只读这一个值，不会因另一个状态还没刷新而显示空白页。
    @State private var startRequest: NivoFocusSheetRequest?
    @State private var isShowingBackgrounds = false
    @State private var reminderRequest: NivoFocusSheetRequest?
    @State private var immersive: NivoFocusPresentation?
    @State private var pendingStart: NivoFocusSession?
    @State private var deleting: NivoFocusSession?
    @State private var deletionScope: NivoLifeScope?
    @State private var didRestore = false
    @State private var isExporting = false
    @State private var pendingReflection: NivoLifeItemTarget?
    /// The task on the focus card: nil until the person picks one, so the default applies
    /// (the task focused on last, else one planned or due today); "" is no task.
    @State private var chosenTaskID: String?
    @State private var mode = NivoFocusMode.pomodoro
    @State private var minutes = 25
    @State private var isChoosingTask = false
    @State private var isCustomizing = false
    @State private var customMinutes = ""
    @State private var isShowingHelp = false

    var body: some View {
        VStack(spacing: 0) {
            header
            ScrollViewReader { proxy in
                ScrollView {
                    VStack(alignment: .leading, spacing: 20) {
                        if !model.isReady {
                            if let error = model.errorMessage {
                                NanoMuseErrorState(text: error) { Task { await model.activate() } }
                            } else { NanoMuseLoadingRows(count: 3) }
                        } else {
                            switch section {
                            case "records", "statistics": recordsPage
                            default: timer
                            }
                        }
                    }.padding(.horizontal, 20).padding(.top, 8).padding(.bottom, 24)
                        .frame(maxWidth: 880).frame(maxWidth: .infinity)
                        .id("top")
                }
                .onReceive(NotificationCenter.default.publisher(for: .nanoMuseReselectTab)) { note in
                    // The Focus glyph tapped again: back to the timer, at the top.
                    guard note.object as? String == NanoMuseTab.focus.rawValue else { return }
                    section = "timer"
                    withAnimation { proxy.scrollTo("top", anchor: .top) }
                }
            }
        }
        .background(NanoMuseTones.canvas.ignoresSafeArea())
        // Records and statistics are a page below the timer: no bar there (docs/design.md).
        .preference(key: NanoMuseHidesBarKey.self, value: section != "timer")
        .task {
            await model.activate()
            backgroundID = NivoFocusPreferences.background(owner: model.ownerKey)
            resolveEntry()
        }
        .nmOnChange(of: model.accessScope) { scope in
            if scope == nil { clearPresentations() }
            else {
                backgroundID = NivoFocusPreferences.background(owner: model.ownerKey)
                resolveEntry()
            }
        }
        .nmOnChange(of: navigation.focusTarget) { target in
            if target != nil { Task { await model.refresh(); resolveEntry() } }
        }
        .nmOnChange(of: navigation.focusTaskTarget) { target in
            if target != nil { Task { await model.refresh(); resolveEntry() } }
        }
        .modifier(NivoFocusRefresh(model: model, isVisible: immersive == nil))
        .nmOnChange(of: scenePhase) { phase in if phase == .active { Task { await model.refresh(); resolveEntry() } } }
        .onReceive(NotificationCenter.default.publisher(for: .nanoMuseAccountSwitched)) { _ in
            clearPresentations()
            backgroundID = NivoFocusPreferences.background(owner: model.ownerKey)
        }
        .sheet(item: $startRequest, onDismiss: {
            if let session = pendingStart { pendingStart = nil; present(session) }
            resolveEntry()
        }) { request in
            NivoFocusStartView(model: model, access: request.scope, initialTaskID: request.taskID,
                backgroundID: $backgroundID) { session in pendingStart = session }
        }
        .sheet(isPresented: $isShowingBackgrounds, onDismiss: resolveEntry) {
            if let scope = model.accessScope { NivoFocusBackgroundPicker(scope: scope, selectedID: $backgroundID) }
        }
        .sheet(item: $reminderRequest, onDismiss: resolveEntry) { request in
            NivoFocusReminderView(model: model, access: request.scope)
        }
        .sheet(isPresented: $isExporting, onDismiss: resolveEntry) {
            if let scope = model.accessScope { NivoLifeFileTransferView(kind: .focus, scope: scope) }
        }
        .fullScreenCover(item: $immersive, onDismiss: openPendingReflection) { presentation in
            NivoFocusImmersiveView(sessionID: presentation.id, model: model,
                backgroundID: presentation.backgroundID, access: presentation.scope,
                onReflection: { requestReflection(sessionID: presentation.id, scope: presentation.scope) },
                onFollowUp: { next in
                    guard model.accessScope == presentation.scope, immersive?.id == presentation.id else { return }
                    present(next)
                }) {
                guard model.accessScope == presentation.scope else { return }
                NivoFocusPreferences.dismissImmersive(presentation.id, owner: presentation.scope.ownerKey)
                if immersive?.id == presentation.id, immersive?.scope == presentation.scope { immersive = nil }
            }
        }
        .confirmationDialog(AppLocalized("Delete this focus record?"), isPresented: Binding(
            get: { deleting != nil }, set: { if !$0 { deleting = nil } }
        ), titleVisibility: .visible) {
            if let deleting, let deletionScope {
                Button(AppLocalized("Delete"), role: .destructive) {
                    guard pendingReflection == nil else { return }
                    Task { _ = await model.controlFocus(deleting, action: "delete", scope: deletionScope) }
                }.disabled(pendingReflection != nil)
            }
        } message: { Text(AppLocalized("It will be removed from focus statistics.")) }
        .alert(AppLocalized("Error"), isPresented: Binding(
            get: { model.errorMessage != nil && model.isReady && !isStarting && immersive == nil && !isExporting && !isShowingBackgrounds },
            set: { if !$0 { model.errorMessage = nil } }
        )) { Button(AppLocalized("Close")) { model.errorMessage = nil } } message: { Text(model.errorMessage ?? "") }
    }

    /// The page header on the timer (records, then a ••• with the rest); a back arrow on the records.
    private var header: some View {
        Group {
            if section == "timer" {
                NivoCompactRoomHeader(title: AppLocalized("Focus"), onMenu: chrome.onMenu) {
                    HStack(spacing: 10) {
                        NanoMuseRoundButton(symbol: "clock.arrow.circlepath", label: AppLocalized("Focus records")) { section = "records" }
                        Menu {
                            Button { isShowingBackgrounds = true } label: { Label(AppLocalized("Focus backgrounds"), systemImage: "photo") }
                                .disabled(model.accessScope == nil)
                            Button {
                                reminderRequest = model.accessScope.map { NivoFocusSheetRequest(scope: $0) }
                            } label: { Label(AppLocalized("Focus reminder"), systemImage: "bell") }
                                .disabled(model.accessScope == nil)
                            Divider()
                            Button { isExporting = true } label: { Label(AppLocalized("Export focus records"), systemImage: "square.and.arrow.up") }
                                .disabled(!model.isReady || model.isBusy || model.accessScope == nil)
                            Button { isShowingHelp = true } label: { Label(AppLocalized("How the timer works"), systemImage: "questionmark.circle") }
                        } label: { NanoMuseRoundDisc(symbol: "ellipsis") }
                        .accessibilityLabel(AppLocalized("More"))
                    }
                }
            } else {
                NanoMuseSecondaryBar(title: AppLocalized("Focus records"), onBack: { section = "timer" }) { EmptyView() }
            }
        }
        .alert(AppLocalized("How the timer works"), isPresented: $isShowingHelp) {
            Button(AppLocalized("OK")) {}
        } message: {
            Text(AppLocalized("Link a task, choose a background, then focus. Finishing a timer does not complete the task."))
        }
    }

    /// The first screen (docs/design.md): one card with the clock, the task and the background,
    /// the controls under it, then today's total and the last three records.
    private var timer: some View {
        VStack(alignment: .leading, spacing: 16) {
            focusCard
            if let active = model.activeFocus {
                NanoMusePrimaryButton(title: AppLocalized("Full screen"), symbol: "arrow.up.left.and.arrow.down.right") { present(active) }
                HStack(spacing: 10) {
                    NanoMuseSecondaryButton(title: AppLocalized(active.status == .paused ? "Resume" : "Pause"),
                                            symbol: active.status == .paused ? "play.fill" : "pause.fill") {
                        control(active, active.status == .paused ? "resume" : "pause")
                    }
                    NanoMuseSecondaryButton(title: AppLocalized("Finish focus"), symbol: "stop.fill") { control(active, "finish") }
                }
                .disabled(model.isBusy)
            } else {
                Picker(AppLocalized("Mode"), selection: $mode) {
                    ForEach(NivoFocusMode.allCases, id: \.rawValue) { Text($0.title).tag($0) }
                }
                .pickerStyle(.segmented)
                .nmOnChange(of: mode) { value in if value == .rest { minutes = 5 } else if minutes == 5 { minutes = 25 } }
                if mode != .stopwatch { minuteChips }
                NanoMusePrimaryButton(title: AppLocalized("Start focus"), symbol: "play.fill") { Task { await startNow() } }
                    .disabled(model.isBusy || model.accessScope == nil)
            }
            HStack {
                Text(String(format: AppLocalized("Focused today: %@"), NivoFocusFormat.spoken(todayMs)))
                    .font(.subheadline)
                    .foregroundStyle(NanoMuseTones.muted)
                Spacer(minLength: 8)
                Button(AppLocalized("All records") + " \u{203A}") { section = "records" }
                    .font(.subheadline)
                    .foregroundStyle(NanoMuseTones.action)
                    .frame(minHeight: 44)
            }
            ForEach(recentSessions) { session in recordCard(session) }
        }
    }

    private var focusCard: some View {
        ZStack(alignment: .bottomLeading) {
            NivoFocusBackdropView(backgroundID: backgroundID, ownerKey: model.ownerKey)
            LinearGradient(colors: [.black.opacity(0.1), .black.opacity(0.65)], startPoint: .top, endPoint: .bottom)
            VStack(alignment: .leading, spacing: 4) {
                if let active = model.activeFocus {
                    TimelineView(.periodic(from: .now, by: 1)) { _ in
                        Text(NivoFocusFormat.clock(NivoFocusPresentationRules.displayedDuration(active, clock: NivoLifeClock.sample())))
                            .font(.system(size: 56, weight: .semibold, design: .rounded))
                            .monospacedDigit()
                    }
                    Text(active.title).font(.headline).lineLimit(2)
                } else {
                    Text(mode == .stopwatch ? NivoFocusFormat.clock(0) : NivoFocusFormat.clock(Int64(minutes) * 60_000))
                        .font(.system(size: 56, weight: .semibold, design: .rounded))
                        .monospacedDigit()
                    Button { isChoosingTask = true } label: {
                        HStack(spacing: 4) {
                            Text(chosenTask?.title ?? AppLocalized("No linked task")).font(.headline).lineLimit(1)
                            Image(systemName: "chevron.down").font(.subheadline.weight(.semibold))
                        }
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(Text(AppLocalized("Link task")))
                    .accessibilityValue(Text(chosenTask?.title ?? AppLocalized("No linked task")))
                    .disabled(model.accessScope == nil)
                }
            }
            .foregroundStyle(.white)
            .padding(20)
        }
        .frame(height: 220)
        .clipShape(RoundedRectangle(cornerRadius: 28, style: .continuous))
        .overlay(alignment: .topTrailing) {
            Button { isShowingBackgrounds = true } label: {
                Image(systemName: "photo")
                    .font(.system(size: 17, weight: .semibold))
                    .foregroundStyle(.white)
                    .frame(width: 44, height: 44)
                    .background(.black.opacity(0.3), in: Circle())
            }
            .buttonStyle(.plain)
            .padding(12)
            .accessibilityLabel(Text(AppLocalized("Choose background")))
            .disabled(model.accessScope == nil)
        }
        .sheet(isPresented: $isChoosingTask) {
            if let scope = model.accessScope {
                NivoFocusTaskPicker(model: model, access: scope, selectedID: Binding(
                    get: { chosenTask?.id ?? "" }, set: { chosenTaskID = $0 }))
            }
        }
    }

    /// The durations to pick from, then Custom (1 to 180 minutes).
    private var minuteChips: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach([15, 25, 45, 60], id: \.self) { value in
                    chip(NivoFocusFormat.spoken(Int64(value) * 60_000), selected: minutes == value) { minutes = value }
                }
                let isCustom = ![15, 25, 45, 60].contains(minutes)
                chip(isCustom ? NivoFocusFormat.spoken(Int64(minutes) * 60_000) : AppLocalized("Custom"), selected: isCustom) {
                    customMinutes = String(minutes)
                    isCustomizing = true
                }
            }
        }
        .alert(AppLocalized("Custom duration"), isPresented: $isCustomizing) {
            TextField(AppLocalized("Minutes"), text: $customMinutes).keyboardType(.numberPad)
            Button(AppLocalized("Cancel"), role: .cancel) {}
            Button(AppLocalized("OK")) {
                if let value = Int(customMinutes.trimmingCharacters(in: .whitespaces)), (1...180).contains(value) { minutes = value }
            }
        } message: { Text(AppLocalized("Between 1 and 180 minutes.")) }
    }

    private func chip(_ label: String, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(label)
                .font(.subheadline.weight(.medium))
                .monospacedDigit()
                .foregroundStyle(selected ? NanoMuseTones.onInk : Color.primary)
                .padding(.horizontal, 16)
                .frame(minHeight: 44)
                .background(selected ? NanoMuseTones.ink : NanoMuseTones.surface2, in: Capsule())
                .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    /// History and statistics behind one segmented control, as Android's records page.
    private var recordsPage: some View {
        VStack(alignment: .leading, spacing: 16) {
            Picker(AppLocalized("Focus records"), selection: $section) {
                Text(AppLocalized("History")).tag("records")
                Text(AppLocalized("Statistics")).tag("statistics")
            }
            .pickerStyle(.segmented)
            .labelsHidden()
            if section == "statistics" { NivoFocusStatisticsView(model: model) } else { records }
        }
    }

    /// An open task of this account by id.
    private func openTask(_ id: String) -> NivoTodoTask? {
        model.tasks.first { $0.id == id && $0.ownerKey == model.ownerKey && $0.deletedAt == nil && $0.status != .done }
    }

    /// The card's task: the one picked, else the task focused on last, else the first open
    /// task planned or due today; none when there is no such task.
    private var chosenTask: NivoTodoTask? {
        if let chosenTaskID { return chosenTaskID.isEmpty ? nil : openTask(chosenTaskID) }
        for session in model.focusSessions {
            if let id = session.taskId, let task = openTask(id) { return task }
        }
        let today = NivoLifeDay.value()
        return model.tasks.first { task in
            task.ownerKey == model.ownerKey && task.deletedAt == nil && task.status != .done
                && (task.scheduledDay == today || task.dueDay == today)
        }
    }

    /// Minutes focused today, from the measured spans (rest and deleted records left out).
    private var todayMs: Int64 {
        let start = Calendar.current.startOfDay(for: Date())
        let end = Calendar.current.date(byAdding: .day, value: 1, to: start) ?? start
        return NivoFocusStatistics.distribution(
            sessions: model.focusSessions, spans: model.focusSpans,
            startMs: Int64(start.timeIntervalSince1970 * 1_000), endMs: Int64(end.timeIntervalSince1970 * 1_000),
            tasks: model.tasks
        ).totalMs
    }

    /// Start from the card: the task (or a plain "Focus"), the mode and minutes shown, the background
    /// on the card; then the full-screen timer, as the start sheet did.
    private func startNow() async {
        guard let scope = model.accessScope else { return }
        let task = chosenTask
        let selectedBackground = backgroundID
        let session = await model.startFocusResult(
            title: task?.title ?? AppLocalized("Focus"), taskID: task?.id, mode: mode, minutes: minutes,
            operationID: UUID().uuidString, scope: scope)
        guard let session, model.accessScope == scope else { return }
        NivoFocusPreferences.bindBackground(selectedBackground, sessionID: session.id, owner: scope.ownerKey)
        present(session)
        await NivoFocusNotifications.shared.requestPermission()
    }

    private func control(_ session: NivoFocusSession, _ action: String) {
        guard let scope = model.accessScope else { return }
        Task { _ = await model.controlFocus(session, action: action, scope: scope) }
    }

    private var recentSessions: [NivoFocusSession] {
        Array(model.focusSessions.filter { $0.status == .finished && $0.deletedAt == nil }
            .sorted { ($0.startedAt, $0.id) > ($1.startedAt, $1.id) }.prefix(3))
    }

    private var records: some View {
        LazyVStack(spacing: 12) {
            if model.focusSessions.isEmpty {
                NanoMuseEmptyState(symbol: "timer", title: AppLocalized("No focus records yet"),
                                   message: AppLocalized("Link a task, choose a background, then focus. Finishing a timer does not complete the task."))
                    .padding(.vertical, 24)
            }
            ForEach(model.focusSessions) { session in recordCard(session) }
        }
    }

    /// 首页与历史共用卡片及心得入口，起止日期均保留，跨午夜时段仍可辨认。
    private func recordCard(_ session: NivoFocusSession) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text(session.title).font(.headline)
                Spacer()
                Text(session.mode.title).font(.caption).foregroundStyle(.secondary)
            }
            VStack(alignment: .leading, spacing: 4) {
                Text(AppLocalized("Start") + ": " + Date(timeIntervalSince1970: Double(session.startedAt) / 1_000)
                    .formatted(date: .abbreviated, time: .shortened))
                if let endedAt = session.endedAt {
                    Text(AppLocalized("End") + ": " + Date(timeIntervalSince1970: Double(endedAt) / 1_000)
                        .formatted(date: .abbreviated, time: .shortened))
                }
            }.font(.caption).foregroundStyle(.secondary)
            HStack {
                Text(session.status.title)
                Spacer()
                Text(NivoFocusFormat.clock(session.elapsedMs)).monospacedDigit()
            }.font(.caption).foregroundStyle(.secondary)
            if session.isActive {
                Button(AppLocalized("Return to focus")) { present(session) }
            } else {
                if NivoFocusReflectionRules.canReflect(session), let scope = model.accessScope {
                    Button(AppLocalized("Record reflection")) { requestReflection(sessionID: session.id, scope: scope) }
                        .disabled(model.isBusy || pendingReflection != nil || !model.isMosaicReady)
                }
                Button(AppLocalized("Delete"), role: .destructive) {
                    deletionScope = model.accessScope
                    deleting = session
                }
                    .font(.caption).disabled(model.isBusy || pendingReflection != nil)
            }
        }.padding(18).frame(maxWidth: .infinity, alignment: .leading)
            .background(NanoMuseTones.surface, in: RoundedRectangle(cornerRadius: 20))
    }

    private var isStarting: Bool { startRequest != nil }

    private func present(_ session: NivoFocusSession) {
        guard let scope = model.accessScope, session.ownerKey == scope.ownerKey,
              model.focusSessions.contains(where: { $0.id == session.id }) else { return }
        NivoFocusPreferences.rememberImmersive(session.id, owner: scope.ownerKey)
        immersive = NivoFocusPresentation(id: session.id, scope: scope,
            backgroundID: NivoFocusPreferences.background(forSession: session.id, owner: scope.ownerKey))
    }

    private func resolveEntry() {
        guard let scope = model.accessScope, !isStarting, !isShowingBackgrounds, !isExporting, reminderRequest == nil,
              pendingReflection == nil else { return }
        _ = NivoFocusPreferences.restorableSession(owner: scope.ownerKey, sessions: model.focusSessions)
        let destination = NivoLifeEntryRules.focusDestination(
            requestedSessionID: navigation.takeFocusTarget(), requestedTask: navigation.takeFocusTaskTarget(),
            storedID: NivoFocusPreferences.immersiveSession(owner: scope.ownerKey),
            sessions: model.focusSessions, tasks: model.tasks, scope: scope,
            shouldRestore: !didRestore
        )
        didRestore = true
        switch destination {
        case .session(let identifier):
            if let session = model.focusSessions.first(where: { $0.id == identifier }) { present(session) }
        case .task(let identifier):
            // A task's "Focus" action: the card takes the task, Start stays the person's.
            chosenTaskID = identifier
            section = "timer"
        case .busy: model.errorMessage = NivoLifeModel.message(NivoLifeError.activeSessionExists)
        case .unavailable: model.errorMessage = AppLocalized("This item no longer exists. Reload the list.")
        case .none: break
        }
    }

    private func prepareStart(taskID: String) {
        guard let scope = model.accessScope else { return }
        startRequest = NivoFocusSheetRequest(scope: scope, taskID: taskID)
    }

    private func clearPresentations() {
        pendingReflection = nil
        immersive = nil
        pendingStart = nil
        deleting = nil
        deletionScope = nil
        startRequest = nil
        isShowingBackgrounds = false
        reminderRequest = nil
        isExporting = false
        didRestore = false
    }

    /// 先清除全屏恢复标记；有全屏时仅排队，等待系统完成关闭后再跨模块导航。
    private func requestReflection(sessionID: String, scope: NivoLifeScope) {
        guard pendingReflection == nil, model.accessScope == scope, !model.isBusy, model.isMosaicReady,
              let session = model.focusSessions.first(where: { $0.id == sessionID && $0.ownerKey == scope.ownerKey }),
              NivoFocusReflectionRules.canReflect(session) else { return }
        pendingReflection = NivoLifeItemTarget(id: sessionID, scope: scope)
        NivoFocusPreferences.dismissImmersive(sessionID, owner: scope.ownerKey)
        if immersive != nil { immersive = nil }
        else { openPendingReflection() }
    }

    /// 原生与经典宿主都复用此一次性入口，不在全屏退场动画中呈现编辑器。
    private func openPendingReflection() {
        guard let target = pendingReflection else { return }
        pendingReflection = nil
        guard model.accessScope == target.scope else { return }
        navigation.openReflection(sessionID: target.id, scope: target.scope)
    }
}

/// 开始专注或提醒设置的一次请求，账户在打开时确定。
private struct NivoFocusSheetRequest: Identifiable {
    let scope: NivoLifeScope
    var taskID = ""
    let id = UUID().uuidString
}

/// 全屏展示保存会话标识，后续状态始终从当前账户仓库读取。
private struct NivoFocusPresentation: Identifiable {
    var id: String
    var scope: NivoLifeScope
    var backgroundID: String
}

/// 开始之前选择模式和待办，不用导航到另一个页面补填任务语义。
private struct NivoFocusStartView: View {
    @ObservedObject var model: NivoLifeModel
    let access: NivoLifeScope
    @Binding var backgroundID: String
    var onStarted: (NivoFocusSession) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var taskID = ""
    @State private var title = ""
    @State private var mode = NivoFocusMode.pomodoro
    @State private var minutes = 25
    @State private var isChoosingBackground = false
    @State private var isChoosingTask = false
    @State private var operationID = UUID().uuidString

    init(model: NivoLifeModel, access: NivoLifeScope, initialTaskID: String,
         backgroundID: Binding<String>, onStarted: @escaping (NivoFocusSession) -> Void) {
        self.model = model
        self.access = access
        _taskID = State(initialValue: initialTaskID)
        _backgroundID = backgroundID
        self.onStarted = onStarted
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker(AppLocalized("Mode"), selection: $mode) {
                        ForEach(NivoFocusMode.allCases, id: \.rawValue) { Text($0.title).tag($0) }
                    }.pickerStyle(.segmented)
                    if mode != .stopwatch {
                        Stepper(value: $minutes, in: 1...180) {
                            HStack { Text(AppLocalized("Minutes")); Spacer(); Text(minutes.formatted()).monospacedDigit() }
                        }
                    }
                }
                Section(AppLocalized("Task")) {
                    Button { isChoosingTask = true } label: {
                        LabeledContent(AppLocalized("Link task"), value: model.tasks.first { $0.id == taskID }?.title ?? AppLocalized("No linked task"))
                    }
                    if taskID.isEmpty { TextField(AppLocalized("What will you focus on?"), text: $title) }
                }
                Section(AppLocalized("Background")) {
                    Button { isChoosingBackground = true } label: {
                        VStack(alignment: .leading, spacing: 8) {
                            NivoFocusBackdropView(backgroundID: backgroundID, ownerKey: model.ownerKey, thumbnail: true)
                                .frame(height: 180).clipShape(RoundedRectangle(cornerRadius: 18))
                            Text(AppLocalized("Choose background")).foregroundStyle(NanoMuseTones.action)
                        }
                        .contentShape(Rectangle())
                    }.buttonStyle(.plain).accessibilityLabel(AppLocalized("Choose background"))
                }
                if let error = model.errorMessage { Text(error).foregroundStyle(.red) }
            }
            .disabled(model.isBusy)
            .navigationTitle(AppLocalized("Start focus")).navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(AppLocalized("Cancel")) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(AppLocalized("Start")) { Task { await start() } }
                        .disabled(model.isBusy || model.accessScope != access
                            || (!taskID.isEmpty && !model.tasks.contains(where: { $0.id == taskID && $0.ownerKey == access.ownerKey && $0.deletedAt == nil && $0.status != .done }))
                            || (taskID.isEmpty && title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty))
                }
            }
            .sheet(isPresented: $isChoosingBackground) {
                // 使用开始页打开时确定的账户，不读随时可能变化的全局范围。
                NivoFocusBackgroundPicker(scope: access, selectedID: $backgroundID)
            }
            .sheet(isPresented: $isChoosingTask) {
                NivoFocusTaskPicker(model: model, access: access, selectedID: $taskID)
            }
            .nmOnChange(of: title) { _ in operationID = UUID().uuidString }
            .nmOnChange(of: taskID) { _ in operationID = UUID().uuidString }
            .nmOnChange(of: mode) { value in
                operationID = UUID().uuidString
                if value == .rest { minutes = 5 }
            }
            .nmOnChange(of: minutes) { _ in operationID = UUID().uuidString }
            .onReceive(NotificationCenter.default.publisher(for: .nanoMuseAccountSwitched)) { _ in dismiss() }
            .nmOnChange(of: model.accessScope) { if $0 != access { dismiss() } }
            .onAppear { model.errorMessage = nil }
        }
    }

    private func start() async {
        guard model.accessScope == access else { return }
        let selectedBackground = backgroundID
        let result = await model.startFocusResult(title: title, taskID: taskID.isEmpty ? nil : taskID,
                                                  mode: mode, minutes: minutes, operationID: operationID, scope: access)
        guard let session = result, model.accessScope == access else { return }
        NivoFocusPreferences.bindBackground(selectedBackground, sessionID: session.id, owner: access.ownerKey)
        onStarted(session)
        dismiss()
        await NivoFocusNotifications.shared.requestPermission()
    }
}

extension NivoFocusMode {
    var title: String {
        switch self {
        case .pomodoro: return AppLocalized("Pomodoro")
        case .stopwatch: return AppLocalized("Stopwatch")
        case .rest: return AppLocalized("Break")
        }
    }
}

extension NivoFocusStatus {
    var title: String {
        switch self {
        case .running: return AppLocalized("Running")
        case .paused: return AppLocalized("Paused")
        case .finished: return AppLocalized("Finished")
        }
    }
}

/// 时间只做显示格式化，不反向解析成可写入的专注证据。
enum NivoFocusFormat {
    /// "1 hr 5 min", "25 min": a duration as words, in the person's language.
    static func spoken(_ milliseconds: Int64) -> String {
        let formatter = DateComponentsFormatter()
        formatter.allowedUnits = milliseconds >= 3_600_000 ? [.hour, .minute] : [.minute]
        formatter.unitsStyle = .short
        formatter.zeroFormattingBehavior = .dropLeading
        return formatter.string(from: TimeInterval(max(0, milliseconds / 60_000) * 60)) ?? ""
    }

    static func clock(_ milliseconds: Int64) -> String {
        let seconds = max(0, milliseconds / 1_000)
        if seconds >= 3_600 { return String(format: "%02lld:%02lld:%02lld", seconds / 3_600, seconds / 60 % 60, seconds % 60) }
        return String(format: "%02lld:%02lld", seconds / 60, seconds % 60)
    }
}
