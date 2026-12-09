# app-sections — API for the app shell

Owner: app-sections (`ios/App/Sections/`, `ios/Widgets/`).

## Views (fixed names, `init()` with no arguments)

`NotesHomeView`, `DictionaryHomeView`, `AnalyticsHomeView`, `ExtensionsHomeView`, `TypingGameView`, `CultureGameView`.

Navigation contract: these views do **not** create a `NavigationStack`. Push them inside the app's
stack (`NavigationLink { NotesHomeView() } label: …` or a `navigationDestination`). They push their own
sub-screens with `navigationDestination(isPresented:)` / view-based `NavigationLink`, which works with
any stack path type. Each sets its own title, dark scheme and black background (`.sectionScreen()`).

Extra initialisers (for deep links; the no-argument ones stay):
`DictionaryHomeView(word: String?, focusSearch: Bool = false)`, `ExtensionsHomeView(id: String?)`.

## Deep links and opened files

```swift
enum SectionRoute: Hashable {
  case review, dictionary(word:focusSearch:), wordbook, wordMap(word:), typing, culture,
       notes, note(id:), analytics, extensions(id:), settings
  static func parse(_ url: URL) -> SectionRoute?   // clackpad://… or a file URL (.md/.txt → imported note)
  @ViewBuilder var view: some View                  // .settings → EmptyView (the app handles it)
}
```

App wiring (app-settings, `ClackpadApp.swift`):

```swift
.onOpenURL { url in
    guard let r = SectionRoute.parse(url) else { return }
    if r == .settings { /* open keyboard settings */ } else { path.append(r) }
}
.navigationDestination(for: SectionRoute.self) { $0.view }
```

URLs used by the widgets: `clackpad://review`, `clackpad://dictionary?word=W`, `clackpad://dictionary?focus=search`,
`clackpad://wordbook`, `clackpad://graph?word=W`, `clackpad://typing`, `clackpad://culture`, `clackpad://settings`.
Also accepted: `clackpad://notes[?id=]`, `clackpad://analytics`, `clackpad://extensions[?id=]`.

## Data seam

All store calls from the sections go through `SectionsData` (`App/Sections/Common/SectionsData.swift` for Notes,
`SectionsBackend.swift` for Dictionary / Wordbook / Analytics / Extensions) and `NoteFiles`; the widgets go through
`Widgets/WidgetData.swift`. A data API change is a change in those files only.

`SectionsData.reloadWidgets()` (WidgetCenter.reloadAllTimelines) runs after every Wordbook write the app makes.
The keyboard extension should call `WidgetCenter.shared.reloadAllTimelines()` after its own Wordbook writes.

## Requirements on `Prefs.shared`

The app must set `Prefs.shared = Prefs(store: AppGroup.prefStore())` at launch (before any section appears).
The widget extension does this itself in `WidgetData`.
