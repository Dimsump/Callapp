package com.example.call.admin

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.ActionBarDrawerToggle
import com.example.call.BaseActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.appcompat.widget.Toolbar
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.call.AuthRepository
import com.example.call.LoginActivity
import com.example.call.R
import com.google.android.material.navigation.NavigationView
import com.example.call.repository.DataListenerRegistration

class GroupManagementActivity : BaseActivity() {

    private lateinit var authRepository: AuthRepository
    private lateinit var viewModel: AdminViewModel
    private lateinit var adapter: GroupAdapter
    private lateinit var groupNameEt: EditText
    private lateinit var drawerLayout: DrawerLayout
    private var groupsListener: DataListenerRegistration? = null
    private var masterAutoCallListener: DataListenerRegistration? = null
    private var isMasterAutoCallActive = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_group_management)

        authRepository = AuthRepository.getInstance(this)
        viewModel = ViewModelProvider(this).get(AdminViewModel::class.java)

        drawerLayout = findViewById(R.id.drawer_layout)
        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayShowTitleEnabled(false)

        val navView = findViewById<NavigationView>(R.id.nav_view)
        val toggle = ActionBarDrawerToggle(
            this, drawerLayout, toolbar,
            R.string.navigation_drawer_open, R.string.navigation_drawer_close
        )
        drawerLayout.addDrawerListener(toggle)
        toggle.syncState()

        navView.setNavigationItemSelectedListener { menuItem ->
            when (menuItem.itemId) {
                R.id.nav_users -> {
                    startActivity(Intent(this, AdminActivity::class.java))
                    finish()
                }
                R.id.nav_groups -> {
                    // Already here
                }
                R.id.nav_logout -> {
                    authRepository.logout()
                    startActivity(Intent(this, LoginActivity::class.java))
                    finish()
                }
            }
            drawerLayout.closeDrawer(GravityCompat.START)
            true
        }

        groupNameEt = findViewById(R.id.edit_group_name)
        val createBtn = findViewById<Button>(R.id.btn_create_group)
        val rvGroups = findViewById<RecyclerView>(R.id.rv_groups)

        createBtn.setOnClickListener {
            val name = groupNameEt.text.toString().trim()
            if (name.isNotEmpty()) {
                authRepository.createGroup(name) { success, error ->
                    if (success) {
                        groupNameEt.setText("")
                    } else {
                        Toast.makeText(this, error ?: "Lỗi", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        adapter = GroupAdapter(
            groups = emptyList(),
            onDeleteGroup = { id ->
                authRepository.deleteGroup(id) { _ ->
                    // No need to manually reload, listener handles it
                }
            },
            onGroupClick = { group ->
                val intent = Intent(this, GroupDetailActivity::class.java)
                intent.putExtra("GROUP_ID", group.id)
                intent.putExtra("GROUP_NAME", group.name)
                startActivity(intent)
            }
        )

        rvGroups.layoutManager = LinearLayoutManager(this)
        rvGroups.adapter = adapter

        groupsListener = authRepository.listenAllGroups { groups ->
            adapter.submitList(groups)
        }

        val btnMasterAutoCall = findViewById<Button>(R.id.btn_master_auto_call)

        btnMasterAutoCall.setOnClickListener {
            val shouldEnable = !isMasterAutoCallActive
            if (!shouldEnable) {
                viewModel.setMasterAutoCall(false)
                viewModel.toggleAllGroupsAutoPairing(false)
            } else {
                viewModel.startMasterAutoCallWithCheck()
            }
        }


        masterAutoCallListener = viewModel.listenMasterAutoCall { enabled ->
            isMasterAutoCallActive = enabled
            
            // Cập nhật UI nút Master
            if (enabled) {
                btnMasterAutoCall.text = "Tắt tất cả tự động gọi"
                btnMasterAutoCall.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#FF5252"))
            } else {
                btnMasterAutoCall.text = "Bật tất cả tự động gọi"
                btnMasterAutoCall.backgroundTintList = null
            }

            if (!enabled) {
                viewModel.hangupAllGlobalCalls()
            }
        }

        // Offline check countdown card for all-groups mode
        val offlineCheckCard = findViewById<android.view.View>(R.id.offline_check_card_group_mgmt)
        val tvCountdownMgmt = offlineCheckCard.findViewById<android.widget.TextView>(R.id.tv_countdown)
        viewModel.offlineCheckState.observe(this) { state: OfflineCheckState? ->
            if (state != null && state.scope == "all_groups") {
                offlineCheckCard.visibility = android.view.View.VISIBLE
                tvCountdownMgmt.text = state.countdown.toString()
            } else {
                offlineCheckCard.visibility = android.view.View.GONE
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        groupsListener?.remove()
        masterAutoCallListener?.remove()
    }
}
