package com.example.call.admin

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.call.R

class ZeroBalanceAdapter(
    private val phones: List<String>,
    private val onIgnore: (String) -> Unit,
    private val onStop: (String) -> Unit
) : RecyclerView.Adapter<ZeroBalanceAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val phoneTv: TextView = view.findViewById(R.id.tv_zero_balance_phone)
        val amountTv: TextView = view.findViewById(R.id.tv_zero_balance_amount)
        val ignoreBtn: Button = view.findViewById(R.id.btn_ignore)
        val stopBtn: Button = view.findViewById(R.id.btn_stop)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_zero_balance_user, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val phone = phones[position]
        holder.phoneTv.text = phone
        holder.amountTv.text = "Số dư: 0đ"

        holder.ignoreBtn.setOnClickListener {
            onIgnore(phone)
            // Ẩn các nút sau khi chọn
            holder.ignoreBtn.isEnabled = false
            holder.stopBtn.isEnabled = false
            holder.ignoreBtn.text = "Đã bỏ qua"
        }

        holder.stopBtn.setOnClickListener {
            onStop(phone)
            // Ẩn các nút sau khi chọn
            holder.ignoreBtn.isEnabled = false
            holder.stopBtn.isEnabled = false
            holder.stopBtn.text = "Đã dừng"
        }
    }

    override fun getItemCount(): Int = phones.size
}
