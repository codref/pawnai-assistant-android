package com.pawnai.reader.vault

import com.pawnai.reader.core.Db
import java.io.File
import net.zetetic.database.sqlcipher.SQLiteDatabase

/** The store's database on SQLCipher, opened with the raw key: the passphrase was already stretched. */
class CipherDb(file: File, key: ByteArray) : Db {
    private val db: SQLiteDatabase

    init {
        System.loadLibrary("sqlcipher")
        val raw = "x'" + key.joinToString("") { "%02x".format(it) } + "'"
        db = SQLiteDatabase.openOrCreateDatabase(file, raw.toByteArray(), null, null, null)
        db.enableWriteAheadLogging()
    }

    override fun exec(sql: String, vararg args: Any?) = db.execSQL(sql, args)

    override fun <T> query(sql: String, vararg args: Any?, row: (Db.Row) -> T): List<T> = db.rawQuery(sql, *args).use { c ->
        val r = object : Db.Row {
            override fun text(i: Int) = c.getString(i).orEmpty()
            override fun long(i: Int) = c.getLong(i)
        }
        buildList { while (c.moveToNext()) add(row(r)) }
    }

    override fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        try {
            return block().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    override fun close() = db.close()
}
