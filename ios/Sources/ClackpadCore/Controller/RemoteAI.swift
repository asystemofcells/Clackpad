import Foundation

/// Prompts shared by every AI route. Port of RemoteAi.systemFor / LocalModelAi prompts.
public enum AIPrompts {
    public static let tones = ["rephrase", "shorten", "formal", "casual", "elaborate", "grammar"]

    /// RemoteAi.systemFor.
    public static func rewriteSystem(tone: String) -> String {
        switch tone {
        case "shorten": return "Rewrite the user's message to be much shorter while keeping its meaning. Reply with ONLY the rewritten text."
        case "formal": return "Rewrite the user's message in a professional, formal tone. Reply with ONLY the rewritten text."
        case "casual": return "Rewrite the user's message in a relaxed, friendly, casual tone. Reply with ONLY the rewritten text."
        case "elaborate": return "Expand the user's message with a little more detail, keeping the meaning. Reply with ONLY the rewritten text."
        case "grammar": return "Fix spelling and grammar in the user's message without changing meaning or tone. Reply with ONLY the corrected text."
        default: return "Rephrase the user's message to read better while keeping the meaning and tone. Reply with ONLY the rewritten text."
        }
    }

    public static let completeSystem =
        "Continue the user's text naturally with a SHORT continuation (a few words up to one sentence). Reply with ONLY the continuation — no quotes, no preamble."

    public static let predictSystem =
        "Predict the single most likely next word of the user's text. Reply with ONLY that one word."

    public static func translateSystem(targetName: String) -> String {
        "Detect the language of the user's message and translate it to \(targetName). " +
            "If it is already in \(targetName), reply with it unchanged. Reply with ONLY the translated text — no quotes, no preamble, no explanation."
    }

    /// RemoteAi temperatures: rewrite 0.6, complete 0.7, translate 0.3.
    public static func temperature(_ kind: String) -> Double {
        switch kind { case "complete", "predict": return 0.7; case "translate": return 0.3; default: return 0.6 }
    }

    /// First word of a model reply, stripped of punctuation (HorizKeebService.aiPredict).
    public static func firstWord(_ s: String) -> String? {
        let w = s.trimmingCharacters(in: .whitespacesAndNewlines)
            .split(whereSeparator: { $0.isWhitespace }).first.map(String.init)?
            .trimmingCharacters(in: CharacterSet(charactersIn: ",.!?;:\"'"))
        return (w?.isEmpty ?? true) ? nil : w
    }
}

/// Bring-your-own-key configuration (RemoteAi.Config / configFrom / enabled).
public struct ByoConfig: Equatable, Sendable {
    public enum Provider: String, Sendable { case openAI = "openai", anthropic, gemini }
    public var endpoint: String
    public var key: String
    public var model: String
    public var provider: Provider

    public init(endpoint: String, key: String, model: String, provider: Provider? = nil) {
        self.endpoint = endpoint.trimmingCharacters(in: .whitespacesAndNewlines)
        self.key = key.trimmingCharacters(in: .whitespacesAndNewlines)
        self.model = model.trimmingCharacters(in: .whitespacesAndNewlines)
        self.provider = provider ?? ByoConfig.detect(endpoint: self.endpoint)
    }

    /// iOS addition: `byo_provider` ("auto" default) or the endpoint host decides the wire
    /// format. Android's RemoteAi speaks only the OpenAI chat-completions shape, which stays
    /// the default for every other host.
    public static func detect(endpoint: String) -> Provider {
        let host = URLComponents(string: endpoint)?.host?.lowercased() ?? ""
        if host.hasSuffix("anthropic.com") { return .anthropic }
        if host.hasSuffix("generativelanguage.googleapis.com") { return .gemini }
        return .openAI
    }

    public static func provider(pref: String, endpoint: String) -> Provider {
        Provider(rawValue: pref) ?? detect(endpoint: endpoint)
    }

    public var isComplete: Bool { !endpoint.isEmpty && !key.isEmpty }
}

/// A transport-free HTTP request (URLRequest lives in FoundationNetworking on Linux).
public struct HTTPRequestSpec: Equatable {
    public var url: URL
    public var method = "POST"
    public var headers: [String: String]
    public var body: Data
}

public enum RemoteAIError: Error, LocalizedError, Equatable {
    case notConfigured, badEndpoint, http(Int), emptyResponse, malformed, refused, network(String)
    public var errorDescription: String? {
        switch self {
        case .notConfigured: return "set your AI endpoint & key in Settings"
        case .badEndpoint: return "the AI endpoint is not a valid https URL"
        case .http(let c): return "HTTP \(c)"
        case .emptyResponse: return "empty response"
        case .malformed: return "unexpected response"
        case .refused: return "the model declined"
        case .network(let m): return m
        }
    }
}

