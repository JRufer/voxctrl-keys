#!/usr/bin/env python3
"""
Builds app/src/main/assets/misspellings_en.txt, the common misspellings the
swipe decoder also knows the shapes of. Run it again only to change the
list; the output is committed.

    curl -LO https://raw.githubusercontent.com/codespell-project/codespell/v2.4.1/codespell_lib/data/dictionary.txt
    python3 scripts/build-misspellings.py dictionary.txt app/src/main/assets/words_en.txt \\
        > app/src/main/assets/misspellings_en.txt

The misspellings come from codespell's dictionary (CC BY-SA 3.0, itself
derived from Wikipedia's lists of common misspellings). A line is kept when
it has exactly one correction, the correction is a word in words_en.txt
that is not rare (Zipf 3 or more), and the misspelling is all letters, at
least three of them, and not itself a word in words_en.txt (so "form" is
never read as "from"). See docs/typing.md. The output is CC BY-SA 3.0;
app/src/main/assets/misspellings_en.LICENSE.txt must ship with it.

Each line is `misspelling<TAB>word`, the word written as words_en.txt writes
it ("Monday", "don't"), sorted by misspelling.
"""
import re
import sys

MIN_ZIPF = 30  # words_en.txt keeps Zipf times ten
dictionary, word_list = sys.argv[1], sys.argv[2]

words = {}
for line in open(word_list, encoding="utf-8"):
    word, zipf = line.rstrip("\n").split("\t")
    letters = re.sub("[^a-z]", "", word.lower())
    words.setdefault(letters, (word, int(zipf)))

LETTERS = re.compile(r"^[a-z]{3,}$")
out = {}
for line in open(dictionary, encoding="utf-8"):
    typo, arrow, fixes = line.rstrip("\n").partition("->")
    if not arrow or not LETTERS.match(typo) or typo in words:
        continue
    fixes = [f.strip() for f in fixes.split(",") if f.strip()]
    if len(fixes) != 1 or " " in fixes[0]:
        continue
    letters = re.sub("[^a-z]", "", fixes[0].lower())
    if letters == typo or letters not in words:
        continue
    word, zipf = words[letters]
    if zipf >= MIN_ZIPF:
        out[typo] = word
for typo in sorted(out):
    print(f"{typo}\t{out[typo]}")
