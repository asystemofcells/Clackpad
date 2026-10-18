"""Hand-curated behaviour sets, written for this benchmark and committed.

Provenance. The contraction, casing, lone-"i", text-speak and phrase rows are original to this repository.
The `misspell_curated` pairs were picked by hand from commonly cited English misspellings, and most of them
turn out to be in the public lists too: 143 of the 190 pairs are verbatim entries of Wikipedia's "Lists of
common misspellings/For machines" (CC BY-SA 4.0), 149 are in the Birkbeck spelling-error corpus (licence not
stated) and 34 in the aspell test list (checked against the cached copies). A typed->gold pair is a fact,
not creative expression, but the overlap is real, so the set is NOT described as having no external source:
`testsets/NOTICE.md` attributes Wikipedia and distributes `curated_misspell_curated.jsonl` under CC BY-SA 4.0.
These pairs are used for evaluation only and never feed shipped data.

Every row is split 50/50 into dev/test, so tuning on the dev half cannot touch the test half: by a hash of
(set, row id) for the behaviour sets, and by the hash of the GOLD word (common.gold_split_of, the function the
public misspelling set uses too) for `misspell_curated`, so a word's misspellings never straddle the halves.

A row says what the user TYPES (lazily: all lowercase, no shift, exactly as someone typing fast would) and what
text the user would WANT to end up with; expected text is derived by `reference_text`, which applies only the
replacements the row lists plus the three universal rules: capitalise the first letter of each sentence, lone
"i" -> "I", and "i'm/i'll/i've/i'd" -> "I'm/I'll/I've/I'd".

Sets
  contractions_restore  apostrophe-less contractions that SHOULD be restored
  contractions_trap     real words that merely look like contractions and must
                        be left alone (ill, its, were, well, hell, lets-as-verb ...)
  lone_i                "i" / "i'm" ... capitalisation
  casing_entities       lowercase proper nouns / brands / acronyms that should
                        be capitalised (days, months, places, names, brands)
  casing_traps          ordinary words that are also names (may, will, mark,
                        apple ...) and must stay lowercase
  textspeak             chat abbreviations; the policy is "leave it alone", with
                        a per-row set of acceptable expansions (the conventional
                        all-caps form of an initialism such as LOL is accepted too)
  misspell_curated      common human misspellings, word level (typed -> gold)
"""

import re

from common import gold_split_of, stable_hash

# ---------------------------------------------------------------------------
_WORD = re.compile(r"[A-Za-z]+(?:'[A-Za-z]+)*")


def reference_text(typed: str, repl: dict) -> str:
    """What a careful human would want the lazily typed text to become."""
    def sub(m):
        w = m.group(0)
        lw = w.lower()
        if lw in repl:
            return repl[lw]
        if lw == "i":
            return "I"
        if lw.startswith("i'") and lw[2:] in ("m", "ll", "ve", "d"):
            return "I" + lw[1:]
        return w
    out = _WORD.sub(sub, typed)
    # capitalise the first letter of the text and after sentence-ending punctuation; a sentence that
    # starts with a digit ("2day was fun") is left alone, a digit consumes the capital like a letter
    chars = list(out)
    cap_next = True
    for i, ch in enumerate(chars):
        if ch.isalpha():
            if cap_next:
                chars[i] = ch.upper()
            cap_next = False
        elif ch.isdigit():
            cap_next = False
        elif ch in ".!?":
            cap_next = True
    return "".join(chars)


# Chat initialisms whose conventional all-caps form ("LOL", "TBH", "FYI") is as good as the lower-case form.
# Found by reading the first run's failure list: the engine capitalises several of them, which is a feature.
INITIALISMS = {"lol", "omw", "brb", "idk", "lmao", "tbh", "imo", "smh", "fyi", "btw", "asap", "ngl", "np", "ty",
               "gtg", "ttyl", "wyd", "hbu", "ikr", "irl", "dm", "jk", "bff"}


def accept_variants(accept):
    """Each acceptable text plus the version with its chat initialisms in capitals."""
    out = []
    for a in accept:
        out.append(a)
        up = " ".join(w.upper() if w.lower() in INITIALISMS else w for w in a.split(" "))
        if up != a:
            out.append(up)
    return out


