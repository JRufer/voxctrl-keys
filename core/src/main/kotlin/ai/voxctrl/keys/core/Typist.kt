package ai.voxctrl.keys.core

import ai.voxctrl.keys.core.KeyboardLayout.Page

/**
 * What the typing keyboard does with each tap, swipe and suggestion: the
 * word being composed, shift, the page of keys and the suggestions strip.
 * It talks to the text field only through [Editor], so every rule here is
 * tested on the JVM against a fake field (see TypistTest).
 *
 * The word being typed is shown as composing (underlined) text until it is
 * finished, so a suggestion can replace it. The word before the cursor is
 * read as context ([WordPairs]) for swipes, completions and next-word
 * predictions. Nothing typed is kept, learned or sent anywhere.
 */
class Typist(words: WordList?, private val editor: Editor, pairs: WordPairs? = null) {
    /** The text field, as the typing keyboard needs it. */
    interface Editor {
        /** Up to [n] characters before the cursor; empty or null at the start of the field or when unknown. */
        fun textBeforeCursor(n: Int): CharSequence?

        /** Shows [text] as the composing (underlined) text, replacing any. */
        fun setComposing(text: String)

        /** Types [text] at the cursor, replacing the composing text if there is any. */
        fun commit(text: String)

        /** Leaves the composing text in place as ordinary text. */
        fun finishComposing()

        /** Deletes the character before the cursor, or the selection: a Delete key press. */
        fun deleteBefore()

        /** The Enter key: a new line, or the field's action (Send, Search, Go). */
        fun enter()

        /** True when the field asks for a capital at the cursor (start of a sentence). */
        fun capsAtCursor(): Boolean

        /** Runs [edits] as one change to the field, so it reports one cursor move, not several. */
        fun batch(edits: () -> Unit) = edits()
    }

    enum class Shift { OFF, ONCE, LOCKED }

    /** What the suggestions are: nothing, the typed word's completions, the swipe's readings, or likely next words. */
    private enum class Source { NONE, TYPED, SWIPED, PREDICTED }

    private var words: WordList? = words
    private var pairs: WordPairs? = pairs
    private var decoder: SwipeDecoder? = words?.let { SwipeDecoder(it, pairs) }

    /**
     * The word list, word pairs and common misspellings, once they have been
     * read: until then letters type but there is no swipe or suggestions.
     * Without pairs there is no context: words are ranked by how common they
     * are alone. Without misspellings a swipe through a listed misspelling's
     * letters is matched only by one-slip variants ([SpellingVariants]).
     */
    fun useWords(list: WordList, pairs: WordPairs? = null, misspellings: Misspellings? = null) {
        words = list
        this.pairs = pairs
        decoder = SwipeDecoder(list, pairs, misspellings = misspellings)
        onChange()
    }

    var page: Page = Page.LETTERS
        private set
    var shift: Shift = Shift.OFF
        private set

    /** Alternatives for the word being composed: [0] is the one shown in the field. */
    var suggestions: List<String> = emptyList()
        private set

    /** Called after anything the keyboard draws has changed. */
    var onChange: () -> Unit = {}

    /**
     * False in password, email, web address and no-suggestion fields: tapped
     * letters are typed as they are, with no suggestions, predictions or
     * automatic capitals.
     */
    var wordMode: Boolean = true
        private set

    /** Whether a swipe types a word: in every text field but a password's, word mode or not. */
    var swipeMode: Boolean = true
        private set

    /**
     * Whether two quick taps on space type ". ": in every text field but a
     * password, email or web address, no-suggestion fields included, as on
     * Android's own keyboard.
     */
    var fullStopMode: Boolean = true
        private set
    private var autoCaps: Boolean = true

    private var composing = ""
    private var source = Source.NONE

    /** The word before the one being composed, read when it was begun: its context. */
    private var previous: WordList.Entry? = null

    /** A space was typed after a picked suggestion; punctuation takes its place. */
    private var autoSpace = false
    private var lastShiftTap = Long.MIN_VALUE / 2

