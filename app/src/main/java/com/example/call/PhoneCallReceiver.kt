package com.example.call

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import android.util.Log

class PhoneCallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == TelephonyManager.ACTION_PHONE_STATE_CHANGED) {
            val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE)
            val incomingNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)

            Log.d("PhoneCallReceiver", "Phone state changed: $state, number: $incomingNumber")

            if (state == TelephonyManager.EXTRA_STATE_RINGING) {
                Log.i("PhoneCallReceiver", "Phone RINGING: $incomingNumber. Waiting signal from DB...")
                // Note: Status will be updated to "calling"/"receiving" by AutoAnswerHandler 
                // AFTER the answer button is actually pressed, not when phone rings.
                // This prevents setting status too early before user confirms the call.

                val startedIntent = Intent("com.example.call.ACTION_CALL_STARTED")
                startedIntent.setPackage(context.packageName)
                context.sendBroadcast(startedIntent)
            } else if (state == TelephonyManager.EXTRA_STATE_OFFHOOK) {
                Log.i("PhoneCallReceiver", "Phone OFFHOOK")
                try {
                    val repo = AuthRepository.getInstance(context)
                    val myPhone = repo.phone
                    if (!myPhone.isNullOrEmpty()) {
                        val now = System.currentTimeMillis()
                        val pendingFrom = repo.getPendingCallFrom()
                        val pendingTs = repo.getPendingCallTs()
                        val hasFreshPending = !pendingFrom.isNullOrEmpty() && pendingTs > now

                        repo.getUser(myPhone, forceRefresh = true) { me ->
                            val receiverInPair = me?.pairRole == "receiver" && !me.currentPartner.isNullOrEmpty()
                            val shouldMarkReceiving = hasFreshPending || receiverInPair
                            if (shouldMarkReceiving) {
                                if (repo.isOutgoingCall) {
                                    // Fix stale flag from previous call leg.
                                    repo.isOutgoingCall = false
                                    Log.w("PhoneCallReceiver", "OFFHOOK incoming-like call but isOutgoingCall=true -> forced false")
                                }
                                if (me?.status != "receiving") {
                                    repo.updateUserStatus(myPhone, "receiving")
                                    Log.i("PhoneCallReceiver", "OFFHOOK auto-call incoming -> status=receiving")
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w("PhoneCallReceiver", "Failed forcing receiving status on OFFHOOK", e)
                }

                val startedIntent = Intent("com.example.call.ACTION_CALL_STARTED")
                startedIntent.setPackage(context.packageName)
                context.sendBroadcast(startedIntent)
            } else if (state == TelephonyManager.EXTRA_STATE_IDLE) {
                Log.i("PhoneCallReceiver", "Phone IDLE: Stop AudioStreamService and notify service")
                val stopIntent = Intent(context, AudioStreamService::class.java)
                context.stopService(stopIntent)

                val endedIntent = Intent("com.example.call.ACTION_CALL_ENDED")
                endedIntent.putExtra("LAST_NUMBER", incomingNumber)
                endedIntent.setPackage(context.packageName)
                context.sendBroadcast(endedIntent)
            }
        }
    }
}
