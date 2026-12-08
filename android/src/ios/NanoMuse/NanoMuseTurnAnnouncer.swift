import SwiftUI
import UIKit

// MARK: - VoiceOver: a turn starts

/// VoiceOver hears that the agent took the message ("Nivo is working on it"), as it already
/// hears the end of the turn (`announceChatTurnEnd`, upstream). Android's chat says the same
/// through a live region (`TurnAnnouncer` in NanoMuseHome.kt).
private struct NanoMuseTurnStartAnnouncement: ViewModifier {
    /// The view model's `isProcessing`.
    let isProcessing: Bool

    func body(content: Content) -> some View {
        content.nmOnChange(of: isProcessing) { processing in
            // Only the false -> true edge starts a turn.
            guard processing else { return }
            NanoMuseTurnAnnouncer.announceStart()
        }
    }
}

enum NanoMuseTurnAnnouncer {
    @MainActor
    static func announceStart() {
        guard UIAccessibility.isVoiceOverRunning else { return }
        let custom = SoulStore.cachedMetadata.name.trimmingCharacters(in: .whitespacesAndNewlines)
        let name = custom.isEmpty ? NivoProduct.assistantName : custom
        let message = String(format: AppLocalized("%@ is working on it…",
                                                  comment: "VoiceOver announcement when the agent starts a reply; %@ is its name"), name)
        UIAccessibility.post(notification: .announcement, argument: message)
    }
}

extension View {
    /// Announce to VoiceOver when an agent turn starts.
    func nmAnnounceTurnStart(isProcessing: Bool) -> some View {
        modifier(NanoMuseTurnStartAnnouncement(isProcessing: isProcessing))
    }
}
