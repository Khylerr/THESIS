"""Bigger FSL gloss -> English dataset for the T5 (replaces the 20 pairs x 5 copies of the
training notebook). Every gloss uses only the notebook's 30 vocab_words, so the app's word pad
and validation stay valid.

    python make_gloss_dataset.py <out_dir>

Writes <out_dir>/fsl_gloss_train.csv, fsl_gloss_val.csv, fsl_gloss_test.csv (columns gloss,sentence).
- Each gloss appears ONCE in exactly one file: no copies, so the test score means "new
  combinations", not "sentences it already saw" (the notebook's duplicated split could not show that).
- The notebook's 20 original pairs are all in train, unchanged; its 5 held-out glosses are all
  in test, with the notebook's own reference sentences.
- Sentences come from fixed rules (below) so the style is consistent:
    * mother / father are capitalised only at the start of a sentence ("Mother is happy.",
      "Today mother is happy.", "Hello mother."). (v1 of these rules wrote "but Mother is ..."
      mid-sentence but "Hello mother": the retrained model could not tell them apart.)
    * friend / sister: "My friend", "my sister"
    * states + NOW = "right now" ("My sister is excited right now."); actions + NOW = "now"
    * time at the start of the gloss = at the start of the sentence ("Tomorrow I will go to school.")
"""
import csv
import os
import random
import sys

VOCAB = {
    "HELLO", "HOW", "YOU", "GOOD", "MORNING", "THANK", "SEE", "TOMORROW",
    "MOTHER", "HAPPY", "FATHER", "TIRED", "TODAY", "FRIEND", "SAD",
    "ME", "FEEL", "SISTER", "EXCITED", "NOW", "WANT", "GO", "HOME",
    "WORK", "STAY", "SCHOOL", "YESTERDAY", "HOSPITAL", "STORE", "BUT",
}

ORIGINAL = [  # TestT5Small.ipynb cell 1
    ("HELLO", "Hello."), ("HELLO HOW YOU", "Hello, how are you?"), ("GOOD MORNING", "Good morning."),
    ("THANK YOU", "Thank you."), ("SEE YOU TOMORROW", "See you tomorrow."),
    ("MOTHER HAPPY", "Mother is happy."), ("FATHER TIRED TODAY", "Father is tired today."),
    ("FRIEND SAD", "My friend is sad."), ("ME FEEL GOOD", "I feel good."),
    ("SISTER EXCITED NOW", "My sister is excited right now."), ("ME WANT GO HOME", "I want to go home."),
    ("FATHER GO WORK NOW", "Father is going to work now."),
    ("MOTHER STAY HOME TODAY", "Mother is staying home today."),
    ("FRIEND GO SCHOOL TOMORROW", "My friend will go to school tomorrow."),
    ("ME GO HOSPITAL YESTERDAY", "I went to the hospital yesterday."),
    ("HELLO FRIEND HOW YOU", "Hello my friend, how are you?"),
    ("MOTHER TIRED GO HOME", "Mother is tired and going home."),
    ("TODAY ME HAPPY SEE YOU", "Today I am happy to see you."),
    ("FATHER GO STORE NOW", "Father is going to the store now."),
    ("TOMORROW ME GO SCHOOL", "Tomorrow I will go to school."),
]
HELD_OUT = [  # TestT5Small.ipynb cell 8
    ("HELLO MOTHER HOW YOU", "Hello mother, how are you?"), ("FATHER HAPPY TODAY", "Father is happy today."),
    ("SISTER WANT GO HOME", "My sister wants to go home."), ("GOOD MORNING FRIEND", "Good morning my friend."),
    ("TOMORROW ME GO HOSPITAL", "Tomorrow I will go to the hospital."),
]

# subject: words, be-present, be-past, third person (wants/feels)
SUBJ = {
    "ME": ("I", "am", "was", False),
    "YOU": ("you", "are", "were", False),
    "MOTHER": ("mother", "is", "was", True),
    "FATHER": ("father", "is", "was", True),
    "SISTER": ("my sister", "is", "was", True),
    "FRIEND": ("my friend", "is", "was", True),
}
PEOPLE = ["MOTHER", "FATHER", "SISTER", "FRIEND"]
VOC = {"MOTHER": "mother", "FATHER": "father", "SISTER": "my sister", "FRIEND": "my friend"}
STATES = {"HAPPY": "happy", "SAD": "sad", "TIRED": "tired", "EXCITED": "excited"}
FEELINGS = dict(STATES, GOOD="good")
GO_TO = {"HOME": "home", "SCHOOL": "to school", "WORK": "to work", "HOSPITAL": "to the hospital", "STORE": "to the store"}
STAY_AT = {"HOME": "home", "SCHOOL": "at school", "WORK": "at work", "HOSPITAL": "at the hospital"}
TIME_WORD = {"TODAY": "today", "TOMORROW": "tomorrow", "YESTERDAY": "yesterday"}


