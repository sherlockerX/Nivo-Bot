//
//  NivoFocusActivityAttributes.swift
//  nanoMuse
//
//  The running focus session on the Lock Screen and in the Dynamic Island (docs/design.md).
//  Shared by the app, where NivoFocusLiveActivity starts, updates and ends it, and the AgentWidget
//  extension, where NivoFocusLiveActivityWidget draws it. Like Android's Live Update it never
//  carries the task's text: the Lock Screen shows the mode, not what the person works on.
//

import ActivityKit
import Foundation

@available(iOS 16.2, *)
struct NivoFocusActivityAttributes: ActivityAttributes {
    /// "pomodoro", "stopwatch" or "break", as NivoFocusMode spells it.
    var mode: String

    struct ContentState: Codable, Hashable {
        /// When the running clock reads zero: a stopwatch counts up from here.
        var start: Date
        /// When a countdown reaches zero; nil for a stopwatch.
        var end: Date?
        var isPaused: Bool
        /// The time shown while paused (time left for a countdown, time so far for a stopwatch).
        var pausedSeconds: Int
    }
}
