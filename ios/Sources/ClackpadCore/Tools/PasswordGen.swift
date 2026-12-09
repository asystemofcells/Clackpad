import Foundation

/// Password / passphrase / PIN generation. Ports `PasswordGen.kt` (PwMode, PwOptions,
/// PasswordGenerator, PwStrength, UsernameGen) exactly; randomness is injectable for tests
/// and defaults to `SystemRandomNumberGenerator` (arc4random / getrandom: CSPRNG).
public enum PwMode: String, CaseIterable, Sendable { case random = "RANDOM", passphrase = "PASSPHRASE", pin = "PIN" }

public struct PwOptions: Equatable, Sendable {
    public var mode: PwMode = .random
    public var length = 16
    public var words = 4
    public var pinLen = 6
    public var upper = true
    public var lower = true
    public var numbers = true
    public var symbols = true
    public var capitalize = true
    public var addNumber = true
    public var addSymbolSep = false
    public init() {}
}

/// A source of uniform random integers in `0..<max`.
public protocol PwRandom: AnyObject { func nextInt(_ max: Int) -> Int }

public final class SystemPwRandom: PwRandom {
    private var g = SystemRandomNumberGenerator()
    public init() {}
    public func nextInt(_ max: Int) -> Int { Int.random(in: 0..<Swift.max(1, max), using: &g) }
}

public final class PasswordGen {
    public static let upperNoAmbig = "ABCDEFGHJKLMNPQRSTUVWXYZ"
    public static let lowerNoAmbig = "abcdefghijkmnpqrstuvwxyz"
    public static let digitsNoAmbig = "23456789"
    public static let symbols = "!@#$%^&*-_=+?"
    public static let sepChoices = ["-", "_", ".", "#"]

    private let random: PwRandom
    public init(random: PwRandom = SystemPwRandom()) { self.random = random }

    private func r(_ max: Int) -> Int { random.nextInt(Swift.max(1, max)) }

    public func generate(_ o: PwOptions) -> String {
        switch o.mode {
        case .passphrase: return passphrase(o)
        case .pin: return pin(o.pinLen)
        case .random: return randomChars(o)
        }
    }

    private func randomChars(_ o: PwOptions) -> String {
        var pool = ""
        if o.upper { pool += Self.upperNoAmbig }
        if o.lower { pool += Self.lowerNoAmbig }
        if o.numbers { pool += Self.digitsNoAmbig }
        if o.symbols { pool += Self.symbols }
        if pool.isEmpty { pool = Self.lowerNoAmbig }
        let chars = Array(pool)
        return String((0..<Swift.max(0, o.length)).map { _ in chars[r(chars.count)] })
    }

    private func passphrase(_ o: PwOptions) -> String {
        let list = Self.passphraseWords
        var parts: [String] = []
        for _ in 0..<Swift.max(0, o.words) {
            var w = list[r(list.count)]
            if o.capitalize { w = w.prefix(1).uppercased() + w.dropFirst() }
            parts.append(w)
        }
        let sep = o.addSymbolSep ? Self.sepChoices[r(Self.sepChoices.count)] : "-"
        var out = parts.joined(separator: sep)
        if o.addNumber { out += sep + String(10 + r(90)) }
        return out
    }

    private func pin(_ len: Int) -> String { (0..<Swift.max(0, len)).map { _ in String(r(10)) }.joined() }

