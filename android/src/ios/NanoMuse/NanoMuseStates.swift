//
//  NanoMuseStates.swift
//  nanoMuse
//
//  The pieces every page shares (docs/design.md): the ink primary button and the surface-2
//  secondary one, grey loading rows, the one-line error with Retry, the secondary page's top
//  bar (back arrow and title, no bar under it), and the Focus tab's progress ring.
//  Android: ui/home/MuseButtons.kt, MuseStates.kt, MusePageHeader.kt, FocusRing.kt.
//

import SwiftUI

// MARK: - Buttons

/// The primary button: ink fill, a capsule, 50 pt tall. At most one on a screen; the brand blue
/// is for links, progress and switches, not for buttons.
struct NanoMusePrimaryButton: View {
    var title: String
    var symbol: String? = nil
    var action: () -> Void
    @Environment(\.isEnabled) private var isEnabled

    var body: some View {
        Button(action: action) {
            NanoMuseButtonLabel(title: title, symbol: symbol)
                .foregroundStyle(isEnabled ? NanoMuseTones.onInk : NanoMuseTones.muted)
                .background(isEnabled ? NanoMuseTones.ink : NanoMuseTones.surface2, in: Capsule())
                .contentShape(Capsule())
        }
        .buttonStyle(.plain)
    }
}

/// The secondary button: the same capsule in surface-2, with the page's text colour.
struct NanoMuseSecondaryButton: View {
    var title: String
    var symbol: String? = nil
    var action: () -> Void
    @Environment(\.isEnabled) private var isEnabled

    var body: some View {
        Button(action: action) {
            NanoMuseButtonLabel(title: title, symbol: symbol)
                .foregroundStyle(isEnabled ? Color.primary : NanoMuseTones.muted)
                .background(NanoMuseTones.surface2, in: Capsule())
                .contentShape(Capsule())
        }
        .buttonStyle(.plain)
    }
}

private struct NanoMuseButtonLabel: View {
    var title: String
    var symbol: String?

    var body: some View {
        HStack(spacing: 8) {
            if let symbol { Image(systemName: symbol).font(.body.weight(.semibold)) }
            Text(title).font(.body.weight(.semibold)).lineLimit(1)
        }
        .padding(.horizontal, 20)
        .frame(maxWidth: .infinity, minHeight: 50)
    }
}

// MARK: - Loading and errors

/// Loading: grey rows in the shape of the list on its way, instead of a blank page or a spinner.
struct NanoMuseLoadingRows: View {
    var count = 4

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            ForEach(0..<count, id: \.self) { _ in
                HStack(spacing: 14) {
                    RoundedRectangle(cornerRadius: 10, style: .continuous).fill(NanoMuseTones.surface2)
                        .frame(width: 44, height: 44)
                    VStack(alignment: .leading, spacing: 8) {
                        Capsule().fill(NanoMuseTones.surface2).frame(width: 180, height: 12)
                        Capsule().fill(NanoMuseTones.surface2).frame(width: 110, height: 10)
                    }
                    Spacer(minLength: 0)
                }
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(AppLocalized("Loading")))
    }
}

/// An error in a page: what went wrong in one sentence and Retry. VoiceOver reads it when it appears.
struct NanoMuseErrorState: View {
    var text: String
    var onRetry: (() -> Void)? = nil

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "exclamationmark.circle")
                .foregroundStyle(NanoMuseTones.danger)
            Text(text)
                .font(.subheadline)
                .frame(maxWidth: .infinity, alignment: .leading)
            if let onRetry {
                Button(AppLocalized("Retry"), action: onRetry)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(NanoMuseTones.action)
                    .frame(minHeight: 44)
            }
        }
        .padding(.leading, 16)
        .padding(.trailing, 12)
        .padding(.vertical, 6)
        .background(NanoMuseTones.surface2, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .onAppear { UIAccessibility.post(notification: .announcement, argument: text) }
    }
}

// MARK: - Secondary page bar

/// The top bar of a page opened from the drawer (Goals, Library, Ideas): a back arrow, the
/// page's title and its own actions; the bottom bar is hidden under it and back returns to the
/// tab that was showing before.
struct NanoMuseSecondaryBar<Trailing: View>: View {
    var title: String
    var onBack: () -> Void
    @ViewBuilder var trailing: () -> Trailing

    init(title: String, onBack: @escaping () -> Void, @ViewBuilder trailing: @escaping () -> Trailing) {
        self.title = title
        self.onBack = onBack
        self.trailing = trailing
    }

    var body: some View {
        HStack(spacing: 10) {
            NanoMuseRoundButton(symbol: "chevron.left", label: AppLocalized("Back"), action: onBack)
            Text(title)
                .font(.title3.weight(.semibold))
                .lineLimit(1)
                .minimumScaleFactor(0.8)
                .accessibilityAddTraits(.isHeader)
            Spacer(minLength: 4)
            trailing()
        }
        .padding(.horizontal, 16)
        .padding(.top, 8)
        .padding(.bottom, 6)
        .frame(maxWidth: .infinity)
    }
}

// MARK: - Header collapse

private struct NanoMuseHeaderCollapsibleKey: EnvironmentKey {
    static let defaultValue = false
}

extension EnvironmentValues {
    /// The big-face header may collapse to one row (the main chat's, scrolled up or in landscape).
    var nmHeaderCollapsible: Bool {
        get { self[NanoMuseHeaderCollapsibleKey.self] }
        set { self[NanoMuseHeaderCollapsibleKey.self] = newValue }
    }
}

// MARK: - Reselect

extension Notification.Name {
    /// The bar's tab tapped while it is showing; `object` is the tab's raw value. Each page goes
    /// back to its start: the top of its list, the Tasks list, the Focus timer, the Coach map.
    static let nanoMuseReselectTab = Notification.Name("nanoMuse.reselectTab")
}

// MARK: - Focus ring

/// The Focus tab's glyph with a thin ring of the running session's progress around it, so a
/// timer that runs while another tab shows is still in sight. A stopwatch has no end, so its
/// ring stays full; nothing shows when no session runs.
struct NanoMuseFocusRing: View {
    var session: NivoFocusSession?

    var body: some View {
        if let session, session.isActive {
            TimelineView(.periodic(from: .now, by: 1)) { _ in
                let elapsed = NivoFocusRules.currentElapsed(session, clock: NivoLifeClock.sample())
                let fraction = session.mode == .stopwatch || session.targetMs <= 0
                    ? 1 : min(1, Double(elapsed) / Double(session.targetMs))
                Circle()
                    .trim(from: 0, to: fraction)
                    .stroke(NanoMuseTones.action, style: StrokeStyle(lineWidth: 2.5, lineCap: .round))
                    .rotationEffect(.degrees(-90))
                    .opacity(session.status == .paused ? 0.5 : 1)
            }
            .frame(width: 34, height: 34)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
        }
    }
}
