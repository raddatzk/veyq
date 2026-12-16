import SwiftUI
import VeyqCore

/// What the account's Settings page asks of whoever holds its model (`uc.account.sessions`; ADR 0161 decision 2): each a call of core's
/// `AccountSettings`, so the page decides nothing. `AppModel` holds the real one; a debug build's `DevSettings` plays one.
@MainActor
protocol SettingsActions: AnyObject {
    func closeSettings()
    func renameDevice(_ label: String)
    /// Renames the device of session family `familyId` — any device the register names, every session of it (ADR 0148 D1).
    func renameFamily(_ familyId: String, _ label: String)
    func signOutFamily(_ familyId: String)
    func signOutOthers()
    func signOutAndRemoveKey(_ familyId: String)
    func removeSavedKey(_ deviceId: String)
    func removeEveryOtherSavedKey()
    /// Staying signed in at `level`; the outcome.
    func settingsStay(_ level: StaySignedIn) async -> TrustChange
    /// Back to the password trust with `password`; the outcome (a wrong one changes nothing).
    func settingsBackToPassword(_ password: String) async -> TrustChange
    func stopTrusting()
    func signOutHere()
    /// "Add a Device"'s "Show a Code": this device shows its code, the new device scans (ADR 0059 §1).
    func linkShow()
    /// "Add a Device"'s "Scan a Code": the new device shows its sign-in code, this device scans.
    func linkScan()
    /// "Storage on This Device" (ADR 0140 decision 10): the limit typed as `amount` in `unit`; core refuses what is no size.
    func setOfflineLimit(_ amount: String, _ unit: LimitUnit)
    func turnOfflineLimitOff()
    func clearOfflineCache()
    /// *Sync in the Background* (ADR 0153 decision 8) turned on or off for this account on this device.
    func setBackgroundSync(_ on: Bool)
    func unpinOffline(_ node: String)
    /// "Remove All Offline Content", asked first (core's `askingRemoveAll`), then `removeAllOffline` or the cancel.
    func askRemoveAllOffline()
    func cancelRemoveAllOffline()
    func removeAllOffline()
}

extension SettingsActions {
    func linkShow() {}
    func linkScan() {}
    func setOfflineLimit(_ amount: String, _ unit: LimitUnit) {}
    func turnOfflineLimitOff() {}
    func clearOfflineCache() {}
    func setBackgroundSync(_ on: Bool) {}
    func unpinOffline(_ node: String) {}
    func askRemoveAllOffline() {}
    func cancelRemoveAllOffline() {}
    func removeAllOffline() {}
}

/// A step the page asks to be confirmed first, as the web's `SessionsPanel` does: what it says and what it does.
private struct Confirm: Identifiable {
    let id = UUID()
    let title: String
    let message: String
    let action: String
    let run: @MainActor () -> Void
}

/// The account's Settings (`uc.account.sessions`): the address it signs in with, this device — its name, how it
/// stays signed in, "Stop Trusting This Device" —, every session of the account and the devices with a saved key, the
/// entry to "Add a Device" while the instance links devices, on iOS the system's page for the app's language, and
/// signing out. A grouped form, as the system's own settings; every row is core's state, every action a call of
/// `actions`. A session's actions are swipe actions and a context menu on iOS, a menu at its end on a Mac. The page
/// shows no secret (inbox #886): an address, device names and dates.
struct SettingsView: View {
    let state: AccountSettingsState
    let actions: SettingsActions
    /// The app's model, for this device's map services (ADR 0143 D2); nil where the page is played without one.
    var maps: AppModel? = nil
    /// The section a search result chose (`SettingsSection.id`, ADR 0146 decision 9): the page scrolls to it, then says
    /// `scrolled`.
    var scrollTo: String? = nil
    var scrolled: () -> Void = {}
    @Environment(\.openURL) private var openURL
    @State private var confirm: Confirm?
    @State private var renaming = false
    /// The rename's target: nil this device (`renameDevice`), else the family whose device is renamed (`renameFamily`).
    @State private var renamingFamily: AccountSettingsFamily?
    @State private var name = ""
    /// The account's flow open over the page (ADR 0148 decision 10), each a sheet of its own.
    @State private var flow: AccountFlow?
    /// Settings' Terms page open over the page (core's `SettingsSection.TERMS`).
    @State private var showingTerms = false
    /// Settings' Members open over the Mac's page (core's `SettingsSection.MEMBERS`).
    @State private var showingMembers = false
    /// Settings' Who's who open over the page on a Mac (core's `SettingsSection.WHOS_WHO`); iOS pushes it.
    @State private var showingWhosWho = false
    @State private var showingTrustReset = false
    /// Settings' Groups open over the page on a Mac (core's `SettingsSection.GROUPS`); iOS pushes it.
    @State private var showingGroups = false
    /// Settings' Group invitations open over the page on a Mac (core's `SettingsSection.GROUP_INVITATIONS`); iOS pushes it.
    @State private var showingInvitations = false
    @State private var askPassword = false
    @State private var password = ""
    @State private var trustSaid: String?
    /// The limit's free size field as typed, and its unit; set from core's field whenever that changes.
    @State private var limitAmount = ""
    @State private var limitUnit: LimitUnit = .gb

