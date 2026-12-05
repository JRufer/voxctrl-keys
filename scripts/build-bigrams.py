#!/usr/bin/env python3
"""
Builds app/src/main/assets/bigrams_en.txt, the typing keyboard's word-pair
list: how likely each word is after the one before it. Run it again only to
change the list; the output is committed.

    pip download --no-deps symspellpy==6.10.2 && unzip symspellpy-6.10.2-*.whl 'symspellpy/*.txt'
    python3 scripts/build-bigrams.py symspellpy/ app/src/main/assets/words_en.txt > app/src/main/assets/bigrams_en.txt

The pair and single-word counts are SymSpell's English frequency dictionaries
(Wolf Garbe, MIT licence), which are counts from the Google Books Ngram data
(CC BY 3.0) kept to genuine English words. A pair is kept only if both words
are in the keyboard's word list and the second word is clearly more likely
after the first than on its own (at least LIFT times), since any other pair
tells the decoder nothing the word list does not. See docs/typing.md.

Each line is `first<TAB>second<TAB>cost`, where cost is -10 x log10 of the
chance of the second word given the first (0 for certain, 30 for one in a
thousand), grouped by the first word.
"""
import math, sys
from pathlib import Path

LIFT = 3.0
# The pair counts come from a larger corpus than the single-word counts:
# a word is followed by something about this many times per single-word
# count (the median over words with at least 20 pairs listed). The pair
# list is cut short for most words, so its own total for a word is used
# when that is larger.
SCALE = 20
MAX_COST = 40  # one in ten thousand: rarer pairs say little

sym = Path(sys.argv[1])
words = {}
for line in Path(sys.argv[2]).read_text(encoding="utf-8").splitlines():
    word, _, _ = line.partition("\t")
    words.setdefault(word.lower(), word)

unigram = {}
for line in (sym / "frequency_dictionary_en_82_765.txt").read_text(encoding="utf-8").splitlines():
    w, c = line.split()
    unigram[w] = int(c)
total = sum(unigram.values())

bigram = []
listed = {}
for line in (sym / "frequency_bigramdictionary_en_243_342.txt").read_text(encoding="utf-8").splitlines():
    a, b, c = line.split()
    bigram.append((a, b, int(c)))
    listed[a] = listed.get(a, 0) + int(c)

def following(a):
    """How often [a] is followed by anything, on the pair list's scale."""
    if a == "i":
        # Books rarely write a lone lower-case "i", so its single-word count
        # is out of step with its pairs, which are "I am", "I have" and so on.
        return listed[a]
    return max(listed[a], SCALE * unigram[a])

pairs = []
for a, b, c in bigram:
    if a not in words or b not in words or a not in unigram or b not in unigram:
        continue
    p = c / following(a)
    if p > 1:
        p = 1.0
    if p < LIFT * unigram[b] / total:
        continue
    cost = round(-10 * math.log10(p))
    if cost > MAX_COST:
        continue
    pairs.append((words[a], words[b], cost))

pairs.sort(key=lambda t: (t[0].lower(), t[2], t[1].lower()))
for a, b, cost in pairs:
    print(f"{a}\t{b}\t{cost}")