def cap(s):
    return s[0].upper() + s[1:]


def verb3(base, third):
    return base + ("s" if third else "")


def place_time(gloss_core, clause, time, state, start_ok=True):
    """Yield (gloss, sentence) with the time word at the end and (if allowed) at the start."""
    if time is None:
        yield " ".join(gloss_core), cap(clause) + "."
        return
    tw = ("right now" if state else "now") if time == "NOW" else TIME_WORD[time]
    yield " ".join(gloss_core + [time]), cap(clause) + " " + tw + "."
    if start_ok:
        yield " ".join([time] + gloss_core), cap(tw if time != "NOW" else "now") + " " + clause + "."


def generate():
    out = []
    add = out.extend
    for s, (np_, be, was, third) in SUBJ.items():
        # 1. states: MOTHER HAPPY [time]
        for w, adj in STATES.items():
            for t in (None, "NOW", "TODAY"):
                add(place_time([s, w], f"{np_} {be} {adj}", t, state=True))
            add(place_time([s, w], f"{np_} {was} {adj}", "YESTERDAY", state=True))
            add(place_time([s, w], f"{np_} will be {adj}", "TOMORROW", state=True))
        # 2. feel: ME FEEL GOOD [time]
        for w, adj in FEELINGS.items():
            for t in (None, "NOW", "TODAY"):
                add(place_time([s, "FEEL", w], f"{np_} {verb3('feel', third)} {adj}", t, state=True))
            add(place_time([s, "FEEL", w], f"{np_} felt {adj}", "YESTERDAY", state=True))
        # 3. go: FATHER GO WORK NOW
        for w, pp in GO_TO.items():
            for t in (None, "NOW", "TODAY"):
                add(place_time([s, "GO", w], f"{np_} {be} going {pp}", t, state=False))
            add(place_time([s, "GO", w], f"{np_} will go {pp}", "TOMORROW", state=False))
            add(place_time([s, "GO", w], f"{np_} went {pp}", "YESTERDAY", state=False))
        # 4. stay: MOTHER STAY HOME TODAY
        for w, pp in STAY_AT.items():
            for t in (None, "NOW", "TODAY"):
                add(place_time([s, "STAY", w], f"{np_} {be} staying {pp}", t, state=False))
            add(place_time([s, "STAY", w], f"{np_} will stay {pp}", "TOMORROW", state=False))
            add(place_time([s, "STAY", w], f"{np_} stayed {pp}", "YESTERDAY", state=False))
        # 5. want: ME WANT GO HOME / ME WANT STAY HOME / FRIEND WANT SEE YOU
        for w, pp in GO_TO.items():
            for t in (None, "NOW", "TODAY"):
                add(place_time([s, "WANT", "GO", w], f"{np_} {verb3('want', third)} to go {pp}", t, state=False))
            add(place_time([s, "WANT", "GO", w], f"{np_} wanted to go {pp}", "YESTERDAY", state=False))
        for w, pp in STAY_AT.items():
            add(place_time([s, "WANT", "STAY", w], f"{np_} {verb3('want', third)} to stay {pp}", None, state=False))
        # 6. work as a verb: FATHER WORK TODAY
        for t in (None, "NOW", "TODAY"):
            add(place_time([s, "WORK"], f"{np_} {be} working", t, state=False))
        add(place_time([s, "WORK"], f"{np_} will work", "TOMORROW", state=False))
        add(place_time([s, "WORK"], f"{np_} worked", "YESTERDAY", state=False))
        # 7. state + going: MOTHER TIRED GO HOME
        for a, adj in STATES.items():
            for w, pp in GO_TO.items():
                add(place_time([s, a, "GO", w], f"{np_} {be} {adj} and going {pp}", None, state=False))
        if s != "YOU":
            # 8. happy to see you: TODAY ME HAPPY SEE YOU
            add(place_time([s, "WANT", "SEE", "YOU"], f"{np_} {verb3('want', third)} to see you", None, state=False))
            for a in ("HAPPY", "EXCITED"):
                for t in (None, "TODAY", "NOW"):
                    add(place_time([s, a, "SEE", "YOU"], f"{np_} {be} {STATES[a]} to see you", t, state=True))
    # 9. greetings
    add([("HELLO", "Hello."), ("HELLO HOW YOU", "Hello, how are you?"), ("HOW YOU", "How are you?"),
         ("GOOD MORNING", "Good morning."), ("GOOD MORNING HOW YOU", "Good morning, how are you?"),
         ("THANK YOU", "Thank you."), ("SEE YOU TOMORROW", "See you tomorrow."), ("SEE YOU TODAY", "See you today."),
         ("HELLO GOOD MORNING", "Hello, good morning.")])
    for p in PEOPLE:
        v = VOC[p]
        add([(f"HELLO {p}", f"Hello {v}."), (f"HELLO {p} HOW YOU", f"Hello {v}, how are you?"),
             (f"GOOD MORNING {p}", f"Good morning {v}."), (f"GOOD MORNING {p} HOW YOU", f"Good morning {v}, how are you?"),
             (f"THANK YOU {p}", f"Thank you {v}."), (f"SEE YOU TOMORROW {p}", f"See you tomorrow {v}."),
             (f"HELLO {p} GOOD MORNING", f"Hello {v}, good morning.")])
    # 10. BUT: two short clauses
    rnd = random.Random(7)
    subjects = list(SUBJ)
    clauses = []
    for s in subjects:
        np_, be, _, third = SUBJ[s]
        for a, adj in STATES.items():
            clauses.append(([s, a], np_, f"{be} {adj}"))
        for w, pp in GO_TO.items():
            clauses.append(([s, "GO", w], np_, f"{be} going {pp}"))
        clauses.append(([s, "STAY", "HOME"], np_, f"{be} staying home"))
    pairs = set()
    while len(pairs) < 160:
        c1, c2 = rnd.sample(clauses, 2)
        if c1[0][0] == c2[0][0] or c1[2] == c2[2]:   # same person, or "X is sad but Y is sad"
            continue
        g = " ".join(c1[0] + ["BUT"] + c2[0])
        sent = cap(f"{c1[1]} {c1[2]} but {c2[1]} {c2[2]}") + "."
        pairs.add((g, sent))
    add(sorted(pairs))
    return out


