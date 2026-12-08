//
//  NanoMuseShell.swift
//  nanoMuse
//
//  The Muse shell on iPhone and iPad: one main chat pinned to the Chat tab,
//  a bottom bar for Chat / Tasks / Focus / Mosaic / Coach, and a side
//  drawer with Goals, Library and Ideas (secondary pages) and the other chats. The upstream split layout (ContentView)
//  stays reachable from the drawer and from the Settings switch. The first
//  run (NanoMuseFirstRun) shows in front of it all until the account and a
//  model are in. Android: ui/home/*.
//

import SwiftUI
import Combine

// MARK: - Preferences

enum NanoMuseShellPrefs {
    private static let shellKey = "nanomuse.shell.enabled"
    private static let headerKey = "nanomuse.header.enabled"

    /// The Muse shell on phones (off → the upstream OpenMinis layout).
    static var shell: Bool {
        get { UserDefaults.standard.object(forKey: shellKey) as? Bool ?? true }
        set { UserDefaults.standard.set(newValue, forKey: shellKey) }
    }

    /// The face · name · status header in the chat's navigation bar.
    static var museHeader: Bool {
        get { UserDefaults.standard.object(forKey: headerKey) as? Bool ?? true }
        set { UserDefaults.standard.set(newValue, forKey: headerKey) }
    }
}

// MARK: - Tabs

enum NanoMuseTab: String, CaseIterable, Identifiable {
    case chat, mosaic, feed, ideas, todo, focus, goals, library
    var id: String { rawValue }

    /// The bar's glyphs, in the Android build's order (docs/design.md). Goals, Library and Ideas
    /// are not in the bar: they open from the drawer as secondary pages.
    static var bar: [NanoMuseTab] { [.chat, .todo, .focus, .mosaic, .feed] }

    /// A page that opens from the drawer over the current tab: a back arrow, no bar, and back
    /// returns to the tab that was showing before.
    var isSecondary: Bool { !Self.bar.contains(self) }

    var title: String {
        switch self {
        case .chat: return AppLocalized("tab.chat") // its own key: 聊天 as on Android, not upstream's 闲聊
        case .mosaic: return AppLocalized("Mosaic")
        case .feed: return AppLocalized("Coach")
        case .ideas: return AppLocalized("Ideas")
        case .todo: return AppLocalized("Tasks")
        case .focus: return AppLocalized("Focus")
        case .goals: return AppLocalized("Goals")
        case .library: return AppLocalized("Library")
        }
    }

    var symbol: String {
        switch self {
        case .chat: return "bubble.left"
        case .mosaic: return "square.grid.2x2"
        case .feed: return "graduationcap"
        case .ideas: return "lightbulb"
        case .todo: return "checklist"
        case .focus: return "timer"
        case .goals: return "flag"
        case .library: return "folder"
        }
    }

    var selectedSymbol: String {
        switch self {
        case .chat: return "bubble.left.fill"
        case .mosaic: return "square.grid.2x2.fill"
        case .feed: return "graduationcap.fill"
        case .ideas: return "lightbulb.fill"
        case .todo: return "checklist"
        case .focus: return "timer"
        case .goals: return "flag.fill"
        case .library: return "folder.fill"
        }
    }
}

// MARK: - Root

/// What MinisApp shows: the Muse shell on phones, the upstream split
/// layout elsewhere. Also hosts the avatar studio sheet when the shell is
/// not around to do it.
struct NanoMuseRoot: View {
    @AppStorage("nanomuse.shell.enabled") private var shellEnabled = true
    @State private var hasSessions: Bool?
    @State private var setupDone = NanoMuseFirstRun.isDone
    @State private var showSetupSettings = false
    @State private var showClassicSettings = false
    // 关闭一个sheet的同时打开另一个会被系统忽略，所以等第一个关闭后再打开完整设置。
    @State private var opensClassicSettingsAfterSetup = false
    @ObservedObject private var life = NivoLifeModel.shared
    @ObservedObject private var accountData = NanoMuseAccountData.shared

    /// The Muse shell on iPhone and iPad alike; off → the upstream layout.
    private var usesShell: Bool { shellEnabled }

    /// 欢迎页只对新安装显示；跳过或已有对话后，本地功能无需模型即可打开。
    private var needsSetup: Bool? {
        if setupDone { return false }
        guard let hasSessions else { return nil }
        return NanoMuseFirstRun.needed(hasSessions: hasSessions, done: setupDone)
    }

    var body: some View {
        Group {
            if !accountData.isReady || needsSetup == nil {
                // 启动时档案还在准备，显示加载状态而不是一片空白。
                ProgressView()
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .background(ChatColors.background.ignoresSafeArea())
            } else if needsSetup == true {
                NanoMuseFirstRunView(
                    onStart: { setupDone = true },
                    onSettings: { showSetupSettings = true }
                )
                .onAppear {
                    if UserDefaults.standard.string(forKey: "pendingSettingsReopen") != nil { showSetupSettings = true }
                }
                // The gear opens Muse's settings page; the OpenMinis list is under "All settings".
                .sheet(isPresented: $showSetupSettings, onDismiss: {
                    if opensClassicSettingsAfterSetup {
                        opensClassicSettingsAfterSetup = false
                        showClassicSettings = true
                    }
                }) {
                    NavigationStack {
                        NanoMuseSettingsHomeView(onAllSettings: {
                            opensClassicSettingsAfterSetup = true
                            showSetupSettings = false
                        }, showsCloseButton: true)
                    }
                }
                .sheet(isPresented: $showClassicSettings) {
                    NanoMuseClassicCover(wantsSettings: true)
                }
            } else if usesShell {
                NanoMuseHomeView()
            } else {
                ContentView()
                    .nanoMuseStudioPresenter(enabled: true)
                    .nanoMuseAgentPagePresenter(enabled: true, onOpenSession: { id in
                        NotificationCenter.default.post(name: .openSessionFromIntent, object: nil, userInfo: ["sessionId": id])
                    }, onPrefillChat: { text in
                        NotificationCenter.default.post(name: .nanoMuseComposerPrefill, object: nil, userInfo: ["text": text])
                    }, onOpenRoutines: nil)
            }
        }
        .modifier(NivoLifeClassicPresenter(enabled: !usesShell))
        .disabled(accountData.isChangingAccount)
        .overlay {
            if accountData.isChangingAccount { NivoAccountRecoveryOverlay() }
        }
        .task {
            // The focus session on the Lock Screen follows the life model from launch on.
            NivoFocusLiveActivity.shared.start()
            await accountData.start()
            await startAccountServices()
        }
        .nmOnChange(of: accountData.isChangingAccount) { changing in
            if !changing { Task { await startAccountServices() } }
        }
        .onReceive(NotificationCenter.default.publisher(for: .sessionDidCreate)) { _ in
            hasSessions = true
        }
        .alert(AppLocalized("Error"), isPresented: Binding(
            get: { life.accountCleanupError != nil }, set: { if !$0 { life.accountCleanupError = nil } }
        )) { Button(AppLocalized("Close")) { life.accountCleanupError = nil } } message: {
            Text(life.accountCleanupError ?? "")
        }
    }

    /// 文件恢复成功后才开放同步和生活资料，重试恢复也走同一个启动顺序。
    @MainActor private func startAccountServices() async {
        guard accountData.isReady, !accountData.isChangingAccount else { return }
        // 本地档案就绪后只启动本机功能，不注册旧云同步任务。
        await life.activate()
        hasSessions = !NanoMuseSync.shared.visible(await ChatStore.shared.listSessions()).isEmpty
        // 旧训练已转为回顾页，启动时不再自动创建旧版出题任务。
        NanoMuseFeedFlow.retireLegacyRoutine()
    }
}

/// Presents the agent's page when the header's face is tapped.
struct NanoMuseAgentPagePresenter: ViewModifier {
    var enabled: Bool
    var onOpenSession: (String) -> Void
    var onPrefillChat: (String) -> Void
    /// nil → the page's "Manage routines" opens the routines list in place.
    var onOpenRoutines: (() -> Void)?
    @State private var shown = false
    @State private var showRoutines = false
    // 形象页关闭后才打开定时任务列表；同一刻关闭再打开第二个sheet会被系统忽略。
    @State private var opensRoutinesAfterDismiss = false

    func body(content: Content) -> some View {
        content
            .onReceive(NotificationCenter.default.publisher(for: .nanoMuseOpenAgentPage)) { _ in
                guard enabled else { return }
                shown = true
            }
            .sheet(isPresented: $shown, onDismiss: {
                guard opensRoutinesAfterDismiss else { return }
                opensRoutinesAfterDismiss = false
                if let onOpenRoutines { onOpenRoutines() } else { showRoutines = true }
            }) {
                NanoMuseAgentPage(
                    onOpenSession: { id in shown = false; onOpenSession(id) },
                    onPrefillChat: { text in shown = false; onPrefillChat(text) },
                    onOpenRoutines: {
                        opensRoutinesAfterDismiss = true
                        shown = false
                    }
                )
            }
            .sheet(isPresented: $showRoutines) {
                NavigationStack {
                    NanoMuseRoutinesView()
                        .toolbar { ToolbarItem(placement: .cancellationAction) { Button(AppLocalized("Done")) { showRoutines = false } } }
                }
            }
    }
}

