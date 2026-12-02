//
//  NivoFocusLiveActivityWidget.swift
//  nanoMuse
//
//  Draws the focus Live Activity (NanoMuse/NivoFocusActivityAttributes.swift): the mode, the
//  clock and when it ends, on the Lock Screen and in the Dynamic Island. The clock is the
//  system's own timer text, so it moves without updates from the app and stops at zero; past the
//  end (the stale date) it reads Finished until the app ends the activity.
//

import ActivityKit
import SwiftUI
import WidgetKit

@available(iOSApplicationExtension 16.2, *)
struct NivoFocusLiveActivityWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: NivoFocusActivityAttributes.self) { context in
            NivoFocusLockScreenView(mode: context.attributes.mode, state: context.state, isStale: context.isStale)
                .activityBackgroundTint(Color.black.opacity(0.75))
                .activitySystemActionForegroundColor(.white)
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Label {
                        Text(NivoFocusLiveText.title(context.attributes.mode))
                    } icon: {
                        Image(systemName: NivoFocusLiveText.symbol(context.attributes.mode))
                    }
                    .font(.callout.weight(.semibold))
                    .padding(.leading, 8)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    NivoFocusClockText(state: context.state, isStale: context.isStale)
                        .font(.title3.monospacedDigit().weight(.semibold))
                        .padding(.trailing, 8)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    NivoFocusLiveText.detail(context.state, isStale: context.isStale)
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
            } compactLeading: {
                Image(systemName: NivoFocusLiveText.symbol(context.attributes.mode))
            } compactTrailing: {
                NivoFocusClockText(state: context.state, isStale: context.isStale)
                    .font(.caption.monospacedDigit())
                    .frame(maxWidth: 52)
            } minimal: {
                Image(systemName: NivoFocusLiveText.symbol(context.attributes.mode))
            }
            .widgetURL(URL(string: "nanomuse://views/focus"))
        }
    }
}

@available(iOSApplicationExtension 16.2, *)
private struct NivoFocusLockScreenView: View {
    var mode: String
    var state: NivoFocusActivityAttributes.ContentState
    var isStale: Bool

    var body: some View {
        HStack(spacing: 14) {
            Image(systemName: NivoFocusLiveText.symbol(mode))
                .font(.title2)
                .frame(width: 32)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 3) {
                Text(NivoFocusLiveText.title(mode))
                    .font(.headline)
                NivoFocusLiveText.detail(state, isStale: isStale)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: 8)
            NivoFocusClockText(state: state, isStale: isStale)
                .font(.system(size: 34, weight: .semibold, design: .rounded).monospacedDigit())
                .multilineTextAlignment(.trailing)
                .frame(maxWidth: 140, alignment: .trailing)
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 18)
        .padding(.vertical, 14)
        .widgetURL(URL(string: "nanomuse://views/focus"))
    }
}

/// The clock: the system timer while running (down to the end, or up from the start for a
/// stopwatch), the frozen time while paused, and nothing past the end.
@available(iOSApplicationExtension 16.2, *)
private struct NivoFocusClockText: View {
    var state: NivoFocusActivityAttributes.ContentState
    var isStale: Bool

    var body: some View {
        if state.isPaused {
            Text(NivoFocusLiveText.clock(state.pausedSeconds))
        } else if let end = state.end {
            if isStale || end <= Date() {
                Text(verbatim: "0:00")
            } else {
                Text(timerInterval: state.start...end, countsDown: true)
            }
        } else {
            Text(state.start, style: .timer)
        }
    }
}

@available(iOSApplicationExtension 16.2, *)
private enum NivoFocusLiveText {
    static func title(_ mode: String) -> LocalizedStringKey {
        mode == "break" ? "On a break" : "Focusing"
    }

    static func symbol(_ mode: String) -> String {
        switch mode {
        case "break": return "cup.and.saucer"
        case "stopwatch": return "stopwatch"
        default: return "timer"
        }
    }

    @ViewBuilder
    static func detail(_ state: NivoFocusActivityAttributes.ContentState, isStale: Bool) -> some View {
        if state.isPaused {
            Text("Paused")
        } else if let end = state.end {
            if isStale || end <= Date() {
                Text("Finished")
            } else {
                Text("Ends at \(end, style: .time)")
            }
        } else {
            Text("Started at \(state.start, style: .time)")
        }
    }

    static func clock(_ seconds: Int) -> String {
        let hours = seconds / 3600
        let minutes = (seconds % 3600) / 60
        let rest = seconds % 60
        return hours > 0
            ? String(format: "%d:%02d:%02d", hours, minutes, rest)
            : String(format: "%d:%02d", minutes, rest)
    }
}
