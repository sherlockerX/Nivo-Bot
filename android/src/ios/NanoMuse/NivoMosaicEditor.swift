import SwiftUI
import PhotosUI
import UIKit

/// 从每日碎片页的「拍照」「相册」进入编辑器时，打开后立即呈现对应的选择器。
enum NivoMosaicStartAction {
    case camera, album
}

/// 碎片编辑器保留草稿和所见任务版本，正式保存一次性提交所有关联状态。
struct NivoMosaicEditor: View {
    @State var draft: NivoMosaicDraft
    let access: NivoLifeScope
    @ObservedObject var model: NivoMosaicViewModel
    var startAction: NivoMosaicStartAction? = nil
    var onSavedReflection: ((NivoMosaicDraft) -> Void)? = nil
    @ObservedObject private var life = NivoLifeModel.shared
    @Environment(\.dismiss) private var dismiss
    @State private var photo: PhotosPickerItem?
    @StateObject private var mediaLifecycle = NivoMosaicEditorLifecycle()
    @State private var importTask: Task<Void, Never>?
    @State private var isSubmitting = false
    @State private var autosave: Task<Void, Never>?
    @State private var pendingSave: NivoMosaicDraft?
    @State private var operationID = UUID().uuidString
    @State private var errorMessage: String?
    @State private var discardOpen = false
    @State private var isCameraOpen = false
    @State private var isAlbumOpen = false
    @State private var hasStarted = false

    private var canSave: Bool {
        NivoMosaicRules.canSave(draft)
    }

    private var hasFinished: Bool { mediaLifecycle.hasFinished }

    private var latestEditableDate: Date {
        guard let original = model.entries.first(where: { $0.id == draft.entryID }) else { return Date() }
        return max(Date(), NivoLifeDay.date(original.day))
    }

