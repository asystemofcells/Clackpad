package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Paint
import org.json.JSONArray

/**
 * item4-c — EMOJI DATA + LOGIC, ported verbatim from `assets/keyboard.html`'s
 * `EMOJI_CATS`/`EMOJI_CAT_NAMES`/`EMOJI_KW_RAW`/`emojiSearch`/`RECENT_EMOJI`
 * (~3606-3793, ~8704-8720). This object is UI-agnostic — see [ToolsTabEmoji]
 * for the surface that actually draws a picker against it.
 *
 * DELIBERATE DIVERGENCE FROM keyboard.html'S OWN SHAPE: in the JS, "emoji" is
 * not a tools-panel tab at all — `NAV_TABS` (keyboard.html ~11560-11575) has
 * no emoji entry. It is a whole KEYBOARD MODE (`portEmoji`): tapping the
 * emoji key swaps the ENTIRE key grid into a category picker (`paintEmojiMode`,
 * ~8744, entered via `repaintKeys`'s `if(portEmoji){paintEmojiMode();return;}`
 * branch, ~8726) with the magnified/matching glyphs painted into the
 * suggestion strip above by `refreshSugg()`. Porting that shape 1:1 would mean
 * a second `NativeKeyboardView` layer alongside its existing `symLayer` — a
 * much larger change than this task's own files list implies (`ToolsTabEmoji.kt`
 * + `EmojiCatalog.kt`, registered through `ToolsTabs`/`NativeToolsPanel`, the
 * same machinery every other tools-panel tab already uses). This port instead
 * ships the emoji picker as an ordinary tools-panel TAB: the function row's
 * "emoji" token, which used to fall through to the "coming soon" toast (see
 * `HorizKeebService.nativeComingSoon`'s own doc), now resolves through
 * `ToolsTabs.TOKEN_TO_TAB` to this tab exactly like "clip"/"gif"/"ai" already
 * do. The DATA below is still full parity with keyboard.html; only the
 * container it's shown in differs — see [ToolsTabEmoji]'s own doc for the
 * UI-shape rationale in full.
 */
object EmojiCatalog {

    /** Category count including the live Recent pseudo-category at index 0 —
     *  9 literal categories + Recent = 10, mirroring `EMOJI_CATS.length`
     *  after keyboard.html's P7.2 Recent-prepend (see that file's own
     *  comment above `EMOJI_CATS`, ~3606-3616). */
    const val CATEGORY_COUNT = 10

    /** Category tab icons, index 0 = the live Recent pseudo-category, 1..9 the
     *  literal categories — verbatim EMOJI_CATS `ic` fields (keyboard.html ~3617-3628). */
    val CATEGORY_ICONS: List<String> = listOf(
        "🕐", "😀", "👍", "🐱", "🍔", "⚽", "✈️", "💡", "❤️", "🚩"
    )

    /** Verbatim EMOJI_CAT_NAMES (keyboard.html ~3633-3634). */
    val CATEGORY_NAMES: List<String> = listOf(
        "recently used", "smileys and emotion", "people and body", "animals and nature", "food and drink", "activities and sports", "travel and places", "objects", "symbols", "flags"
    )

