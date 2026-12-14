# The Typing Keyboard

Under the voice bar is a full QWERTY keyboard with swipe typing, hidden until
you ask for it. This page describes how it types; where it sits on the screen
is in [The Keyboard Bar](./ui.md#the-typing-keyboard).

**Contents**

1. [Showing and hiding it](#showing-and-hiding-it)
2. [Keys and pages](#keys-and-pages)
3. [Tapping](#tapping)
4. [Swiping](#swiping)
5. [Suggestions](#suggestions)
6. [Fields that are not for words](#fields-that-are-not-for-words)
7. [Typing and dictating together](#typing-and-dictating-together)
8. [Touch feedback](#touch-feedback)
9. [The word list and word pairs](#the-word-list-and-word-pairs)
10. [What is not there yet](#what-is-not-there-yet)
11. [Where this lives in the code](#where-this-lives-in-the-code)

---

## Showing and hiding it

- The keyboard **always opens collapsed**: the voice bar alone, as before.
- **Tap the keyboard button** (left end of the bar) to show the typing
  keyboard under the bar. The button turns cyan while it shows. Tap it again
  to hide it. The bar itself does not change either way.
- **Hold the keyboard button** for the system's keyboard picker.
- Whenever the keyboard is hidden (you leave the app, the screen locks, you
  switch keyboards) it is collapsed again, so the next time it opens it is the
  voice bar alone. Moving from one text field to another while it stays up
  leaves it as it is.

Going back to your previous keyboard, which a tap on the button used to do, is
the system's own switch-keyboard button in the navigation strip, or the
picker.

## Keys and pages

```
 q w e r t y u i o p        1 2 3 4 5 6 7 8 9 0        ~ ` | • √ π ÷ × ¶ ∆
  a s d f g h j k l         @ # $ _ & - + ( ) /        £ € ¥ ¢ ^ ° = { } <
 ⇧  z x c v b n m  ⌫       =\<  * " ' : ; ! ?  ⌫      ?123 \ % © ® [ ] >  ⌫
 ?123 , [ space ] . ↵       ABC , [ space ] . ↵        ABC , [ space ] . ↵
     letters                     symbols                   more symbols
```

Each page is four rows on a grid ten letter-keys wide. Every touch lands on a
key: the gaps between keys belong to the nearest key.

| Key | Tap | Hold |
|---|---|---|
| Letter | Types it | Starts a swipe if the finger moves |
| ⇧ Shift | Next letter capital. Tap twice quickly (within 0.4 s) for caps lock; tap again to turn it off | — |
| ⌫ Delete | Deletes a letter, or a whole swiped word | Repeats |
| Space | Finishes the word and types a space. Two quick taps after a word type ". " | — |
| ↵ Enter | Filled blue. Finishes the word, then a new line or the field's own action (Send, Search, Go) | — |
| ?123 / ABC / =\\< | Changes page | — |

The ⇧ key shows its state: an outline when off, filled cyan for the next
letter, filled with a bar under it for caps lock.

## Tapping

- **The word being typed is underlined** (composing text) until you finish it
  with space, punctuation, Enter or a suggestion. Backspace takes one letter
  off it.
- **Capitals at the start of a sentence** come on by themselves where the field
  asks for them (most message and note fields do); the field decides, through
  Android's `getCursorCapsMode`.
- **No autocorrect.** Space keeps the word exactly as you tapped it. To take a
  correction or completion, tap it in the suggestions strip.
- **A picked suggestion is followed by a space**, and a full stop, comma, `?`,
  `!`, `;` or `:` typed straight after it takes that space's place: picking
  "hello" then tapping `.` gives "hello. ". Tapping space straight after it
  adds nothing, since the space is already there, so "hello" then space
  then the next word never leaves two spaces.
- **Two quick taps on space type a full stop.** Within 1.1 s of each other
  (as Android's own keyboard allows), with nothing typed between them,
  straight after a word (typed, swiped or picked), a digit, or a closing
  bracket, quote or `%` after one, the second tap turns the space into
  ". " and the next letter is a capital where the field asks for one. A
  third quick tap is an ordinary space. After a picked suggestion it is the
  same two taps: the first adds nothing, the second makes the full stop. It
  works in apps that do not tell keyboards their text, as the keyboard
  remembers what it typed. It also works in fields that ask for no
  suggestions, as many chat apps do. Not in password, email or web address
  fields, where space is always a space.
- **Two thumbs:** a second finger going down finishes the first as a tap, so
  fast alternating thumbs do not lose letters.

## Swiping

Put a finger on the first letter of a word, slide through the others without
lifting, and lift on the last. The swipe draws a cyan trail.

**The trail is a comet, and it is for drawing only** (`core`'s `SwipeTrail`):

- It takes a point every 4 dp along the finger's path (evenly spaced, however
  fast the screen reports the finger), averages each with its two neighbours
  on either side, and runs a Catmull-Rom spline through them, four samples per
  step. Screen jitter disappears and corners become curves, rounded by only a
  few dp so the line still reaches every letter.
- **It fades behind the finger.** Each part of the line fades out over 280 ms
  after the finger passed it, so only the last stretch of the swipe shows.
  When the finger lifts, what is left fades out over 160 ms.
- **A gradient along it.** It goes from a thin, faded deep teal at the tail
  through cyan to a wide, pale-cyan head with a round dot under the finger
  (30% to 100% of 7 dp). It is drawn as short segments with flat ends, so
  they do not overlap and darken where they meet.
- **It keeps up with the finger.** The line always ends at the finger's
  latest reported point, every point the screen reported between frames is
  used, and the keyboard asks Android for touch moves as soon as they arrive
  rather than once a frame (`requestUnbufferedDispatch`).

The decoder reads the raw touch points, not the drawn line, so none of this
changes which word is typed.

- A finger counts as swiping once it has moved about half a key's width from
  where it went down, and only if it went down on a letter.
- **The best word is typed underlined**, with a space before it when it follows
  a word. The next best are in the suggestions strip; tapping one swaps it in.
- **The next swipe, or a tapped letter, adds the space** between words. A
  punctuation mark does not, so "hello" then `!` gives "hello!".
- **Delete removes the whole swiped word** in one press, as it came in one
  stroke.
- **Shift before a swipe** capitalises the word; caps lock writes it in
  capitals.
- Doubled letters ("ll" in "hello") need nothing special: the finger is on the
  same key.

**How words are found.** Every word has an ideal path, the line through the
centres of its letters' keys. The swipe and each candidate's path are
resampled to 48 evenly spaced points and lined up with a little give (each
point may match up to 4 points ahead or behind, dynamic time warping), so a
finger that lingers on one letter and hurries past the next still matches.
The closest path wins, weighed against:

- **Length.** A swipe much longer or shorter than the word's path counts
  against it (a finger cutting corners runs about 10% short, which is
  allowed for), so a long swipe that passes near "the" is not read as "the"
  when it meant "there".
- **Where it starts and ends.** The finger going down and lifting are the
  surest points of a swipe and count heavily.
- **How near it comes to each letter.** A letter the swipe misses costs
  points; it no longer rules the word out on its own.
- **How common the word is,** and **how likely it is after the word before
  the cursor** (see [word pairs](#the-word-list-and-word-pairs)): after
  "very" a swipe between "good" and "food" is "good", after "fast" it is
  "food". At the start of a sentence, after punctuation or a new line,
  there is no word before and commonness alone counts.

**A swipe drawn off its keys.** A finger often lands a little off every key,
drawing the right shape in the wrong place: "typing" drawn half a key low
passes over "going"'s keys more closely than its own. So every word is
scored twice, once with the swipe where it was drawn and once with the
swipe's shift off the word's keys taken out (the difference of their
centres), and the better reading counts. The shifted reading costs more
the larger the shift (`SwipeDecoder.SHIFT_SIGMA`, `SHIFT_COST`), so a swipe
that fits where it was drawn keeps that reading. When the shape fits
several words about as well, the word's commonness and the word before
decide, which is where context helps most.

This follows the published outline of gesture decoders: SHARK2's separate
shape and location comparisons (Kristensson and Zhai, UIST 2004, the line of
work Google's gesture typing descends from), added as logs of chances to a
language model's score as Gboard's decoder does ([Google Research,
2017](https://research.google/blog/the-machine-intelligence-behind-gboard/)).
Gboard's own spatial model is a neural network trained on its users' swipes,
and it can learn each user's touch offsets; neither is done here (the
keyboard keeps nothing that is typed).

A word is only considered if it starts near where the finger went down, ends
near where it lifted, and none of its letters lies more than 1.6 key widths
from the swipe (`SwipeDecoder.PRUNE_RADIUS`). Distances are in key widths, so
a swipe decodes the same on a phone's keyboard and on the narrower block of a
wide screen. Decoding takes about 6 milliseconds on average on a desktop JVM
(18 ms for the slowest 5%).

**Misspelled swipes.** A swipe only ever types a word from the list, but a
swipe drawn through a misspelling's letters comes out as the word that was
meant, not as whatever other word happens to fit its shape ("recieve" is
"receive", not "retrieve"; "thier" is "their", not "tier"). Besides its own
spelling, a word is also matched by the shapes of:

- **Its common misspellings,** from a bundled list of about 41,000
  (`misspellings_en.txt`, see [below](#common-misspellings)), at a small
  cost (`SwipeDecoder.LISTED_PENALTY`).
- **Its one-slip misspellings,** worked out as it is decoded
  (`SpellingVariants`): two neighbouring letters the wrong way round, one
  letter left out, or one vowel for another. The first and last letters are
  never changed, as the swipe's ends are its surest points. Only words at
  least four letters long and fairly common (Zipf 3.5 or more, about the
  12,000 most common) get them, at a larger cost
  (`SwipeDecoder.VARIANT_PENALTY`), since rarer words' variants mostly
  match other words' shapes.

A misspelling that is itself a word is never used ("form" is never read as
"from"), and a swipe that fits a real word as well as a misspelling of
another types the real word. The costs were tuned so that correctly drawn
swipes lose nothing: simulated swipes of the 1,500 most common words and of
500 less common ones (ranked 3,000 to 15,000) decode as well as before.

The weights were tuned on simulated swipes (`SwipeDecoderTest`), and checked
on messages that were not used to tune them:

| Simulated finger | Before 0.6.0 | Now |
|---|---|---|
| Straight lines through each letter, missing its centre by up to a third of a key (1,500 most common words) | 97% first | 97% first, all in the strip |
| Corners rounded off by most of a key, missing each centre by nearly half a key (1,500 most common words) | 86% first | 92% first, 98% in the strip |
| The same quick finger, everyday messages swiped word by word | 93.3% first | 97.2% first |
| The quick finger with the whole swipe up to half a key off its keys (500 of the 1,500 most common words) | 61% first (0.24.0) | 80% first |
| Everyday messages swiped by the quick finger up to 0.4 key off, with the word before | 84% first, 92% in the strip (0.24.0) | 92% first, 99% in the strip |
| The same, up to 0.6 key off | 65% first, 75% in the strip (0.24.0) | 84% first, 96% in the strip |

Common misspellings (79 of them, such as "definately", "thier", "becuase",
"arguement"), each swiped five times by the quick finger, came out as the
right word first in 63% and somewhere in the strip in 74% before 0.15.0;
now 82% first and 97% in the strip (74% and 88% with the generated
variants alone, without the list; 76% and 90% before 0.25.0, which traded a
little here for swipes drawn off their keys). They were used to tune the costs.

**A real finger is not this simulation**, and the decoder has not yet been
measured on a phone; the numbers are a regression guard, not a promise.

## Suggestions

The strip above the keys has three places. The middle one is the word that is
in the field now; the other two are alternatives.

| While | Middle | Left and right | Tapping one |
|---|---|---|---|
| Typing a word | What you typed | The two likeliest longer words starting with it, given the word before | Types it and a space |
| After a swipe | The word that was typed | The next two readings of the swipe | Swaps it into the field (still underlined) |
| After a word and a space (a typed space, or a picked suggestion) | The likeliest next word | The next two | Types it and a space, and offers the words after it |
| Otherwise | empty | empty | — |

Next-word predictions are not typed until tapped. Typing, swiping, Delete,
changing page or moving the cursor puts them away; a full stop or comma typed
straight after a picked one takes its space's place, as after any picked
suggestion.

Suggestions come only from the bundled word list and word pairs. Nothing you
type is added to them, remembered or learned from.

## Fields that are not for words

| Field | Typing keyboard |
|---|---|
| Passwords (all kinds) | Letters type as they are: no underline, no swipe, no suggestions, no automatic capitals |
| Email addresses, web addresses (a browser's address bar), fields that ask for no suggestions | Tapped letters type as they are: no underline, no suggestions, no automatic capitals. Swiping still types words, with the swipe's other readings in the strip (before 0.15.2 a swipe here typed only its first letter) |
| Numbers, phone numbers, dates and times | Opens on the symbols page, which has the digits |

## Typing and dictating together

- Starting a dictation finishes the word being typed as it is, and the
  dictation follows it.
- While a dictation is recording or being sent, and while a recording is held
  for Retry, the keys are dimmed and do nothing: the dictation's live text is
  in the field as underlined text, and typing would overwrite it. Finish,
  Retry or discard the dictation, and the keys come back.
- The bar's own backspace button (right end) works like the ⌫ key, and still
  becomes **Discard** while a dictation is held.
- The bar has no Enter button (it had one from 0.2.0 to 0.12.0); use the
  typing keyboard's Enter key.

## Touch feedback

Every key, suggestion and bar button gives one click when touched: a key
when the finger goes down, so a swipe clicks once at its start. By default it
is Android's heavy click (`VibrationEffect.EFFECT_HEAVY_CLICK`), the
platform's stronger version of the click that its key-tap feedback plays,
sent to the vibrator directly (`Haptics`). Android gives an app no way to turn
its standard key tap up, which is why the keyboard plays its own.

The **Key click** setting chooses **Firm** (the heavy click, the default) or
**Standard** (`EFFECT_CLICK`, Android's ordinary click, close to the system's
key tap). It takes effect on the next touch.

It is played as touch feedback, so the phone's own settings still rule it: on
Android 13 and newer the system applies its touch-vibration switch and
intensity; before that the keyboard checks the **Touch feedback** switch
itself. It needs the `VIBRATE` permission, granted at install.

How strong a heavy click feels is the phone maker's tuning, so "stronger"
cannot be given as a number. It has not been felt on a phone yet.

## The word list and word pairs

`app/src/main/assets/words_en.txt`: the 50,000 most common English words, one
`word<TAB>frequency` per line, read into memory (a few MB) on a background
thread when the keyboard service starts. Until it has been read, letters still
type, without swipe or suggestions.

It is built by `scripts/build-wordlist.py` from two sources:

- **[wordfreq](https://github.com/rspeer/wordfreq) 3.1.1** by Robyn Speer, for
  the words and how common each is. Its data is licensed
  [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/), and so is
  `words_en.txt`, which is derived from it. It in turn draws on Wikipedia,
  subtitles, news, books (Google Books Ngrams), the web and Twitter word
  counts; see wordfreq's README for the full credits.
- **[SCOWL](http://wordlist.aspell.net/)** by Kevin Atkinson (through the
  `wordlist-english` npm package, 1.2.1), to keep only real words: a word is
  kept if SCOWL lists it, if it is a contraction of words it lists ("don't",
  "I'm"), or if it is very common anyway (names like "london", "okay"). SCOWL's
  licence permits this use provided its copyright notice goes with it.

Both credits, the CC BY-SA 4.0 terms of `words_en.txt` and SCOWL's notice are
in `app/src/main/assets/words_en.LICENSE.txt`, which is packaged in the APK
next to the list. The rest of the repository stays under its MIT licence.

Words are stored in lower case except "I" and its contractions, days, months
and a few others. Proper names come out in lower case; Shift before the swipe
capitalises them. The list contains whatever common English contains,
including swear words; nothing is filtered out.

Rebuild it with the commands at the top of the script. The core tests read
the committed list, so a change to it is tested like a change to the code.

**Word pairs.** `app/src/main/assets/bigrams_en.txt` says which words tend to
follow which: about 143,000 pairs, one `first<TAB>second<TAB>cost` per line,
where cost is -10 × log10 of the chance of the second word after the first.
It is read next to the word list (a few MB in memory) and gives the
context for swipes, completions and next-word predictions. A pair the list
has gets its own chance; any other word after a word with pairs gets its
general commonness, scaled down by how much the listed pairs already account
for (Katz back-off), so after "the" an unlisted word is unlikely while after
a rare word nothing changes.

It is built by `scripts/build-bigrams.py` from the English pair and word
counts that ship with [SymSpell](https://github.com/wolfgarbe/SymSpell) by
Wolf Garbe and its Python port symspellpy 6.10.2 (MIT licence), which SymSpell
says it made from the Google Books Ngram data (CC BY 3.0). A pair is kept only
when both words are in `words_en.txt` and the second word is at least three
times likelier after the first than on its own; pairs rarer than one in ten
thousand are dropped. The counts come from books, so the pairs lean literary
("my god" before "my good"); the strip still offers the other readings. The
credits and SymSpell's licence are in
`app/src/main/assets/bigrams_en.LICENSE.txt`, packaged next to it.

## Common misspellings

`app/src/main/assets/misspellings_en.txt`: about 41,000 misspellings and the
word each is meant to be, one `misspelling<TAB>word` per line, read next to
the word list when the keyboard service starts. It is used only by the swipe
decoder (see [misspelled swipes](#swiping)); typing a misspelling letter by
letter still types it as tapped.

It is built by `scripts/build-misspellings.py` from the dictionary of
[codespell](https://github.com/codespell-project/codespell) 2.4.1, which is
derived from Wikipedia's lists of common misspellings and is licensed
[CC BY-SA 3.0](https://creativecommons.org/licenses/by-sa/3.0/); so is
`misspellings_en.txt`. A line is kept when it has exactly one correction,
the correction is in `words_en.txt` and not rare (Zipf 3 or more), and the
misspelling is all letters, at least three, and not itself a word in
`words_en.txt`. codespell's list is meant for typos in code and prose, so it
also has many keyboard slips ("qith"), which a swipe rarely makes but which
cost nothing. The credit and terms are in
`app/src/main/assets/misspellings_en.LICENSE.txt`, packaged next to it.

## What is not there yet

- Languages other than English, and layouts other than QWERTY.
- Autocorrect on space, and learning new words or your own phrases (the
  keyboard keeps nothing you type).
- Long-press for accented letters, a key preview pop-up, emoji.
- Emptying the field with a swipe on Delete, or moving the cursor with the
  space bar.
- One-handed mode on a phone's narrow screen (only wide screens have a
  left-handed and right-handed placement).

## Where this lives in the code

| | |
|---|---|
| `core/.../KeyboardLayout.kt` | The pages, where each key is, hit-testing |
| `core/.../SwipeDecoder.kt` | Swipe to words |
| `core/.../Misspellings.kt`, `SpellingVariants.kt` | The bundled misspellings, and one-slip misspellings, that a swipe may also be drawn through |
| `core/.../SwipeTrail.kt` | The drawn swipe trail: smoothing, fade, place along the line |
| `core/.../WordList.kt` | Reading the word list, completions |
| `core/.../WordPairs.kt` | Reading the word pairs, the chance of a word after another, next words |
| `core/.../Typist.kt` | What each tap, swipe and suggestion does to the field; shift; pages |
| `core/.../KeyboardPlacement.kt` | Width and side of the keyboard; see [The Keyboard Bar](./ui.md#the-typing-keyboard) |
| `app/.../KeyboardView.kt` | Drawing the keys and the smoothed trail, touches, screen-reader support |
| `app/.../Haptics.kt` | The click on every key and button |
| `app/.../KeyboardBar.kt` | Showing and hiding, placing, the suggestions strip |
| `app/.../VoxKeyboardService.kt` | The toggle, the field (`FieldEditor`), field types, loading the lists |
| `core/src/test/.../KeyboardLayoutTest.kt`, `SwipeDecoderTest.kt`, `MisspellingsTest.kt`, `WordPairsTest.kt`, `SwipeTrailTest.kt`, `TypistTest.kt` | The tests |
| `scripts/build-wordlist.py`, `scripts/build-bigrams.py`, `scripts/build-misspellings.py` | Build the word list, the word pairs and the misspellings |
