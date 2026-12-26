package com.tooxtox.cafuc

import java.util.Calendar

/** School timetable parsing and geometry. UI-independent so the real cache formats can be tested. */
object TimetableData {
    data class Span(val first: Int, val last: Int) {
        init { require(first in 1..12 && last in first..12) }
        val label get() = if (first == last) "第${first}节" else "第${first}–${last}节"
    }

    data class Course(
        val day: Int,
        val span: Span?,
        val name: String,
        val weekText: String,
        val room: String,
        val teacher: String,
        val campus: String,
        val raw: String
    ) {
        val weeks: Set<Int> get() = SchoolClock.weeks(weekText)
        fun status(week: Int) = when {
            weeks.isEmpty() -> Status.UNKNOWN
            week in weeks -> Status.CURRENT
            else -> Status.OTHER
        }
    }

    enum class Status { CURRENT, OTHER, UNKNOWN }

    data class Cluster(val day: Int, val span: Span, val courses: List<Course>) {
        fun primary(week: Int): Course = courses.sortedWith(
            compareBy<Course> {
                when (it.status(week)) {
                    Status.CURRENT -> 0
                    Status.UNKNOWN -> 1
                    Status.OTHER -> 2
                }
            }.thenBy { it.span?.first }.thenBy { it.span?.last }.thenBy { it.name }
        ).first()
    }

    private val dayPattern = Regex("(?:星期|周|礼拜)\\s*([一二三四五六日天1-7])")
    private val fieldNames = "周数|周次|教学周|校区|上课地点|上课教室|教室|任课教师|教师|教学班组成"
    private val fieldPattern = Regex("($fieldNames)\\s*[:：]\\s*(.*?)(?=(?:$fieldNames)\\s*[:：]|$)")
    private val explicitSection = Regex("[（(]\\s*([0-9,，、~～至–—\\- ]{1,40})节\\s*[）)]")
    private val possibleCourse = Regex("(?:周数|周次|教学周|上课地点|上课教室|教室|教师)\\s*[:：]")

    fun day(raw: String): Int {
        val text = raw.trim()
        val code = dayPattern.find(text)?.groupValues?.get(1)
            ?: text.takeIf { it.length == 1 && it[0] in "一二三四五六日天1234567" }
            ?: return -1
        return code.toIntOrNull()?.minus(1) ?: "一二三四五六日".indexOf(code.replace('天','日'))
    }

    /**
     * Parse a section-only cell (1, 1–2节, 第3节(10:20–11:05), 1、3–4节).
     * Non-contiguous sections are split, not stretched across unscheduled periods.
     */
    fun sections(raw: String): List<Span> {
        val noClock = raw.replace(Regex("[（(][^）)]*[:：][^）)]*[）)]"), "")
            .substringBefore(Regex("[0-2]?\\d\\s*[:：]\\s*[0-5]\\d"))
        val text = noClock.replace(Regex("[第节上课\\s]"), "").trim('(', ')', '（', '）')
        if (text.isBlank() || !Regex("[0-9,，、~～至–—\\-]+").matches(text)) return emptyList()
        val numbers = sortedSetOf<Int>()
        for (part in text.split(Regex("[,，、]"))) {
            val m = Regex("(\\d{1,2})(?:[-~～至–—](\\d{1,2}))?").matchEntire(part) ?: return emptyList()
            val a = m.groupValues[1].toInt()
            val b = m.groupValues[2].toIntOrNull() ?: a
            if (a !in 1..12 || b !in a..12) return emptyList()
            numbers.addAll(a..b)
        }
        return contiguous(numbers)
    }

    private fun String.substringBefore(regex: Regex): String =
        regex.find(this)?.let { substring(0, it.range.first) } ?: this

    private fun contiguous(numbers: Collection<Int>): List<Span> {
        val spans = mutableListOf<Span>()
        for (n in numbers.sorted().distinct()) {
            val last = spans.lastOrNull()
            if (last != null && n == last.last + 1) spans[spans.lastIndex] = Span(last.first, n)
            else spans.add(Span(n, n))
        }
        return spans
    }

    private fun fields(raw: String): Map<String, String> =
        fieldPattern.findAll(raw).associate { it.groupValues[1] to it.groupValues[2].trim() }

    private fun course(day: Int, spans: List<Span>, text: String): List<Course> {
        val raw = text.replace('\u00a0', ' ').trim()
        val f = fields(raw)
        fun pick(vararg names: String) = names.firstNotNullOfOrNull { f[it]?.takeIf(String::isNotBlank) }.orEmpty()
        val name = raw.substringBefore('★').substringBefore(fieldPattern)
            .replace(explicitSection, "").trim().ifBlank { "课程" }
        val weekText = pick("周数", "周次", "教学周")
        val exact = explicitSection.find(raw)?.groupValues?.get(1)?.let(::sections).orEmpty()
        val positions = exact.ifEmpty { spans }
        fun entry(span: Span?) = Course(day, span, name, weekText, pick("上课地点", "上课教室", "教室"),
            pick("任课教师", "教师"), pick("校区"), raw)
        return if (positions.isEmpty()) listOf(entry(null)) else positions.map(::entry)
    }