extension View {
    func nanoMuseAgentPagePresenter(enabled: Bool, onOpenSession: @escaping (String) -> Void, onPrefillChat: @escaping (String) -> Void, onOpenRoutines: (() -> Void)?) -> some View {
        modifier(NanoMuseAgentPagePresenter(enabled: enabled, onOpenSession: onOpenSession, onPrefillChat: onPrefillChat, onOpenRoutines: onOpenRoutines))
    }
}

/// Presents the avatar studio when the header's face is tapped.
struct NanoMuseStudioPresenter: ViewModifier {
    var enabled: Bool
    @State private var shown = false

    func body(content: Content) -> some View {
        content
            .onReceive(NotificationCenter.default.publisher(for: .nanoMuseOpenAvatarStudio)) { _ in
                guard enabled else { return }
                shown = true
            }
            .sheet(isPresented: $shown) {
                NanoMuseAvatarStudioView()
            }
    }
}

extension View {
    func nanoMuseStudioPresenter(enabled: Bool) -> some View {
        modifier(NanoMuseStudioPresenter(enabled: enabled))
    }
}

// MARK: - Main chat

/// The one conversation the Chat tab always shows. Remembered across
/// launches (UserDefaults); resolved as: the remembered session when it
/// still exists → the most recent session → a fresh draft.
@MainActor
final class NanoMuseMainChat: ObservableObject {
    static let key = "nanomuse.main_chat.session"
    static let draftPrefix = "__new__"

    @Published private(set) var chatId: String?
    @Published private(set) var isDraft = false
    /// The id the view model is cached under: the session, or nil while a draft has not been sent yet.
    @Published private(set) var liveId: String?

    private var cancellables: Set<AnyCancellable> = []
    private var resolutionID = UUID()

    init() {
        NotificationCenter.default.publisher(for: .sessionDidCreate)
            .receive(on: RunLoop.main)
            .sink { [weak self] note in self?.sessionCreated(note) }
            .store(in: &cancellables)
        // C10: another account signed in — its own main chat, or a fresh draft; never the
        // conversation the previous account left pinned here.
        NotificationCenter.default.publisher(for: .nanoMuseAccountSwitched)
            .receive(on: RunLoop.main)
            .sink { [weak self] _ in self?.accountSwitched() }
            .store(in: &cancellables)
    }

    /// 恢复当前账户的普通聊天，不把最近执行的训练或定时任务当成主聊天。
    func resolve() {
        resolve(preferredID: UserDefaults.standard.string(forKey: Self.key))
    }

    private func resolve(preferredID: String?) {
        let account = NanoMuseAccountData.shared
        guard account.isReady, !account.isChangingAccount else { return }
        let owner = account.current
        let generation = account.generation
        let token = UUID()
        resolutionID = token
        Task { @MainActor [self] in
            let sessions = await ChatStore.shared.listSessions()
            // 查询等待期间可能切号、主动新建或固定另一会话，旧结果不能覆盖新的选择。
            guard resolutionID == token, account.isReady, !account.isChangingAccount,
                  account.current == owner, account.generation == generation else { return }
            let candidates = NanoMuseSync.shared.visible(sessions).map {
                NivoMainChatRules.Candidate(id: $0.id, updatedAt: $0.updatedAt, isRemote: $0.isRemote, source: $0.source)
            }
            if let identifier = NivoMainChatRules.select(candidates, preferredID: preferredID) {
                UserDefaults.standard.set(identifier, forKey: Self.key)
                set(identifier, draft: false)
                return
            }
            UserDefaults.standard.removeObject(forKey: Self.key)
            set(Self.draftPrefix + UUID().uuidString, draft: true)
        }
    }

    /// C10: the account changed under the tab. The chat it showed for the account that came
    /// back is pinned again when it is still there; otherwise the tab resolves as on a first
    /// launch — the account's own conversations, or a draft the account's synced main adopts.
    private func accountSwitched() {
        resolutionID = UUID()
        chatId = nil
        liveId = nil
        isDraft = false
        let remembered = NanoMuseSync.shared.rememberedMainSession ?? UserDefaults.standard.string(forKey: Self.key)
        resolve(preferredID: remembered)
    }

    /// Pin another conversation to the Chat tab.
    func pin(_ id: String) {
        resolve(preferredID: id)
    }

    /// C7: a synced main conversation takes the place of a draft that has not been sent yet.
    func adoptIfDraft(_ id: String) {
        guard isDraft else { return }
        pin(id)
    }

    /// Start the main chat over with an empty draft.
    func startFresh() {
        resolutionID = UUID()
        UserDefaults.standard.removeObject(forKey: Self.key)
        set(Self.draftPrefix + UUID().uuidString, draft: true)
    }

    private func set(_ id: String, draft: Bool) {
        isDraft = draft
        chatId = id
        liveId = draft ? nil : id
    }

    private func sessionCreated(_ note: Notification) {
        guard isDraft, let realId = note.object as? String else { return }
        let draftId = (note.userInfo as? [String: String])?["draftId"]
        guard draftId == chatId else { return }
        resolutionID = UUID()
        // The draft became a real session: remember it, keep the view as is
        // (the view model is already cached under the real id).
        UserDefaults.standard.set(realId, forKey: Self.key)
        liveId = realId
    }
}

// MARK: - Keyboard

/// Hides the bottom bar while the keyboard is up, as Android's IME does.
@MainActor
final class NanoMuseKeyboardWatcher: ObservableObject {
    @Published private(set) var visible = false
    private var cancellables: Set<AnyCancellable> = []

    init() {
        NotificationCenter.default.publisher(for: UIResponder.keyboardWillShowNotification)
            .receive(on: RunLoop.main)
            .sink { [weak self] _ in self?.visible = true }
            .store(in: &cancellables)
        NotificationCenter.default.publisher(for: UIResponder.keyboardWillHideNotification)
            .receive(on: RunLoop.main)
            .sink { [weak self] _ in self?.visible = false }
            .store(in: &cancellables)
    }
}

// MARK: - Home

struct NanoMuseHomeView: View {
    @StateObject private var main = NanoMuseMainChat()
    @StateObject private var keyboard = NanoMuseKeyboardWatcher()
    @ObservedObject private var life = NivoLifeModel.shared
    @ObservedObject private var lifeNavigation = NivoLifeNavigation.shared
    /// The composer's voice panel stands in for the keyboard: the bottom bar leaves the same way.
    @ObservedObject private var voiceMode = VoiceModePreference.shared
    /// Read replies aloud, the switch in the main chat's ••• menu.
    @ObservedObject private var voiceOutput = VoiceOutputState.shared
    /// "Rename chat" from the main chat's ••• menu.
    @StateObject private var rename = NanoMuseRenamePrompt()

    @State private var tab: NanoMuseTab = .chat
    /// The bar tab a secondary page (Goals, Library, Ideas) returns to.
    @State private var returnTab: NanoMuseTab = .chat
    @State private var drawerOpen = false
    @State private var chatPath: [String] = []
    @State private var thinkingAvailability: [String: Bool] = [:]
    /// The Muse header's measured height over the main chat (`nmTopOverlay`), without the status bar.
    @State private var chatHeaderHeight: CGFloat = 0
    @State private var showClassic = false
    @State private var classicWantsSettings = false
    @State private var showNanoMuseSettings = false
    // 设置页关闭后再打开完整设置，避免两个sheet在同一刻切换。
    @State private var opensClassicAfterSettings = false
    @State private var showRoutines = false
    /// The routine an idea just became, while its editor is up (the Ideas room has no sheet of its own).
    @State private var editingRoutine: NanoMuseRoutine?
    @State private var showSystemFiles = false
    @State private var showSharedFolders = false
    @State private var showChatFiles = false
    @State private var showLegacyCoach = false
    @State private var didCheckFocusRestoration = false
    @State private var agentName = NanoMuseHomeView.currentAgentName()
    /// Reduce Motion on: the bottom bar fades out for the keyboard instead of sliding down.
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// Regular on an iPad: the five glyphs stand in a rail down the leading edge, not the pill.
    @Environment(\.horizontalSizeClass) private var sizeClass

    /// The agent's name from SOUL.md, "nanoMuse" until it has one.
    static func currentAgentName() -> String {
        let n = SoulStore.cachedMetadata.name
        return n.isEmpty ? NivoProduct.assistantName : n
    }

