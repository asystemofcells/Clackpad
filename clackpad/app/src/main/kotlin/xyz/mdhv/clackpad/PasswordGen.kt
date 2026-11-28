package xyz.mdhv.clackpad

import kotlin.math.log2
import kotlin.math.min
import java.security.SecureRandom

/**
 * WAVE D TAB — GENERATOR (password + username). Ported from
 * `assets/keyboard.html`'s password/username generator core
 * (`pwRandomInt`/`genRandomPassword`/`genPassphrase`/`genPin`/
 * `computePwStrength`/`genAnonUsername`/`genNameUsernames`, ~7805-7909) —
 * see [ToolsTabPwGen] for the tab that hosts these.
 *
 * ANDROID-FREE: every function here is pure, taking a [SecureRandom]
 * explicitly rather than reaching for a global one, so [PasswordGenTest]
 * (and any caller) can inject a seeded instance for deterministic
 * assertions — same discipline as [SkinTokens]/[ToolsNavLayout]. The JS
 * side uses `crypto.getRandomValues()` (a CSPRNG) for exactly the same
 * reason (`pwRandomInt`'s own comment: "this picks the actual password
 * characters, so it has to be unpredictable") — [SecureRandom] is the JVM's
 * matching primitive, so the default constructor argument keeps that
 * property for real callers while still being injectable for tests.
 */
enum class PwMode { RANDOM, PASSPHRASE, PIN }

/** Every generator knob `renderPwGenTab()`'s left-column toggles and bottom
 *  slider expose, defaults matching the JS globals (`pwMode='random'`,
 *  `pwLen=16`, `pwWords=4`, `pwPinLen=6`, all four charset toggles on,
 *  `pwCapitalize=true`, `pwAddNumber=true`, `pwAddSymbolSep=false`). */
data class PwOptions(
    val mode: PwMode = PwMode.RANDOM,
    val length: Int = 16,
    val words: Int = 4,
    val pinLen: Int = 6,
    val upper: Boolean = true,
    val lower: Boolean = true,
    val numbers: Boolean = true,
    val symbols: Boolean = true,
    val capitalize: Boolean = true,
    val addNumber: Boolean = true,
    val addSymbolSep: Boolean = false,
)

/** Generates password/PIN/passphrase strings. Mirrors `genRandomPassword`/
 *  `genPassphrase`/`genPin` (keyboard.html ~7822-7848) character-set-for-
 *  character-set. */
class PasswordGenerator(private val random: SecureRandom = SecureRandom()) {

    /** `pwRandomInt(max)` — `crypto.getRandomValues()%max` on the JS side;
     *  [SecureRandom.nextInt] is the JVM's own unbiased CSPRNG equivalent. */
    private fun randomInt(max: Int): Int = random.nextInt(max.coerceAtLeast(1))

    fun generate(opts: PwOptions): String = when (opts.mode) {
        PwMode.PASSPHRASE -> genPassphrase(opts)
        PwMode.PIN -> genPin(opts.pinLen)
        PwMode.RANDOM -> genRandom(opts)
    }

    /** `genRandomPassword()` (keyboard.html ~7822-7831) — every pool
     *  deliberately excludes visually-ambiguous characters (no I/O/l/0/1),
     *  same comment the JS carries at each pool literal. */
    private fun genRandom(opts: PwOptions): String {
        var pool = ""
        if (opts.upper) pool += UPPER_NO_AMBIG
        if (opts.lower) pool += LOWER_NO_AMBIG
        if (opts.numbers) pool += DIGITS_NO_AMBIG
        if (opts.symbols) pool += SYMBOLS
        if (pool.isEmpty()) pool = LOWER_NO_AMBIG // all four toggles off: never emit an empty pool
        val n = opts.length.coerceAtLeast(0)
        val sb = StringBuilder(n)
        repeat(n) { sb.append(pool[randomInt(pool.length)]) }
        return sb.toString()
    }

