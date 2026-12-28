import AVKit
import PDFKit
import SwiftUI
import VeyqCore

/// A file's page (Depot's `FileDetail` and `FileViewer`, `docs/apps/depot.md` § The viewer), drawn from core's `FileModel`:
/// its facts and uploader, and the file shown IN THE APP as core decided by its bytes — an image (decoded to core's edge), a
/// PDF (PDFKit from its bytes in memory, its links not followed), a text as plain text, an audio or video played here
/// through core's range reader; a file the bytes do not name, or one too large, is offered as a download. Nothing decrypted
/// is written to show it (ADR 0047).
struct FileScreen: View {
    @Bindable var model: AppModel
    let ref: ObjectRef

    private var node: NodeAt { ref.at }
    private var state: FileModel.State? { model.depot.fileState(node) }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if let state {
                if !state.facts.isEmpty {
                    Text(pieceLine(state.facts)).font(.footnote).foregroundStyle(Role.muted)
                }
                // who uploaded it (Depot's header fact): a member by name, one who left, a guest by the name it gave itself
                if let uploader = state.uploader { Text(say(notice: uploader)).font(.footnote).foregroundStyle(Role.muted) }
            }
            Group {
                switch state?.shown {
                case let s as FileModel.ShownImage where s.mediaType == FileView.shared.SVG:
                    SvgPicture(shown: s, name: ref.name).id(ObjectIdentifier(s))
                case let s as FileModel.ShownImage: FileImage(shown: s)
                case let s as FileModel.ShownText: FileText(shown: s)
                case let s as FileModel.ShownPdf: FilePdf(shown: s, name: ref.name)
                case let s as FileModel.ShownMedia: FileMedia(shown: s)
                case let s as FileModel.ShownMessage: Text(say(s.words)).foregroundStyle(Role.muted)
                case is FileModel.ShownNotUploaded: Text(say(.depotNotUploaded)).foregroundStyle(Role.muted)
                case is FileModel.ShownFailed: Text(say(.fileOpenFailed)).foregroundStyle(Role.muted)
                default: VStack { ProgressView(); Text(say(.fileOpening)).foregroundStyle(Role.muted) }.frame(maxWidth: .infinity)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        }
        .padding()
        .objectTitle(ref)
        // the model is the shell's while the page is shown; asking for it here opens it
        .task(id: ref) { _ = model.depot.fileModel(node) }
    }
}

/// A text as plain text, a line a row: one `Text` of a megabyte drew nothing at all (iOS 27, measured 2026-11-12), so the
/// lines are laid out lazily as they scroll into view — a long line in pieces (`TextRows`), since one line may be the whole
/// megabyte (a minified JSON). The web's two conveniences (`FileViewer.vue`): *Copy* puts exactly
/// what is shown on the pasteboard (a cut text its shown part, which the button and its note say), and *Wrap Lines* wraps
/// long lines instead of scrolling sideways (on at first, as on the web).
private struct FileText: View {
    let shown: FileModel.ShownText
    @State private var drawn = TextRows(rows: [], wrapped: true, columns: 0)
    /// One character's width in the text's font, measured as drawn.
    @State private var advance: CGFloat = 0
    @State private var wrap = true
    @State private var copied: String?

