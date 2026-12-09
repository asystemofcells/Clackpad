import Foundation

public struct SymbolCategory: Equatable, Sendable {
    public let name: String
    public let chars: [String]
}

/// The Symbols tab's categories. Ports `SymbolsData.kt` verbatim.
public enum SymbolsData {
    public static let categories: [SymbolCategory] = [
        SymbolCategory(name: "Currency", chars: ["$", "¢", "£", "€", "¥", "₹", "₽", "₩", "₿", "₪", "₫", "₴", "₦", "₱", "₡", "₲", "₵", "₸", "₺", "₼", "₾", "₭", "₮", "₥", "₠", "₧", "₨", "₣", "₤", "৳", "฿", "﷼", "¤", "ƒ", "元", "円", "圓", "₰", "ℳ"]),
        SymbolCategory(name: "Math", chars: ["+", "−", "×", "÷", "=", "≠", "±", "∓", "≈", "≅", "≡", "∝", "≤", "≥", "≪", "≫", "∞", "∑", "∏", "∫", "∮", "√", "∛", "∜", "∂", "∇", "∆", "°", "′", "″", "π", "µ", "∈", "∉", "∋", "∪", "∩", "⊂", "⊃", "⊆", "⊇", "∀", "∃", "∄", "∧", "∨", "¬", "⊕", "⊗", "⋅", "∘", "∅", "ℝ", "ℤ", "ℕ", "ℚ", "ℂ"]),
        SymbolCategory(name: "Arrows", chars: ["←", "→", "↑", "↓", "↔", "↕", "↖", "↗", "↘", "↙", "⇐", "⇒", "⇑", "⇓", "⇔", "⇕", "↩", "↪", "↺", "↻", "⤴", "⤵", "➜", "➤", "➔", "⟶", "⟵", "»", "«", "‹", "›", "▲", "▼", "◀", "▶"]),
        SymbolCategory(name: "Punctuation", chars: ["…", "—", "–", "‑", "•", "·", "‣", "⁃", "¶", "§", "†", "‡", "※", "‽", "¿", "¡", "‘", "’", "“", "”", "„", "‚", "«", "»", "‹", "›", "⟨", "⟩", "⸢", "⸣", "⁝", "⁞", "‖", "⌇"]),
        SymbolCategory(name: "Brackets", chars: ["(", ")", "[", "]", "{", "}", "⟨", "⟩", "⌈", "⌉", "⌊", "⌋", "「", "」", "『", "』", "【", "】", "〔", "〕", "〈", "〉", "﹙", "﹚", "⦃", "⦄", "⟦", "⟧"]),
        SymbolCategory(name: "Greek", chars: ["α", "β", "γ", "δ", "ε", "ζ", "η", "θ", "ι", "κ", "λ", "μ", "ν", "ξ", "ο", "π", "ρ", "σ", "ς", "τ", "υ", "φ", "χ", "ψ", "ω", "Α", "Β", "Γ", "Δ", "Ε", "Ζ", "Η", "Θ", "Λ", "Ξ", "Π", "Σ", "Φ", "Ψ", "Ω"]),
        SymbolCategory(name: "Numbers", chars: ["½", "⅓", "⅔", "¼", "¾", "⅕", "⅛", "⅜", "⅝", "⅞", "⁰", "¹", "²", "³", "⁴", "⁵", "⁶", "⁷", "⁸", "⁹", "⁺", "⁻", "⁼", "⁽", "⁾", "₀", "₁", "₂", "₃", "₄", "₅", "₆", "₇", "₈", "₉", "①", "②", "③", "④", "⑤", "Ⅰ", "Ⅱ", "Ⅲ", "Ⅳ", "Ⅴ", "Ⅹ"]),
        SymbolCategory(name: "Marks", chars: ["©", "®", "™", "℠", "℗", "°", "✓", "✔", "✗", "✘", "★", "☆", "♥", "♦", "♣", "♠", "♪", "♫", "☺", "☹", "⚡", "☀", "☁", "☂", "☎", "✉", "✈", "⌘", "⌥", "⇧", "⌫", "⏎", "⎋", "№", "‰", "‱", "¤", "✦", "✧", "❖", "◆", "●", "○", "■", "□", "▪", "▫"]),
    ]
    public static var totalCount: Int { categories.reduce(0) { $0 + $1.chars.count } }
}

