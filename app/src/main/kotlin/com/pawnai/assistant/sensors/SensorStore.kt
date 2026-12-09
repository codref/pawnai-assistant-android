package com.pawnai.assistant.sensors

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * The sensor log on the phone: `samples` (one row per fix or heartbeat) and `marks` (parking, named
 * places). Plain SQLite, no Room, like the bridge [com.pawnai.assistant.bridge.Outbox].
 */
class SensorStore(context: Context) : SQLiteOpenHelper(context.applicationContext, "sensors.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE samples (
                id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL,
                lat REAL, lon REAL, acc REAL, speed REAL, alt REAL, motion TEXT NOT NULL,
                steps INTEGER, pressure REAL, temp REAL, battery_temp REAL)""",
        )
        db.execSQL("CREATE INDEX samples_ts ON samples(ts)")
        db.execSQL(
            """CREATE TABLE marks (
                id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, kind TEXT NOT NULL, label TEXT,
                lat REAL NOT NULL, lon REAL NOT NULL, acc REAL, address TEXT, auto INTEGER NOT NULL DEFAULT 0)""",
        )
        db.execSQL("CREATE INDEX marks_kind_ts ON marks(kind, ts)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun add(s: Sample): Long = writableDatabase.insert("samples", null, ContentValues().apply {
        put("ts", s.ts)
        s.lat?.let { put("lat", it) }; s.lon?.let { put("lon", it) }
        s.accuracyM?.let { put("acc", it) }; s.speedMps?.let { put("speed", it) }; s.altitudeM?.let { put("alt", it) }
        put("motion", s.motion.wire)
        s.steps?.let { put("steps", it) }; s.pressureHpa?.let { put("pressure", it) }
        s.tempC?.let { put("temp", it) }; s.batteryTempC?.let { put("battery_temp", it) }
    })

    /** Samples in [from, to), oldest first. */
    fun samples(from: Long, to: Long = Long.MAX_VALUE): List<Sample> =
        readableDatabase.rawQuery("SELECT * FROM samples WHERE ts >= ? AND ts < ? ORDER BY ts", arrayOf(from.toString(), to.toString())).use { c ->
            buildList { while (c.moveToNext()) add(c.sample()) }
        }

    /** The newest sample before [ts], or null. */
    fun lastBefore(ts: Long): Sample? =
        readableDatabase.rawQuery("SELECT * FROM samples WHERE ts < ? ORDER BY ts DESC LIMIT 1", arrayOf(ts.toString())).use { c ->
            if (c.moveToFirst()) c.sample() else null
        }

    fun lastFix(): Sample? =
        readableDatabase.rawQuery("SELECT * FROM samples WHERE lat IS NOT NULL ORDER BY ts DESC LIMIT 1", null).use { c ->
            if (c.moveToFirst()) c.sample() else null
        }

    fun count(since: Long = 0): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM samples WHERE ts >= ?", arrayOf(since.toString())).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    fun addMark(m: Mark): Mark {
        val id = writableDatabase.insert("marks", null, ContentValues().apply {
            put("ts", m.ts); put("kind", m.kind.wire); m.label?.let { put("label", it) }
            put("lat", m.lat); put("lon", m.lon); m.accuracyM?.let { put("acc", it) }
            m.address?.let { put("address", it) }; put("auto", if (m.auto) 1 else 0)
        })
        return m.copy(id = id)
    }

    fun setAddress(id: Long, address: String) {
        writableDatabase.update("marks", ContentValues().apply { put("address", address) }, "id = ?", arrayOf(id.toString()))
    }

    /** Newest first. */
    fun marks(kind: MarkKind? = null, limit: Int = 100): List<Mark> {
        val (where, args) = if (kind == null) "" to emptyArray() else "WHERE kind = ?" to arrayOf(kind.wire)
        return readableDatabase.rawQuery("SELECT * FROM marks $where ORDER BY ts DESC LIMIT $limit", args).use { c ->
            buildList { while (c.moveToNext()) add(c.mark()) }
        }
    }

    fun deleteMark(id: Long) { writableDatabase.delete("marks", "id = ?", arrayOf(id.toString())) }

    /** Drops samples older than [days] (marks are kept until the user deletes them). */
    fun purge(days: Int, now: Long = System.currentTimeMillis()) {
        writableDatabase.delete("samples", "ts < ?", arrayOf((now - days * 86_400_000L).toString()))
    }

    fun clearSamples() { writableDatabase.delete("samples", null, null) }

    private fun Cursor.d(col: String): Double? = getColumnIndexOrThrow(col).let { if (isNull(it)) null else getDouble(it) }
    private fun Cursor.f(col: String): Float? = getColumnIndexOrThrow(col).let { if (isNull(it)) null else getFloat(it) }
    private fun Cursor.l(col: String): Long? = getColumnIndexOrThrow(col).let { if (isNull(it)) null else getLong(it) }
    private fun Cursor.s(col: String): String? = getColumnIndexOrThrow(col).let { if (isNull(it)) null else getString(it) }

    private fun Cursor.sample() = Sample(
        ts = l("ts")!!, lat = d("lat"), lon = d("lon"), accuracyM = f("acc"), speedMps = f("speed"), altitudeM = d("alt"),
        motion = Motion.of(s("motion")), steps = l("steps"), pressureHpa = f("pressure"), tempC = f("temp"), batteryTempC = f("battery_temp"),
    )

    private fun Cursor.mark() = Mark(
        id = l("id")!!, ts = l("ts")!!, kind = MarkKind.of(s("kind")), label = s("label"), lat = d("lat")!!, lon = d("lon")!!,
        accuracyM = f("acc"), address = s("address"), auto = l("auto") == 1L,
    )
}
