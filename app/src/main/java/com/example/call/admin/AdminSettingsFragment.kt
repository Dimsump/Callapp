package com.example.call.admin

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import com.example.call.AuthRepository
import com.example.call.R

class AdminSettingsFragment : Fragment() {

    private lateinit var viewModel: AdminViewModel
    private lateinit var editHangupDelay: EditText
    private lateinit var editMaxHangupDelay: EditText
    private lateinit var editRecallDelay: EditText
    private lateinit var editMaxRecallDelay: EditText
    private lateinit var btnSaveDefaults: Button

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val view = inflater.inflate(R.layout.fragment_admin_settings, container, false)
        viewModel = ViewModelProvider(requireActivity())[AdminViewModel::class.java]

        editHangupDelay = view.findViewById(R.id.edit_default_hangup_delay)
        editMaxHangupDelay = view.findViewById(R.id.edit_default_max_hangup_delay)
        editRecallDelay = view.findViewById(R.id.edit_default_recall_delay)
        editMaxRecallDelay = view.findViewById(R.id.edit_default_max_recall_delay)
        btnSaveDefaults = view.findViewById(R.id.btn_save_defaults)

        val chkApplyToAll = view.findViewById<CheckBox>(R.id.chk_apply_to_all)
        val infoBtn = view.findViewById<ImageButton>(R.id.btn_info_apply_to_all)
        val chkRandomTiming = view.findViewById<CheckBox>(R.id.chk_random_timing_default)
        val layoutRandomTiming = view.findViewById<LinearLayout>(R.id.layout_default_random_timing)
        val chkTestMode = view.findViewById<CheckBox>(R.id.chk_test_mode)
        val tvRoomCode = view.findViewById<TextView>(R.id.tv_room_code)

        val authRepo = AuthRepository.getInstance(requireContext())
        val currentRoomCode = authRepo.roomCode
        if (currentRoomCode.isNotEmpty()) {
            tvRoomCode.text = currentRoomCode
        } else {
            tvRoomCode.text = "...."
            val myPhone = authRepo.phone
            if (!myPhone.isNullOrEmpty()) {
                authRepo.getUser(myPhone, true) { user ->
                    if (!isAdded) return@getUser
                    activity?.runOnUiThread {
                        val resolvedRoomCode = user?.roomCode?.trim().orEmpty()
                        if (resolvedRoomCode.isNotEmpty()) {
                            authRepo.roomCode = resolvedRoomCode
                            tvRoomCode.text = resolvedRoomCode
                        } else {
                            tvRoomCode.text = "????"
                        }
                    }
                }
            } else {
                tvRoomCode.text = "????"
            }
        }

        authRepo.getTestModeEnabled { enabled ->
            activity?.runOnUiThread { chkTestMode.isChecked = enabled }
        }
        chkTestMode.setOnCheckedChangeListener { _, isChecked ->
            authRepo.setTestModeEnabled(isChecked)
            Toast.makeText(context, if (isChecked) "Bat che do kiem thu" else "Tat che do kiem thu", Toast.LENGTH_SHORT).show()
        }

        infoBtn.setOnClickListener {
            AlertDialog.Builder(requireContext())
                .setTitle("Chu thich")
                .setMessage(
                    "• Khi bat ap dung cho tat ca nguoi dung: cai dat se ap dung cho tat ca nguoi dung." +
                        "\n\n• Khi tat ap dung cho tat ca nguoi dung: cai dat se ap dung cho cac nguoi dung dang dung cai dat hien tai va tai khoan dang ky moi."
                )
                .setPositiveButton("Dong", null)
                .show()
        }

        chkRandomTiming.setOnCheckedChangeListener { _, isChecked ->
            layoutRandomTiming.visibility = if (isChecked) View.VISIBLE else View.GONE
        }

        viewModel.loadDefaultSettings { hangup, recall, maxHangup, maxRecall ->
            editHangupDelay.setText(hangup.toString())
            editRecallDelay.setText(recall.toString())

            val isRandom = maxHangup > 0 || maxRecall > 0
            chkRandomTiming.isChecked = isRandom
            layoutRandomTiming.visibility = if (isRandom) View.VISIBLE else View.GONE

            if (maxHangup > 0) editMaxHangupDelay.setText(maxHangup.toString())
            if (maxRecall > 0) editMaxRecallDelay.setText(maxRecall.toString())
        }

        btnSaveDefaults.setOnClickListener {
            val hangup = editHangupDelay.text.toString().toIntOrNull() ?: 0
            val recall = editRecallDelay.text.toString().toIntOrNull() ?: 0
            val applyToAll = chkApplyToAll.isChecked
            val isRandom = chkRandomTiming.isChecked
            val maxHangup = if (isRandom) (editMaxHangupDelay.text.toString().toIntOrNull() ?: 0) else 0
            val maxRecall = if (isRandom) (editMaxRecallDelay.text.toString().toIntOrNull() ?: 0) else 0

            if (hangup < 10 || recall < 7) {
                Toast.makeText(context, "Thoi gian gac may toi thieu 10s, goi lai toi thieu 7s", Toast.LENGTH_SHORT).show()
                if (hangup < 10) editHangupDelay.error = "Toi thieu 10s"
                if (recall < 7) editRecallDelay.error = "Toi thieu 7s"
                return@setOnClickListener
            }

            if (isRandom) {
                if (maxHangup == 0 && maxRecall == 0) {
                    Toast.makeText(context, "Vui long nhap it nhat mot gia tri toi da khi bat thoi gian ngau nhien", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (maxHangup > 0 && maxHangup <= hangup) {
                    editMaxHangupDelay.error = "Phai lon hon gia tri mac dinh"
                    return@setOnClickListener
                }
                if (maxRecall > 0 && maxRecall <= recall) {
                    editMaxRecallDelay.error = "Phai lon hon gia tri mac dinh"
                    return@setOnClickListener
                }
            }

            viewModel.saveDefaultSettings(hangup, recall, maxHangup, maxRecall, applyToAll)
        }

        return view
    }
}
