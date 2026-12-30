package com.example.call.admin

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

class BarChartView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    data class BarData(val label: String, val values: List<Float>, val colors: List<Int>)

    private var data: List<BarData> = emptyList()
    var stacked: Boolean = true

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.DKGRAY
        textSize = 30f
        textAlign = Paint.Align.CENTER
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = 28f
        textAlign = Paint.Align.CENTER
    }

    fun setData(newData: List<BarData>) {
        this.data = newData
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (data.isEmpty()) return

        val w = width.toFloat()
        val h = height.toFloat()
        val bottomMargin = 80f
        val topMargin = 60f
        
        var maxVal = 0f
        data.forEach { d ->
            val sum = if (stacked) d.values.sum() else d.values.maxOrNull() ?: 0f
            if (sum > maxVal) maxVal = sum
        }
        if (maxVal == 0f) maxVal = 1f 

        val availableHeight = h - bottomMargin - topMargin
        val stepX = w / data.size.toFloat()
        // limit max bar width so it doesn't look gigantic with few data points
        val barWidth = Math.min(stepX * 0.6f, 150f)

        for (i in data.indices) {
            val d = data[i]
            val cx = stepX * i + stepX / 2f
            
            if (stacked) {
                var currentBottom = h - bottomMargin
                var totalVal = 0f
                for (j in d.values.indices) {
                    val v = d.values[j]
                    totalVal += v
                    val c = d.colors.getOrNull(j) ?: Color.BLUE
                    val barH = (v / maxVal) * availableHeight
                    val top = currentBottom - barH
                    
                    paint.color = c
                    canvas.drawRect(cx - barWidth/2, top, cx + barWidth/2, currentBottom, paint)
                    currentBottom = top
                }
                if (totalVal > 0) {
                    canvas.drawText(formatValue(totalVal), cx, h - bottomMargin - (totalVal/maxVal)*availableHeight - 10f, valuePaint)
                }
            } else {
                val totalBars = d.values.size
                val subBarWidth = barWidth / totalBars
                var startX = cx - barWidth/2
                for (j in d.values.indices) {
                    val v = d.values[j]
                    val c = d.colors.getOrNull(j) ?: Color.BLUE
                    val barH = (v / maxVal) * availableHeight
                    
                    paint.color = c
                    val top = h - bottomMargin - barH
                    canvas.drawRect(startX, top, startX + subBarWidth, h - bottomMargin, paint)
                    
                    if (v > 0) {
                        canvas.drawText(formatValue(v), startX + subBarWidth/2, top - 10f, valuePaint)
                    }
                    startX += subBarWidth
                }
            }

            // Draw X-axis label
            // Truncate or rotate? Just draw simple
            canvas.drawText(d.label, cx, h - bottomMargin + 40f, textPaint)
        }
    }
    
    private fun formatValue(v: Float): String {
        return if (v == v.toInt().toFloat()) v.toInt().toString() else String.format("%.1f", v)
    }
}
