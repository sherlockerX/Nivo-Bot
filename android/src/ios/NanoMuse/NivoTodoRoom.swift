import SwiftUI

/// 待办主页面：固定的页头（搜索、视图菜单），列表页用筛选胶囊和按日期分组的分区，
/// 行可左右滑动，底部是快速添加框；日历、四象限等子视图从视图菜单进入，页头换成返回。
/// Android: TodoTab, TodoListLayout.
struct NivoTodoRoom: View {
    var chrome: NanoMuseRoomChrome
    @ObservedObject private var model = NivoLifeModel.shared
    @Environment(\.scenePhase) private var scenePhase
    @State private var section = NivoTodoSection.list
    @State private var query = ""
    @State private var status = "all"
    @State private var selectedDate = Date()
    @State private var editing: NivoTodoEditTarget?
    // 详情、分类管理都用携带账户的目标呈现sheet，内容只读这一个值，避免空白页。
    @State private var detail: NivoTodoEditTarget?
    @State private var detailScope: NivoLifeScope?
    @State private var pendingFocus: NivoLifeItemTarget?
    @State private var pendingFragment: NivoLifeItemTarget?
    @State private var categoryTarget: NivoTodoScopeTarget?
    @State private var isShowingBackup = false
    @State private var isSearching = false
    @FocusState private var searchFocused: Bool
    @State private var isDoneOpen = false
    @State private var deleting: NivoTodoTask?
    @State private var draftTitle = ""
    @State private var isAdding = false

    /// The tasks the search matches, before the status filter: what the chips count.
    private var searched: [NivoTodoTask] {
        model.tasks.filter { task in
            query.isEmpty || ([task.id, task.title, task.notes, task.groupName] + task.tags)
                .contains { $0.localizedCaseInsensitiveContains(query) }
        }
    }

    private var visible: [NivoTodoTask] {
        searched.filter { status == "all" || $0.status.rawValue == status }
    }

    private var today: Int64 { NivoLifeDay.value() }

    var body: some View {
        VStack(spacing: 0) {
            header
            if section == .list && isSearching { searchField }
            if section == .list { listPage } else { viewPage }
        }
        .background(NanoMuseTones.canvas.ignoresSafeArea())
        // 进度提示放在页头下方，不盖住标题。
        .overlay(alignment: .top) { if model.isBusy { ProgressView().padding(8).background(.regularMaterial, in: Capsule()).padding(.top, 64) } }
        .task { await model.activate() }
        .nmOnChange(of: scenePhase) { phase in if phase == .active { Task { await model.refresh() } } }
        .onReceive(NotificationCenter.default.publisher(for: .nanoMuseAccountSwitched)) { _ in
            editing = nil
            detail = nil
            detailScope = nil
            pendingFocus = nil
            pendingFragment = nil
            categoryTarget = nil
            isShowingBackup = false
            deleting = nil
            Task { await model.activate() }
        }
        .nmOnChange(of: model.accessScope) { scope in
            if editing?.scope != scope { editing = nil }
            if categoryTarget?.scope != scope { categoryTarget = nil }
            if detailScope != scope { detail = nil; detailScope = nil; pendingFocus = nil; pendingFragment = nil }
        }
        .nmOnChange(of: isSearching) { searching in
            if searching { searchFocused = true } else { query = "" }
        }
        .sheet(item: $editing) { target in NivoTodoEditor(task: target.task, access: target.scope, model: model) }
        .sheet(item: $detail, onDismiss: navigateAfterDetail) { target in
            NivoTodoDetailView(taskID: target.task.id, access: target.scope, model: model,
                onOpenFocus: { pendingFocus = $0; detail = nil },
                onOpenFragment: { pendingFragment = $0; detail = nil })
        }
        .sheet(item: $categoryTarget) { target in
            NivoTodoCategoriesView(access: target.scope, model: model)
        }
        .sheet(isPresented: $isShowingBackup) {
            if let scope = model.accessScope { NivoLifeFileTransferView(kind: .tasks, scope: scope) }
        }
        .confirmationDialog(AppLocalized("Delete this task?"), isPresented: Binding(
            get: { deleting != nil }, set: { if !$0 { deleting = nil } }
        ), titleVisibility: .visible) {
            Button(AppLocalized("Delete"), role: .destructive) {
                if let task = deleting, let scope = model.accessScope { Task { await model.deleteTask(task, scope: scope) } }
            }
        }
        .alert(AppLocalized("Error"), isPresented: Binding(
            get: { model.errorMessage != nil && model.isReady && editing == nil && detail == nil && categoryTarget == nil && !isShowingBackup },
            set: { if !$0 { model.errorMessage = nil } }
        )) { Button(AppLocalized("Close")) { model.errorMessage = nil } } message: { Text(model.errorMessage ?? "") }
    }