    var body: some View {
        ScrollViewReader { proxy in
            form
                .onChange(of: scrollTo, initial: true) { _, section in
                    guard let section else { return }
                    scrolled()
                    anchored = section
                    DispatchQueue.main.async { proxy.scrollTo(section, anchor: .top) }
                    // the sessions and the saved keys read after the page opened move what is below them: the section is
                    // scrolled to again as they arrive, for a moment
                    Task {
                        try? await Task.sleep(for: Self.anchorHold)
                        if anchored == section { anchored = nil }
                    }
                }
                .onChange(of: layoutKey) {
                    guard let anchored else { return }
                    DispatchQueue.main.async { proxy.scrollTo(anchored, anchor: .top) }
                }
        }
    }

    /// The section a search result chose, while what reads after the page opened may still move it.
    @State private var anchored: String?
    /// How long an anchored section is scrolled to again as the rows below it arrive: a layout's settle, no notice's.
    private static let anchorHold: Duration = .seconds(3)

    /// What the page reads after it opened, which changes its sections' heights.
    private var layoutKey: String {
        "\(state.families?.count ?? -1)|\(state.savedKeyDevices.count)|\(state.otherSavedKeys)|\(state.addDevice)|\(state.storage?.items.count ?? -1)"
    }

    /// The page's sections, each anchored by its `SettingsSection.id` (the search opens the page there).
    private var form: some View {
        Form {
            if let refusal = state.refusal {
                Section { Text(say(refusal)).foregroundStyle(Role.danger) }
            }
            // core's sections, whole and in their order (`AccountSettings.State.sections`, ADR 0154 decision 2: the web's
            // order, the apps' own sections beside their kin, Sign out last), each anchored by its `SettingsSection.id`
            ForEach(sections, id: \.self) { s in
                #if os(macOS)
                // a Mac's grouped Form scrolls to no id set on a Section (nor on a section's several): each section gets
                // an empty section's empty footer before it to land on (the macOS pass, 2026-11-28, #1431)
                Section {} footer: { Color.clear.frame(height: 0).accessibilityHidden(true).id(s.id) }
                section(s)
                #else
                section(s).id(s.id)
                #endif
            }
        }
        .formStyle(.grouped)
        // the presentations of the page go on the Form (src/mobile/CLAUDE.md: a section's are presented by none)
        .alert(confirm?.title ?? "", isPresented: Binding(get: { confirm != nil }, set: { if !$0 { confirm = nil } }), presenting: confirm) { c in
            Button(c.action, role: .destructive) { c.run() }
            Button(say(.signinCancel), role: .cancel) {}
        } message: { c in
            Text(c.message)
        }
        // the name goes into the field as the alert appears, never before presenting it: a Mac's alert keeps its text
        // field across presentations, and a value the binding already held when it was presented again never reached
        // that field, which showed empty (inbox #917); the change made once it shows is pushed into the live field.
        // Measured in a replica of this alert (2026-11-23, in-process, the alert answered by its Cancel): the name set
        // before presenting showed empty on every opening after the first, from the pencil and from a `Menu`'s item
        // alike; set here, each opening showed its device's name, switching between this device and another both ways
        .onChange(of: renaming) { _, open in
            guard open else { return }
            let label = renamingFamily?.label ?? state.device.label
            DispatchQueue.main.async { name = label }
        }
        .alert(say(.accountSettingsRename), isPresented: $renaming) {
            TextField(say(.accountSettingsRenamePlaceholder), text: $name)
            Button(say(.signinCancel), role: .cancel) { renamingFamily = nil }
            Button(say(.ok)) {
                if let family = renamingFamily, !family.current { actions.renameFamily(family.id, name) } else { actions.renameDevice(name) }
                renamingFamily = nil
            }
            .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
        } message: {
            Text(say(.accountSettingsRenameHint))
        }
        .alert(say(.managePasswordTrust), isPresented: $askPassword) {
            SecureField(say(.signinPassword), text: $password)
            Button(say(.signinCancel), role: .cancel) { password = "" }
            Button(say(.ok)) {
                let typed = password
                password = ""
                Task {
                    switch await actions.settingsBackToPassword(typed) {
                    case .done: trustSaid = nil
                    case .wrongPassword: trustSaid = say(.manageWrongPassword)
                    default: trustSaid = say(.trustFailed)
                    }
                }
            }
            .disabled(password.isEmpty)
        } message: {
            Text(say(.managePasswordTrustHint))
        }
        .alert(say(.accountSettingsStorageRemoveAll), isPresented: Binding(get: { state.askingRemoveAll }, set: { if !$0, state.askingRemoveAll { actions.cancelRemoveAllOffline() } })) {
            Button(say(.accountSettingsStorageRemoveAllConfirm), role: .destructive) { actions.removeAllOffline() }
            Button(say(.signinCancel), role: .cancel) { actions.cancelRemoveAllOffline() }
        } message: {
            Text(say(.accountSettingsStorageRemoveAllQuestion))
        }
        .task(id: limitKey) {
            guard let field = state.storage?.field else { return }
            limitAmount = field.amount
            limitUnit = field.unit
        }
        .overlay(alignment: .top) { if state.working { ProgressView().padding(8) } }
        .sheet(item: $flow) { f in
            if let model = maps { AccountFlowSheet(flow: f, model: model) }
        }
        .sheet(isPresented: $showingTrustReset) {
            if let model = maps {
                NavigationStack {
                    TrustResetView(model: model)
                        .toolbar { ToolbarItem(placement: .confirmationAction) { Button(say(.shareDone)) { showingTrustReset = false } } }
                }
                #if os(macOS)
                .frame(minWidth: 520, minHeight: 480)
                #endif
            }
        }
        .sheet(isPresented: $showingWhosWho) {
            if let model = maps {
                NavigationStack {
                    WhosWhoView(model: model)
                        .toolbar { ToolbarItem(placement: .confirmationAction) { Button(say(.shareDone)) { showingWhosWho = false } } }
                }
                #if os(macOS)
                .frame(minWidth: 520, minHeight: 480)
                #endif
            }
        }
        .sheet(isPresented: $showingMembers) {
            if let model = maps {
                NavigationStack {
                    MembersView(model: model)
                        .toolbar { ToolbarItem(placement: .confirmationAction) { Button(say(.shareDone)) { showingMembers = false } } }
                }
                #if os(macOS)
                .frame(minWidth: 520, minHeight: 480)
                #endif
            }
        }
        .sheet(isPresented: $showingGroups) {
            if let model = maps {
                NavigationStack {
                    GroupsView(model: model)
                        .toolbar { ToolbarItem(placement: .confirmationAction) { Button(say(.shareDone)) { showingGroups = false } } }
                }
                #if os(macOS)
                .frame(minWidth: 520, minHeight: 480)
                #endif
            }
        }
        .sheet(isPresented: $showingInvitations) {
            if let model = maps {
                NavigationStack {
                    GroupInvitationsView(model: model)
                        .toolbar { ToolbarItem(placement: .confirmationAction) { Button(say(.shareDone)) { showingInvitations = false } } }
                }
                #if os(macOS)
                .frame(minWidth: 520, minHeight: 480)
                #endif
            }
        }
        .sheet(isPresented: $showingTerms) {
            if let model = maps {
                NavigationStack {
                    TermsPageView(model: model)
                        .toolbar { ToolbarItem(placement: .confirmationAction) { Button(say(.shareDone)) { showingTerms = false } } }
                }
                #if os(macOS)
                .frame(minWidth: 520, minHeight: 480)
                #endif
            }
        }
    }

