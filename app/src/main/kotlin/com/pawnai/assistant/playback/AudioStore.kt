package com.pawnai.assistant.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.pawnai.assistant.sdk.PawnHttp
import java.io.File

/**
 * Library audio kept on the phone, by item id: what was downloaded on purpose (kept until removed)
 * and what was played lately (up to a limit). Playing looks there first, then asks the server.
 */
@OptIn(UnstableApi::class)
class AudioStore(context: Context, links: MediaLinks, limitMb: Int) {
    val database = StandaloneDatabaseProvider(context)
    val downloads = SimpleCache(File(context.filesDir, "library"), NoOpCacheEvictor(), database)
    private val recent = SimpleCache(File(context.cacheDir, "library"), LeastRecentlyUsedCacheEvictor(limitMb.coerceAtLeast(64) * MB), database)

    private val http = DefaultHttpDataSource.Factory().setUserAgent(PawnHttp.USER_AGENT).setAllowCrossProtocolRedirects(true)
    /** The server, signed. */
    val server: DataSource.Factory = LinkDataSource.Factory(http, links)
    private val viaRecent = CacheDataSource.Factory().setCache(recent).setUpstreamDataSourceFactory(server)
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    private val viaDownloads = CacheDataSource.Factory().setCache(downloads).setCacheWriteDataSinkFactory(null)
        .setUpstreamDataSourceFactory(viaRecent)
    private val plain = DefaultDataSource.Factory(context, http)

    /** For the player: any address. */
    val source = DataSource.Factory { SourceByScheme(viaDownloads.createDataSource(), plain.createDataSource()) }

    val recentBytes: Long get() = recent.cacheSpace
    val downloadedBytes: Long get() = downloads.cacheSpace
    fun clearRecent() = recent.keys.toList().forEach(recent::removeResource)

    private companion object {
        const val MB = 1024L * 1024L
    }
}