    /** `genPassphrase()` (keyboard.html ~7832-7844). */
    private fun genPassphrase(opts: PwOptions): String {
        val list = PASSPHRASE_WORDS
        val n = opts.words.coerceAtLeast(0)
        val parts = ArrayList<String>(n)
        repeat(n) {
            var w = list[randomInt(list.size)]
            if (opts.capitalize) w = w.replaceFirstChar { c -> c.uppercaseChar() }
            parts += w
        }
        val sep = if (opts.addSymbolSep) SEP_CHOICES[randomInt(SEP_CHOICES.size)] else "-"
        var out = parts.joinToString(sep)
        if (opts.addNumber) out += sep + (10 + randomInt(90))
        return out
    }

    /** `genPin()` (keyboard.html ~7845-7848). */
    private fun genPin(len: Int): String {
        val n = len.coerceAtLeast(0)
        val sb = StringBuilder(n)
        repeat(n) { sb.append(randomInt(10)) }
        return sb.toString()
    }

    companion object {
        const val UPPER_NO_AMBIG = "ABCDEFGHJKLMNPQRSTUVWXYZ"  // no I/O
        const val LOWER_NO_AMBIG = "abcdefghijkmnpqrstuvwxyz"  // no l
        const val DIGITS_NO_AMBIG = "23456789"                 // no 0/1
        const val SYMBOLS = "!@#$%^&*-_=+?"
        val SEP_CHOICES: List<String> = listOf("-", "_", ".", "#")

        /** `pwPhraseWords()` (keyboard.html ~7810-7815): every 4-8 letter,
         *  purely-alphabetic entry from the shared autocorrect dictionary
         *  (`WORDS`, keyboard.html ~3340-3539) — same filter
         *  (`w.length>=4&&w.length<=8&&/^[a-z]+$/.test(w)`), same source
         *  list, same resulting 2356 words (order preserved from `WORDS`,
         *  though passphrase generation picks uniformly at random so order
         *  has no behavioural effect). Stored as one space-joined constant
         *  (same technique `WORDS` itself uses) rather than a 2000+-entry
         *  list literal. */
        val PASSPHRASE_WORDS: List<String> = (
    "that with this have from your they will just like about what when more were their there which time been " +
    "would people some also them other than good only after first into know make over think then could back these " +
    "want because well said most much very where even should here need really right work year years being going before " +
    "made still take many never those life world down great through last while best such love home long look same " +
    "used both every come part state three around between always better find help high little since another does things under " +
    "during game thing give house place school again next each without against found must show feel sure team ever family " +
    "keep might please money free second someone away left number city days name night play until company doing real called " +
    "having thought done however getting group looking public women business care start system times week already anything case nothing person " +
    "today change enough full live making point read told four hard mean once support tell music power seen states stop " +
    "water based believe call head national small took white came side though went actually american later less line order party " +
    "says service country open season shit thank children everyone general trying united using area black makes together whole face five " +
    "kind maybe story working course games health hope least means news within able book early friends local post thanks video " +
    "young others social talk court fact given guys half hand level mind often single become body coming control death food " +
    "hours office problem south true almost fuck history known large lost research room several started taking wrong along anyone else " +
    "girl john matter pretty remember friend needs nice playing probably saying yeah york class close comes idea looks past possible " +
    "wanted cause happy human members months move question series wait woman data late leave north special watch either fucking future " +
    "light million morning police short stay taken deal rather reason report soon third turn whether among check form further heart " +
    "minutes myself services yourself although asked child fire living major media phone players behind building easy gonna market near plan " +
    "quite talking west works final former front kids list ready street bring college current example heard london meet program type " +
    "baby chance father march process song study word across action clear gave gets himself month outside self students words board " +
    "cost field held instead main moment mother road seems thinking town wants energy fight fine force hear issue played points " +
    "price rest results running shows space summer term wife america date goes killed land miss project shot site strong account " +
    "eyes include june parents period position record similar total above club common died film happened knew lead likely military perfect " +
    "personal security share april center county couple dead english happen hold bold industry inside issues online player private problems return " +
    "rights sense star test view weeks break british event higher hour member middle needed present result sorry takes training wish " +
    "answer design finally girls gold gone guess interest july king learn policy society added alone average bank brought certain church " +
    "east hands longer medical movie original park press received role sent tried worked worth areas became bill books cool director " +
    "exactly giving ground meeting provide sound source usually value evidence follow lives official rate reading round save stand stuff whatever " +
    "amount blue david drive fall fast federal feeling felt green league match model picture size step trust central changes england " +
    "forward groups page paid range review science trade upon various brother cannot chief football hate james looked lower natural october " +
    "property quality send style vote amazing august blood china complete economic hell involved itself language lord november related serious stage " +
    "terms title article attack born damn decided decision enjoy entire french january kill perhaps poor release turned website written choice " +
    "code continue council cover door election european events foreign hair increase legal lose michael pick race seem seven sign simple " +
    "simply staff super union walk began built career changed crazy daily daughter december figure hospital knows loss modern ones paper " +
    "parts popular safe starting systems version voice whose writing army earth forget goal huge internet listen okay practice rules success " +
    "towards waiting ways access base below created deep followed mark missing offer pass released risk schools sleep table truth ball " +
    "build card cases dark district europe george india mine minister note percent piece products recent seeing straight visit wall wanna " +
    "wrote allowed boys culture fans february gives growth included married officer pain paul places respect response river rock shall speak " +
    "specific standard tonight write album century charge cold create effect eight except funny limited moving network peace provided recently required " +
    "sales spent store student tomorrow track watching weight addition ahead allow anti beat brown capital chinese double expect island moved " +
    "normal plans pressure radio russian station text western campaign content credit cross despite female focus husband join kept leading loved " +
    "message miles nearly previous quickly region reported section sort speed travel consider contact drop fair feet jesus link positive sale " +
    "tour welcome beyond earlier extra forces jobs leaving minute nature numbers quick sell studies unless winning agree canada clean computer " +
    "episode favorite income justice levels manager movement photo posted safety scene sold sounds spend teams ability asking calling coach costs " +
    "designed expected friday happens heavy includes search subject train wide author centre claim fear german global goals gotta hotel judge " +
    "lady leader letter lines material named nobody plus product regular sister stories unit workers annual anymore battle brain contract degree " +
    "families features finished floor france growing hurt image majority meant opening opinion physical reach rule sports stupid active approach biggest " +
    "cancer civil dance defense master none reasons russia ship stock trump weekend wonder worst africa awesome band beach cash clearly " +
    "compared effort ended fighting imagine impact lack latest learning multiple older passed pictures protect secret senior spring sunday telling wear " +
    "address analysis anyway bought calls choose color details direct dream easily finish grand indian luck marriage names patients rich skin " +
    "speaking supposed sweet thus touch caught closed congress damage directly disease doctor doubt drink driving facebook feels fish germany glad " +
    "greater grow largest machine notice overall planning programs records reports shown trip basic captain carry cars crime effects explain fully " +
    "highly holding japan laws male parties plant reality smith spot texas winter worse advice award block broken caused comment helped " +
    "holy killing lived lots nation peter prices primary purpose rates shop showing sick teacher theory uses william agency avoid camera " +
    "catch cell coast comments drug economy foot hall mass meaning mission nine officers politics produced saturday status trial truly weather " +
    "activity claims coffee complex division evening flight freedom google heat highest library located location murder obama offered putting queen seconds " +
    "showed sitting standing stars walking accept actual appear attempt broke channel distance eating exchange fell finding glass learned losing mobile " +
    "northern opened placed powerful prior reached receive ride robert royal screen serve signed slow species speech traffic tree types wearing " +
    "whom agreed airport animals appears begin benefits bottom cities demand engine famous ideas keeping notes partner plays raised runs solution " +
    "songs sources southern square stopped thomas twice wind worry appeared becomes brand cent chicago count covered critical digital forced fourth " +
    "fresh lake mental missed mostly mouth owner photos realize remain scale score separate smart starts surface throw totally twitter views " +
    "wedding acting actions african arms benefit budget click estate failed faith fashion feature fund hearing hill jack larger louis metal " +
    "paris profile pull push returned rose seat seemed sexual target village agent animal apply basis becoming chris draw dude enter " +
    "follows gain http japanese leaders memory prime projects ring rise selling served silver soul spread supply waste weird adult artist " +
    "chairman edition grade healthy method mike monday nations option prison provides remains senate smaller somebody stone strength users wild window " +
    "winner arrived camp cast christ correct firm greatest handle improve indeed leaves movies negative prevent removed richard spirit till trouble " +
    "videos apart aware decide dinner dollars eastern fifth function gift helping herself items mary produce progress proud require shooting shut " +
    "tells thinks wood birth bridge carried charles classes concept copy dear dogs drugs efforts garden host housing israel journal labor " +
    "length lucky neither onto patient possibly prove rare setting skills software tough units alive apple balance birthday bitch boss cards " +
    "changing dress easier fellow florida horse knowing liked magic managed owned request stick turns vehicle volume wake beauty believed billion " +
    "busy buying cells corner criminal cultural develop driver ends existing farm file frank guide images mexico paying raise roll slightly " +
    "suggest surprise thoughts treat unique variety violence weapons yours youth bigger breaking dont edge evil excited forever funds helps henry " +
    "injury iron lovely magazine martin models offers ordered prepared religion sites stated strategy teachers wine accounts angeles audience blog closer " +
    "core dropped exist figures forms guard honest issued joined jones lies likes medicine mention mountain nuclear orders port presence reaction " +
    "reduce shoot sides solid spanish sport steps stress taste victory britain citizens classic clothes electric entered entirely facts failure festival " +
    "flat fuel harry hello houses initial johnson kick links mail massive matters pair picked pieces plane plenty prince proper quarter " +
    "regional scott session shape teaching toward transfer upper useful valley watched willing windows zone accident advanced anywhere articles awards bear " +
    "boat bringing capacity cheap climate drinking duty feelings flying governor hundred joint museum options path plants policies promise proposed purchase " +
    "rain remove signs spending steel steve terrible tired treated turning vice warm afraid arts beer border canadian command crew crowd " +
    "dating dick elements enemy ensure filled fixed forest intended labour limit moon ocean powers profit proof soldiers suit wins asian " +
    "attorney banks behavior bodies brothers chair creating debt domestic grew homes honestly honor jump launch listed minimum native noted planned " +
    "sets suddenly supreme survey tech trees update user writer yellow younger ancient attacks charges combined contains download email ending exercise " +
    "express flow formed hero illegal joke loan methods planet scotland selected shared shopping soft stuck sugar taught accepted adding affairs " +
    "allows appeal applied artists boston device drama entry factor feed golden grant grown heads hoping keeps lawyer legs lying measures " +
    "mistake muslim platform pool pulled requires route saved schedule shoes smoke squad teach testing tests values walked williams abuse angry " +
    "concern discuss falling guns hole holiday internal ireland italian italy jersey laugh letters liberal loves lunch milk pack payment perform " +
    "recorded sector sharing snow storm streets strike studio weak youtube actor advance asia chain chapter cook cute equal fake finance " +
    "focused hits identity journey kitchen korea leads maintain measure numerous owners posts quiet revealed split task taxes taylor twenty urban " +
    "acts affected aircraft approved argument arrested claimed conflict debate escape extended factors faster fault fill films flowers friendly ladies lights " +
    "millions mixed phase properly pure reduced revenue secure smile strange talent thousand tony troops truck votes besides bird blame bowl " +
    "causes chicken context coverage display dying elected examples falls false fired forgot funding inspired launched meat ministry mode neck noticed " +
    "novel obvious passing scored shirt shots slowly stadium stores surgery trading tuesday vision whenever worried zero alex allowing begins champion " +
    "charged cream crisis daniel editor giant iran jail kingdom mayor minor moments opposite orange pages remained serving signal stream struggle " +
    "suicide talked theme thursday tiny usual vehicles virginia voted voting walls wave alcohol assembly bright brings capable carrying chosen customer " +
    "cutting desire draft drunk fail familiar finds granted guilty humans hundreds improved jewish largely laughing markets medium ohio papers referred " +
    "relevant seek sending solo spoke stands talks ticket unable upset wing answers birds bomb creative cycle dealing directed extreme facility " +
    "fields goods hang holds info mainly maximum offering painting republic reserve returns salt scared scottish shares switch threat tickets wales " +
    "adults affect armed aside bell blow bond careful concerns danger deals delivery deserve devices dollar dreams empty enjoyed faces folks " +
    "fucked gender instance kinda matches mile motion moves nick pacific prize realized register rural ryan saving sees singing spain tools " +
    "typical universe warning wars admit attitude branch brazil decades drawing favor flag frame guest heaven jackson kiss load plot random " +
    "recovery rent replace reviews scenes seeking senator sentence teeth tips trained academic academy accurate achieve adam afford andrew assume bottle " +
    "bunch category chat cheese chemical clinton detail diet fruit harder index item lane mess navy normally occurred parent pleasure prefer " +
    "scheme shift stood storage tank tend tight unlike weekly yard anybody assets button combat consumer counter creation crown crying defined " +
    "describe drivers excuse expert golf grace identify kevin laid latter mining object partners pattern pregnant premier promote rooms severe sleeping " +
    "suppose tool turkey victim victims agents amazon arrest attend carbon catholic chose circle concert crash declared deliver depth deputy dirty " +
    "doctors earned error factory headed interior manner mate matt nearby noise origin pakistan panel plate prepare relief replaced retail rice " +
    "roads roof shame ships somewhat staying stronger surely updated writers absolute agencies baseball bathroom bible cable calm checked client constant " +
    "dates degrees doors driven dumb empire exciting heavily hide incident irish linked manage messages michigan multi print quit refused sight " +
    "sing soviet weapon widely ages bike broad burn cake causing closely contest deaths depends drawn fees haha hardly height hidden " +
    "hong invited letting loud marine motor peak portion pounds princess protein puts reform regions respond sample seats solar somehow stayed " +
    "sydney tries ultimate unknown wilson attached attacked balls battery bills blind breath brief carolina chest conduct debut decade destroy edward " +
    "engaged experts external fantasy grab joseph license paint pilot pink rising seasons shipping singer smoking steam suffered survive tall thats " +
    "theatre therapy witness adopted campus chances clinical clubs comedy covers defeat defence detailed entitled exact exposed injured jordan kinds lets " +
    "loans lock musical nose objects opposed plastic purposes quote semi suspect swear trend valuable wealth wise yards aged approval aspects " +
    "attempts bread burning contain dancing document eggs employee engineer facing fairly fingers ford founded gang graduate greek hanging inner islands " +
    "lift marked memories miller monthly operate porn racing reply roman shoulder shower sons stations stephen tower visited visual wheel zealand " +
    "achieved admitted authors barely bush cabinet coal colour davis eric faced filed fought gained gallery highway historic hunt inch junior " +
    "jury kong korean marks monster obtained olympic pride promised repeat riding rough santa smell sought speaker"
        ).trim().split(Regex("\\s+"))
    }
}

