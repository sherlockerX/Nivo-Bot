//
//  NanoMuseSettings.swift
//  nanoMuse
//
//  Settings as Muse cards, in Android's order: the model, the agent, the
//  phone, the app, about. Reached from the drawer, the ••• menus and the
//  agent page; the classic layout's Settings sheet has it as its first row.
//  Also the "All routines" page. Android: ui/settings/SettingsScreen.kt.
//

import SwiftUI
import UIKit

// MARK: - Settings home

/// 设置首页采用系统分组列表，模型摘要保留独立卡片。
struct NanoMuseSettingsHomeView: View {
    var onAllSettings: (() -> Void)? = nil
    var showsCloseButton = false
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var store = ProviderConfigStore.shared
    @State private var showsAppearance = false

    var body: some View {
        List {
            Section {
                modelCard
                    .listRowInsets(EdgeInsets())
                    .listRowBackground(Color.clear)
                NavigationLink(AppLocalized("Manage Providers")) { ProviderInstancesView() }
                NavigationLink(AppLocalized("Token Usage")) { UsageStatsView() }
            }
            Section {
                NavigationLink(AppLocalized("Soul")) { SoulSettingsView() }
                NavigationLink(AppLocalized("Avatar")) { NanoMuseAvatarStudioView(embedded: true) }
                NavigationLink(AppLocalized("Memory")) { MemoryManagementView() }
                NavigationLink(AppLocalized("System files")) { NanoMuseSystemFilesView() }
                NavigationLink(AppLocalized("Skills")) { SkillsManagementView() }
                NavigationLink(AppLocalized("Connectors")) { NanoMuseConnectorsView() }
                NavigationLink { NanoMuseHandsView() } label: {
                    HStack {
                        Text(AppLocalized("Hands"))
                        Spacer()
                        Text(AppLocalized("Not on iPhone")).foregroundStyle(.secondary)
                    }
                }
                NavigationLink(AppLocalized("Environment Variables")) { EnvironmentVariablesView() }
            }
            Section {
                NavigationLink(AppLocalized("Permissions")) { OffloadPermissionSettingsView() }
                NavigationLink(AppLocalized("Background & notifications")) { NanoMuseBackgroundView() }
                NavigationLink(AppLocalized("Storage")) { StorageManagementView() }
                NavigationLink(AppLocalized("Shared Folders")) { SharedFoldersSettingsView() }
                NavigationLink(AppLocalized("Mount External Folders")) { MountedFoldersSettingsView() }
                NavigationLink(AppLocalized("Backup & Restore")) { BackupAndRestoreView() }
            }
            Section {
                Button { showsAppearance = true } label: {
                    HStack {
                        Text(AppLocalized("Appearance")).foregroundStyle(.primary)
                        Spacer()
                        Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                    }
                }
                NavigationLink(AppLocalized("Network")) { NanoMuseNetworkView() }
                NavigationLink(AppLocalized("Logs")) { LogManagementView() }
                NavigationLink(AppLocalized("Developer options")) { NanoMuseDeveloperSettingsView() }
            }
            Section {
                NavigationLink(AppLocalized("About Nivo Bot")) { AboutView() }
                if let onAllSettings { Button(AppLocalized("All settings"), action: onAllSettings) }
            }
        }
        .listStyle(.insetGrouped)
        .navigationTitle(AppLocalized("Settings"))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if showsCloseButton {
                ToolbarItem(placement: .confirmationAction) {
                    Button(AppLocalized("Done")) { dismiss() }
                }
            }
        }
        .navigationDestination(isPresented: $showsAppearance) { AppearanceSettingsView() }
        .onAppear {
            guard UserDefaults.standard.string(forKey: "pendingSettingsReopen") == "appearance" else { return }
            UserDefaults.standard.removeObject(forKey: "pendingSettingsReopen")
            showsAppearance = true
        }
    }

    private var chatLine: String? {
        _ = store.modelGroups
        _ = store.instances
        return NanoMuseModelSlots.line(.chat)
    }

    private var modelCard: some View {
        NanoMuseCard {
            NavigationLink { NanoMuseModelsView() } label: {
                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(AppLocalized("Models")).font(.headline).foregroundStyle(.primary)
                        Text(chatLine ?? AppLocalized("Add a provider and pick its models"))
                            .font(.footnote).foregroundStyle(.secondary).lineLimit(2)
                    }
                    Spacer(minLength: 8)
                    Text(AppLocalized("Change")).font(.subheadline.weight(.semibold))
                        .foregroundStyle(NanoMuseTones.action)
                }
                .padding(16).contentShape(Rectangle())
            }.buttonStyle(.plain)
        }
    }
}

/// 布局诊断单独收在开发者选项，普通外观设置不展示调试工具。
struct NanoMuseDeveloperSettingsView: View {
    var body: some View {
        List {
            Section {
                NavigationLink(AppLocalized("Composer check")) { NanoMuseComposerCheckView() }
            }
        }
        .listStyle(.insetGrouped)
        .navigationTitle(AppLocalized("Developer options"))
        .navigationBarTitleDisplayMode(.inline)
    }
}

// MARK: - Links

/// The project's public pages.
enum NanoMuseLinks {
    /// The policy on the site (docs/privacy.md is its source), as Android's PRIVACY_URL.
    static let privacy = NivoProduct.privacy
    /// The own-key guide on the site (docs/own-key.md), when the relay sent no address of its own (Android's OWN_KEY_DOCS).
    static let ownKeyDocs = NivoProduct.modelGuide.absoluteString


}

extension NanoMuseFirstRun {
    /// 清除首次使用引导状态，保留已配置的提供商。
    static func reset() {
        for key in ["nanomuse.setup.done", "nanomuse.setup.source_chosen", NanoMuseFirstRun.notificationsKey] { UserDefaults.standard.removeObject(forKey: key) }
    }
}

