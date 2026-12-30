package com.example.call.admin

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.fragment.app.DialogFragment
import com.example.call.R

class AddUserDialog : DialogFragment() {

    interface AddUserListener {
        fun onUserAdded(phone: String, role: String)
    }

    private var listener: AddUserListener? = null

    companion object {
        fun newInstance(): AddUserDialog {
            return AddUserDialog()
        }
    }

    fun setListener(listener: AddUserListener) {
        this.listener = listener
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.dialog_add_user, container, false)

        val editPhone = view.findViewById<EditText>(R.id.edit_add_phone)
        val spinnerRole = view.findViewById<Spinner>(R.id.spinner_add_role)
        val btnCancel = view.findViewById<Button>(R.id.btn_add_cancel)
        val btnSave = view.findViewById<Button>(R.id.btn_add_save)

        val roles = listOf("user", "admin")
        val adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, roles)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerRole.adapter = adapter

        btnCancel.setOnClickListener { dismiss() }

        btnSave.setOnClickListener {
            val phone = editPhone.text.toString().trim()
            if (phone.isEmpty()) {
                editPhone.error = "Vui lòng nhập ID hoặc SĐT"
                return@setOnClickListener
            }
            val role = roles[spinnerRole.selectedItemPosition]
            listener?.onUserAdded(phone, role)
            dismiss()
        }

        return view
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
}
