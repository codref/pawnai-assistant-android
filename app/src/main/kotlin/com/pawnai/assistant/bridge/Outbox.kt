package com.pawnai.assistant.bridge

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.pawnai.assistant.phonebridge.EventKind
import com.pawnai.assistant.phonebridge.PhoneEvent

/**
 * Local queue of events waiting to be uploaded (plain SQLite, no Room). Unique on dedup_key so a
 * collector re-reading the same row queues it once. Turning a category off drops its queued rows.
 */
class Outbox(context: Context) : SQLiteOpenHelper(context.applicationContext, "bridge_outbox.db", null, 1) {
    data class Row(val id: Long, val event: PhoneEvent)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE events (id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, dedup_key TEXT NOT NULL UNIQUE, json TEXT NOT NULL)")
        db.execSQL("CREATE INDEX events_kind ON events(kind)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    /** Returns true when the event was new. */
    fun add(event: PhoneEvent): Boolean = writableDatabase.insertWithOnConflict(
        "events", null,
        ContentValues().apply { put("kind", event.kind.wire); put("dedup_key", event.dedupKey); put("json", event.toJson().toString()) },
        SQLiteDatabase.CONFLICT_IGNORE,
    ) != -1L

    fun peek(limit: Int): List<Row> {
        val rows = mutableListOf<Row>()
        val bad = mutableListOf<Long>()
        readableDatabase.rawQuery("SELECT id, json FROM events ORDER BY id LIMIT ?", arrayOf(limit.toString())).use { c ->
            while (c.moveToNext()) {
                val e = PhoneEvent.parse(c.getString(1))
                if (e != null) rows += Row(c.getLong(0), e) else bad += c.getLong(0)
            }
        }
        deleteIds(bad)
        return rows
    }

    fun deleteIds(ids: List<Long>) {
        if (ids.isEmpty()) return
        writableDatabase.delete("events", "id IN (${ids.joinToString(",")})", null)
    }

    fun dropKind(kind: EventKind) { writableDatabase.delete("events", "kind = ?", arrayOf(kind.wire)) }
    fun clear() { writableDatabase.delete("events", null, null) }
    fun count(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM events", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
}