    /// Hidden while the keyboard is up (Android's IME) and while the chat's voice panel is
    /// open: the panel's own row — keyboard button, read-aloud, send — would otherwise sit
    /// under the bar with no way back to typing.
    private var bottomBarHidden: Bool {
        usesRail || tab.isSecondary || keyboard.visible || (tab == .chat && voiceMode.isVoiceActive)
            || (tab != .chat && roomHidesBar)
    }

    /// A room showing a page below its first screen (Focus records, a Coach page), as Android
    /// hides the bar for FocusUi.view and CoachUi.view.
    @State private var roomHidesBar = false

    /// A regular width (an iPad, docs/design.md) keeps the bar's glyphs in a rail on the leading
    /// edge, beside every page, secondary ones and the keyboard included.
    private var usesRail: Bool { sizeClass == .regular }

    /// A glyph of the bar or the rail tapped: another tab opens; the tab that shows goes back to
    /// its start (Android: reselect).
    private func pick(_ picked: NanoMuseTab) {
        guard picked == tab else { tab = picked; return }
        if picked == .chat { chatPath.removeAll() }
        NotificationCenter.default.post(name: .nanoMuseReselectTab, object: picked.rawValue)
    }

    /// Show a page. A secondary page remembers the bar tab under it, so back returns there.
    private func openPage(_ page: NanoMuseTab) {
        if page.isSecondary && !tab.isSecondary { returnTab = tab }
        tab = page
    }

    /// Back from a secondary page: the tab it was opened over.
    private func leavePage() {
        tab = returnTab
    }

    var body: some View {
        // The chat never gets the bottom bar as a `safeAreaInset`. 0.1.36 to 0.1.39 had it as
        // one, and an inset on the NavigationStack's ancestor reaches the chat inside it through
        // UIKit's safe area. What the device showed (iPad, 0.1.39; the maintainer's iPhone,
        // 0.1.36 to 0.1.38): the chat respected the bar's 56 pt at launch, and once the bar had
        // left for the keyboard and come back it no longer did: the chat ran under the bar and
        // its composer, bottom-aligned, sat behind it ("the input field shows until I dismiss
        // the keyboard, then never again"; the sliver of a composer's top edge above the bar in
        // the 0.1.36 screenshot). 0.1.40 made the bar a VStack row under the rooms, plain layout:
        // the chat is as tall as what is left over the bar, and over the keyboard, whether the
        // bar is there or not. The floating pill kept that for the chat as bottom padding of
        // the bar's height up to 1.0.3, which left a plain canvas behind the glass. Now the chat
        // gets the bar's height as an environment value instead (`nmBottomOverlay`): the chat
        // keeps its full height, its composer column stands above the bar and its rows scroll
        // under the column and the bar (NanoMuseComposerHost), so the pill blurs the transcript
        // the way it blurs the rooms. The rooms are plain SwiftUI scroll views with no
        // NavigationStack, so they take the bar's height as a safe-area inset: their content
        // scrolls under the pill too. The pill itself lies over both, aligned to the bottom,
        // inside the safe area.
        HStack(spacing: 0) {
        if usesRail {
            NanoMuseSideRail(selected: $tab, focus: life.activeFocus) { pick($0) }
                .zIndex(1)
        }
        ZStack(alignment: .bottom) {
            ZStack {
                chatLayer
                    .environment(\.nmBottomOverlay, bottomBarHidden ? 0 : NanoMuseBottomBar.height)
                    .environment(\.nmRunLayerVisible, tab == .chat && !drawerOpen && !showClassic && !showNanoMuseSettings)
                    .onPreferenceChange(NanoMuseThinkingAvailabilityKey.self) { thinkingAvailability = $0 }
                    // The main chat before its first message: a greeting and places to start,
                    // under the header and clear of the composer (Android: ChatEmptyState).
                    .overlay(alignment: .top) {
                        if chatPath.isEmpty && !keyboard.visible {
                            NanoMuseChatEmptyHost(liveId: main.liveId)
                                .padding(.top, chatHeaderHeight + 8)
                        }
                    }
                    .background(ChatColors.background.ignoresSafeArea())
                    .opacity(tab == .chat ? 1 : 0)
                    .allowsHitTesting(tab == .chat)
                    .accessibilityHidden(tab != .chat)
                if tab != .chat {
                    roomLayer
                        .safeAreaInset(edge: .bottom, spacing: 0) {
                            Color.clear
                                .frame(height: bottomBarHidden ? 0 : NanoMuseBottomBar.height)
                                .allowsHitTesting(false)
                        }
                        // A secondary page has no system bar to swipe back on: a swipe in from the
                        // leading edge goes back, as a pushed page's would.
                        .background(NanoMuseEdgeSwipe(enabled: tab.isSecondary && !drawerOpen) { leavePage() })
                        .transition(.opacity)
                }
            }
            .animation(.easeInOut(duration: 0.15), value: tab)
            .onPreferenceChange(NanoMuseHidesBarKey.self) { roomHidesBar = $0 }
            if !bottomBarHidden {
                NanoMuseBottomBar(selected: $tab, focus: life.activeFocus) { pick($0) }
                    .transition(reduceMotion ? .opacity : .move(edge: .bottom).combined(with: .opacity))
            }
        }
        } // HStack: rail and page
        .animation(.easeOut(duration: 0.2), value: bottomBarHidden)
        .overlay {
            NanoMuseDrawer(
                isOpen: $drawerOpen,
                agentName: agentName,
                currentId: chatPath.last ?? main.chatId,
                mainId: main.chatId,
                onOpenMain: {
                    chatPath.removeAll()
                    tab = .chat
                },
                onOpenSession: { id in openSideChat(id) },
                onNewChat: { openSideChat(NanoMuseMainChat.draftPrefix + UUID().uuidString) },
                onPinMain: { id in
                    chatPath.removeAll()
                    main.pin(id)
                    tab = .chat
                },
                currentTab: tab,
                onGoals: { openPage(.goals) },
                onLibrary: { openPage(.library) },
                onIdeas: { openPage(.ideas) },
                onSystemFiles: { showSystemFiles = true },
                onAllChats: { showClassic = true },
                onSettings: { showNanoMuseSettings = true }
            )
        }
        .nanoMuseStudioPresenter(enabled: !showClassic)
        .nanoMuseAgentPagePresenter(
            enabled: !showClassic,
            onOpenSession: { id in openSideChat(id) },
            onPrefillChat: { text in prefillMainChat(text) },
            onOpenRoutines: { showRoutines = true }
        )
        .sheet(isPresented: $showClassic) {
            NanoMuseClassicCover(wantsSettings: classicWantsSettings)
                .onDisappear { classicWantsSettings = false }
        }
        .sheet(isPresented: $showRoutines) {
            NanoMusePageSheet(title: AppLocalized("All routines")) { NanoMuseRoutinesView() }
        }
        .sheet(item: $editingRoutine) { routine in
            NanoMuseRoutineEditor(routine: routine)
        }
        .sheet(isPresented: $showSystemFiles) {
            NanoMusePageSheet(title: AppLocalized("System files")) { NanoMuseSystemFilesView() }
        }
        .sheet(isPresented: $showSharedFolders) {
            NanoMusePageSheet(title: AppLocalized("Shared Folders")) { SharedFoldersSettingsView() }
        }
        .sheet(isPresented: $showChatFiles) {
            NanoMusePageSheet(title: AppLocalized("Chat files")) {
                let base = RootfsManager.shared.dataPath
                FileBrowserView(rootPath: base, initialPath: base.appendingPathComponent("var/minis"), rootLabel: "/")
            }
        }
        .sheet(isPresented: $showLegacyCoach) {
            NanoMusePageSheet(title: AppLocalized("Legacy training")) {
                NivoCoachLegacyArchive()
            }
        }
        .sheet(isPresented: $showNanoMuseSettings, onDismiss: {
            guard opensClassicAfterSettings else { return }
            opensClassicAfterSettings = false
            classicWantsSettings = true
            showClassic = true
        }) {
            NavigationStack {
                NanoMuseSettingsHomeView(onAllSettings: {
                    opensClassicAfterSettings = true
                    showNanoMuseSettings = false
                }, showsCloseButton: true)
            }
        }
        .onAppear {
            if main.chatId == nil { main.resolve() }
            // 语言切换重建根视图后重新呈现设置，由设置页消费目的地。
            if UserDefaults.standard.string(forKey: "pendingSettingsReopen") != nil { showNanoMuseSettings = true }
            restoreFocusRoom()
            // A notification tap that launched the app cold: the conversation it named.
            if let id = NotificationNavigationStore.shared.takePending() { openSideChat(id) }
            openLifeRoom()
        }
        .nmOnChange(of: lifeNavigation.pendingRoom) { _ in openLifeRoom() }
        .nmOnChange(of: life.accessScope) { scope in
            if scope == nil { didCheckFocusRestoration = false }
            else { restoreFocusRoom() }
        }
        .nmOnChange(of: tab) { _ in didCheckFocusRestoration = true }
        .onReceive(NotificationCenter.default.publisher(for: .soulMdChanged)) { _ in
            agentName = Self.currentAgentName()
        }
        .onReceive(NotificationCenter.default.publisher(for: .nanoMuseHomeAction)) { note in
            // The Muse header's ••• menu on the rooms, and the rooms' own shortcuts.
            switch note.object as? String {
            case "settings": showNanoMuseSettings = true
            case "routines": showRoutines = true
            case "systemFiles": showSystemFiles = true
            case "sharedFolders": showSharedFolders = true
            case "chatFiles": showChatFiles = true
            default: break
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: .nanoMuseMainChatAdopt)) { note in
            // C7: the account's main chat arrived while ours was still an empty draft.
            guard let id = note.object as? String else { return }
            main.adoptIfDraft(id)
        }
        .onReceive(NotificationCenter.default.publisher(for: .nanoMuseOpenChat)) { note in
            guard let id = note.object as? String else { return }
            openSideChat(id)
        }
        .onReceive(NotificationCenter.default.publisher(for: .nanoMuseOpenRoom)) { note in
            // A fence card's "See in Goals" / "Open the feed".
            switch note.object as? String {
            case "goals": openPage(.goals)
            case "feed": openPage(.feed)
            case "ideas": openPage(.ideas)
            case "todo": openPage(.todo)
            case "focus": openPage(.focus)
            case "library": openPage(.library)
            case "mosaic": openPage(.mosaic)
            default: break
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: .nanoMuseOpenRoutines)) { _ in
            openPage(.goals)
        }
        .onReceive(NotificationCenter.default.publisher(for: .openSessionFromIntent)) { note in
            // A notification tap ("Check-in: … — open to run it") or a Shortcut: show that conversation.
            guard let id = note.userInfo?["sessionId"] as? String, !id.isEmpty else { return }
            openSideChat(id)
        }
        .onReceive(NotificationCenter.default.publisher(for: .newChatRequested)) { _ in
            // *New Chat* in the ••• menu, ⌘N, the *Context Full* alert and the relay's refusal
            // cards all post this; upstream's ContentView answers it, and in this layout that view
            // is only on screen under the classic cover, so the tap did nothing (#392). A fresh
            // draft side chat here, as the drawer's new chat button opens one; with the classic
            // cover up, ContentView handles it inside the sheet.
            guard !showClassic else { return }
            openSideChat(NanoMuseMainChat.draftPrefix + UUID().uuidString)
        }
        .onReceive(NanoMuseVoicePrompt.shared.$pending) { request in
            // The Action Button's voice prompt with no chat named (#296): the main chat, on
            // screen, is the one to listen. Aimed at it by id, so a side chat pushed over it
            // does not take the press; the id follows once the main chat has resolved.
            guard let request, request.session == nil else { return }
            drawerOpen = false
            tab = .chat
            chatPath.removeAll()
            if let id = main.chatId { NanoMuseVoicePrompt.shared.aim(at: id) }
        }
        .onReceive(main.$chatId) { id in
            if let id, NanoMuseVoicePrompt.shared.pending?.session == nil { NanoMuseVoicePrompt.shared.aim(at: id) }
        }
    }

