package com.cocuk.takip

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class DatabaseHelper(context: Context) : SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    companion object {
        private const val DATABASE_NAME = "CocukTakip.db"
        private const val DATABASE_VERSION = 1

        const val TABLE_CHILDREN = "children"
        const val COL_CHILD_ID = "id"
        const val COL_NAME = "name"
        const val COL_SURNAME = "surname"
        const val COL_BIRTHDATE = "birthdate"

        const val TABLE_LOGS = "logs"
        const val COL_LOG_ID = "id"
        const val COL_LOG_CHILD_ID = "child_id"
        const val COL_TEMP = "temperature"
        const val COL_PULSE = "pulse"
        const val COL_TIMESTAMP = "timestamp"
    }

    override fun onCreate(db: SQLiteDatabase) {
        val createChildrenTable = ("CREATE TABLE $TABLE_CHILDREN (" +
                "$COL_CHILD_ID INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "$COL_NAME TEXT, $COL_SURNAME TEXT, $COL_BIRTHDATE TEXT)")
        db.execSQL(createChildrenTable)

        val createLogsTable = ("CREATE TABLE $TABLE_LOGS (" +
                "$COL_LOG_ID INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "$COL_LOG_CHILD_ID INTEGER, " +
                "$COL_TEMP REAL, $COL_PULSE INTEGER, $COL_TIMESTAMP INTEGER)")
        db.execSQL(createLogsTable)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_CHILDREN")
        db.execSQL("DROP TABLE IF EXISTS $TABLE_LOGS")
        onCreate(db)
    }

    fun addChild(name: String, surname: String, birthdate: String): Long {
        val db = this.writableDatabase
        val values = ContentValues().apply {
            put(COL_NAME, name)
            put(COL_SURNAME, surname)
            put(COL_BIRTHDATE, birthdate)
        }
        return db.insert(TABLE_CHILDREN, null, values)
    }

    fun updateChild(id: Long, name: String, surname: String, birthdate: String): Int {
        val db = this.writableDatabase
        val values = ContentValues().apply {
            put(COL_NAME, name)
            put(COL_SURNAME, surname)
            put(COL_BIRTHDATE, birthdate)
        }
        return db.update(TABLE_CHILDREN, values, "$COL_CHILD_ID = ?", arrayOf(id.toString()))
    }

    fun deleteChild(id: Long) {
        val db = this.writableDatabase
        db.delete(TABLE_LOGS, "$COL_LOG_CHILD_ID = ?", arrayOf(id.toString()))
        db.delete(TABLE_CHILDREN, "$COL_CHILD_ID = ?", arrayOf(id.toString()))
    }

    fun getAllChildren(): List<Child> {
        val list = mutableListOf<Child>()
        val db = this.readableDatabase
        val cursor = db.rawQuery("SELECT * FROM $TABLE_CHILDREN ORDER BY $COL_CHILD_ID DESC", null)
        if (cursor.moveToFirst()) {
            do {
                val id = cursor.getLong(cursor.getColumnIndexOrThrow(COL_CHILD_ID))
                val name = cursor.getString(cursor.getColumnIndexOrThrow(COL_NAME))
                val surname = cursor.getString(cursor.getColumnIndexOrThrow(COL_SURNAME))
                val birthdate = cursor.getString(cursor.getColumnIndexOrThrow(COL_BIRTHDATE))
                list.add(Child(id, name, surname, birthdate))
            } while (cursor.moveToNext())
        }
        cursor.close()
        return list
    }

    fun addLog(childId: Long, temp: Float, pulse: Int) {
        val db = this.writableDatabase
        val now = System.currentTimeMillis()

        val values = ContentValues().apply {
            put(COL_LOG_CHILD_ID, childId)
            put(COL_TEMP, temp)
            put(COL_PULSE, pulse)
            put(COL_TIMESTAMP, now)
        }
        db.insert(TABLE_LOGS, null, values)

        val twentyFourHoursAgo = now - (24L * 60L * 60L * 1000L)
        db.delete(TABLE_LOGS, "$COL_TIMESTAMP < ?", arrayOf(twentyFourHoursAgo.toString()))
    }
}

data class Child(val id: Long, val name: String, val surname: String, val birthdate: String)