    /// The page's sections (core's): the maps' consent where this tenant's map services were built.
    private var sections: [SettingsSection] {
        state.sections(maps: maps?.mapsOffered ?? false)
    }

    /// Section `s` of the page. The account's flows (its address, password, security, profile, erase) open over the app's
    /// model; the page played without one (`DevSettings`) has none to open.
    @ViewBuilder private func section(_ s: SettingsSection) -> some View {
        switch s.entry {
        case .appearance: AppearanceSection()
        case .maps:
            if let maps { MapServicesSection(model: maps) }
        case .storage:
            storage
            backgroundSync
        case .sessions: sessions
        case .device: device
        case .savedKeys: savedKeys
        case .account: account
        case .email: if let model = maps { flowSection(.email, model) }
        case .password: if let model = maps { flowSection(.password, model) }
        case .addDevice:
            // ADR 0059 §1, offered while the instance links devices: both halves, so whichever device has a camera
            // scans — "Show a Code" (the new device scans) and, where this one has a camera, "Scan a Code"
            Section {
                Button { actions.linkShow() } label: { Label(say(.linkShow), systemImage: "qrcode") }
                    .disabled(state.working)
                if QrCamera.available {
                    Button { actions.linkScan() } label: { Label(say(.linkScan), systemImage: "qrcode.viewfinder") }
                        .disabled(state.working)
                }
            } header: {
                Text(say(.accountSettingsAddDevice))
            } footer: {
                Text(say(.accountSettingsAddDeviceSub) + " " + say(.linkIntro))
            }
        case .security:
            if let model = maps {
                flowSection(.security, model)
                kitSection
            }
        case .trustReset:
            // *Start a list over* (the web's `trust-reset`), offered while a list of the account is refused here
            if maps != nil {
                Section {
                    Button { showingTrustReset = true } label: { Label(say(.trustResetTitle), systemImage: "clock.arrow.circlepath") }
                        .accessibilityIdentifier("settings-trust-reset")
                } header: {
                    Text(say(.trustResetTitle))
                } footer: {
                    Text(say(.trustResetSub))
                }
            }
        case .profile: if let model = maps { flowSection(.profile, model) }
        case .erase: if let model = maps { flowSection(.erase, model) }
        case .members:
            // the open space's members and their roles (the web's tenant section `tenant-members`)
            if let model = maps {
                Section {
                    #if os(iOS)
                    NavigationLink { MembersView(model: model) } label: { Label(say(.membersTitle), systemImage: "person.2") }
                        .accessibilityIdentifier("settings-members")
                    #else
                    Button { showingMembers = true } label: { Label(say(.membersTitle), systemImage: "person.2") }
                        .accessibilityIdentifier("settings-members")
                    #endif
                } header: {
                    Text(say(.membersTitle))
                } footer: {
                    Text(say(.membersSub))
                }
            }
        case .whosWho:
            // every other member's key in the open space (the web's tenant section `tenant-people`, inbox #967)
            if let model = maps {
                Section {
                    #if os(iOS)
                    NavigationLink { WhosWhoView(model: model) } label: { Label(say(.whosWhoTitle), systemImage: "checkmark.seal") }
                        .accessibilityIdentifier("settings-whos-who")
                    #else
                    Button { showingWhosWho = true } label: { Label(say(.whosWhoTitle), systemImage: "checkmark.seal") }
                        .accessibilityIdentifier("settings-whos-who")
                    #endif
                } header: {
                    Text(say(.whosWhoTitle))
                } footer: {
                    Text(say(.whosWhoSub))
                }
            }
        case .terms:
            // the open space's terms and the operator section, an owner's to edit (uc.admin.tenant-terms)
            if maps != nil {
                Section {
                    Button { showingTerms = true } label: { Label(say(.termsSettingsTitle), systemImage: "doc.text") }
                        .accessibilityIdentifier("settings-terms")
                } header: {
                    Text(say(.termsSettingsTitle))
                } footer: {
                    Text(say(.termsEditorSub))
                }
            }
        case .groups:
            // the caller's groups in the open space (the web's `groups` category), each one's page behind its row
            if let model = maps {
                Section {
                    #if os(iOS)
                    NavigationLink { GroupsView(model: model) } label: { Label(say(.groupsTitle), systemImage: "person.3") }
                        .accessibilityIdentifier("settings-groups")
                    #else
                    Button { showingGroups = true } label: { Label(say(.groupsTitle), systemImage: "person.3") }
                        .accessibilityIdentifier("settings-groups")
                    #endif
                } header: {
                    Text(say(.groupsTitle))
                }
            }
        case .groupInvitations:
            // the groups the caller was asked to join (the web's `/invitations`)
            if let model = maps {
                Section {
                    #if os(iOS)
                    NavigationLink { GroupInvitationsView(model: model) } label: { Label(say(.invitationsTitle), systemImage: "envelope") }
                        .accessibilityIdentifier("settings-group-invitations")
                    #else
                    Button { showingInvitations = true } label: { Label(say(.invitationsTitle), systemImage: "envelope") }
                        .accessibilityIdentifier("settings-group-invitations")
                    #endif
                } header: {
                    Text(say(.invitationsTitle))
                } footer: {
                    Text(say(.invitationsSub))
                }
            }
        case .about:
            // the project's two links (ADR 0124 decisions 5 and 7), each opening the website in the browser, outside the app:
            // the one place this app asks for a donation (no banner while it goes through the App Store)
            Section {
                Button { if let url = URL(string: say(.projectSecurityUrl)) { openURL(url) } } label: {
                    Label(say(.projectSecurity), systemImage: "lock.shield")
                }
                .accessibilityIdentifier("settings-about-security")
                Button { if let url = URL(string: say(.projectDonateUrl)) { openURL(url) } } label: {
                    Label(say(.projectDonate), systemImage: "heart")
                }
                .accessibilityIdentifier("settings-about-donate")
                // which build this is (ADR 0165)
                LabeledContent(say(.aboutVersion, BuildStamp.family, BuildStamp.release), value: BuildStamp.commit)
                    .textSelection(.enabled)
                    .accessibilityIdentifier("settings-about-version")
            } header: {
                Text(say(.aboutTitle))
            } footer: {
                Text(say(.aboutSub))
            }
        case .signOut:
            Section {
                Button(role: .destructive) { actions.signOutHere() } label: {
                    Label(say(.drawerSignOut), systemImage: "rectangle.portrait.and.arrow.right")
                }
                .disabled(state.working)
            } footer: {
                Text(say(.accountSettingsSignOutHint))
            }
        }
    }