    /// Words in the main chat's composer ("Change your avatar to "), with the chat on screen.
    private func prefillMainChat(_ text: String) {
        chatPath.removeAll()
        tab = .chat
        NotificationCenter.default.post(name: .nanoMuseComposerPrefill, object: main.chatId, userInfo: ["text": text])
    }

    /// A message sent in the main chat on the person's behalf (a goal's opener, as Android's sendToMainChat).
    private func sendToMainChat(_ text: String) {
        chatPath.removeAll()
        tab = .chat
        if let id = main.chatId, !main.isDraft, let vm = ViewModelCache.shared.get(for: id) {
            vm.nmSendNow(text)
        } else {
            NotificationCenter.default.post(name: .nanoMuseComposerPrefill, object: main.chatId, userInfo: ["text": text, "send": true])
        }
    }

    private func openSideChat(_ id: String) {
        didCheckFocusRestoration = true
        drawerOpen = false
        tab = .chat
        if id == main.chatId {
            chatPath.removeAll()
            return
        }
        chatPath = [id]
    }

    // MARK: Chat layer

    private var chatLayer: some View {
        NavigationStack(path: $chatPath) {
            Group {
                if let id = main.chatId {
                    AIChatView(sessionId: main.isDraft ? nil : id, draftId: main.isDraft ? id : nil)
                        .id(id)
                } else {
                    ProgressView()
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            }
            // Android: the header floats over the transcript, which scrolls under it. The header
            // is a safe-area inset with its measured height handed to the chat as `nmTopOverlay`:
            // the chat lets its message list extend under the header and gives the list that
            // much top content inset (AIChatView.messagesArea), so the rows pass under the face
            // the way they pass under the composer and the bottom bar. Behind the header a scrim
            // of the canvas colour fading to clear, not a blur and not a bar, and there is no
            // divider line (NanoMuseHeaderScrim). Up to 1.0.4 the inset alone shortened the
            // list, a UIKit view, and the rows stopped at a hard edge under the face.
            .environment(\.nmTopOverlay, chatHeaderHeight)
            .safeAreaInset(edge: .top, spacing: 0) {
                VStack(spacing: 0) {
                    // MuseHeader over the main chat — the face, the name pill, the drawer and ••• discs.
                    NanoMuseChatHeaderHost(
                        liveId: main.liveId,
                        name: agentName,
                        onFace: { NotificationCenter.default.post(name: .nanoMuseOpenAgentPage, object: main.liveId ?? main.chatId) },
                        leading: { drawerDisc },
                        trailing: { chatMenu }
                    )
                    .environment(\.nmHeaderCollapsible, true)
                    // 每日点子只在点子页显示；放在主聊天页头下方会压住消息列表。
                }
                .onGeometryChange(for: CGFloat.self) { proxy in
                    proxy.size.height
                } action: { height in
                    if abs(height - chatHeaderHeight) > 0.5 { chatHeaderHeight = height }
                }
                .background {
                    NanoMuseChatScrimHost(liveId: main.liveId)
                        .ignoresSafeArea(edges: .top)
                }
            }
            .background(ChatColors.background.ignoresSafeArea())
            // Android: a swipe in from the leading edge opens the drawer on the Chat tab; here too,
            // on the main chat (a pushed side chat keeps the system's back swipe).
            .background(NanoMuseEdgeSwipe(enabled: tab == .chat && chatPath.isEmpty && !drawerOpen) { drawerOpen = true })
            .nmRenameAlert(rename)
            // The system bar stays out of the main chat; side chats pushed from here keep theirs.
            .toolbar(.hidden, for: .navigationBar)
            .navigationDestination(for: String.self) { id in
                let draft = id.hasPrefix(NanoMuseMainChat.draftPrefix)
                AIChatView(sessionId: draft ? nil : id, draftId: draft ? id : nil)
                    .id(id)
                    // The side chat keeps the system bar, with the main chat's scrim behind it,
                    // and no Muse header over its list.
                    .environment(\.nmSystemBarScrim, true)
                    .environment(\.nmTopOverlay, 0)
            }
        }
    }

    /// The round hamburger: the drawer with the side chats.
    private var drawerDisc: some View {
        NanoMuseRoundButton(symbol: "line.3.horizontal", label: AppLocalized("Chats and settings")) {
            drawerOpen = true
        }
    }

    /// Android: the Chat room's ••• menu, in the Android build's order: this chat's own entries
    /// only; Settings and System files are in the drawer, routines in the Goals room.
    private var chatMenu: some View {
        let vm = (main.liveId ?? main.chatId).flatMap { ViewModelCache.shared.get(for: $0) }
        // Four groups (report 7.1): this conversation, what the agent can use, model and
        // thinking, voice. The Library sits beside this chat's files.
        return Menu {
            Section {
                Button { chatAction(.newChat) } label: { Label(AppLocalized("New Chat"), systemImage: "square.and.pencil") }
                // Android: rename from the room's menu; a chat that has not been sent yet has no row to name.
                if let id = main.chatId, !main.isDraft {
                    Button { rename.open(id) } label: { Label(AppLocalized("Rename chat"), systemImage: "pencil") }
                }
                Button { chatAction(.anchors) } label: { Label(AppLocalized("Conversation anchors"), systemImage: "bookmark") }
                Button { chatAction(.files) } label: { Label(AppLocalized("Browse Chat Files"), systemImage: "doc.text") }
                Button { openPage(.library) } label: { Label(NanoMuseTab.library.title, systemImage: NanoMuseTab.library.symbol) }
                Button { chatAction(.tokenUsage) } label: { Label(AppLocalized("Token Usage"), systemImage: "chart.bar") }
                Button(role: .destructive) { chatAction(.clearChat) } label: { Label(AppLocalized("Clear Chat"), systemImage: "trash") }
            }
            Section {
                Button { chatAction(.skills) } label: { Label(AppLocalized("Skills in Session"), systemImage: "puzzlepiece.extension") }
                Button { chatAction(.mcps) } label: { Label(AppLocalized("MCPs in Session"), systemImage: "wrench.and.screwdriver") }
                if vm?.memoryEnabled ?? true {
                    Button { chatAction(.memories) } label: { Label(AppLocalized("Memories in Session"), systemImage: "brain.head.profile") }
                }
                Button { chatAction(.terminal) } label: { Label(AppLocalized("Open Terminal"), systemImage: "terminal") }
                Button { chatAction(.browser) } label: { Label(AppLocalized("Open Browser"), systemImage: "safari") }
            }
            Section {
                if !NanoMuseAppearance.shared.headerModel {
                    Button { chatAction(.model) } label: { Label(AppLocalized("Model"), systemImage: "cpu") }
                }
                // 聊天视图直接上报能力，未发送的草稿也能选择思考强度。
                if let key = main.liveId ?? main.chatId, thinkingAvailability[key] == true {
                    Button { chatAction(.thinking) } label: { Label(AppLocalized("Thinking Intensity"), systemImage: "brain") }
                }
            }
            Section {
                Button { chatAction(.voiceCall) } label: { Label(AppLocalized("Voice call"), systemImage: "phone") }
                // Read replies aloud: one switch for every chat, as the side chat's menu has it.
                Toggle(isOn: Binding(get: { voiceOutput.isEnabled }, set: { on in
                    voiceOutput.isEnabled = on
                    if on { vm?.speechPlayerExpanded = true }
                })) {
                    Label(AppLocalized("Speak Responses"), systemImage: "speaker.wave.2")
                }
            }
        } label: {
            NanoMuseRoundDisc(symbol: "ellipsis")
        }
        .accessibilityLabel(Text(AppLocalized("More")))
    }

    /// One of this chat's own menu entries: AIChatView acts on it (see its `// nanoMuse:` hook).
    private func chatAction(_ action: NanoMuseChatAction) {
        guard let id = main.chatId else { return }
        NanoMuseChatAction.post(action, session: main.liveId ?? id)
    }

    // MARK: Rooms

    /// 通知和深链共用一次性导航状态，冷启动先排队再打开。
    private func openLifeRoom() {
        guard let room = lifeNavigation.takePending() else { return }
        didCheckFocusRestoration = true
        if room == "routines" { drawerOpen = false; showRoutines = true; return }
        guard let selected = NanoMuseTab(rawValue: room == "coach" ? "feed" : room) else { return }
        drawerOpen = false
        openPage(selected)
    }

    /// 只有上次留在全屏计时的会话才在冷启动恢复，不打断主动返回聊天的用户。
    private func restoreFocusRoom() {
        guard !didCheckFocusRestoration, let scope = life.accessScope else { return }
        didCheckFocusRestoration = true
        guard lifeNavigation.pendingRoom == nil else { return }
        if NivoFocusPreferences.restorableSession(owner: scope.ownerKey, sessions: life.focusSessions) != nil { tab = .focus }
    }

    @ViewBuilder
    private var roomLayer: some View {
        switch tab {
        case .chat:
            EmptyView()
        case .mosaic:
            NivoMosaicRoom(chrome: chrome)
        case .feed:
            NivoCoachV2Room(
                chrome: chrome,
                onOpenSession: { id in openSideChat(id) },
                onOpenLegacy: { showLegacyCoach = true },
                onCreateCourse: { prefillMainChat(AppLocalized("Help me choose an ability to develop and propose a course. Ask about my goals first, and wait for my confirmation before creating it.")) },
                onManageDraft: { identifier in
                    prefillMainChat(String(format: AppLocalized("Review course draft %@ with me. Explain its goals, methods and sources, and wait for my confirmation before activating it."), identifier))
                },
                onReviewCourse: { identifier in
                    prefillMainChat(String(format: AppLocalized("Read course %@ and preserve its source and order. Review simulation and real-action requirements for each unit. Prepare a reviewable draft, show changes, and wait for my explicit confirmation before activating it with the existing course ID. Do not edit files directly."), identifier))
                }
            )
        case .ideas:
            NanoMuseIdeasRoom(
                chrome: chrome,
                onSend: { prompt in startChat(with: prompt) },
                onCreateRoutine: { idea in createRoutine(from: idea) },
                onStartGoal: { category, seed in startGoal(category, seed: seed) }
            )
        case .todo:
            NivoTodoRoom(chrome: chrome)
        case .focus:
            NivoFocusRoom(chrome: chrome)
        case .goals:
            NanoMuseGoalsRoom(
                chrome: chrome,
                onStartGoal: { category in startGoal(category) },
                onOpenSession: { id in openSideChat(id) }
            )
        case .library:
            NanoMuseLibraryRoom(chrome: chrome, sessionId: main.isDraft ? nil : main.chatId)
        }
    }

    /// What the rooms need for their Muse header.
    private var chrome: NanoMuseRoomChrome {
        NanoMuseRoomChrome(liveId: main.liveId, name: agentName, hasMainSession: !main.isDraft && main.chatId != nil, onMenu: { drawerOpen = true },
                           onBack: tab.isSecondary ? { leavePage() } : nil, title: tab.title)
    }

    /// "Create a goal › Health": the opener goes to the main chat; the model takes it from there (GoalFlow).
    private func startGoal(_ category: NanoMuseGoalCategory, seed: String? = nil) {
        guard let id = main.chatId else { return }
        let opener = NanoMuseGoalFlow.startCreation(session: id, category: category)
        let trimmed = (seed ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        sendToMainChat(trimmed.isEmpty ? opener : opener + " " + trimmed)
    }

    /// A routine from an idea: created at the idea's time (9:00 when it has none), then the editor,
    /// as a sheet of this view. Up to 1.0.4 the Goals room was asked to open it, and that room is
    /// not on screen while the Ideas room is, so the routine was made and nothing opened.
    private func createRoutine(from idea: NanoMuseIdea) {
        let at = NanoMuseDay.parseClock(idea.time) ?? (hour: 9, minute: 0)
        let routine = NanoMuseRoutine(
            label: String(idea.title.prefix(40)),
            prompt: idea.promptText,
            hour: at.hour,
            minute: at.minute,
            repeatMode: .daily
        )
        editingRoutine = routine
    }

    /// "Discuss" on a Coach card: a side chat that opens on the weekly report; on a training card, with the answer and its review.
    private func discussPost(_ post: NanoMusePost) {
        startSideChat(title: post.title, opener: NanoMuseFeedFlow.discussOpener(post))
    }

    /// A side chat that opens with this first message (a card talked through, an ability's course built).
    private func startSideChat(title: String, opener: String) {
        Task { @MainActor in
            let vm = ViewModelCache.shared.createDraft()
            let id = await vm.ensureSessionReturningId()
            await ChatStore.shared.updateSessionTitle(id, title: String(title.prefix(40)))
            ViewModelCache.shared.cacheDraft(vm, sessionId: id)
            openSideChat(id)
            vm.nmSendNow(opener)
        }
    }

    /// A new side chat with the text already in the composer.
    private func startChat(with prompt: String) {
        let draftId = NanoMuseMainChat.draftPrefix + UUID().uuidString
        ViewModelCache.pendingTransfer = ViewModelCache.PendingTransfer(targetId: draftId, inputText: prompt, attachments: [])
        openSideChat(draftId)
    }
}

extension Notification.Name {
    /// `object` is a session id (or a `__new__…` draft id): the shell shows it.
    static let nanoMuseOpenChat = Notification.Name("nanoMuse.openChat")
}

/// The upstream layout, presented from the drawer as a sheet (swipe down
/// to come back). Opening Settings goes through the deep-link coordinator
/// once the view is on screen.
private struct NanoMuseClassicCover: View {
    var wantsSettings: Bool

    var body: some View {
        ContentView()
            .nanoMuseStudioPresenter(enabled: true)
            .onAppear {
                guard wantsSettings else { return }
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) {
                    DeepLinkCoordinator.shared.pendingSettingsTarget = .home
                }
            }
    }
}

// MARK: - The column on a wide window

/// The chat on a regular width (an iPad, a wide Split View pane): the message list, the
/// composer pill and the bottom bar share one centred column, so the conversation reads as one
/// column and not as three widths. Up to 1.0.3 the list was capped at 900 pt, the composer with
/// it and the bar at 420 pt: on an iPad in portrait the composer ran across the window, the bar
/// sat 420 pt wide under it and the agent's replies stayed in a 340 pt pill at the left edge.
/// The column is 760 pt, the width the web console gives its chat (`max-w-[760px]` in
/// `web/src/App.tsx`); the rows keep their 16 pt padding inside it and the two pills are as wide
/// as the rows' content, so their edges line up with the bubbles'. A compact width (every
/// iPhone, a narrow pane) is unchanged: the rows and the composer take the window and the bar
/// keeps its 420 pt cap, which no phone reaches.
enum NanoMuseColumn {
    /// The column's outer width, the rows' 16 pt padding included.
    static let width: CGFloat = 760
    /// The rows' horizontal padding, the composer's margins and the bar's inset: one number.
    static let margin: CGFloat = 16
    /// The composer pill and the bottom bar on a regular width: the column less its margins.
    static var pillWidth: CGFloat { width - margin * 2 }
    /// The agent's reply pill on a regular width, the web console's `wide:max-w-[600px]`; on a
    /// compact one it stays 340 pt, as Android's NmAssistantBubble.
    static let agentPillWidth: CGFloat = 600