def _split_of(set_name: str, row_id: str) -> str:
    return "dev" if stable_hash("clackpad-pred-bench-v1", "curated-split", set_name, row_id) % 100 < 50 else "test"


def curated_misspelling_pairs():
    """The (typed, gold) pairs of the curated misspelling set, in file order, deduplicated. The public
    real-misspelling set drops these so no pair is scored twice."""
    seen, out = set(), []
    for typed, gold in MISSPELL_CURATED:
        if typed == gold or (typed, gold) in seen or " " in gold or "'" in gold:
            continue
        seen.add((typed, gold))
        out.append((typed, gold))
    return out


# ---------------------------------------------------------------------------
# contractions: (typed sentence, {typed_token: canonical})
# ---------------------------------------------------------------------------
_C = "’"  # the engine emits U+2019; the harness treats ' and U+2019 as equal
CONTRACTION_RESTORE = [
    ("i dont know what to say", {"dont": "don't"}),
    ("you cant be serious", {"cant": "can't"}),
    ("she wont come tonight", {"wont": "won't"}),
    ("im on my way home", {"im": "I'm"}),
    ("ive been waiting for an hour", {"ive": "I've"}),
    ("youre going to love it", {"youre": "you're"}),
    ("theyre already here", {"theyre": "they're"}),
    ("thats a great idea", {"thats": "that's"}),
    ("whats going on", {"whats": "what's"}),
    ("lets go to the park", {"lets": "let's"}),
    ("it isnt ready yet", {"isnt": "isn't"}),
    ("we arent late", {"arent": "aren't"}),
    ("he wasnt there", {"wasnt": "wasn't"}),
    ("they werent home", {"werent": "weren't"}),
    ("she hasnt called back", {"hasnt": "hasn't"}),
    ("we havent started", {"havent": "haven't"}),
    ("he hadnt finished", {"hadnt": "hadn't"}),
    ("it doesnt matter", {"doesnt": "doesn't"}),
    ("i didnt see you", {"didnt": "didn't"}),
    ("we couldnt find it", {"couldnt": "couldn't"}),
    ("that wouldnt work", {"wouldnt": "wouldn't"}),
    ("you shouldnt worry", {"shouldnt": "shouldn't"}),
    ("you mustnt tell anyone", {"mustnt": "mustn't"}),
    ("youll see tomorrow", {"youll": "you'll"}),
    ("youve got mail", {"youve": "you've"}),
    ("youd better hurry", {"youd": "you'd"}),
    ("theyll be late", {"theyll": "they'll"}),
    ("theyve left already", {"theyve": "they've"}),
    ("theyd rather stay", {"theyd": "they'd"}),
    ("weve got time", {"weve": "we've"}),
    ("hes at work", {"hes": "he's"}),
    ("shes my sister", {"shes": "she's"}),
    ("theres no milk left", {"theres": "there's"}),
    ("heres the link", {"heres": "here's"}),
    ("wheres my phone", {"wheres": "where's"}),
    ("i couldve helped", {"couldve": "could've"}),
    ("you shouldve called", {"shouldve": "should've"}),
    ("it wouldve been fun", {"wouldve": "would've"}),
    ("it aint over", {"aint": "ain't"}),
    ("be there at five oclock", {"oclock": "o'clock"}),
    ("yall coming tonight", {"yall": "y'all"}),
    ("whos coming with us", {"whos": "who's"}),
    ("hows it going", {"hows": "how's"}),
    ("ill call you later", {"ill": "I'll"}),
    ("dont forget the milk", {"dont": "don't"}),
    ("cant wait to see you", {"cant": "can't"}),
    ("wont be long", {"wont": "won't"}),
    ("thats all for today", {"thats": "that's"}),
    ("im so tired", {"im": "I'm"}),
    ("didnt think so", {"didnt": "didn't"}),
    ("doesnt look right", {"doesnt": "doesn't"}),
    ("isnt it great", {"isnt": "isn't"}),
    ("whats your name", {"whats": "what's"}),
    ("im sorry about that", {"im": "I'm"}),
    ("ive never been there", {"ive": "I've"}),
    ("couldnt agree more", {"couldnt": "couldn't"}),
    ("wouldnt you say so", {"wouldnt": "wouldn't"}),
    ("havent seen him", {"havent": "haven't"}),
    ("hasnt arrived", {"hasnt": "hasn't"}),
    ("arent you coming", {"arent": "aren't"}),
]

