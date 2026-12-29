package ai.voxctrl.keys.core

/**
 * The agent's words on their way into the text field: "type that", "type a
 * shorter version", and a rewrite the user said yes to. See [FieldCommand].
 */
object FieldText {
    private val WRAPPERS = listOf('"' to '"', '“' to '”', '\'' to '\'', '`' to '`')

    /**
     * The agent's text as it goes into a field: no surrounding blank lines,
     * and no quotation marks it wrapped the whole thing in. The same rule as
     * `typeable` in the VoxCtrl desktop app.
     */
    fun typeable(text: String): String {
        val trimmed = text.trim()
        for ((open, close) in WRAPPERS) {
            if (trimmed.length >= 2 && trimmed.first() == open && trimmed.last() == close) {
                val inner = trimmed.substring(1, trimmed.length - 1)
                if (open !in inner && close !in inner) return inner.trim()
            }
        }
        return trimmed
    }

    /**
     * Where [target] sits in [field], as start (inclusive) and end
     * (exclusive); the whole field when [target] is null. The last match
     * wins: what the agent typed most recently is nearest the end. Null when
     * the target is no longer there (the user edited it).
     */
    fun rangeOf(field: String, target: String?): Pair<Int, Int>? {
        if (target == null) return 0 to field.length
        if (target.isEmpty()) return null
        val at = field.lastIndexOf(target)
        return if (at < 0) null else at to at + target.length
    }

    /**
     * [edited], with the spaces and line ends [selected] had around it: they
     * were selected too, and an agent leaves them off. The same rule as
     * `in_place_of` in the VoxCtrl desktop app.
     */
    fun inPlaceOf(selected: String, edited: String): String =
        selected.takeWhile { it.isWhitespace() } + typeable(edited) + selected.takeLastWhile { it.isWhitespace() }

    /**
     * Where the once selected [selected], which began at [start], is in
     * [field] now: there still, or moved but the only one of its kind. Null
     * when it changed, or which one was meant can't be told.
     */
    fun rangeOfSelected(field: String, selected: String, start: Int?): Pair<Int, Int>? {
        if (selected.isEmpty()) return null
        val at = when {
            start != null && field.startsWith(selected, start) -> start
            else -> field.indexOf(selected).takeIf { it >= 0 && field.indexOf(selected, it + 1) < 0 } ?: return null
        }
        return at to at + selected.length
    }

    /** What a rewrite works on: [lastTyped] when it is still in [field] and the whole field was not asked for. */
    fun rewriteTarget(field: String, lastTyped: String?, whole: Boolean): String? =
        if (whole || lastTyped.isNullOrBlank() || !field.contains(lastTyped)) null else lastTyped
}