    /// The width of a pill for a size class: the column's on a regular width, `fallback` on a
    /// compact one (the bar's 420 pt cap; nothing for the composer, which takes the window).
    static func pillWidth(for sizeClass: UserInterfaceSizeClass?, otherwise fallback: CGFloat?) -> CGFloat? {
        sizeClass == .regular ? pillWidth : fallback
    }

    /// The agent's reply pill for a size class.
    static func agentPillWidth(for sizeClass: UserInterfaceSizeClass?) -> CGFloat {
        sizeClass == .regular ? agentPillWidth : 340
    }
}

// MARK: - Bottom bar

/// Android's MuseBottomBar: a floating frosted-glass pill a little above the bottom edge, five
/// glyphs and no labels. The pill is `.ultraThinMaterial` under the shell's surface tone at 55
/// percent, with a 1 pt hairline; the current tab shows its filled glyph on a soft indicator
/// capsule that springs across to the tab tapped next, the others stay outlined and muted. The
/// pill is as wide as the composer above it (the same 16 pt margins): capped at 420 pt on a
/// compact width, the column's width on a regular one (NanoMuseColumn). A long press shows the
/// glyph's name over it (and the large content viewer at the accessibility text sizes); a running
/// focus session draws its progress as a ring round the Focus glyph.
struct NanoMuseBottomBar: View {
    @Binding var selected: NanoMuseTab
    /// The running or paused focus session, for the ring round the Focus glyph.
    var focus: NivoFocusSession? = nil
    var onPick: (NanoMuseTab) -> Void
    @Namespace private var indicator
    /// The glyph whose name shows after a long press.
    @State private var hint: NanoMuseTab?
    /// Reduce Motion on: the indicator moves to the tapped tab without the spring.
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// Regular on an iPad: the pill takes the column's width, the composer's.
    @Environment(\.horizontalSizeClass) private var sizeClass

