import com.tooxtox.cafuc.TimetableData as T
import com.tooxtox.cafuc.Config
import com.tooxtox.cafuc.SchoolClock
import java.util.Calendar
import java.util.TimeZone
import java.text.SimpleDateFormat

fun main() {
    TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"))
    val a = "示例算法A★周数：1-18周 上课地点：示例教室A 教师：示例教师甲"
    val b = "示例实验B★周数：1-16双周 上课地点：示例教室B 教师：示例教师乙"
    val c = "示例专题C★周数：17-18周 上课地点：示例教室C 教师：示例教师丙"
    val d = "示例选修D★周数：3-5周 教师：示例教师丁"
    val grid = listOf(
        listOf("节次", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日"),
        listOf("1", "$a\n$b", "", "", "", "", "", ""),
        listOf("第2节", "$a\n$b", "", "", "", "", "", ""),
        listOf("3-4节", c, "", "", "", "", d, ""),
        listOf("5", "", "", "", "", "", "", "示例周末E★周数：17周 教师：示例教师戊")
    )
    val parsed = T.parse(grid)
    check(parsed.size == 5)
    val main = parsed.single { it.name == "示例算法A" }
    check(main.span == T.Span(1,2))
    check(main.room == "示例教室A" && main.teacher == "示例教师甲")
    check(main.status(17) == T.Status.CURRENT)
    check(parsed.single { it.name == "示例实验B" }.status(17) == T.Status.OTHER)
    check(parsed.single { it.name == "示例实验B" }.status(16) == T.Status.CURRENT)
    check(parsed.single { it.name == "示例周末E" }.day == 6)
    val conflicts = T.clusters(parsed)
    check(conflicts.size == 4)
    val overlap = conflicts.first()
    check(overlap.span == T.Span(1,2) && overlap.courses.size == 2 && overlap.primary(17).name == main.name)
    check(conflicts[1].span == T.Span(3,4)) // adjacent courses don't become a conflict
    check(T.clusters(listOf(main.copy(span=T.Span(1,3)), main.copy(name="交叉课", span=T.Span(3,4)))).single().span==T.Span(1,4))
    check(T.sections("第3节(10:20-11:05)") == listOf(T.Span(3,3)))
    check(T.sections("1、3-4节") == listOf(T.Span(1,1), T.Span(3,4)))
    check(T.sections("08:30-09:15").isEmpty())
    check(T.sections("13-14节").isEmpty())
    check(T.sections("5–8节") == listOf(T.Span(5,8)))

    val list = T.parse(listOf(
        listOf("星期", "节次", "课表信息"),
        listOf("星期二", "7-8节", "示例研讨F★周次：17周\n教师：示例教师己\n上课地点：示例教室D"),
        listOf("星期日", "9", "示例讲座G（9-10节）★上课地点：示例教室E"),
        listOf("星期三", "未知", "示例待核对H★周数：17周")
    ))
    check(list.size == 3)
    val f=list.single { it.name == "示例研讨F" }
    check(f.day==1 && f.span==T.Span(7,8) && f.teacher=="示例教师己")
    val g=list.single { it.name=="示例讲座G" }
    check(g.day==6 && g.span==T.Span(9,10) && g.status(17)==T.Status.UNKNOWN)
    check(list.single { it.name=="示例待核对H" }.span==null)
    check(T.best(listOf(grid, listOf(listOf("没有符合条件")))).size==5)

    val start=SimpleDateFormat("yyyy-MM-dd").parse("2026-08-31")!!.time
    val dates=T.dates(start,17)
    val fmt=SimpleDateFormat("yyyy-MM-dd")
    check(fmt.format(dates[0].time)=="2026-12-21" && fmt.format(dates[6].time)=="2026-12-27")
    check(SchoolClock.day(dates[0])==0 && SchoolClock.day(dates[6])==6)
    check(T.sectionTop(5,70,14)==294 && T.sectionTop(9,70,14)==588)
    check(T.spanHeight(T.Span(1,2),70,14)==140)
    check(T.spanHeight(T.Span(4,5),70,14)==154)

    val expected=listOf("08:30" to "09:15","09:25" to "10:10","10:20" to "11:05","11:15" to "12:00",
        "14:30" to "15:25","15:35" to "16:20","16:30" to "17:15","17:25" to "18:00",
        "19:00" to "19:45","19:50" to "20:35","20:45" to "21:30","21:35" to "22:20")
    check(Config.DEFAULT_SECTION_TIMES == expected)
    val old = expected.toMutableList().apply { this[0]="08:00" to "08:45" }
    check(T.bells(old,false,mapOf(1 to old[0]))==expected)
    check(T.bells(old,true,mapOf(1 to expected[0]))[0]==old[0])
    check(T.bells(null,false,emptyMap())==expected)
    println("PASS: genuine cache-format timetable parsing, repeated row spans, week filters, overlap groups, weekend, dates, period geometry and updated bells/manual calibration")
}
