package com.example.call.admin

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.Toolbar
import androidx.fragment.app.DialogFragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.call.R
import com.example.call.models.CallStat

class AdminStatsDetailDialog : DialogFragment() {

    private lateinit var rv: RecyclerView
    private lateinit var adapter: CallStatsAdapter
    private var statsList: List<CallStat> = emptyList()

    fun setStatsList(list: List<CallStat>) {
        this.statsList = list
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, android.R.style.Theme_DeviceDefault_Light_NoActionBar_Fullscreen)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        return inflater.inflate(R.layout.dialog_admin_stats_detail, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val toolbar = view.findViewById<Toolbar>(R.id.dialog_toolbar)
        toolbar.title = "Chi tiết cuộc gọi"
        toolbar.setNavigationIcon(android.R.drawable.ic_menu_close_clear_cancel)
        toolbar.navigationIcon?.setTint(android.graphics.Color.WHITE)
        toolbar.setNavigationOnClickListener { dismiss() }

        rv = view.findViewById(R.id.rv_call_stats_detail)
        adapter = CallStatsAdapter(statsList)
        rv.layoutManager = LinearLayoutManager(requireContext())
        rv.adapter = adapter
    }
}