    /// The indicator capsule behind the selected glyph, centred in its slot; the five slots share
    /// the pill's width equally.
    static let tabSize = CGSize(width: 60, height: 46)
    /// The pill's padding above and below the slots.
    static let pillPadding: CGFloat = 6
    /// Between the pill and the bottom safe area.
    static let bottomGap: CGFloat = 12
    /// The pill's distance from the screen's sides: the composer's margins in the shell
    /// (AIChatView, `nmPill`), so the two capsules stack with one edge.
    static let inset: CGFloat = 16
    /// The pill's cap on a compact width (an iPhone's composer never reaches it); a regular width
    /// takes `NanoMuseColumn.pillWidth` instead, so the pill is as wide as the composer there too.
    static let maxWidth: CGFloat = 420
    /// How much of the screen the bar takes above the safe area: the rooms' bottom safe-area
    /// inset and the chat's `nmBottomOverlay`, so their content scrolls under the pill and stops
    /// above it at rest; the glass blurs whatever passes behind.
    static var height: CGFloat { tabSize.height + pillPadding * 2 + bottomGap }

    var body: some View {
        HStack(spacing: 2) {
            ForEach(NanoMuseTab.bar) { tab in
                let isSelected = selected == tab
                Button {
                    if !isSelected { UISelectionFeedbackGenerator().selectionChanged() }
                    onPick(tab)
                } label: {
                    NanoMuseTabGlyph(tab: tab, isSelected: isSelected, focus: focus, indicator: indicator)
                        // The slot: an equal share of the pill, all of it tappable.
                        .frame(maxWidth: .infinity)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .simultaneousGesture(LongPressGesture(minimumDuration: 0.45).onEnded { _ in showHint(tab) })
                .overlay(alignment: .top) {
                    if hint == tab {
                        Text(tab.title)
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(NanoMuseTones.onInk)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 6)
                            .background(NanoMuseTones.ink, in: Capsule())
                            .fixedSize()
                            .offset(y: -40)
                            .transition(.opacity)
                            .accessibilityHidden(true)
                    }
                }
                .accessibilityLabel(Text(tab.title))
                .accessibilityAddTraits(isSelected ? .isSelected : [])
                .accessibilityShowsLargeContentViewer { Label(tab.title, systemImage: tab.symbol) }
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, Self.pillPadding)
        .background {
            Capsule().fill(.ultraThinMaterial)
            Capsule().fill(NanoMuseTones.surface.opacity(0.55))
        }
        .overlay(Capsule().strokeBorder(NanoMuseTones.hairline, lineWidth: 1))
        .animation(reduceMotion ? nil : Animation.spring(response: 0.35, dampingFraction: 0.8), value: selected)
        .frame(maxWidth: NanoMuseColumn.pillWidth(for: sizeClass, otherwise: Self.maxWidth))
        .frame(maxWidth: .infinity)
        .padding(.horizontal, Self.inset)
        .padding(.bottom, Self.bottomGap)
    }

    /// The name over a long-pressed glyph, for a moment; a light tap of the haptics with it.
    private func showHint(_ tab: NanoMuseTab) {
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        withAnimation(.easeOut(duration: 0.15)) { hint = tab }
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.4) {
            if hint == tab { withAnimation(.easeIn(duration: 0.2)) { hint = nil } }
        }
    }
}

/// One glyph of the bar or the rail: the filled glyph on the indicator capsule when it is the
/// current tab, the outlined one otherwise, and the focus ring round the Focus glyph.
private struct NanoMuseTabGlyph: View {
    var tab: NanoMuseTab
    var isSelected: Bool
    var focus: NivoFocusSession?
    var indicator: Namespace.ID

    var body: some View {
        Group {
            if tab == .library {
                NanoMuseCategoryShape(filled: isSelected)
                    .fill(style: FillStyle(eoFill: true))
                    .frame(width: 24, height: 24)
            } else {
                Image(systemName: isSelected ? tab.selectedSymbol : tab.symbol)
                    .font(.system(size: 22, weight: isSelected ? .semibold : .regular))
            }
        }
        .overlay { if tab == .focus { NanoMuseFocusRing(session: focus) } }
        .foregroundStyle(isSelected ? NanoMuseTones.tabIndicatorGlyph : Color.secondary)
        // The capsule keeps its 60 by 46 (narrower only when the slot is).
        .frame(maxWidth: NanoMuseBottomBar.tabSize.width)
        .frame(height: NanoMuseBottomBar.tabSize.height)
        .background {
            if isSelected {
                Capsule()
                    .fill(NanoMuseTones.tabIndicator)
                    .matchedGeometryEffect(id: "indicator", in: indicator)
            }
        }
    }
}

/// Set by a room on a page below its first screen: the shell hides the bar there.
struct NanoMuseHidesBarKey: PreferenceKey {
    static let defaultValue = false

    static func reduce(value: inout Bool, nextValue: () -> Bool) {
        value = value || nextValue()
    }
}

/// The bar on a regular width (an iPad, docs/design.md): the same five glyphs down the leading
/// edge on the page's canvas, a hairline between the rail and the page. A long press shows the
/// glyph's name beside it. Android: MuseNavRail.
struct NanoMuseSideRail: View {
    @Binding var selected: NanoMuseTab
    var focus: NivoFocusSession? = nil
    var onPick: (NanoMuseTab) -> Void
    @Namespace private var indicator
    /// The glyph whose name shows after a long press.
    @State private var hint: NanoMuseTab?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    static let width: CGFloat = 80