/// Request builders and response parsers for the three BYO wire formats. Port of
/// RemoteAi.chat (OpenAI-compatible), extended with the Anthropic Messages API and the
/// Gemini generateContent API.
public enum RemoteAIRequest {
    public static let defaultOpenAIModel = "gpt-4o-mini"           // RemoteAi.kt's default
    public static let defaultAnthropicModel = "claude-opus-5-5"
    public static let defaultGeminiModel = "gemini-2.5-flash"

    public static func build(_ cfg: ByoConfig, system: String, user: String, temperature: Double) throws -> HTTPRequestSpec {
        guard cfg.isComplete else { throw RemoteAIError.notConfigured }
        guard var comps = URLComponents(string: cfg.endpoint), let scheme = comps.scheme?.lowercased(),
              scheme == "https" || scheme == "http", comps.host != nil else { throw RemoteAIError.badEndpoint }
        switch cfg.provider {
        case .openAI:
            guard let url = comps.url else { throw RemoteAIError.badEndpoint }
            let body: [String: Any] = [
                "model": cfg.model.isEmpty ? defaultOpenAIModel : cfg.model,
                "temperature": temperature,
                "messages": [["role": "system", "content": system], ["role": "user", "content": user]],
            ]
            return HTTPRequestSpec(url: url, headers: ["Content-Type": "application/json", "Authorization": "Bearer \(cfg.key)"],
                                   body: try json(body))
        case .anthropic:
            if comps.path.isEmpty || comps.path == "/" { comps.path = "/v1/messages" }
            guard let url = comps.url else { throw RemoteAIError.badEndpoint }
            // No temperature: current Claude models reject sampling parameters.
            let body: [String: Any] = [
                "model": cfg.model.isEmpty ? defaultAnthropicModel : cfg.model,
                "max_tokens": 1024,
                "system": system,
                "messages": [["role": "user", "content": user]],
                "output_config": ["effort": "low"],
            ]
            return HTTPRequestSpec(url: url, headers: ["Content-Type": "application/json", "x-api-key": cfg.key,
                                                       "anthropic-version": "2023-06-01"], body: try json(body))
        case .gemini:
            let model = cfg.model.isEmpty ? defaultGeminiModel : cfg.model
            if comps.path.isEmpty || comps.path == "/" {
                comps.path = "/v1beta/models/\(model):generateContent"
            } else if comps.path.contains("{model}") {
                comps.path = comps.path.replacingOccurrences(of: "{model}", with: model)
            } else if comps.path.hasSuffix("/models") {
                comps.path += "/\(model):generateContent"
            }
            guard let url = comps.url else { throw RemoteAIError.badEndpoint }
            let body: [String: Any] = [
                "systemInstruction": ["parts": [["text": system]]],
                "contents": [["role": "user", "parts": [["text": user]]]],
                "generationConfig": ["temperature": temperature],
            ]
            return HTTPRequestSpec(url: url, headers: ["Content-Type": "application/json", "x-goog-api-key": cfg.key],
                                   body: try json(body))
        }
    }

    public static func parse(_ provider: ByoConfig.Provider, status: Int, data: Data) throws -> String {
        guard (200...299).contains(status) else { throw RemoteAIError.http(status) }
        guard let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { throw RemoteAIError.malformed }
        let out: String?
        switch provider {
        case .openAI:
            out = ((obj["choices"] as? [[String: Any]])?.first?["message"] as? [String: Any])?["content"] as? String
        case .anthropic:
            if (obj["stop_reason"] as? String) == "refusal" { throw RemoteAIError.refused }
            let blocks = obj["content"] as? [[String: Any]] ?? []
            let texts = blocks.filter { ($0["type"] as? String) == "text" }.compactMap { $0["text"] as? String }
            out = texts.isEmpty ? nil : texts.joined()
        case .gemini:
            let parts = (((obj["candidates"] as? [[String: Any]])?.first?["content"] as? [String: Any])?["parts"] as? [[String: Any]]) ?? []
            let texts = parts.compactMap { $0["text"] as? String }
            out = texts.isEmpty ? nil : texts.joined()
        }
        guard let o = out else { throw RemoteAIError.malformed }
        let t = o.trimmingCharacters(in: .whitespacesAndNewlines)
        if t.isEmpty { throw RemoteAIError.emptyResponse }
        return t
    }

    static func json(_ o: [String: Any]) throws -> Data {
        try JSONSerialization.data(withJSONObject: o, options: [.sortedKeys])
    }
}
