package com.example.call.admin

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.call.BaseActivity
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.call.AuthRepository
import com.example.call.models.User
import com.example.call.Constants
import com.example.call.R
import com.example.call.repository.DataListenerRegistration

class GroupDetailActivity : BaseActivity() {

    private lateinit var authRepository: AuthRepository
    private lateinit var adapter: MemberAdapter
    private lateinit var availableAdapter: AvailableUserAdapter
    private lateinit var viewModel: AdminViewModel
    private lateinit var groupId: String
    private lateinit var groupName: String
    private lateinit var memberCountTv: TextView
    private var allUserRoleUsers: List<User> = emptyList()
    private var groupsListener: DataListenerRegistration? = null
    private var usersListener: DataListenerRegistration? = null
    private var autoPairingListener: DataListenerRegistration? = null
    private var isAutoPairingEnabled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_group_detail)

        authRepository = AuthRepository.getInstance(this)
        viewModel = ViewModelProvider(this).get(AdminViewModel::class.java)

        groupId = intent.getStringExtra("GROUP_ID") ?: ""
        groupName = intent.getStringExtra("GROUP_NAME") ?: "Chi tiết nhóm"

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayShowTitleEnabled(false)
        toolbar.setNavigationOnClickListener { finish() }

        findViewById<TextView>(R.id.tv_toolbar_title).text = groupName

        memberCountTv = findViewById(R.id.tv_member_count_detail)
        val phoneEt = findViewById<EditText>(R.id.edit_member_phone)
        val addBtn = findViewById<Button>(R.id.btn_add_member)
        val rvMembers = findViewById<RecyclerView>(R.id.rv_members)
        val rvAvailable = findViewById<RecyclerView>(R.id.rv_available_users)

        fun showEditDialog(user: User) {
            val dialog = EditUserDialog.newInstance(
                user.phone,
                user.hangupDelay,
                user.recallDelay,
                user.maxHangupDelay,
                user.maxRecallDelay,
                user.callMode,
                true, // Members are always "user" role
                user.alwaysPairZeroBalance
            )
            dialog.setListener(object : EditUserDialog.EditUserListener {
                override fun onUserUpdated(
                    phone: String,
                    hangupDelay: Int,
                    recallDelay: Int,
                    maxHangup: Int,
                    maxRecall: Int,
                    callMode: String?,
                    alwaysPair: Boolean
                ) {
                    authRepository.updateUserHangupDelay(phone, hangupDelay) { hSuccess ->
                        authRepository.updateUserRecallDelay(phone, recallDelay) { rSuccess ->
                            authRepository.updateUserMaxHangupDelay(phone, maxHangup) { mSuccess ->
                                authRepository.updateUserMaxRecallDelay(phone, maxRecall) { mrSuccess ->
                                    authRepository.updateUserAlwaysPairZeroBalance(phone, alwaysPair) { aSuccess ->
                                        if (callMode != null) {
                                            viewModel.updateCallMode(phone, callMode)
                                        }
                                        if (hSuccess && rSuccess && mSuccess && mrSuccess && aSuccess) {
                                            Toast.makeText(this@GroupDetailActivity, "Đã lưu cài đặt cho $phone", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            })
            dialog.show(supportFragmentManager, "EditUserDialog")
        }

        adapter = MemberAdapter(

            groupId = groupId,
            repository = authRepository,
            onRemoveMember = { phone ->
                authRepository.removeUserFromGroup(phone, groupId) { _ ->
                    // Auto-updated by listener
                }
            },
            onUpdateDelay = { phone, _, _, _, _ ->
                allUserRoleUsers.find { it.phone == phone }?.let { showEditDialog(it) }
            }
        )

        rvMembers.layoutManager = LinearLayoutManager(this)
        rvMembers.adapter = adapter

        availableAdapter = AvailableUserAdapter(emptyList()) { user ->
            phoneEt.setText(user.phone)
            rvAvailable.visibility = View.GONE
        }
        rvAvailable.layoutManager = LinearLayoutManager(this)
        rvAvailable.adapter = availableAdapter

        phoneEt.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val filter = s.toString().trim()
                if (filter.isEmpty()) {
                    rvAvailable.visibility = View.GONE
                } else {
                        // Only show users who are not already in a group
                        val filtered = allUserRoleUsers.filter { it.phone.contains(filter) && it.groupId.isEmpty() }
                    availableAdapter.submitList(filtered)
                    rvAvailable.visibility = if (filtered.isNotEmpty()) View.VISIBLE else View.GONE
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        addBtn.setOnClickListener {
            val phone = phoneEt.text.toString().trim()
            if (phone.isNotEmpty()) {
                // Check if this phone already belongs to a different group
                val existing = allUserRoleUsers.find { it.phone == phone }
                if (existing == null) {
                    Toast.makeText(this, "Số điện thoại không tồn tại", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                    val existingGroup = existing.groupId
                    if (existingGroup.isNotEmpty() && existingGroup != groupId) {
                        Toast.makeText(this, "Thành viên đã thuộc nhóm khác", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    if (existingGroup == groupId) {
                        Toast.makeText(this, "Thành viên đã có trong nhóm", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }

                authRepository.addUserToGroup(phone, groupId) { success, error ->
                    if (success) {
                        phoneEt.setText("")
                        rvAvailable.visibility = View.GONE
                    } else {
                        Toast.makeText(this, error ?: "Lỗi", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        val autoPairingBtn = findViewById<Button>(R.id.btn_auto_pairing)
        autoPairingBtn.setOnClickListener {
            viewModel.toggleGroupAutoPairing(groupId, !isAutoPairingEnabled)
        }

        autoPairingListener = authRepository.listenGroupAutoPairingEnabled(groupId) { enabled ->
            val previouslyEnabled = isAutoPairingEnabled
            isAutoPairingEnabled = enabled
            if (enabled) {
                com.example.call.TursoClient.enableUIPolling()
                autoPairingBtn.text = "Tắt tự động gọi"
                autoPairingBtn.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#FF5252"))
            } else {
                com.example.call.TursoClient.disableUIPolling()
                autoPairingBtn.text = "Bật tự động gọi"
                autoPairingBtn.backgroundTintList = null // Reset to default
                if (previouslyEnabled) {
                    viewModel.hangupAllGroupCalls(groupId)
                }
            }
        }

        // Offline check countdown card for group-specific mode
        val offlineCheckCard = findViewById<View>(R.id.offline_check_card_group_detail)
        val tvCountdownGroup = offlineCheckCard.findViewById<TextView>(R.id.tv_countdown)
        val btnCloseCardGroup = offlineCheckCard.findViewById<View>(R.id.btn_close_card)
        
        btnCloseCardGroup.setOnClickListener {
            viewModel.cancelOfflineCheck()
        }

        viewModel.offlineCheckState.observe(this) { state: OfflineCheckState? ->
            if (state != null && state.scope == "group" && state.groupId.trim() == groupId.trim()) {
                offlineCheckCard.visibility = View.VISIBLE
                tvCountdownGroup.text = state.countdown.toString()
            } else {
                offlineCheckCard.visibility = View.GONE
            }
        }



        viewModel.operationStatus.observe(this) { status ->
            Toast.makeText(this, status, Toast.LENGTH_SHORT).show()
        }

        groupsListener = authRepository.listenAllGroups { groups ->
            val group = groups.find { it.id == groupId }
            group?.let { g ->
                val memberUsers = g.members.mapNotNull { phone ->
                    // Tìm user object tương ứng với phone trong danh sách tổng
                    allUserRoleUsers.find { it.phone == phone }
                }
                adapter.submitList(memberUsers)
                memberCountTv.text = "Danh sách thành viên (${memberUsers.size}/10)"
            }
        }

        usersListener = authRepository.listenAllUsers { users ->
            allUserRoleUsers = users.filter { it.role == "user" }
            // Khi danh sách user thay đổi, cần cập nhật lại adapter để hiển thị đúng hangup_delay
            refreshMemberUI()
        }
    }

    private fun refreshMemberUI() {
        authRepository.getAllGroups { groups ->
            val group = groups.find { it.id == groupId }
            group?.let { g ->
                val memberUsers = g.members.mapNotNull { phone ->
                    allUserRoleUsers.find { it.phone == phone }
                }
                adapter.submitList(memberUsers)
                memberCountTv.text = "Danh sách thành viên (${memberUsers.size}/10)"
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        com.example.call.TursoClient.disableUIPolling()
        adapter.cleanup()
        groupsListener?.remove()
        usersListener?.remove()
        autoPairingListener?.remove()
    }
}
