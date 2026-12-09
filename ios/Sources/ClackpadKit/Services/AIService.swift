#if canImport(UIKit)
import Foundation
import NaturalLanguage
import ClackpadCore
#if canImport(FoundationModels)
import FoundationModels
#endif
#if canImport(Translation)
import Translation
#endif

public enum AIServiceError: Error, LocalizedError {
    case proOnly, unavailable(String), privateField, nothingToDo(String), needsFullAccess
    public var errorDescription: String? {
        switch self {
        case .proOnly: return "Clackpad Pro perk"
        case .unavailable(let m): return m
        case .privateField: return "not in private fields"
        case .nothingToDo(let m): return m
        case .needsFullAccess: return "turn on Allow Full Access to use your own AI key"
        }
    }
}

/// AI and translation routing for the keyboard and the app. Swift twin of AiEngine.kt
/// (on-device model), RemoteAi.kt (bring your own key), LocalModelAi.kt (not ported: the
/// MediaPipe `.task` model has no iOS runtime; Apple's on-device model takes its place),
/// TranslateEngine.kt (ML Kit translate → Apple Translation) and the routing in
/// HorizKeebService.doAiRewrite / doAiComplete / doTranslateText / doAutoTranslate.
///
/// Routes, as Android's call sites order them:
/// - rewrite / complete (Pro): BYO key when the user switched it on and filled it in, else
///   Apple's on-device model (FoundationModels, iOS 26, Apple Intelligence on), else error.
/// - next-word prediction (`ai_predict`): on-device model only (it fires after every word;
///   Android likewise only used the on-device Smart Reply model here).
/// - manual translate: BYO when on, else Apple Translation (iOS 26, installed languages),
///   else the on-device model.
/// - translate-as-you-type: Apple Translation only, never the network (FEATURES.md §8).
/// Completions are delivered on the main queue.
public final class AIService {
    nonisolated(unsafe) public static let shared = AIService()

    /// The keyboard sets this from `hasFullAccess`; network calls need it. True in the app.
    public var networkAllowed: () -> Bool = { true }
    public var prefs: () -> Prefs = { Prefs.shared }
    /// Count of BYO requests on the wire (NetworkIndicator.kt); observers get the new count.
    public private(set) var inFlight = 0
    public var onNetworkActivity: ((Bool) -> Void)?

    private lazy var session: URLSession = {
        let c = URLSessionConfiguration.ephemeral
        c.timeoutIntervalForRequest = 30
        c.timeoutIntervalForResource = 42
        c.httpShouldSetCookies = false
        c.urlCache = nil
        return URLSession(configuration: c, delegate: NoRedirects(), delegateQueue: nil)
    }()

    public init() {}

    // MARK: capability

