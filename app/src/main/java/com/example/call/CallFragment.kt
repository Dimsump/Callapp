package com.example.call

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class CallFragment : Fragment() {
    private lateinit var myStatusView: TextView

    // New TextViews for user parameters
    private lateinit var tvRoom: TextView
    private lateinit var tvGroup: TextView
    private lateinit var tvCallMode: TextView
    private lateinit var tvHangup: TextView
    private lateinit var tvRecall: TextView
    private lateinit var tvMaxHangup: TextView
    private lateinit var tvMaxRecall: TextView
    private lateinit var tvPartner: TextView
    private lateinit var tvBalance: TextView
    private lateinit var layoutPartner: View
    private lateinit var layoutGroup: View
    private lateinit var layoutMaxHangup: View
    private lateinit var layoutMaxRecall: View
    private lateinit var partnerDivider: View

    private var groupNamesCache: Map<String, String> = emptyMap()

    private lateinit var viewModel: MainViewModel
    private lateinit var authRepository: AuthRepository
    
    private val handler = Handler(Looper.getMainLooper())
    private val statusUpdateRunnable = object : Runnable {
        override fun run() {
            updateMyStatus()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_call, container, false)
        
        viewModel = ViewModelProvider(requireActivity()).get(MainViewModel::class.java)
        authRepository = AuthRepository.getInstance(requireContext())
        myStatusView = view.findViewById(R.id.my_status)

        tvRoom = view.findViewById(R.id.tv_user_room)
        tvGroup = view.findViewById(R.id.tv_user_group)
        tvCallMode = view.findViewById(R.id.tv_user_call_mode)
        tvHangup = view.findViewById(R.id.tv_user_hangup)
        tvRecall = view.findViewById(R.id.tv_user_recall)
        tvMaxHangup = view.findViewById(R.id.tv_user_max_hangup)
        tvMaxRecall = view.findViewById(R.id.tv_user_max_recall)
        tvPartner = view.findViewById(R.id.tv_user_partner)
        tvBalance = view.findViewById(R.id.tv_user_balance)
        layoutPartner = view.findViewById(R.id.layout_partner_container)
        layoutGroup = view.findViewById(R.id.layout_user_group)
        layoutMaxHangup = view.findViewById(R.id.layout_max_hangup)
        layoutMaxRecall = view.findViewById(R.id.layout_max_recall)
        partnerDivider = view.findViewById(R.id.partner_divider)

        fetchGroups()

        
        handler.post(statusUpdateRunnable)

        return view
    }
    
    private fun updateMyStatus() {
        val myPhone = authRepository.phone ?: return
        authRepository.getUser(myPhone) { user ->
            if (user == null) return@getUser
            
            when (user.status) {
                "calling" -> {
                    myStatusView.visibility = View.VISIBLE
                    myStatusView.text = " Đang gọi..."
                    myStatusView.setTextColor(requireContext().getColor(android.R.color.holo_blue_dark))
                }
                "receiving" -> {
                    myStatusView.visibility = View.VISIBLE
                    myStatusView.text = " Đang nhận cuộc gọi..."
                    myStatusView.setTextColor(requireContext().getColor(android.R.color.holo_green_dark))
                }
                "idle" -> {
                    myStatusView.visibility = View.VISIBLE
                    myStatusView.text = " Đang rảnh"
                    myStatusView.setTextColor(requireContext().getColor(android.R.color.darker_gray))
                }
                "waiting_recall" -> {
                    myStatusView.visibility = View.VISIBLE
                    val remainingMs = user.recallTimestamp - System.currentTimeMillis()
                    if (remainingMs > 0) {
                        val remainingSec = (remainingMs / 1000).toInt()
                        myStatusView.text = " Chờ gọi lại sau ${remainingSec}s..."
                        myStatusView.setTextColor(requireContext().getColor(android.R.color.holo_orange_dark))
                    } else {
                        myStatusView.text = " Đang chuẩn bị gọi lại..."
                        myStatusView.setTextColor(requireContext().getColor(android.R.color.holo_orange_dark))
                    }
                }
                else -> {
                    myStatusView.visibility = View.GONE
                }
            }

            // Update user parameters UI according to the new card design
            tvRoom.text = user.roomCode
            tvBalance.text = if (user.accountBalance < 0) "---" else "${user.accountBalance} VNĐ"
            tvCallMode.text = getCallModeLabel(user.callMode)
            tvHangup.text = "${user.hangupDelay}s"
            tvRecall.text = "${user.recallDelay}s"

            if (user.groupId.isNotEmpty()) {
                layoutGroup.visibility = View.VISIBLE
                val groupName = groupNamesCache[user.groupId] ?: user.groupId
                tvGroup.text = groupName
                
                if (!groupNamesCache.containsKey(user.groupId)) {
                    fetchGroups()
                }
            } else {
                layoutGroup.visibility = View.GONE
            }

            if (user.maxHangupDelay > 0) {
                layoutMaxHangup.visibility = View.VISIBLE
                tvMaxHangup.text = "${user.maxHangupDelay}s"
            } else {
                layoutMaxHangup.visibility = View.GONE
            }

            if (user.maxRecallDelay > 0) {
                layoutMaxRecall.visibility = View.VISIBLE
                tvMaxRecall.text = "${user.maxRecallDelay}s"
            } else {
                layoutMaxRecall.visibility = View.GONE
            }

            if (user.currentPartner.isNotEmpty()) {
                partnerDivider.visibility = View.VISIBLE
                layoutPartner.visibility = View.VISIBLE
                tvPartner.text = user.currentPartner
            } else {
                partnerDivider.visibility = View.GONE
                layoutPartner.visibility = View.GONE
            }
        }
    }

    private fun formatLabelValue(label: String, value: String): android.text.SpannableStringBuilder {
        val ssb = android.text.SpannableStringBuilder("$label: $value")
        ssb.setSpan(
            android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
            label.length + 2,
            ssb.length,
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        return ssb
    }

    private fun getCallModeLabel(mode: String): String {
        return when (mode) {
            Constants.CALL_MODE_BIDIRECTIONAL -> "Hai chiều"
            Constants.CALL_MODE_CALL_ONLY -> "Chỉ gọi"
            Constants.CALL_MODE_RECEIVE_ONLY -> "Chỉ nghe"
            else -> mode
        }
    }

    private fun fetchGroups() {
        authRepository.getAllGroups { groups ->
            groupNamesCache = groups.associate { it.id to it.name }
        }
    }
    
    override fun onDestroyView() {
        super.onDestroyView()
        handler.removeCallbacks(statusUpdateRunnable)
    }
}