    var body: some View {
        NavigationStack {
            Form {
                if let errorMessage { Section { Text(errorMessage).foregroundStyle(.red).font(.subheadline) } }
                photoSection
                Section(AppLocalized("Reflection")) {
                    DatePicker(AppLocalized("Date"), selection: Binding(get: { NivoLifeDay.date(draft.day) }, set: { draft.day = NivoLifeDay.value($0) }),
                               in: ...latestEditableDate, displayedComponents: .date)
                    TextEditor(text: $draft.text).frame(minHeight: 140)
                        .accessibilityLabel(AppLocalized("Reflection"))
                        .accessibilityHint(AppLocalized("What did you notice or learn?"))
                        .overlay(alignment: .topLeading) {
                            if draft.text.isEmpty {
                                Text(AppLocalized("What did you notice or learn?"))
                                    .foregroundStyle(.secondary).padding(.top, 8).padding(.leading, 5)
                                    .allowsHitTesting(false).accessibilityHidden(true)
                            }
                        }
                    Picker(AppLocalized("Mood"), selection: $draft.mood) {
                        Text(AppLocalized("Not selected")).tag(nil as NivoMosaicMood?)
                        ForEach(NivoMosaicMood.allCases, id: \.self) { mood in
                            Text(NivoMosaicDisplay.mood(mood) + " " + NivoMosaicDisplay.moodName(mood)).tag(mood as NivoMosaicMood?)
                        }
                    }
                    if let habitID = draft.habitID, let habit = model.habits.first(where: { $0.id == habitID }) {
                        Toggle(habit.title, isOn: Binding(get: {
                            draft.shouldMarkHabitDone ?? model.snapshot?.habitDays?.contains {
                                $0.habitID == habitID && $0.day == draft.day && $0.status == .done
                            } ?? false
                        }, set: { draft.shouldMarkHabitDone = $0 }))
                    }
                }
                Section(AppLocalized("Shape")) {
                    Picker(AppLocalized("Shape"), selection: Binding(get: { draft.shape ?? "rounded" }, set: { draft.shape = $0 })) {
                        ForEach(NivoMosaicDisplay.shapeChoices(current: draft.shape), id: \.self) { kind in
                            Label(NivoMosaicDisplay.shape(kind), systemImage: NivoMosaicDisplay.shapeSymbol(kind)).tag(kind)
                        }
                    }
                }
                tasksSection
                focusSection
                Section {
                    Text(AppLocalized("Task changes are applied only when you save this fragment."))
                        .font(.footnote).foregroundStyle(.secondary)
                    Button(AppLocalized("Discard draft"), role: .destructive) { discardOpen = true }.disabled(mediaLifecycle.isBusy)
                }
            }
            .navigationTitle(draft.entryID == nil ? AppLocalized("New fragment") : AppLocalized("Edit fragment"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(AppLocalized("Close")) { Task { await closeKeepingDraft() } }.disabled(mediaLifecycle.isBusy)
                }
                ToolbarItem(placement: .confirmationAction) {
                    if isSubmitting { ProgressView() }
                    else { Button(AppLocalized("Save")) { Task { await save() } }.disabled(!canSave || mediaLifecycle.isBusy) }
                }
            }
            .disabled(isSubmitting || mediaLifecycle.isPreparingCamera || hasFinished || life.accessScope != access)
            .interactiveDismissDisabled()
            .nmOnChange(of: draft) { value in queueDraft(value) }
            .nmOnChange(of: photo) { item in if let item { importPhoto(item) } }
            .photosPicker(isPresented: $isAlbumOpen, selection: $photo, matching: .images)
            .fullScreenCover(isPresented: $isCameraOpen) {
                CameraPicker { image in importImage(image) }.ignoresSafeArea()
            }
            .task {
                // 只在第一次出现时执行，旋转或返回不会再次弹出选择器。等编辑器的弹出动画结束再呈现，
                // 动画期间呈现第二层会被系统忽略。
                guard !hasStarted, startAction != nil else { return }
                hasStarted = true
                do { try await Task.sleep(nanoseconds: 450_000_000) }
                catch { return }
                guard !hasFinished, life.accessScope == access else { return }
                switch startAction {
                case .camera?: await openCamera()
                case .album?: isAlbumOpen = true
                case nil: break
                }
            }
            .onReceive(NotificationCenter.default.publisher(for: .nanoMuseAccountSwitched)) { _ in finishEditing(); dismiss() }
            .nmOnChange(of: life.accessScope) { if $0 != access { finishEditing(); dismiss() } }
            .onDisappear {
                // 系统照片选择器覆盖编辑器不代表结束；相机打开前已保存草稿，回调仍须能正常导入。
                if !isCameraOpen && !isAlbumOpen { finishEditing() }
            }
            .confirmationDialog(AppLocalized("Discard this saved draft?"), isPresented: $discardOpen, titleVisibility: .visible) {
                Button(AppLocalized("Discard draft"), role: .destructive) {
                    Task { await discardDraft() }
                }
            }
        }
    }

    private var photoSection: some View {
        Section(AppLocalized("Photo")) {
            if let path = draft.mediaPath {
                // 与日画布使用相同的方形视口，横竖照片保存前后保持同一取景。
                NivoMosaicPhoto(path: path, crop: draft.crop ?? NivoMosaicCrop(), access: access, thumbnail: false)
                    .aspectRatio(1, contentMode: .fit)
                    .clipShape(NivoMosaicTileShape(kind: draft.shape ?? "rounded"))
                    .frame(maxWidth: 280)
                    .frame(maxWidth: .infinity)
                cropSlider(AppLocalized("Horizontal position"), keyPath: \.focusX, range: 0...1)
                cropSlider(AppLocalized("Vertical position"), keyPath: \.focusY, range: 0...1)
                cropSlider(AppLocalized("Zoom"), keyPath: \.zoom, range: 1...4)
                Button(AppLocalized("Remove photo"), role: .destructive) { draft.mediaPath = nil; draft.crop = nil }
            }
            HStack(spacing: 12) {
                Button { Task { await openCamera() } } label: {
                    Label(AppLocalized("Camera"), systemImage: "camera").frame(maxWidth: .infinity)
                }.buttonStyle(.bordered)
                Button { isAlbumOpen = true } label: {
                    Label(AppLocalized("Album"), systemImage: "photo.on.rectangle").frame(maxWidth: .infinity)
                }.buttonStyle(.bordered)
            }.disabled(mediaLifecycle.isBusy)
            if mediaLifecycle.isImporting {
                HStack {
                    ProgressView(AppLocalized("Importing photo"))
                    Spacer()
                    Button(AppLocalized("Cancel")) { cancelImport() }.buttonStyle(.borderless)
                }
            }
            Text(AppLocalized("Photos stay on this device. The coach can read your text and whether a photo is attached, not its contents."))
                .font(.footnote).foregroundStyle(.secondary)
        }
    }