    var body: some View {
        VStack(alignment: .leading) {
            if shown.truncated { Text(say(.fileTextTruncated)).font(.footnote).foregroundStyle(Role.muted) }
            HStack {
                Button(say(shown.truncated ? .fileTextCopyShown : .fileTextCopy), systemImage: "doc.on.doc") {
                    Clipboard.copy(shown.text)
                    copied = say(shown.truncated ? .fileTextCopiedShown : .fileTextCopied)
                }
                Toggle(say(.fileTextWrap), isOn: $wrap).fixedSize()
            }
            if let copied { Text(copied).font(.footnote).foregroundStyle(Role.muted) }
            ScrollView(drawn.wrapped ? [.vertical] : [.vertical, .horizontal]) {
                LazyVStack(alignment: .leading, spacing: 0) {
                    ForEach(drawn.rows.indices, id: \.self) { i in
                        let pieces = drawn.rows[i]
                        if drawn.wrapped {
                            text(pieces[0]).fixedSize(horizontal: false, vertical: true).frame(maxWidth: .infinity, alignment: .leading)
                        } else if pieces.count == 1 {
                            text(pieces[0]).fixedSize()
                        } else {
                            LazyHStack(spacing: 0) { ForEach(pieces.indices, id: \.self) { text(pieces[$0]).fixedSize() } }
                        }
                    }
                }
                // a lazy stack is as wide as its first row: the longest line's width lets every line scroll sideways
                .frame(minWidth: drawn.wrapped ? nil : CGFloat(drawn.columns) * advance, alignment: .leading)
            }
            .background { text("0").fixedSize().hidden().onGeometryChange(for: CGFloat.self) { $0.size.width } action: { advance = $0 } }
        }
        .task(id: Asked(shown: ObjectIdentifier(shown), wrap: wrap)) {
            let (all, wrapped) = (shown.text, wrap)
            let rows = await Task.detached { TextRows(all, wrapped: wrapped) }.value
            if !Task.isCancelled { drawn = rows }
        }
        .task(id: copied) {
            guard copied != nil else { return }
            // "copied" beside the text, for the core's while (`Notice.COPIED_MS`); a new copy starts it anew
            guard (try? await waitCore(Notice.companion.COPIED_MS)) != nil else { return }
            copied = nil
        }
    }

    private struct Asked: Hashable {
        let shown: ObjectIdentifier
        let wrap: Bool
    }

    private func text(_ piece: String) -> some View {
        Text(verbatim: piece.isEmpty ? " " : piece).font(.system(.footnote, design: .monospaced)).textSelection(.enabled)
    }
}

/// A text's rows as they are drawn: a view past the system's largest layer (16384 pixels on a side) draws nothing, so no
/// piece reaches it at the largest text size. Wrapped, each piece is a row of its own, cut between words and numbers where
/// it has such a place; unwrapped, a line stays one row of its pieces side by side. Copy never reads these: it takes the
/// text itself.
private struct TextRows: Sendable {
    let rows: [[String]]
    let wrapped: Bool
    /// The longest line's width in characters: never too few, a wide character counted as two and a tab as eight.
    let columns: Int

    private static let wrappedPiece = 1000
    private static let sidewaysPiece = 200

    init(rows: [[String]], wrapped: Bool, columns: Int) {
        self.rows = rows
        self.wrapped = wrapped
        self.columns = columns
    }

    init(_ text: String, wrapped: Bool) {
        let lines = text.components(separatedBy: "\n")
        self.init(rows: wrapped ? lines.flatMap { Self.pieces($0, of: Self.wrappedPiece, atBreak: true).map { [$0] } }
                      : lines.map { Self.pieces($0, of: Self.sidewaysPiece, atBreak: false) },
                  wrapped: wrapped,
                  columns: wrapped ? 0 : lines.map { $0.reduce(0) { $0 + ($1 == "\t" ? 8 : $1.isASCII ? 1 : 2) } }.max() ?? 0)
    }

    /// [line] in pieces of at most [most] characters, no character cut; one piece where it is short or empty.
    private static func pieces(_ line: String, of most: Int, atBreak: Bool) -> [String] {
        var rest = line[...]
        var out: [String] = []
        while let end = rest.index(rest.startIndex, offsetBy: most, limitedBy: rest.endIndex), end < rest.endIndex {
            let between = atBreak ? rest[..<end].lastIndex { !$0.isLetter && !$0.isNumber }.map { rest.index(after: $0) } : nil
            out.append(String(rest[..<(between ?? end)]))
            rest = rest[(between ?? end)...]
        }
        out.append(String(rest))
        return out
    }
}

/// An image decoded to core's edge at most (`FileView.IMAGE_EDGE`), from its bytes in memory.
private struct FileImage: View {
    let shown: FileModel.ShownImage
    @State private var image: CGImage?

