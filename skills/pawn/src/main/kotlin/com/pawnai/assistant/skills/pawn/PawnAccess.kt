package com.pawnai.assistant.skills.pawn

/**
 * Full access to the pawn agent's tools (sessions, notes, calendars…). pawn-server trusts the
 * client's `access` field, so the client must only send "full" after the user proved who they are.
 * The app implements this with a biometric / screen-lock prompt; tests use a fake.
 */
interface PawnAccess {
    /** True while full access is granted (it expires by itself after a stretch without use). */
    val unlocked: Boolean
    /** The user is using the assistant: push the idle expiry back. No-op while locked. */
    fun touch() {}
    /** Ask the user to authenticate on the phone. Returns at once; the result arrives asynchronously. */
    fun requestUnlock()
    /** Back to chat-only, now. */
    fun lock()
}
