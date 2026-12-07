import SwiftUI
import VeyqCore

/// A Pot's trash (core's `PotTrash`, ADR 0163 decision 4), held by the app's model while the Pot it follows is open: its
/// state on the main actor. A restore runs in a task of its own, so it finishes though the sheet closed meanwhile.
@MainActor
@Observable
final class PotTrashHeld: Identifiable {
    let trash: PotTrash
    @ObservationIgnored let state: CoreState<PotTrash.State>

    init(trash: PotTrash) {
        self.trash = trash
        state = CoreState({ trash.current }) { changed in ApplePlatform.shared.watch(flow: trash.state) { @Sendable _ in changed() } }
    }

    /// Deleted entry `entryId` restored from its row (core's `PotTrash.restore`): it leaves once the Pot read it after the write.
    func restore(_ entryId: String) {
        let trash = trash
        Task { _ = try? await trash.restore(entryId: entryId) }
    }

    func close() { state.stop() }
}

/// A Pot's trash (ADR 0163 decision 4; the web's `PotTrashPanel`), drawn from core's `PotTrash` as the sheet the header's
/// Trash opens: its deleted entries newest deleted first, each with its line and amount, the day it was deleted and until
/// which day it can be restored — or that it no longer can (days, not moments: cr-object-trash decision 5e). *Restore* sits
/// on the row where core offers it (a writer, within the window); a `READ` guest sees the rows without it. It erases
/// nothing: no *Delete forever*. Tapping a row opens the entry with its history (`DeletedEntrySheet`).
struct PotTrashSheet: View {
    @Bindable var model: AppModel
    let held: PotTrashHeld
    @Environment(\.dismiss) private var dismiss
    @State private var viewing: PotTrash.Row?

    private var st: PotTrash.State { held.state.value }

    var body: some View {
        let view = model.expenses.pot?.view
        NavigationStack {
            List {
                Section {
                    Text(say(st.hint)).font(.subheadline).foregroundStyle(Role.muted).listRowBackground(Color.clear)
                }
                if st.failed {
                    Text(say(.trashLoadFailed)).foregroundStyle(Role.danger)
                } else if let rows = st.rows, let view {
                    if rows.isEmpty {
                        Text(say(.trashEmpty)).foregroundStyle(Role.muted)
                    } else {
                        ForEach(rows, id: \.id) { row in rowView(row, view) }
                    }
                } else {
                    ProgressView().frame(maxWidth: .infinity)
                }
            }
            .navigationTitle(say(.trashTitle))
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button(say(.shareDone)) { dismiss() } } }
            .sheet(item: $viewing) { row in
                if let view = model.expenses.pot?.view { DeletedEntrySheet(model: model, view: view, row: row.entry.row, expired: row.expired) }
            }
        }
        .tint(Role.accent)
        .sheetFrame(minWidth: 480, minHeight: 440)
    }

    @ViewBuilder private func rowView(_ row: PotTrash.Row, _ view: PotView) -> some View {
        let e = row.entry.row
        VStack(alignment: .leading, spacing: 4) {
            HStack(alignment: .firstTextBaseline) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(e.title ?? say(.potTransfer)).fontWeight(.semibold)
                    Text(pieceLine(row.entry.line)).font(.caption).foregroundStyle(Role.muted)
                }
                Spacer()
                if let amount = e.amount { Text(money(amount.int64Value, view.currency, view.minorUnits)).fontWeight(.semibold) }
            }
            // the day it was deleted, then until when it can be restored or that it no longer can
            let window = [
                row.deletedAt.map { say(.trashDeletedOn, shownDayOf($0.int64Value)) },
                row.window.flatMap { w in row.purgeAfter.map { say(w, shownDayOf($0.int64Value)) } },
            ].compactMap { $0 }
            if !window.isEmpty { Text(joinedLine(window)).font(.caption).foregroundStyle(Role.muted) }
            if st.errorRow == row.id, let error = st.error { Text(say(notice: error)).font(.caption).foregroundStyle(Role.danger) }
            if row.restorable {
                HStack {
                    Spacer()
                    Button(say(.trashRestore)) { held.restore(row.id) }
                        .buttonStyle(.borderless)
                        .disabled(st.busy != nil)
                        .accessibilityIdentifier("pot-trash-restore")
                }
            }
        }
        .padding(.vertical, 4)
        .contentShape(Rectangle())
        // the entry with its history, as the Pot's list opens one
        .onTapGesture { viewing = row }
    }
}

extension PotTrash.Row: @retroactive Identifiable {}
