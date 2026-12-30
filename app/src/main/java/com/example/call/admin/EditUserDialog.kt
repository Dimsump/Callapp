package com.example.call.admin

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import com.example.call.Constants
import com.example.call.R

class EditUserDialog : DialogFragment() {

    interface EditUserListener {
        fun onUserUpdated(
            phone: String,
            hangupDelay: Int,
            recallDelay: Int,
            maxHangup: Int,
            maxRecall: Int,
            callMode: String?,
            alwaysPair: Boolean
        )
    }

    private var listener: EditUserListener? = null
    private var phone: String = ""
    private var hangupDelay: Int = 0
    private var recallDelay: Int = 0
    private var maxHangup: Int = 0
    private var maxRecall: Int = 0
    private var callMode: String = "bidirectional"
    private var showCallMode: Boolean = true
    private var alwaysPair: Boolean = false

    companion object {
        fun newInstance(
            phone: String,
            hDelay: Int,
            rDelay: Int,
            maxH: Int,
            maxR: Int,
            mode: String,
            showMode: Boolean,
            alwaysPair: Boolean
        ): EditUserDialog {
            val frag = EditUserDialog()
            frag.phone = phone
            frag.hangupDelay = hDelay
            frag.recallDelay = rDelay
            frag.maxHangup = maxH
            frag.maxRecall = maxR
            frag.callMode = mode
            frag.showCallMode = showMode
            frag.alwaysPair = alwaysPair
            return frag
        }
    }

    fun setListener(listener: EditUserListener) {
        this.listener = listener
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.dialog_edit_user, container, false)

        val titleTv = view.findViewById<TextView>(R.id.dialog_title)
        val phoneTv = view.findViewById<TextView>(R.id.dialog_phone)
        val editHangup = view.findViewById<EditText>(R.id.edit_hangup_delay)
        val editRecall = view.findViewById<EditText>(R.id.edit_recall_delay)
        val chkRandomize = view.findViewById<CheckBox>(R.id.chk_randomize)
        val layoutRandom = view.findViewById<View>(R.id.layout_random_limits)
        val editMaxHangup = view.findViewById<EditText>(R.id.edit_max_hangup)
        val editMaxRecall = view.findViewById<EditText>(R.id.edit_max_recall)
        val layoutCallMode = view.findViewById<View>(R.id.layout_call_mode)
        val spinnerCallMode = view.findViewById<Spinner>(R.id.spinner_call_mode)
        val chkAlwaysPair = view.findViewById<CheckBox>(R.id.chk_always_pair_zero_balance)
        val btnCancel = view.findViewById<Button>(R.id.btn_cancel)
        val btnSave = view.findViewById<Button>(R.id.btn_save)

        phoneTv.text = "SĐT: $phone"
        editHangup.setText(hangupDelay.toString())
        editRecall.setText(recallDelay.toString())
        
        val isRandom = maxHangup > 0 || maxRecall > 0
        chkRandomize.isChecked = isRandom
        layoutRandom.visibility = if (isRandom) View.VISIBLE else View.GONE
        
        if (maxHangup > 0) editMaxHangup.setText(maxHangup.toString())
        if (maxRecall > 0) editMaxRecall.setText(maxRecall.toString())

        chkRandomize.setOnCheckedChangeListener { _, isChecked ->
            layoutRandom.visibility = if (isChecked) View.VISIBLE else View.GONE
            if (!isChecked) {
                editMaxHangup.setText("")
                editMaxRecall.setText("")
            }
        }

        if (showCallMode) {
            layoutCallMode.visibility = View.VISIBLE
            val modes = listOf("Dùng cả hai (Gọi/Gác)", "Chỉ gác máy", "Chỉ tự động gọi")
            val modeValues = listOf("bidirectional", "hangup_only", "call_only")
            
            val adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, modes)
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            spinnerCallMode.adapter = adapter
            
            val index = modeValues.indexOf(callMode).coerceAtLeast(0)
            spinnerCallMode.setSelection(index)
        } else {
            layoutCallMode.visibility = View.GONE
        }

        chkAlwaysPair.isChecked = alwaysPair

        btnCancel.setOnClickListener { dismiss() }

        btnSave.setOnClickListener {
            val h = editHangup.text.toString().toIntOrNull() ?: 0
            val r = editRecall.text.toString().toIntOrNull() ?: 0
            
            if (h < 10) {
                editHangup.error = "Tối thiểu 10 giây"
                return@setOnClickListener
            }
            if (r < 7) {
                editRecall.error = "Tối thiểu 7 giây"
                return@setOnClickListener
            }

            var mH = 0
            var mR = 0
            
            if (chkRandomize.isChecked) {
                mH = editMaxHangup.text.toString().toIntOrNull() ?: 0
                mR = editMaxRecall.text.toString().toIntOrNull() ?: 0
                
                if (mH > 0 && mH <= h) {
                    editMaxHangup.error = "Phải lớn hơn thời gian gác"
                    return@setOnClickListener
                }
                if (mR > 0 && mR <= r) {
                    editMaxRecall.error = "Phải lớn hơn thời gian gọi lại"
                    return@setOnClickListener
                }
            }

            val selectedMode = if (showCallMode) {
                val modeValues = listOf("bidirectional", "hangup_only", "call_only")
                modeValues[spinnerCallMode.selectedItemPosition]
            } else null

            listener?.onUserUpdated(phone, h, r, mH, mR, selectedMode, chkAlwaysPair.isChecked)
            dismiss()
        }

        return view
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
}
