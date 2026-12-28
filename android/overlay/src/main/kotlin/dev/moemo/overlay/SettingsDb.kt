package dev.moemo.overlay

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * SQLite-backed key-value store for all app settings, stored directly inside
 * the app's internal directory (`<filesDir>/moemo_settings.db`) so both the
 * main Activity and the floating overlay NshView share one persistent database.
 */
internal class SettingsDb private constructor(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    File(context.applicationContext.filesDir, DB_FILE_NAME).absolutePath,
    null,
    DB_VERSION,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_SETTINGS (
                $COL_KEY TEXT PRIMARY KEY NOT NULL,
                $COL_VALUE TEXT NOT NULL,
                $COL_UPDATED_AT INTEGER NOT NULL
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    @Synchronized
    fun getAllJson(): String {
        val obj = JSONObject()
        try {
            readableDatabase.query(
                TABLE_SETTINGS,
                arrayOf(COL_KEY, COL_VALUE),
                null,
                null,
                null,
                null,
                null,
            ).use { cursor ->
                val keyIdx = cursor.getColumnIndexOrThrow(COL_KEY)
                val valIdx = cursor.getColumnIndexOrThrow(COL_VALUE)
                while (cursor.moveToNext()) {
                    obj.put(cursor.getString(keyIdx), cursor.getString(valIdx))
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "getAllJson failed: ${t.message}")
        }
        return obj.toString()
    }

    @Synchronized
    fun getString(key: String): String? {
        return try {
            readableDatabase.query(
                TABLE_SETTINGS,
                arrayOf(COL_VALUE),
                "$COL_KEY = ?",
                arrayOf(key),
                null,
                null,
                null,
            ).use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (t: Throwable) {
            Log.w(TAG, "getString($key) failed: ${t.message}")
            null
        }
    }

    @Synchronized
    fun put(key: String, value: String): Boolean {
        if (key.isEmpty()) return false
        return try {
            val values = ContentValues().apply {
                put(COL_KEY, key)
                put(COL_VALUE, value)
                put(COL_UPDATED_AT, System.currentTimeMillis())
            }
            writableDatabase.insertWithOnConflict(
                TABLE_SETTINGS,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            true
        } catch (t: Throwable) {
            Log.w(TAG, "put($key) failed: ${t.message}")
            false
        }
    }

    companion object {
        private const val TAG = "MoemoSettingsDb"
        private const val DB_FILE_NAME = "moemo_settings.db"
        private const val DB_VERSION = 1
        private const val TABLE_SETTINGS = "app_settings"
        private const val COL_KEY = "key"
        private const val COL_VALUE = "value"
        private const val COL_UPDATED_AT = "updated_at"

        @Volatile
        private var instance: SettingsDb? = null

        fun get(context: Context): SettingsDb {
            return instance ?: synchronized(this) {
                instance ?: SettingsDb(context).also { instance = it }
            }
        }
    }
}