def main(out_dir):
    data = generate()
    by_gloss = {}
    for g, s in data:
        assert set(g.split()) <= VOCAB, (g, set(g.split()) - VOCAB)
        if g in by_gloss:
            assert by_gloss[g] == s, f"same gloss, two sentences: {g!r}: {by_gloss[g]!r} / {s!r}"
        by_gloss[g] = s
    # the generator must reproduce the notebook's own pairs exactly (same style)
    for g, s in ORIGINAL + HELD_OUT:
        assert by_gloss.get(g) == s, f"rule mismatch for {g!r}: {by_gloss.get(g)!r} != {s!r}"

    fixed_train = {g for g, _ in ORIGINAL}
    fixed_test = {g for g, _ in HELD_OUT}
    rest = sorted(set(by_gloss) - fixed_train - fixed_test)
    random.Random(42).shuffle(rest)
    n_test = round(0.15 * len(by_gloss)) - len(fixed_test)
    n_val = round(0.10 * len(by_gloss))
    test = sorted(fixed_test) + rest[:n_test]
    val = rest[n_test:n_test + n_val]
    train = sorted(fixed_train) + rest[n_test + n_val:]
    assert not (set(train) & set(val)) and not (set(train) & set(test)) and not (set(val) & set(test))
    # every word the test uses must appear in training
    train_words = {w for g in train for w in g.split()}
    assert {w for g in test + val for w in g.split()} <= train_words

    os.makedirs(out_dir, exist_ok=True)
    for name, gl in (("train", train), ("val", val), ("test", test)):
        rows = sorted(gl)
        with open(os.path.join(out_dir, f"fsl_gloss_{name}.csv"), "w", newline="", encoding="utf-8") as fh:
            w = csv.writer(fh, lineterminator="\n")
            w.writerow(["gloss", "sentence"])
            for g in rows:
                w.writerow([g, by_gloss[g]])
        print(f"{name:5} {len(rows):4} pairs")
    print(f"total {len(by_gloss)} unique pairs, {len(VOCAB)} words, all {len(train_words)} words in train")


if __name__ == "__main__":
    main(sys.argv[1])
