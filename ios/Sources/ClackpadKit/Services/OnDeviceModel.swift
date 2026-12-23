#if canImport(FoundationModels)
import FoundationModels
#endif
import Foundation

/// Apple's on-device language model (Foundation Models, iOS 26 and macOS 26, Apple Intelligence on).
/// The one place that talks to the framework: `AIService` uses it on iPhone and iPad and the macOS
/// tools panel uses it for Rewrite. Nothing here reaches the network.
public enum OnDeviceModel {
    public enum Failure: Error { case unavailable, empty }

    /// "available" | "notEnabled" | "notEligible" | "notReady" | "unsupportedOS"
    public static var status: String {
        #if canImport(FoundationModels)
        if #available(iOS 26.0, macOS 26.0, *) {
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

    public static var isAvailable: Bool { status == "available" }

    /// One question, one trimmed answer. The completion may arrive on any thread.
    public static func respond(system: String, prompt: String, temperature: Double,
                               completion: @escaping (Result<String, Error>) -> Void) {
        #if canImport(FoundationModels)
        if #available(iOS 26.0, macOS 26.0, *), isAvailable {
            Task {
                do {
                    let s = LanguageModelSession(instructions: system)
                    let r = try await s.respond(to: prompt, options: GenerationOptions(temperature: temperature))
                    let out = r.content.trimmingCharacters(in: .whitespacesAndNewlines)
                    completion(out.isEmpty ? .failure(Failure.empty) : .success(out))
                } catch {
                    completion(.failure(error))
                }
            }
            return
        }
        #endif
        completion(.failure(Failure.unavailable))
    }
}