    // MARK: Header

    /// The list's header: search and the views menu. A sub-view's: back to the list, its name and the menu.
    @ViewBuilder private var header: some View {
        if section == .list {
            NivoCompactRoomHeader(title: AppLocalized("Tasks"), onMenu: chrome.onMenu) {
                HStack(spacing: 10) {
                    NanoMuseRoundButton(symbol: isSearching ? "xmark" : "magnifyingglass",
                                        label: AppLocalized(isSearching ? "Close search" : "Search tasks")) {
                        isSearching.toggle()
                    }
                    viewsMenu
                }
            }
        } else {
            NanoMuseSecondaryBar(title: section.title, onBack: { section = .list }) { viewsMenu }
        }
    }

    /// The views, grouped as on Android: what to look at, how to organize, then the data.
    private var viewsMenu: some View {
        Menu {
            Section(AppLocalized("See tasks")) {
                ForEach([NivoTodoSection.list, .calendar, .quadrants, .status]) { item in
                    Button { section = item } label: { Label(item.title, systemImage: item.symbol) }
                }
            }
            Section(AppLocalized("Organize")) {
                Button { section = .groups } label: { Label(NivoTodoSection.groups.title, systemImage: NivoTodoSection.groups.symbol) }
                Button {
                    categoryTarget = model.accessScope.map { NivoTodoScopeTarget(scope: $0) }
                } label: { Label(AppLocalized("Groups and tags"), systemImage: "tag") }
                    .disabled(!model.isReady || model.isBusy)
                Button { section = .statistics } label: { Label(NivoTodoSection.statistics.title, systemImage: NivoTodoSection.statistics.symbol) }
            }
            Section(AppLocalized("Data")) {
                Button { isShowingBackup = true } label: { Label(AppLocalized("Task backup"), systemImage: "arrow.up.arrow.down") }
                    .disabled(!model.isReady || model.isBusy || model.accessScope == nil)
            }
        } label: { NanoMuseRoundDisc(symbol: "rectangle.stack") }
        .accessibilityLabel(AppLocalized("Task views"))
    }

    private var searchField: some View {
        HStack(spacing: 8) {
            Image(systemName: "magnifyingglass").foregroundStyle(NanoMuseTones.muted)
            TextField(AppLocalized("Search"), text: $query)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .focused($searchFocused)
        }
        .padding(.horizontal, 14)
        .frame(minHeight: 44)
        .background(NanoMuseTones.surface2, in: Capsule())
        .padding(.horizontal, 16)
        .padding(.bottom, 6)
    }

    // MARK: List

