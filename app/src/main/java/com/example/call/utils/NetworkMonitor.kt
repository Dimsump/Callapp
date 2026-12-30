package com.example.call.utils

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.util.Log

class NetworkMonitor(context: Context) {
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    interface NetworkListener {
        fun onNetworkAvailable()
        fun onNetworkLost()
    }

    private var listener: NetworkListener? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val TAG = "NetworkMonitor"

    // Grace period: 30 giây trước khi báo mất mạng
    private var networkLostTime: Long = 0L
    private val GRACE_PERIOD_MS = 30000L // 30 giây
    private var graceTimerRunnable: Runnable? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            Log.d(TAG, "Network available")
            checkCurrentNetwork()
        }

        override fun onLost(network: Network) {
            Log.d(TAG, "Network lost")
            checkCurrentNetwork()
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            Log.d(TAG, "Capabilities changed")
            checkCurrentNetwork()
        }
    }

    fun isNetworkAvailable(): Boolean {
        val activeNetwork = connectivityManager.activeNetwork
        val capabilities = connectivityManager.getNetworkCapabilities(activeNetwork)
        return capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    private fun checkCurrentNetwork() {
        val hasInternet = isNetworkAvailable()
        
        mainHandler.post {
            if (hasInternet) {
                // Mạng available - xóa timer nếu có
                networkLostTime = 0L
                graceTimerRunnable?.let { mainHandler.removeCallbacks(it) }
                graceTimerRunnable = null
                Log.d(TAG, "Network is available")
                listener?.onNetworkAvailable()
            } else {
                // Mạng mất - khởi động grace period
                if (networkLostTime == 0L) {
                    networkLostTime = System.currentTimeMillis()
                    Log.d(TAG, "Starting grace period (30s)")
                    
                    // Sẽ gọi onNetworkLost sau 30 giây nếu mạng vẫn không khôi phục
                    graceTimerRunnable = Runnable {
                        Log.d(TAG, "Grace period exceeded - notifying network lost")
                        listener?.onNetworkLost()
                    }
                    mainHandler.postDelayed(graceTimerRunnable!!, GRACE_PERIOD_MS)
                }
            }
        }
    }

    fun setListener(listener: NetworkListener) {
        this.listener = listener
    }

    fun startMonitoring() {
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        connectivityManager.registerNetworkCallback(request, networkCallback)
        
        // Initial check
        checkCurrentNetwork()
    }

    fun stopMonitoring() {
        connectivityManager.unregisterNetworkCallback(networkCallback)
        graceTimerRunnable?.let { mainHandler.removeCallbacks(it) }
    }
}