    /** Accept the exact existing `.kbcontent` newline-delimited cache plus Zhengfang row/grid variants. */
    fun parse(rows: List<List<String>>): List<Course> {
        val columns = mutableMapOf<Int, Int>()
        var header = -1
        var listDay = -1
        var listSection = -1
        var listCourse = -1
        for ((idx, row) in rows.withIndex()) {
            val hits = row.mapIndexedNotNull { col, value ->
                day(value).takeIf { it >= 0 }?.let { col to it }
            }
            if (hits.map { it.second }.distinct().size >= 3) {
                header = idx
                hits.forEach { (col, d) -> columns[col] = d }
                break
            }
            val d = row.indexOfFirst { it.trim() in listOf("星期", "星期几", "上课星期") }
            val s = row.indexOfFirst { it.trim() in listOf("节次", "上课节次", "节数") }
            if (d >= 0 && s >= 0) {
                header = idx; listDay = d; listSection = s
                listCourse = row.indexOfFirst { it.trim() in listOf("课表信息", "课程信息") }
                break
            }
        }
        val result = mutableListOf<Course>()
        for ((idx, row) in rows.withIndex()) {
            if (idx <= header) continue
            if (row.any { it == "节次" || it == "课表信息" }) continue
            val weekday = if (listDay >= 0) day(row.getOrElse(listDay) { "" }) else
                row.firstOrNull { it.length <= 4 && dayPattern.matches(it.trim()) }?.let(::day) ?: -1
            val section = if (listSection >= 0) sections(row.getOrElse(listSection) { "" }) else
                row.withIndex().filter { it.index !in columns.keys && !possibleCourse.containsMatchIn(it.value) }
                    .firstNotNullOfOrNull { v ->
                        // Ignore lists' standalone numeric day when no header was available.
                        if (columns.isEmpty() && dayPattern.matches(v.value.trim())) null
                        else sections(v.value).takeIf { it.isNotEmpty() }
                    }.orEmpty()
            for ((col, cell) in row.withIndex()) {
                if (listCourse >= 0 && col != listCourse) continue
                if (!possibleCourse.containsMatchIn(cell)) continue
                val d = columns[col] ?: weekday
                // .kbcontent is exactly one course per line; a multiline field-only fragment
                // from a fallback table is not treated as a new course.
                val parts = mutableListOf<String>()
                for (line in cell.lines().map(String::trim).filter(String::isNotBlank)) {
                    if (parts.isNotEmpty() && (fieldPattern.find(line)?.range?.first == 0 ||
                            (!possibleCourse.containsMatchIn(line) && !possibleCourse.containsMatchIn(parts.last())))) {
                        parts[parts.lastIndex] += " $line"
                    } else parts.add(line)
                }
                val valid = parts.filter { possibleCourse.containsMatchIn(it) }
                for (part in valid) result.addAll(course(d, section, part))
            }
        }
        // The WebView extractor deliberately expands row spans. Merge repeated, identical
        // course records on adjacent section rows back into one true duration, without
        // joining different places, teachers, week ranges, or disjoint lessons.
        val merged = mutableListOf<Course>()
        for (group in result.distinct().groupBy { it.copy(span = null) }.values) {
            val prototype = group.first()
            val numbers = group.mapNotNull { it.span }.flatMap { it.first..it.last }
            if (numbers.isEmpty()) merged.add(prototype.copy(span = null))
            else contiguous(numbers).forEach { merged.add(prototype.copy(span = it)) }
        }
        return merged.sortedWith(compareBy({ it.day }, { it.span?.first ?: 99 }, { it.name }))
    }

    /** Prefer the most complete timetable table, avoiding duplicate nested/pagination tables. */
    fun best(tables: List<List<List<String>>>): List<Course> =
        tables.map(::parse).maxWithOrNull(compareBy<List<Course>> { entries ->
            entries.count { it.day in 0..6 && it.span != null }
        }.thenBy { it.size }).orEmpty()

    /** Overlapping (not simply adjacent) courses have one touch target with every exact lesson. */
    fun clusters(courses: List<Course>): List<Cluster> {
        val result = mutableListOf<Cluster>()
        for ((day, records) in courses.filter { it.day in 0..6 && it.span != null }.groupBy { it.day }) {
            var current = mutableListOf<Course>()
            var first = 0
            var last = 0
            fun flush() {
                if (current.isNotEmpty()) result.add(Cluster(day, Span(first, last), current.toList()))
                current = mutableListOf()
            }
            for (course in records.sortedWith(compareBy({ it.span!!.first }, { it.span!!.last }, { it.name }))) {
                val span = course.span!!
                if (current.isNotEmpty() && span.first > last) flush()
                if (current.isEmpty()) { first = span.first; last = span.last }
                current.add(course)
                last = maxOf(last, span.last)
            }
            flush()
        }
        return result.sortedWith(compareBy({ it.day }, { it.span.first }))
    }

    fun dates(semesterStart: Long, week: Int): List<Calendar> {
        val monday = Calendar.getInstance().apply {
            timeInMillis = semesterStart
            add(Calendar.DAY_OF_MONTH, (week - 1) * 7)
        }
        return (0..6).map { day -> (monday.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, day) } }
    }

    /** Section row origin, accounting for explicit midday and evening separators. */
    fun sectionTop(section: Int, row: Int, gap: Int): Int =
        (section - 1) * row + (if (section > 4) gap else 0) + (if (section > 8) gap else 0)

    fun spanHeight(span: Span, row: Int, gap: Int): Int =
        sectionTop(span.last, row, gap) - sectionTop(span.first, row, gap) + row

    /**
     * 1.0.5's eight school times are user-supplied. A saved *manual* calibration takes
     * precedence. Old automatically extracted/saved morning times must not undo this
     * update; the unseen evening times retain their old defaults (or genuine extracted values).
     */
    fun bells(saved: List<Pair<String, String>>?, manuallyCalibrated: Boolean,
              extracted: Map<Int, Pair<String, String>>): List<Pair<String, String>> =
        (1..12).map { n ->
            val fallback = Config.DEFAULT_SECTION_TIMES[n - 1]
            if (manuallyCalibrated) saved?.getOrNull(n - 1) ?: fallback
            else if (n <= 8) fallback
            else extracted[n] ?: saved?.getOrNull(n - 1) ?: fallback
        }
}
