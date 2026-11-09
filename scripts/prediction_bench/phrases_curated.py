"""Everyday messaging phrases, hand-written for this benchmark.

The data-driven phrase list (build_lists.py) is dominated by whatever the licensed
corpora contain (assistant-style prompts, Singlish SMS, Tatoeba's "Tom and Mary").
This list is the kind of phrase a person actually sends from a phone, so the phrase
metric has a human-curated counterpart. It is not derived from any corpus and is
committed with the repo.
"""

_RAW = """
on my way|let me know|sounds good|see you tomorrow|thank you so much|talk to you later|no problem|i'll be there soon|happy birthday
good night|good morning|how are you|what's up|i love you|i'm sorry|call me when you can|be right back|running a bit late
can't wait to see you|see you soon|have a great day|thanks for letting me know|i'll let you know|sounds like a plan|that works for me
what time works for you|where are you|are you free tonight|do you want to grab lunch|i miss you|good luck|congratulations|get well soon
take care|safe travels|nice to meet you|i'm on the way|i'm at home|i just got home|i'll call you back|can you call me|please call me
i'll text you later|let's catch up soon|thanks again|you're welcome|no worries|my pleasure|of course|absolutely|i agree|i don't think so
not sure yet|maybe later|i'll think about it|let me check|let me think about it|give me a minute|one second|hold on|just a moment
i'm in a meeting|i'm driving right now|i'll message you later|what do you think|what are you doing|what are you up to|how was your day
how's it going|long time no see|hope you're doing well|hope you feel better|thinking of you|i'm so proud of you|that's great news
that's awesome|that's so funny|that sounds fun|that makes sense|good to know|thanks for your help|i appreciate it
i really appreciate your help|sorry for the delay|sorry i missed your call|sorry for the late reply|i'll get back to you|please let me know
feel free to reach out|looking forward to it|looking forward to seeing you|see you at the meeting|see you on monday|see you tonight
see you later|talk soon|have a good weekend|have a nice evening|happy new year|merry christmas|happy anniversary|welcome back
thanks for coming|thank you for your time|best regards|kind regards|thanks in advance|please find attached|i have attached the file
can we reschedule|what's the address|send me the address|i'll send it over|just checking in|any updates|i'll be back soon|i'm running late
traffic is bad|i'm almost there|i'm outside|i'm here|where should we meet|what's your number|how much is it|i don't understand
can you explain|could you repeat that|i didn't get that|that's correct|that's not right|i think so|i hope so|i guess so|probably not
for sure|no way|oh my god|are you serious|you're kidding|good job|well done|nice work|great idea|good point|fair enough|makes sense
i'm not sure|i have no idea|i forgot|i remember|i'll do it|i'll try|i can help|let me help you|do you need anything|do you need help
what happened|what's wrong|are you ok|i'm fine|i'm tired|i'm hungry|i'm bored|i'm busy|i'm free|i'm ready|i'm coming|i'm leaving
thanks for dinner|thanks for the invite|what should we eat|let's go for a walk|do you want to come over|i'll bring snacks
the meeting is at three|the meeting has been moved|can you send me the link|i'll join in a minute|i can't make it|i'll be a few minutes late
please confirm|confirmed|done|got it|noted|thanks a lot|thanks so much|many thanks|cheers|bye for now|good afternoon|good evening
sweet dreams|sleep well|rest well|enjoy your trip|enjoy your meal|enjoy the show|have fun|stay safe|drive safe|text me when you land
"""

PHRASES_CURATED = []
_seen = set()
for _p in _RAW.replace("\n", "|").split("|"):
    _p = _p.strip()
    if _p and _p not in _seen:
        _seen.add(_p)
        PHRASES_CURATED.append(_p)
