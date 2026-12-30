package com.example.call.update

import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.example.call.R
import java.io.File

/**
 * Manages downloading and installing APK updates
 */
class UpdateManager(private val context: Context) {
    
    companion object {
        private const val TAG = "UpdateManager"
        private const val CHANNEL_ID = "update_channel"
        private const val NOTIFICATION_ID = 1001
        private const val APK_FILE_NAME = "callapp_update.apk"
    }
    
    private var downloadId: Long = -1
    private var downloadReceiver: BroadcastReceiver? = null
    private var progressHandler: Handler? = null
    private var progressRunnable: Runnable? = null
    
    interface DownloadCallback {
        fun onDownloadStarted()
        fun onDownloadProgress(progress: Int)
        fun onDownloadComplete(apkFile: File)
        fun onDownloadFailed(error: String)
    }
    
    private var callback: DownloadCallback? = null
    
    init {
        createNotificationChannel()
    }
    
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = "Cập nhật ứng dụng"
            val descriptionText = "Thông báo về quá trình tải và cập nhật ứng dụng"
            val importance = NotificationManager.IMPORTANCE_LOW
            val channel = NotificationChannel(CHANNEL_ID, name, importance).apply {
                description = descriptionText
            }
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }
    
    /**
     * Download APK from URL
     */
    fun downloadApk(downloadUrl: String, callback: DownloadCallback) {
        this.callback = callback
        
        try {
                if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                     val apkFile = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), APK_FILE_NAME)
                     if (apkFile.exists()) {
                         apkFile.delete()
                     }
                } else {
                     // Delete old APK file if exists
                     val apkFile = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), APK_FILE_NAME)
                     if (apkFile.exists()) {
                         apkFile.delete()
                     }
                }
            
            val request = DownloadManager.Request(Uri.parse(downloadUrl)).apply {
                setTitle("Đang tải cập nhật CallApp")
                setDescription("Vui lòng chờ...")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                
                if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, APK_FILE_NAME)
                } else {
                    setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, APK_FILE_NAME)
                }
                
                setAllowedOverMetered(true)
                setAllowedOverRoaming(true)
            }
            
            val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            downloadId = downloadManager.enqueue(request)
            
            Log.d(TAG, "Download started with ID: $downloadId")
            callback.onDownloadStarted()
            
            // Register receiver for download complete
            registerDownloadReceiver()
            
            // Start progress tracking
            startProgressTracking()
            
        } catch (e: Exception) {
            Log.e(TAG, "Error starting download", e)
            callback.onDownloadFailed("Lỗi khi bắt đầu tải: ${e.message}")
        }
    }
    
    private fun registerDownloadReceiver() {
        downloadReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val id = intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1) ?: -1
                if (id == downloadId) {
                    stopProgressTracking()
                    checkDownloadStatus()
                }
            }
        }
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(
                downloadReceiver,
                IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                Context.RECEIVER_NOT_EXPORTED
            )
        } else {
            context.registerReceiver(
                downloadReceiver,
                IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
            )
        }
    }
    
    private fun startProgressTracking() {
        progressHandler = Handler(Looper.getMainLooper())
        progressRunnable = object : Runnable {
            override fun run() {
                val progress = getDownloadProgress()
                if (progress >= 0) {
                    callback?.onDownloadProgress(progress)
                    if (progress < 100) {
                        progressHandler?.postDelayed(this, 500)
                    } else {
                        // progress reached 100% - ensure we verify final status and notify
                        stopProgressTracking()
                        // check final status (will call onDownloadComplete or onDownloadFailed)
                        // run on main looper to keep callbacks on UI thread
                        Handler(Looper.getMainLooper()).post { checkDownloadStatus() }
                    }
                }
            }
        }
        progressHandler?.post(progressRunnable!!)
    }
    
    private fun stopProgressTracking() {
        progressRunnable?.let { progressHandler?.removeCallbacks(it) }
        progressHandler = null
        progressRunnable = null
    }
    
    private fun getDownloadProgress(): Int {
        val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val query = DownloadManager.Query().setFilterById(downloadId)
        var cursor: Cursor? = null
        
        return try {
            cursor = downloadManager.query(query)
            if (cursor != null && cursor.moveToFirst()) {
                val bytesDownloaded = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val bytesTotal = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                
                if (bytesTotal > 0) {
                    ((bytesDownloaded * 100) / bytesTotal).toInt()
                } else {
                    0
                }
            } else {
                -1
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error getting download progress", e)
            -1
        } finally {
            cursor?.close()
        }
    }
    
    private fun checkDownloadStatus() {
        val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val query = DownloadManager.Query().setFilterById(downloadId)
        var cursor: Cursor? = null
        var isHandled = false
        
        try {
            cursor = downloadManager.query(query)
            if (cursor != null && cursor.moveToFirst()) {
                val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                
                when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        isHandled = true
                        // Try to get the actual file path from DownloadManager
                        var localUriString = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))
                        var apkFile: File? = null
                        
                        if (localUriString != null) {
                            try {
                                val uri = Uri.parse(localUriString)
                                if (uri.scheme == "file") {
                                    apkFile = File(uri.path)
                                } else {
                                    // Fallback for content:// uris if needed (less common for public dir downloads < Q)
                                    // But usually public dir downloads return file://
                                    val path = uri.path
                                    if (path != null) {
                                         apkFile = File(path)
                                    }
                                }
                            } catch (e: Exception) {
                                Log.e(TAG, "Error parsing local uri: $localUriString", e)
                            }
                        }
                        
                        // Fallback to strict path if URI retrieval failed
                        if (apkFile == null) {
                             apkFile = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), APK_FILE_NAME)
                            } else {
                                File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), APK_FILE_NAME)
                            }
                        }
                        
                        // Logic to enforce filename if needed -> but better to just use what we got
                        // If we want to strictly enforce "callapp_update.apk", we can try rename
                        val targetFile = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), APK_FILE_NAME)
                            } else {
                                File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), APK_FILE_NAME)
                            }

                        if (apkFile != null && apkFile.exists()) {
                            // If we downloaded to a different name (e.g. callapp_update-1.apk), try to rename to target
                            if (apkFile.absolutePath != targetFile.absolutePath) {
                                Log.d(TAG, "Downloaded file ${apkFile.name} differs from target ${targetFile.name}")
                                try {
                                    if (targetFile.exists()) targetFile.delete()
                                    if (apkFile.renameTo(targetFile)) {
                                        Log.d(TAG, "Renamed to target successfully")
                                        apkFile = targetFile
                                    } else {
                                        Log.w(TAG, "Failed to rename, using downloaded file: ${apkFile.name}")
                                    }
                                } catch (e: Exception) {
                                    Log.e(TAG, "Error renaming file", e)
                                }
                            }

                            if (apkFile != null) {
                                Log.d(TAG, "Download complete: ${apkFile.absolutePath}")
                            }
                            callback?.onDownloadProgress(100)
                            if (apkFile != null) {
                                callback?.onDownloadComplete(apkFile)
                            }
                        } else {
                            callback?.onDownloadFailed("Không tìm thấy file APK sau khi tải")
                        }
                    }
                    DownloadManager.STATUS_FAILED -> {
                        isHandled = true
                        val reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                        callback?.onDownloadFailed("Tải thất bại: mã lỗi $reason")
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking download status", e)
            callback?.onDownloadFailed("Lỗi kiểm tra trạng thái tải: ${e.message}")
            isHandled = true // Prevent fallback
        } finally {
            cursor?.close()
        }
        
        // Fallback check if DownloadManager query returned no results/cursor empty
        // Only run this if we haven't already handled success/failure above
        if (!isHandled) {
            try {
                // ... fallback logic if query failed ...
                val apkFile = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                    File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), APK_FILE_NAME)
                } else {
                    File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), APK_FILE_NAME)
                }
                
                if (apkFile.exists() && apkFile.length() > 0) {
                     Log.w(TAG, "DownloadManager query empty but APK exists; treating as complete: ${apkFile.absolutePath}")
                    callback?.onDownloadProgress(100)
                    callback?.onDownloadComplete(apkFile)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error checking fallback APK file existence", e)
            }
        }

        unregisterReceiver()
    }
    
    /**
     * Install APK file
     */
    fun installApk(apkFile: File) {
        try {
            val apkUri: Uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    apkFile
                )
            } else {
                Uri.fromFile(apkFile)
            }
            
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or 
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or 
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            
            Log.d(TAG, "Starting install activity with URI: $apkUri")
            context.startActivity(installIntent)
            Log.d(TAG, "Install intent launched for: ${apkFile.absolutePath}")
            
        } catch (e: Exception) {
            Log.e(TAG, "Error installing APK", e)
            Toast.makeText(context, "Lỗi cài đặt: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
    
    /**
     * Cancel current download
     */
    fun cancelDownload() {
        if (downloadId != -1L) {
            val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            downloadManager.remove(downloadId)
            downloadId = -1
        }
        stopProgressTracking()
        unregisterReceiver()
    }
    
    private fun unregisterReceiver() {
        try {
            downloadReceiver?.let {
                context.unregisterReceiver(it)
                downloadReceiver = null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error unregistering receiver", e)
        }
    }
    
    /**
     * Show notification with install action
     */
    fun showInstallNotification(apkFile: File) {
        val apkUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        } else {
            Uri.fromFile(apkFile)
        }
        
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
        
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            installIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_call)
            .setContentTitle("Cập nhật đã sẵn sàng")
            .setContentText("Nhấn để cài đặt phiên bản mới")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()
        
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(NOTIFICATION_ID, notification)
    }
}
