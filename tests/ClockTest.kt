import com.tooxtox.cafuc.SchoolClock as C
import com.tooxtox.cafuc.AcademicParsers
import com.tooxtox.cafuc.LogPrivacy
import com.tooxtox.cafuc.JwptUrl
import java.util.*
import java.text.SimpleDateFormat

fun main() {
    TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"))
    fun at(s: String) = Calendar.getInstance().apply { time = SimpleDateFormat("yyyy-MM-dd HH:mm").parse(s)!! }
    val sat = at("2026-12-26 16:50")

    // 校历：9月1日所在周 / 3月1日所在周为第1周。
    check(C.term(sat) == "2026-1")
    check(C.term(at("2027-01-31 23:59")) == "2026-1")
    check(C.term(at("2027-02-28 23:59")) == "2026-1")
    check(C.term(at("2027-03-01 00:00")) == "2026-2")
    check(C.builtinSemester(at("2026-09-01 00:00")).week == 1)
    check(C.builtinSemester(at("2026-12-26 16:50")).week == 17)
    check(C.builtinSemester(at("2027-03-01 00:00")).key == "2026-2")
    check(C.builtinSemester(at("2027-03-01 00:00")).week == 1)
    check(C.overrideSemester(C.builtinSemester(sat), at("2026-12-21 00:00").timeInMillis, sat).week == 1)
    check(C.normalizeWeekStart(at("2026-09-03 12:00").timeInMillis) == at("2026-08-31 00:00").timeInMillis)
    val ics = "BEGIN:VCALENDAR\nBEGIN:VEVENT\nSUMMARY:2026-2027学年第一学期开学\nDTSTART;VALUE=DATE:20260901\nEND:VEVENT\nEND:VCALENDAR"
    check(C.importCalendarStart(ics) == at("2026-09-01 00:00").timeInMillis)
    check(C.importCalendarStart("开学,2026-09-01") == at("2026-09-01 00:00").timeInMillis)
    check(C.importCalendarStart("没有日期") == null)

    // 成绩学期 key。
    check(C.gradeKey("2026-2027", "第一学期") == "2026-1")
    check(C.gradeKey("2026", "3") == "2026-1")
    check(C.gradeKey("2026", "12") == "2026-2")
    check(C.gradeKey("", "2026-2027-2") == "2026-2")
    check(C.gradeKey("", "") == "?")

    // 考试时间：只有开始时刻按 2 小时暂估，只有日期按次日零点，支持跨夜。
    check(C.exam("2026年12月26日 14：50至16：50")!!.second == sat.timeInMillis)
    check(C.exam("2026/12/26")!!.second == at("2026-12-27 00:00").timeInMillis)
    check(C.exam("2026-12-26 23:00–01:00")!!.second == at("2026-12-27 01:00").timeInMillis)
    check(C.exam("2026-12-26 23:00:00 2026-12-27 01:00:00")!!.second == at("2026-12-27 01:00").timeInMillis)
    check(C.exam("2026-12-26 14:50")!!.second == at("2026-12-26 16:50").timeInMillis)
    check(C.exam("2026-02-30") == null && C.exam("待定") == null)

    // 周次、单双周和“还没上的课”。
    check(C.weekAt(at("2026-08-31 12:00").timeInMillis, sat) == 17)
    check(C.weeks("(1-2节)3-7周(单)，8～12双周、15") == setOf(3,5,7,8,10,12,15))
    check(C.remaining(setOf(14,17,18),17,5,1010,sat) == listOf(18))
    check(C.remaining(setOf(17),17,5,1011,sat) == listOf(17))
    check(C.remaining(setOf(17),17,6,480,sat) == listOf(17))
    check(C.endMinute("第3-4节(10:30-12:05)", emptyList()) == 725)

    val bells = C.extractSectionTimes(listOf(
        listOf("第1节", "08:00-08:45"),
        listOf("2", "08:50-09:35"),
        listOf("第3节", "09:55-10:40"),
        listOf("第4节", "10:45-11:30")
    ), "")
    check(bells[1] == ("08:00" to "08:45"))
    check(bells[2] == ("08:50" to "09:35"))
    check(bells[4] == ("10:45" to "11:30"))

    // 学业情况：总学分 + 分类进度。
    val summary = AcademicParsers.parseStudy(listOf(
        listOf("课程类别", "已获学分", "要求学分"),
        listOf("必修课", "90", "110"),
        listOf("选修课", "30.5", "50")
    ), "已获总学分 120.5\n毕业要求总学分 160")
    check(summary.earnedTotal == 120.5)
    check(summary.requiredTotal == 160.0)
    check(summary.categories.size == 2)
    check(summary.categories[0].name == "必修课" && summary.categories[0].required == 110.0)
    check(summary.categories[1].earned == 30.5)

    // 真机学业页结构：分类行的「要求学分」在「获得学分」前面，不能再读反。
    val realStudyText = ("当前所有课程 平均学分绩点（GPA）： 3.09   已获得学分：66.0\n" +
        "计划总课程 106 门 通过 30 门，未通过 0 门 ；未修 67 门； 在读 9 门！\n" +
        "通识课程 要求学分:1.0 获得学分:46.5  未获得学分:0.0 并且\n" +
        "基础通识类 要求学分:1.0 获得学分:24.5  未获得学分:0.0 并且\n" +
        "军事理论与体育 要求学分:7.0 获得学分:4.0  未获得学分:3.0\n" +
        "专业基础课程 要求学分:11.0 获得学分:6.5  未获得学分:4.5"
    ).replace(" ", "\u00A0")
    val real = AcademicParsers.parseStudy(listOf(
        listOf("修读状态", "课程名称", "学分", "课程类别")
    ), realStudyText)
    check(real.gpa == 3.09)
    check(real.earnedTotal == 66.0)
    check(real.requiredTotal == null)
    check(real.plannedCourses == 106 && real.passedCourses == 30 && real.failedCourses == 0)
    check(real.unstudiedCourses == 67 && real.studyingCourses == 9)
    check(real.categories.size == 4)
    check(real.categories[0].name == "通识课程")
    check(real.categories[0].required == 1.0 && real.categories[0].earned == 46.5)
    check(real.categories[2].required == 7.0 && real.categories[2].earned == 4.0)

    // 夏令时不引入 24 小时误差。
    TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
    check(C.weekAt(at("2026-03-02 00:00").timeInMillis, at("2026-03-09 00:00")) == 2)

    // 通知内网链接改写到教务 VPN 网关，保留路径/查询参数。
    val gateway = "https://jwpt-cafuc-edu-cn.vpn.cafuc.edu.cn:8118"
    check(JwptUrl.accessible("https://jwpt.cafuc.edu.cn/xtgl/xwck_ckXw.html?xwbh=ABC&doType=save", gateway) ==
        "$gateway/xtgl/xwck_ckXw.html?xwbh=ABC&doType=save")
    check(JwptUrl.accessible("https://www.cafuc.edu.cn/", gateway) == "https://www.cafuc.edu.cn/")
    // 手动进入后如果落到直连 jwpt.cafuc.edu.cn，自动拉取也必须沿用同一个 origin。
    val direct = "https://jwpt.cafuc.edu.cn"
    check(JwptUrl.accessible(
        "https://jwpt-cafuc-edu-cn-s.vpn.cafuc.edu.cn:8118/xsxy/xsxyqk_cxXsxyqkIndex.html?gnmkdm=N105515&layout=default",
        direct
    ) == "$direct/xsxy/xsxyqk_cxXsxyqkIndex.html?gnmkdm=N105515&layout=default")

    // 日志脱敏：无查询参数的 URL 不能递归。
    check(LogPrivacy.safeUrl("https://www.cafuc.edu.cn/") == "https://www.cafuc.edu.cn/")
    check(LogPrivacy.safeUrl("https://x/a?ticket=secret&uid=2") == "https://x/a?ticket&uid")
    check(LogPrivacy.safeUrl("https://x/" + "a".repeat(200)).length == 110)
    println("all clock / study / URL checks passed")
}
