import Foundation

/// FSRS-6 default weights. Kotlin source: Fsrs.kt (`FsrsParams`).
public enum FsrsParams {
    public static let defaultDecay = 0.1542
    public static let defaults: [Double] = [
        0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001,
        1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014,
        1.8729, 0.5425, 0.0912, 0.0658, defaultDecay,
    ]
    public static let stabilityMin = 0.001
    public static let minDifficulty = 1.0
    public static let maxDifficulty = 10.0
}

/// Kotlin source: Fsrs.kt (`Grade`).
public enum Grade: Int, CaseIterable {
    case again = 1, hard = 2, good = 3, easy = 4
    public var value: Int { rawValue }
    public static func of(_ v: Int) -> Grade { Grade(rawValue: v) ?? .good }
}

/// Kotlin source: Fsrs.kt (`CardState`).
public enum CardState: Int {
    case learning = 1, review = 2, relearning = 3
    public var value: Int { rawValue }
    public static func of(_ v: Int) -> CardState { CardState(rawValue: v) ?? .learning }
}

/// Kotlin source: Fsrs.kt (`FsrsCard`).
public struct FsrsCard: Equatable {
    public var state: CardState = .learning
    public var step: Int? = 0
    public var stability: Double? = nil
    public var difficulty: Double? = nil
    public var due: Int64 = 0
    public var lastReview: Int64? = nil
    public init(state: CardState = .learning, step: Int? = 0, stability: Double? = nil, difficulty: Double? = nil,
                due: Int64 = 0, lastReview: Int64? = nil) {
        self.state = state; self.step = step; self.stability = stability; self.difficulty = difficulty
        self.due = due; self.lastReview = lastReview
    }
}

/// FSRS-6 scheduler (same maths as py-fsrs / the Android port). Kotlin source: Fsrs.kt.
public final class Fsrs {
    public static let dayMs: Int64 = 24 * 60 * 60 * 1000
    private static let fuzzRanges: [(Double, Double, Double)] = [(2.5, 7.0, 0.15), (7.0, 20.0, 0.1), (20.0, .infinity, 0.05)]
    public static let leitnerIntervalDays = [1, 3, 7, 14, 30]

    public let parameters: [Double]
    public let desiredRetention: Double
    public let learningStepsMs: [Int64]
    public let relearningStepsMs: [Int64]
    public let maximumInterval: Int
    public let enableFuzzing: Bool
    private var random: () -> Double
    private var w: [Double] { parameters }
    private let decay: Double
    private let factor: Double

    public init(parameters: [Double] = FsrsParams.defaults, desiredRetention: Double = 0.9,
                learningStepsMs: [Int64] = [60_000, 600_000], relearningStepsMs: [Int64] = [600_000],
                maximumInterval: Int = 36500, enableFuzzing: Bool = true,
                random: @escaping () -> Double = { Double.random(in: 0..<1) }) {
        self.parameters = parameters
        self.desiredRetention = desiredRetention
        self.learningStepsMs = learningStepsMs
        self.relearningStepsMs = relearningStepsMs
        self.maximumInterval = maximumInterval
        self.enableFuzzing = enableFuzzing
        self.random = random
        self.decay = -parameters[20]
        self.factor = pow(0.9, 1.0 / decay) - 1.0
    }

    /// Seeded like Android's `Fsrs(random = Random(seed))` (java.util.Random.nextDouble).
    public convenience init(seed: Int64, enableFuzzing: Bool = true) {
        var r = DataJavaRandom(seed: seed)
        self.init(enableFuzzing: enableFuzzing, random: { r.nextDouble() })
    }

    public static func floorDays(_ ms: Int64) -> Int64 { DataClock.floorDiv(ms, dayMs) }
    static func rint(_ d: Double) -> Int64 { Int64(d.rounded(.toNearestOrEven)) }

    public func retrievability(_ card: FsrsCard, _ now: Int64) -> Double {
        guard let last = card.lastReview, let s = card.stability else { return 0 }
        let elapsed = max(0, Fsrs.floorDays(now - last))
        return pow(1.0 + factor * Double(elapsed) / s, decay)
    }

    public func review(_ card: FsrsCard, _ grade: Grade, _ now: Int64, fuzz: Bool? = nil) -> FsrsCard {
        var state = card.state
        var step = card.step
        var stability = card.stability
        var difficulty = card.difficulty
        let daysSince = card.lastReview.map { Fsrs.floorDays(now - $0) }
        var intervalMs: Int64 = 0

        func advance(_ steps: [Int64], _ curStep: Int) {
            if steps.isEmpty || (curStep >= steps.count && grade != .again) {
                state = .review; step = nil; intervalMs = nextIntervalDays(stability!) * Fsrs.dayMs
                return
            }
            switch grade {
            case .again: step = 0; intervalMs = steps[0]
            case .hard: intervalMs = hardStepInterval(steps, curStep)
            case .good:
                if curStep + 1 == steps.count {
                    state = .review; step = nil; intervalMs = nextIntervalDays(stability!) * Fsrs.dayMs
                } else {
                    step = curStep + 1; intervalMs = steps[curStep + 1]
                }
            case .easy: state = .review; step = nil; intervalMs = nextIntervalDays(stability!) * Fsrs.dayMs
            }
        }
        func update(_ s0: Double, _ d0: Double) {
            if let d = daysSince, d < 1 { stability = shortTermStability(s0, grade) }
            else { stability = nextStability(d0, s0, retrievability(card, now), grade) }
            difficulty = nextDifficulty(d0, grade)
        }

        switch state {
        case .learning:
            let curStep = step ?? 0
            if let s0 = stability, let d0 = difficulty { update(s0, d0) }
            else { stability = initialStability(grade); difficulty = initialDifficulty(grade, clamp: true) }
            advance(learningStepsMs, curStep)
        case .review:
            update(stability!, difficulty!)
            if grade == .again && !relearningStepsMs.isEmpty {
                state = .relearning; step = 0; intervalMs = relearningStepsMs[0]
            } else {
                intervalMs = nextIntervalDays(stability!) * Fsrs.dayMs
            }
        case .relearning:
            let curStep = step ?? 0
            update(stability!, difficulty!)
            advance(relearningStepsMs, curStep)
        }
        if (fuzz ?? enableFuzzing) && state == .review { intervalMs = fuzzedInterval(intervalMs) }
        return FsrsCard(state: state, step: step, stability: stability, difficulty: difficulty, due: now + intervalMs, lastReview: now)
    }