    /// Android's passphrase word list, verbatim (2356 words).
    public static let passphraseWords: [String] = """
        that with this have from your they will just like about what when more were their there which time been would
        people some also them other than good only after first into know make over think then could back these want
        because well said most much very where even should here need really right work year years being going before
        made still take many never those life world down great through last while best such love home long look same
        used both every come part state three around between always better find help high little since another does
        things under during game thing give house place school again next each without against found must show feel
        sure team ever family keep might please money free second someone away left number city days name night play
        until company doing real called having thought done however getting group looking public women business care
        start system times week already anything case nothing person today change enough full live making point read
        told four hard mean once support tell music power seen states stop water based believe call head national
        small took white came side though went actually american later less line order party says service country
        open season shit thank children everyone general trying united using area black makes together whole face
        five kind maybe story working course games health hope least means news within able book early friends local
        post thanks video young others social talk court fact given guys half hand level mind often single become
        body coming control death food hours office problem south true almost fuck history known large lost research
        room several started taking wrong along anyone else girl john matter pretty remember friend needs nice
        playing probably saying yeah york class close comes idea looks past possible wanted cause happy human members
        months move question series wait woman data late leave north special watch either fucking future light
        million morning police short stay taken deal rather reason report soon third turn whether among check form
        further heart minutes myself services yourself although asked child fire living major media phone players
        behind building easy gonna market near plan quite talking west works final former front kids list ready
        street bring college current example heard london meet program type baby chance father march process song
        study word across action clear gave gets himself month outside self students words board cost field held
        instead main moment mother road seems thinking town wants energy fight fine force hear issue played points
        price rest results running shows space summer term wife america date goes killed land miss project shot site
        strong account eyes include june parents period position record similar total above club common died film
        happened knew lead likely military perfect personal security share april center county couple dead english
        happen hold bold industry inside issues online player private problems return rights sense star test view
        weeks break british event higher hour member middle needed present result sorry takes training wish answer
        design finally girls gold gone guess interest july king learn policy society added alone average bank brought
        certain church east hands longer medical movie original park press received role sent tried worked worth
        areas became bill books cool director exactly giving ground meeting provide sound source usually value
        evidence follow lives official rate reading round save stand stuff whatever amount blue david drive fall fast
        federal feeling felt green league match model picture size step trust central changes england forward groups
        page paid range review science trade upon various brother cannot chief football hate james looked lower
        natural october property quality send style vote amazing august blood china complete economic hell involved
        itself language lord november related serious stage terms title article attack born damn decided decision
        enjoy entire french january kill perhaps poor release turned website written choice code continue council
        cover door election european events foreign hair increase legal lose michael pick race seem seven sign simple
        simply staff super union walk began built career changed crazy daily daughter december figure hospital knows
        loss modern ones paper parts popular safe starting systems version voice whose writing army earth forget goal
        huge internet listen okay practice rules success towards waiting ways access base below created deep followed
        mark missing offer pass released risk schools sleep table truth ball build card cases dark district europe
        george india mine minister note percent piece products recent seeing straight visit wall wanna wrote allowed
        boys culture fans february gives growth included married officer pain paul places respect response river rock
        shall speak specific standard tonight write album century charge cold create effect eight except funny
        limited moving network peace provided recently required sales spent store student tomorrow track watching
        weight addition ahead allow anti beat brown capital chinese double expect island moved normal plans pressure
        radio russian station text western campaign content credit cross despite female focus husband join kept
        leading loved message miles nearly previous quickly region reported section sort speed travel consider
        contact drop fair feet jesus link positive sale tour welcome beyond earlier extra forces jobs leaving minute
        nature numbers quick sell studies unless winning agree canada clean computer episode favorite income justice
        levels manager movement photo posted safety scene sold sounds spend teams ability asking calling coach costs
        designed expected friday happens heavy includes search subject train wide author centre claim fear german
        global goals gotta hotel judge lady leader letter lines material named nobody plus product regular sister
        stories unit workers annual anymore battle brain contract degree families features finished floor france
        growing hurt image majority meant opening opinion physical reach rule sports stupid active approach biggest
        cancer civil dance defense master none reasons russia ship stock trump weekend wonder worst africa awesome
        band beach cash clearly compared effort ended fighting imagine impact lack latest learning multiple older
        passed pictures protect secret senior spring sunday telling wear address analysis anyway bought calls choose
        color details direct dream easily finish grand indian luck marriage names patients rich skin speaking
        supposed sweet thus touch caught closed congress damage directly disease doctor doubt drink driving facebook
        feels fish germany glad greater grow largest machine notice overall planning programs records reports shown
        trip basic captain carry cars crime effects explain fully highly holding japan laws male parties plant
        reality smith spot texas winter worse advice award block broken caused comment helped holy killing lived lots
        nation peter prices primary purpose rates shop showing sick teacher theory uses william agency avoid camera
        catch cell coast comments drug economy foot hall mass meaning mission nine officers politics produced
        saturday status trial truly weather activity claims coffee complex division evening flight freedom google
        heat highest library located location murder obama offered putting queen seconds showed sitting standing
        stars walking accept actual appear attempt broke channel distance eating exchange fell finding glass learned
        losing mobile northern opened placed powerful prior reached receive ride robert royal screen serve signed
        slow species speech traffic tree types wearing whom agreed airport animals appears begin benefits bottom
        cities demand engine famous ideas keeping notes partner plays raised runs solution songs sources southern
        square stopped thomas twice wind worry appeared becomes brand cent chicago count covered critical digital
        forced fourth fresh lake mental missed mostly mouth owner photos realize remain scale score separate smart
        starts surface throw totally twitter views wedding acting actions african arms benefit budget click estate
        failed faith fashion feature fund hearing hill jack larger louis metal paris profile pull push returned rose
        seat seemed sexual target village agent animal apply basis becoming chris draw dude enter follows gain http
        japanese leaders memory prime projects ring rise selling served silver soul spread supply waste weird adult
        artist chairman edition grade healthy method mike monday nations option prison provides remains senate
        smaller somebody stone strength users wild window winner arrived camp cast christ correct firm greatest
        handle improve indeed leaves movies negative prevent removed richard spirit till trouble videos apart aware
        decide dinner dollars eastern fifth function gift helping herself items mary produce progress proud require
        shooting shut tells thinks wood birth bridge carried charles classes concept copy dear dogs drugs efforts
        garden host housing israel journal labor length lucky neither onto patient possibly prove rare setting skills
        software tough units alive apple balance birthday bitch boss cards changing dress easier fellow florida horse
        knowing liked magic managed owned request stick turns vehicle volume wake beauty believed billion busy buying
        cells corner criminal cultural develop driver ends existing farm file frank guide images mexico paying raise
        roll slightly suggest surprise thoughts treat unique variety violence weapons yours youth bigger breaking
        dont edge evil excited forever funds helps henry injury iron lovely magazine martin models offers ordered
        prepared religion sites stated strategy teachers wine accounts angeles audience blog closer core dropped
        exist figures forms guard honest issued joined jones lies likes medicine mention mountain nuclear orders port
        presence reaction reduce shoot sides solid spanish sport steps stress taste victory britain citizens classic
        clothes electric entered entirely facts failure festival flat fuel harry hello houses initial johnson kick
        links mail massive matters pair picked pieces plane plenty prince proper quarter regional scott session shape
        teaching toward transfer upper useful valley watched willing windows zone accident advanced anywhere articles
        awards bear boat bringing capacity cheap climate drinking duty feelings flying governor hundred joint museum
        options path plants policies promise proposed purchase rain remove signs spending steel steve terrible tired
        treated turning vice warm afraid arts beer border canadian command crew crowd dating dick elements enemy
        ensure filled fixed forest intended labour limit moon ocean powers profit proof soldiers suit wins asian
        attorney banks behavior bodies brothers chair creating debt domestic grew homes honestly honor jump launch
        listed minimum native noted planned sets suddenly supreme survey tech trees update user writer yellow younger
        ancient attacks charges combined contains download email ending exercise express flow formed hero illegal
        joke loan methods planet scotland selected shared shopping soft stuck sugar taught accepted adding affairs
        allows appeal applied artists boston device drama entry factor feed golden grant grown heads hoping keeps
        lawyer legs lying measures mistake muslim platform pool pulled requires route saved schedule shoes smoke
        squad teach testing tests values walked williams abuse angry concern discuss falling guns hole holiday
        internal ireland italian italy jersey laugh letters liberal loves lunch milk pack payment perform recorded
        sector sharing snow storm streets strike studio weak youtube actor advance asia chain chapter cook cute equal
        fake finance focused hits identity journey kitchen korea leads maintain measure numerous owners posts quiet
        revealed split task taxes taylor twenty urban acts affected aircraft approved argument arrested claimed
        conflict debate escape extended factors faster fault fill films flowers friendly ladies lights millions mixed
        phase properly pure reduced revenue secure smile strange talent thousand tony troops truck votes besides bird
        blame bowl causes chicken context coverage display dying elected examples falls false fired forgot funding
        inspired launched meat ministry mode neck noticed novel obvious passing scored shirt shots slowly stadium
        stores surgery trading tuesday vision whenever worried zero alex allowing begins champion charged cream
        crisis daniel editor giant iran jail kingdom mayor minor moments opposite orange pages remained serving
        signal stream struggle suicide talked theme thursday tiny usual vehicles virginia voted voting walls wave
        alcohol assembly bright brings capable carrying chosen customer cutting desire draft drunk fail familiar
        finds granted guilty humans hundreds improved jewish largely laughing markets medium ohio papers referred
        relevant seek sending solo spoke stands talks ticket unable upset wing answers birds bomb creative cycle
        dealing directed extreme facility fields goods hang holds info mainly maximum offering painting republic
        reserve returns salt scared scottish shares switch threat tickets wales adults affect armed aside bell blow
        bond careful concerns danger deals delivery deserve devices dollar dreams empty enjoyed faces folks fucked
        gender instance kinda matches mile motion moves nick pacific prize realized register rural ryan saving sees
        singing spain tools typical universe warning wars admit attitude branch brazil decades drawing favor flag
        frame guest heaven jackson kiss load plot random recovery rent replace reviews scenes seeking senator
        sentence teeth tips trained academic academy accurate achieve adam afford andrew assume bottle bunch category
        chat cheese chemical clinton detail diet fruit harder index item lane mess navy normally occurred parent
        pleasure prefer scheme shift stood storage tank tend tight unlike weekly yard anybody assets button combat
        consumer counter creation crown crying defined describe drivers excuse expert golf grace identify kevin laid
        latter mining object partners pattern pregnant premier promote rooms severe sleeping suppose tool turkey
        victim victims agents amazon arrest attend carbon catholic chose circle concert crash declared deliver depth
        deputy dirty doctors earned error factory headed interior manner mate matt nearby noise origin pakistan panel
        plate prepare relief replaced retail rice roads roof shame ships somewhat staying stronger surely updated
        writers absolute agencies baseball bathroom bible cable calm checked client constant dates degrees doors
        driven dumb empire exciting heavily hide incident irish linked manage messages michigan multi print quit
        refused sight sing soviet weapon widely ages bike broad burn cake causing closely contest deaths depends
        drawn fees haha hardly height hidden hong invited letting loud marine motor peak portion pounds princess
        protein puts reform regions respond sample seats solar somehow stayed sydney tries ultimate unknown wilson
        attached attacked balls battery bills blind breath brief carolina chest conduct debut decade destroy edward
        engaged experts external fantasy grab joseph license paint pilot pink rising seasons shipping singer smoking
        steam suffered survive tall thats theatre therapy witness adopted campus chances clinical clubs comedy covers
        defeat defence detailed entitled exact exposed injured jordan kinds lets loans lock musical nose objects
        opposed plastic purposes quote semi suspect swear trend valuable wealth wise yards aged approval aspects
        attempts bread burning contain dancing document eggs employee engineer facing fairly fingers ford founded
        gang graduate greek hanging inner islands lift marked memories miller monthly operate porn racing reply roman
        shoulder shower sons stations stephen tower visited visual wheel zealand achieved admitted authors barely
        bush cabinet coal colour davis eric faced filed fought gained gallery highway historic hunt inch junior jury
        kong korean marks monster obtained olympic pride promised repeat riding rough santa smell sought speaker
        """.split(whereSeparator: { $0 == " " || $0 == "\n" }).map(String.init)
}

