package com.example.call

import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.call.utils.NetworkMonitor

open class BaseActivity : AppCompatActivity() {
    private lateinit var networkMonitor: NetworkMonitor
    private var noInternetDialog: AlertDialog? = null
    private val TAG = "BaseActivity"

    private val networkReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action == Constants.ACTION_NETWORK_LOST_IMMEDIATE) {
                Log.d(TAG, "Network lost immediate - showing dialog")
                showNoInternetDialog()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // Register immediate receiver
        val filter = android.content.IntentFilter(Constants.ACTION_NETWORK_LOST_IMMEDIATE)
        registerReceiver(networkReceiver, filter)

        networkMonitor = NetworkMonitor(this)
        networkMonitor.setListener(object : NetworkMonitor.NetworkListener {
            override fun onNetworkAvailable() {
                Log.d(TAG, "Network available - exiting offline mode")
                val repo = AuthRepository.getInstance(this@BaseActivity)
                repo.setOfflineMode(false)
                hideNoInternetDialog()
            }

            override fun onNetworkLost() {
                // Now we show it immediately if not already showing, 
                // but NetworkMonitor still has its grace period for general state changes.
                Log.d(TAG, "Network lost - entering offline mode")
                val repo = AuthRepository.getInstance(this@BaseActivity)
                repo.setOfflineMode(true)
                showNoInternetDialog()
            }
        })
    }

    override fun onResume() {
        super.onResume()
        networkMonitor.startMonitoring()
    }

    override fun onPause() {
        super.onPause()
        networkMonitor.stopMonitoring()
    }

    private fun showNoInternetDialog() {
        if (isFinishing || isDestroyed) return
        if (noInternetDialog?.isShowing == true) return
        
        noInternetDialog = AlertDialog.Builder(this)
            .setTitle("Mất kết nối Internet")
            .setMessage("Ứng dụng vẫn hoạt động trong chế độ offline. Vui lòng kiểm tra kết nối mạng của bạn.")
            .setCancelable(true)
            .setIcon(android.R.drawable.ic_dialog_info)
            .setPositiveButton("OK") { dialog, _ -> dialog.dismiss() }
            .create()
        noInternetDialog?.show()
    }

    private fun hideNoInternetDialog() {
        noInternetDialog?.dismiss()
        noInternetDialog = null
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(networkReceiver)
        } catch (e: Exception) {
            // Ignore
        }
        hideNoInternetDialog()
    }
}