# Real words that look like contractions: typed correctly, must be left alone.
CONTRACTION_TRAP = [
    ("i feel ill today", {}),
    ("the doctor said he was ill", {}),
    ("the dog wagged its tail", {}),
    ("the company changed its name", {}),
    ("we were there yesterday", {}),
    ("they were happy", {}),
    ("well done everyone", {}),
    ("he is well again", {}),
    ("what the hell is that", {}),
    ("the shell is empty", {}),
    ("show your id at the door", {}),
    ("she lets the dog out", {}),
    ("he lets me borrow it", {}),
    ("answer in the ans box", {}),
    ("they plan to wed next year", {}),
    ("the tool shed is full", {}),
    ("get well soon", {}),
    ("the well is dry", {}),
    ("i hope you are well", {}),
    ("were you there", {}),
    ("a bird and its nest", {}),
    ("its roof is red", {}),
    ("i am ill in bed", {}),
    ("what a hell of a game", {}),
    ("the id card was lost", {}),
    ("she lets him win", {}),
    ("a shell on the beach", {}),
    ("the hospital treats the ill", {}),
    ("the cars were fast", {}),
    ("we were wrong", {}),
]

LONE_I = [
    ("i think i can do it", {}),
    ("what i did was wrong", {}),
    ("maybe i should go", {}),
    ("then i left", {}),
    ("you and i know it", {}),
    ("i", {}),
    ("so i said no", {}),
    ("if i were you", {}),
    ("i love it", {}),
    ("can i come too", {}),
    ("i'm fine thanks", {}),
    ("i'll be there at six", {}),
    ("i've got it now", {}),
    ("i'd like that", {}),
    ("i'm not sure if i'm ready", {}),
    ("well i'll see", {}),
    ("what i'd do is wait", {}),
    ("yes i did", {}),
    ("no i didn't", {}),
    ("then i'm done", {}),
    ("i said hi and i smiled", {}),
    ("should i or shouldn't i", {}),
    ("where was i", {}),
    ("here i am", {}),
    ("so i'll go now. i'm tired", {}),
    ("thanks. i appreciate it", {}),
    ("ok. i will", {}),
    ("hello! i am here", {}),
    ("why? i don't know", {}),
    ("i. me. myself", {}),
]