    /// Which Emergency Kit the account has (ADR 0157 decision 5): current, or a clearer one exists — what it does better,
    /// that the kit the person has keeps working, *Make a New Kit* —, or that it could not be read.
    @ViewBuilder
    private var kitSection: some View {
        if let kit = state.kit {
            Section {
                switch kit {
                case .older:
                    Text(say(.kitStatusOlder)).fontWeight(.semibold)
                    Text(say(KitStatus.companion.NEWS))
                    Text(say(.kitStatusKeepsWorking)).foregroundStyle(Role.muted)
                    Button { flow = .kit } label: { Label(AccountFlow.kit.action, systemImage: AccountFlow.kit.symbol) }
                        .disabled(state.working)
                        .accessibilityIdentifier("settings-kit-make")
                case .current: Text(say(.kitStatusCurrent))
                default: Text(say(.kitStatusUnreadable)).foregroundStyle(Role.muted)
                }
            } header: {
                Text(say(.kitStatusTitle))
            } footer: {
                Text(say(.kitStatusSub))
            }
        }
    }

    /// A section that opens one of the account's flows (ADR 0148 decision 10): its rubric, what it is for, the button.
    private func flowSection(_ f: AccountFlow, _ model: AppModel) -> some View {
        Section {
            Button(role: f == .erase ? .destructive : nil) { flow = f } label: { Label(f.action, systemImage: f.symbol) }
                .disabled(state.working)
        } header: {
            Text(f.title)
        } footer: {
            Text(f.sub)
        }
    }

