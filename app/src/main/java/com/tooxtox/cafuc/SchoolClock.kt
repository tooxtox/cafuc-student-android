package com.tooxtox.cafuc

import java.util.Calendar
import java.util.TimeZone

object SchoolClock {
    data class SemesterInfo(
        val key: String,
        val label: String,
        val termStart: Long,
        val week: Int,
        val number: Int,
        val year: Int,
        val overridden: Boolean = false
    )

    fun term(c: Calendar = Calendar.getInstance()): String = builtinSemester(c).key

    /**
     * 内置校历规则：第一学期以 9 月 1 日所在周为第 1 周，
     * 第二学期以 3 月 1 日所在周为第 1 周。周一为一周开始。
     */
    fun builtinSemester(now: Calendar = Calendar.getInstance()): SemesterInfo {
        val y = now.get(Calendar.YEAR)
        val date = localMidnight(now).timeInMillis
        val fallThis = weekStart(y, 9, 1)
        val springThis = weekStart(y, 3, 1)
        val fallPrev = weekStart(y - 1, 9, 1)
        val (year, number, start) = when {
            date >= fallThis.timeInMillis -> Triple(y, 1, fallThis)
            date >= springThis.timeInMillis -> Triple(y - 1, 2, springThis)
            else -> Triple(y - 1, 1, fallPrev)
        }
        val week = weekAt(start.timeInMillis, now)
        return SemesterInfo(
            key = "$year-$number",
            label = "$year-${year + 1}学年第${if (number == 1) "一" else "二"}学期",
            termStart = start.timeInMillis,
            week = week,
            number = number,
            year = year
        )
    }

    /** 用本地保存的开学周覆盖内置校历，但保留当前学年学期的 key。 */
    fun overrideSemester(base: SemesterInfo, startDate: Long, now: Calendar = Calendar.getInstance()): SemesterInfo {
        val monday = mondayOf(Calendar.getInstance().apply { timeInMillis = startDate })
        return base.copy(
            termStart = monday.timeInMillis,
            week = weekAt(monday.timeInMillis, now),
            overridden = true
        )
    }

    fun importCalendarStart(text: String): Long? {
        val unfolded = text.replace("\r", "")
            .replace(Regex("\\n[ \\t]"), "")
        val dateRegex = Regex("""DTSTART[^:\n]*:((?:19|20)\d{2})(\d{2})(\d{2})(?:T\d{6}Z?)?""")
        val eventRegex = Regex("BEGIN:VEVENT([\\s\\S]*?)END:VEVENT")
        for (event in eventRegex.findAll(unfolded)) {
            val block = event.groupValues[1]
            val summary = Regex("SUMMARY[^:\\n]*:(.+)").find(block)?.groupValues?.get(1).orEmpty()
            if (!Regex("开学|第\\s*1\\s*周|第一周|校历开始|学期开始").containsMatchIn(summary)) continue
            val m = dateRegex.find(block) ?: continue
            return localDate(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()).timeInMillis
        }
        // 纯文本 / CSV 兜底：一行里同时写「开学/第1周」和日期。
        for (line in unfolded.lines()) {
            if (!Regex("开学|第\\s*1\\s*周|第一周|校历开始").containsMatchIn(line)) continue
            val m = Regex("""((?:19|20)\d{2})\s*[-/.年]\s*(\d{1,2})\s*[-/.月]\s*(\d{1,2})日?""").find(line) ?: continue
            return localDate(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()).timeInMillis
        }
        return null
    }

    fun normalizeWeekStart(date: Long): Long {
        val c = Calendar.getInstance().apply { timeInMillis = date }
        val m = mondayOf(c)
        return m.timeInMillis
    }

    fun weekAt(termStart: Long, now: Calendar = Calendar.getInstance()): Int {
        val base = Calendar.getInstance().apply { timeInMillis = termStart }
        return ((monday(now) - monday(base)) / 604800000L).toInt() + 1
    }