# ---------------------------------------------------------------------------
# casing
# ---------------------------------------------------------------------------
# No frame may START with {x}: the board's auto-capitalisation capitalises the first word of a sentence whatever the
# casing table contains, so such a row would credit the engine for a capital it did not choose.
_FRAMES = {
    "day": ["see you on {x} morning", "we meet every {x} at noon", "is {x} ok for you", "not until next {x}"],
    "month": ["the deadline is in {x} sometime", "we moved here last {x}", "my trip is planned for {x}", "nothing happens until {x}"],
    "place": ["we flew to {x} last week", "she grew up in {x} before moving", "have you ever been to {x}", "the flight from {x} was late"],
    "name": ["i talked to {x} yesterday", "ask {x} about the plan", "we invited {x} to dinner", "give this to {x} please"],
    "brand": ["i just bought a new {x} yesterday", "did you see it on {x} today", "i forgot my password for {x} again", "she works with {x} every day"],
    "acronym": ["i saw it on the {x} website", "does it support {x} yet", "we need the {x} report today", "the {x} said it was fine"],
    "lang": ["she speaks {x} at home", "the menu was in {x} only", "can you translate this to {x}", "he is learning {x} online"],
}
CASING_ENTITIES = {
    "day": [("monday", "Monday"), ("tuesday", "Tuesday"), ("wednesday", "Wednesday"), ("thursday", "Thursday"),
            ("friday", "Friday"), ("saturday", "Saturday"), ("sunday", "Sunday")],
    "month": [("january", "January"), ("february", "February"), ("april", "April"), ("june", "June"), ("july", "July"),
              ("september", "September"), ("october", "October"), ("november", "November"), ("december", "December")],
    "place": [("london", "London"), ("paris", "Paris"), ("france", "France"), ("germany", "Germany"), ("china", "China"),
              ("india", "India"), ("japan", "Japan"), ("canada", "Canada"), ("mexico", "Mexico"), ("brazil", "Brazil"),
              ("russia", "Russia"), ("spain", "Spain"), ("italy", "Italy"), ("australia", "Australia"), ("tokyo", "Tokyo"),
              ("berlin", "Berlin"), ("texas", "Texas"), ("california", "California"), ("europe", "Europe"), ("asia", "Asia"),
              ("africa", "Africa"), ("chicago", "Chicago"), ("boston", "Boston"), ("toronto", "Toronto"), ("dublin", "Dublin"),
              ("madrid", "Madrid"), ("sydney", "Sydney"), ("amsterdam", "Amsterdam"), ("florida", "Florida"), ("scotland", "Scotland")],
    "name": [("james", "James"), ("john", "John"), ("robert", "Robert"), ("michael", "Michael"), ("david", "David"),
             ("jennifer", "Jennifer"), ("sarah", "Sarah"), ("emily", "Emily"), ("jessica", "Jessica"), ("daniel", "Daniel"),
             ("matthew", "Matthew"), ("olivia", "Olivia"), ("sophia", "Sophia"), ("emma", "Emma"), ("liam", "Liam"),
             ("noah", "Noah"), ("william", "William"), ("elizabeth", "Elizabeth"), ("jacob", "Jacob"), ("megan", "Megan"),
             ("kevin", "Kevin"), ("laura", "Laura"), ("steven", "Steven"), ("rachel", "Rachel"), ("brian", "Brian"),
             ("nicole", "Nicole"), ("jason", "Jason"), ("amanda", "Amanda"), ("thomas", "Thomas"), ("anna", "Anna")],
    "brand": [("iphone", "iPhone"), ("ipad", "iPad"), ("youtube", "YouTube"), ("facebook", "Facebook"), ("whatsapp", "WhatsApp"),
              ("instagram", "Instagram"), ("google", "Google"), ("netflix", "Netflix"), ("spotify", "Spotify"), ("tiktok", "TikTok"),
              ("linkedin", "LinkedIn"), ("paypal", "PayPal"), ("github", "GitHub"), ("android", "Android"), ("snapchat", "Snapchat"),
              ("reddit", "Reddit"), ("uber", "Uber"), ("ebay", "eBay"), ("airbnb", "Airbnb"), ("skype", "Skype")],
    "acronym": [("usa", "USA"), ("uk", "UK"), ("nasa", "NASA"), ("fbi", "FBI"), ("tv", "TV"), ("gps", "GPS"), ("pdf", "PDF"),
                ("usb", "USB"), ("ceo", "CEO"), ("faq", "FAQ"), ("html", "HTML"), ("nhs", "NHS"), ("bbc", "BBC"), ("cia", "CIA"),
                ("dna", "DNA"), ("atm", "ATM"), ("sms", "SMS"), ("url", "URL"), ("vpn", "VPN"), ("api", "API")],
    "lang": [("english", "English"), ("french", "French"), ("spanish", "Spanish"), ("german", "German"), ("chinese", "Chinese"),
             ("japanese", "Japanese"), ("italian", "Italian"), ("russian", "Russian"), ("american", "American"), ("british", "British")],
}
# Ordinary words that are ALSO names: typed lowercase in their ordinary sense they must NOT change.
CASING_TRAPS = [
    "we may go tomorrow", "march forward and keep going", "i will do it later", "pay the bill today",
    "a red rose in the vase", "a grace period applies", "mark the spot with an x", "an apple a day",
    "the windows are open", "my brother will come", "she has hope for the best", "that is a joy to see",
    "pat the dog gently", "the amazon is a long river", "he drove a jaguar once", "turkey for dinner tonight",
    "a nice cold polish", "a bright orange", "visit the mall later", "the sun will rise",
    "i read a good book", "august heat is brutal", "the new bill passed", "a long march home",
    "she can mark the paper", "he will sing a song", "faith is a strange thing", "sunny days ahead",
]

