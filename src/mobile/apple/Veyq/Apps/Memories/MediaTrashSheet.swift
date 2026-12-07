import SwiftUI
import VeyqCore

/// A Memory's or a chapter's media trash (ADR 0163 decisions 2 and 3; the web's *Trash* tab), drawn from core's `MediaTrash`
/// as the sheet the header's Trash opens: the trashed media newest deleted first as a grid of square tiles (the level's
/// tiles' look) — a photo's or a video's thumbnail, a GPX track's or a music track's glyph with its name —, each saying
/// until which day it is kept (the server's window, `media_trash_until`). A tap selects a tile, its context menu (a long
/// press, a secondary click) offers *Restore* and *Delete forever* for that one; the bar under the grid acts on the
/// selection. *Delete forever* is asked first (core's `purging`); what core refused is named per reason above the grid
/// until the sheet closes.
struct MediaTrashSheet: View {
    @Bindable var model: AppModel
    let held: MediaTrashHeld
    @Environment(\.dismiss) private var dismiss

    private var st: MediaTrash.State { held.state.value }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    Text(say(.mediaTrashHint)).font(.subheadline).foregroundStyle(Role.muted)
                    // what the last restore or purge refused, one line per reason (core's `said`)
                    ForEach(Array(st.said.enumerated()), id: \.offset) { _, line in
                        Text(say(notice: line)).font(.footnote).foregroundStyle(Role.danger)
                    }
                    if let rows = st.rows {
                        if rows.isEmpty {
                            Text(say(.trashEmpty)).foregroundStyle(Role.muted).padding(.vertical, 8)
                        } else {
                            LazyVGrid(columns: [GridItem(.adaptive(minimum: Self.tile), spacing: Self.gap)], spacing: Self.gap) {
                                ForEach(rows, id: \.mediaId) { row in tile(row) }
                            }
                        }
                    } else if st.failed {
                        Text(say(.trashLoadFailed)).foregroundStyle(Role.danger)
                    } else {
                        ProgressView().frame(maxWidth: .infinity).padding()
                    }
                }
                .padding()
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if st.rows?.isEmpty == false { selectionBar }
            }
            .background(Role.bg)
            .navigationTitle(say(.trashTitle))
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button(say(.shareDone)) { dismiss() } } }
            .confirmationDialog(
                say(.trashPurgeConfirmTitle),
                isPresented: Binding(get: { st.purging != nil }, set: { if !$0 { held.change { $0.cancelPurge() } } }),
                titleVisibility: .visible,
                presenting: st.purging
            ) { ids in
                // the ids are handed in: the dialog's binding clears the question before this action runs (§ Traps)
                Button(say(.trashPurge), role: .destructive) { held.purge(ids) }
                    .accessibilityIdentifier("media-trash-purge-confirm")
                Button(say(.trashCancel), role: .cancel) {}
            } message: { _ in
                if let question = st.purgeQuestion { Text(say(notice: question)) }
            }
        }
        .tint(Role.accent)
        .sheetFrame(minWidth: 560, minHeight: 520)
    }

    /// The bar under the grid: all or none selected, how many are, and *Restore* and *Delete forever* of the selection — one
    /// row where it fits, else the selection's acts under the toggle (a phone's width in a longer language).
    private var selectionBar: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 12) { selectionToggle; Spacer(minLength: 8); selectionActs }
            VStack(alignment: .leading, spacing: 8) { selectionToggle; HStack(spacing: 12) { Spacer(minLength: 0); selectionActs } }
        }
        .buttonStyle(.borderless)
        .padding(.horizontal)
        .padding(.vertical, 10)
        .background(.bar)
    }

    private var selectionToggle: some View {
        HStack(spacing: 12) {
            Button(say(st.allSelected ? .selectNone : .selectAll)) { held.change { $0.toggleAll() } }
                .disabled(st.busy)
            if !st.selected.isEmpty { Text(say(notice: st.selectedCount)).font(.footnote).foregroundStyle(Role.muted) }
        }
        .fixedSize()
    }

    private var selectionActs: some View {
        let picked = !st.selected.isEmpty && !st.busy
        return HStack(spacing: 12) {
            if st.busy { ProgressView().controlSize(.small) }
            Button(say(.trashRestore)) { held.restoreSelected() }
                .disabled(!picked)
                .accessibilityIdentifier("media-trash-restore")
            Button(say(.trashPurge), role: .destructive) { held.change { $0.askPurgeSelected() } }
                .disabled(!picked)
                .accessibilityIdentifier("media-trash-purge")
        }
        .fixedSize()
    }

    /// One trashed medium: selected on a tap, its own *Restore* and *Delete forever* in its context menu; the day it goes under it.
    private func tile(_ row: MediaTrash.Row) -> some View {
        let selected = st.selected.contains(row.mediaId)
        return VStack(alignment: .leading, spacing: 3) {
            Button { held.change { $0.toggle(mediaId: row.mediaId) } } label: {
                MediaTrashTile(model: model, held: held, row: row, selected: selected)
            }
            .buttonStyle(.plain)
            .disabled(st.busy)
            .accessibilityAddTraits(selected ? .isSelected : [])
            .contextMenu {
                if row.restorable {
                    Button { held.restore([row.mediaId]) } label: { Label(say(.trashRestore), systemImage: "arrow.uturn.backward") }
                }
                Button(role: .destructive) { held.change { $0.askPurge(mediaIds: [row.mediaId]) } } label: {
                    Label(say(.trashPurge), systemImage: "trash")
                }
            }
            if let until = row.purgeAfter {
                Text(say(.mediaTrashUntil, shownDayOf(until))).font(.caption2).foregroundStyle(Role.muted).lineLimit(1)
            }
        }
    }

    /// A tile's least width in the grid: three across on a phone, more on a wider sheet.
    private static let tile: CGFloat = 104
    private static let gap: CGFloat = 6
}

