import SwiftUI
import VeyqCore

/// Expenses' UI as it registers into the core UI (ADR 0154 decision 3; the web's `registerExpenses`): a Pot's page — its
/// currency, cover and copy in core's header, its Entries, Overview and Settings (`PotScreen`), a link's Pot —, its own
/// list of Pots and New pot.
@MainActor
enum ExpensesUi {
    /// Expenses' Pot: its currency under its name, its cover and copy while Expenses is on, its ZIP, and its trash (core's
    /// `PotModel.headerActions`, ADR 0163 decision 3: to every reader once the Pot is read).
    private static let pot = KindPage(header: { node, model in
        guard let state = model.expenses.pot, state.ref.nodeId == node.nodeId, let view = state.view else { return nil }
        let ref = state.ref
        // the Pot's own entries of core's plan, whole, each worded by the Pot
        let actions: [OwnAction] = model.expenses.headerActions().compactMap { a in
            let label = model.expenses.label(a) ?? a.name
            switch a.entry {
            case .trash:
                return OwnAction(id: a, label: label, systemImage: "arrow.up.trash") { model.expenses.openTrash() }
            // core's own entries, or another page's: never a Pot's (`PotModel.headerActions` holds none of these)
            case .favorite, .share, .rename, .move, .theCopy, .cover, .download, .offline, .report, .delete_, .upload, .music, .banner,
                 .replace, .send, .openOwnPage, .reportShared:
                return nil
            }
        }
        return HeaderContribution(
            subtitle: view.subtitle.map { say(notice: $0) },
            // a cover and a copy write: core offers them where Expenses is on (the web's `canCopy`, `expensesRights`)
            facts: AppKinds.Facts(canWrite: view.canWrite, hasContent: true),
            download: { await model.expenses.downloadPot(ref, to: $0) },
            actions: actions
        )
    }, body: { ref, key, model in AnyView(PotScreen(model: model, ref: ref, tab: key)) }, guest: { page, _, model in
        guard page is PotGuest.Pot else { return AnyView(EmptyView()) }
        return AnyView(GuestPotView(model: model, ref: .guest(page.node, .expenses)))
    // a link's Pot has no core header: its trash on the link's bar, to every reader (a READ guest's without Restore)
    }, guestActions: { page, _, model in AnyView(GuestPotTrashAction(model: model, page: page)) })

    static func register(_ registry: Registry.Type) {
        registry.kind(pot, PotSession.companion.KIND)
        registry.application(ApplicationUi(
            id: .expenses,
            list: { model, _ in AnyView(ExpensesList(model: model)) },
            // New pot at the shell's place now (`NewPotSheet`), the web's `createDialog` of a Pot
            creates: [.pot: { model, _, _ in AnyView(NewPotSheet(model: model)) }],
            holding: { ExpensesHolding($0) }
        ))
    }
}

/// Expenses' own list (its Pots); its New is the drawer's (core's `LevelPlan`: an application's list offers none).
struct ExpensesList: View {
    @Bindable var model: AppModel

    var body: some View {
        ArrangedListView(model: model, list: model.applicationList(.expenses), onOpen: model.open, key: "app:\(ApplicationId.expenses)")
            .navigationTitle(Names.application(.expenses))
    }
}

/// A Pot of a link: the member's Pot page over the guest's Pot (the app model reads and writes through it while it shows),
/// its Entries, Overview and — where the core offers them (`PotView.settingsOffered`: a guest who writes, #1035) —
/// Settings as a segmented control of its own; the guest's screen has no bar.
private struct GuestPotView: View {
    @Bindable var model: AppModel
    let ref: ObjectRef
    @State private var chosen = "expenses.entries"

    /// The places offered now: Settings once the core offers them.
    private var places: [String] {
        let settings = model.expenses.pot.map { $0.ref == ref && $0.view?.settingsOffered == true } ?? false
        return ["expenses.entries", "expenses.overview"] + (settings ? ["expenses.settings"] : [])
    }

    private func word(_ key: String) -> String {
        switch key {
        case "expenses.overview": say(.tabExpensesOverview)
        case "expenses.settings": say(.tabExpensesSettings)
        default: say(.tabExpensesEntries)
        }
    }

    var body: some View {
        let place = places.contains(chosen) ? chosen : "expenses.entries"
        VStack(spacing: 0) {
            Picker(say(.tabExpensesEntries), selection: $chosen) {
                ForEach(places, id: \.self) { Text(word($0)).tag($0) }
            }
            .pickerStyle(.segmented)
            .labelsHidden()
            .padding()
            PotScreen(model: model, ref: ref, tab: place)
        }
    }
}

/// A link's Pot's trash on the link's bar (core's `PotModel.headerActions`' TRASH), as the member's header offers it.
private struct GuestPotTrashAction: View {
    @Bindable var model: AppModel
    let page: GuestPage

    var body: some View {
        // the Pot's state read here, so the action appears once the Pot is read
        if let p = page as? PotGuest.Pot, model.expenses.pot?.view != nil, p.model.headerActions.contains(HeaderAction.trash) {
            Button { model.expenses.openTrash() } label: {
                Label(p.model.label(id: .trash).map { say($0) } ?? "", systemImage: "arrow.up.trash")
            }
            .accessibilityIdentifier("guest-pot-trash")
        }
    }
}