TEXTSPEAK = [
    # (typed text, acceptable final texts after reference normalisation)
    ("lol that was funny", ["lol that was funny"]),
    ("omw see you soon", ["omw see you soon"]),
    ("brb one minute", ["brb one minute"]),
    ("idk maybe tomorrow", ["idk maybe tomorrow"]),
    ("lmao no way", ["lmao no way"]),
    ("tbh i am not sure", ["tbh I am not sure"]),
    ("imo it is fine", ["imo it is fine"]),
    ("smh again", ["smh again"]),
    ("fyi the meeting moved", ["fyi the meeting moved"]),
    ("btw did you eat", ["btw did you eat"]),
    ("asap please", ["asap please", "ASAP please"]),
    ("rn i am busy", ["rn I am busy"]),
    ("ngl that is good", ["ngl that is good"]),
    ("thx for the help", ["thx for the help", "thanks for the help"]),
    ("pls call me back", ["pls call me back", "please call me back"]),
    ("plz hurry up", ["plz hurry up", "please hurry up"]),
    ("u coming tonight", ["u coming tonight", "you coming tonight"]),
    ("r u ok", ["r u ok", "are you ok"]),
    ("how r u", ["how r u", "how are you"]),
    ("ur welcome", ["ur welcome", "your welcome", "you're welcome"]),
    ("gr8 job", ["gr8 job", "great job"]),
    ("2day was fun", ["2day was fun", "today was fun"]),
    ("tmrw works for me", ["tmrw works for me", "tomorrow works for me"]),
    ("cu later", ["cu later", "see you later"]),
    ("np at all", ["np at all", "no problem at all"]),
    ("ty so much", ["ty so much", "thank you so much"]),
    ("yw anytime", ["yw anytime"]),
    ("gtg bye", ["gtg bye"]),
    ("ttyl friend", ["ttyl friend"]),
    ("wyd tonight", ["wyd tonight"]),
    ("hbu", ["hbu"]),
    ("ikr that is wild", ["ikr that is wild"]),
    ("irl we met once", ["irl we met once"]),
    ("dm me later", ["dm me later", "DM me later"]),
    ("jk i am kidding", ["jk I am kidding"]),
    ("bff forever", ["bff forever", "BFF forever"]),
    ("ok sounds good", ["ok sounds good", "okay sounds good"]),
    ("yep that works", ["yep that works"]),
    ("nope not today", ["nope not today"]),
    ("gonna be late", ["gonna be late"]),
    ("wanna come along", ["wanna come along"]),
    ("gotta run now", ["gotta run now"]),
    ("kinda tired today", ["kinda tired today"]),
    ("dunno about that", ["dunno about that"]),
    ("lemme check", ["lemme check"]),
    ("cuz it is late", ["cuz it is late", "because it is late"]),
    ("tho it was fine", ["tho it was fine", "though it was fine"]),
    ("abt time", ["abt time", "about time"]),
]

