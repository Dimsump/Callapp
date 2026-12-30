package com.example.call.admin

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.call.AuthRepository
import com.example.call.models.CallStat
import com.example.call.R
import java.text.SimpleDateFormat
import java.util.*

class CallStatsAdapter(private var items: List<CallStat>) : RecyclerView.Adapter<CallStatsAdapter.VH>() {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val stt: TextView = view.findViewById(R.id.tv_stat_stt)
        val from: TextView = view.findViewById(R.id.tv_stat_from)
        val to: TextView = view.findViewById(R.id.tv_stat_to)
        val start: TextView = view.findViewById(R.id.tv_stat_start)
        val end: TextView = view.findViewById(R.id.tv_stat_end)
        val duration: TextView = view.findViewById(R.id.tv_stat_duration)
    }

    private val dateFmt = SimpleDateFormat("HH:mm:ss dd/MM/yyyy", Locale.getDefault())

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_call_stat, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.stt.text = "#${position + 1}"
        holder.from.text = item.from
        holder.to.text = item.to

        val start = Date(item.startTs)
        val end = Date(item.endTs)
        val durationSec = if (item.endTs > item.startTs) (item.endTs - item.startTs) / 1000 else 0L
        
        holder.start.text = dateFmt.format(start)
        holder.end.text = dateFmt.format(end)
        holder.duration.text = "${durationSec}s"
    }

    override fun getItemCount(): Int = items.size

    fun submitList(list: List<CallStat>) {
        items = list
        notifyDataSetChanged()
    }
}
