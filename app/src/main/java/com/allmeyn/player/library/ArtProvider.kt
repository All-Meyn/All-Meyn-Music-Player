package com.allmeyn.player.library

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * Album covers for other apps that show the library (Android Auto, a car's screen, Wear): they
 * can't read the app's files, so covers are served read-only at content://<package>.art/<name>.
 * Only the cover cache's own files (SHA-1 names, see [ArtCache]) are served; nothing else.
 */
class ArtProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read only")
        val name = uri.lastPathSegment ?: throw FileNotFoundException()
        if (!NAME.matches(name) || uri.pathSegments.size != 1) throw FileNotFoundException()
        val file = File(File(context!!.filesDir, "art"), name)
        if (!file.isFile) throw FileNotFoundException()
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri) = "image/jpeg"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        private val NAME = Regex("[0-9a-f]{40}\\.jpg")

        /** The content URI for a cached cover [path] (a Track's or Album's art), or null if it isn't one. */
        fun uriFor(packageName: String, path: String): Uri? {
            val name = File(path).name
            if (path.isEmpty() || !NAME.matches(name) || File(path).parentFile?.name != "art") return null
            return Uri.Builder().scheme("content").authority("$packageName.art").appendPath(name).build()
        }
    }
}