    /// Opens the rename for this device (`family` nil) or for the device of `family`; the name is set once the alert shows.
    private func rename(_ family: AccountSettingsFamily?) {
        renamingFamily = family
        name = "" // the label is set once the alert shows (`onChange(of: renaming)`), so it is always a change (inbox #917)
        renaming = true
    }

    /// Core's free size field as one value: the field is set anew from it whenever core's changes.
    private var limitKey: String {
        guard let f = state.storage?.field else { return "" }
        return "\(f.amount)|\(f.unit.name)|\(f.off)"
    }

    private static func size(_ bytes: Int64) -> String { shownSize(bytes) }

    /// "Storage on This Device" (ADR 0140 decision 10), as the system's own storage pages show it: the limit (a free size
    /// with its unit, or Off), what the recently viewed content and the items available offline use and the volume's
    /// free space as values, each item available offline with its state and its removal, then "Clear Cache" and "Remove All
    /// Offline Content" (asked first). Where the device keeps no store of the account, only the reason core gives.
    @ViewBuilder
    private var storage: some View {
        if let storage = state.storage {
            Section {
                LabeledContent(say(.accountSettingsStorageLimit)) {
                    Text(storage.field.off ? say(.accountSettingsStorageLimitOff) : "\(storage.field.amount) \(say(storage.field.unit.word))")
                }
                HStack {
                    TextField(say(.accountSettingsStorageLimit), text: $limitAmount)
                        #if os(iOS)
                        .keyboardType(.decimalPad)
                        #endif
                        .labelsHidden()
                    Picker(say(.accountSettingsStorageLimit), selection: $limitUnit) {
                        ForEach([LimitUnit.mb, LimitUnit.gb], id: \.self) { u in Text(say(u.word)).tag(u) }
                    }
                    .pickerStyle(.segmented)
                    .labelsHidden()
                    .fixedSize()
                }
                Button(say(.accountSettingsStorageLimitSet)) { actions.setOfflineLimit(limitAmount, limitUnit) }
                    .disabled(state.working || limitAmount.trimmingCharacters(in: .whitespaces).isEmpty)
                if !storage.field.off {
                    Button(say(.accountSettingsStorageLimitOff)) { actions.turnOfflineLimitOff() }
                        .disabled(state.working)
                }
            } header: {
                Text(say(.accountSettingsStorage))
            } footer: {
                VStack(alignment: .leading, spacing: 4) {
                    Text(say(.accountSettingsStorageLimitHint))
                    if state.refusal == .accountSettingsStorageLimitInvalid {
                        Text(say(.accountSettingsStorageLimitInvalid)).foregroundStyle(Role.danger)
                    }
                }
            }
            Section {
                LabeledContent(say(.accountSettingsStorageAutomatic), value: Self.size(storage.automatic))
                LabeledContent(say(.accountSettingsStoragePinned), value: Self.size(storage.pinned))
                if let free = storage.free { LabeledContent(say(.accountSettingsStorageFree), value: Self.size(free.int64Value)) }
            }
            Section {
                if storage.items.isEmpty {
                    Text(say(.accountSettingsStorageItemsEmpty)).foregroundStyle(Role.muted)
                }
                ForEach(storage.items, id: \.node) { item in offlineRow(item) }
            } header: {
                Text(say(.accountSettingsStoragePinned))
            }
            Section {
                Button(say(.accountSettingsStorageClearCache)) { actions.clearOfflineCache() }
                    .disabled(state.working)
                Button(say(.accountSettingsStorageRemoveAll), role: .destructive) { actions.askRemoveAllOffline() }
                    .disabled(state.working)
            }
        } else if let why = state.storageUnavailable {
            Section(say(.accountSettingsStorage)) {
                Text(say(why)).foregroundStyle(Role.muted)
            }
        }
    }

