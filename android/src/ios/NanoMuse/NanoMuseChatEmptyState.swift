//
//  NanoMuseChatEmptyState.swift
//  nanoMuse
//
//  The main chat before its first message (docs/design.md): a greeting for the time of day and
//  at most three places to start, taken from today's tasks, the goals in progress, the coach and
//  the Mosaic page; each opens its page. "All ideas" under them opens the Ideas page.
//  Android: ui/chat/ChatEmptyState.kt.
//

import SwiftUI

/// Shows the empty state while the main chat has no messages: an unsent draft, or a session
/// whose view model has loaded and is empty.
struct NanoMuseChatEmptyHost: View {
    /// The id the main chat's view model is cached under (nil for an unsent draft).
    var liveId: String?

    @State private var vm: AIChatViewModel?

    var body: some View {
        Group {
            if let vm {
                NanoMuseChatEmptyGate(vm: vm)
            } else if liveId == nil {
                NanoMuseChatEmptyState()
            }
        }
        .task(id: liveId) {
            vm = nil
            vm = await NanoMuseChatLookup.viewModel(for: liveId)
        }
    }
}

private struct NanoMuseChatEmptyGate: View {
    @ObservedObject var vm: AIChatViewModel

    var body: some View {
        if vm.messages.isEmpty && !vm.isLoadingSession && vm.hasCompletedInitialLoad {
            NanoMuseChatEmptyState()
        }
    }
}

private struct NanoMuseStartPoint: Identifiable {
    var symbol: String
    var label: String
    /// The page it opens, as `.nanoMuseOpenRoom` names it.
    var room: String
    var courseID: String? = nil
    var id: String { room }
}

struct NanoMuseChatEmptyState: View {
    @ObservedObject private var life = NivoLifeModel.shared
    @ObservedObject private var goals = NanoMuseGoalStore.shared
    @ObservedObject private var coach = NivoCoachV2ViewModel.shared

    private var greeting: String {
        switch Calendar.current.component(.hour, from: Date()) {
        case 5...11: return AppLocalized("Good morning")
        case 12...17: return AppLocalized("Good afternoon")
        default: return AppLocalized("Good evening")
        }
    }

    /// Open tasks planned or due today or earlier.
    private var todayCount: Int {
        let today = NivoLifeDay.value()
        return life.tasks.filter { task in
            task.deletedAt == nil && task.status != .done
                && [task.dueDay, task.scheduledDay].compactMap { $0 }.contains { $0 <= today }
        }.count
    }

    private var points: [NanoMuseStartPoint] {
        var out: [NanoMuseStartPoint] = []
        let tasks = todayCount
        if tasks > 0 {
            out.append(NanoMuseStartPoint(symbol: NanoMuseTab.todo.symbol,
                                          label: String(format: AppLocalized("Tasks for today: %d"), tasks), room: "todo"))
        }
        let active = goals.goals.filter { $0.status != .done }.count
        if active > 0 {
            out.append(NanoMuseStartPoint(symbol: NanoMuseTab.goals.symbol,
                                          label: String(format: AppLocalized("Goals in progress: %d"), active), room: "goals"))
        }
        let course = coach.loadedScope == life.accessScope ? coach.state.tracks.filter { !$0.paused }.max(by: { $0.lastPracticedAt < $1.lastPracticedAt }) : nil
        out.append(NanoMuseStartPoint(symbol: NanoMuseTab.feed.symbol,
            label: course.map { String(format: AppLocalized("Today's lesson: %@"), $0.course.title) } ?? AppLocalized("Coach"),
            room: "feed", courseID: course?.id))
        out.append(NanoMuseStartPoint(symbol: NanoMuseTab.mosaic.symbol, label: AppLocalized("Add a fragment of today"), room: "mosaic"))
        return Array(out.prefix(3))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(greeting)
                .font(.title2.weight(.semibold))
                .accessibilityAddTraits(.isHeader)
            Text(AppLocalized("A few places to start today."))
                .font(.subheadline)
                .foregroundStyle(NanoMuseTones.muted)
                .padding(.bottom, 2)
            ForEach(points) { point in
                let capturedScope = life.accessScope
                Button {
                    if let courseID = point.courseID, let scope = capturedScope, life.accessScope == scope {
                        NivoLifeNavigation.shared.openCoach(courseID: courseID, scope: scope)
                    } else { open(point.room) }
                } label: {
                    HStack(spacing: 12) {
                        Image(systemName: point.symbol)
                            .font(.system(size: 17))
                            .foregroundStyle(NanoMuseTones.muted)
                            .frame(width: 24)
                        Text(point.label)
                            .font(.body)
                            .foregroundStyle(Color.primary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        Image(systemName: "chevron.right")
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(NanoMuseTones.muted)
                    }
                    .padding(.horizontal, 16)
                    .frame(minHeight: 52)
                    .background(NanoMuseTones.surface2, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                    .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                }
                .buttonStyle(.plain)
            }
            Button(AppLocalized("All ideas") + " \u{203A}") { open("ideas") }
                .font(.subheadline)
                .foregroundStyle(NanoMuseTones.action)
                .frame(minHeight: 44)
        }
        .padding(.horizontal, 20)
        .frame(maxWidth: NanoMuseColumn.width)
        .frame(maxWidth: .infinity)
        .task(id: life.accessScope) {
            guard let scope = life.accessScope, coach.loadedScope != scope || !coach.hasLoaded else { return }
            await coach.reload(ownerKey: scope.ownerKey)
        }
    }

    private func open(_ room: String) {
        NotificationCenter.default.post(name: .nanoMuseOpenRoom, object: room)
    }
}
