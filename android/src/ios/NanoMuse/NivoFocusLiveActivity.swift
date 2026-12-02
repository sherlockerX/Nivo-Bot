//
//  NivoFocusLiveActivity.swift
//  nanoMuse
//
//  Keeps the focus Live Activity in step with the active focus session (docs/design.md): it
//  starts with a session, follows pause and resume, and ends at once when the session finishes,
//  is deleted or the account changes. A countdown also carries its end as the stale date, so the
//  Lock Screen shows it as finished on time even while the app is suspended and cannot end it.
//  Android: io.github.nanomuse.focus.FocusLiveUpdate.
//

import ActivityKit
import Combine
import Foundation

@MainActor
final class NivoFocusLiveActivity {
    static let shared = NivoFocusLiveActivity()
    private var subscription: AnyCancellable?
    /// The last sync, so a quick pause and resume apply in order and never request two activities.
    private var pending: Task<Void, Never>?

    private init() {}

    /// Starts following the life model; safe to call more than once.
    func start() {
        guard subscription == nil else { return }
        subscription = NivoLifeModel.shared.$focusSessions
            .map { $0.first(where: \.isActive) }
            .removeDuplicates()
            .sink { [weak self] session in
                guard #available(iOS 16.2, *), let self else { return }
                let previous = self.pending
                self.pending = Task {
                    await previous?.value
                    await Self.sync(session)
                }
            }
    }

    @available(iOS 16.2, *)
    private static func sync(_ session: NivoFocusSession?) async {
        let current = Activity<NivoFocusActivityAttributes>.activities
        guard let session, ActivityAuthorizationInfo().areActivitiesEnabled else {
            for activity in current { await activity.end(nil, dismissalPolicy: .immediate) }
            return
        }
        let state = contentState(for: session)
        let content = ActivityContent(state: state, staleDate: state.isPaused ? nil : state.end)
        // One activity at a time: the same mode updates it, another mode replaces it.
        if current.count == 1, let activity = current.first, activity.attributes.mode == session.mode.rawValue {
            await activity.update(content)
            return
        }
        for activity in current { await activity.end(nil, dismissalPolicy: .immediate) }
        do {
            _ = try Activity<NivoFocusActivityAttributes>.request(
                attributes: NivoFocusActivityAttributes(mode: session.mode.rawValue),
                content: content,
                pushType: nil
            )
        } catch {
            // Live Activities switched off or the system's limit reached: the timer runs on unchanged.
        }
    }

    @available(iOS 16.2, *)
    private static func contentState(for session: NivoFocusSession) -> NivoFocusActivityAttributes.ContentState {
        let elapsedMs = NivoFocusRules.currentElapsed(session, clock: NivoLifeClock.sample())
        let now = Date()
        let start = now.addingTimeInterval(-Double(elapsedMs) / 1000)
        let isStopwatch = session.mode == .stopwatch || session.targetMs <= 0
        let leftMs = max(0, session.targetMs - elapsedMs)
        let end = isStopwatch ? nil : now.addingTimeInterval(Double(leftMs) / 1000)
        let paused = session.status == .paused
        let shownMs = isStopwatch ? elapsedMs : leftMs
        return .init(start: start, end: end, isPaused: paused, pausedSeconds: Int(shownMs / 1000))
    }
}
