package com.nulldnx.pdf

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class PdfDbHelper(context: Context) : SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    companion object {
        private const val DATABASE_NAME = "pdf_zen.db"
        private const val DATABASE_VERSION = 1

        const val TABLE_RECENTS = "recent_docs"
        const val COL_ID = "id"
        const val COL_URI = "uri_string"
        const val COL_FILE_NAME = "file_name"
        const val COL_FILE_SIZE = "file_size"
        const val COL_TOTAL_PAGES = "total_pages"
        const val COL_LAST_PAGE = "last_page_read"
        const val COL_LAST_OPENED = "last_opened_timestamp"
    }

    override fun onCreate(db: SQLiteDatabase) {
        val createQuery = """
            CREATE TABLE $TABLE_RECENTS (
                $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_URI TEXT UNIQUE,
                $COL_FILE_NAME TEXT,
                $COL_FILE_SIZE INTEGER,
                $COL_TOTAL_PAGES INTEGER,
                $COL_LAST_PAGE INTEGER,
                $COL_LAST_OPENED INTEGER
            )
        """.trimIndent()
        db.execSQL(createQuery)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_RECENTS")
        onCreate(db)
    }

    fun upsertRecentDoc(
        uriString: String,
        fileName: String,
        fileSize: Long,
        totalPages: Int,
        lastPageRead: Int
    ): Long {
        val db = writableDatabase
        val cv = ContentValues().apply {
            put(COL_URI, uriString)
            put(COL_FILE_NAME, fileName)
            put(COL_FILE_SIZE, fileSize)
            put(COL_TOTAL_PAGES, totalPages)
            put(COL_LAST_PAGE, lastPageRead)
            put(COL_LAST_OPENED, System.currentTimeMillis())
        }

        return db.insertWithOnConflict(
            TABLE_RECENTS,
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun updateLastPageRead(uriString: String, lastPageRead: Int) {
        val db = writableDatabase
        val cv = ContentValues().apply {
            put(COL_LAST_PAGE, lastPageRead)
            put(COL_LAST_OPENED, System.currentTimeMillis())
        }
        db.update(TABLE_RECENTS, cv, "$COL_URI = ?", arrayOf(uriString))
    }

    fun getAllRecentDocs(): List<RecentDoc> {
        val list = mutableListOf<RecentDoc>()
        val db = readableDatabase
        val cursor = db.rawQuery(
            "SELECT * FROM $TABLE_RECENTS ORDER BY $COL_LAST_OPENED DESC",
            null
        )
        cursor.use {
            while (it.moveToNext()) {
                list.add(
                    RecentDoc(
                        id = it.getLong(it.getColumnIndexOrThrow(COL_ID)),
                        uriString = it.getString(it.getColumnIndexOrThrow(COL_URI)),
                        fileName = it.getString(it.getColumnIndexOrThrow(COL_FILE_NAME)),
                        fileSize = it.getLong(it.getColumnIndexOrThrow(COL_FILE_SIZE)),
                        totalPages = it.getInt(it.getColumnIndexOrThrow(COL_TOTAL_PAGES)),
                        lastPageRead = it.getInt(it.getColumnIndexOrThrow(COL_LAST_PAGE)),
                        lastOpenedTimestamp = it.getLong(it.getColumnIndexOrThrow(COL_LAST_OPENED))
                    )
                )
            }
        }
        return list
    }

    fun deleteRecentDoc(id: Long) {
        val db = writableDatabase
        db.delete(TABLE_RECENTS, "$COL_ID = ?", arrayOf(id.toString()))
    }

    fun clearAllRecentDocs() {
        val db = writableDatabase
        db.delete(TABLE_RECENTS, null, null)
    }
}