    fun gradeKey(year: String, semester: String): String {
        val y = Regex("(19|20)\\d{2}").find("$year $semester")?.value ?: return "?"
        val s = semester.ifBlank { year }.replace(Regex("\\d{4}\\s*[-~/—至]?\\s*\\d{4}|\\d{4}"), "")
            .replace(Regex("\\s|学年|学期|第"), "").trim('-', '/', '_')
        val n = when (s) {
            "1", "01", "3", "03", "一", "秋", "秋季", "上" -> 1
            "2", "02", "12", "二", "春", "春季", "下" -> 2
            "16", "三", "夏", "夏季" -> 3
            else -> return "?"
        }
        return "$y-$n"
    }

    fun weeks(raw: String): Set<Int> {
        val result = mutableSetOf<Int>()
        val w = raw.replace(Regex("[（(]\\s*\\d+(?:[-~]\\d+)?节[）)]|\\s"), "")
        for (part in w.split(Regex("[,，、;；]"))) {
            val odd = part.contains('单'); val even = part.contains('双')
            for (m in Regex("(?<!\\d)(\\d{1,2})(?:[-~～至—–－](\\d{1,2}))?(?!\\d)").findAll(part)) {
                val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toIntOrNull() ?: a
                if (a < 1 || b > 53) continue
                for (n in a..b) if ((!odd || n % 2 == 1) && (!even || n % 2 == 0)) result.add(n)
            }
        }
        return result
    }

    private val time = Regex("""(?<!\d)([01]?\d|2[0-3])\s*[:：]\s*([0-5]\d)(?:[:：]([0-5]\d))?(?!\d)""")

    private fun minute(m: MatchResult) = m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()

    fun minutes(value: String): Int? {
        val m = Regex("""^\s*([01]?\d|2[0-3])\s*[:：]\s*([0-5]\d)\s*$""").find(value) ?: return null
        return minute(m)
    }

    fun formatMinutes(value: Int): String = "%02d:%02d".format(value / 60, value % 60)

    fun endMinute(section: String, ends: List<Int>): Int? {
        val times = time.findAll(section).toList()
        if (times.size >= 2) return minute(times.last())
        val n = Regex("\\d+").findAll(section.substringBefore('(').substringBefore('（'))
            .lastOrNull()?.value?.toIntOrNull()
        return n?.let { ends.getOrNull(it - 1) }
    }

    /**
     * 从课表行/页面文本中尝试识别「第 N 节 08:00-08:45」。
     * 返回 N -> (开始, 结束)，识别不到就返回空，由界面提供手动逐节设置。
     */
    fun extractSectionTimes(rows: List<List<String>>, text: String): Map<Int, Pair<String, String>> {
        val result = linkedMapOf<Int, Pair<String, String>>()
        fun record(sec: String, start: String, end: String) {
            val n = sec.toIntOrNull() ?: return
            if (n !in 1..16) return
            val a = normalizeTime(start) ?: return
            val b = normalizeTime(end) ?: return
            if ((minutes(a) ?: 0) < (minutes(b) ?: 0)) result[n] = a to b
        }
        fun scan(fragment: String) {
            val secMatches = Regex("""第?\s*(\d{1,2})\s*节""").findAll(fragment).toList()
            val ranges = Regex("""([01]?\d|2[0-3])\s*[:：]\s*([0-5]\d)\s*[-~～—–至]\s*([01]?\d|2[0-3])\s*[:：]\s*([0-5]\d)""")
                .findAll(fragment).toList()
            if (secMatches.size == 1) {
                ranges.firstOrNull()?.let {
                    record(secMatches[0].groupValues[1],
                        "${it.groupValues[1]}:${it.groupValues[2]}",
                        "${it.groupValues[3]}:${it.groupValues[4]}")
                }
            }
            // 一行里可能写了多节，例如「1-2节 08:00-09:35」。
            for (rm in ranges) {
                val before = fragment.substring(0, rm.range.first)
                    .substringAfterLast('\n')
                val sec = Regex("""(\d{1,2})\s*(?:[-~～至]\s*\d{1,2})?\s*节""")
                    .findAll(before).lastOrNull()?.groupValues?.get(1)
                sec?.let {
                    record(it, "${rm.groupValues[1]}:${rm.groupValues[2]}",
                        "${rm.groupValues[3]}:${rm.groupValues[4]}")
                }
            }
        }
        rows.forEach { row ->
            val joined = row.joinToString(" ")
            val first = row.firstOrNull()?.trim().orEmpty()
            val firstSec = Regex("""^(?:第\s*)?(\d{1,2})(?:\s*节)?$""").find(first)
            val rowRange = Regex("""([01]?\d|2[0-3])\s*[:：]\s*([0-5]\d)\s*[-~～—–至]\s*([01]?\d|2[0-3])\s*[:：]\s*([0-5]\d)""")
                .find(joined)
            if (firstSec != null && rowRange != null && row.size <= 8) {
                record(firstSec.groupValues[1], "${rowRange.groupValues[1]}:${rowRange.groupValues[2]}",
                    "${rowRange.groupValues[3]}:${rowRange.groupValues[4]}")
            }
            scan(joined)
        }
        scan(text)
        return result
    }