    /** When the space bar was last tapped, for a double tap's full stop. */
    private var lastSpaceTap = Long.MIN_VALUE / 2

    /** The last space typed followed a letter or digit: a quick second tap makes it ". ". */
    private var spaceAfterWord = false

    val canSwipe get() = swipeMode && decoder != null && page == Page.LETTERS

    /**
     * A new field: forget everything and take the field's preferences.
     * [swipe] is whether swiping types words there; a field may have it
     * without [wordMode] (a web address bar), never the other way round.
     * [fullStops] is whether a double tap on space types ". " there; a
     * no-suggestion field has it without [wordMode].
     */
    fun startField(
        wordMode: Boolean,
        autoCaps: Boolean,
        page: Page = Page.LETTERS,
        swipe: Boolean = wordMode,
        fullStops: Boolean = wordMode,
    ) {
        this.wordMode = wordMode
        this.swipeMode = swipe || wordMode
        this.fullStopMode = fullStops || wordMode
        this.autoCaps = autoCaps
        this.page = page
        composing = ""
        source = Source.NONE
        autoSpace = false
        notASpace()
        suggestions = emptyList()
        previous = null
        shift = Shift.OFF
        refreshCaps()
        onChange()
    }

    fun changePage(target: Page) {
        page = target
        if (source == Source.PREDICTED) clearComposing()
        if (target == Page.LETTERS) refreshCaps()
        onChange()
    }

    fun tapShift(nowMs: Long) {
        shift = when (shift) {
            Shift.OFF -> Shift.ONCE
            Shift.ONCE -> if (nowMs - lastShiftTap < DOUBLE_TAP_MS) Shift.LOCKED else Shift.OFF
            Shift.LOCKED -> Shift.OFF
        }
        lastShiftTap = nowMs
        onChange()
    }

    fun tapCharacter(text: String) {
        notASpace()
        editor.batch {
            val letter = text.length == 1 && text[0].isLetter()
            if (letter && wordMode && page == Page.LETTERS) {
                if (source == Source.SWIPED) {
                    editor.commit(composing)
                    editor.commit(" ")
                    clearComposing()
                }
                if (source != Source.TYPED) {
                    clearComposing()
                    previous = previousEntry()
                }
                composing += applyShift(text)
                source = Source.TYPED
                autoSpace = false
                editor.setComposing(composing)
                updateTypedSuggestions()
                if (shift == Shift.ONCE) shift = Shift.OFF
                onChange()
                return@batch
            }
            if (letter && source == Source.SWIPED) {
                // As in word mode: a letter after a swiped word starts a new word.
                editor.commit(composing)
                editor.commit(" ")
                clearComposing()
            }
            commitComposing()
            val typed = if (letter) applyShift(text) else text
            if (autoSpace && text in CLOSING_PUNCTUATION) {
                // "word " + "." becomes "word. "
                editor.deleteBefore()
                editor.commit("$typed ")
            } else {
                editor.commit(typed)
            }
            autoSpace = false
            if (letter && shift == Shift.ONCE) shift = Shift.OFF
            if (text in SENTENCE_END) refreshCaps()
            onChange()
        }
    }

    /**
     * The space bar. After a picked suggestion its space is already in the
     * field, so the tap adds nothing. A second tap within [SPACE_PERIOD_MS]
     * of the first, with nothing else typed between, straight after a word
     * (or a closing bracket or quote after one), turns that space into ". ".
     */
    fun tapSpace(nowMs: Long) {
        editor.batch {
            // The word this space follows, as the keyboard typed it: some apps do not report their text.
            val word = composing
            commitComposing()
            val quick = nowMs - lastSpaceTap < SPACE_PERIOD_MS
            lastSpaceTap = nowMs
            when {
                autoSpace -> spaceAfterWord = true
                fullStopMode && quick && spaceAfterWord && spaceBeforeCursor() -> {
                    editor.deleteBefore()
                    editor.commit(". ")
                    // A third quick tap is an ordinary space, not another full stop.
                    lastSpaceTap = Long.MIN_VALUE / 2
                    spaceAfterWord = false
                }
                else -> {
                    val before = word.lastOrNull() ?: editor.textBeforeCursor(1)?.lastOrNull()
                    spaceAfterWord = before != null && (before.isLetterOrDigit() || before in ENDS_A_WORD)
                    editor.commit(" ")
                }
            }
            autoSpace = false
            refreshCaps()
            predictNext()
            onChange()
        }
    }