    /// *Sync in the Background* (ADR 0153 decision 8): the core's switch where the account stays signed in at the login
    /// level, as the system's own settings show one — a toggle, what it does in the footer —; where the core says why it is
    /// missing (the presence level, the password), that line instead. Nothing on a Mac, which the core gives neither.
    @ViewBuilder
    private var backgroundSync: some View {
        if let on = state.backgroundSync {
            Section {
                Toggle(isOn: Binding(get: { on.boolValue }, set: { actions.setBackgroundSync($0) })) {
                    Label(say(.accountSettingsBackgroundSync), systemImage: "arrow.triangle.2.circlepath")
                }
                .disabled(state.working)
            } footer: {
                Text(say(.accountSettingsBackgroundSyncHint))
            }
        } else if let why = state.backgroundSyncMissing {
            Section {
                Text(say(why)).foregroundStyle(Role.muted)
            }
        }
    }

    /// One item available offline: its name (core's, from the tree the app holds), its state and size, its removal — a
    /// swipe action and a context menu on iOS, a button at its end on a Mac (as a saved key's row).
    private func offlineRow(_ item: OfflineItem) -> some View {
        let node = item.node
        return HStack {
            VStack(alignment: .leading, spacing: 3) {
                Label(say(notice: item.title), systemImage: Names.kindSymbol(item.kind))
                Text(joinedLine([item.said.map { say(notice: $0) }, Self.size(item.bytes)].compactMap { $0 }))
                    .font(.footnote).foregroundStyle(Role.muted)
            }
            #if os(macOS)
            Spacer()
            Button(role: .destructive) { actions.unpinOffline(node) } label: { Image(systemName: "trash") }
                .buttonStyle(.borderless)
                .accessibilityLabel(say(.accountSettingsStorageRemoveItem))
                .help(say(.accountSettingsStorageRemoveItem))
                .disabled(state.working)
            #endif
        }
        #if os(iOS)
        .swipeActions(edge: .trailing) {
            Button(role: .destructive) { actions.unpinOffline(node) } label: {
                Label(say(.accountSettingsStorageRemoveItem), systemImage: "trash")
            }
            .disabled(state.working)
        }
        .contextMenu {
            Button(role: .destructive) { actions.unpinOffline(node) } label: {
                Label(say(.accountSettingsStorageRemoveItem), systemImage: "trash")
            }
        }
        #endif
    }

    private var account: some View {
        Section(say(.accountSettingsAccount)) {
            VStack(alignment: .leading, spacing: 4) {
                Label(state.email, systemImage: "at")
                if let confirmed = state.emailConfirmed {
                    Text(say(confirmed.boolValue ? .accountSettingsEmailConfirmed : .accountSettingsEmailUnconfirmed))
                        .font(.footnote).foregroundStyle(Role.muted)
                }
            }
        }
    }

    private var device: some View {
        let trust = state.device.trust
        return Section {
            HStack {
                Label(state.device.label, systemImage: Self.deviceSymbol).fontWeight(.semibold)
                Spacer()
                Button {
                    rename(nil)
                } label: {
                    Image(systemName: "pencil")
                }
                .buttonStyle(.borderless)
                .accessibilityLabel(say(.accountSettingsRename))
                .help(say(.accountSettingsRename))
                .disabled(state.working)
            }
            // how it stays signed in: the changes "Manage Servers" offers, the same core state (D2); a device a password
            // change left without trust is offered each level and the password trust (inbox #1009)
            ForEach(Array(TrustWords.changes(trust.method, trust.level, trust.levels).enumerated()), id: \.offset) { _, change in
                if let change {
                    Button {
                        Task { trustSaid = await actions.settingsStay(change) == .failed ? say(.trustFailed) : nil }
                    } label: {
                        Label(TrustWords.level(change).title, systemImage: TrustWords.symbol(change))
                    }
                } else {
                    Button { askPassword = true } label: { Label(say(.managePasswordTrust), systemImage: "key") }
                }
            }
            .disabled(state.working)
            if trust.method != nil {
                Button(role: .destructive) {
                    confirm = Confirm(
                        title: say(.accountSettingsUntrustConfirmTitle), message: say(.accountSettingsUntrustConfirm),
                        action: say(.manageForgetDevice), run: { [actions] in actions.stopTrusting() })
                } label: {
                    Label(say(.manageForgetDevice), systemImage: "lock.slash")
                }
                .disabled(state.working)
            }
        } header: {
            Text(say(.accountSettingsThisDevice))
        } footer: {
            VStack(alignment: .leading, spacing: 4) {
                Text(trust.method.map { TrustWords.trusted($0, trust.level) } ?? say(.accountSettingsDeviceUntrusted))
                if let trustSaid { Text(trustSaid).foregroundStyle(Role.danger) }
            }
        }
    }

