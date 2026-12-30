package com.example.call.update

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.example.call.R
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.File

/**
 * Helper class to show update dialog and handle the update process
 */
class UpdateDialogHelper(private val context: Context) {
    
    companion object {
        private const val TAG = "UpdateDialogHelper"
        private const val PREFS_NAME = "update_prefs"
        private const val KEY_LAST_CHECK = "last_update_check"
        private const val KEY_SKIPPED_VERSION = "skipped_version"
        private const val CHECK_INTERVAL_MS = 30 * 60 * 1000L // 30 minutes (shorter for testing)
    }
    
    private var updateManager: UpdateManager? = null
    private var currentDialog: AlertDialog? = null
    private var downloadedApkFile: File? = null
    
    /**
     * Check for updates and show dialog if available
     * @param forceCheck If true, ignore the check interval
     */
    fun checkAndShowUpdateDialog(forceCheck: Boolean = false) {
        Log.d(TAG, "checkAndShowUpdateDialog called, forceCheck=$forceCheck")
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastCheck = prefs.getLong(KEY_LAST_CHECK, 0)
        val now = System.currentTimeMillis()
        val timeSinceLastCheck = now - lastCheck
        
        Log.d(TAG, "Last check: $lastCheck, now: $now, time since: ${timeSinceLastCheck}ms")
        
        // Skip if checked recently (unless forced)
        if (!forceCheck && lastCheck > 0 && timeSinceLastCheck < CHECK_INTERVAL_MS) {
            Log.d(TAG, "Skipping update check - checked recently (${timeSinceLastCheck / 60000} minutes ago)")
            return
        }
        
        Log.d(TAG, "Starting update check...")
        UpdateChecker.checkForUpdates(context, object : UpdateChecker.UpdateCheckCallback {
            override fun onUpdateCheckComplete(updateInfo: UpdateChecker.UpdateInfo?) {
                // Save check time
                prefs.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
                Log.d(TAG, "Update check complete, saved check time")
                
                if (updateInfo == null) {
                    Log.w(TAG, "No update info received from GitHub")
                    return
                }
                
                Log.d(TAG, "Update info: current=${updateInfo.currentVersion}, latest=${updateInfo.latestVersion}, updateAvailable=${updateInfo.isUpdateAvailable}")
                
                if (!updateInfo.isUpdateAvailable) {
                    Log.d(TAG, "No update available. Current: ${updateInfo.currentVersion}, Latest: ${updateInfo.latestVersion}")
                    return
                }
                
                // Check if user skipped this version
                val skippedVersion = prefs.getString(KEY_SKIPPED_VERSION, "")
                Log.d(TAG, "Skipped version: $skippedVersion, Latest version: ${updateInfo.latestVersion}")
                if (!forceCheck && skippedVersion == updateInfo.latestVersion) {
                    Log.d(TAG, "User skipped version ${updateInfo.latestVersion}")
                    return
                }
                
                Log.d(TAG, "Showing update dialog for version ${updateInfo.latestVersion}")
                // Show dialog on main thread
                Handler(Looper.getMainLooper()).post {
                    showUpdateDialog(updateInfo)
                }
            }
            
            override fun onUpdateCheckFailed(error: String) {
                Log.e(TAG, "Update check failed: $error")
                // Show toast for debugging
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(context, "Kiểm tra cập nhật thất bại: $error", Toast.LENGTH_SHORT).show()
                }
            }
        })
    }
    
    /**
     * Show update dialog with download/install options
     */
    fun showUpdateDialog(updateInfo: UpdateChecker.UpdateInfo) {
        Log.d(TAG, "showUpdateDialog() called with version ${updateInfo.latestVersion}")
        try {
            // Check if context is Activity and not destroyed
            if (context !is Activity) {
                Log.e(TAG, "Context is not an Activity!")
                return
            }
            
            if (context.isFinishing || context.isDestroyed) {
                Log.e(TAG, "Activity is finishing or destroyed, cannot show dialog")
                return
            }
            
            Log.d(TAG, "Activity is valid, proceeding...")
            
            // Dismiss any existing dialog
            currentDialog?.dismiss()
            
            Log.d(TAG, "Inflating dialog layout...")
            val dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_update, null)
            Log.d(TAG, "Dialog layout inflated successfully")
            
            // Initialize views
            Log.d(TAG, "Finding views...")
            val tvVersionInfo = dialogView.findViewById<TextView>(R.id.tv_version_info)
            val tvReleaseNotes = dialogView.findViewById<TextView>(R.id.tv_release_notes)
            val layoutProgress = dialogView.findViewById<LinearLayout>(R.id.layout_download_progress)
            val tvDownloadStatus = dialogView.findViewById<TextView>(R.id.tv_download_status)
            val progressBar = dialogView.findViewById<ProgressBar>(R.id.progress_download)
            val tvPercent = dialogView.findViewById<TextView>(R.id.tv_download_percent)
            val layoutButtons = dialogView.findViewById<LinearLayout>(R.id.layout_buttons)
            val btnCancel = dialogView.findViewById<Button>(R.id.btn_cancel)
            val btnUpdate = dialogView.findViewById<Button>(R.id.btn_update)
            val btnInstall = dialogView.findViewById<Button>(R.id.btn_install)
            Log.d(TAG, "All views found successfully")
            
            // Set content
            Log.d(TAG, "Setting content...")
            tvVersionInfo.text = "v${updateInfo.currentVersion} → v${updateInfo.latestVersion}"
            
            var releaseNotes = updateInfo.releaseNotes.ifEmpty { "Không có ghi chú cập nhật" }
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                releaseNotes = "LƯU Ý QUAN TRỌNG: Bạn đang sử dụng Android ${Build.VERSION.RELEASE}.\n" +
                        "Do thay đổi về chữ ký ứng dụng/xung đột phiên bản, bạn cần GỠ CÀI ĐẶT phiên bản cũ trước khi cài đặt bản mới.\n" +
                        "Sau khi bấm Tải về, file sẽ được lưu vào thư mục Download. Vui lòng gỡ app cũ hoàn toàn rồi cài đặt file này.\n\n" +
                        releaseNotes
            }
            tvReleaseNotes.text = releaseNotes
            
            Log.d(TAG, "Content set successfully")
            
            // Build dialog
            Log.d(TAG, "Building AlertDialog...")
            val dialog = AlertDialog.Builder(context)
                .setView(dialogView)
                .setCancelable(false)
                .create()
            
            currentDialog = dialog
            Log.d(TAG, "AlertDialog created")
            
            // Cancel button - skip this version
            btnCancel.setOnClickListener {
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                prefs.edit().putString(KEY_SKIPPED_VERSION, updateInfo.latestVersion).apply()
                updateManager?.cancelDownload()
                dialog.dismiss()
            }
            
            // Update button - start download
            btnUpdate.setOnClickListener {
                if (updateInfo.downloadUrl.isEmpty()) {
                    Toast.makeText(context, "Không tìm thấy link tải", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                
                // Check storage permission for Android <= P (using public download dir)
                if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                        Toast.makeText(context, "Vui lòng cấp quyền bộ nhớ để tải file vào thư mục Download", Toast.LENGTH_LONG).show()
                        if (context is Activity) {
                            ActivityCompat.requestPermissions(context, arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1002)
                        }
                        return@setOnClickListener
                    }
                }
                
                // Check if can install from unknown sources
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    if (!context.packageManager.canRequestPackageInstalls()) {
                        requestInstallPermission()
                        return@setOnClickListener
                    }
                }
                
                // Show progress, hide buttons
                layoutButtons.visibility = View.GONE
                layoutProgress.visibility = View.VISIBLE
                
                // Start download
                startDownload(updateInfo.downloadUrl, tvDownloadStatus, progressBar, tvPercent, 
                    layoutButtons, layoutProgress, btnInstall, dialog)
            }
            
            // Install button (shown after download complete)
            btnInstall.setOnClickListener {
                downloadedApkFile?.let { file ->
                    updateManager?.installApk(file)
                }
            }
            
            Log.d(TAG, "Showing dialog...")
            dialog.show()
            
            // Set window background transparent to show rounded corners properly
            dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
            
            Log.d(TAG, "Dialog.show() called successfully")
            
        } catch (e: Exception) {
            Log.e(TAG, "Error showing update dialog", e)
            e.printStackTrace()
            // Show toast to user
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(context, "Lỗi hiển thị thông báo cập nhật: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
    
    private fun requestInstallPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Toast.makeText(context, "Vui lòng cấp quyền cài đặt từ nguồn không xác định", Toast.LENGTH_LONG).show()
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
            }
            context.startActivity(intent)
        }
    }
    
    private fun startDownload(
        downloadUrl: String,
        tvStatus: TextView,
        progressBar: ProgressBar,
        tvPercent: TextView,
        layoutButtons: LinearLayout,
        layoutProgress: LinearLayout,
        btnInstall: Button,
        dialog: AlertDialog
    ) {
        updateManager = UpdateManager(context)
        
        updateManager?.downloadApk(downloadUrl, object : UpdateManager.DownloadCallback {
            override fun onDownloadStarted() {
                Handler(Looper.getMainLooper()).post {
                    tvStatus.text = "Đang tải xuống..."
                    progressBar.progress = 0
                    tvPercent.text = "0%"
                }
            }
            
            override fun onDownloadProgress(progress: Int) {
                Handler(Looper.getMainLooper()).post {
                    progressBar.progress = progress
                    tvPercent.text = "$progress%"
                    if (progress < 100) {
                        tvStatus.text = "Đang tải xuống..."
                    }
                }
            }
            
            override fun onDownloadComplete(apkFile: File) {
                Handler(Looper.getMainLooper()).post {
                    downloadedApkFile = apkFile
                    tvStatus.text = "Tải xuống thành công!"
                    progressBar.progress = 100
                    tvPercent.text = "100%"
                    
                    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                        // For Android <= 9, show instruction dialog instead of auto-install
                        layoutProgress.visibility = View.GONE
                        
                        AlertDialog.Builder(context)
                            .setTitle("Tải xuống hoàn tất")
                            .setMessage("File cài đặt đã được tải về thư mục Download.\n\nVui lòng GỠ CÀI ĐẶT ứng dụng hiện tại trước, sau đó vào thư mục Download và cài đặt file 'callapp_update.apk' để cập nhật.")
                            .setPositiveButton("Vẫn cài đặt") { d, _ ->
                                d.dismiss()
                                dialog.dismiss()
                                try {
                                    updateManager?.installApk(apkFile)
                                } catch (e: Exception) {
                                    Toast.makeText(context, "Không thể mở file tự động. Vui lòng mở thủ công.", Toast.LENGTH_SHORT).show()
                                }
                            }
                            .setNegativeButton("Mở file luôn") { d, _ ->
                                d.dismiss()
                                dialog.dismiss()
                                try {
                                    updateManager?.installApk(apkFile)
                                } catch (e: Exception) {
                                    Toast.makeText(context, "Không thể mở file tự động. Vui lòng mở thủ công.", Toast.LENGTH_SHORT).show()
                                }
                            }
                            .setNeutralButton("Đã hiểu") { d, _ ->
                                // Chỉ đóng dialog hiện tại và dialog cập nhật chính
                                d.dismiss()
                                dialog.dismiss()
                            }
                            .setCancelable(false)
                            .show()
                            
                    } else {
                        // Standard flow for newer Android versions
                        tvStatus.text = "Tải xuống thành công! Đang mở file..."
                        
                        // Hide progress, show install button
                        layoutProgress.visibility = View.GONE
                        btnInstall.visibility = View.VISIBLE
                        
                        // Show notification as backup
                        updateManager?.showInstallNotification(apkFile)
                        
                        // Automatically trigger installation with a slight delay to ensure UI updates
                        Handler(Looper.getMainLooper()).postDelayed({
                            try {
                                Toast.makeText(context, "Đang mở trình cài đặt...", Toast.LENGTH_SHORT).show()
                                updateManager?.installApk(apkFile)
                            } catch (e: Exception) {
                                Toast.makeText(context, "Lỗi tự động mở: ${e.message}", Toast.LENGTH_SHORT).show()
                            }
                        }, 500)
                    }
                }
            }
            
            override fun onDownloadFailed(error: String) {
                Handler(Looper.getMainLooper()).post {
                    tvStatus.text = "Tải thất bại: $error"
                    
                    // Show buttons again
                    layoutProgress.visibility = View.GONE
                    layoutButtons.visibility = View.VISIBLE
                    
                    Toast.makeText(context, "Tải thất bại: $error", Toast.LENGTH_LONG).show()
                }
            }
        })
    }
    
    /**
     * Dismiss dialog and cleanup
     */
    fun dismiss() {
        updateManager?.cancelDownload()
        currentDialog?.dismiss()
        currentDialog = null
    }
    
    /**
     * Reset skipped version (useful for manual update check)
     */
    fun resetSkippedVersion() {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_SKIPPED_VERSION).apply()
    }
}
