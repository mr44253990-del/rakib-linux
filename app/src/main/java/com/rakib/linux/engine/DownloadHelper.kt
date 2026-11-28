package com.rakib.linux.engine

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import java.io.File

/**
 * System DownloadManager wrapper for large files (rootfs tarballs).
 * The download is system-managed: it survives the app being killed or
 * the user leaving the app, retries on its own, and shows a built-in
 * notification. Destination is app-private external storage, so no
 * storage permission is needed and the system will not delete it.
 */
object DownloadHelper {

    data class DownloadState(
        val status: Int,
        val bytesDownloaded: Long,
        val bytesTotal: Long,
        val localUri: String?
    )

    fun enqueue(
        context: Context,
        url: String,
        title: String,
        description: String,
        destFile: File
    ): Long {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val request = DownloadManager.Request(Uri.parse(url)).apply {
            setTitle(title)
            setDescription(description)
            setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
            )
            setAllowedOverMetered(true)
            setAllowedOverRoaming(false)
            // App-private external dir — no permission needed.
            setDestinationUri(Uri.fromFile(destFile))
        }
        return dm.enqueue(request)
    }

    fun query(context: Context, downloadId: Long): DownloadState? {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val cursor = dm.query(DownloadManager.Query().setFilterById(downloadId))
        cursor.use {
            if (!it.moveToFirst()) return null
            val status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val downloaded = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            val uriIdx = it.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)
            val uri = if (uriIdx >= 0) it.getString(uriIdx) else null
            return DownloadState(status, downloaded, total, uri)
        }
    }

    fun remove(context: Context, downloadId: Long) {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        dm.remove(downloadId)
    }

    @Suppress("unused")
    fun publicDownloadsDir(): File =
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
}
