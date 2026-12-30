package com.example.call.admin

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.recyclerview.widget.RecyclerView
import com.example.call.AuthRepository
import com.example.call.models.Group
import com.example.call.R

class GroupAdapter(
    private var groups: List<Group>,
    private var memberCounts: Map<String, Int> = emptyMap(),
    private val onDeleteGroup: (String) -> Unit,
    private val onGroupClick: (Group) -> Unit
) : RecyclerView.Adapter<GroupAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val nameTv: TextView = view.findViewById(R.id.tv_group_name)
        val countTv: TextView = view.findViewById(R.id.tv_member_count)
        val deleteBtn: ImageButton = view.findViewById(R.id.btn_delete_group)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_group, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val group = groups[position]
        holder.nameTv.text = group.name
        val count = memberCounts[group.id] ?: group.members.size
        holder.countTv.text = "Thành viên: $count/10"

        holder.deleteBtn.setOnClickListener { onDeleteGroup(group.id) }
        
        holder.itemView.setOnClickListener { onGroupClick(group) }
    }

    override fun getItemCount() = groups.size

    fun submitList(newList: List<Group>, newCounts: Map<String, Int> = emptyMap()) {
        groups = newList
        memberCounts = newCounts
        notifyDataSetChanged()
    }
}