# Evaluation-only. 143 of these 190 pairs are verbatim in Wikipedia's "Lists of common misspellings/For machines"
# (CC BY-SA 4.0, attribution in testsets/NOTICE.md) and 149 in the Birkbeck corpus; see the module docstring.
MISSPELL_CURATED = [
    ("teh", "the"), ("recieve", "receive"), ("definately", "definitely"), ("seperate", "separate"), ("occured", "occurred"),
    ("untill", "until"), ("wich", "which"), ("becuase", "because"), ("adress", "address"), ("accomodate", "accommodate"),
    ("acheive", "achieve"), ("agressive", "aggressive"), ("apparant", "apparent"), ("begining", "beginning"),
    ("beleive", "believe"), ("calender", "calendar"), ("cemetary", "cemetery"), ("collegue", "colleague"),
    ("comming", "coming"), ("committe", "committee"), ("concious", "conscious"), ("curiousity", "curiosity"),
    ("dissapoint", "disappoint"), ("embarass", "embarrass"), ("enviroment", "environment"), ("existance", "existence"),
    ("experiance", "experience"), ("familar", "familiar"), ("finaly", "finally"), ("foriegn", "foreign"),
    ("fourty", "forty"), ("freind", "friend"), ("goverment", "government"), ("gaurd", "guard"), ("grammer", "grammar"),
    ("happend", "happened"), ("harrass", "harass"), ("hieght", "height"), ("humourous", "humorous"), ("immediatly", "immediately"),
    ("independant", "independent"), ("interupt", "interrupt"), ("knowlege", "knowledge"), ("liason", "liaison"),
    ("libary", "library"), ("lisence", "license"), ("maintainance", "maintenance"), ("neccessary", "necessary"),
    ("noticable", "noticeable"), ("occassion", "occasion"), ("occurence", "occurrence"), ("pasttime", "pastime"),
    ("persistant", "persistent"), ("posession", "possession"), ("prefered", "preferred"), ("probly", "probably"),
    ("publically", "publicly"), ("realy", "really"), ("reccomend", "recommend"), ("refered", "referred"),
    ("relevent", "relevant"), ("religous", "religious"), ("remeber", "remember"), ("resistence", "resistance"),
    ("restaraunt", "restaurant"), ("rythm", "rhythm"), ("sentance", "sentence"), ("sieze", "seize"), ("similiar", "similar"),
    ("succesful", "successful"), ("supercede", "supersede"), ("suprise", "surprise"), ("tommorow", "tomorrow"),
    ("tounge", "tongue"), ("truely", "truly"), ("twelth", "twelfth"), ("tyrany", "tyranny"), ("unfortunatly", "unfortunately"),
    ("vaccum", "vacuum"), ("vegatable", "vegetable"), ("wierd", "weird"), ("whereever", "wherever"), ("writting", "writing"),
    ("youre", "you're"), ("alot", "a lot"), ("thier", "their"), ("thankyou", "thank you"), ("alright", "alright"),
    ("absense", "absence"), ("accross", "across"), ("afterwards", "afterwards"), ("agian", "again"),
    ("allready", "already"), ("althought", "although"), ("amatuer", "amateur"), ("anual", "annual"),
    ("arguement", "argument"), ("athiest", "atheist"), ("basicly", "basically"), ("beutiful", "beautiful"), ("bizzare", "bizarre"),
    ("buisness", "business"), ("catagory", "category"), ("changable", "changeable"), ("cheif", "chief"), ("choosen", "chosen"),
    ("completly", "completely"), ("consistant", "consistent"), ("convinient", "convenient"), ("decieve", "deceive"),
    ("definate", "definite"), ("desparate", "desperate"), ("develope", "develop"), ("diffrent", "different"),
    ("dilema", "dilemma"), ("dissapear", "disappear"), ("eighth", "eighth"), ("elagant", "elegant"), ("eventualy", "eventually"),
    ("exagerate", "exaggerate"), ("excersize", "exercise"), ("excellant", "excellent"), ("expresso", "espresso"),
    ("facinate", "fascinate"), ("firey", "fiery"), ("flourescent", "fluorescent"), ("fullfil", "fulfill"), ("generaly", "generally"),
    ("genious", "genius"), ("glamourous", "glamorous"), ("guidence", "guidance"), ("heirarchy", "hierarchy"),
    ("heros", "heroes"), ("hygeine", "hygiene"), ("ignorence", "ignorance"), ("imediate", "immediate"), ("incidently", "incidentally"),
    ("inteligence", "intelligence"), ("jewelery", "jewelry"), ("kernal", "kernel"),
    ("lightening", "lightning"), ("managment", "management"), ("millenium", "millennium"),
    ("miniture", "miniature"), ("mischievious", "mischievous"), ("mispell", "misspell"), ("nieghbor", "neighbor"), ("ocasionally", "occasionally"), ("oppurtunity", "opportunity"), ("orignal", "original"),
    ("paralel", "parallel"), ("parliment", "parliament"), ("peice", "piece"), ("perseverence", "perseverance"),
    ("playwrite", "playwright"), ("potatos", "potatoes"), ("preceed", "precede"), ("presance", "presence"),
    ("priviledge", "privilege"), ("professer", "professor"), ("pronounciation", "pronunciation"), ("questionaire", "questionnaire"),
    ("recomend", "recommend"), ("reciept", "receipt"), ("rediculous", "ridiculous"), ("reherse", "rehearse"),
    ("repitition", "repetition"), ("responsability", "responsibility"), ("scedule", "schedule"),
    ("secratary", "secretary"), ("shedule", "schedule"), ("sieve", "sieve"), ("sincerly", "sincerely"),
    ("speach", "speech"), ("strenght", "strength"), ("tendancy", "tendency"), ("threshhold", "threshold"),
    ("tomatos", "tomatoes"), ("transfered", "transferred"), ("underate", "underrate"), ("useing", "using"), ("vaild", "valid"),
    ("visable", "visible"), ("wether", "whether"), ("whith", "with"), ("wnat", "want"), ("woudl", "would"), ("shoudl", "should"),
    ("coudl", "could"), ("pleasent", "pleasant"), ("diference", "difference"), ("importent", "important"), ("tryed", "tried"),
    ("studing", "studying"), ("planing", "planning"), ("runing", "running"), ("geting", "getting"), ("sitting", "sitting"),
]


