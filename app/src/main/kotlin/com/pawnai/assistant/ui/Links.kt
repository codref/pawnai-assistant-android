package com.pawnai.assistant.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.pawnai.assistant.pawn
import java.net.URI
import java.net.URLEncoder

/**
 * Where a link in an answer goes, or null when it is not a web address. Onion sites open in the
 * portal's Tor browser on [server]: this phone has no Tor, and asking its DNS for one gives it away.
 */
fun linkTarget(url: String, server: String): String? {
    val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
    if (uri.scheme?.lowercase() !in setOf("http", "https")) return null
    val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
    if (!host.endsWith(".onion")) return url.trim()
    if (server.isBlank()) return null
    return server.trimEnd('/') + "/portal/#/browser?profile=tor&url=" + URLEncoder.encode(url.trim(), "UTF-8")
}

/** Opens a link from an answer in the phone's browser (works from the overlay too). */
fun openLink(context: Context, url: String) {
    val target = linkTarget(url, context.pawn.server.url) ?: return
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
