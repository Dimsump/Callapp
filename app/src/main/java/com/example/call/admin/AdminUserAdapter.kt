package com.example.call.admin

import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.call.AuthRepository
import com.example.call.Constants
import com.example.call.repository.DataListenerRegistration
import com.example.call.R
import com.example.call.models.User

sealed class UserUiModel {
    data class SingleUser(val user: User) : UserUiModel()
    data class PairedUsers(val topUser: User, val bottomUser: User) : UserUiModel()
}

class AdminUserAdapter(
    private val onDelete: (String) -> Unit,
    private val onSettingsChange: (String, Int, Int, Int, Int) -> Unit,
    private val onCallModeChange: (String, String) -> Unit,
    private val repository: AuthRepository
) : ListAdapter<UserUiModel, RecyclerView.ViewHolder>(UserUiModelDiffCallback()) {

    companion object {
        private const val VIEW_TYPE_SINGLE = 0
        private const val VIEW_TYPE_PAIRED = 1
    }

    private var globalAutoEnabled = false
    private var globalNextCheckTs = 0L
    private var masterAutoEnabled = false
    private val groupAutoEnabledStates = mutableMapOf<String, Boolean>()
    private val groupNextCheckTsMap = mutableMapOf<String, Long>()
    private val listeners = mutableListOf<DataListenerRegistration>()

    private val handler = Handler(Looper.getMainLooper())
    private val statusUpdateRunnable = object : Runnable {
        override fun run() {
            if (itemCount > 0) {
                notifyItemRangeChanged(0, itemCount, "TICK")
            }
            handler.postDelayed(this, 1000)
        }
    }
    
    // Keep original list to allow reprocessing
    private var originalUserList: List<User> = emptyList()

    init {
        handler.post(statusUpdateRunnable)
        
        listeners.add(repository.listenGlobalAutoPairingEnabled { enabled ->
            globalAutoEnabled = enabled
        })
        listeners.add(repository.listenGlobalNextPairingCheckTs { ts ->
            globalNextCheckTs = ts
        })
        listeners.add(repository.listenMasterAutoCallEnabled { enabled ->
            masterAutoEnabled = enabled
        })
        listeners.add(repository.listenAllGroups { groups ->
            groups.forEach { g ->
                groupAutoEnabledStates[g.id] = g.autoPairingEnabled
                groupNextCheckTsMap[g.id] = g.nextPairingCheckTs
            }
        })
    }

    class UserUiModelDiffCallback : DiffUtil.ItemCallback<UserUiModel>() {
        override fun areItemsTheSame(oldItem: UserUiModel, newItem: UserUiModel): Boolean {
            return when {
                oldItem is UserUiModel.SingleUser && newItem is UserUiModel.SingleUser -> 
                    oldItem.user.phone == newItem.user.phone
                oldItem is UserUiModel.PairedUsers && newItem is UserUiModel.PairedUsers -> 
                    oldItem.topUser.phone == newItem.topUser.phone && oldItem.bottomUser.phone == newItem.bottomUser.phone
                else -> false
            }
        }

        override fun areContentsTheSame(oldItem: UserUiModel, newItem: UserUiModel): Boolean {
            return oldItem == newItem
        }
    }

    class SingleViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val phoneTv: TextView = view.findViewById(R.id.admin_item_phone)
        val roleTv: TextView = view.findViewById(R.id.admin_item_role)
        val balanceTv: TextView = view.findViewById(R.id.admin_item_balance)
        val statusTv: TextView = view.findViewById(R.id.admin_item_status)
        val editBtn: ImageButton = view.findViewById(R.id.admin_btn_edit)
        val warningBtn: ImageButton = view.findViewById(R.id.admin_btn_warning)
        val deleteBtn: ImageButton = view.findViewById(R.id.admin_btn_delete)
    }
    
    class PairedViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        // Top User
        val topPhoneTv: TextView = view.findViewById(R.id.tv_member_phone_top)
        val topBalanceTv: TextView = view.findViewById(R.id.tv_member_balance_top)
        val topStatusTv: TextView = view.findViewById(R.id.tv_member_status_top)
        val topEditBtn: ImageButton = view.findViewById(R.id.btn_member_edit_top)
        val topWarningBtn: ImageButton = view.findViewById(R.id.btn_member_warning_top)
        val topRemoveBtn: ImageButton = view.findViewById(R.id.btn_remove_member_top)
        
        // Bottom User
        val bottomPhoneTv: TextView = view.findViewById(R.id.tv_member_phone_bottom)
        val bottomBalanceTv: TextView = view.findViewById(R.id.tv_member_balance_bottom)
        val bottomStatusTv: TextView = view.findViewById(R.id.tv_member_status_bottom)
        val bottomEditBtn: ImageButton = view.findViewById(R.id.btn_member_edit_bottom)
        val bottomWarningBtn: ImageButton = view.findViewById(R.id.btn_member_warning_bottom)
        val bottomRemoveBtn: ImageButton = view.findViewById(R.id.btn_remove_member_bottom)
    }

    override fun getItemViewType(position: Int): Int {
        return when (getItem(position)) {
            is UserUiModel.SingleUser -> VIEW_TYPE_SINGLE
            is UserUiModel.PairedUsers -> VIEW_TYPE_PAIRED
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return if (viewType == VIEW_TYPE_PAIRED) {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_paired_users, parent, false)
            PairedViewHolder(view)
        } else {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_admin_user, parent, false)
            SingleViewHolder(view)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains("TICK")) {
            val item = getItem(position)
            if (holder is SingleViewHolder && item is UserUiModel.SingleUser) {
                bindStatus(holder, item.user)
            } else if (holder is PairedViewHolder && item is UserUiModel.PairedUsers) {
                // For paired users binding, reuse helper logic
                bindPairedStatus(holder, item)
            }
        } else {
            onBindViewHolder(holder, position)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is UserUiModel.SingleUser -> bindSingleUser(holder as SingleViewHolder, item.user)
            is UserUiModel.PairedUsers -> bindPairedUsers(holder as PairedViewHolder, item)
        }
    }
    
    private fun bindSingleUser(holder: SingleViewHolder, user: User) {
        holder.phoneTv.text = user.phone
        holder.roleTv.text = "Quyền: ${user.role}"
        
        bindStatus(holder, user)
        
        holder.editBtn.setOnClickListener {
            onSettingsChange(user.phone, user.hangupDelay, user.recallDelay, user.maxHangupDelay, user.maxRecallDelay)
        }

        holder.warningBtn.setOnClickListener {
            showWarningDialog(holder.itemView.context, user)
        }

        holder.deleteBtn.setOnClickListener {
            onDelete(user.phone)
        }
    }
    
    private fun bindPairedUsers(holder: PairedViewHolder, item: UserUiModel.PairedUsers) {
        val top = item.topUser
        val bottom = item.bottomUser
        
        // Top User Binding
        holder.topPhoneTv.text = top.phone
        bindStatusToViews(top, holder.topBalanceTv, holder.topStatusTv, holder.topWarningBtn, holder.itemView.context)
        holder.topEditBtn.setOnClickListener {
            onSettingsChange(top.phone, top.hangupDelay, top.recallDelay, top.maxHangupDelay, top.maxRecallDelay)
        }
        holder.topWarningBtn.setOnClickListener { showWarningDialog(holder.itemView.context, top) }
        holder.topRemoveBtn.setOnClickListener { onDelete(top.phone) } // Maps to 'delete' logic for admin
        
        // Bottom User Binding
        holder.bottomPhoneTv.text = bottom.phone
        bindStatusToViews(bottom, holder.bottomBalanceTv, holder.bottomStatusTv, holder.bottomWarningBtn, holder.itemView.context)
        holder.bottomEditBtn.setOnClickListener {
            onSettingsChange(bottom.phone, bottom.hangupDelay, bottom.recallDelay, bottom.maxHangupDelay, bottom.maxRecallDelay)
        }
        holder.bottomWarningBtn.setOnClickListener { showWarningDialog(holder.itemView.context, bottom) }
        holder.bottomRemoveBtn.setOnClickListener { onDelete(bottom.phone) }
    }
    
    // Helpers
    private fun showWarningDialog(context: android.content.Context, user: User) {
        val (title, message) = if (user.insufficientBalance && !user.alwaysPairZeroBalance) {
            val threshold = Constants.MIN_BALANCE_THRESHOLD
            val formattedThreshold = java.text.NumberFormat.getInstance(java.util.Locale("vi", "VN")).format(threshold)
            "Cảnh báo: Tài khoản số dư thấp" to "Tài khoản ${user.phone} có số dư dưới ${formattedThreshold}đ và đã bị dừng ghép cặp do không đủ số dư.\n\nVui lòng nạp tiền cho tài khoản này."
        } else {
            "Cảnh báo mất kết nối" to "Tài khoản ${user.phone} đã mất kết nối hoặc không phản hồi yêu cầu sẵn sàng ghép cặp. \n\nVui lòng kiểm tra lại ứng dụng trên máy của thành viên này."
        }
        androidx.appcompat.app.AlertDialog.Builder(context)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }
    
    private fun bindStatus(holder: SingleViewHolder, user: User) {
        bindStatusToViews(user, holder.balanceTv, holder.statusTv, holder.warningBtn, holder.itemView.context)
    }
    
    private fun bindPairedStatus(holder: PairedViewHolder, item: UserUiModel.PairedUsers) {
        bindStatusToViews(item.topUser, holder.topBalanceTv, holder.topStatusTv, holder.topWarningBtn, holder.itemView.context)
        bindStatusToViews(item.bottomUser, holder.bottomBalanceTv, holder.bottomStatusTv, holder.bottomWarningBtn, holder.itemView.context)
    }

    private fun bindStatusToViews(user: User, balanceTv: TextView, statusTv: TextView, warningBtn: ImageButton, context: android.content.Context) {
        // Hiển thị số dư tài khoản
        if (user.accountBalance >= 0) {
            balanceTv.visibility = View.VISIBLE
            val formattedBalance = java.text.NumberFormat.getInstance(java.util.Locale("vi", "VN")).format(user.accountBalance)
            var balanceText = "Số dư: ${formattedBalance}đ"
            if (user.alwaysPairZeroBalance) {
                balanceText += " (Ưu tiên ghép cặp)"
            }
            balanceTv.text = balanceText
            if (user.accountBalance < Constants.MIN_BALANCE_THRESHOLD && !user.alwaysPairZeroBalance) {
                balanceTv.setTextColor(context.getColor(android.R.color.holo_red_dark))
            } else {
                // If balance >= threshold OR alwaysPairZeroBalance is true, show as green/normal
                balanceTv.setTextColor(context.getColor(android.R.color.holo_green_dark))
            }
        } else {
            balanceTv.visibility = View.GONE
        }

        when (user.status) {
            "calling" -> {
                statusTv.visibility = View.VISIBLE
                statusTv.text = " Đang gọi..."
                statusTv.setTextColor(context.getColor(android.R.color.holo_blue_dark))
            }
            "receiving" -> {
                statusTv.visibility = View.VISIBLE
                val duration = if (user.statusTimestamp > 0) ((System.currentTimeMillis() - user.statusTimestamp) / 1000) + 1 else 1
                statusTv.text = " Đang nhận cuộc gọi ${duration}s..."
                statusTv.setTextColor(context.getColor(android.R.color.holo_green_dark))
            }
            "idle" -> {
                statusTv.visibility = View.VISIBLE
                val now = System.currentTimeMillis()

                // If recallTimestamp is in the future, prefer showing waiting_recall UI
                if (user.recallTimestamp > now) {
                    val remainingSec = ((user.recallTimestamp - now) / 1000).toInt()
                    statusTv.text = " Chờ gọi lại sau ${remainingSec}s..."
                    statusTv.setTextColor(context.getColor(android.R.color.holo_orange_dark))
                    return
                }

                var countdownText = ""
                
                if (globalAutoEnabled && globalNextCheckTs > now) {
                    val remainingSec = ((globalNextCheckTs - now) / 1000).toInt()
                    countdownText = " (Cặp toàn cục: ${remainingSec}s)"
                } else if (masterAutoEnabled || (user.groupId.isNotEmpty() && groupAutoEnabledStates[user.groupId] == true)) {
                    val nextTs = groupNextCheckTsMap[user.groupId] ?: 0L
                    if (nextTs > now) {
                        val remainingSec = ((nextTs - now) / 1000).toInt()
                        countdownText = " (Cặp nhóm: ${remainingSec}s)"
                    }
                }

                statusTv.text = " Đang rảnh$countdownText"
                statusTv.setTextColor(context.getColor(android.R.color.darker_gray))
            }
            "waiting_recall" -> {
                statusTv.visibility = View.VISIBLE
                val remainingMs = user.recallTimestamp - System.currentTimeMillis()
                if (remainingMs > 0) {
                    val remainingSec = (remainingMs / 1000).toInt()
                    statusTv.text = " Chờ gọi lại sau ${remainingSec}s..."
                    statusTv.setTextColor(context.getColor(android.R.color.holo_orange_dark))
                } else {
                    statusTv.text = " Đang chuẩn bị gọi lại..."
                    statusTv.setTextColor(context.getColor(android.R.color.holo_orange_dark))
                }
            }
            else -> {
                statusTv.visibility = View.GONE
            }
        }
        
        // Show/Hide warning icon based on disconnected or (low balance status AND not alwaysPairZeroBalance)
        val isLowBalance = (user.insufficientBalance || user.accountBalance < Constants.MIN_BALANCE_THRESHOLD) && !user.alwaysPairZeroBalance
        val showWarning = user.disconnected || isLowBalance
        if (showWarning) {
            warningBtn.visibility = View.VISIBLE
            if (isLowBalance) {
                warningBtn.setColorFilter(context.getColor(android.R.color.holo_orange_dark))
            } else { // Must be disconnected
                warningBtn.setColorFilter(context.getColor(android.R.color.holo_red_dark))
            }
        } else {
            warningBtn.visibility = View.GONE
        }
    }

    // Adapter helper to simplify migration
    fun submitListCompat(list: List<User>) {
        originalUserList = list
        val uiList = processUsersToUiModels(list)
        submitList(uiList)
    }
    
    private fun processUsersToUiModels(users: List<User>): List<UserUiModel> {
        val sortedUsers = users.sortedWith(
            compareBy<User> { userPriorityRank(it) }
                .thenBy { it.phone }
        )
        val userMap = sortedUsers.associateBy { it.phone }
        val processed = mutableSetOf<String>()
        val result = mutableListOf<UserUiModel>()
        
        for (user in sortedUsers) {
            if (processed.contains(user.phone)) continue
            
            val partnerPhone = user.currentPartner
            if (partnerPhone.isNotEmpty() && userMap.containsKey(partnerPhone)) {
                val partner = userMap[partnerPhone]!!
                if (!processed.contains(partner.phone)) {
                    // Decide Top/Bottom
                    // Rule: "user gọi đi nằm bên trên" (Caller on top)
                    // If status is "calling", they are top.
                    val isUserCaller = user.status == "calling"
                    val isPartnerCaller = partner.status == "calling"
                    
                    val (top, bottom) = if (isUserCaller) {
                        user to partner
                    } else if (isPartnerCaller) {
                        partner to user
                    } else {
                        // If neither is strictly "calling" (e.g. both idle/connected), maintain reliable order or default
                        // If one is "receiving", the other is likely the caller (even if status isn't "calling" yet?)
                        // If user is "receiving", partner is top.
                        if (user.status == "receiving") {
                            partner to user
                        } else {
                            user to partner
                        }
                    }
                    
                    result.add(UserUiModel.PairedUsers(top, bottom))
                    processed.add(user.phone)
                    processed.add(partner.phone)
                    continue
                }
            }
            
            // Single
            result.add(UserUiModel.SingleUser(user))
            processed.add(user.phone)
        }
        return result
    }

    private fun userPriorityRank(user: User): Int {
        if (user.currentPartner.isNotEmpty()) return 0
        if (user.disconnected) return 3
        if (user.insufficientBalance && !user.alwaysPairZeroBalance) return 2
        return 1
    }
    
    fun cleanup() {
        handler.removeCallbacksAndMessages(null)
        listeners.forEach { it.remove() }
        listeners.clear()
    }
}
