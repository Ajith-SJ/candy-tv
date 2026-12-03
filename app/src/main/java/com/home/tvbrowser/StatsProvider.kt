package com.home.tvbrowser

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/**
 * Read-only view of the watch stats for the Candy home screen. Guarded by a signature permission,
 * so only apps signed with the same key can read it. One row, one column: the stats JSON.
 */
class StatsProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor {
        val prefs = context!!.getSharedPreferences("browser", android.content.Context.MODE_PRIVATE)
        return MatrixCursor(arrayOf("json")).apply { addRow(arrayOf(Stats(prefs).toJson(recentShown = 10))) }
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
}