// MARK: - All routines

/// Every routine on this phone, the goal check-ins and the feed's included: on/off, edit, run now.
struct NanoMuseRoutinesView: View {
    @ObservedObject private var scheduler = NanoMuseScheduler.shared
    @ObservedObject private var goals = NanoMuseGoalStore.shared
    @State private var editing: NanoMuseRoutine?
    @State private var history: NanoMuseRoutine?
    @Environment(\.openURL) private var openURL

    var body: some View {
        List {
            Section {
                Text(AppLocalized("A routine is a message the agent sends itself at a set time, in its own conversation. On the iPhone it runs only while the app is open: when it comes due while the app is asleep, the phone shows a reminder, and the run happens as soon as you open the app. Nothing runs in the background."))
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
            if scheduler.routines.isEmpty {
                Section {
                    Text(AppLocalized("Nothing scheduled yet."))
                        .foregroundStyle(.secondary)
                }
            } else {
                Section(AppLocalized("Routines")) {
                    ForEach(scheduler.routines) { routine in
                        routineRow(routine)
                    }
                }
            }
            Section {
                Button {
                    editing = NanoMuseRoutine(label: "", prompt: "", hour: 9, minute: 0)
                } label: {
                    Label(AppLocalized("New routine"), systemImage: "plus")
                }
                Button {
                    scheduler.requestNotificationPermission()
                } label: {
                    Label(AppLocalized("Allow reminders"), systemImage: "bell")
                }
                NavigationLink { NivoRoutineQuietHoursView() } label: {
                    Label(AppLocalized("Quiet hours"), systemImage: "moon")
                }
                Button {
                    if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                } label: {
                    Label(AppLocalized("Background App Refresh in iOS Settings"), systemImage: "arrow.clockwise")
                }
            } footer: {
                Text(AppLocalized("Reminders need notification permission. With Background App Refresh on, iOS can wake the app for a moment around the due time to post the reminder; the routine itself still waits for you to open the app."))
            }
        }
        .navigationTitle(AppLocalized("Scheduled tasks"))
        .navigationBarTitleDisplayMode(.inline)
        .sheet(item: $editing) { routine in
            NanoMuseRoutineEditor(routine: routine)
        }
        .sheet(item: $history) { routine in NivoRoutineHistoryView(routineID: routine.id) }
        .alert(AppLocalized("Could not save"), isPresented: Binding(
            get: { scheduler.persistenceError != nil }, set: { if !$0 { scheduler.clearPersistenceError() } }
        )) {
            Button(AppLocalized("OK")) { scheduler.clearPersistenceError() }
        } message: { Text(scheduler.persistenceError ?? "") }
    }

    private func label(for routine: NanoMuseRoutine) -> String {
        if let goalId = routine.goalId, let goal = goals.goal(id: goalId) {
            return String(format: AppLocalized("Check-in: %@"), goal.title)
        }
        return routine.label.isEmpty ? AppLocalized("Routine") : routine.label
    }

    private func routineRow(_ routine: NanoMuseRoutine) -> some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 3) {
                Text(label(for: routine)).font(.body.weight(.medium))
                Text(routine.enabled ? routine.cadence : AppLocalized("Off")).font(.caption).foregroundStyle(.secondary)
                if let next = routine.nextDue(after: Date()), routine.enabled {
                    Text(String(format: AppLocalized("next %@"), NanoMuseDay.relative(next))).font(.caption2).foregroundStyle(NanoMuseTones.muted)
                }
                if routine.pendingRun != nil {
                    Text(AppLocalized("Queued")).font(.caption).foregroundStyle(NanoMuseTones.action)
                } else if let last = routine.runs.first, ["running", "interrupted"].contains(last.status ?? "") {
                    Text(AppLocalized(last.status == "running" ? "Running" : "Interrupted"))
                        .font(.caption2).foregroundStyle(.secondary)
                } else if let last = routine.runs.first {
                    Text(String(format: last.ok ? AppLocalized("last run %@") : AppLocalized("last run %@, failed"), NanoMuseDay.relative(last.at)))
                        .font(.caption2).foregroundStyle(NanoMuseTones.muted)
                }
            }
            Spacer()
            if scheduler.running.contains(routine.id) || routine.pendingRun != nil {
                ProgressView()
            } else {
                Toggle("", isOn: Binding(get: { routine.enabled }, set: { scheduler.setEnabled(routine.id, $0) }))
                    .labelsHidden()
                    .tint(NanoMuseTones.action)
                    .accessibilityLabel(Text(label(for: routine)))
            }
        }
        .contentShape(Rectangle())
        .onTapGesture {
            if scheduler.running.contains(routine.id) || routine.pendingRun != nil { history = routine }
            else { editing = routine }
        }
        .contextMenu {
            Button { history = routine } label: { Label(AppLocalized("Run records"), systemImage: "clock.arrow.circlepath") }
            Button { editing = routine } label: { Label(AppLocalized("Edit"), systemImage: "pencil") }
                .disabled(scheduler.running.contains(routine.id) || routine.pendingRun != nil)
        }
        .swipeActions(edge: .trailing) {
            Button(role: .destructive) { scheduler.delete(routine.id) } label: { Label(AppLocalized("Delete"), systemImage: "trash") }
            Button { Task { @MainActor in await scheduler.run(routine.id) } } label: { Label(AppLocalized("Run now"), systemImage: "play") }
                .tint(NanoMuseTones.action)
                .disabled(scheduler.running.contains(routine.id) || routine.pendingRun != nil)
        }
        .swipeActions(edge: .leading) {
            Button { history = routine } label: { Label(AppLocalized("Run records"), systemImage: "clock.arrow.circlepath") }
        }
    }
}