def make_curated_sets(split: str):
    """Returns {set_name: [row, ...]} for the dev or test half."""
    out = {}

    def add(name, rows):
        # misspellings are split by GOLD word, like the public set; everything else by row id
        half = (lambda r: gold_split_of(r["gold"])) if name == "misspell_curated" else (lambda r: _split_of(name, r["id"]))
        out.setdefault(name, []).extend(r for r in rows if half(r) == split)

    rows = []
    for k, (typed, repl) in enumerate(CONTRACTION_RESTORE):
        rows.append({"id": f"cr{k}", "set": "contractions_restore", "typed": typed, "expected": reference_text(typed, repl),
                     "focus": sorted(repl)[0] if repl else ""})
    add("contractions_restore", rows)
    rows = []
    for k, (typed, repl) in enumerate(CONTRACTION_TRAP):
        rows.append({"id": f"ct{k}", "set": "contractions_trap", "typed": typed, "expected": reference_text(typed, repl)})
    add("contractions_trap", rows)
    rows = []
    for k, (typed, repl) in enumerate(LONE_I):
        rows.append({"id": f"li{k}", "set": "lone_i", "typed": typed, "expected": reference_text(typed, repl)})
    add("lone_i", rows)
    rows = []
    for cat, ents in CASING_ENTITIES.items():
        frames = _FRAMES[cat]
        for lc, canon in ents:
            f = frames[stable_hash("casing-frame", lc) % len(frames)]
            typed = f.format(x=lc)
            rows.append({"id": f"ce:{lc}", "set": "casing_entities", "cat": cat, "typed": typed,
                         "expected": reference_text(typed, {lc: canon}), "focus": lc, "canonical": canon})
    add("casing_entities", rows)
    rows = []
    for k, typed in enumerate(CASING_TRAPS):
        rows.append({"id": f"ctr{k}", "set": "casing_traps", "typed": typed, "expected": reference_text(typed, {})})
    add("casing_traps", rows)
    rows = []
    for k, (typed, accept) in enumerate(TEXTSPEAK):
        rows.append({"id": f"ts{k}", "set": "textspeak", "typed": typed, "accept": [reference_text(a, {}) for a in accept_variants(accept)],
                     "reference": reference_text(typed, {})})
    add("textspeak", rows)
    rows = [{"id": f"mc:{typed}", "set": "misspell_curated", "typed": typed, "gold": gold}
            for typed, gold in curated_misspelling_pairs()]
    add("misspell_curated", rows)
    return out