/// Strength estimate (`PwStrength.kt`).
public enum PwStrength {
    public struct Result: Equatable, Sendable { public let label: String; public let pct: Int; public let colorHex: String }

    public static func compute(_ o: PwOptions) -> Result {
        let pool = (o.upper ? 24 : 0) + (o.lower ? 24 : 0) + (o.numbers ? 8 : 0) + (o.symbols ? 13 : 0)
        let eff = pool == 0 ? 26 : pool
        let bits: Double
        switch o.mode {
        case .pin: bits = Double(o.pinLen) * log2(10.0)
        case .passphrase: bits = Double(o.words) * 10.5 + (o.addNumber ? 6.5 : 0)
        case .random: bits = Double(o.length) * log2(Double(eff))
        }
        let capped = o.mode == .pin ? min(bits, 27) : bits
        if capped < 28 { return Result(label: "Weak", pct: 22, colorHex: "#FF5C5C") }
        if capped < 45 { return Result(label: "Fair", pct: 45, colorHex: "#FFA43D") }
        if capped < 65 { return Result(label: "Strong", pct: 75, colorHex: "#54E0B0") }
        return Result(label: "Very Strong", pct: 100, colorHex: "#8E7BFF")
    }
}

/// Username generator (`UsernameGen`).
public enum UsernameGen {
    public static let adj: [String] = ["Swift", "Icy", "Lucky", "Bold", "Quiet", "Bright", "Cosmic", "Amber", "Velvet", "Wild", "Gentle", "Rusty", "Sunny", "Misty", "Golden", "Silver", "Electric", "Lunar", "Solar", "Nimble", "Fuzzy", "Crimson", "Azure", "Jolly", "Sneaky", "Mellow", "Vivid", "Frosty", "Stormy", "Silent", "Clever", "Brave", "Merry", "Plucky", "Zesty", "Chill", "Dapper", "Spry", "Whimsical", "Curious"]
    public static let noun: [String] = ["Otter", "Falcon", "Comet", "Maple", "Ember", "Panda", "Wren", "Badger", "Cobra", "Lynx", "Nebula", "Pixel", "Raven", "Willow", "Ferret", "Sparrow", "Cactus", "Harbor", "Meadow", "Quartz", "Tundra", "Marble", "Puffin", "Beacon", "Thistle", "Cinder", "Anchor", "Juniper", "Griffin", "Basil", "Clover", "Hazel", "Onyx", "Sable", "Voyager", "Zephyr", "Orbit", "Ripple", "Canyon", "Ember"]

