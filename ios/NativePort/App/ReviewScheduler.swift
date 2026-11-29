import Foundation

// Swift port of Clackpad's Android Fsrs.kt, based on py-fsrs v6.3.2.
// Copyright (c) 2022 Open Spaced Repetition. MIT notice in NOTICE.md.
enum ReviewGrade: Int, CaseIterable {
    case again = 1, hard, good, easy

    var title: String {
        switch self {
        case .again: return "Again"
        case .hard: return "Hard"
        case .good: return "Good"
        case .easy: return "Easy"
        }
    }
}

struct ReviewSchedule: Codable {
    enum State: String, Codable { case learning, review, relearning }
    var state = State.learning
    var step: Int? = 0
    var stability: Double?
    var difficulty: Double?
    var due: Date
    var lastReview: Date?
}

enum ReviewScheduler {
    private static let weights = [
        0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001,
        1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014,
        1.8729, 0.5425, 0.0912, 0.0658, 0.1542
    ]
    private static let day: TimeInterval = 86_400

    static func grade(_ original: ReviewSchedule, as grade: ReviewGrade, at date: Date,
                      fuzz: Bool = true) -> ReviewSchedule {
        let w = weights
        let rating = Double(grade.rawValue)
        var card = original
        let stability: Double
        let difficulty: Double
        if let previous = original.lastReview, let s = original.stability, let d = original.difficulty {
            let days = floor(date.timeIntervalSince(previous) / day)
            if days < 1 {
                let increase = exp(w[17] * (rating - 3 + w[18])) * pow(s, -w[19])
                stability = s * (grade == .again ? increase : max(increase, 1))
            } else {
                let decay = -w[20]
                let factor = pow(0.9, 1 / decay) - 1
                let recall = pow(1 + factor * days / s, decay)
                if grade == .again {
                    let longTerm = w[11] * pow(d, -w[12]) * (pow(s + 1, w[13]) - 1) * exp((1 - recall) * w[14])
                    stability = min(longTerm, s / exp(w[17] * w[18]))
                } else {
                    let hard = grade == .hard ? w[15] : 1
                    let easy = grade == .easy ? w[16] : 1
                    stability = s * (1 + exp(w[8]) * (11 - d) * pow(s, -w[9]) *
                                     (exp((1 - recall) * w[10]) - 1) * hard * easy)
                }
            }
            let damped = d + (10 - d) * (-w[6] * (rating - 3)) / 9
            difficulty = w[7] * (w[4] - exp(w[5] * 3) + 1) + (1 - w[7]) * damped
        } else {
            stability = w[grade.rawValue - 1]
            difficulty = w[4] - exp(w[5] * (rating - 1)) + 1
        }
        let boundedStability = max(0.001, stability)
        card.stability = boundedStability
        card.difficulty = min(10, max(1, difficulty))
        card.lastReview = date

        let interval: TimeInterval
        switch (card.state, grade) {
        case (.review, .again):
            card.state = .relearning
            card.step = 0
            interval = 600
        case (.relearning, .again):
            card.step = 0
            interval = 600
        case (.relearning, .hard):
            interval = 900
        case (.learning, .again):
            card.step = 0
            interval = 60
        case (.learning, .hard):
            interval = card.step == 1 ? 600 : 330
        case (.learning, .good) where card.step == 0:
            card.step = 1
            interval = 600
        default:
            card.state = .review
            card.step = nil
            let days = min(36_500, max(1, boundedStability.rounded(.toNearestOrEven)))
            interval = (fuzz ? fuzzed(days) : days) * day
        }
        card.due = date.addingTimeInterval(interval)
        return card
    }

    private static func fuzzed(_ days: Double) -> Double {
        guard days >= 2.5 else { return days }
        let delta = 1 + 0.15 * min(days - 2.5, 4.5)
            + 0.10 * min(max(0, days - 7), 13) + 0.05 * max(0, days - 20)
        let lower = max(2, (days - delta).rounded(.toNearestOrEven))
        let upper = min(36_500, (days + delta).rounded(.toNearestOrEven))
        return Double(Int.random(in: Int(lower)...Int(upper)))
    }
}