    /** The space the last tap typed is still before the cursor, or the field does not say. */
    private fun spaceBeforeCursor(): Boolean {
        val before = editor.textBeforeCursor(1)
        return before.isNullOrEmpty() || before.last() == ' '
    }

    /** Anything but a space typed: the next space is not a double tap. */
    private fun notASpace() {
        lastSpaceTap = Long.MIN_VALUE / 2
        spaceAfterWord = false
    }

    fun tapEnter() {
        notASpace()
        editor.batch {
            commitComposing()
            autoSpace = false
            editor.enter()
            refreshCaps()
            onChange()
        }
    }

    fun tapDelete() {
        notASpace()
        editor.batch {
            when (source) {
                Source.SWIPED -> {
                    // A swiped word goes in one press, as it came in one stroke.
                    editor.setComposing("")
                    editor.finishComposing()
                    clearComposing()
                }
                Source.TYPED -> {
                    composing = composing.dropLast(1)
                    if (composing.isEmpty()) {
                        editor.setComposing("")
                        editor.finishComposing()
                        clearComposing()
                    } else {
                        editor.setComposing(composing)
                        updateTypedSuggestions()
                    }
                }
                Source.NONE, Source.PREDICTED -> {
                    clearComposing()
                    editor.deleteBefore()
                }
            }
            autoSpace = false
            if (source == Source.NONE) refreshCaps()
            onChange()
        }
    }

    /**
     * A swipe across the letter keys. The best word is shown as composing
     * text and the next best are offered as suggestions. Returns false when
     * no word fits, and nothing is typed.
     */
    fun swipe(path: List<SwipeDecoder.Point>, keys: KeyboardLayout.Keys): Boolean {
        val decoder = decoder ?: return false
        if (!canSwipe) return false
        notASpace()
        // Any word being composed is in the field already, so it is the word before.
        val found = decoder.decode(path, keys, limit = SUGGESTIONS, previous = previousEntry())
        if (found.isEmpty()) return false
        editor.batch {
            commitComposing()
            if (TextJoiner.needsSpace(editor.textBeforeCursor(1), found.first().entry.word)) editor.commit(" ")
            suggestions = found.map { applyShift(it.entry.word) }
            composing = suggestions.first()
            source = Source.SWIPED
            autoSpace = false
            editor.setComposing(composing)
            if (shift == Shift.ONCE) shift = Shift.OFF
            onChange()
        }
        return true
    }

    /** A tap on the suggestions strip. */
    fun pickSuggestion(index: Int) {
        notASpace()
        editor.batch {
            val word = suggestions.getOrNull(index) ?: return@batch
            when (source) {
                Source.SWIPED -> {
                    // Swap the swiped word for another reading; a later swipe or tap adds the space.
                    composing = word
                    editor.setComposing(word)
                }
                Source.TYPED -> {
                    editor.commit("$word ")
                    clearComposing()
                    autoSpace = true
                    refreshCaps()
                    predictNext()
                }
                Source.PREDICTED -> {
                    // A predicted next word: type it as if it had been typed and picked.
                    val typed = applyShift(word)
                    if (TextJoiner.needsSpace(editor.textBeforeCursor(1), typed)) editor.commit(" ")
                    editor.commit("$typed ")
                    clearComposing()
                    autoSpace = true
                    if (shift == Shift.ONCE) shift = Shift.OFF
                    refreshCaps()
                    predictNext()
                }
                Source.NONE -> return@batch
            }
            onChange()
        }
    }