/** Mirrors `computePwStrength()` (keyboard.html ~7855-7864) exactly. */
object PwStrength {
    data class Result(val label: String, val pct: Int, val colorHex: String)

    fun compute(opts: PwOptions): Result {
        val poolSize = (if (opts.upper) 24 else 0) + (if (opts.lower) 24 else 0) +
            (if (opts.numbers) 8 else 0) + (if (opts.symbols) 13 else 0)
        val effectivePool = if (poolSize == 0) 26 else poolSize
        val bits = when (opts.mode) {
            PwMode.PIN -> opts.pinLen * log2(10.0)
            PwMode.PASSPHRASE -> opts.words * 10.5 + if (opts.addNumber) 6.5 else 0.0
            PwMode.RANDOM -> opts.length * log2(effectivePool.toDouble())
        }
        val capped = if (opts.mode == PwMode.PIN) min(bits, 27.0) else bits
        return when {
            capped < 28 -> Result("Weak", 22, "#FF5C5C")
            capped < 45 -> Result("Fair", 45, "#FFA43D")
            capped < 65 -> Result("Strong", 75, "#54E0B0")
            else -> Result("Very Strong", 100, "#8E7BFF")
        }
    }
}

/**
 * Username generator — mirrors `genAnonUsername`/`genNameUsernames`
 * (keyboard.html ~7876-7909). [ADJ]/[NOUN] are copied verbatim from
 * `UN_ADJ`/`UN_NOUN` (including `UN_NOUN`'s own duplicate "Ember" entry —
 * kept as-is, it is present in the JS source too).
 */
