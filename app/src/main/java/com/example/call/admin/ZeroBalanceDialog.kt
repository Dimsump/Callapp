package com.example.call.admin

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.call.AuthRepository
import com.example.call.R

/**
 * DialogFragment hiển thị popup danh sách user có số dư 0 đồng.
 * Admin có thể chọn:
 * - "Bỏ qua": cho phép user tiếp tục ghép cặp (set status_paring=true, insufficientBalance=false)
 * - "Dừng": loại user khỏi pool ghép cặp (set status_paring=false, insufficientBalance=true)
 */
class ZeroBalanceDialog : DialogFragment() {

    companion object {
        private const val ARG_PHONES = "arg_phones"

        fun newInstance(phones: List<String>): ZeroBalanceDialog {
            return ZeroBalanceDialog().apply {
                arguments = Bundle().apply {
                    putStringArrayList(ARG_PHONES, ArrayList(phones))
                }
            }
        }
    }

    private var repository: AuthRepository? = null

    fun setRepository(repo: AuthRepository) {
        this.repository = repo
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val phones = arguments?.getStringArrayList(ARG_PHONES) ?: emptyList()
        
        val view = LayoutInflater.from(requireContext())
            .inflate(R.layout.dialog_zero_balance, null)
        
        val recyclerView = view.findViewById<RecyclerView>(R.id.rv_zero_balance_users)
        recyclerView.layoutManager = LinearLayoutManager(requireContext())
        recyclerView.adapter = ZeroBalanceAdapter(
            phones = phones,
            onIgnore = { phone ->
                // Bỏ qua: cho phép ghép cặp bình thường
                repository?.updateUserStatusParing(phone, true)
                repository?.updateInsufficientBalance(phone, false)
            },
            onStop = { phone ->
                // Dừng ghép cặp
                repository?.updateUserStatusParing(phone, false)
                repository?.updateInsufficientBalance(phone, true)
            }
        )

        return AlertDialog.Builder(requireContext())
            .setView(view)
            .setNegativeButton("Đóng", null)
            .create()
    }
}
