package com.example.call.handlers

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telecom.TelecomManager
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import com.example.call.AuthRepository
import com.example.call.Constants

class AutoAnswerHandler(private val context: Context) {
    private val TAG = "AutoAnswerHandler"
    
    // Constants
    private val ANSWER_TEXTS = listOf(
        "answer", "accept", "trả lời", "trả", "nhận", "nghe", "bắt máy",
        "slide to answer", "swipe to answer", "vuốt để trả lời",
        "chấp nhận", "đồng ý"
    )
    private val ANSWER_RESOURCE_KEYWORDS = listOf(
        "answer", "accept", "call_answer", "incall_accept", "btn_answer", 
        "bt_answer", "acceptButton", "answer_button", "pickup", "incoming_accept",
        "call_accept", "answerCall", "answer_call", "green", "accept_call"
    )

    fun process(
        node: AccessibilityNodeInfo,
        packageName: String,
        repo: AuthRepository,
        processingPendingPhone: String?,
        onAnswerSuccess: (String, Boolean) -> Unit // phone, isTelecom
    ) {
        try {
            val pendingFrom = repo.getPendingCallFrom()
            val earliestTs = repo.getPendingCallTs()
            val now = System.currentTimeMillis()

            if (repo.isOutgoingCall) {
                return
            }

            if (repo.callMode == Constants.CALL_MODE_CALL_ONLY) {
                return
            }
            
            val isCallPkg = isCallScreen(packageName)
            val answerButton = AccessibilityScanner.findButtonByTextOrResource(node, ANSWER_TEXTS, ANSWER_RESOURCE_KEYWORDS)

            if (answerButton != null) {
                Log.v(TAG, "Phat hien nut Answer trong package: $packageName")
            }

            // check signal
            if (pendingFrom != null) {
                // earliestTs is actually EXPIRATION TIMESTAMP (set to now + 30s)
                if (now > earliestTs) {
                    Log.w(TAG, "Tin hieu cuoc goi da het han (expired), xoa khoi bo nho.")
                    repo.clearPendingCall()
                    return
                }

                // Verify phone number on screen
                val extractedPhone = AccessibilityScanner.findPhoneNumberInNode(node)
                if (extractedPhone != null && extractedPhone != pendingFrom) {
                    Log.w(TAG, "Cảnh báo: Số đang gọi ($extractedPhone) không khớp với tín hiệu DB ($pendingFrom). Bỏ qua tự động điều khiển.")
                    return
                }

                if (processingPendingPhone == pendingFrom) return
                
                // ✅ FIX: Only trigger callback if call is actually active (ringing/in-call)
                val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                val isCallActive = try {
                    telecomManager?.isInCall == true
                } catch (e: Exception) {
                    false
                }
                
                if (answerButton != null && isCallPkg && isCallActive) {
                    Log.i(TAG, ">>> TRẢ LỜI (Xác nhận DB): $pendingFrom [Call Active Verified]")
                    
                    // Update status
                    repo.updateUserStatus(repo.phone ?: "", "receiving")
                    
                    if (!answerButton.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        acceptCallViaTelecom()
                    }
                    
                    onAnswerSuccess(pendingFrom, false)
                    repo.clearPendingCall()
                    
                } else if (isCallPkg && !packageName.contains("systemui", ignoreCase = true) && isCallActive) {
                    Log.i(TAG, ">>> TRẢ LỜI (Telecom/DB): $pendingFrom [Call Active Verified]")
                    
                    repo.updateUserStatus(repo.phone ?: "", "receiving")
                    
                    if (acceptCallViaTelecom()) {
                        repo.clearPendingCall()
                        onAnswerSuccess(pendingFrom, true)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi trong AutoAnswerHandler", e)
        }
    }
    
    private fun acceptCallViaTelecom(): Boolean {
        try {
            val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
                    telecomManager?.acceptRingingCall()
                    return true
                }
            }
            return false
        } catch (e: Exception) { return false }
    }
    
    private fun isCallScreen(packageName: String): Boolean {
        if (packageName == "com.example.call") return false
        val kw = listOf("incall", "dialer", "phone", "telecom", "call", "contacts", "samsung", "miui", "oppo", "huawei", "systemui")
        return kw.any { packageName.contains(it, ignoreCase = true) }
    }
}
