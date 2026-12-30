package com.example.call.admin

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.call.R

class AdminStatsDetailFragment : Fragment() {

    private lateinit var rv: RecyclerView
    private lateinit var adapter: CallStatsAdapter
    private lateinit var viewModel: AdminViewModel

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        return inflater.inflate(R.layout.fragment_admin_stats_detail, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        viewModel = ViewModelProvider(requireActivity()).get(AdminViewModel::class.java)

        view.findViewById<View>(R.id.btn_back).setOnClickListener {
            parentFragmentManager.popBackStack()
        }

        view.findViewById<View>(R.id.btn_export_csv).setOnClickListener {
            exportCsv()
        }

        rv = view.findViewById(R.id.rv_call_stats_detail)
        adapter = CallStatsAdapter(viewModel.currentStatsList)
        rv.layoutManager = LinearLayoutManager(requireContext())
        rv.adapter = adapter
    }

    private fun exportCsv() {
        val currentStatsList = viewModel.currentStatsList
        if (currentStatsList.isEmpty()) {
            android.widget.Toast.makeText(requireContext(), "Không có dữ liệu để xuất", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        
        try {
            val sb = StringBuilder()
            // Header
            val dateTimeFmt = java.text.SimpleDateFormat("HH:mm:ss dd/MM/yyyy", java.util.Locale.getDefault())

            currentStatsList.forEachIndexed { index, item ->
                val start = dateTimeFmt.format(java.util.Date(item.startTs))
                val end = dateTimeFmt.format(java.util.Date(item.endTs))
                val duration = if (item.endTs > item.startTs) (item.endTs - item.startTs) / 1000 else 0L
                
                sb.append("${index + 1},${item.from},${item.to},$start,$end,$duration\n")
            }

            val fileName = "CallStats_${System.currentTimeMillis()}.csv"
            // Add UTF-8 BOM for Excel to recognize Vietnamese characters
            val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
            val csvBytes = sb.toString().toByteArray(Charsets.UTF_8)
            saveFileToDownloads(fileName, bom + csvBytes)
        } catch (e: Exception) {
            e.printStackTrace()
            android.widget.Toast.makeText(requireContext(), "Lỗi xuất CSV: ${e.message}", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveFileToDownloads(fileName: String, bytes: ByteArray) {
        val resolver = requireContext().contentResolver
        
        val contentValues = android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/csv")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
                put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }

        val collectionUri = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            // Sử dụng MediaStore.Downloads.EXTERNAL_CONTENT_URI nhưng truy cập an toàn
            android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
        } else {
            // Đối với Android cũ, sử dụng MediaStore.Files hoặc MediaStore.Audio/Video... 
            android.provider.MediaStore.Files.getContentUri("external")
        }

        val uri = try {
            resolver.insert(collectionUri, contentValues)
        } catch (e: Exception) {
            // Fallback cuối cùng nếu MediaStore fail trên máy quá cổ
            null
        }

        if (uri != null) {
            try {
                resolver.openOutputStream(uri)?.use { outputStream ->
                    outputStream.write(bytes)
                }
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    contentValues.clear()
                    contentValues.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(uri, contentValues, null, null)
                }
                android.widget.Toast.makeText(requireContext(), "Đã lưu file vào thư mục Downloads", android.widget.Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                android.widget.Toast.makeText(requireContext(), "Lỗi khi ghi dữ liệu: ${e.message}", android.widget.Toast.LENGTH_SHORT).show()
            }
        } else {
            // Cách lưu truyền thống cho Android cũ (API < 29) dùng File API
            saveFileLegacy(fileName, bytes)
        }
    }

    private fun saveFileLegacy(fileName: String, bytes: ByteArray) {
        try {
            val downloadsDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
            if (!downloadsDir.exists()) downloadsDir.mkdirs()
            val file = java.io.File(downloadsDir, fileName)
            java.io.FileOutputStream(file).use { it.write(bytes) }
            android.widget.Toast.makeText(requireContext(), "Đã lưu file: ${file.absolutePath}", android.widget.Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            android.widget.Toast.makeText(requireContext(), "Không thể tạo file: ${e.message}", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}