    private func cropSlider(_ title: String, keyPath: WritableKeyPath<NivoMosaicCrop, Double>, range: ClosedRange<Double>) -> some View {
        HStack {
            Text(title).font(.caption).frame(minWidth: 85, alignment: .leading)
            Slider(value: Binding(get: { (draft.crop ?? NivoMosaicCrop())[keyPath: keyPath] }, set: { value in
                var crop = draft.crop ?? NivoMosaicCrop()
                crop[keyPath: keyPath] = value
                draft.crop = crop
            }), in: range).accessibilityLabel(title)
        }
    }

    private var tasksSection: some View {
        Section(AppLocalized("Link tasks")) {
            if life.tasks.isEmpty { Text(AppLocalized("No tasks here")).foregroundStyle(.secondary) }
            ForEach(life.tasks) { task in
                VStack(alignment: .leading, spacing: 6) {
                    let saved = originalEntry?.taskSnapshots?.first { $0.id == task.id }
                    Toggle(task.title, isOn: Binding(get: { draft.taskIDs.contains(task.id) }, set: { setTask(task, selected: $0) }))
                    if draft.taskIDs.contains(task.id) {
                        // 编辑旧记录时明确展示历史快照，避免把保留历史误解为采用待办的最新状态。
                        if let saved, saved.title != task.title || saved.status != task.status {
                            Text(AppLocalized("Task status when saved") + ": " + saved.title + " · " + saved.status.title)
                                .font(.caption).foregroundStyle(.secondary)
                        }
                        taskStatusControls(task, saved: saved)
                    }
                }
            }
            ForEach(draft.taskIDs.filter { identifier in !life.tasks.contains { $0.id == identifier } }, id: \.self) { identifier in
                historicalLink(title: originalEntry?.taskSnapshots?.first { $0.id == identifier }?.title ?? identifier) {
                    draft.taskIDs.removeAll { $0 == identifier }
                    draft.taskSelections?.removeAll { $0.taskId == identifier }
                }
            }
        }
    }

    /// 普通碎片与专注心得共用明确状态选择，默认保持状态，保存前保留所见版本。
    @ViewBuilder
    private func taskStatusControls(_ task: NivoTodoTask, saved: NivoMosaicTaskLink?) -> some View {
        Picker(AppLocalized("Task status when saved"), selection: Binding(get: {
            draft.taskSelections?.first { $0.taskId == task.id }?.requestedStatus
        }, set: { setTaskStatus(task, status: $0) })) {
            Text(AppLocalized(saved == nil ? "Keep current status" : "Keep saved status")).tag(nil as NivoTodoStatus?)
            Text(AppLocalized("In progress")).tag(NivoTodoStatus.inProgress as NivoTodoStatus?)
            Text(AppLocalized("Done")).tag(NivoTodoStatus.done as NivoTodoStatus?)
        }.font(.subheadline)
        if draft.taskSelections?.first(where: { $0.taskId == task.id })?.requestedStatus == .done {
            DatePicker(AppLocalized("Completion date"), selection: Binding(get: {
                let selection = draft.taskSelections?.first { $0.taskId == task.id }
                let selectedDay = NivoMosaicRules.displayedCompletionDay(selection, task: task, defaultDay: draft.day)
                return NivoLifeDay.date(selectedDay)
            }, set: { setTaskCompletionDay(task.id, day: NivoLifeDay.value($0)) }),
                in: ...Date(), displayedComponents: .date)
        }
        if let selection = draft.taskSelections?.first(where: { $0.taskId == task.id }),
           selection.expectedRevision != task.revision,
           selection.requestedStatus != nil || saved == nil {
            Button(AppLocalized("Review latest task version")) { refreshTask(task) }.font(.caption)
            Text(AppLocalized("This item changed. Reload before saving.")).font(.caption).foregroundStyle(.orange)
        }
    }

