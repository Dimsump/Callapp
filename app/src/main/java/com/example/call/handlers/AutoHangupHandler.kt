package com.example.call.handlers

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.telecom.TelecomManager
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.content.ContextCompat
import com.example.call.AuthRepository
import com.example.call.Constants

class AutoHangupHandler(private val context: Context) {
    private val TAG = "AutoHangupHandler"

    private val HANGUP_TEXTS = listOf(
        "hang up", "end call", "reject", "decline",
        "ngắt cuộc gọi", "kết thúc cuộc gọi", "cúp máy", "từ chối",
        "ngat cuoc goi", "ket thuc cuoc goi", "cup may", "tu choi"
    )
    private val HANGUP_RESOURCE_KEYWORDS = listOf(
        "hangup", "end_call", "call_end", "btn_hangup", "bt_end",
        "reject_call", "decline_call", "disconnect", "incall_end"
    )
    private val TRUSTED_CALL_UI_PACKAGES = setOf(
        "com.android.incallui",
        "com.google.android.dialer",
        "com.android.server.telecom",
        "com.android.phone",
        "com.samsung.android.incallui",
        "com.miui.incallui",
        "com.coloros.dialer",
        "com.oplus.dialer"
    )

    fun checkAndAutoHangup(
        node: AccessibilityNodeInfo,
        repo: AuthRepository,
        currentActiveCallPhone: String?,
        // processingPendingPhone: String?, // Note: Service will verify this via currentActiveCallPhone
        onFinalize: (String?, Boolean) -> Unit
    ) {
        // Need to read hangupTs from prefs manually if repo doesn't expose it directly 
        // But repo should have it or use Context. 
        // Let's use repo helper if available or direct prefs. 
        // Original code: prefsGetLong(Constants.KEY_AUTO_HANGUP_TS)
        val hangupTs = getSharedPreferences().getLong(Constants.KEY_AUTO_HANGUP_TS, 0L)
        
        if (repo.isOutgoingCall) return

        val now = System.currentTimeMillis()
        if (hangupTs > 0) {
            val diff = hangupTs - now
            if (now >= hangupTs) {
                Log.w(TAG, "Mốc thời gian ngắt máy đã đến hoặc trôi qua! (Set: $hangupTs, Now: $now, Diff: ${diff}ms)")
                
                val extractedPhone = AccessibilityScanner.findPhoneNumberInNode(node)
                // Nếu phát hiện số điện thoại mà không khớp với số đang quản lý thì không được cúp
                if (extractedPhone != null && extractedPhone != currentActiveCallPhone) {
                    Log.w(TAG, "Bỏ qua Auto-Hangup: Số trên màn hình ($extractedPhone) không khớp với partner ($currentActiveCallPhone)")
                    return
                }
    
                if (endCallViaTelecom()) {
                    repo.clearAutoHangupTs()
                    onFinalize(currentActiveCallPhone, false)
                    return
                }
                
                val hangupButton = AccessibilityScanner.findButtonByTextOrResource(node, HANGUP_TEXTS, HANGUP_RESOURCE_KEYWORDS)
                if (hangupButton != null && isTrustedHangupNode(hangupButton)) {
                    Log.i(TAG, "Cúp máy qua UI Button (Timeout)")
                    hangupButton.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    repo.clearAutoHangupTs()
                    onFinalize(currentActiveCallPhone, false)
                } else if (hangupButton != null) {
                    Log.w(TAG, "Bỏ qua click nút không thuộc giao diện cuộc gọi: pkg=${hangupButton.packageName}")
                }
            } else {
                // Log verbose để debug nếu cần, hoặc bỏ qua để đỡ spam
                // Log.d(TAG, "Chưa đến giờ ngắt máy. Còn ${diff}ms")
            }
        }
    }
    