    private static var deviceSymbol: String {
        #if os(macOS)
        "laptopcomputer"
        #else
        UIDevice.current.userInterfaceIdiom == .pad ? "ipad" : "iphone"
        #endif
    }

    private var sessions: some View {
        Section {
            if let why = state.registerRefusal {
                Text(say(why)).font(.footnote).foregroundStyle(Role.danger)
                // the web's `TrustResetLink`: the one way back from a refused list (ADR 0028 decision 7)
                if maps != nil {
                    Button(say(.trustResetLink)) { showingTrustReset = true }.accessibilityIdentifier("register-trust-reset")
                }
            }
            if let families = state.families {
                if families.isEmpty {
                    Text(say(.accountSettingsSessionsEmpty)).foregroundStyle(Role.muted)
                }
                ForEach(families, id: \.id) { f in familyRow(f) }
                if state.hasOthers {
                    Button(role: .destructive) {
                        confirm = Confirm(
                            title: say(.accountSettingsRevokeOthers), message: say(.accountSettingsRevokeOthersConfirm),
                            action: say(.accountSettingsRevokeOthers), run: { [actions] in actions.signOutOthers() })
                    } label: {
                        Label(say(.accountSettingsRevokeOthers), systemImage: "rectangle.portrait.and.arrow.right")
                    }
                    .disabled(state.working)
                }
            } else if state.refusal == nil {
                Text(say(.accountSettingsSessionsLoading)).foregroundStyle(Role.muted)
            }
        } header: {
            Text(say(.accountSettingsSessions))
        } footer: {
            Text(say(.accountSettingsSessionsSub))
        }
    }

    /// One session: its device's name (or what it is, where the register names none), its dates, its actions.
    private func familyRow(_ f: AccountSettingsFamily) -> some View {
        let name = f.label ?? say(f.current ? .accountSettingsThisDevice : .accountSettingsOtherDevice)
        let dates = [
            f.lastUsedAt.map { say(.accountSettingsLastUsed, Self.moment($0)) },
            f.createdAt.map { say(.accountSettingsSignedIn, Self.moment($0)) },
        ].compactMap { $0 }
        return HStack(alignment: .firstTextBaseline) {
            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 8) {
                    Text(name).fontWeight(f.current ? .semibold : .regular)
                    if f.current {
                        Text(say(.accountSettingsCurrent))
                            .font(.caption.weight(.semibold))
                            .padding(.horizontal, 8).padding(.vertical, 2)
                            .background(Role.accentSoft, in: Capsule())
                            .foregroundStyle(Role.accent)
                    }
                }
                if !dates.isEmpty { Text(joinedLine(dates)).font(.footnote).foregroundStyle(Role.muted) }
            }
            #if os(macOS)
            Spacer()
            Menu { familyActions(f) } label: { Image(systemName: "ellipsis.circle") }
                .menuStyle(.button).buttonStyle(.borderless).fixedSize()
                .accessibilityLabel(say(f.current ? .accountSettingsRevokeSelf : .accountSettingsRevoke))
                .disabled(state.working)
            #endif
        }
        #if os(iOS)
        .swipeActions(edge: .trailing) { familyActions(f).disabled(state.working) }
        .contextMenu { familyActions(f) }
        #endif
    }

    @ViewBuilder
    private func familyActions(_ f: AccountSettingsFamily) -> some View {
        let id = f.id
        // the web's `renameDeviceOfFamily`: only a device the register names (core writes nothing for another)
        if f.label != nil {
            Button { rename(f) } label: { Label(say(.accountSettingsRename), systemImage: "pencil") }
        }
        if f.current {
            Button(role: .destructive) {
                confirm = Confirm(
                    title: say(.accountSettingsRevokeSelf), message: say(.accountSettingsRevokeSelfConfirm),
                    action: say(.accountSettingsRevokeSelf), run: { [actions] in actions.signOutFamily(id) })
            } label: {
                Label(say(.accountSettingsRevokeSelf), systemImage: "rectangle.portrait.and.arrow.right")
            }
        } else {
            Button(role: .destructive) {
                confirm = Confirm(
                    title: say(.accountSettingsRevoke), message: say(.accountSettingsRevokeConfirm),
                    action: say(.accountSettingsRevoke), run: { [actions] in actions.signOutFamily(id) })
            } label: {
                Label(say(.accountSettingsRevoke), systemImage: "rectangle.portrait.and.arrow.right")
            }
            if f.removesKey {
                Button(role: .destructive) {
                    confirm = Confirm(
                        title: say(.accountSettingsEscalate), message: say(.accountSettingsEscalateConfirm),
                        action: say(.accountSettingsEscalateAccept), run: { [actions] in actions.signOutAndRemoveKey(id) })
                } label: {
                    Label(say(.accountSettingsEscalate), systemImage: "key.slash")
                }
            }
        }
    }

    @ViewBuilder
    private var savedKeys: some View {
        if !state.savedKeyDevices.isEmpty || state.otherSavedKeys {
            Section {
                ForEach(state.savedKeyDevices, id: \.deviceId) { d in
                    let id = d.deviceId
                    let ask = {
                        confirm = Confirm(
                            title: say(.accountSettingsRemoveKey), message: say(.accountSettingsRemoveKeyConfirm, d.label),
                            action: say(.accountSettingsRemoveKey), run: { [actions] in actions.removeSavedKey(id) })
                    }
                    HStack {
                        VStack(alignment: .leading, spacing: 3) {
                            Label(d.label, systemImage: "key")
                            Text(say(.accountSettingsSavedKeyRow)).font(.footnote).foregroundStyle(Role.muted)
                        }
                        Spacer()
                        Button(role: .destructive, action: ask) { Image(systemName: "trash") }
                            .buttonStyle(.borderless)
                            .accessibilityLabel(say(.accountSettingsRemoveKey))
                            .help(say(.accountSettingsRemoveKey))
                            .disabled(state.working)
                    }
                }
                if state.otherSavedKeys {
                    Button(role: .destructive) {
                        confirm = Confirm(
                            title: say(.accountSettingsRemoveOtherKeys), message: say(.accountSettingsRemoveOtherKeysConfirm),
                            action: say(.accountSettingsRemoveOtherKeys), run: { [actions] in actions.removeEveryOtherSavedKey() })
                    } label: {
                        Label(say(.accountSettingsRemoveOtherKeys), systemImage: "key.slash")
                    }
                    .disabled(state.working)
                }
            } header: {
                Text(say(.accountSettingsSavedKeys))
            } footer: {
                VStack(alignment: .leading, spacing: 4) {
                    Text(say(.accountSettingsSavedKeysSub))
                    Text(say(.accountSettingsSavedKeysHint))
                }
            }
        }
    }

    /// A moment the server gave, as the web writes a date and time (core's `Shown.moment`).
    private static func moment(_ epochMs: KotlinLong) -> String { shownMoment(epochMs.int64Value) }
}

