package com.pawnai.assistant.commands

/**
 * A `/command` typed on the Pawn deck's prompt or picked from its palette: a quick action without
 * writing or speaking a sentence. [intent] commands run that skill intent directly (no routing);
 * the others are handled by the deck itself.
 */
data class SlashCommand(
    val name: String,
    val summary: String,
    val group: Group,
    /** Argument hint shown in the palette (`<question>`), null = takes none. */
    val args: String? = null,
    val aliases: List<String> = emptyList(),
    /** Skill intent run with the command, e.g. `pawn.new`. */
    val intent: String? = null,
    /** The slot the argument fills, for [intent] commands that take one. */
    val slot: String? = null,
    /** False = shown greyed out (the server can't do it yet). */
    val available: Boolean = true,
) {
    enum class Group { SESSION, PAWN, DECK, VOICE }
}

/** What was typed: `/name args…`. */
data class SlashInput(val name: String, val args: String)

object Slash {
    val ALL: List<SlashCommand> = listOf(
        SlashCommand("new", "start a fresh conversation", SlashCommand.Group.SESSION, aliases = listOf("reset"), intent = "pawn.new"),
        SlashCommand("resume", "continue the thread another device holds", SlashCommand.Group.SESSION, aliases = listOf("claim"), intent = "pawn.resume"),
        SlashCommand("end", "release the conversation", SlashCommand.Group.SESSION, intent = "pawn.end"),
        SlashCommand("session", "session panel: model, access, thread", SlashCommand.Group.SESSION),
        SlashCommand("sessions", "list past conversations", SlashCommand.Group.SESSION, available = false),
        SlashCommand("fork", "branch a new conversation from here", SlashCommand.Group.SESSION, available = false),
        SlashCommand("delete", "delete this conversation", SlashCommand.Group.SESSION, available = false),
        SlashCommand("unlock", "full access (fingerprint)", SlashCommand.Group.PAWN, intent = "pawn.unlock"),
        SlashCommand("lock", "back to chat-only access", SlashCommand.Group.PAWN, intent = "pawn.lock"),
        SlashCommand("ask", "send straight to Pawn, skip local skills", SlashCommand.Group.PAWN, args = "<question>", intent = "pawn.ask", slot = "question"),
        SlashCommand("note", "quick drop to the server, no reply", SlashCommand.Group.PAWN, args = "<text>", aliases = listOf("drop"), intent = "note.drop", slot = "text"),
        SlashCommand("model", "pick the server model", SlashCommand.Group.PAWN, args = "[name]"),
        SlashCommand("read", "read the last on-screen detail aloud", SlashCommand.Group.VOICE, intent = "pawn.read"),
        SlashCommand("repeat", "say the last reply again", SlashCommand.Group.VOICE),
        SlashCommand("speak", "spoken replies on the deck", SlashCommand.Group.VOICE, args = "[on|off]"),
        SlashCommand("lang", "language: auto, it, en", SlashCommand.Group.VOICE, args = "[auto|it|en]"),
        SlashCommand("pick", "select blocks of the last reply", SlashCommand.Group.DECK),
        SlashCommand("copy", "copy the last reply", SlashCommand.Group.DECK),
        SlashCommand("pins", "show or clear pinned blocks", SlashCommand.Group.DECK, args = "[clear]"),
        SlashCommand("clear", "clear the deck's log (this phone only)", SlashCommand.Group.DECK),
        SlashCommand("help", "list commands", SlashCommand.Group.DECK, aliases = listOf("?")),
    )

    /** `/name rest` → [SlashInput]; null when the text is not a command (`//` escapes a leading slash). */
    fun parse(text: String): SlashInput? {
        val t = text.trimStart()
        if (!t.startsWith("/") || t.startsWith("//")) return null
        val body = t.drop(1)
        val name = body.takeWhile { !it.isWhitespace() }.lowercase()
        return SlashInput(name, body.drop(name.length).trim())
    }

    fun resolve(name: String, commands: List<SlashCommand> = ALL): SlashCommand? =
        commands.firstOrNull { it.name == name || name in it.aliases }

    /**
     * Commands matching a partial [query]: exact and prefix matches on the name first, then aliases, then
     * names containing the letters in order (`nw` → new). Unavailable ones sink to the end.
     */
    fun filter(query: String, commands: List<SlashCommand> = ALL): List<SlashCommand> {
        val q = query.lowercase().trim()
        if (q.isEmpty()) return commands
        fun rank(c: SlashCommand): Int? = when {
            c.name == q -> 0
            c.name.startsWith(q) -> 1
            c.aliases.any { it.startsWith(q) } -> 2
            subsequence(q, c.name) -> 3
            else -> null
        }
        return commands.mapNotNull { c -> rank(c)?.let { c to it } }
            .sortedWith(compareBy({ !it.first.available }, { it.second }))
            .map { it.first }
    }

    private fun subsequence(q: String, s: String): Boolean {
        var i = 0
        for (ch in s) if (i < q.length && ch == q[i]) i++
        return i == q.length
    }
}
