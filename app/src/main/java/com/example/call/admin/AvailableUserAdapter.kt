package com.example.call.admin

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.call.AuthRepository
import com.example.call.models.User
import com.example.call.R

class AvailableUserAdapter(
    private var users: List<User>,
    private val onUserClick: (User) -> Unit
) : RecyclerView.Adapter<AvailableUserAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val phoneTv: TextView = view.findViewById(R.id.tv_user_phone)
        val statusTv: TextView = view.findViewById(R.id.tv_user_status)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_available_user, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val user = users[position]
        holder.phoneTv.text = user.phone
        holder.statusTv.text = if (user.groupId.isEmpty()) "Chưa có nhóm" else "Đang ở nhóm khác"
        
        holder.itemView.setOnClickListener { onUserClick(user) }
    }

    override fun getItemCount() = users.size

    fun submitList(newList: List<User>) {
        users = newList
        notifyDataSetChanged()
    }
}