/// The page in its window: a navigation stack with its title and Done (iOS, a sheet over the shell), or the content of
/// the app's Settings window (macOS, `Settings { }`, which opens it on ⌘, and the drawer's Settings).
struct SettingsPage: View {
    @Bindable var model: AppModel
    #if os(macOS)
    @Environment(\.dismissWindow) private var dismissWindow
    /// Whether this showing of the window has had its page: the close empties the page after the view left, so SwiftUI
    /// delivers that change on the next open, before `openSettings` filled it — which dismissed the window it had just
    /// opened (the sidebar's Settings and ⌘, did nothing the first time after a close; the macOS pass, 2026-11-28, #1431)
    @State private var hadPage = false
    #endif

    var body: some View {
        Group {
            if let state = model.settings {
                #if os(macOS)
                SettingsView(state: state, actions: model, maps: model, scrollTo: model.settingsAnchor) { model.settingsAnchor = nil }
                #else
                NavigationStack {
                    SettingsView(state: state, actions: model, maps: model, scrollTo: model.settingsAnchor) { model.settingsAnchor = nil }
                        .navigationTitle(say(.drawerSettings))
                        .toolbar {
                            ToolbarItem(placement: .confirmationAction) { Button(say(.shareDone)) { model.closeSettings() } }
                        }
                }
                #endif
            } else {
                ContentUnavailableView(say(.drawerSettings), systemImage: "gearshape")
            }
        }
        // "Add a Device"'s ceremony, over the page (ADR 0059)
        .deviceLinkSheet(model)
        // Sign out, Stop trusting, Remove all offline content asked first while writes made offline wait
        .modifier(LossAsking(model: model, here: model.settings != nil))
        .tint(Role.accent)
        #if os(macOS)
        // as wide as the widest sheet over it (520: Terms, Invitations, Add a Device) and a margin: the window took its
        // minimum, and a 520 sheet in a 480 window was cut at both edges (the macOS pass, 2026-11-28, #1431)
        .frame(minWidth: 560, idealWidth: 560, minHeight: 520)
        .onAppear { model.openSettings() }
        .onDisappear { hadPage = false; model.closeSettings() }
        // the page went while the window shows (an erasure, a sign-out from it): the window goes with it, never an empty
        // "Settings" left over the sign-in (the macOS pass, 2026-11-19); opened while signed out it shows the placeholder
        .onChange(of: model.settings == nil, initial: true) { _, gone in
            if !gone { hadPage = true } else if hadPage { hadPage = false; dismissWindow() }
        }
        #endif
    }
}
