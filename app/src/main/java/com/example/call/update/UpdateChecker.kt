package com.example.call.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Utility class to check for app updates from GitHub Releases
 */
object UpdateChecker {
    
    private const val TAG = "UpdateChecker"
    
    // GitHub repository info
    private const val GITHUB_OWNER = "ndt87864"
    private const val GITHUB_REPO = "call"
    private const val GITHUB_API_URL = "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
    
    data class UpdateInfo(
        val isUpdateAvailable: Boolean,
        val currentVersion: String,
        val latestVersion: String,
        val downloadUrl: String,
        val releaseNotes: String,
        val fileName: String
    )
    
    interface UpdateCheckCallback {
        fun onUpdateCheckComplete(updateInfo: UpdateInfo?)
        fun onUpdateCheckFailed(error: String)
    }
    
    /**
     * Check for updates asynchronously
     */
    fun checkForUpdates(context: Context, callback: UpdateCheckCallback) {
        thread {
            try {
                val currentVersion = getCurrentVersion(context)
                Log.d(TAG, "Current version: $currentVersion")
                
                val url = URL(GITHUB_API_URL)
                val connection = url.openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.setRequestProperty("Accept", "application/vnd.github.v3+json")
                connection.setRequestProperty("User-Agent", "CallApp-Android")
                connection.connectTimeout = 15000
                connection.readTimeout = 15000
                
                val responseCode = connection.responseCode
                Log.d(TAG, "GitHub API response code: $responseCode")
                
                if (responseCode == HttpURLConnection.HTTP_OK) {
                    val reader = BufferedReader(InputStreamReader(connection.inputStream))
                    val response = StringBuilder()
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        response.append(line)
                    }
                    reader.close()
                    
                    val jsonResponse = JSONObject(response.toString())
                    val latestVersion = parseVersion(jsonResponse.optString("tag_name", ""))
                    val releaseNotes = jsonResponse.optString("body", "Không có ghi chú cập nhật")
                    
                    // Find APK asset in release
                    val assets = jsonResponse.optJSONArray("assets") ?: JSONArray()
                    var downloadUrl = ""
                    var fileName = ""
                    
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        val assetName = asset.optString("name", "")
                        if (assetName.endsWith(".apk")) {
                            downloadUrl = asset.optString("browser_download_url", "")
                            fileName = assetName
                            break
                        }
                    }
                    
                    Log.d(TAG, "Latest version: $latestVersion, Download URL: $downloadUrl")
                    
                    val isUpdateAvailable = compareVersions(currentVersion, latestVersion) < 0
                    
                    val updateInfo = UpdateInfo(
                        isUpdateAvailable = isUpdateAvailable,
                        currentVersion = currentVersion,
                        latestVersion = latestVersion,
                        downloadUrl = downloadUrl,
                        releaseNotes = releaseNotes,
                        fileName = fileName
                    )
                    
                    callback.onUpdateCheckComplete(updateInfo)
                } else {
                    callback.onUpdateCheckFailed("Server trả về mã lỗi: $responseCode")
                }
                
                connection.disconnect()
            } catch (e: Exception) {
                Log.e(TAG, "Error checking for updates", e)
                callback.onUpdateCheckFailed("Lỗi kết nối: ${e.message}")
            }
        }
    }
    
    /**
     * Get current app version
     */
    fun getCurrentVersion(context: Context): String {
        return try {
            val packageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            packageInfo.versionName ?: "1.0"
        } catch (e: Exception) {
            Log.e(TAG, "Error getting current version", e)
            "1.0"
        }
    }
    
    /**
     * Parse version from tag name (e.g., "v2.1" -> "2.1")
     */
    private fun parseVersion(tagName: String): String {
        return tagName.replace(Regex("^[vV]"), "").trim()
    }
    
    /**
     * Compare two version strings
     * Returns: negative if v1 < v2, 0 if equal, positive if v1 > v2
     */
    fun compareVersions(v1: String, v2: String): Int {
        val parts1 = v1.split(".").map { it.toIntOrNull() ?: 0 }
        val parts2 = v2.split(".").map { it.toIntOrNull() ?: 0 }
        
        val maxLength = maxOf(parts1.size, parts2.size)
        
        for (i in 0 until maxLength) {
            val p1 = parts1.getOrElse(i) { 0 }
            val p2 = parts2.getOrElse(i) { 0 }
            
            if (p1 != p2) {
                return p1 - p2
            }
        }
        
        return 0
    }
}
