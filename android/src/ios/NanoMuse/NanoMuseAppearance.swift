//
//  NanoMuseAppearance.swift
//  nanoMuse
//
//  The Appearance settings: how big the face is in the header (or hidden),
//  whether the model shows under the name, whether the agent's steps show
//  in the chat, the theme, and the two shell switches. Android:
//  ui/settings/AppearanceScreen.kt + AvatarSize.
//

import SwiftUI

// MARK: - Avatar size

/// The face's diameter in the big header. Android: AvatarSize.
enum NanoMuseAvatarSize: String, CaseIterable, Identifiable {
    case small, medium, large, extraLarge, hidden

    var id: String { rawValue }

    /// The disc's diameter in points; nil hides the face and keeps the name pill.
    var points: CGFloat? {
        switch self {
        case .small: return 44
        case .medium: return 56
        case .large: return 66
        case .extraLarge: return 76
        case .hidden: return nil
        }
    }

    var label: String {
        switch self {
        case .small: return AppLocalized("Small")
        case .medium: return AppLocalized("Medium")
        case .large: return AppLocalized("Large")
        case .extraLarge: return AppLocalized("Extra large")
        case .hidden: return AppLocalized("Hidden")
        }
    }

    /// The stored value, or the default (extra large, 76 pt, as Android's AvatarSize.DEFAULT) when
    /// nothing or junk is stored; the header folds to one row while older messages are read.
    static func stored(_ raw: String?) -> NanoMuseAvatarSize {
        guard let raw, let size = NanoMuseAvatarSize(rawValue: raw) else { return .extraLarge }
        return size
    }
}

// MARK: - Store

/// The appearance choices, in UserDefaults, published so the header follows them live.
@MainActor
final class NanoMuseAppearance: ObservableObject {
    static let shared = NanoMuseAppearance()

    static let avatarSizeKey = "nanomuse.appearance.avatar_size"
    static let headerModelKey = "nanomuse.appearance.header_model"

    /// 顶部头像默认使用中号56pt。
    @Published var avatarSize: NanoMuseAvatarSize {
        didSet { UserDefaults.standard.set(avatarSize.rawValue, forKey: Self.avatarSizeKey) }
    }

    /// 空闲时默认显示模型，保留用户已保存的开关选择。
    @Published var headerModel: Bool {
        didSet { UserDefaults.standard.set(headerModel, forKey: Self.headerModelKey) }
    }

    private init() {
        let defaults = UserDefaults.standard
        avatarSize = NanoMuseAvatarSize.stored(defaults.string(forKey: Self.avatarSizeKey))
        headerModel = defaults.object(forKey: Self.headerModelKey) as? Bool ?? true
    }
}

// MARK: - Screen

/// 外观页的独有分区，主题、字号、语言和步骤统一沿用原生外观页。
struct NanoMuseAppearanceSections: View {
    @ObservedObject private var appearance = NanoMuseAppearance.shared
    @AppStorage("nanomuse.shell.enabled") private var shellEnabled = true
    @AppStorage("nanomuse.header.enabled") private var museHeader = true
    @State private var confirmWelcome = false

    var body: some View {
        Section {
            Picker(AppLocalized("Avatar size"), selection: $appearance.avatarSize) {
                ForEach(NanoMuseAvatarSize.allCases) { size in Text(size.label).tag(size) }
            }
            Toggle(AppLocalized("Show the model under the name"), isOn: $appearance.headerModel)
        } header: { Text(AppLocalized("Avatar")) }
          footer: { Text(AppLocalized("Choose the avatar size. The idle status can show the current model; tap it to switch.")) }
        Section {
            Toggle(AppLocalized("Home layout"), isOn: $shellEnabled)
            Toggle(AppLocalized("Face and name in the chat header"), isOn: $museHeader)
        } footer: {
            Text(AppLocalized("Home opens Chat, Tasks, Focus, Mosaic and Coach. Turn it off to open the conversation list."))
        }
        Section {
            Button(AppLocalized("Show the welcome again")) { confirmWelcome = true }
        } footer: {
            Text(AppLocalized("Brings back the first-run pages and the first conversation on the next new chat. Nothing is deleted; the agent keeps its name."))
        }
        .confirmationDialog(AppLocalized("Show the welcome again?"), isPresented: $confirmWelcome, titleVisibility: .visible) {
            Button(AppLocalized("Show it")) {
                NanoMuseFirstRun.reset()
                NanoMuseFirstConversation.shared.reset()
            }
            Button(AppLocalized("Cancel"), role: .cancel) {}
        }
    }
}
