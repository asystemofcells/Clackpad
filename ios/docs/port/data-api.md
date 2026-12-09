# data — public API (ClackpadCore/{Notes,Dictionary,Analytics,Extensions,Suite,Backup})

Owner: data agent. Foundation-only, tested on Linux (`Tests/ClackpadCoreTests/Data/`).
Every type names its Kotlin source in its doc comment. Times are epoch **milliseconds as
`Int64`** (Android `Long`). Text offsets in `NoteText.Mark` are UTF-16 (NSString) offsets.
This file is kept current while the port proceeds; sections marked *(pending)* are not
written yet.

## Shared utilities

```swift
enum DJValue { null, bool, int(Int64), double, string, array([DJValue]), object(DJObject) } // org.json-like
struct DJObject  // ordered; optString/optInt/optLong/optDouble/optBoolean/optObject/optArray, put(_:_:)
enum DJParser { parse(_ String|Data) throws -> DJValue; object(_:) throws -> DJObject; array(_:) }
enum DJWriter { write(_ v: DJValue|DJObject, indent: Int = 0) -> String }  // indent>0 = org.json toString(n)
enum DataCRC32, DataSHA256 { hex(_ bytes) }, DataInflate { inflate(_:limit:) }
struct DataZipReader(Data) { entries: [DataZipEntry]; read(_ e, limit:) throws -> [UInt8] }
enum DataZipWriter { stored(_ files: [(path, bytes)]) -> Data }   // deterministic, Android-identical
struct DataJavaRandom(seed:)  // java.util.Random
struct DataRect(l, t, r, b)
enum DataClock { nowMs(), floorDiv, floorMod }
```

## Notes / Jotpad (Notes/)

```swift
struct Note { id, body, created: Int64, modified: Int64, meta: [String: String]
              title, displayTitle, source, from, tags, links, snippet }
enum NoteFormat { ext, keyTitle/keySource/keyFrom, idFor(_:body:titleHint:), slug, createdFromId,
                  serialize(_:meta:order:), parse(_:) -> (meta, order, body) }
enum NoteText { title, titleKey, links, tags, snippet(_:max:), marks(_:) -> [Mark] }
enum NoteDays { group(_:now:zone:locale:) -> [Group(label, notes)], dayNumber, stamp }

final class NoteStore {
    static var shared: NoteStore          // AppGroup.directory(.notes); recovers temps + purges trash on first use
    init(dir: URL, clock: @escaping () -> Int64 = DataClock.nowMs)
    func list() -> [Note]                 // newest first
    func get(_ id) -> Note?;  func load(_ id) -> Note?   // same
    func create(_ body, meta:, metaOrder:, createdAt:, modifiedAt:) throws -> Note?  // nil = over 2 MiB
    func update(_ id, body:, meta: nil) throws -> Note?
    func save(id: String? = nil, body:, meta: nil) throws -> Note?   // update-or-create
    func delete(_ id) -> Note?            // to .trash (7 days); keep the result for undo
    func restore(_ note) -> Note?; peekTrash(_:); restoreFromTrash(_:); purgeTrash(maxAgeMs:)
    func search(_ query, notes: [Note]? = nil) -> [Note]   // all terms; "#tag" = tag prefix
    func loadCanvas() -> CanvasState; saveCanvas(_:)
    var changeStamp: Int64; func recover() -> Int
}

// Board (NoteCanvas.kt)
enum CardStyle { postit, page }  enum BoardBg { dark, paper, grid, dots }
struct CanvasCard, CanvasConfig, CanvasCamera, CanvasState
enum CanvasPalette { cream, white, postit, all, inks, hex, parseHex, luminance, autoInk }
enum CanvasMath { clampZoom, toWorldX/Y, toScreenX/Y, hitTest, zoomAbout, fitAll, visibleWorld,
                  isVisible, autoPlace, cardAt, moved, frontZ, tilt, nudge }
enum CanvasLinks { compute(_ notes) -> [CanvasLink] }
enum CanvasJson { write(_:) -> String; parse(_:) -> CanvasState? }
enum CanvasReconcile { apply(_ state, _ notes, pendingAt: (Float, Float)?) -> (CanvasState, Bool) }

// Graph (NoteGraph.kt)
protocol WordGraphFeed { nodesTsv, edgesTsv, wordsTsv, glossShard(_ letter: Character) }
final class NoteIndex(_ notes) { note(_:), resolve(_ title), outgoing(_ note) -> [Target], incoming(_:) }
final class NoteGraph { static build(_ notes); nodes; edges; node(_:); nodeForNote(_:); nodeByLabel(_:) }
final class NotesGraphData: WordGraphFeed { init(_ graph) }

// Export / import
enum NoteExport { Format { obsidian, logseq, markdown }; ExportFile(path, bytes/text);
                  export(_:_:canvas:), sanitizeName, assignNames, convertLinks, obsidian, logseq,
                  markdown, jsonCanvas, logseqBlocks, zip(_ files) -> Data, isoUtc }
enum NoteExportIo { files(_ format, store:), zipName, shareFile(_:_:) -> URL?, writeTree(_ root, _ files) -> Int,
                    importZip(_ data, store:) -> ImportResult, importTree(_ root URL, store:) }
enum NoteImport { Result { ok(String), refused(String) }; decode(_ bytes), read(_ url), isTextLike(_:_:),
                  titleFor, exportName, pickerContentTypes }
enum NoteImporter { Outcome { imported(Note, existing:), refused(String) };
                    importURL(_ url, mime:, store:), importText(_:store:), writeBack(_ url, _ text) -> String? }
enum NoteVaultImport { parseMarkdown(_ path, _ text) -> Parsed, parseDate, isNoteFile, stem,
                       readZip(_ data) throws -> [Entry], importAll(_ store, _ entries) -> Summary }
struct LinkChip; enum LinkChips { build(_ index, _ note) }; final class ChangeGate { changed(_ stamp) }

// Jot (JotCapture.kt, JotStripMath.kt)
enum JotOutcome { saved(noteId:title:cleared:), empty, blocked, failed, unavailable }
enum JotCapture { prefClearField = "jot_clear_field", fieldReadMax, jotBufferMax,
                  blocked(privateMode:neverLearnField:sensitiveField:), blocked(_ field: FieldInfo, ...),
                  pickText(selected:before:after:), normalize, confirmTitle(_:max:),
                  capture(selected:before:after:field:privateMode:neverLearnField:clearField:store:) -> JotOutcome }
enum JotStripMath { layout(_ labels, band: DataRect, duPerDp:, textW:) -> Layout; hitBox; isPrimary }
```

Privacy: `JotCapture.capture` returns `.blocked` (and writes nothing) for `FieldInfo.isPrivate`.

## Dictionary (Dictionary/) *(pending)*
## Analytics (Analytics/) *(pending)*
## Extensions & themes (Extensions/) *(pending)*
## Suite / About (Suite/) *(pending)*
## Backup (Backup/) *(pending)*