object UsernameGen {
    val ADJ: List<String> = listOf("Swift", "Icy", "Lucky", "Bold", "Quiet", "Bright", "Cosmic", "Amber", "Velvet", "Wild", "Gentle", "Rusty", "Sunny", "Misty", "Golden", "Silver", "Electric", "Lunar", "Solar", "Nimble", "Fuzzy", "Crimson", "Azure", "Jolly", "Sneaky", "Mellow", "Vivid", "Frosty", "Stormy", "Silent", "Clever", "Brave", "Merry", "Plucky", "Zesty", "Chill", "Dapper", "Spry", "Whimsical", "Curious")
    val NOUN: List<String> = listOf("Otter", "Falcon", "Comet", "Maple", "Ember", "Panda", "Wren", "Badger", "Cobra", "Lynx", "Nebula", "Pixel", "Raven", "Willow", "Ferret", "Sparrow", "Cactus", "Harbor", "Meadow", "Quartz", "Tundra", "Marble", "Puffin", "Beacon", "Thistle", "Cinder", "Anchor", "Juniper", "Griffin", "Basil", "Clover", "Hazel", "Onyx", "Sable", "Voyager", "Zephyr", "Orbit", "Ripple", "Canyon", "Ember")

    /** `genAnonUsername()`. [digits] `<= 0` omits the trailing number
     *  (mirrors `unDigits>0?...:''`). */
    fun anon(random: SecureRandom, digits: Int): String {
        val adj = ADJ[random.nextInt(ADJ.size)]
        val noun = NOUN[random.nextInt(NOUN.size)]
        val num = if (digits > 0) {
            val bound = Math.pow(10.0, digits.toDouble()).toInt()
            random.nextInt(bound).toString().padStart(digits, '0')
        } else ""
        return adj + noun + num
    }

    private val SEED_STRIP = Regex("[^a-z\\s'-]")
    private val SEED_SPLIT = Regex("\\s+")

    /** `genNameUsernames(seed)`. Returns an empty list for a blank/
     *  unparseable [seed], mirroring `if(!parts.length) return [];`. */
    fun fromSeed(seed: String, random: SecureRandom): List<String> {
        val parts = seed.lowercase().replace(SEED_STRIP, "").trim().split(SEED_SPLIT).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return emptyList()
        val first = parts[0]
        val last = if (parts.size > 1) parts.last() else ""
        fun two(): String = (10 + random.nextInt(90)).toString()
        val cands = if (last.isNotEmpty()) {
            listOf(first + last + two(), first + "." + last, first[0] + last + two(), first + "_" + last, last + first + two())
        } else {
            listOf(first + two(), first + "_" + two(), first + two() + two())
        }
        return cands.distinct() // JS: [...new Set(cands)] — Kotlin's distinct() is also first-occurrence order.
    }
}