    /// "available" | "notEnabled" | "notEligible" | "notReady" | "unsupportedOS"
    public var onDeviceModelStatus: String {
        #if canImport(FoundationModels)
        if #available(iOS 26.0, *) {
            switch SystemLanguageModel.default.availability {
            case .available: return "available"
            case .unavailable(let reason):
                switch reason {
                case .appleIntelligenceNotEnabled: return "notEnabled"
                case .deviceNotEligible: return "notEligible"
                case .modelNotReady: return "notReady"
                @unknown default: return "notReady"
                }
            @unknown default: return "notReady"
            }
        }
        #endif
        return "unsupportedOS"
    }

    public var onDeviceAvailable: Bool { onDeviceModelStatus == "available" }

    /// HorizKeebService.doAiSupported.
    public func isSupported(prefs p: Prefs? = nil) -> Bool {
        onDeviceAvailable || (SecretStore.byoConfig(p ?? prefs()) != nil && networkAllowed())
    }

    // MARK: rewrite / complete / predict

    public func rewrite(_ text: String, tone: String, completion: @escaping (Result<String, Error>) -> Void) {
        let p = prefs()
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return done(completion, .failure(AIServiceError.nothingToDo("nothing to rewrite"))) }
        guard ProStatus.isUnlocked(p) else { return done(completion, .failure(AIServiceError.proOnly)) }
        let system = AIPrompts.rewriteSystem(tone: tone)
        if let cfg = SecretStore.byoConfig(p) {
            return remote(cfg, system: system, user: text, temperature: AIPrompts.temperature("rewrite"), completion: completion)
        }
        onDevice(system: system, prompt: text, temperature: AIPrompts.temperature("rewrite"), completion: completion)
    }

    public func complete(_ context: String, completion: @escaping (Result<String, Error>) -> Void) {
        let p = prefs()
        guard !context.isEmpty else { return done(completion, .failure(AIServiceError.nothingToDo("nothing to complete"))) }
        guard ProStatus.isUnlocked(p) else { return done(completion, .failure(AIServiceError.proOnly)) }
        if let cfg = SecretStore.byoConfig(p) {
            return remote(cfg, system: AIPrompts.completeSystem, user: context, temperature: AIPrompts.temperature("complete"), completion: completion)
        }
        onDevice(system: AIPrompts.completeSystem, prompt: context, temperature: AIPrompts.temperature("complete"), completion: completion)
    }

    private var predictInFlight = false
    private var lastPredictContext = ""

    /// HorizKeebService's EngineHost.aiPredict: one request at a time, never twice for the
    /// same context (shouldSkipAiPredict), on-device only.
    public func predictNextWord(context: String, completion: @escaping (String?) -> Void) {
        let ctx = context.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !ctx.isEmpty, onDeviceAvailable, !predictInFlight, context != lastPredictContext else { return completion(nil) }
        predictInFlight = true
        lastPredictContext = context
        onDevice(system: AIPrompts.predictSystem, prompt: context, temperature: AIPrompts.temperature("predict")) { [weak self] r in
            self?.predictInFlight = false
            completion((try? r.get()).flatMap(AIPrompts.firstWord))
        }
    }

    // MARK: translate

    /// Manual Translate action (doTranslateText): BYO, then Apple Translation, then the on-device model.
    public func translate(_ text: String, to lang: String, completion: @escaping (Result<String, Error>) -> Void) {
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return done(completion, .failure(AIServiceError.nothingToDo("nothing to translate"))) }
        let name = AutoTranslate.languageNames[lang] ?? "Spanish"
        if let cfg = SecretStore.byoConfig(prefs()) {
            return remote(cfg, system: AIPrompts.translateSystem(targetName: name), user: text,
                          temperature: AIPrompts.temperature("translate"), completion: completion)
        }
        translateOnDevice(text, to: lang) { [weak self] r in
            if case .failure = r, let self, self.onDeviceAvailable {
                self.onDevice(system: AIPrompts.translateSystem(targetName: name), prompt: text,
                              temperature: AIPrompts.temperature("translate"), completion: completion)
            } else { completion(r) }
        }
    }

    /// Apple Translation only (translate-as-you-type never touches the network).
    public func translateOnDevice(_ text: String, to lang: String, completion: @escaping (Result<String, Error>) -> Void) {
        let rec = NLLanguageRecognizer()
        rec.processString(text)
        guard let src = rec.dominantLanguage?.rawValue, src != "und" else {
            return done(completion, .failure(AIServiceError.unavailable("couldn't detect the language")))
        }
        if src.hasPrefix(lang) { return done(completion, .success(text)) }
        #if canImport(Translation)
        if #available(iOS 26.0, *) {
            Task {
                do {
                    let out = try await Self.appleTranslate(text, from: src, to: lang)
                    self.done(completion, .success(out))
                } catch {
                    self.done(completion, .failure(error))
                }
            }
            return
        }
        #endif
        done(completion, .failure(AIServiceError.unavailable("on-device translation needs iOS 26")))
    }

    #if canImport(Translation)
    @available(iOS 26.0, *)
    private static func appleTranslate(_ text: String, from src: String, to dst: String) async throws -> String {
        let s = Locale.Language(identifier: src), t = Locale.Language(identifier: dst)
        let status = await LanguageAvailability().status(from: s, to: t)
        guard status == .installed else {
            throw AIServiceError.unavailable("download the \(AutoTranslate.languageNames[dst] ?? dst) language in Settings > Apps > Translate")
        }
        let session = TranslationSession(installedSource: s, target: t)
        let r = try await session.translate(text)
        return r.targetText
    }
    #endif

    // MARK: Settings "Test" button

    public func testRemote(completion: @escaping (Result<String, Error>) -> Void) {
        let p = prefs()
        guard let cfg = SecretStore.byoConfig(p) else {
            p.set("byo_test_ok", false); p.set("byo_test_msg", RemoteAIError.notConfigured.localizedDescription)
            return done(completion, .failure(RemoteAIError.notConfigured))
        }
        remote(cfg, system: "Reply with the single word OK.", user: "ping", temperature: 0) { r in
            switch r {
            case .success(let s): p.set("byo_test_ok", true); p.set("byo_test_msg", s)
            case .failure(let e): p.set("byo_test_ok", false); p.set("byo_test_msg", e.localizedDescription)
            }
            completion(r)
        }
    }

    // MARK: routes

    private func onDevice(system: String, prompt: String, temperature: Double, completion: @escaping (Result<String, Error>) -> Void) {
        #if canImport(FoundationModels)
        if #available(iOS 26.0, *), onDeviceAvailable {
            Task {
                do {
                    let s = LanguageModelSession(instructions: system)
                    let r = try await s.respond(to: prompt, options: GenerationOptions(temperature: temperature))
                    let out = r.content.trimmingCharacters(in: .whitespacesAndNewlines)
                    self.done(completion, out.isEmpty ? .failure(RemoteAIError.emptyResponse) : .success(out))
                } catch {
                    self.done(completion, .failure(error))
                }
            }
            return
        }
        #endif
        done(completion, .failure(AIServiceError.unavailable("model unavailable on this device")))
    }

    private func remote(_ cfg: ByoConfig, system: String, user: String, temperature: Double,
                        completion: @escaping (Result<String, Error>) -> Void) {
        guard networkAllowed() else { return done(completion, .failure(AIServiceError.needsFullAccess)) }
        let spec: HTTPRequestSpec
        do { spec = try RemoteAIRequest.build(cfg, system: system, user: user, temperature: temperature) }
        catch { return done(completion, .failure(error)) }
        var req = URLRequest(url: spec.url, timeoutInterval: 30)
        req.httpMethod = spec.method
        spec.headers.forEach { req.setValue($0.value, forHTTPHeaderField: $0.key) }
        req.httpBody = spec.body
        setInFlight(+1)
        session.dataTask(with: req) { [weak self] data, resp, err in
            guard let self else { return }
            self.setInFlight(-1)
            if let err { return self.done(completion, .failure(RemoteAIError.network(err.localizedDescription))) }
            let status = (resp as? HTTPURLResponse)?.statusCode ?? 0
            do { self.done(completion, .success(try RemoteAIRequest.parse(cfg.provider, status: status, data: data ?? Data()))) }
            catch { self.done(completion, .failure(error)) }
        }.resume()
    }

    private func setInFlight(_ d: Int) {
        DispatchQueue.main.async {
            let was = self.inFlight > 0
            self.inFlight = max(0, self.inFlight + d)
            if was != (self.inFlight > 0) { self.onNetworkActivity?(self.inFlight > 0) }
        }
    }

    private func done<T>(_ c: @escaping (Result<T, Error>) -> Void, _ r: Result<T, Error>) {
        if Thread.isMainThread { c(r) } else { DispatchQueue.main.async { c(r) } }
    }
}

/// RemoteAi.kt sets `instanceFollowRedirects = false`: a redirect would re-send the user's
/// key to whatever host it names.
private final class NoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}
#endif
