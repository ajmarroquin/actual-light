package com.ajmarroquin.actuallight

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.ajmarroquin.actuallight.core.SqlDb
import java.io.File

/** The budget database on the phone, through Android's own SQLite. */
class AndroidDb(file: File) : SqlDb {
    private val db: SQLiteDatabase =
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)

    override fun query(sql: String, vararg args: Any): List<Map<String, Any?>> {
        val strArgs = args.map { it.toString() }.toTypedArray()
        return db.rawQuery(sql, strArgs).use { c ->
            val out = ArrayList<Map<String, Any?>>(c.count)
            while (c.moveToNext()) {
                val row = HashMap<String, Any?>(c.columnCount * 2)
                for (i in 0 until c.columnCount) {
                    row[c.getColumnName(i)] =
                        when (c.getType(i)) {
                            Cursor.FIELD_TYPE_NULL -> null
                            Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                            Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                            Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
                            else -> c.getString(i)
                        }
                }
                out += row
            }
            out
        }
    }

    override fun exec(sql: String, vararg args: Any?) {
        db.execSQL(sql, args.map { if (it is Boolean) (if (it) 1L else 0L) else it }.toTypedArray())
    }

    override fun <T> transaction(block: () -> T): T {
        if (db.inTransaction()) return block()
        db.beginTransaction()
        try {
            val r = block()
            db.setTransactionSuccessful()
            return r
        } finally {
            db.endTransaction()
        }
    }

    override fun close() = db.close()
}
