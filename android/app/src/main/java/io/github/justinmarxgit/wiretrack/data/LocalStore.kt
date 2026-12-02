package io.github.justinmarxgit.wiretrack.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * The phone's copy of everything the person can see (tickets, sites, items, time, to-dos), kept by [Sync]. Each row is
 * the server's JSON for it, as the matching GET would answer, so offline reads give screens exactly what they expect.
 * Android's own SQLite: no extra library.
 */
class LocalStore(context: Context) : SQLiteOpenHelper(context, "local.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE rows (type TEXT NOT NULL, id TEXT NOT NULL, json TEXT NOT NULL, PRIMARY KEY (type, id))")
        db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {}

    fun put(type: String, rows: List<Pair<String, String>>) {
        if (rows.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            rows.forEach { (id, json) ->
                db.insertWithOnConflict("rows", null, ContentValues().apply {
                    put("type", type); put("id", id); put("json", json)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun delete(type: String, ids: Collection<String>) {
        if (ids.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            ids.forEach { db.delete("rows", "type = ? AND id = ?", arrayOf(type, it)) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun get(type: String, id: String): String? =
        readableDatabase.rawQuery("SELECT json FROM rows WHERE type = ? AND id = ?", arrayOf(type, id)).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    fun all(type: String): List<String> =
        readableDatabase.rawQuery("SELECT json FROM rows WHERE type = ?", arrayOf(type)).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }

    fun ids(type: String): Set<String> =
        readableDatabase.rawQuery("SELECT id FROM rows WHERE type = ?", arrayOf(type)).use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(0)) }
        }

    fun count(type: String): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM rows WHERE type = ?", arrayOf(type)).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }

    fun meta(key: String): String? =
        readableDatabase.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    fun setMeta(key: String, value: String) {
        writableDatabase.insertWithOnConflict("meta", null, ContentValues().apply { put("key", key); put("value", value) },
            SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Signed out: nothing of theirs stays on the phone. */
    fun clear() {
        writableDatabase.delete("rows", null, null)
        writableDatabase.delete("meta", null, null)
    }
}