    private var listPage: some View {
        ScrollViewReader { proxy in
            List {
                filterChips
                    .id("top")
                    .listRowInsets(EdgeInsets(top: 4, leading: 0, bottom: 4, trailing: 0))
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
                if !model.isReady {
                    Group {
                        if let error = model.errorMessage {
                            NanoMuseErrorState(text: error) { Task { await model.activate() } }
                        } else {
                            NanoMuseLoadingRows()
                        }
                    }
                    .listRowInsets(EdgeInsets(top: 4, leading: 0, bottom: 4, trailing: 0))
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
                } else if visible.isEmpty {
                    NanoMuseEmptyState(symbol: "tray", title: AppLocalized("No tasks here"),
                                       message: AppLocalized("Add one below, or ask in the chat."))
                        .padding(.vertical, 24)
                        .listRowBackground(Color.clear)
                        .listRowSeparator(.hidden)
                } else if status == "all" && query.isEmpty {
                    ForEach(NivoTodoListSection.allCases) { part in
                        let tasks = visible.filter { NivoTodoListSection.of($0, today: today) == part }
                        if !tasks.isEmpty {
                            Section {
                                if part != .done || isDoneOpen { ForEach(tasks) { listRow($0) } }
                            } header: { sectionHeader(part, count: tasks.count) }
                        }
                    }
                } else {
                    Section { ForEach(visible) { listRow($0) } }
                }
            }
            .listStyle(.insetGrouped)
            .scrollContentBackground(.hidden)
            .safeAreaInset(edge: .bottom, spacing: 0) { composer }
            .onReceive(NotificationCenter.default.publisher(for: .nanoMuseReselectTab)) { note in
                guard note.object as? String == NanoMuseTab.todo.rawValue else { return }
                withAnimation { proxy.scrollTo("top", anchor: .top) }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: .nanoMuseReselectTab)) { note in
            guard note.object as? String == NanoMuseTab.todo.rawValue else { return }
            isSearching = false
        }
    }