    /** Leaves any composing word in the field as it is: before a dictation, or when the field changes. */
    fun finishComposing() {
        if (composing.isEmpty() && source == Source.NONE) return
        editor.finishComposing()
        clearComposing()
        autoSpace = false
        onChange()
    }

    /** The user moved the cursor away: the composing word is no longer ours to change. */
    fun forgetComposing() {
        if (composing.isEmpty() && source == Source.NONE && !autoSpace) return
        clearComposing()
        autoSpace = false
        onChange()
    }

    val isComposing get() = source == Source.TYPED || source == Source.SWIPED

    private fun commitComposing() {
        when (source) {
            Source.NONE -> return
            Source.PREDICTED -> clearComposing()
            else -> {
                editor.finishComposing()
                clearComposing()
            }
        }
    }

    private fun clearComposing() {
        composing = ""
        source = Source.NONE
        suggestions = emptyList()
        previous = null
    }

    /** The word just before the cursor, if it is one the pairs know: the context for the next word. */
    private fun previousEntry(): WordList.Entry? {
        val pairs = pairs ?: return null
        val word = WordPairs.previousWord(editor.textBeforeCursor(CONTEXT_CHARS)) ?: return null
        return pairs.entry(word)
    }

    /** After a finished word and its space: the likeliest next words, in the suggestions strip. */
    private fun predictNext() {
        val pairs = pairs ?: return
        if (!wordMode || page != Page.LETTERS) return
        val previous = previousEntry() ?: return
        val next = pairs.following(previous, SUGGESTIONS)
        if (next.isEmpty()) return
        suggestions = next.map { it.word }
        source = Source.PREDICTED
    }

    private fun updateTypedSuggestions() {
        val list = words ?: return
        val capital = composing.firstOrNull()?.isUpperCase() == true
        val key = composing.lowercase().filter { it in 'a'..'z' }
        // The most common longer words, and the ones that often follow the word before; likeliest here first.
        val candidates = LinkedHashSet(list.completions(composing, COMPLETION_POOL))
        val previous = previous
        val pairs = pairs
        if (previous != null && pairs != null) {
            pairs.following(previous, FOLLOWING_POOL).filterTo(candidates) {
                it.letters.length > key.length && it.letters.startsWith(key)
            }
        }
        val ranked = candidates.sortedByDescending { pairs?.chance(previous, it) ?: WordPairs.commonness(it) }
        val completions = ranked.take(SUGGESTIONS).map { entry ->
            if (capital) entry.word.replaceFirstChar { it.uppercaseChar() } else entry.word
        }
        suggestions = (listOf(composing) + completions).distinct().take(SUGGESTIONS)
    }

    private fun applyShift(text: String) = when (shift) {
        Shift.OFF -> text
        Shift.ONCE -> text.replaceFirstChar { it.uppercaseChar() }
        Shift.LOCKED -> text.uppercase()
    }

    private fun refreshCaps() {
        if (shift == Shift.LOCKED) return
        shift = if (wordMode && autoCaps && page == Page.LETTERS && editor.capsAtCursor()) Shift.ONCE else Shift.OFF
    }

    companion object {
        const val SUGGESTIONS = 3

        /** How much of the text before the cursor is read for the word before. */
        private const val CONTEXT_CHARS = 48

        /** How many common completions, and how many likely next words, are weighed for the strip. */
        private const val COMPLETION_POOL = 20
        private const val FOLLOWING_POOL = 400
        const val DOUBLE_TAP_MS = 400L

        /** Two taps on space within this make a full stop: Android's own keyboard allows 1.1 s. */
        const val SPACE_PERIOD_MS = 1_100L
        private const val CLOSING_PUNCTUATION = ".,!?;:"
        private const val SENTENCE_END = ".!?"

        /** Besides letters and digits, what a double-tap full stop may follow: "(see this)" then space space. */
        private const val ENDS_A_WORD = ")]}\"'%\u2019\u201D\u00BB"
    }
}
