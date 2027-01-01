package com.pawnai.reader.library

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import com.pawnai.reader.core.Fact
import com.pawnai.reader.core.Format
import com.pawnai.reader.core.Found
import java.io.File
import java.time.Instant

/** The books on the device itself: where they are, by name and size only, and what BOOX's own library says of them. */
object Shelves {
    /** The bench looks at invented files only. */
    var only: File? = null

    fun allowed(c: Context): Boolean =
        if (only != null) true
        else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager()
        else c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /** Up to Android 10 a dialog asks; later the user has to say yes in the device's settings. */
    val byDialog: Boolean get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.R

    fun settings(c: Context): Intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${c.packageName}"))

    /** Every EPUB and PDF, or null when the storage does not answer: then nothing is taken for deleted. */
    fun scan(c: Context): List<Found>? {
        only?.let { return ArrayList<Found>().also { out -> walk(it, 1, out) } }
        val main = Environment.getExternalStorageDirectory()
        // The app's own folder on each volume tells where the volume is.
        val cards = c.getExternalFilesDirs(null).filterNotNull().drop(1).map { File(it.path.substringBefore("/Android/data")) }
        if (main.listFiles() == null) return null
        val out = ArrayList<Found>()
        for (root in listOf(main) + cards) walk(root, 0, out)
        return out
    }

    private fun walk(dir: File, depth: Int, out: MutableList<Found>) {
        if (depth > MAX_DEPTH) return
        for (f in dir.listFiles().orEmpty()) {
            if (f.name.startsWith(".")) continue
            // The name says enough about most files, and asking about each costs time.
            if (Format.of(f.name) != null && f.isFile) { if (f.length() > 0) out += Found(f.path, f.length(), f.lastModified()) }
            else if ((depth > 0 || f.name != "Android") && f.isDirectory) walk(f, depth + 1, out)
        }
    }

    /** What BOOX knows of its books. Empty on another device, or when it does not tell. */
    fun facts(c: Context): List<Fact> = if (only != null) emptyList() else runCatching {
        c.contentResolver.query(BOOX, arrayOf("nativeAbsolutePath", "title", "authors", "coverUrl", "lastAccess", "progress"), null, null, null)?.use { q ->
            buildList {
                while (q.moveToNext()) {
                    val path = q.getString(0).orEmpty()
                    if (path.isEmpty()) continue
                    val at = q.getLong(4)
                    val (n, of) = q.getString(5).orEmpty().split('/').map { it.trim().toIntOrNull() ?: 0 }.let { it.getOrElse(0) { 0 } to it.getOrElse(1) { 0 } }
                    add(Fact(path, q.getString(1).orEmpty().trim(), q.getString(2).orEmpty().trim(), q.getString(3).orEmpty(), if (at > 0) Instant.ofEpochMilli(at).toString() else "", n.coerceIn(0, of.coerceAtLeast(0)), of.coerceAtLeast(0)))
                }
            }
        }
    }.getOrNull().orEmpty()

    private val BOOX: Uri = Uri.parse("content://com.onyx.content.database.ContentProvider/Metadata")
    private const val MAX_DEPTH = 14
}