    public func projectedIntervalMs(_ card: FsrsCard, _ grade: Grade, _ now: Int64) -> Int64 {
        review(card, grade, now, fuzz: false).due - now
    }

    private func clampDifficulty(_ d: Double) -> Double { min(max(d, FsrsParams.minDifficulty), FsrsParams.maxDifficulty) }
    private func clampStability(_ s: Double) -> Double { max(s, FsrsParams.stabilityMin) }
    private func initialStability(_ g: Grade) -> Double { clampStability(w[g.value - 1]) }
    private func initialDifficulty(_ g: Grade, clamp: Bool) -> Double {
        let d = w[4] - exp(w[5] * Double(g.value - 1)) + 1.0
        return clamp ? clampDifficulty(d) : d
    }
    private func nextIntervalDays(_ s: Double) -> Int64 {
        let raw = (s / factor) * (pow(desiredRetention, 1.0 / decay) - 1.0)
        return min(max(Fsrs.rint(raw), 1), Int64(maximumInterval))
    }
    private func shortTermStability(_ s: Double, _ g: Grade) -> Double {
        var inc = exp(w[17] * (Double(g.value) - 3 + w[18])) * pow(s, -w[19])
        if g != .again { inc = max(inc, 1.0) }
        return clampStability(s * inc)
    }
    private func nextDifficulty(_ d: Double, _ g: Grade) -> Double {
        let deltaD = -(w[6] * Double(g.value - 3))
        let damped = d + (10.0 - d) * deltaD / 9.0
        return clampDifficulty(w[7] * initialDifficulty(.easy, clamp: false) + (1.0 - w[7]) * damped)
    }
    private func nextStability(_ d: Double, _ s: Double, _ r: Double, _ g: Grade) -> Double {
        clampStability(g == .again ? nextForgetStability(d, s, r) : nextRecallStability(d, s, r, g))
    }
    private func nextForgetStability(_ d: Double, _ s: Double, _ r: Double) -> Double {
        let longTerm = w[11] * pow(d, -w[12]) * (pow(s + 1.0, w[13]) - 1.0) * exp((1.0 - r) * w[14])
        let shortTerm = s / exp(w[17] * w[18])
        return min(longTerm, shortTerm)
    }
    private func nextRecallStability(_ d: Double, _ s: Double, _ r: Double, _ g: Grade) -> Double {
        let hard = g == .hard ? w[15] : 1.0
        let easy = g == .easy ? w[16] : 1.0
        return s * (1.0 + exp(w[8]) * (11.0 - d) * pow(s, -w[9]) * (exp((1.0 - r) * w[10]) - 1.0) * hard * easy)
    }
    private func hardStepInterval(_ steps: [Int64], _ cur: Int) -> Int64 {
        if cur == 0 && steps.count == 1 { return Int64(Double(steps[0]) * 1.5) }
        if cur == 0 && steps.count >= 2 { return Int64(Double(steps[0] + steps[1]) / 2.0) }
        return steps[cur]
    }
    private func fuzzedInterval(_ intervalMs: Int64) -> Int64 {
        let days = Fsrs.floorDays(intervalMs)
        if Double(days) < 2.5 { return intervalMs }
        var delta = 1.0
        for (start, end, f) in Fsrs.fuzzRanges { delta += f * max(min(Double(days), end) - start, 0.0) }
        var minIvl = max(2, Fsrs.rint(Double(days) - delta))
        let maxIvl = min(Fsrs.rint(Double(days) + delta), Int64(maximumInterval))
        minIvl = min(minIvl, maxIvl)
        let picked = random() * Double(maxIvl - minIvl + 1) + Double(minIvl)
        return min(Fsrs.rint(picked), Int64(maximumInterval)) * Fsrs.dayMs
    }

    public static func fromLeitnerBox(_ box: Int, dueAt: Int64, lastReview: Int64?) -> FsrsCard {
        let b = min(max(box, 1), leitnerIntervalDays.count)
        let stability = max(Double(leitnerIntervalDays[b - 1]), FsrsParams.stabilityMin)
        let difficulty = min(max(FsrsParams.defaults[4] - exp(FsrsParams.defaults[5] * Double(Grade.good.value - 1)) + 1.0,
                                 FsrsParams.minDifficulty), FsrsParams.maxDifficulty)
        return FsrsCard(state: .review, step: nil, stability: stability, difficulty: difficulty, due: dueAt, lastReview: lastReview)
    }

    public static func migrateLeitner(_ box: Int, dueAt: Int64) -> FsrsCard {
        if dueAt <= 0 { return FsrsCard(state: .learning, step: 0, stability: nil, difficulty: nil, due: 0, lastReview: nil) }
        let b = min(max(box, 1), leitnerIntervalDays.count)
        return fromLeitnerBox(b, dueAt: dueAt, lastReview: dueAt - Int64(leitnerIntervalDays[b - 1]) * dayMs)
    }
}