    private fun normalizeTime(s: String): String? {
        val m = Regex("""^\s*(\d{1,2})\s*[:：]\s*(\d{2})\s*$""").find(s) ?: return null
        val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
        if (h !in 0..23 || min !in 0..59) return null
        return "%02d:%02d".format(h, min)
    }

    fun remaining(weeks: Set<Int>, week: Int, weekday: Int, end: Int?, now: Calendar): List<Int> = weeks.filter {
        it > week || (it == week && (weekday > day(now) || (weekday == day(now) &&
            end != null && now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE) < end)))
    }.sorted()

    private val date = Regex("""(?<!\d)((?:19|20)\d{2})\s*[-/.年]\s*(\d{1,2})\s*[-/.月]\s*(\d{1,2})日?(?!\d)""")

    fun exam(raw: String): Pair<Long, Long>? {
        val dates = date.findAll(raw).toList()
        val first = dates.firstOrNull() ?: return null
        val times = time.findAll(raw).toList()
        fun at(d: MatchResult, t: MatchResult?): Calendar = Calendar.getInstance().apply {
            clear(); isLenient = false
            val minutes = t?.let { minute(it) } ?: 0
            set(d.groupValues[1].toInt(), d.groupValues[2].toInt() - 1, d.groupValues[3].toInt(),
                minutes / 60, minutes % 60, t?.groupValues?.get(3)?.toIntOrNull() ?: 0)
        }
        return try {
            val start = at(first, times.firstOrNull()).timeInMillis
            val end = when {
                times.size == 1 -> Calendar.getInstance().apply {
                    timeInMillis = start; add(Calendar.MINUTE, 120)
                }
                times.isEmpty() -> at(dates.last(), null).also {
                    if (it.timeInMillis <= start) it.add(Calendar.DAY_OF_MONTH, 1)
                }
                else -> at(dates.last(), times[1]).also {
                    if (dates.size == 1 && it.timeInMillis < start) it.add(Calendar.DAY_OF_MONTH, 1)
                }
            }
            if (end.timeInMillis <= start) null else start to end.timeInMillis
        } catch (_: IllegalArgumentException) { null }
    }

    private fun localDate(year: Int, month: Int, day: Int): Calendar =
        Calendar.getInstance().apply {
            clear()
            set(year, month - 1, day, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }

    private fun localMidnight(c: Calendar): Calendar = Calendar.getInstance().apply {
        timeInMillis = c.timeInMillis
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }

    fun day(c: Calendar) = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7

    /** 某年某月某日所在周的周一（本地 00:00）。 */
    private fun weekStart(year: Int, month: Int, day: Int): Calendar {
        val c = localDate(year, month, day)
        c.add(Calendar.DAY_OF_MONTH, -day(c))
        return c
    }

    private fun mondayOf(c: Calendar): Calendar {
        val m = localClock(c)
        m.add(Calendar.DAY_OF_MONTH, -day(m))
        return m
    }

    // Compare using UTC-serialized local calendar dates, so DST does not add/subtract an hour.
    private fun monday(c: Calendar): Long {
        val m = localClock(c)
        m.add(Calendar.DAY_OF_MONTH, -day(m))
        val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        utc.clear()
        utc.set(m.get(Calendar.YEAR), m.get(Calendar.MONTH), m.get(Calendar.DAY_OF_MONTH))
        return utc.timeInMillis
    }

    private fun localClock(c: Calendar): Calendar = Calendar.getInstance().apply {
        timeInMillis = c.timeInMillis
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
}
