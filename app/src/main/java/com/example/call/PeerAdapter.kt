package com.example.call

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.call.models.User

class PeerAdapter(
    private val peers: MutableList<User>,
    private val onClick: (String, String) -> Unit
) : RecyclerView.Adapter<PeerAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val phoneTv: TextView = view.findViewById(R.id.peer_phone)
        val ipTv: TextView = view.findViewById(R.id.peer_ip)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_peer, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val peer = peers[position]
        holder.phoneTv.text = peer.phone
        holder.ipTv.text = if (peer.ip.isNotEmpty()) "IP: ${peer.ip}" else "Ngoại tuyến"
        holder.itemView.setOnClickListener { onClick(peer.phone, peer.ip) }
    }

    override fun getItemCount() = peers.size

    fun updateList(newList: List<User>) {
        peers.clear()
        peers.addAll(newList)
        notifyDataSetChanged()
    }
}
