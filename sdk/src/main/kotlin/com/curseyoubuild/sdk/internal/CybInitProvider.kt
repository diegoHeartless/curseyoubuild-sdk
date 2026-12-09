package com.curseyoubuild.sdk.internal

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.util.Log

/**
 * Installs the SDK before `Application.onCreate`.
 *
 * Content providers are created by the framework right after the `Application` object, which gives
 * the earliest safe context and means the host app does not have to wire anything. The provider has
 * no exported surface: it stores nothing and answers every query with `null`.
 *
 * Deactivate it with `tools:node="remove"` in the host manifest if you prefer manual installation.
 */
class CybInitProvider : ContentProvider() {

    override fun onCreate(): Boolean {
        val app = context?.applicationContext ?: return false
        return runCatching { CybRuntime.install(app) != null }
            .onFailure { Log.w("CurseYouBuild", "auto-install failed", it) }
            .getOrDefault(false)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
