package com.example.call.admin

import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.call.AuthRepository
import com.example.call.repository.DataListenerRegistration
import com.example.call.R
import com.example.call.models.User
import com.example.call.Constants

class MemberAdapter(
    // Removed direct members list in constructor, using internal list
    private val groupId: String,
    private val repository: AuthRepository,
    private val onRemoveMember: (String) -> Unit,
    private val onUpdateDelay: (String, Int, Int, Int, Int) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var items: List<UserUiModel> = emptyList()

    companion object {
        private const val VIEW_TYPE_SINGLE = 0
        private const val VIEW_TYPE_PAIRED = 1
    }

    private var globalAutoEnabled = false
    private var groupAutoEnabled = false
    private var globalNextCheckTs = 0L
    private var groupNextCheckTs = 0L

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
    
    init {
        handler.post(statusUpdateRunnable)
        
        listeners.add(repository.listenGlobalAutoPairingEnabled { enabled ->
            globalAutoEnabled = enabled
        })
        listeners.add(repository.listenGlobalNextPairingCheckTs { ts ->
            globalNextCheckTs = ts
        })
        if (groupId.isNotEmpty()) {
            listeners.add(repository.listenGroupAutoPairingEnabled(groupId) { enabled ->
                groupAutoEnabled = enabled
            })
            listeners.add(repository.listenGroupNextPairingCheckTs(groupId) { ts ->
                groupNextCheckTs = ts
            })
        }
    }

    class SingleViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val phoneTv: TextView = view.findViewById(R.id.tv_member_phone)
        val balanceTv: TextView = view.findViewById(R.id.tv_member_balance)
        val statusTv: TextView = view.findViewById(R.id.tv_member_status)
        val editBtn: ImageButton = view.findViewById(R.id.btn_member_edit)
        val warningBtn: ImageButton = view.findViewById(R.id.btn_member_warning)
        val removeBtn: ImageButton = view.findViewById(R.id.btn_remove_member)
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
        return when (items[position]) {
            is UserUiModel.SingleUser -> VIEW_TYPE_SINGLE
            is UserUiModel.PairedUsers -> VIEW_TYPE_PAIRED
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
         return if (viewType == VIEW_TYPE_PAIRED) {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_paired_users, parent, false)
            PairedViewHolder(view)
        } else {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_member, parent, false)
            SingleViewHolder(view)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains("TICK")) {
            val item = items[position]
            if (holder is SingleViewHolder && item is UserUiModel.SingleUser) {
                bindStatus(holder, item.user)
            } else if (holder is PairedViewHolder && item is UserUiModel.PairedUsers) {
                bindPairedStatus(holder, item)
            }
        } else {
            onBindViewHolder(holder, position)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is UserUiModel.SingleUser -> bindSingleUser(holder as SingleViewHolder, item.user)
            is UserUiModel.PairedUsers -> bindPairedUsers(holder as PairedViewHolder, item)
        }
    }
    
    private fun bindSingleUser(holder: SingleViewHolder, user: User) {
        holder.phoneTv.text = user.phone
        bindStatus(holder, user)
        holder.editBtn.setOnClickListener {
            onUpdateDelay(user.phone, user.hangupDelay, user.recallDelay, user.maxHangupDelay, user.maxRecallDelay)
        }
        holder.warningBtn.setOnClickListener { showWarningDialog(holder.itemView.context, user) }
        holder.removeBtn.setOnClickListener { onRemoveMember(user.phone) }
    }
    
    private fun bindPairedUsers(holder: PairedViewHolder, item: UserUiModel.PairedUsers) {
        val top = item.topUser
        val bottom = item.bottomUser
        
        // Top
        holder.topPhoneTv.text = top.phone
        bindStatusToViews(top, holder.topBalanceTv, holder.topStatusTv, holder.topWarningBtn, holder.itemView.context)
        holder.topEditBtn.setOnClickListener {
            onUpdateDelay(top.phone, top.hangupDelay, top.recallDelay, top.maxHangupDelay, top.maxRecallDelay)
        }
        holder.topWarningBtn.setOnClickListener { showWarningDialog(holder.itemView.context, top) }
        holder.topRemoveBtn.setOnClickListener { onRemoveMember(top.phone) }
        
        // Bottom
        holder.bottomPhoneTv.text = bottom.phone
        bindStatusToViews(bottom, holder.bottomBalanceTv, holder.bottomStatusTv, holder.bottomWarningBtn, holder.itemView.context)
        holder.bottomEditBtn.setOnClickListener {
            onUpdateDelay(bottom.phone, bottom.hangupDelay, bottom.recallDelay, bottom.maxHangupDelay, bottom.maxRecallDelay)
        }
        holder.bottomWarningBtn.setOnClickListener { showWarningDialog(holder.itemView.context, bottom) }
        holder.bottomRemoveBtn.setOnClickListener { onRemoveMember(bottom.phone) }
    }
    
    private fun showWarningDialog(context: android.content.Context, user: User) {
        val (title, message) = if (user.insufficientBalance || user.accountBalance < Constants.MIN_BALANCE_THRESHOLD) {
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
                } else if (groupAutoEnabled && groupNextCheckTs > now) {
                    val remainingSec = ((groupNextCheckTs - now) / 1000).toInt()
                    countdownText = " (Cặp nhóm: ${remainingSec}s)"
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

        val isLowBalance = (user.insufficientBalance || user.accountBalance < Constants.MIN_BALANCE_THRESHOLD) && !user.alwaysPairZeroBalance
        val hasWarning = user.disconnected || isLowBalance
        if (hasWarning) {
            warningBtn.visibility = View.VISIBLE
            if (isLowBalance) {
                warningBtn.setColorFilter(context.getColor(android.R.color.holo_orange_dark))
            } else {
                warningBtn.setColorFilter(context.getColor(android.R.color.holo_red_dark))
            }
        } else {
            warningBtn.visibility = View.GONE
        }
    }

    override fun getItemCount() = items.size

    fun submitList(newList: List<User>) {
        items = processUsersToUiModels(newList)
        notifyDataSetChanged()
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
                    val isUserCaller = user.status == "calling"
                    val isPartnerCaller = partner.status == "calling"
                    
                    val (top, bottom) = if (isUserCaller) {
                        user to partner
                    } else if (isPartnerCaller) {
                        partner to user
                    } else {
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
        handler.removeCallbacks(statusUpdateRunnable)
        listeners.forEach { it.remove() }
        listeners.clear()
    }
}
