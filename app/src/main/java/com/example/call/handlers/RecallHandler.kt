package com.example.call.handlers

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.call.AuthRepository
import com.example.call.models.User
import com.example.call.Constants
import com.example.call.utils.RandomPoolUtil
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class RecallHandler(private val context: Context, private val repository: AuthRepository) {
    private val TAG = "RecallHandler"
    private val recallScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    
    // Callback to notify Service that an outgoing call is starting
    var onCallStarted: ((String) -> Unit)? = null
    
    // Callback to request Service to wake up the screen before starting an intent
    var onWakeUpNeeded: (() -> Unit)? = null

    /**
     * Provider real-time kiểm tra hệ thống có đang bật auto-call không.
     * Phải được set bởi Service ngay sau khi khởi tạo RecallHandler.
     * Dùng lambda thay vì boolean để tránh stale-value race condition.
     */
    var isSystemActiveProvider: () -> Boolean = { false }

    /**
     * PairHealthMonitor - được set bởi Service để kiểm tra online/số dư
     * trước khi thực hiện recall (Case 1).
     */
    var healthMonitor: PairHealthMonitor? = null

    fun handleCallEnded(
        lastCaller: String?,
        currentActiveCallPhone: String?,
        wasOutgoing: Boolean,
        callDurationMs: Long,
        skipRecall: Boolean,
        isSystemAutoActive: Boolean,
        mainHandler: Handler
    ) {
        val savedLastCaller = lastCaller ?: currentActiveCallPhone
        Log.i(TAG, "handleCallEnded: wasOutgoing=$wasOutgoing, duration=${callDurationMs}ms, partner=$savedLastCaller, skipRecall=$skipRecall")
        
        // Log call stat
        try {
            val myPhone = repository.phone ?: ""
            val initiator: String
            val receiver: String
            if (wasOutgoing) {
                initiator = myPhone
                receiver = savedLastCaller ?: ""
            } else {
                initiator = savedLastCaller ?: ""
                receiver = myPhone
            }
            if (initiator.isNotEmpty() && receiver.isNotEmpty() && callDurationMs > 0) {
                val endTs = System.currentTimeMillis()
                val startTs = endTs - callDurationMs
                Log.i(TAG, "Logging call stat: $initiator -> $receiver, duration: $callDurationMs ms")
                repository.logCallStat(initiator, receiver, startTs, endTs)
            } else {
                Log.d(TAG, "Skipping call stat logging: duration=$callDurationMs, initiator=$initiator, receiver=$receiver")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to log call stat", e)
        }
        
        if (skipRecall) {
            Log.i(TAG, "Bỏ qua logic gọi lại/giải tán vì skipRecall = true")
            // Đặt status về idle ngay lập tức vì không có recall tiếp theo
            repository.updateUserStatus(repository.phone ?: "", "idle")
            repository.clearPendingCall()
            return
        }

        if (!isSystemAutoActive) {
            Log.i(TAG, "Hệ thống đã tắt Tự động gọi. Dừng quy trình và giải tán.")
            repository.updateUserStatus(repository.phone ?: "", "idle")
            repository.updateUserPair(repository.phone ?: "", "", "")
            if (savedLastCaller != null) repository.updateUserPair(savedLastCaller, "", "")
            repository.clearPendingCall()
            return
        }

        // forceRefresh=true: đảm bảo đọc bidirectionalCompleted mới nhất từ Firestore,
        // tránh stale cache gây ra vòng gọi lặp (a→b→a→b = 4 lần thay vì 2 lần).
        repository.getUser(repository.phone ?: "", forceRefresh = true) { me ->
            processFinalizeLogic(me, savedLastCaller, wasOutgoing, isSystemAutoActive, mainHandler)
        }
    }

    private fun processFinalizeLogic(
        me: User?, 
        lastCaller: String?, 
        wasOutgoing: Boolean, 
        isSystemAutoActive: Boolean,
        mainHandler: Handler
    ) {
        val repo = repository
        val pairRole = me?.pairRole ?: ""
        val partner = me?.currentPartner ?: ""
        val myCallMode = me?.callMode ?: Constants.CALL_MODE_BIDIRECTIONAL
        val bidirectionalCompleted = me?.bidirectionalCompleted ?: false
        val effectiveWasOutgoing = if (pairRole == "receiver" && !bidirectionalCompleted) false else wasOutgoing
        
        val effectivePartner = if (partner.isNotEmpty()) partner else lastCaller
        
        if (effectivePartner.isNullOrEmpty()) {
            Log.e(TAG, "KHÔNG CÓ THÔNG TIN PARTNER! Không thể gọi lại.")
            repo.clearPendingCall()
            return
        }
        

        repo.getUser(effectivePartner) { partnerUser ->
            val partnerCallMode = partnerUser?.callMode ?: Constants.CALL_MODE_BIDIRECTIONAL
            
            when {
                // CASE 1: BIDIRECTIONAL <-> BIDIRECTIONAL
                myCallMode == Constants.CALL_MODE_BIDIRECTIONAL && partnerCallMode == Constants.CALL_MODE_BIDIRECTIONAL -> {
                    if (bidirectionalCompleted) {
                        Log.i(TAG, "=== BIDIRECTIONAL: Đã hoàn thành 1 vòng gọi. Giải tán. ===")
                        dissolvePair(effectivePartner)
                    } else if (pairRole == "initiator" && !effectiveWasOutgoing) {
                        Log.i(TAG, "=== BIDIRECTIONAL: Initiator nhận cuộc gọi lại. Giải tán. ===")
                        markCompletedAndDissolve(effectivePartner)
                    } else if (pairRole == "receiver" && effectiveWasOutgoing) {
                         Log.i(TAG, "=== BIDIRECTIONAL: Receiver đã gọi lại xong. Đánh dấu hoàn thành. ===")
                         // Xóa trạng thái 'calling' để tránh cả 2 máy cùng là máy gọi
                         repo.updateUserStatus(repo.phone ?: "", "idle")
                         markCompleted(effectivePartner)
                    } else if (pairRole == "receiver" && !effectiveWasOutgoing) {
                        if (!isSystemAutoActive) {
                            dissolvePair(effectivePartner)
                        } else {
                            // Tính recall delay qua DB shared pool (async)
                            recallScope.launch {
                                val computedDelay = getRecallDelayWithPoolSuspend(me)
                                withContext(Dispatchers.Main) {
                                    if (computedDelay > 0) {
                                        val monitor = healthMonitor
                                        if (monitor != null) {
                                            val myPhone = repo.phone ?: ""
                                            Log.d(TAG, "=== CASE 1: Bắt đầu health check trước recall: $myPhone ↔ $effectivePartner ===")
                                            repo.updateUserStatus(myPhone, "idle")
                                            monitor.checkPairBeforeRecall(myPhone, effectivePartner) { passed ->
                                                if (passed) {
                                                    repository.getUser(myPhone, forceRefresh = true) { freshMe ->
                                                        val partnerStillIntact = freshMe?.currentPartner == effectivePartner
                                                                && freshMe.pairRole == "receiver"
                                                        if (partnerStillIntact) {
                                                            Log.d(TAG, "=== CASE 1: Health check ĐẠT → lên lịch gọi lại sau $computedDelay giây ===")
                                                            scheduleRecall(effectivePartner, computedDelay, mainHandler, isSystemAutoActive)
                                                        } else {
                                                            Log.d(TAG, "=== CASE 1: Health check ĐẠT nhưng cặp đã bị giải tán → hủy ===")
                                                            repository.updateUserStatus(myPhone, "idle")
                                                        }
                                                    }
                                                } else {
                                                    Log.d(TAG, "=== CASE 1: Health check KHÔNG ĐẠT → giải tán cặp ===")
                                                    dissolvePair(effectivePartner)
                                                }
                                            }
                                        } else {
                                            Log.i(TAG, "=== BIDIRECTIONAL: Receiver gọi lại sau $computedDelay giây ===")
                                            scheduleRecall(effectivePartner, computedDelay, mainHandler, isSystemAutoActive)
                                        }
                                    } else {
                                        Log.i(TAG, "=== BIDIRECTIONAL: Recall delay = 0. Giải tán. ===")
                                        dissolvePair(effectivePartner)
                                    }
                                }
                            }
                        }
                    } else if (pairRole == "initiator" && effectiveWasOutgoing) {
                         Log.i(TAG, "=== BIDIRECTIONAL: Initiator đã gọi xong. Chờ receiver gọi lại. ===")
                         repo.updateUserStatus(repo.phone ?: "", "idle")
                    } else {
                         dissolvePair(effectivePartner)
                    }
                }
                
                // CASE 2: CALL_ONLY
                myCallMode == Constants.CALL_MODE_CALL_ONLY -> {
                    Log.i(TAG, "=== CALL_ONLY: Giải tán sau cuộc gọi ===")
                    dissolvePair(effectivePartner)
                }
                
                // CASE 3: RECEIVE_ONLY
                myCallMode == Constants.CALL_MODE_RECEIVE_ONLY -> {
                    Log.i(TAG, "=== RECEIVE_ONLY: Giải tán sau khi nhận ===")
                    dissolvePair(effectivePartner)
                }
                
                // CASE 4: Mix
                myCallMode == Constants.CALL_MODE_BIDIRECTIONAL -> {
                    if (partnerCallMode == Constants.CALL_MODE_CALL_ONLY || partnerCallMode == Constants.CALL_MODE_RECEIVE_ONLY) {
                         Log.i(TAG, "=== BIDIRECTIONAL <-> ONE_WAY: Không gọi lại. Giải tán. ===")
                         dissolvePair(effectivePartner)
                    }
                }
                else -> dissolvePair(effectivePartner)
            }
        }
        repo.clearPendingCall()
    }

    private fun getRecallDelayWithPool(me: User?): Int {
        val baseDelay = me?.recallDelay ?: repository.recallDelaySec
        val maxDelay = me?.maxRecallDelay ?: 0
        if (maxDelay <= baseDelay) return baseDelay
        // Non-suspend context: dùng local pool. Caller async dùng suspend version bên dưới.
        return RandomPoolUtil.getNextDelay(context, "recall", baseDelay, maxDelay)
    }

    /**
     * Suspend version - gọi shared DB pool thực sự qua room_code.
     * Dùng trong các coroutine caller để đảm bảo đồng bộ giá trị random giữa các thiết bị.
     */
    private suspend fun getRecallDelayWithPoolSuspend(me: User?): Int {
        val baseDelay = me?.recallDelay ?: repository.recallDelaySec
        val maxDelay = me?.maxRecallDelay ?: 0
        if (maxDelay <= baseDelay) return baseDelay

        val roomCode = me?.roomCode?.takeIf { it.isNotEmpty() }
            ?: repository.roomCode.takeIf { it.isNotEmpty() }
            ?: ""
        return if (roomCode.isNotEmpty()) {
            RandomPoolUtil.getSharedRecallDelaySuspend(roomCode, baseDelay, maxDelay)
        } else {
            RandomPoolUtil.getNextDelay(context, "recall", baseDelay, maxDelay)
        }
    }
    
    private fun scheduleRecall(phone: String, delaySec: Int, handler: Handler, @Suppress("UNUSED_PARAMETER") isSystemActive: Boolean) {
        // Đặt trạng thái waiting_recall ngay lập tức để UI/DB phản ánh đang chờ gọi lại
        try {
            val recallTs = System.currentTimeMillis() + delaySec * 1000L
            repository.updateUserStatus(repository.phone ?: "", "waiting_recall", recallTs)
            Log.i(TAG, "Scheduled recall to $phone in $delaySec s (recallTs=$recallTs)")
        } catch (e: Exception) {
            Log.w(TAG, "Could not set waiting_recall status", e)
        }
        handler.removeCallbacksAndMessages("RECALL_TASK")
        handler.postAtTime({
             triggerRecall(phone)
        }, "RECALL_TASK", SystemClock.uptimeMillis() + delaySec * 1000L)
    }

    private fun dissolvePair(partner: String) {
        val myPhone = repository.phone ?: ""
        repository.resetBidirectionalCompleted(myPhone)
        repository.resetBidirectionalCompleted(partner)

        // Only reset partner if they are still pointing to us to avoid race conditions in multi-pair setups
        repository.getUser(partner) { user ->
            if (user?.currentPartner == myPhone) {
                repository.updateUserPair(partner, "", "")
                repository.updateUserStatus(partner, "idle")
            }
        }

        repository.updateUserPair(myPhone, "", "")
        repository.updateUserStatus(myPhone, "idle")
    }
    
    private fun markCompletedAndDissolve(partner: String) {
        val myPhone = repository.phone ?: ""
        repository.markBidirectionalCompleted(myPhone)
        repository.markBidirectionalCompleted(partner)

        repository.getUser(partner) { user ->
            if (user?.currentPartner == myPhone) {
                repository.updateUserPair(partner, "", "")
                repository.updateUserStatus(partner, "idle")
            }
        }

        repository.updateUserPair(myPhone, "", "")
        repository.updateUserStatus(myPhone, "idle")
    }
    
    private fun markCompleted(partner: String) {
        repository.markBidirectionalCompleted(repository.phone ?: "")
        repository.markBidirectionalCompleted(partner)
    }

    /**
     * Gọi đi ban đầu sau khi được ghép cặp (pairRole = "initiator").
     * KHÔNG hoán đổi pairRole, KHÔNG đánh dấu bidirectionalCompleted.
     * Chỉ thực hiện cuộc gọi đầu tiên và để processFinalizeLogic xử lý recall sau.
     */
    fun triggerInitialCall(phone: String, isSystemActiveProvider: Boolean) {
        Log.i(TAG, "--- THỰC HIỆN GỌI ĐI BAN ĐẦU (INITIAL CALL): $phone ---")

        if (!isSystemActiveProvider) {
            Log.i(TAG, "Initial call aborted: Hệ thống đã tắt.")
            repository.updateUserStatus(repository.phone ?: "", "idle")
            return
        }

        // Không hoán đổi pairRole - đã được set đúng bởi hệ thống ghép cặp (initiator/receiver)
        // Không đánh dấu bidirectionalCompleted - đây là lần gọi đầu tiên, chưa hoàn thành 1 vòng
        // Pass isExplicitCommand = true to bypass system active check
        executeCall(phone, isExplicitCommand = true)
    }

    /**
     * Thực hiện gọi lại (recall) sau khi cuộc gọi đầu tiên kết thúc.
     * Chỉ được gọi bởi scheduleRecall() - KHÔNG gọi trực tiếp từ bên ngoài.
     * Dùng isSystemActiveProvider (real-time lambda) để kiểm tra trạng thái hệ thống,
     * tránh stale boolean race condition.
     */
    fun triggerRecall(phone: String) {
        triggerRecall(phone, 0)
    }

    private fun triggerRecall(phone: String, attempt: Int) {
        Log.i(TAG, "--- THUC HIEN TU DONG GOI LAI: $phone ---")

        // real-time check; retry once to avoid stale listener race
        if (!isSystemActiveProvider()) {
            if (attempt < 1) {
                Log.w(TAG, "Recall check INACTIVE, retry once after 3s.")
                Handler(context.mainLooper).postDelayed({
                    triggerRecall(phone, attempt + 1)
                }, 3000L)
            } else {
                canContinueRecallWhenInactive(phone) { canContinue ->
                    if (canContinue) {
                        Log.w(TAG, "System inactive but still in waiting_recall -> continue.")
                        continueRecallFlow(phone)
                    } else {
                        Log.i(TAG, "Recall aborted: system inactive.")
                        repository.updateUserStatus(repository.phone ?: "", "idle")
                    }
                }
            }
            return
        }

        continueRecallFlow(phone)
    }

    private fun continueRecallFlow(phone: String) {
        val repo = repository
        val myPhone = repo.phone ?: ""

        if (myPhone.isNotEmpty()) {
            repo.updateUserPair(myPhone, phone, "initiator")
            repo.updateUserPair(phone, myPhone, "receiver")
            repo.markBidirectionalCompleted(myPhone)
            repo.markBidirectionalCompleted(phone)
            Log.d(TAG, "Swap pairRole: $myPhone -> initiator, $phone -> receiver (bidirectionalCompleted=true)")
        }

        executeCall(phone)
    }

    private fun canContinueRecallWhenInactive(targetPhone: String, callback: (Boolean) -> Unit) {
        val myPhone = repository.phone ?: ""
        if (myPhone.isEmpty()) {
            callback(false)
            return
        }
        repository.getUser(myPhone, forceRefresh = true) { me ->
            val now = System.currentTimeMillis()
            val stillPaired = me?.currentPartner == targetPhone
            val waitingRecall = me?.status == "waiting_recall"
            val recentWindow = now - (me?.statusTimestamp ?: 0L) < 120000L
            callback(stillPaired && waitingRecall && recentWindow)
        }
    }

    fun executeCall(phone: String, isExplicitCommand: Boolean = false) {
        // Bypass isSystemActiveProvider() check for explicit admin commands
        // For automatic operations, allow recall override when pair is still waiting_recall
        if (!isSystemActiveProvider() && !isExplicitCommand) {
            canContinueRecallWhenInactive(phone) { canContinue ->
                if (canContinue) {
                    Log.w(TAG, "executeCall override: waiting_recall still valid while switch inactive.")
                    performCallIntent(phone)
                } else {
                    Log.i(TAG, "executeCall aborted: system inactive (provider check).")
                    repository.updateUserStatus(repository.phone ?: "", "idle")
                }
            }
            return
        }
        performCallIntent(phone)
    }
    
    private fun performCallIntent(phone: String) {
        try {
            repository.updateUserStatus(repository.phone ?: "", "calling")
            repository.isOutgoingCall = true
            
            // Wake up device before starting background activity
            onWakeUpNeeded?.invoke()
            
            // Invoke callback to service
            onCallStarted?.invoke(phone)
            
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
                val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone"))
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return
            }

            val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$phone"))
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            
            val myIp = getLocalIpAddress()
            repository.sendCallSignal(phone, repository.phone ?: "", myIp)
            
            context.startActivity(intent)
            
        } catch (e: Exception) {
            Log.e(TAG, "Error executing call", e)
        }
    }

    private fun getLocalIpAddress(): String {
         try {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
            val ipInt = wifi.connectionInfo?.ipAddress ?: 0
            if (ipInt == 0) return "0.0.0.0"
            return ((ipInt and 0xff).toString() + "." + ((ipInt shr 8) and 0xff) + "." + ((ipInt shr 16) and 0xff) + "." + ((ipInt shr 24) and 0xff))
        } catch (e: Exception) { return "0.0.0.0" }
    }
}