    /** The 9 literal categories' emoji lists, verbatim EMOJI_CATS[1..9] `list`
     *  fields (keyboard.html ~3617-3628) — index 0 here is category INDEX 1 in
     *  the JS (JS index 0 is the live Recent pseudo-category, not a literal list).
     *  353 total slots across the 9 lists (58+39+38*6+28), matching the JS 1:1. */
    val LITERAL_CATEGORIES: List<List<String>> = listOf(
        listOf("😀", "😁", "😂", "🤣", "😊", "😇", "🙂", "🙃", "😉", "😍", "🥰", "😘", "😗", "😜", "🤪", "🤨", "🧐", "🤓", "😎", "🥳", "😏", "😒", "😞", "😔", "😟", "😕", "🙁", "😣", "😖", "😫", "😩", "🥺", "😢", "😭", "😤", "😠", "😡", "🤯", "😳", "🥵", "🥶", "😱", "😨", "😰", "😥", "😓", "🤗", "🤔", "🤭", "🤫", "😬", "🙄", "😴", "🤤", "😪", "🥴", "😵", "🤐"),
        listOf("👍", "👎", "👌", "🤌", "🤏", "✌️", "🤞", "🤟", "🤘", "🤙", "👈", "👉", "👆", "👇", "☝️", "👋", "🤚", "🖐️", "✋", "🖖", "👏", "🙌", "🙏", "🤝", "💪", "🦾", "👀", "🫶", "❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "🤍", "💔", "💯", "✨"),
        listOf("🐶", "🐱", "🐭", "🐹", "🐰", "🦊", "🐻", "🐼", "🐨", "🐯", "🦁", "🐮", "🐷", "🐸", "🐵", "🐔", "🐧", "🐦", "🐤", "🦄", "🐴", "🦋", "🐌", "🐝", "🐢", "🐙", "🐬", "🐳", "🐟", "🌵", "🌲", "🌴", "🌸", "🌺", "🌻", "🌹", "🍀", "🍁"),
        listOf("🍏", "🍎", "🍐", "🍊", "🍋", "🍌", "🍉", "🍇", "🍓", "🫐", "🍒", "🍑", "🥭", "🍍", "🥥", "🥝", "🍅", "🥑", "🍔", "🍟", "🍕", "🌭", "🥪", "🌮", "🌯", "🍜", "🍝", "🍣", "🍦", "🍩", "🍪", "🎂", "🍰", "🍫", "🍬", "🍭", "☕", "🍺"),
        listOf("⚽", "🏀", "🏈", "⚾", "🎾", "🏐", "🏉", "🎱", "🏓", "🏸", "🥅", "🏒", "🏑", "🏏", "⛳", "🏹", "🎣", "🥊", "🥋", "🎽", "⛸️", "🛹", "🎿", "🏂", "🏋️", "🤸", "⛹️", "🚴", "🏆", "🥇", "🥈", "🥉", "🎮", "🎲", "🎯", "🎸", "🎺", "🎳"),
        listOf("🚗", "🚕", "🚙", "🚌", "🚓", "🚑", "🚒", "🚜", "🏍️", "🚲", "✈️", "🚀", "🛸", "🚁", "⛵", "🚤", "🛳️", "⚓", "🚦", "🗺️", "🗽", "🗼", "🏰", "🎡", "🎢", "🎠", "🏖️", "🏝️", "🏔️", "🌋", "🗻", "🏕️", "🌅", "🌄", "🌇", "🌃", "🌉", "🌌"),
        listOf("⌚", "📱", "💻", "⌨️", "🖥️", "🖨️", "🖱️", "💽", "💾", "📷", "📸", "🎥", "📺", "📻", "🎙️", "⏰", "💡", "🔦", "🔋", "🔌", "💵", "💰", "🛒", "🔧", "🔨", "🧰", "🔑", "🔒", "📌", "📎", "✂️", "📝", "📚", "📖", "✏️", "🖊️", "📅", "📦"),
        listOf("❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "🤍", "🤎", "💔", "❣️", "💕", "💞", "💓", "💗", "💖", "💘", "💝", "✅", "❌", "⭐", "🌟", "🔥", "💥", "💫", "⚡", "☀️", "🌙", "🌠", "♻️", "✔️", "➕", "➖", "❓", "❗", "💲", "🔔", "🎵"),
        listOf("🚩", "🏁", "🏳️", "🏴", "🏳️‍🌈", "🇺🇸", "🇬🇧", "🇨🇦", "🇮🇳", "🇯🇵", "🇰🇷", "🇨🇳", "🇫🇷", "🇩🇪", "🇮🇹", "🇪🇸", "🇧🇷", "🇲🇽", "🇦🇺", "🇷🇺", "🇿🇦", "🇳🇬", "🇪🇬", "🇸🇦", "🇦🇪", "🇸🇬", "🇮🇩", "🇹🇭"),
    )

    /** Verbatim EMOJI_KW_RAW (keyboard.html ~3658-3745): "<emoji> <keywords>"
     *  per entry. NOTE: keyboard.html's own comment above that table (line ~3646)
     *  says "342 of them" — that prose is stale versus the table's ACTUAL
     *  content, which is what this port mirrors verbatim: parsing EMOJI_CATS
     *  (9 literal categories, 353 total slots) and de-duplicating by exact-string
     *  equality yields 344 unique emoji (9 heart-family glyphs — orange/yellow/
     *  green/blue/purple/black/white heart, red heart, broken heart — appear in
     *  both the 'People & Body' and 'Symbols' categories), and EMOJI_KW_RAW has
     *  exactly that many rows, one per unique glyph, zero duplicates. */
    private val EMOJI_KW_RAW: Array<String> = arrayOf(
        "😀 grin smile happy face", "😁 beam grin smile teeth", "😂 joy laugh tears cry funny",
        "🤣 rofl laugh funny rolling", "😊 blush smile happy", "😇 angel innocent halo", "🙂 slight smile",
        "🙃 upside down silly", "😉 wink", "😍 heart eyes love", "🥰 love hearts adore", "😘 kiss blow", "😗 kiss",
        "😜 tongue wink silly", "🤪 zany crazy silly", "🤨 raised eyebrow suspicious", "🧐 monocle inspect curious",
        "🤓 nerd geek glasses", "😎 cool sunglasses", "🥳 party celebrate birthday", "😏 smirk sly",
        "😒 unamused meh annoyed", "😞 disappointed sad", "😔 pensive sad", "😟 worried", "😕 confused", "🙁 frown sad",
        "😣 persevere struggle", "😖 confounded", "😫 tired weary", "😩 weary tired", "🥺 pleading puppy beg",
        "😢 cry sad tear", "😭 sob cry bawling", "😤 huff triumph steam angry", "😠 angry mad",
        "😡 rage angry mad furious", "🤯 mind blown shocked", "😳 flushed embarrassed shock", "🥵 hot heat sweat",
        "🥶 cold freezing", "😱 scream fear shock", "😨 fearful scared", "😰 anxious sweat nervous", "😥 sad relieved",
        "😓 sweat downcast", "🤗 hug hugging", "🤔 thinking think hmm", "🤭 giggle oops hand mouth",
        "🤫 shush quiet secret", "😬 grimace awkward", "🙄 eye roll annoyed", "😴 sleep zzz tired", "🤤 drool",
        "😪 sleepy tired", "🥴 woozy drunk", "😵 dizzy knocked out", "🤐 zipper mouth quiet",
        "👍 thumbs up yes like ok", "👎 thumbs down no dislike", "👌 ok perfect hand", "🤌 pinched fingers italian",
        "🤏 pinch small little", "✌️ peace victory", "🤞 fingers crossed luck", "🤟 love you hand", "🤘 rock horns",
        "🤙 call me shaka", "👈 point left", "👉 point right", "👆 point up", "👇 point down", "☝️ point up index",
        "👋 wave hi hello bye", "🤚 raised back hand", "🖐️ hand fingers splayed", "✋ hand stop high five",
        "🖖 vulcan spock", "👏 clap applause", "🙌 raise hands praise celebrate", "🙏 pray thanks please",
        "🤝 handshake deal agree", "💪 muscle strong flex", "🦾 mechanical arm robot", "👀 eyes look see",
        "🫶 heart hands love", "❤️ red heart love", "🧡 orange heart", "💛 yellow heart", "💚 green heart",
        "💙 blue heart", "💜 purple heart", "🖤 black heart", "🤍 white heart", "🤎 brown heart", "💔 broken heart sad",
        "💯 hundred perfect score", "✨ sparkles shine stars", "🐶 dog puppy", "🐱 cat kitten", "🐭 mouse", "🐹 hamster",
        "🐰 rabbit bunny", "🦊 fox", "🐻 bear", "🐼 panda", "🐨 koala", "🐯 tiger", "🦁 lion", "🐮 cow", "🐷 pig", "🐸 frog",
        "🐵 monkey", "🐔 chicken hen", "🐧 penguin", "🐦 bird", "🐤 chick baby bird", "🦄 unicorn", "🐴 horse",
        "🦋 butterfly", "🐌 snail", "🐝 bee honey", "🐢 turtle", "🐙 octopus", "🐬 dolphin", "🐳 whale", "🐟 fish",
        "🌵 cactus", "🌲 tree evergreen", "🌴 palm tree beach", "🌸 blossom flower cherry", "🌺 hibiscus flower",
        "🌻 sunflower flower", "🌹 rose flower", "🍀 clover luck shamrock", "🍁 maple leaf autumn", "🍏 green apple",
        "🍎 apple red fruit", "🍐 pear", "🍊 orange tangerine", "🍋 lemon", "🍌 banana", "🍉 watermelon", "🍇 grapes",
        "🍓 strawberry", "🫐 blueberries berry", "🍒 cherries", "🍑 peach", "🥭 mango", "🍍 pineapple", "🥥 coconut",
        "🥝 kiwi", "🍅 tomato", "🥑 avocado", "🍔 burger hamburger", "🍟 fries chips", "🍕 pizza", "🌭 hot dog",
        "🥪 sandwich", "🌮 taco", "🌯 burrito wrap", "🍜 ramen noodles soup", "🍝 pasta spaghetti", "🍣 sushi",
        "🍦 ice cream", "🍩 donut doughnut", "🍪 cookie biscuit", "🎂 birthday cake", "🍰 cake slice", "🍫 chocolate",
        "🍬 candy sweet", "🍭 lollipop", "☕ coffee tea hot drink", "🍺 beer pint", "⚽ soccer football",
        "🏀 basketball", "🏈 american football", "⚾ baseball", "🎾 tennis", "🏐 volleyball", "🏉 rugby",
        "🎱 pool billiards eight ball", "🏓 ping pong table tennis", "🏸 badminton", "🥅 goal net", "🏒 ice hockey",
        "🏑 field hockey", "🏏 cricket", "⛳ golf", "🏹 archery bow arrow", "🎣 fishing", "🥊 boxing glove",
        "🥋 martial arts karate judo", "🎽 running shirt", "⛸️ ice skate", "🛹 skateboard", "🎿 ski", "🏂 snowboard",
        "🏋️ weight lifting gym", "🤸 cartwheel gymnastics", "⛹️ basketball player", "🚴 cycling bike",
        "🏆 trophy win", "🥇 gold medal first", "🥈 silver medal second", "🥉 bronze medal third",
        "🎮 game controller gaming", "🎲 dice game", "🎯 dart target bullseye", "🎸 guitar music", "🎺 trumpet music",
        "🚗 car", "🚕 taxi cab", "🚙 suv car", "🚌 bus", "🚓 police car", "🚑 ambulance", "🚒 fire engine truck",
        "🚜 tractor", "🏍️ motorcycle", "🚲 bicycle bike", "✈️ airplane flight travel", "🚀 rocket launch",
        "🛸 ufo saucer alien", "🚁 helicopter", "⛵ sailboat", "🚤 speedboat", "🛳️ ship cruise", "⚓ anchor",
        "🚦 traffic light", "🗺️ map", "🗽 statue liberty", "🗼 tower eiffel", "🏰 castle", "🎡 ferris wheel",
        "🎢 roller coaster", "🎠 carousel", "🏖️ beach", "🏝️ island", "🏔️ mountain snow", "🌋 volcano",
        "🗻 fuji mountain", "🏕️ camping tent", "🌅 sunrise", "🌄 sunrise mountains", "🌇 sunset city", "🌃 night city",
        "🌉 bridge night", "🌌 milky way galaxy stars", "⌚ watch time", "📱 phone mobile", "💻 laptop computer",
        "⌨️ keyboard", "🖥️ desktop computer monitor", "🖨️ printer", "🖱️ computer mouse", "💽 minidisc",
        "💾 floppy save disk", "📷 camera photo", "📸 camera flash photo", "🎥 movie camera film", "📺 tv television",
        "📻 radio", "🎙️ microphone studio", "⏰ alarm clock time", "💡 light bulb idea", "🔦 flashlight torch",
        "🔋 battery", "🔌 plug power", "💵 money dollar cash", "💰 money bag", "🛒 cart shopping", "🔧 wrench tool",
        "🔨 hammer tool", "🧰 toolbox", "🔑 key", "🔒 lock secure", "📌 pin", "📎 paperclip", "✂️ scissors cut",
        "📝 memo note write", "📚 books", "📖 book open read", "✏️ pencil write", "🖊️ pen write", "📅 calendar date",
        "📦 package box parcel", "❣️ heart exclamation", "💕 two hearts love", "💞 revolving hearts",
        "💓 beating heart", "💗 growing heart", "💖 sparkling heart", "💘 heart arrow cupid", "💝 heart gift",
        "✅ check tick done yes", "❌ cross no wrong", "⭐ star", "🌟 glowing star", "🔥 fire lit hot",
        "💥 boom explosion", "💫 dizzy star", "⚡ zap lightning bolt", "☀️ sun sunny", "🌙 moon night", "♻️ recycle",
        "✔️ check tick", "➕ plus add", "➖ minus", "❓ question mark", "❗ exclamation mark", "💲 dollar sign money",
        "🔔 bell notification", "🎵 music note", "🚩 red flag", "🏁 chequered flag finish race", "🏳️ white flag",
        "🏴 black flag", "🏳️‍🌈 rainbow pride flag", "🇺🇸 usa united states america", "🇬🇧 uk britain england",
        "🇨🇦 canada", "🇮🇳 india", "🇯🇵 japan", "🇰🇷 korea", "🇨🇳 china", "🇫🇷 france", "🇩🇪 germany", "🇮🇹 italy",
        "🇪🇸 spain", "🇧🇷 brazil", "🇲🇽 mexico", "🇦🇺 australia", "🇷🇺 russia", "🇿🇦 south africa", "🇳🇬 nigeria",
        "🇪🇬 egypt", "🇸🇦 saudi arabia", "🇦🇪 uae emirates", "🇸🇬 singapore", "🇮🇩 indonesia", "🇹🇭 thailand",
        "🎳 bowling", "🌠 shooting star wish"
    )
    /** emoji → keyword string, built once from [EMOJI_KW_RAW]. Mirrors the
     *  JS's own `EMOJI_KW` IIFE (keyboard.html ~3747-3754) exactly. */
    private val KW_MAP: Map<String, String> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val m = HashMap<String, String>(EMOJI_KW_RAW.size * 2)
        for (row in EMOJI_KW_RAW) {
            val i = row.indexOf(' ')
            if (i > 0) m[row.substring(0, i)] = row.substring(i + 1)
        }
        m
    }

    private class SearchEntry(val emoji: String, val haystack: String)

    /** Built lazily on the first [search]/[uniqueGlyphCount] call and cached
     *  — mirrors `emojiSearchIndex()`'s own "a cold start that never opens
     *  the picker never pays for it" doc (keyboard.html ~3756-3766). Category
     *  0 (Recent) is skipped, same as the JS's `for(let c=1;...)` loop — its
     *  contents are always duplicates of a real category. */
    @Volatile private var searchIndexCache: List<SearchEntry>? = null

    private fun searchIndex(): List<SearchEntry> {
        searchIndexCache?.let { return it }
        val out = ArrayList<SearchEntry>()
        val seen = HashSet<String>()
        for (c in LITERAL_CATEGORIES.indices) {
            // LITERAL_CATEGORIES[c] is JS category index c+1 (index 0 there is
            // Recent, not in this list) — CATEGORY_NAMES follows the JS's own
            // indexing, so the matching name is at c+1 too.
            val name = CATEGORY_NAMES[c + 1].lowercase()
            for (e in LITERAL_CATEGORIES[c]) {
                if (e.isEmpty() || !seen.add(e)) continue
                out += SearchEntry(e, ((KW_MAP[e] ?: "") + " " + name).lowercase())
            }
        }
        val built = out
        searchIndexCache = built
        return built
    }

    /** Count of unique emoji across the 9 literal categories — 344 as of the
     *  current [EMOJI_KW_RAW] (see that field's own doc for why this isn't
     *  keyboard.html's stale "342" comment). [EmojiCatalogTest] pins this
     *  value so a future edit to either table can't silently drift the two
     *  apart. */
    fun uniqueGlyphCount(): Int = searchIndex().size

    /**
     * Case-insensitive keyword search — mirrors `emojiSearch(q)` (keyboard.html
     * ~3781-3793) exactly: every whitespace-separated token in [query] must
     * appear (substring, via [String.contains]) in an emoji's keywords for it
     * to match (AND, not OR — "red heart" narrows), and a blank/empty [query]
     * returns an empty list (the JS caller shows a hint instead of results).
     */
    fun search(query: String): List<String> {
        val toks = query.lowercase().trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (toks.isEmpty()) return emptyList()
        return searchIndex()
            .filter { entry -> toks.all { entry.haystack.contains(it) } }
            .map { it.emoji }
    }

    // ── Recent tray — mirrors RECENT_EMOJI / recordRecentEmoji (keyboard.html
    // ~8704-8720) exactly: a capped (30), de-duplicated, most-recent-first
    // MRU list. Backed by the app's shared "clackpad_prefs" SharedPreferences
    // file (same convention [StickerFavorites] uses) rather than the JS's
    // WebView-local localStorage — there is no WebView in the native picker.
    // ────────────────────────────────────────────────────────────────────
    private const val PREFS_NAME = "clackpad_prefs"
    private const val RECENT_KEY = "clackpad_recent_emoji_v1" // same key the JS's RECENT_EMOJI_KEY used
    private const val RECENT_MAX = 30

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** The Recent pseudo-category's current contents, most-recent-first.
     *  Reading is NOT gated on Private Mode — same rationale as the JS's own
     *  `learnedWords()`/recovery-history reads: this is already-committed-in-
     *  the-past data being displayed, not a live read of the focused field. */
    fun recentEmoji(context: Context): List<String> = runCatching {
        val raw = prefs(context).getString(RECENT_KEY, null) ?: return emptyList()
        val arr = JSONArray(raw)
        List(arr.length()) { arr.getString(it) }.take(RECENT_MAX)
    }.getOrDefault(emptyList())

    /**
     * Record one committed emoji at the front of the MRU list. Mirrors
     * `recordRecentEmoji(e)` (keyboard.html ~8716-8720) including its
     * PRIVACY gate: `if(PRIVATE_MODE||!e) return` — [privateMode] should be
     * [ToolsCapabilities.privateMode] as of the tap, same as every other
     * "recorded from what the user actually committed" store in this app.
     */
    fun recordRecent(context: Context, emoji: String, privateMode: Boolean) {
        if (privateMode || emoji.isEmpty()) return
        runCatching { AnalyticsCollector.get(context).emoji(emoji) }   // Analytics & Trends: a count (and, at word level, which)
        val list = recentEmoji(context).toMutableList()
        list.remove(emoji)
        list.add(0, emoji)
        while (list.size > RECENT_MAX) list.removeAt(list.size - 1)
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        prefs(context).edit().putString(RECENT_KEY, arr.toString()).apply()
    }

    // ── Runtime tofu/coverage filter (item4-c's own "Emoji 12-14 on API
    // 28-31" concern — keyboard.html has no equivalent check at all, since a
    // WebView always carries its own emoji font; a native Paint draws with
    // whatever the SYSTEM font provides, which on API 28-31 devices can
    // predate some of the newer glyphs this list draws from). ────────────

    /**
     * Filters [emoji] down to glyphs [paint]'s current typeface can actually
     * render, using [Paint.hasGlyph] — the correct API for a COMPOUND glyph
     * (a ZWJ sequence like the rainbow-flag "🏳️‍🌈", or a two-codepoint flag
     * like "🇺🇸") because it tests the whole string as one candidate glyph
     * run rather than codepoint-by-codepoint, exactly matching how the
     * system font shaper decides whether to draw one glyph or fall back to
     * tofu/mismatched boxes. Defensive: a device/typeface combination that
     * throws on [Paint.hasGlyph] (not expected at this app's minSdk 28, but
     * cheap to guard) is treated as "supported" rather than hiding the whole
     * category.
     */
    fun filterSupported(paint: Paint, emoji: List<String>): List<String> =
        emoji.filter { runCatching { paint.hasGlyph(it) }.getOrDefault(true) }
}
