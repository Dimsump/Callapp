package com.example.call.admin

import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.call.AuthRepository
import com.example.call.models.User
import com.example.call.R
import com.example.call.repository.DataListenerRegistration

class AdminUserFragment : Fragment() {

    private lateinit var authRepository: AuthRepository
    private lateinit var viewModel: AdminViewModel
    private lateinit var adapter: AdminUserAdapter
    private var usersListener: DataListenerRegistration? = null
    private var globalAutoPairingListener: DataListenerRegistration? = null
    private var isGlobalAutoPairingActive = false

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_admin_users, container, false)
        
        authRepository = AuthRepository.getInstance(requireContext())
        viewModel = ViewModelProvider(requireActivity()).get(AdminViewModel::class.java)

        val userList = view.findViewById<RecyclerView>(R.id.admin_user_list)
        val btnGlobalAutoPairing = view.findViewById<Button>(R.id.btn_global_auto_pairing)
        val spinnerFilter = view.findViewById<android.widget.Spinner>(R.id.spinner_user_filter)

        // Filter state and full list cache
        var allUsersCache: List<User> = emptyList()
        var currentFilterKey: String = "user" // default to 'user' per requirement

        fun showEditDialog(user: User) {
            val dialog = EditUserDialog.newInstance(
                user.phone,
                user.hangupDelay,
                user.recallDelay,
                user.maxHangupDelay,
                user.maxRecallDelay,
                user.callMode,
                user.role == "user",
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
                    viewModel.updateUserSettings(phone, hangupDelay, recallDelay, maxHangup, maxRecall, alwaysPair)
                    if (callMode != null) {
                        viewModel.updateCallMode(phone, callMode)
                    }
                }
            })
            dialog.show(childFragmentManager, "EditUserDialog")
        }

        adapter = AdminUserAdapter(
            onDelete = { phone -> viewModel.deleteUser(phone) },
            onSettingsChange = { phone, _, _, _, _ -> 
                // Tìm user từ cache để lấy đầy đủ thông tin
                allUsersCache.find { it.phone == phone }?.let { showEditDialog(it) }
            },
            onCallModeChange = { _, _ -> /* Không dùng nữa vì đã gộp vào dialog */ },
            repository = authRepository
        )

        // Setup spinner for filtering
        val filterOptions = listOf("Tất cả", "user", "admin")
        val spinnerAdapter = android.widget.ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, filterOptions)
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerFilter.adapter = spinnerAdapter
        // Default to 'user' (index may be 1)
        spinnerFilter.setSelection(filterOptions.indexOf("user").coerceAtLeast(0))

        fun applyFilter() {
            val filtered = if (currentFilterKey == "*") {
                allUsersCache
            } else {
                allUsersCache.filter { it.role.trim().lowercase() == currentFilterKey }
            }
            adapter.submitListCompat(filtered)
        }

        fun updateButtonState() {
            if (currentFilterKey == "admin") {
                btnGlobalAutoPairing.text = "Thêm tài khoản"
                btnGlobalAutoPairing.backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#4CAF50"))
                btnGlobalAutoPairing.setOnClickListener {
                    val dialog = AddUserDialog.newInstance()
                    dialog.setListener(object : AddUserDialog.AddUserListener {
                        override fun onUserAdded(phone: String, role: String) {
                            viewModel.registerUser(phone, role)
                        }
                    })
                    dialog.show(childFragmentManager, "AddUserDialog")
                }
            } else {
                btnGlobalAutoPairing.setOnClickListener {
                    viewModel.toggleGlobalAutoPairing(!isGlobalAutoPairingActive)
                }
                if (isGlobalAutoPairingActive) {
                    btnGlobalAutoPairing.text = "Tắt Tự động gọi"
                    btnGlobalAutoPairing.backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#FF5252"))
                } else {
                    btnGlobalAutoPairing.text = "Bật Tự động gọi"
                    btnGlobalAutoPairing.backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#0077ff"))
                }
            }
        }

        spinnerFilter.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                val selected = filterOptions.getOrNull(position) ?: "user"
                currentFilterKey = if (selected == "Tất cả") "*" else selected.trim().lowercase()
                applyFilter()
                updateButtonState()
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }



        userList.layoutManager = LinearLayoutManager(context)
        userList.adapter = adapter

        usersListener = run {
            val adminRoomCode = authRepository.roomCode
            if (adminRoomCode.isNotEmpty()) {
                authRepository.listenUsersByRoomCode(adminRoomCode) { users ->
                    allUsersCache = users
                    val current = try { (spinnerFilter.selectedItem as? String) ?: "user" } catch (e: Exception) { "user" }
                    val currentKey = if (current == "Tất cả") "*" else current.trim().lowercase()
                    val filtered = if (currentKey == "*") allUsersCache else allUsersCache.filter { it.role.trim().lowercase() == currentKey }
                    adapter.submitListCompat(filtered)
                }
            } else {
                authRepository.listenAllUsers { users ->
                    allUsersCache = users
                    val current = try { (spinnerFilter.selectedItem as? String) ?: "user" } catch (e: Exception) { "user" }
                    val currentKey = if (current == "Tất cả") "*" else current.trim().lowercase()
                    val filtered = if (currentKey == "*") allUsersCache else allUsersCache.filter { it.role.trim().lowercase() == currentKey }
                    adapter.submitListCompat(filtered)
                }
            }
        }

        globalAutoPairingListener = viewModel.listenGlobalAutoPairing { enabled ->
            isGlobalAutoPairingActive = enabled
            if (currentFilterKey != "admin") {
                // Keep rounded background and apply tint so shape is preserved
                btnGlobalAutoPairing.setBackgroundResource(R.drawable.premium_button)
                if (enabled) {
                    btnGlobalAutoPairing.text = "Tắt Tự động gọi"
                    btnGlobalAutoPairing.backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#FF5252"))
                    btnGlobalAutoPairing.setTextColor(android.graphics.Color.WHITE)
                    viewModel.startGlobalAutoPairingWatcher()
                } else {
                    btnGlobalAutoPairing.text = "Bật Tự động gọi"
                    btnGlobalAutoPairing.backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#0077ff"))
                    btnGlobalAutoPairing.setTextColor(android.graphics.Color.WHITE)
                    viewModel.stopGlobalAutoPairingWatcher()
                }
            } else {
                if (enabled) viewModel.startGlobalAutoPairingWatcher() else viewModel.stopGlobalAutoPairingWatcher()
            }
        }

        // Offline check countdown card
        val offlineCheckCard = view.findViewById<View>(R.id.offline_check_card_users)
        val tvCountdownUsers = offlineCheckCard.findViewById<TextView>(R.id.tv_countdown)
        val btnCloseCardUsers = offlineCheckCard.findViewById<View>(R.id.btn_close_card)
        
        btnCloseCardUsers.setOnClickListener {
            viewModel.cancelOfflineCheck()
        }
        
        viewModel.offlineCheckState.observe(viewLifecycleOwner) { state: OfflineCheckState? ->
            if (state != null && state.scope == "global") {
                offlineCheckCard.visibility = View.VISIBLE
                tvCountdownUsers.text = state.countdown.toString()
            } else {
                offlineCheckCard.visibility = View.GONE
            }
        }

        return view
    }

    override fun onDestroyView() {
        super.onDestroyView()
        adapter.cleanup()
        usersListener?.remove()
        globalAutoPairingListener?.remove()
    }


}
