package ai.voxctrl.keys.core

/**
 * What a hosted agent is told with each turn: the `input` and the
 * `instructions` of `POST /v1/runs`. With the agent behind a VoxCtrl server
 * the server composes these; with a hosted agent the phone does, in the same
 * words, so a turn reads the same to the agent whichever device it came from.
 *
 * Every text here is copied from `crates/voxctrl-agent/src/lib.rs` in the
 * VoxCtrl repository (`DEFAULT_INSTRUCTIONS`, `TYPE_INSTRUCTIONS`,
 * `REWRITE_INSTRUCTIONS`, `FieldAccess::instructions`, `FieldContext::describe`,
 * `Deliver::compose`, `turn_instructions`) and `schedule.rs` beside it
 * (`SCHEDULED_INSTRUCTIONS`). Change both together
 * (docs/sync-with-voxctrl.md). The sentence naming the agent is not copied:
 * it comes from the shared `voxctrl-commands` crate ([VoxCommands.identity]).
 */
object HostedPrompt {
    const val DEFAULT_INSTRUCTIONS = "Your reply will be spoken aloud by VoxCtrl, on the device the " +
        "user spoke into, in the voice they chose. Answer in one to three short sentences of plain speech. No " +
        "lists, tables, code or markdown unless asked. If you ran something, say what happened, not how. Never " +
        "use a text-to-speech tool or play audio yourself: to say something, put it in your reply."

    const val TYPE_INSTRUCTIONS = "This reply will not be spoken. VoxCtrl types it into the text field the " +
        "user is writing in, at the cursor, exactly as you write it. Reply with only the text to type: no greeting, no " +
        "explanation, no quotation marks around it, and no markdown unless asked. When the request refers to an earlier " +
        "answer, base the text on that answer. When the field's text is shown, write only what goes at the cursor so it " +
        "reads on naturally, without repeating what is there."

    const val REWRITE_INSTRUCTIONS = "Your reply will be read aloud for the user to approve, then VoxCtrl " +
        "puts it into their text field in place of the text marked TEXT TO CHANGE. Reply with only the new text that " +
        "replaces it: no greeting, no explanation, no quotation marks around it, and no markdown unless the text " +
        "already used it. Keep everything the request does not ask you to change."

    /** Added for a run nobody is there for: `SCHEDULED_INSTRUCTIONS` in `schedule.rs`. */
    const val SCHEDULED_INSTRUCTIONS = "VoxCtrl started this turn by itself because the skill's scheduled time has " +
        "come. Follow the skill now. Nobody is there to answer a question or approve anything, so ask nothing and leave " +
        "out what needs an approval. The user reads your reply later, or has it read aloud."

    /** The instructions of a skill that runs by itself. */
    fun scheduled(): String = "$DEFAULT_INSTRUCTIONS\n\n$SCHEDULED_INSTRUCTIONS"

    /** What the agent is told about the field on a spoken turn, or null when this device cannot type. */
    fun fieldAccess(access: Set<String>): String? {
        if ("type" !in access) return null
        val type = FieldMarker.TYPE
        val text = StringBuilder(
            "VoxCtrl can also put text into the text field the user is writing in on this device (a message, " +
                "note, email or document). When they ask you to write, draft, type, compose or put something there, " +
                "never say you cannot: start your reply with $type and follow it with only the text to put " +
                "in, with no greeting, explanation or quotation marks; VoxCtrl types it for them at the cursor and " +
                "does not speak it. When the field's text is shown below the request and they ask you to finish, " +
                "continue or add to it, write only what goes at the cursor so it reads on naturally. Use " +
                "$type only when they want text in their field; otherwise answer as usual.",
        )
        if ("rewrite" in access) {
            text.append(
                " When they ask you to change, rewrite, shorten, fix or reword text that is already in their " +
                    "field, you have not been given it yet: reply with exactly ${FieldMarker.REWRITE} to work on everything " +
                    "in the field, or ${FieldMarker.REWRITE_LAST} for only the text you put there last, and nothing else. " +
                    "VoxCtrl then sends you that text with the same request.",
            )
        }
        return text.toString()
    }

    /** How the field's text is shown to the agent, below the request; null for an empty field. */
    fun describe(context: FieldContext): String? =
        listOfNotNull(describeText(context), describeSelection(context)).joinToString("\n\n").ifEmpty { null }

    private fun describeSelection(context: FieldContext): String? =
        context.selection?.takeIf { it.isNotBlank() }?.let {
            "TEXT THE USER HAS SELECTED (\"this\" in the request usually means it; to change it, reply with exactly " +
                "${FieldMarker.REWRITE}, which here means only this text):\n<<<\n$it\n>>>"
        }

    private fun describeText(context: FieldContext): String? {
        if (context.text.isBlank()) return null
        val text = context.text
        val count = text.codePointCount(0, text.length)
        val shown = if (context.cursor >= count) {
            "$text[CURSOR]"
        } else {
            val at = text.offsetByCodePoints(0, context.cursor.coerceAtLeast(0))
            text.substring(0, at) + "[CURSOR]" + text.substring(at)
        }
        return "TEXT ALREADY IN THE FIELD, for context ([CURSOR] is where new text goes; use it only when the " +
            "request is about this text, and never repeat it):\n<<<\n$shown\n>>>"
    }

    /**
     * The run's `input` and `instructions` for [request]. A spoken turn from
     * a device that can type is told so ([fieldAccess]); a type or rewrite
     * turn gets its own instructions instead.
     */
    fun compose(
        request: String,
        delivery: TurnDelivery,
        access: Set<String>,
        context: FieldContext?,
    ): Pair<String, String> {
        var input = request
        val extra: String? = when (delivery) {
            TurnDelivery.Speak -> fieldAccess(access)
            TurnDelivery.Type -> TYPE_INSTRUCTIONS
            is TurnDelivery.Rewrite -> {
                input = "$request\n\nTEXT TO CHANGE:\n<<<\n${delivery.target}\n>>>"
                if (delivery.field.trim() != delivery.target.trim() && delivery.field.isNotBlank()) {
                    input += "\n\nIt is part of everything in the text field, shown here for context only:\n<<<\n${delivery.field}\n>>>"
                }
                REWRITE_INSTRUCTIONS
            }
        }
        if (delivery !is TurnDelivery.Rewrite) {
            context?.let(::describe)?.let { input += "\n\n$it" }
        }
        val instructions = if (extra == null) DEFAULT_INSTRUCTIONS else "$DEFAULT_INSTRUCTIONS\n\n$extra"
        return input to instructions
    }

    /**
     * [instructions] led by the sentence that tells the agent its name, as
     * the desktop's `turn_instructions` does on every turn, so asking "what's
     * your name?" gets the name the user chose ([name]; Vox when blank).
     */
    fun named(name: String, instructions: String): String = "${VoxCommands.identity(name)}\n\n$instructions"
}