    var body: some View {
        VStack(spacing: 10) {
            ForEach(NanoMuseTab.bar) { tab in
                let isSelected = selected == tab
                Button {
                    if !isSelected { UISelectionFeedbackGenerator().selectionChanged() }
                    onPick(tab)
                } label: {
                    NanoMuseTabGlyph(tab: tab, isSelected: isSelected, focus: focus, indicator: indicator)
                        .frame(width: Self.width)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .simultaneousGesture(LongPressGesture(minimumDuration: 0.45).onEnded { _ in showHint(tab) })
                .overlay(alignment: .leading) {
                    if hint == tab {
                        Text(tab.title)
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(NanoMuseTones.onInk)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 6)
                            .background(NanoMuseTones.ink, in: Capsule())
                            .fixedSize()
                            .offset(x: Self.width - 4)
                            .transition(.opacity)
                            .accessibilityHidden(true)
                    }
                }
                .accessibilityLabel(Text(tab.title))
                .accessibilityAddTraits(isSelected ? .isSelected : [])
                .accessibilityShowsLargeContentViewer { Label(tab.title, systemImage: tab.symbol) }
            }
        }
        .frame(maxHeight: .infinity)
        .frame(width: Self.width)
        .background(alignment: .trailing) {
            NanoMuseTones.hairline.frame(width: 1).ignoresSafeArea()
        }
        .background(ChatColors.background.ignoresSafeArea())
        .animation(reduceMotion ? nil : Animation.spring(response: 0.35, dampingFraction: 0.8), value: selected)
    }

    /// The name beside a long-pressed glyph, for a moment; a light tap of the haptics with it.
    private func showHint(_ tab: NanoMuseTab) {
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        withAnimation(.easeOut(duration: 0.15)) { hint = tab }
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.4) {
            if hint == tab { withAnimation(.easeIn(duration: 0.2)) { hint = nil } }
        }
    }
}

/// Material's `Category` icon (top triangle, bottom-left square, bottom-right circle on a 24x24
/// grid), matching Android's Library tab icon (`Icons.Outlined.Category` / `Icons.Filled.Category`).
private struct NanoMuseCategoryShape: Shape {
    let filled: Bool

    func path(in rect: CGRect) -> Path {
        let s = min(rect.width, rect.height) / 24.0
        let ox = rect.minX + (rect.width - 24.0 * s) / 2.0
        let oy = rect.minY + (rect.height - 24.0 * s) / 2.0
        func pt(_ x: CGFloat, _ y: CGFloat) -> CGPoint {
            CGPoint(x: ox + x * s, y: oy + y * s)
        }
        func box(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat) -> CGRect {
            CGRect(x: ox + x * s, y: oy + y * s, width: w * s, height: h * s)
        }

        var p = Path()
        p.move(to: pt(12, 2))
        p.addLine(to: pt(6.5, 11))
        p.addLine(to: pt(17.5, 11))
        p.closeSubpath()
        if !filled {
            p.move(to: pt(12, 5.84))
            p.addLine(to: pt(13.93, 9))
            p.addLine(to: pt(10.07, 9))
            p.closeSubpath()
        }

        p.addEllipse(in: box(13, 13, 9, 9))
        if !filled {
            p.addEllipse(in: box(15, 15, 5, 5))
        }

        p.addRect(box(3, 13.5, 8, 8))
        if !filled {
            p.addRect(box(5, 15.5, 4, 4))
        }
        return p
    }
}

// MARK: - Room header

extension Notification.Name {
    /// 本地页面操作包括"settings"、"routines"、"systemFiles"、"sharedFolders"和"chatFiles"。
    /// 主界面在当前标签上打开对应页面。
    static let nanoMuseHomeAction = Notification.Name("nanoMuse.homeAction")
}

/// What Feed / Ideas / Goals / Library need to draw the Muse header: the
/// main chat's live id (its mood and status stay on the face while the
/// person is elsewhere), the agent's name, and the drawer.
struct NanoMuseRoomChrome {
    var liveId: String?
    var name: String
    /// The main chat is a real session (its files can be browsed).
    var hasMainSession: Bool
    var onMenu: () -> Void
    /// Set on a secondary page (Goals, Library, Ideas): the header is a back arrow and the
    /// page's title instead of the face, and back returns to the tab under it.
    var onBack: (() -> Void)? = nil
    var title: String = ""

    /// Ask the home to open one of its pages ("settings", "systemFiles", …).
    func open(_ page: String) {
        NotificationCenter.default.post(name: .nanoMuseHomeAction, object: page)
    }
}

/// The big-face header on the four rooms: the drawer disc on the left, the
/// room's own trailing content on the right (Android: NanoMuseHome.TabHeader).
struct NanoMuseRoomHeader<Trailing: View>: View {
    var chrome: NanoMuseRoomChrome
    @ViewBuilder var trailing: () -> Trailing

    init(chrome: NanoMuseRoomChrome, @ViewBuilder trailing: @escaping () -> Trailing) {
        self.chrome = chrome
        self.trailing = trailing
    }

    var body: some View {
        if let onBack = chrome.onBack {
            NanoMuseSecondaryBar(title: chrome.title, onBack: onBack, trailing: trailing)
        } else {
            NanoMuseChatHeaderHost(
                liveId: chrome.liveId,
                name: chrome.name,
                onFace: { NotificationCenter.default.post(name: .nanoMuseOpenAgentPage, object: chrome.liveId) },
                leading: {
                    NanoMuseRoundButton(symbol: "line.3.horizontal", label: AppLocalized("Chats and settings"), action: chrome.onMenu)
                },
                trailing: trailing
            )
        }
    }
}

/// The ••• menu of a room: the room's own entries first, then System files and Settings, as Android.
struct NanoMuseRoomMenu<Items: View>: View {
    var chrome: NanoMuseRoomChrome
    @ViewBuilder var items: () -> Items

    init(chrome: NanoMuseRoomChrome, @ViewBuilder items: @escaping () -> Items) {
        self.chrome = chrome
        self.items = items
    }

    var body: some View {
        Menu {
            items()
            // A secondary page's menu holds the page's own entries only; System files and
            // Settings are in the drawer (report 7.6).
            if chrome.onBack == nil {
                Button { chrome.open("systemFiles") } label: { Label(AppLocalized("System files"), systemImage: "doc.text") }
                Button { chrome.open("settings") } label: { Label(AppLocalized("Settings"), systemImage: "gearshape") }
            }
        } label: {
            NanoMuseRoundDisc(symbol: "ellipsis")
        }
        .accessibilityLabel(Text(AppLocalized("More")))
    }
}

/// The big-face header bound to the main chat's view model once it exists
/// in the cache; until then (a draft that was never sent, the first frame
/// after launch) the face sits idle.
struct NanoMuseChatHeaderHost<Leading: View, Trailing: View>: View {
    /// The id the view model is cached under (nil for an unsent draft).
    var liveId: String?
    var name: String
    var onFace: () -> Void
    @ViewBuilder var leading: () -> Leading
    @ViewBuilder var trailing: () -> Trailing

    @State private var vm: AIChatViewModel?

    var body: some View {
        Group {
            if let vm {
                NanoMuseLiveHeader(vm: vm, name: name, onFace: onFace, leading: leading, trailing: trailing)
            } else {
                NanoMuseStillHeader(name: name, onFace: onFace, leading: leading, trailing: trailing)
            }
        }
        .task(id: liveId) { await bind() }
    }

    /// AIChatView puts the view model in the cache as it appears; look a few times, then give up quietly.
    private func bind() async {
        vm = nil
        vm = await NanoMuseChatLookup.viewModel(for: liveId)
    }
}

/// A page in a sheet: a navigation stack with a Done button.
struct NanoMusePageSheet<Content: View>: View {
    var title: String
    @ViewBuilder var content: () -> Content
    @Environment(\.dismiss) private var dismiss

    init(title: String, @ViewBuilder content: @escaping () -> Content) {
        self.title = title
        self.content = content
    }

    var body: some View {
        NavigationStack {
            content()
                .navigationTitle(title)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button(AppLocalized("Done")) { dismiss() }
                    }
                }
        }
    }
}

// MARK: - Drawer

/// The side drawer (Android: SideChatDrawer): the agent's name, New chat and search, the
/// secondary pages with a one-line summary each (Goals "3 in progress", Library "2 new",
/// Ideas), the main chat, the side chats under a header of new group · all chats · select
/// (NanoMuseDrawerSessions), and a bottom strip: settings · system files. Tasks and Focus are
/// in the bar and have no row here. As in the Android build, Devices and Coding agents have no
/// row here either.
struct NanoMuseDrawer: View {
    @Binding var isOpen: Bool
    var agentName: String
    var currentId: String?
    var mainId: String?
    var onOpenMain: () -> Void
    var onOpenSession: (String) -> Void
    var onNewChat: () -> Void
    var onPinMain: (String) -> Void
    /// The page on screen, so its row shows as the current one.
    var currentTab: NanoMuseTab
    var onGoals: () -> Void
    var onLibrary: () -> Void
    var onIdeas: () -> Void
    var onSystemFiles: () -> Void
    var onAllChats: () -> Void
    var onSettings: () -> Void

