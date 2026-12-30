package com.example.call.admin

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.call.AuthRepository
import com.example.call.R
import com.example.call.repository.DataListenerRegistration

class AdminGroupFragment : Fragment() {

    private lateinit var authRepository: AuthRepository
    private lateinit var viewModel: AdminViewModel
    private lateinit var adapter: GroupAdapter
    private var groupsListener: DataListenerRegistration? = null
    private var masterAutoCallListener: DataListenerRegistration? = null
    private var isMasterAutoCallActive = false
    private var allUsers: List<com.example.call.models.User> = emptyList()
    private var currentGroups: List<com.example.call.models.Group> = emptyList()

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_admin_groups, container, false)
        
        authRepository = AuthRepository.getInstance(requireContext())
        viewModel = ViewModelProvider(requireActivity()).get(AdminViewModel::class.java)
        viewModel.startUserListener()

        val groupNameEt = view.findViewById<EditText>(R.id.edit_group_name)
        val createBtn = view.findViewById<Button>(R.id.btn_create_group)
        val rvGroups = view.findViewById<RecyclerView>(R.id.rv_groups)
        val btnMasterAutoCall = view.findViewById<Button>(R.id.btn_master_auto_call)

        createBtn.setOnClickListener {
            val name = groupNameEt.text.toString().trim()
            if (name.isNotEmpty()) {
                authRepository.createGroup(name) { success, error ->
                    if (success) {
                        groupNameEt.setText("")
                    } else {
                        Toast.makeText(context, error ?: "Lỗi", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        adapter = GroupAdapter(
            groups = emptyList(),
            onDeleteGroup = { id ->
                authRepository.deleteGroup(id) { _ -> }
            },
            onGroupClick = { group ->
                val intent = Intent(context, GroupDetailActivity::class.java)
                intent.putExtra("GROUP_ID", group.id)
                intent.putExtra("GROUP_NAME", group.name)
                startActivity(intent)
            }
        )

        rvGroups.layoutManager = LinearLayoutManager(context)
        rvGroups.adapter = adapter

        viewModel.users.observe(viewLifecycleOwner) { users ->
            allUsers = users
            updateAdapterData()
        }

        groupsListener = authRepository.listenAllGroups { groups ->
            currentGroups = groups
            updateAdapterData()
        }

        btnMasterAutoCall.setOnClickListener {
            val shouldEnable = !isMasterAutoCallActive
            viewModel.toggleAllGroupsAutoPairing(shouldEnable)
        }

        masterAutoCallListener = viewModel.listenMasterAutoCall { enabled ->
            val previouslyEnabled = isMasterAutoCallActive
            isMasterAutoCallActive = enabled
            
            if (enabled) {
                com.example.call.TursoClient.enableUIPolling()
                btnMasterAutoCall.text = "Tắt tất cả tự động gọi"
                btnMasterAutoCall.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#FF5252"))
            } else {
                com.example.call.TursoClient.disableUIPolling()
                btnMasterAutoCall.text = "Bật tất cả tự động gọi"
                btnMasterAutoCall.backgroundTintList = null
            }

            // Chỉ gửi lệnh ngắt máy nếu trạng thái chuyển từ BẬT -> TẮT
            if (previouslyEnabled && !enabled) {
                viewModel.hangupAllGlobalCalls()
            }
        }

        // Offline check countdown card for all-groups mode
        val offlineCheckCard = view.findViewById<View>(R.id.offline_check_card_groups)
        val tvCountdownGroups = offlineCheckCard.findViewById<TextView>(R.id.tv_countdown)
        val btnCloseCardGroups = offlineCheckCard.findViewById<View>(R.id.btn_close_card)
        
        btnCloseCardGroups.setOnClickListener {
            viewModel.cancelOfflineCheck()
        }

        viewModel.offlineCheckState.observe(viewLifecycleOwner) { state: OfflineCheckState? ->
            if (state != null && state.scope == "all_groups") {
                offlineCheckCard.visibility = View.VISIBLE
                tvCountdownGroups.text = state.countdown.toString()
            } else {
                offlineCheckCard.visibility = View.GONE
            }
        }

        return view
    }

    private fun updateAdapterData() {
        val memberCounts = mutableMapOf<String, Int>()
        for (group in currentGroups) {
            val count = group.members.count { phone ->
                allUsers.any { it.phone == phone }
            }
            memberCounts[group.id] = count
        }
        adapter.submitList(currentGroups, memberCounts)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        com.example.call.TursoClient.disableUIPolling()
        groupsListener?.remove()
        masterAutoCallListener?.remove()
    }
}