    /// All, then one chip per status, each with its count; the selected one in ink.
    private var filterChips: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                filterChip("all", title: AppLocalized("All"), count: searched.count)
                ForEach(NivoTodoStatus.allCases, id: \.rawValue) { item in
                    filterChip(item.rawValue, title: item.title, count: searched.filter { $0.status == item }.count)
                }
            }
            .padding(.horizontal, 20)
        }
    }

    private func filterChip(_ value: String, title: String, count: Int) -> some View {
        let selected = status == value
        return Button { status = value } label: {
            HStack(spacing: 6) {
                Text(title)
                Text("\(count)").monospacedDigit().opacity(0.7)
            }
            .font(.subheadline.weight(.medium))
            .foregroundStyle(selected ? NanoMuseTones.onInk : Color.primary)
            .padding(.horizontal, 14)
            .frame(minHeight: 36)
            .background(selected ? NanoMuseTones.ink : NanoMuseTones.surface2, in: Capsule())
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .frame(minHeight: 44)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    /// A section's title and count; Completed folds and unfolds.
    private func sectionHeader(_ part: NivoTodoListSection, count: Int) -> some View {
        let foldable = part == .done
        return Button { if foldable { withAnimation { isDoneOpen.toggle() } } } label: {
            HStack(spacing: 6) {
                Text(part.title)
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(part == .overdue ? NanoMuseTones.danger : NanoMuseTones.muted)
                Text("\(count)").font(.footnote).monospacedDigit().foregroundStyle(NanoMuseTones.muted)
                Spacer()
                if foldable {
                    Image(systemName: isDoneOpen ? "chevron.up" : "chevron.down")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(NanoMuseTones.muted)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!foldable)
        .textCase(nil)
        .accessibilityAddTraits(.isHeader)
    }

    /// A row of the list: swipe right to complete or reopen, left for Tomorrow and Delete.
    private func listRow(_ task: NivoTodoTask) -> some View {
        row(task)
            .listRowBackground(NanoMuseTones.surface2)
            .listRowInsets(EdgeInsets(top: 2, leading: 6, bottom: 2, trailing: 8))
            .swipeActions(edge: .leading, allowsFullSwipe: true) {
                Button { toggle(task) } label: {
                    Label(AppLocalized(task.status == .done ? "Reopen task" : "Complete task"),
                          systemImage: task.status == .done ? "arrow.uturn.backward" : "checkmark")
                }
                .tint(NanoMuseTones.success)
            }
            .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                Button { deleting = task } label: { Label(AppLocalized("Delete"), systemImage: "trash") }
                    .tint(NanoMuseTones.danger)
                if task.status != .done {
                    Button { postpone(task) } label: { Label(AppLocalized("Tomorrow"), systemImage: "arrow.turn.down.right") }
                        .tint(NanoMuseTones.action)
                }
            }
    }

    /// The quick-add field over the bar, the chat composer's shape: details opens the full editor.
    private var composer: some View {
        HStack(spacing: 6) {
            Button { openEditor() } label: {
                Image(systemName: "slider.horizontal.3")
                    .font(.system(size: 17, weight: .medium))
                    .foregroundStyle(NanoMuseTones.muted)
                    .frame(width: 44, height: 44)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text(AppLocalized("Task details")))
            TextField(AppLocalized("Add a task"), text: $draftTitle)
                .submitLabel(.done)
                .onSubmit(addDraft)
            if !draftTitle.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                Button(action: addDraft) {
                    Image(systemName: "plus")
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundStyle(NanoMuseTones.onInk)
                        .frame(width: 36, height: 36)
                        .background(NanoMuseTones.ink, in: Circle())
                        .frame(width: 44, height: 44)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text(AppLocalized("New task")))
                .disabled(isAdding)
            }
        }
        .padding(.leading, 4)
        .padding(.trailing, 4)
        .frame(minHeight: 52)
        .background(NanoMuseTones.bubble, in: RoundedRectangle(cornerRadius: 26, style: .continuous))
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .disabled(!model.isReady || model.accessScope == nil)
    }

    // MARK: Sub-views

    private var viewPage: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                if !model.isReady {
                    if let error = model.errorMessage {
                        NanoMuseErrorState(text: error) { Task { await model.activate() } }
                    } else { NanoMuseLoadingRows() }
                } else {
                    content
                    if section != .statistics {
                        NanoMuseSecondaryButton(title: AppLocalized("New task"), symbol: "plus") { openEditor() }
                            .disabled(model.isBusy || model.accessScope == nil)
                    }
                }
            }
            .padding(.horizontal, 20)
            .padding(.top, 8)
            .padding(.bottom, 24)
            .frame(maxWidth: 880)
            .frame(maxWidth: .infinity)
        }
        .onReceive(NotificationCenter.default.publisher(for: .nanoMuseReselectTab)) { note in
            // The Tasks glyph tapped again in a sub-view: back to the list.
            if note.object as? String == NanoMuseTab.todo.rawValue { section = .list }
        }
    }

    @ViewBuilder private var content: some View {
        switch section {
        case .list: taskList(visible)
        case .calendar:
            NivoTodoCalendarView(tasks: visible, selectedDate: $selectedDate) { taskList($0) }
                .id(model.accessScope)
        case .quadrants:
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 280))], alignment: .leading, spacing: 16) {
                ForEach(0..<4) { quadrant in
                    let important = quadrant < 2
                    let urgent = quadrant % 2 == 0
                    VStack(alignment: .leading, spacing: 12) {
                        Text(NivoTodoSection.quadrantTitle(important: important, urgent: urgent)).font(.headline)
                        taskList(visible.filter { $0.isImportant == important && $0.isUrgent == urgent })
                    }.padding(14).background(NanoMuseTones.fill, in: RoundedRectangle(cornerRadius: 20))
                }
            }
        case .groups:
            ForEach(Array(Set(visible.map(\.groupName))).sorted(), id: \.self) { group in
                Text(group.isEmpty ? AppLocalized("Ungrouped") : group).font(.headline)
                taskList(visible.filter { $0.groupName == group })
            }
        case .status:
            ForEach(NivoTodoStatus.allCases, id: \.rawValue) { item in
                Text(item.title).font(.headline)
                taskList(visible.filter { $0.status == item })
            }
        case .statistics: NivoTodoStatisticsView(tasks: model.tasks)
        }
    }

    @ViewBuilder private func taskList(_ tasks: [NivoTodoTask]) -> some View {
        if tasks.isEmpty {
            Text(AppLocalized("No tasks here")).foregroundStyle(NanoMuseTones.muted).padding(.vertical, 24)
                .frame(maxWidth: .infinity)
        } else {
            LazyVStack(spacing: 8) {
                ForEach(tasks) { task in
                    row(task)
                        .padding(.horizontal, 6)
                        .background(NanoMuseTones.surface2, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                }
            }
        }
    }

    // MARK: Rows and actions

    private func row(_ task: NivoTodoTask) -> some View {
        let rowScope = model.accessScope
        return NivoTodoRow(task: task, today: today, isBusy: model.isBusy, onEdit: {
            guard let rowScope, model.accessScope == rowScope else { return }
            detailScope = rowScope
            detail = NivoTodoEditTarget(task: task, scope: rowScope)
        }, onToggle: { toggle(task) }, onFocus: {
            if let rowScope { NivoLifeNavigation.shared.openFocus(taskID: task.id, scope: rowScope) }
        })
        .contextMenu {
            Button(AppLocalized("Edit")) {
                if let rowScope, model.accessScope == rowScope { editing = NivoTodoEditTarget(task: task, scope: rowScope) }
            }
            if task.status == .todo {
                Button(AppLocalized("Start")) {
                    if let rowScope { Task { await model.setStatus(task, status: .inProgress, scope: rowScope) } }
                }
            }
            if task.status != .done {
                Button(AppLocalized("Tomorrow")) { postpone(task) }
            }
            Button(AppLocalized("Delete"), role: .destructive) { deleting = task }
        }
    }

    private func toggle(_ task: NivoTodoTask) {
        guard let scope = model.accessScope else { return }
        Task { await model.setStatus(task, status: task.status == .done ? .todo : .done, scope: scope) }
    }

    /// Tomorrow: planned for tomorrow, and a due date already past moves to tomorrow too.
    private func postpone(_ task: NivoTodoTask) {
        guard let scope = model.accessScope else { return }
        let tomorrow = today + 1
        var moved = task
        moved.scheduledDay = tomorrow
        if let due = moved.dueDay, due < tomorrow { moved.dueDay = tomorrow }
        Task { _ = await model.saveTask(moved, operationID: UUID().uuidString, scope: scope) }
    }

    /// The full editor, with what the quick-add field holds as the title.
    private func openEditor() {
        guard let scope = model.accessScope else { return }
        let title = draftTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        draftTitle = ""
        editing = NivoTodoEditTarget(task: NivoTodoTask(ownerKey: scope.ownerKey, title: title), scope: scope)
    }

    private func addDraft() {
        let title = draftTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !title.isEmpty, !isAdding, let scope = model.accessScope else { return }
        isAdding = true
        let draft = NivoTodoTask(ownerKey: scope.ownerKey, title: title)
        Task { @MainActor in
            defer { isAdding = false }
            if await model.saveTask(draft, operationID: UUID().uuidString, scope: scope) { draftTitle = "" }
        }
    }

/// 先关闭详情再切换房间，避免两层sheet同时呈现；跨账户意图直接作废。
    private func navigateAfterDetail() {
        defer { pendingFocus = nil; pendingFragment = nil; detailScope = nil }
        if let target = pendingFocus, target.scope == model.accessScope {
            NivoLifeNavigation.shared.openFocus(taskID: target.id, scope: target.scope)
        } else if let target = pendingFragment, target.scope == model.accessScope {
            NivoLifeNavigation.shared.openMosaic(entryID: target.id, scope: target.scope)
        }
    }
}

