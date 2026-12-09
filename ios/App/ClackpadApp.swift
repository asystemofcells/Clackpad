import SwiftUI
import ClackpadCore
import ClackpadKit

/// The container app. Kotlin sources: SettingsActivity.kt (home, sections, search),
/// OnboardingActivity.kt, FarewellActivity.kt and the deep-link handling in MainActivity.kt.
/// The keyboard itself lives in the ClackpadKeyboard extension; this app is where it is
/// set up, configured and where the bigger screens (Notes, Dictionary, ...) live.
@main
struct ClackpadApp: App {
    @StateObject private var model: AppModel
    @StateObject private var router = Router()
    @StateObject private var pro = ProStore()
    @Environment(\.scenePhase) private var scenePhase

    init() {
        // Contract: shared prefs (App Group suite) and bundled assets, before anything reads them.
        Prefs.shared = Prefs(store: AppGroup.prefStore())
        Resources.shared = Resources(baseURL: Bundle.main.resourceURL ?? URL(fileURLWithPath: "/"))
        SecretStore.migrateFromPrefs(Prefs.shared)
        CrashHistory.start()
        _model = StateObject(wrappedValue: AppModel(prefs: Prefs.shared))
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(model)
                .environmentObject(router)
                .environmentObject(pro)
                .preferredColorScheme(.dark)
                .tint(Theme.accent)
                .onOpenURL { router.open(DeepLinkRoute.parse($0), prefs: model.prefs) }
                .task { await pro.start(prefs: model.prefs) }
        }
        .onChange(of: scenePhase) { phase in
            if phase == .active { model.refreshKeyboardState() }
        }
    }
}

/// Every screen the navigation stack can push.
enum AppRoute: Hashable {
    case section(SettingsSection, anchor: String?)
    case notes, dictionary, analytics, extensions, typingGame, cultureGame
    case pro, dictate(saveAsNote: Bool), workbench, fullAccess
    case house, licences, privacy, crashHistory, versionHistory
}

/// Navigation state: the stack path plus the full-screen flows (onboarding, farewell).
final class Router: ObservableObject {
    @Published var path = NavigationPath()
    @Published var showOnboarding = false
    @Published var searchText = ""

    func push(_ r: AppRoute) { path.append(r) }
    func home() { path = NavigationPath(); searchText = "" }

    func go(_ d: SettingsDestination) {
        switch d {
        case let .section(s, anchor): push(.section(s, anchor: anchor))
        case .dictionary: push(.dictionary)
        case .notes: push(.notes)
        case .extensions: push(.extensions)
        case .analytics: push(.analytics)
        case .pro: push(.pro)
        case .dictate: push(.dictate(saveAsNote: false))
        case .games: push(.typingGame)
        case .onboarding: showOnboarding = true
        }
    }

    /// `clackpad://...` links (DeepLinkRoute.parse in ClackpadCore).
    func open(_ route: DeepLinkRoute, prefs: Prefs) {
        path = NavigationPath()
        switch route {
        case .home: break
        case let .settings(s, anchor): push(.section(s, anchor: anchor))
        case let .search(q): searchText = q
        case .notes: push(.notes)
        case .newNote: prefs.set(Adapters.pendingNewNoteKey, true); push(.notes)
        case let .openNote(id): prefs.set(Adapters.pendingOpenNoteKey, id); push(.notes)
        case .fullAccess: push(.fullAccess)
        case let .dictionary(word):
            if let word, !word.isEmpty { prefs.set(Adapters.pendingLookupKey, word) }
            push(.dictionary)
        case .analytics: push(.analytics)
        case .extensions: push(.extensions)
        case .typingGame: push(.typingGame)
        case .cultureGame: push(.cultureGame)
        case .pro: push(.pro)
        case let .dictate(saveAsNote): push(.dictate(saveAsNote: saveAsNote))
        case .onboarding: showOnboarding = true
        case .house: push(.house)
        case .licences: push(.licences)
        case .privacy: push(.privacy)
        case .crashHistory: push(.crashHistory)
        case .workbench: push(.workbench)
        }
    }
}

struct RootView: View {
    @EnvironmentObject var model: AppModel
    @EnvironmentObject var router: Router

    var body: some View {
        NavigationStack(path: $router.path) {
            HomeView()
                .navigationDestination(for: AppRoute.self) { destination($0) }
        }
        .fullScreenCover(isPresented: $router.showOnboarding) { OnboardingView() }
        .sheet(isPresented: $model.farewellDue) { FarewellView() }
        .sheet(item: Binding(get: { model.upsellFeature.map(UpsellItem.init) },
                             set: { model.upsellFeature = $0?.feature })) { item in
            NavigationStack { ProView(highlight: item.feature) }
        }
        .onAppear {
            model.refreshKeyboardState()
            // First launch: the guided setup (OnboardingActivity was the launcher on first run).
            if !model.prefs.bool("tutorial_seen", false) { router.showOnboarding = true }
        }
    }

    @ViewBuilder func destination(_ r: AppRoute) -> some View {
        switch r {
        case let .section(s, anchor): SettingsSectionView(section: s, anchor: anchor)
        case .notes: NotesHomeView()
        case .dictionary: DictionaryHomeView()
        case .analytics: AnalyticsHomeView()
        case .extensions: ExtensionsHomeView()
        case .typingGame: TypingGameView()
        case .cultureGame: CultureGameView()
        case .pro: ProView(highlight: nil)
        case let .dictate(save): DictateView(saveAsNoteDefault: save)
        case .workbench: WorkbenchView()
        case .fullAccess: FullAccessExplainerView()
        case .house: HouseView()
        case .licences: LicencesView()
        case .privacy: PrivacyView()
        case .crashHistory: CrashHistoryView()
        case .versionHistory: VersionHistoryView()
        }
    }
}

private struct UpsellItem: Identifiable { let feature: String; var id: String { feature } }