    public static func anon(_ random: PwRandom, digits: Int) -> String {
        let a = adj[random.nextInt(adj.count)]
        let n = noun[random.nextInt(noun.count)]
        var num = ""
        if digits > 0 {
            var bound = 1
            for _ in 0..<digits { bound *= 10 }
            num = String(random.nextInt(bound))
            while num.count < digits { num = "0" + num }
        }
        return a + n + num
    }

    /// Candidates built from a name typed before the caret (lowercased, letters/space/'/- only).
    public static func fromSeed(_ seed: String, _ random: PwRandom) -> [String] {
        let cleaned = String(seed.lowercased().unicodeScalars.filter {
            ("a"..."z").contains($0) || $0 == " " || $0 == "\t" || $0 == "\n" || $0 == "'" || $0 == "-"
        }.map(Character.init))
        let parts = cleaned.split(whereSeparator: { $0 == " " || $0 == "\t" || $0 == "\n" }).map(String.init)
        guard let first = parts.first else { return [] }
        let last = parts.count > 1 ? parts.last! : ""
        func two() -> String { String(10 + random.nextInt(90)) }
        let cands: [String]
        if !last.isEmpty {
            cands = [first + last + two(), first + "." + last, String(first.prefix(1)) + last + two(), first + "_" + last, last + first + two()]
        } else {
            cands = [first + two(), first + "_" + two(), first + two() + two()]
        }
        var seen = Set<String>()
        return cands.filter { seen.insert($0).inserted }
    }
}