    fun performAutoHangup(
        repo: AuthRepository,
        mainHandler: Handler,
        windows: List<AccessibilityWindowInfo>,
        activeRoot: AccessibilityNodeInfo?,
        skipRecall: Boolean = false,
        retryCount: Int = 0,
        currentActiveCallPhone: String?,
        onFinalize: (String?, Boolean) -> Unit
    ) {
        Log.i(TAG, "--- THỰC HIỆN CÚP MÁY ${if (skipRecall) "(LỆNH ADMIN)" else "THEO LỊCH"} (Lần $retryCount/3) ---")
        val phoneToRecall = currentActiveCallPhone
        
        // Clear timestamp
        repo.clearAutoHangupTs()

        if (endCallViaTelecom()) {
            Log.i(TAG, "Đã ngắt máy thành công qua TelecomManager")
            onFinalize(phoneToRecall, skipRecall)
            return
        }

        // Search UI in windows
        var hangupButton: AccessibilityNodeInfo? = null
        if (windows.isNotEmpty()) {
            for (window in windows) {
                val root = window.root
                if (root != null) {
                    val rootPkg = root.packageName?.toString()
                    if (!isTrustedCallPackage(rootPkg)) continue
                    hangupButton = AccessibilityScanner.findButtonByTextOrResource(root, HANGUP_TEXTS, HANGUP_RESOURCE_KEYWORDS)
                    if (hangupButton != null) break
                }
            }
        }
        
        if (hangupButton == null && activeRoot != null &&
            isTrustedCallPackage(activeRoot.packageName?.toString())
        ) {
            hangupButton = AccessibilityScanner.findButtonByTextOrResource(activeRoot, HANGUP_TEXTS, HANGUP_RESOURCE_KEYWORDS)
        }
        
        // Nếu không tìm thấy nút cúp máy ở nhịp đầu tiên, thử mang màn hình Dial lên foreground để lộ nút ra
        if (hangupButton == null && retryCount < 3) {
            Log.i(TAG, "Không tìm thấy nút cúp máy -> Thử đưa giao diện Dialer lên Foreground để quét lại.")
            bringCallToForeground()
        }

        if (hangupButton != null && isTrustedHangupNode(hangupButton)) {
            Log.i(TAG, "Đã tìm thấy nút cúp máy: ${hangupButton.text ?: hangupButton.viewIdResourceName}")
            hangupButton.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            onFinalize(phoneToRecall, skipRecall)
        } else if (hangupButton != null) {
             Log.w(TAG, "Bỏ qua click nút không thuộc giao diện cuộc gọi: pkg=${hangupButton.packageName}")
        } else {
             Log.w(TAG, "Không tìm thấy nút cúp máy trên giao diện (Lần $retryCount)")
            
            if (retryCount < 3) {
                mainHandler.postDelayed({
                    // Need to re-fetch windows/root dynamically in next tick? 
                    // This is tricky because we lose context.
                    // Ideally Service should call this recursively. 
                    // BUT Handler cannot call Service back easily without circular dependency if structured poorly.
                    // Solution: AutoHangupHandler is just a helper. The recursion logic stays in Service? 
                    // No, we want to move logic here.
                    // We can ask Service to "retry".
                    // Or we pass a "RetryCallback".
                    // For now, let's allow this method to handle recursion IF we assume we can get fresh root. 
                    // Actually, we can't get fresh root here without Service context providing it.
                    // SO: We will invoke a callback "requestRetry"
                    onRequestRetry(skipRecall, retryCount + 1)
                }, 2000)
            } else {
                Log.e(TAG, "Hết lượt thử ngắt máy. Buộc giải tán trạng thái.")
                onFinalize(phoneToRecall, skipRecall)
            }
        }
    }
    
    // Callback block for retry. Ideally passed in performAutoHangup
    private var onRequestRetry: (Boolean, Int) -> Unit = { _, _ -> }
    fun setRetryCallback(cb: (Boolean, Int) -> Unit) {
        onRequestRetry = cb
    }

    private fun endCallViaTelecom(): Boolean {
        try {
            val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
                    if (telecomManager == null) return false
                    return try {
                        val m = TelecomManager::class.java.getMethod("endCall")
                        val result = m.invoke(telecomManager)
                        (result as? Boolean) == true
                    } catch (_: Exception) {
                        @Suppress("DEPRECATION")
                        telecomManager.endCall()
                    }
                }
            }
            return false
        } catch (e: Exception) { return false }
    }
    private fun isFromOwnApp(node: AccessibilityNodeInfo): Boolean {
        val pkg = node.packageName?.toString()?.lowercase() ?: return false
        return pkg == context.packageName.lowercase()
    }

    private fun isTrustedCallPackage(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        val normalized = pkg.lowercase()
        return normalized in TRUSTED_CALL_UI_PACKAGES ||
            normalized.contains("incall") ||
            normalized.contains("dialer") ||
            normalized.contains("telecom") ||
            normalized == "com.android.phone"
    }

    private fun isTrustedHangupNode(node: AccessibilityNodeInfo): Boolean {
        if (isFromOwnApp(node)) return false
        val pkg = node.packageName?.toString()
        return isTrustedCallPackage(pkg)
    }

    private fun getSharedPreferences() = context.getSharedPreferences(Constants.PREFS_AUTH, Context.MODE_PRIVATE)

    fun startHangupTimer(
        repo: AuthRepository, 
        handler: Handler, 
        delaySec: Int,
        onTrigger: () -> Unit
    ) {
        val delayMs = delaySec * 1000L
        repo.setAutoHangupTs(System.currentTimeMillis() + delayMs)
        
        handler.removeCallbacksAndMessages("HANGUP_TASK")
        handler.postAtTime({
            onTrigger()
        }, "HANGUP_TASK", SystemClock.uptimeMillis() + delayMs)
    }

    private fun bringCallToForeground() {
        try {
            val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as? android.telecom.TelecomManager
            if (telecomManager != null && androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_PHONE_STATE) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    telecomManager.showInCallScreen(false)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi bringCallToForeground", e)
        }
    }
}