/// 只需要账户的sheet目标（分类管理）。
private struct NivoTodoScopeTarget: Identifiable {
    let scope: NivoLifeScope
    let id = UUID()
}

/// 每次编辑使用独立展示身份，固定草稿、账户和代次，不跟随全局模型重新绑定。
private struct NivoTodoEditTarget: Identifiable {
    var id = UUID()
    var task: NivoTodoTask
    var scope: NivoLifeScope
}

/// 页面选择只改变展示方式，所有页面读取同一个任务仓库。
enum NivoTodoSection: String, CaseIterable, Identifiable {
    case list, calendar, quadrants, groups, status, statistics
    var id: String { rawValue }
    var title: String {
        AppLocalized(["list": "Tasks", "calendar": "Calendar", "quadrants": "Four quadrants",
                      "groups": "Groups", "status": "Status", "statistics": "Statistics"][rawValue]!)
    }
    var symbol: String {
        // Four quadrants keeps clear of the Mosaic tab's grid glyph.
        ["list": "checklist", "calendar": "calendar", "quadrants": "rectangle.split.2x2",
         "groups": "folder", "status": "slider.horizontal.3", "statistics": "chart.pie"][rawValue]!
    }
    static func quadrantTitle(important: Bool, urgent: Bool) -> String {
        if important { return AppLocalized(urgent ? "Important and urgent" : "Important, not urgent") }
        return AppLocalized(urgent ? "Urgent, not important" : "Neither urgent nor important")
    }
}