    private var focusSection: some View {
        Section(AppLocalized("Link focus")) {
            let sessions = life.focusSessions.filter { $0.status == .finished && $0.mode != .rest }
            if sessions.isEmpty { Text(AppLocalized("No completed focus sessions")).foregroundStyle(.secondary) }
            ForEach(sessions) { session in
                Toggle(isOn: Binding(get: { draft.focusIDs.contains(session.id) }, set: { checked in
                    draft.focusIDs.removeAll { $0 == session.id }
                    if checked { draft.focusIDs.append(session.id) }
                })) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(session.title)
                        Text(Date(timeIntervalSince1970: Double(session.startedAt) / 1_000).formatted(date: .abbreviated, time: .shortened) + " · " + NivoMosaicDisplay.duration(session.elapsedMs))
                            .font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
            ForEach(draft.focusIDs.filter { identifier in !sessions.contains { $0.id == identifier } }, id: \.self) { identifier in
                historicalLink(title: originalEntry?.focusSnapshots?.first { $0.id == identifier }?.title ?? identifier) {
                    draft.focusIDs.removeAll { $0 == identifier }
                }
            }
        }
    }

    private var originalEntry: NivoMosaicEntry? { model.entries.first { $0.id == draft.entryID } }

    /// 已删除的任务或时段仍展示旧关联，让用户可以明确移除而不被隐藏引用挡住保存。
    private func historicalLink(title: String, remove: @escaping () -> Void) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title).font(.subheadline)
            Text(AppLocalized("This item no longer exists. Reload the list.")).font(.caption).foregroundStyle(.secondary)
            Button(AppLocalized("Remove"), role: .destructive, action: remove)
                .accessibilityLabel(AppLocalized("Remove") + ": " + title)
        }
    }

    /// 完成日期可以与日记日期不同，只修改当前草稿，提交前不改变待办。
    private func setTaskCompletionDay(_ identifier: String, day: Int64) {
        guard let index = draft.taskSelections?.firstIndex(where: { $0.taskId == identifier }),
              draft.taskSelections?[index].requestedStatus == .done else { return }
        draft.taskSelections?[index].completedDay = day
        draft.taskSelections?[index].isCompletionDayExplicit = true
    }

    private func setTask(_ task: NivoTodoTask, selected: Bool) {
        draft.taskIDs.removeAll { $0 == task.id }
        var selections = draft.taskSelections ?? []
        selections.removeAll { $0.taskId == task.id }
        if selected {
            draft.taskIDs.append(task.id)
            selections.append(NivoTodoSelection(taskId: task.id, expectedRevision: task.revision))
        }
        draft.taskSelections = selections
    }

    private func setTaskStatus(_ task: NivoTodoTask, status: NivoTodoStatus?) {
        var selections = draft.taskSelections ?? []
        var selection = selections.first { $0.taskId == task.id } ?? NivoTodoSelection(taskId: task.id, expectedRevision: task.revision)
        selection.requestedStatus = status
        if status == .done {
            selection.completedDay = NivoMosaicRules.displayedCompletionDay(selection, task: task, defaultDay: draft.day)
        } else {
            selection.completedDay = nil
            selection.isCompletionDayExplicit = nil
        }
        selections.removeAll { $0.taskId == task.id }
        selections.append(selection)
        draft.taskSelections = selections
    }

    private func refreshTask(_ task: NivoTodoTask) {
        var selections = draft.taskSelections ?? []
        selections.removeAll { $0.taskId == task.id }
        // 用户重新核对之后清除待执行状态，需要再次明确选择。
        selections.append(NivoTodoSelection(taskId: task.id, expectedRevision: task.revision))
        draft.taskSelections = selections
    }

    private func queueDraft(_ value: NivoMosaicDraft) {
        guard !isSubmitting, !hasFinished, life.accessScope == access else { return }
        pendingSave = nil
        operationID = UUID().uuidString
        let previous = autosave
        previous?.cancel()
        var captured = value
        captured.updatedAt = NivoMosaicViewModel.now
        autosave = Task { @MainActor in
            do {
                await previous?.value
                try await Task.sleep(nanoseconds: 600_000_000)
                try Task.checkCancellation()
                try await model.saveDraft(captured, scope: access)
            } catch is CancellationError { }
            catch { errorMessage = NivoLifeModel.message(error) }
        }
    }

    private func finishAutosave() async {
        let pending = autosave
        autosave = nil
        pending?.cancel()
        await pending?.value
    }

    private func save() async {
        guard !isSubmitting, !mediaLifecycle.isBusy, !hasFinished else { return }
        isSubmitting = true
        defer { isSubmitting = false }
        await finishAutosave()
        if pendingSave == nil {
            var candidate = draft
            candidate.updatedAt = NivoMosaicViewModel.now
            pendingSave = candidate
        }
        guard let candidate = pendingSave else { return }
        if await model.save(candidate, operationID: operationID, scope: access) {
            guard life.accessScope == access, !hasFinished else { return }
            // 仅新建心得显示一次结果提示，编辑已存记录不重复提示。
            if candidate.entryID == nil, candidate.reflectionSessionID != nil { onSavedReflection?(candidate) }
            finishEditing(); dismiss()
        }
        else { errorMessage = model.errorMessage }
    }

    private func closeKeepingDraft() async {
        guard !isSubmitting, !mediaLifecycle.isBusy, !hasFinished else { return }
        isSubmitting = true
        defer { isSubmitting = false }
        await finishAutosave()
        do {
            var candidate = draft
            candidate.updatedAt = NivoMosaicViewModel.now
            try await model.saveDraft(candidate, scope: access)
            finishEditing()
            dismiss()
        } catch { errorMessage = NivoLifeModel.message(error) }
    }

    /// 放弃期间冻结输入并排空自动保存，避免删除后迟到写入重新生成草稿。
    private func discardDraft() async {
        guard !isSubmitting, !mediaLifecycle.isBusy, !hasFinished else { return }
        isSubmitting = true
        defer { isSubmitting = false }
        await finishAutosave()
        if await model.discard(draft, scope: access) { finishEditing(); dismiss() }
        else { errorMessage = model.errorMessage }
    }

    /// 相机展示前排空防抖任务并保存当前草稿；失败时留在编辑器中显示错误。
    private func openCamera() async {
        guard !isSubmitting, !isCameraOpen, !isAlbumOpen else { return }
        await mediaLifecycle.prepareCamera(saveDraft: {
            await finishAutosave()
            var candidate = draft
            candidate.updatedAt = NivoMosaicViewModel.now
            try await model.saveDraft(candidate, scope: access)
        }, scopeIsCurrent: { life.accessScope == access }, present: {
            isCameraOpen = true
        }, onError: { errorMessage = NivoLifeModel.message($0) })
    }

    /// 拍照回调同步取得导入身份，编码和媒体落盘共用同一次操作。
    private func importImage(_ image: UIImage) {
        guard isCameraOpen else { return }
        beginImport {
            guard let data = image.jpegData(compressionQuality: 0.9) else { throw NivoFocusBackgroundError.unreadable }
            return data
        }
    }

    /// 从相册读取之前即占用导入状态，云端原图下载期间也不能提前保存或关闭。
    private func importPhoto(_ item: PhotosPickerItem) {
        beginImport {
            guard let data = try await item.loadTransferable(type: Data.self) else { throw NivoFocusBackgroundError.unreadable }
            return data
        }
    }

    private func beginImport(read: @escaping @MainActor () async throws -> Data) {
        guard !isSubmitting, life.accessScope == access,
              let identifier = mediaLifecycle.beginImport() else { return }
        importTask = Task { @MainActor in
            let canClearSelection = await mediaLifecycle.importPhoto(id: identifier, read: read, store: {
                try await NivoMosaicMediaStore.shared.add($0, scope: access)
            }, scopeIsCurrent: { life.accessScope == access }, apply: { path in
                draft.mediaPath = path
                draft.crop = NivoMosaicCrop()
            }, onError: { errorMessage = NivoLifeModel.message($0) })
            // 已取消的读取可能迟到返回，不能清掉下一次选图或取消下一次操作的任务句柄。
            if canClearSelection {
                photo = nil
                importTask = nil
            }
        }
    }

    /// 云端原图读取再慢也可主动退出；先撤销身份，再取消不一定响应取消的系统任务。
    private func cancelImport() {
        mediaLifecycle.cancelImport()
        importTask?.cancel()
        importTask = nil
        photo = nil
    }

    /// 结束时撤销身份再取消任务，底层忽略取消也无法把照片写回旧草稿。
    private func finishEditing() {
        mediaLifecycle.finish()
        importTask?.cancel()
        autosave?.cancel()
    }
}