/// A trashed medium's square: its thumbnail cropped to fill (a video marked as one), or — where it has no picture of its own
/// or the operator blocked it — the glyph of its kind with its name; selected, outlined and ticked.
private struct MediaTrashTile: View {
    let model: AppModel
    let held: MediaTrashHeld
    let row: MediaTrash.Row
    let selected: Bool
    @State private var picture: CGImage?

    var body: some View {
        let title = say(piece: row.title)
        Rectangle().fill(Role.line)
            .aspectRatio(1, contentMode: .fit)
            .overlay {
                if let picture {
                    Image(decorative: picture, scale: 1).resizable().scaledToFill()
                } else {
                    VStack(spacing: 4) {
                        Image(systemName: Self.glyph(row)).font(.title2).foregroundStyle(Role.muted)
                        // a medium without a picture says what it is called (its sealed name, else its kind's word)
                        if !row.hasPicture {
                            Text(title).font(.caption2).multilineTextAlignment(.center).lineLimit(2).foregroundStyle(Role.text)
                        }
                    }
                    .padding(6)
                }
            }
            .overlay {
                if picture != nil, row.kind == MediaTrash.Kind.video { Image(systemName: "play.circle.fill").font(.title).foregroundStyle(.white) }
            }
            .clipShape(RoundedRectangle(cornerRadius: Radius.control, style: .continuous))
            .overlay {
                if selected { RoundedRectangle(cornerRadius: Radius.control, style: .continuous).stroke(Role.accent, lineWidth: 3) }
            }
            .overlay(alignment: .topTrailing) {
                if selected {
                    Image(systemName: "checkmark.circle.fill").font(.title3).foregroundStyle(.white, Role.accent).padding(4)
                }
            }
            .contentShape(Rectangle())
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(title)
            .task(id: row.tile) {
                guard let blob = row.tile else { return }
                let trash = held.trash
                let mediaId = row.mediaId
                picture = await model.memories.mediaPicture(blob) {
                    (try? await AppleMemories.shared.trashTile(trash: trash, mediaId: mediaId)).map { $0 as Data }
                }
            }
    }

    /// The glyph a tile without its picture shows: a blocked medium's sign, a track's route, a music track's note, else a picture.
    private static func glyph(_ row: MediaTrash.Row) -> String {
        if row.blocked { return "nosign" }
        if row.kind == MediaTrash.Kind.track { return "point.topleft.down.to.point.bottomright.curvepath" }
        if row.kind == MediaTrash.Kind.music { return "music.note" }
        return "photo"
    }
}