/// Emoji tab data: categories, keyword search and recents. Ports `EmojiCatalog.kt`.
/// Category 0 is "recently used" (stored in the `clackpad_recent_emoji_v1` pref, a JSON
/// array, the key Android uses), categories 1... are `literalCategories`.
public enum EmojiCatalog {
    public static let categoryIcons: [String] = ["🕐", "😀", "👍", "🐱", "🍔", "⚽", "✈️", "💡", "❤️", "🚩"]
    public static let categoryNames: [String] = ["recently used", "smileys and emotion", "people and body", "animals and nature", "food and drink", "activities and sports", "travel and places", "objects", "symbols", "flags"]
    public static let literalCategories: [[String]] = [
        ["😀", "😁", "😂", "🤣", "😊", "😇", "🙂", "🙃", "😉", "😍", "🥰", "😘", "😗", "😜", "🤪", "🤨", "🧐", "🤓", "😎", "🥳", "😏", "😒", "😞", "😔", "😟", "😕", "🙁", "😣", "😖", "😫", "😩", "🥺", "😢", "😭", "😤", "😠", "😡", "🤯", "😳", "🥵", "🥶", "😱", "😨", "😰", "😥", "😓", "🤗", "🤔", "🤭", "🤫", "😬", "🙄", "😴", "🤤", "😪", "🥴", "😵", "🤐"],
        ["👍", "👎", "👌", "🤌", "🤏", "✌️", "🤞", "🤟", "🤘", "🤙", "👈", "👉", "👆", "👇", "☝️", "👋", "🤚", "🖐️", "✋", "🖖", "👏", "🙌", "🙏", "🤝", "💪", "🦾", "👀", "🫶", "❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "🤍", "💔", "💯", "✨"],
        ["🐶", "🐱", "🐭", "🐹", "🐰", "🦊", "🐻", "🐼", "🐨", "🐯", "🦁", "🐮", "🐷", "🐸", "🐵", "🐔", "🐧", "🐦", "🐤", "🦄", "🐴", "🦋", "🐌", "🐝", "🐢", "🐙", "🐬", "🐳", "🐟", "🌵", "🌲", "🌴", "🌸", "🌺", "🌻", "🌹", "🍀", "🍁"],
        ["🍏", "🍎", "🍐", "🍊", "🍋", "🍌", "🍉", "🍇", "🍓", "🫐", "🍒", "🍑", "🥭", "🍍", "🥥", "🥝", "🍅", "🥑", "🍔", "🍟", "🍕", "🌭", "🥪", "🌮", "🌯", "🍜", "🍝", "🍣", "🍦", "🍩", "🍪", "🎂", "🍰", "🍫", "🍬", "🍭", "☕", "🍺"],
        ["⚽", "🏀", "🏈", "⚾", "🎾", "🏐", "🏉", "🎱", "🏓", "🏸", "🥅", "🏒", "🏑", "🏏", "⛳", "🏹", "🎣", "🥊", "🥋", "🎽", "⛸️", "🛹", "🎿", "🏂", "🏋️", "🤸", "⛹️", "🚴", "🏆", "🥇", "🥈", "🥉", "🎮", "🎲", "🎯", "🎸", "🎺", "🎳"],
        ["🚗", "🚕", "🚙", "🚌", "🚓", "🚑", "🚒", "🚜", "🏍️", "🚲", "✈️", "🚀", "🛸", "🚁", "⛵", "🚤", "🛳️", "⚓", "🚦", "🗺️", "🗽", "🗼", "🏰", "🎡", "🎢", "🎠", "🏖️", "🏝️", "🏔️", "🌋", "🗻", "🏕️", "🌅", "🌄", "🌇", "🌃", "🌉", "🌌"],
        ["⌚", "📱", "💻", "⌨️", "🖥️", "🖨️", "🖱️", "💽", "💾", "📷", "📸", "🎥", "📺", "📻", "🎙️", "⏰", "💡", "🔦", "🔋", "🔌", "💵", "💰", "🛒", "🔧", "🔨", "🧰", "🔑", "🔒", "📌", "📎", "✂️", "📝", "📚", "📖", "✏️", "🖊️", "📅", "📦"],
        ["❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "🤍", "🤎", "💔", "❣️", "💕", "💞", "💓", "💗", "💖", "💘", "💝", "✅", "❌", "⭐", "🌟", "🔥", "💥", "💫", "⚡", "☀️", "🌙", "🌠", "♻️", "✔️", "➕", "➖", "❓", "❗", "💲", "🔔", "🎵"],
        ["🚩", "🏁", "🏳️", "🏴", "🏳️‍🌈", "🇺🇸", "🇬🇧", "🇨🇦", "🇮🇳", "🇯🇵", "🇰🇷", "🇨🇳", "🇫🇷", "🇩🇪", "🇮🇹", "🇪🇸", "🇧🇷", "🇲🇽", "🇦🇺", "🇷🇺", "🇿🇦", "🇳🇬", "🇪🇬", "🇸🇦", "🇦🇪", "🇸🇬", "🇮🇩", "🇹🇭"],
    ]

    static let keywordRows: [String] = [
        "😀 grin smile happy face", "😁 beam grin smile teeth", "😂 joy laugh tears cry funny", "🤣 rofl laugh funny rolling", "😊 blush smile happy", "😇 angel innocent halo",
        "🙂 slight smile", "🙃 upside down silly", "😉 wink", "😍 heart eyes love", "🥰 love hearts adore", "😘 kiss blow",
        "😗 kiss", "😜 tongue wink silly", "🤪 zany crazy silly", "🤨 raised eyebrow suspicious", "🧐 monocle inspect curious", "🤓 nerd geek glasses",
        "😎 cool sunglasses", "🥳 party celebrate birthday", "😏 smirk sly", "😒 unamused meh annoyed", "😞 disappointed sad", "😔 pensive sad",
        "😟 worried", "😕 confused", "🙁 frown sad", "😣 persevere struggle", "😖 confounded", "😫 tired weary",
        "😩 weary tired", "🥺 pleading puppy beg", "😢 cry sad tear", "😭 sob cry bawling", "😤 huff triumph steam angry", "😠 angry mad",
        "😡 rage angry mad furious", "🤯 mind blown shocked", "😳 flushed embarrassed shock", "🥵 hot heat sweat", "🥶 cold freezing", "😱 scream fear shock",
        "😨 fearful scared", "😰 anxious sweat nervous", "😥 sad relieved", "😓 sweat downcast", "🤗 hug hugging", "🤔 thinking think hmm",
        "🤭 giggle oops hand mouth", "🤫 shush quiet secret", "😬 grimace awkward", "🙄 eye roll annoyed", "😴 sleep zzz tired", "🤤 drool",
        "😪 sleepy tired", "🥴 woozy drunk", "😵 dizzy knocked out", "🤐 zipper mouth quiet", "👍 thumbs up yes like ok", "👎 thumbs down no dislike",
        "👌 ok perfect hand", "🤌 pinched fingers italian", "🤏 pinch small little", "✌️ peace victory", "🤞 fingers crossed luck", "🤟 love you hand",
        "🤘 rock horns", "🤙 call me shaka", "👈 point left", "👉 point right", "👆 point up", "👇 point down",
        "☝️ point up index", "👋 wave hi hello bye", "🤚 raised back hand", "🖐️ hand fingers splayed", "✋ hand stop high five", "🖖 vulcan spock",
        "👏 clap applause", "🙌 raise hands praise celebrate", "🙏 pray thanks please", "🤝 handshake deal agree", "💪 muscle strong flex", "🦾 mechanical arm robot",
        "👀 eyes look see", "🫶 heart hands love", "❤️ red heart love", "🧡 orange heart", "💛 yellow heart", "💚 green heart",
        "💙 blue heart", "💜 purple heart", "🖤 black heart", "🤍 white heart", "🤎 brown heart", "💔 broken heart sad",
        "💯 hundred perfect score", "✨ sparkles shine stars", "🐶 dog puppy", "🐱 cat kitten", "🐭 mouse", "🐹 hamster",
        "🐰 rabbit bunny", "🦊 fox", "🐻 bear", "🐼 panda", "🐨 koala", "🐯 tiger",
        "🦁 lion", "🐮 cow", "🐷 pig", "🐸 frog", "🐵 monkey", "🐔 chicken hen",
        "🐧 penguin", "🐦 bird", "🐤 chick baby bird", "🦄 unicorn", "🐴 horse", "🦋 butterfly",
        "🐌 snail", "🐝 bee honey", "🐢 turtle", "🐙 octopus", "🐬 dolphin", "🐳 whale",
        "🐟 fish", "🌵 cactus", "🌲 tree evergreen", "🌴 palm tree beach", "🌸 blossom flower cherry", "🌺 hibiscus flower",
        "🌻 sunflower flower", "🌹 rose flower", "🍀 clover luck shamrock", "🍁 maple leaf autumn", "🍏 green apple", "🍎 apple red fruit",
        "🍐 pear", "🍊 orange tangerine", "🍋 lemon", "🍌 banana", "🍉 watermelon", "🍇 grapes",
        "🍓 strawberry", "🫐 blueberries berry", "🍒 cherries", "🍑 peach", "🥭 mango", "🍍 pineapple",
        "🥥 coconut", "🥝 kiwi", "🍅 tomato", "🥑 avocado", "🍔 burger hamburger", "🍟 fries chips",
        "🍕 pizza", "🌭 hot dog", "🥪 sandwich", "🌮 taco", "🌯 burrito wrap", "🍜 ramen noodles soup",
        "🍝 pasta spaghetti", "🍣 sushi", "🍦 ice cream", "🍩 donut doughnut", "🍪 cookie biscuit", "🎂 birthday cake",
        "🍰 cake slice", "🍫 chocolate", "🍬 candy sweet", "🍭 lollipop", "☕ coffee tea hot drink", "🍺 beer pint",
        "⚽ soccer football", "🏀 basketball", "🏈 american football", "⚾ baseball", "🎾 tennis", "🏐 volleyball",
        "🏉 rugby", "🎱 pool billiards eight ball", "🏓 ping pong table tennis", "🏸 badminton", "🥅 goal net", "🏒 ice hockey",
        "🏑 field hockey", "🏏 cricket", "⛳ golf", "🏹 archery bow arrow", "🎣 fishing", "🥊 boxing glove",
        "🥋 martial arts karate judo", "🎽 running shirt", "⛸️ ice skate", "🛹 skateboard", "🎿 ski", "🏂 snowboard",
        "🏋️ weight lifting gym", "🤸 cartwheel gymnastics", "⛹️ basketball player", "🚴 cycling bike", "🏆 trophy win", "🥇 gold medal first",
        "🥈 silver medal second", "🥉 bronze medal third", "🎮 game controller gaming", "🎲 dice game", "🎯 dart target bullseye", "🎸 guitar music",
        "🎺 trumpet music", "🚗 car", "🚕 taxi cab", "🚙 suv car", "🚌 bus", "🚓 police car",
        "🚑 ambulance", "🚒 fire engine truck", "🚜 tractor", "🏍️ motorcycle", "🚲 bicycle bike", "✈️ airplane flight travel",
        "🚀 rocket launch", "🛸 ufo saucer alien", "🚁 helicopter", "⛵ sailboat", "🚤 speedboat", "🛳️ ship cruise",
        "⚓ anchor", "🚦 traffic light", "🗺️ map", "🗽 statue liberty", "🗼 tower eiffel", "🏰 castle",
        "🎡 ferris wheel", "🎢 roller coaster", "🎠 carousel", "🏖️ beach", "🏝️ island", "🏔️ mountain snow",
        "🌋 volcano", "🗻 fuji mountain", "🏕️ camping tent", "🌅 sunrise", "🌄 sunrise mountains", "🌇 sunset city",
        "🌃 night city", "🌉 bridge night", "🌌 milky way galaxy stars", "⌚ watch time", "📱 phone mobile", "💻 laptop computer",
        "⌨️ keyboard", "🖥️ desktop computer monitor", "🖨️ printer", "🖱️ computer mouse", "💽 minidisc", "💾 floppy save disk",
        "📷 camera photo", "📸 camera flash photo", "🎥 movie camera film", "📺 tv television", "📻 radio", "🎙️ microphone studio",
        "⏰ alarm clock time", "💡 light bulb idea", "🔦 flashlight torch", "🔋 battery", "🔌 plug power", "💵 money dollar cash",
        "💰 money bag", "🛒 cart shopping", "🔧 wrench tool", "🔨 hammer tool", "🧰 toolbox", "🔑 key",
        "🔒 lock secure", "📌 pin", "📎 paperclip", "✂️ scissors cut", "📝 memo note write", "📚 books",
        "📖 book open read", "✏️ pencil write", "🖊️ pen write", "📅 calendar date", "📦 package box parcel", "❣️ heart exclamation",
        "💕 two hearts love", "💞 revolving hearts", "💓 beating heart", "💗 growing heart", "💖 sparkling heart", "💘 heart arrow cupid",
        "💝 heart gift", "✅ check tick done yes", "❌ cross no wrong", "⭐ star", "🌟 glowing star", "🔥 fire lit hot",
        "💥 boom explosion", "💫 dizzy star", "⚡ zap lightning bolt", "☀️ sun sunny", "🌙 moon night", "♻️ recycle",
        "✔️ check tick", "➕ plus add", "➖ minus", "❓ question mark", "❗ exclamation mark", "💲 dollar sign money",
        "🔔 bell notification", "🎵 music note", "🚩 red flag", "🏁 chequered flag finish race", "🏳️ white flag", "🏴 black flag",
        "🏳️‍🌈 rainbow pride flag", "🇺🇸 usa united states america", "🇬🇧 uk britain england", "🇨🇦 canada", "🇮🇳 india", "🇯🇵 japan",
        "🇰🇷 korea", "🇨🇳 china", "🇫🇷 france", "🇩🇪 germany", "🇮🇹 italy", "🇪🇸 spain",
        "🇧🇷 brazil", "🇲🇽 mexico", "🇦🇺 australia", "🇷🇺 russia", "🇿🇦 south africa", "🇳🇬 nigeria",
        "🇪🇬 egypt", "🇸🇦 saudi arabia", "🇦🇪 uae emirates", "🇸🇬 singapore", "🇮🇩 indonesia", "🇹🇭 thailand",
        "🎳 bowling", "🌠 shooting star wish",
    ]

    static let keywordMap: [String: String] = {
        var m: [String: String] = [:]
        for row in keywordRows {
            guard let sp = row.firstIndex(of: " ") else { continue }
            m[String(row[..<sp])] = String(row[row.index(after: sp)...])
        }
        return m
    }()

    private static let searchIndex: [(emoji: String, haystack: String)] = {
        var out: [(String, String)] = []
        var seen = Set<String>()
        for (c, list) in literalCategories.enumerated() {
            let name = categoryNames[c + 1].lowercased()
            for e in list where !e.isEmpty && seen.insert(e).inserted {
                out.append((e, ((keywordMap[e] ?? "") + " " + name).lowercased()))
            }
        }
        return out
    }()

    public static var uniqueGlyphCount: Int { searchIndex.count }

    /// Every whitespace token must appear in the emoji's keywords + category name.
    public static func search(_ query: String) -> [String] {
        let toks = query.lowercased().split(whereSeparator: { $0.isWhitespace }).map(String.init)
        if toks.isEmpty { return [] }
        return searchIndex.filter { e in toks.allSatisfy { e.haystack.contains($0) } }.map { $0.emoji }
    }

    public static let recentKey = "clackpad_recent_emoji_v1"
    public static let recentMax = 30

    public static func recent(_ prefs: Prefs) -> [String] {
        guard let raw = prefs.optionalString(recentKey),
              let arr = (try? JSONSerialization.jsonObject(with: Data(raw.utf8))) as? [Any] else { return [] }
        return Array(arr.compactMap { $0 as? String }.prefix(recentMax))
    }

    /// Never recorded in private fields.
    public static func recordRecent(_ prefs: Prefs, _ emoji: String, isPrivate: Bool) {
        if isPrivate || emoji.isEmpty { return }
        var list = recent(prefs)
        list.removeAll { $0 == emoji }
        list.insert(emoji, at: 0)
        if list.count > recentMax { list.removeLast(list.count - recentMax) }
        if let d = try? JSONSerialization.data(withJSONObject: list) { prefs.set(recentKey, String(decoding: d, as: UTF8.self)) }
    }

    /// Emoji for a tab index: 0 = recents, 1... = literal categories.
    public static func emoji(forCategory i: Int, prefs: Prefs) -> [String] {
        if i == 0 { return recent(prefs) }
        return literalCategories.indices.contains(i - 1) ? literalCategories[i - 1] : []
    }
}