extension NivoTodoStatus {
    var title: String {
        switch self {
        case .todo: return AppLocalized("To do")
        case .inProgress: return AppLocalized("In progress")
        case .done: return AppLocalized("Completed")
        }
    }
}

/// The list's sections, in the order they show (Android: TodoSection): overdue, today (due
/// today or planned for today or earlier), later, no date, then the completed ones, folded.
enum NivoTodoListSection: CaseIterable, Identifiable {
    case overdue, today, later, noDate, done
    var id: Self { self }

    var title: String {
        switch self {
        case .overdue: return AppLocalized("Overdue")
        case .today: return AppLocalized("Today")
        case .later: return AppLocalized("todo.section.later") // its own key: 之后, not the "Later" of 以后再说
        case .noDate: return AppLocalized("No date")
        case .done: return AppLocalized("Completed")
        }
    }

    static func of(_ task: NivoTodoTask, today: Int64) -> Self {
        if task.status == .done { return .done }
        if let due = task.dueDay, due < today { return .overdue }
        if task.dueDay == today || (task.scheduledDay.map { $0 <= today } ?? false) { return .today }
        if task.dueDay != nil || task.scheduledDay != nil { return .later }
        return .noDate
    }
}

/// 行内勾选有独立的可访问标签，任务详情区不和勾选操作抢点击。状态圈的颜色：
/// 完成为绿色，进行中为品牌蓝，其余为次要灰。
private struct NivoTodoRow: View {
    var task: NivoTodoTask
    var today: Int64
    var isBusy: Bool
    var onEdit: () -> Void
    var onToggle: () -> Void
    var onFocus: (() -> Void)? = nil

    private var statusColor: Color {
        switch task.status {
        case .done: return NanoMuseTones.success
        case .inProgress: return NanoMuseTones.action
        case .todo: return NanoMuseTones.muted
        }
    }

    private var isOverdue: Bool { task.status != .done && (task.dueDay.map { $0 < today } ?? false) }

    /// The muted line under the title: the due date and the group.
    private var meta: String {
        var parts: [String] = []
        if let due = task.dueDay { parts.append(NivoLifeDay.date(due).formatted(date: .abbreviated, time: .omitted)) }
        if !task.groupName.isEmpty { parts.append(task.groupName) }
        return parts.joined(separator: " \u{00B7} ")
    }

    var body: some View {
        HStack(spacing: 2) {
            Button(action: onToggle) {
                Image(systemName: task.status == .done ? "checkmark.circle.fill"
                      : task.status == .inProgress ? "circle.lefthalf.filled" : "circle")
                    .font(.title3)
                    .foregroundStyle(statusColor)
                    .frame(width: 44, height: 44)
            }.buttonStyle(.plain).disabled(isBusy)
                .accessibilityLabel(task.status == .done ? AppLocalized("Reopen task") : AppLocalized("Complete task"))
            Button(action: onEdit) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(task.title).font(.body).strikethrough(task.status == .done)
                        .foregroundStyle(task.status == .done ? NanoMuseTones.muted : Color.primary)
                        .multilineTextAlignment(.leading)
                    if !meta.isEmpty {
                        Text(meta).font(.caption).foregroundStyle(isOverdue ? NanoMuseTones.danger : NanoMuseTones.muted).lineLimit(1)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.vertical, 8)
                .contentShape(Rectangle())
            }.buttonStyle(.plain)
            if task.isImportant {
                Image(systemName: "flag.fill").font(.caption).foregroundStyle(NanoMuseTones.warning)
                    .accessibilityLabel(Text(AppLocalized("Important")))
            }
            if let onFocus, task.status != .done {
                Button(action: onFocus) {
                    Image(systemName: "timer").foregroundStyle(NanoMuseTones.muted).frame(width: 44, height: 44)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text(AppLocalized("Focus")))
            }
        }
    }
}