    var body: some View {
        Group {
            if let image { Image(decorative: image, scale: 1).resizable().scaledToFit() } else { ProgressView() }
        }
        .task(id: ObjectIdentifier(shown)) {
            guard let data = AppleDepot.shared.bytes(shown: shown) else { return }
            image = CoverImages.image(data as Data, maxPixels: Int(shown.edge))
        }
    }
}

/// A PDF's pages from its bytes in memory (`PDFDocument(data:)`), at most core's bound, the rest said; its text selectable
/// and copied as PDFKit's view offers it (the web's text layer). A password-protected PDF asks for its password in the page
/// first, as the web's does (`FileViewer.vue`): the password goes to PDFKit and nowhere else, held only while the field
/// holds it; cancelled, it says so and the download stays.
private struct FilePdf: View {
    let shown: FileModel.ShownPdf
    let name: String
    @State private var document: PDFDocument?
    @State private var locked = false
    @State private var wrong = false
    @State private var declined = false
    @State private var password = ""
    @State private var cut: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if declined {
                Text(say(.filePdfPasswordDeclined)).foregroundStyle(Role.muted)
            } else if locked, let document {
                Text(say(.filePdfPasswordTitle, name)).font(.headline)
                SecureField(say(.filePdfPasswordLabel), text: $password).textContentType(.password).onSubmit { unlock(document) }
                Text(say(wrong ? .filePdfPasswordWrong : .filePdfPasswordHint)).font(.footnote).foregroundStyle(wrong ? Role.danger : Role.muted)
                HStack {
                    Button(say(.filePdfPasswordOpen)) { unlock(document) }.buttonStyle(.borderedProminent).disabled(password.isEmpty)
                    Button(say(.filePdfPasswordCancel), role: .cancel) { password = ""; declined = true }
                }
            } else if let document {
                PDFPages(document: document)
            } else {
                ProgressView()
            }
            if let cut, !locked, !declined { Text(cut).font(.footnote).foregroundStyle(Role.muted) }
        }
        .task(id: ObjectIdentifier(shown)) {
            guard let bytes = AppleDepot.shared.bytes(shown: shown) as Data?, let doc = PDFDocument(data: bytes) else { return }
            locked = doc.isLocked
            if !locked { opened(doc) }
            document = doc
        }
    }

    /// The typed password tried on the document; the field emptied either way.
    private func unlock(_ doc: PDFDocument) {
        guard !password.isEmpty else { return }
        let typed = password
        password = ""
        if doc.unlock(withPassword: typed) {
            opened(doc)
            wrong = false
            locked = false
        } else {
            wrong = true
        }
    }

    /// The opened document cut to core's bound, the cut said.
    private func opened(_ doc: PDFDocument) {
        cut = FileView.shared.pagesCut(total: Int32(doc.pageCount)).map { say(notice: $0) }
        PDFPages.cut(doc, to: Int(shown.pages))
    }
}

/// An audio or video file played through core's range reader (`ReaderLoader`), with the system's controls; a format the
/// system does not play (a WebM on iOS) says so and offers the download, as a file nothing shows (ADR 0161's Consequences, Depot's screens).
private struct FileMedia: View {
    let shown: FileModel.ShownMedia
    @State private var playback: Playback?
    @State private var unplayable = false

    var body: some View {
        Group {
            if unplayable {
                Text(say(FileView.shared.message(kind: .unsupported))).foregroundStyle(Role.muted)
            } else if let playback {
                VideoPlayer(player: playback.player).frame(minHeight: 240)
            } else {
                ProgressView()
            }
        }
        .task(id: ObjectIdentifier(shown)) {
            let p = Playback(reader: shown.reader, mime: shown.mediaType)
            playback = p
            // the asset asks the reader for its head to tell; nothing is read whole
            if let asset = p.player.currentItem?.asset, (try? await asset.load(.isPlayable)) != true {
                NSLog("veyq-file: \(shown.mediaType) is not playable here")
                unplayable = true
            }
        }
        .onDisappear {
            playback?.player.pause()
            playback = nil
        }
    }
}