    @ObservedObject private var account = NanoMuseAccountData.shared
    @ObservedObject private var librarySummary = NanoMuseLibrarySummary.shared
    @State private var refreshID = UUID()
    @ObservedObject private var sync = NanoMuseSync.shared
    @ObservedObject private var goals = NanoMuseGoalStore.shared
    @State private var sessions: [ChatSession] = []
    private var libraryNew: Int { librarySummary.count }
    @FocusState private var searchFocused: Bool
    @State private var query = ""
    @State private var searching = false
    @State private var selecting = false
    @State private var creatingGroup = false
    /// Reduce Motion on: the panel fades in instead of sliding in from the edge.
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// The agent's name follows Dynamic Type, capped as the header's lines are (NanoMuseHeaderMetrics).
    @ScaledMetric(relativeTo: .title2) private var nameSize: CGFloat = 24

    /// The panel's width: most of the window, at most 320 pt. Measured from the window the
    /// drawer is in rather than the screen, so an iPad window narrower than the screen (Stage
    /// Manager, Split View) gets a drawer that fits it.
    private func width(in container: CGFloat) -> CGFloat { min(320, container * 0.82) }

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                if isOpen {
                    Color.black.opacity(0.35)
                        .ignoresSafeArea()
                        .onTapGesture { close() }
                        .transition(.opacity)
                    panel(width: width(in: geo.size.width))
                        .frame(width: width(in: geo.size.width))
                        // Modal: VoiceOver stays in the drawer and does not read the page under it.
                        .accessibilityAddTraits(.isModal)
                        .transition(reduceMotion ? .opacity : .move(edge: .leading))
                        // 列表保留系统侧滑操作，点击遮罩关闭抽屉，避免父手势抢占会话行。
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        }
        .allowsHitTesting(isOpen)
        .animation(.easeInOut(duration: 0.22), value: isOpen)
        .nmOnChange(of: isOpen) { open in
            if open { refresh() }
        }
        .nmOnChange(of: account.isChangingAccount) { changing in
            refreshID = UUID(); sessions = []; librarySummary.clear()
            if !changing && isOpen { refresh() }
        }
        .onReceive(NotificationCenter.default.publisher(for: .nanoMuseAccountSwitched)) { _ in
            refreshID = UUID(); sessions = []; librarySummary.clear()
            if isOpen { refresh() }
        }
        .onReceive(NotificationCenter.default.publisher(for: .sessionDidUpdate).throttle(for: .seconds(1), scheduler: RunLoop.main, latest: true)) { _ in
            if isOpen { refresh() }
        }
    }

    /// The side chats: everything but the main chat, the search applied.
    private var filtered: [ChatSession] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let own = sessions.filter { !$0.isRemote && $0.id != mainId }
        guard !q.isEmpty else { return own }
        return own.filter { ($0.title ?? "").lowercased().contains(q) || ($0.lastMessage ?? "").lowercased().contains(q) }
    }

    private var mainSelected: Bool { currentId == nil || currentId == mainId }

    /// "3 in progress": the goals not reached yet; nothing when there are none.
    private var goalSummary: String? {
        let count = goals.goals.filter { $0.status != .done }.count
        return count > 0 ? String(format: AppLocalized("%d in progress"), count) : nil
    }

    private func panel(width: CGFloat) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(agentName)
                .font(.system(size: NanoMuseHeaderMetrics.capped(nameSize, base: 24), weight: .bold))
                .lineLimit(1)
                .padding(.horizontal, 20)
                .padding(.top, 18)
                .padding(.bottom, 14)

            // Android: New chat as the drawer's one primary button, search beside it.
            HStack(spacing: 10) {
                NanoMusePrimaryButton(title: AppLocalized("New Chat"), symbol: "square.and.pencil") {
                    close()
                    onNewChat()
                }
                Button {
                    searching = true
                    searchFocused = true
                } label: {
                    Image(systemName: "magnifyingglass")
                        .font(.system(size: 18, weight: .medium))
                        .foregroundStyle(.primary)
                        .frame(width: 50, height: 50)
                        .background(NanoMuseTones.surface2, in: Circle())
                        .contentShape(Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text(AppLocalized("Search")))
            }
            .padding(.horizontal, 16)
            .padding(.bottom, 12)

            fixedRow(NanoMuseTab.goals.title, symbol: NanoMuseTab.goals.symbol, value: goalSummary, selected: currentTab == .goals) {
                close()
                onGoals()
            }
            fixedRow(NanoMuseTab.library.title, symbol: NanoMuseTab.library.symbol,
                     value: libraryNew > 0 ? String(format: AppLocalized("%d new"), libraryNew) : nil,
                     selected: currentTab == .library) {
                close()
                onLibrary()
            }
            fixedRow(NanoMuseTab.ideas.title, symbol: NanoMuseTab.ideas.symbol, selected: currentTab == .ideas) {
                close()
                onIdeas()
            }

            Divider()
                .padding(.horizontal, 20)
                .padding(.vertical, 8)

            fixedRow(AppLocalized("Main chat"), symbol: "house", taskDot: mainId, selected: mainSelected && currentTab == .chat) {
                close()
                onOpenMain()
            }

            // Android: "Side chats" (the search field while searching), then a new group,
            // all chats and selecting several.
            HStack(spacing: 0) {
                if searching {
                    TextField(AppLocalized("Search"), text: $query)
                        .font(.subheadline)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .focused($searchFocused)
                    headerButton(symbol: "xmark", label: AppLocalized("Close")) {
                        searching = false
                        query = ""
                    }
                } else {
                    Text(AppLocalized("Side chats"))
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(NanoMuseTones.muted)
                    Spacer(minLength: 4)
                    // New group, all chats and select in one ••• (report 7.7); search is at the top.
                    Menu {
                        Button { creatingGroup = true } label: { Label(AppLocalized("New Group"), systemImage: "folder.badge.plus") }
                        Button { selecting = true } label: { Label(AppLocalized("Select chats"), systemImage: "checkmark.circle") }
                        Button {
                            close()
                            onAllChats()
                        } label: { Label(AppLocalized("All chats"), systemImage: "archivebox") }
                    } label: {
                        Image(systemName: "ellipsis")
                            .font(.system(size: 16, weight: .medium))
                            .foregroundStyle(.secondary)
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .accessibilityLabel(Text(AppLocalized("More")))
                }
            }
            .padding(.leading, 20)
            .padding(.trailing, 6)
            .padding(.top, 8)

            NanoMuseDrawerSessions(
                sessions: filtered,
                query: query.trimmingCharacters(in: .whitespacesAndNewlines),
                currentId: currentId,
                width: width,
                selecting: $selecting,
                creatingGroup: $creatingGroup,
                onOpen: { id in
                    close()
                    onOpenSession(id)
                },
                onPinMain: { id in
                    close()
                    onPinMain(id)
                },
                onChanged: { refresh() }
            )
            .frame(maxHeight: .infinity)

            Divider()
            HStack(spacing: 4) {
                stripButton(symbol: "gearshape", label: AppLocalized("Settings")) {
                    close()
                    onSettings()
                }
                stripButton(symbol: "doc.text", label: AppLocalized("System files")) {
                    close()
                    onSystemFiles()
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 8)
        }
        .background(NanoMuseTones.surface.ignoresSafeArea())
    }

    private func headerButton(symbol: String, label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: 16, weight: .medium))
                .foregroundStyle(.secondary)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(label))
    }

    private func fixedRow(_ title: String, symbol: String, value: String? = nil, taskDot: String? = nil, selected: Bool = false, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 12) {
                Image(systemName: symbol)
                    .font(.system(size: 17))
                    .frame(width: 24)
                Text(title)
                    .font(.body)
                Spacer()
                // Android: working, finished or failed, until the chat is looked at.
                if let taskDot { NanoMuseTaskDot(session: taskDot) }
                if let value {
                    Text(value)
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
            }
            .foregroundStyle(.primary)
            .padding(.horizontal, 20)
            .padding(.vertical, 11)
            .background(selected ? NanoMuseTones.fill : Color.clear, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            .padding(.horizontal, 8)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private func stripButton(symbol: String, label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: 18))
                .foregroundStyle(.primary)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(label))
    }

    private func close() {
        isOpen = false
    }

    private func refresh() {
        guard account.isReady, !account.isChangingAccount else { sessions = []; librarySummary.clear(); return }
        let owner = account.current
        let generation = account.generation
        let token = UUID()
        refreshID = token
        Task { @MainActor in
            let list = NanoMuseSync.shared.visible(await ChatStore.shared.listSessions())
            guard refreshID == token, account.current == owner, account.generation == generation,
                  !account.isChangingAccount else { return }
            sessions = list.sorted { $0.updatedAt > $1.updatedAt }
            var titles: [String: String] = [:]
            for session in list { titles[session.id] = session.title ?? "" }
            await librarySummary.refresh(titles: titles)
        }
    }

    private static let relative: RelativeDateTimeFormatter = {
        let f = RelativeDateTimeFormatter()
        f.unitsStyle = .short
        return f
    }()

    static func when(_ date: Date) -> String {
        relative.localizedString(for: date, relativeTo: Date())
    }
}
