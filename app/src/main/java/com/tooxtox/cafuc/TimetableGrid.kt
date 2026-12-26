package com.tooxtox.cafuc

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Layout
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt

/**
 * A real native week timetable. The period/time rail stays fixed when scrolling horizontally
 * from five weekdays to the weekend. The grid, including header, scrolls vertically with its
 * host ScrollView, and each course group is an independently accessible touch target.
 */
class TimetableGrid(
    context: Context,
    private val courses: List<TimetableData.Course>,
    private val week: Int,
    private val dates: List<Calendar>,
    private val todayIndex: Int?,
    private val bells: List<Pair<String, String>>,
    availableWidth: Int,
    weekendInitially: Boolean,
    private val onCourse: (TimetableData.Cluster) -> Unit,
    private val onWeekendVisible: (Boolean) -> Unit
) : LinearLayout(context) {
    private fun dp(n: Number) = (n.toFloat() * resources.displayMetrics.density).roundToInt()
    private val axisWidth = dp(43)
    private val dayWidth = ((availableWidth - axisWidth - dp(2)) / 5).coerceAtLeast(dp(54))
    private val fontScale = resources.configuration.fontScale.coerceIn(1f, 1.6f)
    private val row = dp(70 * fontScale)
    private val header = dp(48 * fontScale)
    private val gap = dp(14)
    private val gridHeight = header + TimetableData.sectionTop(12, row, gap) + row
    private val weekNames = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
    private val bands = intArrayOf(
        0xFFDCEBFF.toInt(), 0xFFE3F3D6.toInt(), 0xFFFFE4CB.toInt(),
        0xFFEDE2FF.toInt(), 0xFFFADDE4.toInt(), 0xFFD8F0EE.toInt(),
        0xFFFFF0C5.toInt(), 0xFFE0E8F4.toInt()
    )
    private val cardText = intArrayOf(
        0xFF234E88.toInt(), 0xFF41652C.toInt(), 0xFF81502E.toInt(),
        0xFF67468F.toInt(), 0xFF8A425C.toInt(), 0xFF276C68.toInt(),
        0xFF82611F.toInt(), 0xFF465B79.toInt()
    )
    private val scroll: HorizontalScrollView
    private var weekend = false

    init {
        orientation = HORIZONTAL
        gravity = Gravity.TOP
        background = shape(Color.WHITE, 14, UiPalette.BORDER)
        clipToPadding = true

        val axis = FrameLayout(context)
        axis.addView(GridLines(context, true), FrameLayout.LayoutParams(axisWidth, gridHeight))
        addView(axis, LayoutParams(axisWidth, gridHeight))
        val heading = vertical()
        heading.gravity = Gravity.CENTER
        heading.addView(label("节次", 11f, UiPalette.MUTED, true, Gravity.CENTER))
        heading.addView(label("时间", 9.5f, UiPalette.MUTED, false, Gravity.CENTER))
        position(axis, heading, 0, 0, axisWidth, header)
        for (n in 1..12) {
            val time = bells.getOrElse(n - 1) { Config.DEFAULT_SECTION_TIMES[n - 1] }
            val block = vertical()
            block.gravity = Gravity.CENTER
            block.addView(label(n.toString(), 14f, UiPalette.TEXT, true, Gravity.CENTER))
            block.addView(label(time.first, 10f, UiPalette.MUTED, false, Gravity.CENTER))
            block.addView(label(time.second, 10f, UiPalette.MUTED, false, Gravity.CENTER))
            position(axis, block, 0, sectionY(n), axisWidth, row)
        }
        for ((before, title) in listOf(5 to "午休", 9 to "晚休")) {
            position(axis, label(title, 9f, UiPalette.MUTED, false, Gravity.CENTER),
                0, sectionY(before) - gap, axisWidth, gap)
        }

        val grid = FrameLayout(context)
        grid.addView(GridLines(context, false), FrameLayout.LayoutParams(dayWidth * 7, gridHeight))
        val fmt = SimpleDateFormat("M/d", Locale.CHINA)
        for (day in 0..6) {
            val box = vertical()
            box.gravity = Gravity.CENTER
            if (day == todayIndex) {
                box.background = shape(UiPalette.PRIMARY_LIGHT, 8, null)
            }
            val color = if (day == todayIndex) UiPalette.PRIMARY else UiPalette.TEXT
            box.addView(label(weekNames[day], 12f, color, true, Gravity.CENTER))
            box.addView(label(dates.getOrNull(day)?.let { fmt.format(it.time) }.orEmpty(),
                10.5f, if (day == todayIndex) UiPalette.PRIMARY else UiPalette.MUTED, false, Gravity.CENTER))
            position(grid, box, dayWidth * day + dp(2), dp(2), dayWidth - dp(4), header - dp(4))
        }
        for (cluster in TimetableData.clusters(courses)) {
            val top = sectionY(cluster.span.first)
            val fullHeight = TimetableData.spanHeight(cluster.span, row, gap)
            position(grid, courseCard(cluster, fullHeight), dayWidth * cluster.day + dp(2),
                top + dp(2), dayWidth - dp(4), fullHeight - dp(4))
        }
        scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(grid, FrameLayout.LayoutParams(dayWidth * 7, gridHeight))
            setOnScrollChangeListener { _, x, _, _, _ ->
                val now = x >= dayWidth / 2
                if (now != weekend) {
                    weekend = now
                    onWeekendVisible(now)
                }
            }
        }
        addView(scroll, LayoutParams(0, gridHeight, 1f))
        scroll.post {
            if (weekendInitially) showWeekend(true)
            else onWeekendVisible(false)
        }
    }

    private fun sectionY(n: Int) = header + TimetableData.sectionTop(n, row, gap)

    fun showWeekend(show: Boolean) {
        scroll.smoothScrollTo(if (show) (dayWidth * 7 - scroll.width).coerceAtLeast(0) else 0, 0)
    }

    fun isWeekendVisible() = weekend

    private fun position(parent: FrameLayout, view: View, x: Int, y: Int, width: Int, height: Int) {
        parent.addView(view, FrameLayout.LayoutParams(width.coerceAtLeast(1), height.coerceAtLeast(1)).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            leftMargin = x
            topMargin = y
        })
    }

    private fun shape(color: Int, radius: Int, stroke: Int?) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(color)
        stroke?.let { setStroke(dp(1), it) }
    }

    private fun vertical() = LinearLayout(context).apply { orientation = VERTICAL }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false,
                      gravity: Int = Gravity.START): TextView = TextView(context).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        this.gravity = gravity
        includeFontPadding = false
        if (bold) typeface = Typeface.DEFAULT_BOLD
        breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
        ellipsize = TextUtils.TruncateAt.END
        setLineSpacing(0f, 1.03f)
    }

    private fun courseCard(cluster: TimetableData.Cluster, fullHeight: Int): View {
        val main = cluster.primary(week)
        val current = main.status(week) == TimetableData.Status.CURRENT
        val other = main.status(week) == TimetableData.Status.OTHER
        val palette = Math.floorMod(main.name.hashCode(), bands.size)
        val fill = if (current) bands[palette] else 0xFFECEFF3.toInt()
        val ink = if (current) cardText[palette] else 0xFF687381.toInt()
        val multi = cluster.courses.size > 1
        val note = listOfNotNull(
            if (other) "非本周" else if (!current) "周次待核对" else null,
            if (multi) "+${cluster.courses.size - 1} 门" else null
        ).joinToString(" · ")
        val short = fullHeight < row * 2
        val box = vertical().apply {
            background = shape(fill, 7, null)
            setPadding(dp(4), dp(6), dp(4), dp(4))
            isClickable = true
            isFocusable = true
            contentDescription = buildString {
                append(main.name).append("，").append(weekNames[cluster.day]).append("，")
                append(cluster.span.label)
                if (note.isNotBlank()) append("，").append(note)
                if (multi) append("，点按查看全部重叠课程")
                if (main.room.isNotBlank()) append("，地点 ").append(main.room)
                if (main.teacher.isNotBlank()) append("，教师 ").append(main.teacher)
            }
            setOnClickListener { onCourse(cluster) }
        }
        box.addView(label(main.name, if (short) 11.5f else 12f, ink, true).apply {
            maxLines = if (short && note.isNotBlank()) 1 else if (short) 2 else 4
        })
        if (main.room.isNotBlank()) box.addView(label(main.room, 10.5f, ink).apply {
            maxLines = if (short) 1 else 2
            setPadding(0, dp(3), 0, 0)
        })
        if (main.teacher.isNotBlank()) box.addView(label(main.teacher, 10f, ink).apply { maxLines = 1 })
        if (note.isNotBlank()) {
            // Bottom-aligned explicit week/conflict label, never overlaying the course title.
            box.addView(View(context), LayoutParams(1, 0, 1f))
            box.addView(label(note, if (short) 8.5f else 10f, ink, false, Gravity.START).apply {
                maxLines = if (short) 1 else 2
                setPadding(0, dp(2), 0, 0)
            })
        }
        return box
    }

    private inner class GridLines(context: Context, val timeRail: Boolean) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            fun rect(color: Int, top: Int, bottom: Int) {
                paint.color = color
                canvas.drawRect(0f, top.toFloat(), w, bottom.toFloat(), paint)
            }
            paint.color = Color.WHITE
            canvas.drawRect(0f, 0f, w, h, paint)
            rect(0xFFF8FAFC.toInt(), 0, header)
            if (timeRail) rect(0xFFF8FAFC.toInt(), header, height)
            for (n in 1..12) {
                val y = sectionY(n)
                if (!timeRail && n % 2 == 0) rect(0xFFFCFDFE.toInt(), y, y + row)
                paint.color = 0xFFF0F3F7.toInt()
                canvas.drawRect(0f, y.toFloat(), w, y + dp(1).toFloat(), paint)
            }
            for (before in listOf(5,9)) rect(0xFFF1F5FA.toInt(), sectionY(before) - gap, sectionY(before))
            if (!timeRail) {
                paint.color = 0xFFF1F4F7.toInt()
                for (d in 1..6) {
                    val x = (d * dayWidth).toFloat()
                    canvas.drawRect(x, 0f, x + dp(1), h, paint)
                }
            }
            if (timeRail) {
                paint.color = UiPalette.BORDER
                canvas.drawRect(w - dp(1), 0f, w, h, paint)
            }
        }
    }
}
