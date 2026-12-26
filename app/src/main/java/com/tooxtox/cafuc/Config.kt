package com.tooxtox.cafuc

/**
 * 学校系统地址配置。全部为公开入口，不含任何账号信息。
 * 课表/考试的功能页地址尚未在真机登录态下核实，标 TODO 的常量请按教务系统实际地址修改。
 */
object Config {
    /** 学校官网：登录必须从这里进入，再点「网上办事大厅」等它多级跳转（用户 2026-12-26 纠正，不能直达 CAS/教务） */
    const val OFFICIAL_URL = "https://www.cafuc.edu.cn/"

    /**
     * 官网「网上办事大厅」入口的真实目标（2026-12-24 浏览器实测：官网顶部该链接指向门户 #/index1）。
     * v0.4 真机日志显示官网该元素 href=javascript:void(0)、靠页面 JS 跳转，WebView 里点击无反应；
     * 因此先在官网页尝试点击，数秒无跳转时直接导航到这个官网入口地址，随后仍等网关/CAS/门户跳转链。
     * 这不是直达 CAS/教务，只是官网入口本身指向的门户地址。
     */
    const val PORTAL_ENTRY_URL = "https://portal-cafuc-edu-cn-s.vpn.cafuc.edu.cn:8118/#/index1"

    /** 融合门户学生主页（登录成功后落地页，2026-12-24 真机浏览器实测为 #/index4） */
    const val PORTAL_URL = "https://portal-cafuc-edu-cn-s.vpn.cafuc.edu.cn:8118/#/index4"

    /**
     * CAS 地址仅作域名识别参考，v0.4 起不再直接导航到这里：
     * 真实流程是官网 → 网上办事大厅 → 网关/CAS/门户多级跳转，App 只等待并在 CAS 页出现时自动填充。
     */
    const val CAS_LOGIN_URL =
        "https://cas-cafuc-edu-cn-s.vpn.cafuc.edu.cn:8118/lyuapServer/login?service=https://portal.cafuc.edu.cn/shiro-cas"

    /** 教务系统根地址（正方教务，经学校 VPN 网关，校外可直接访问） */
    const val JWPT_BASE = "https://jwpt-cafuc-edu-cn.vpn.cafuc.edu.cn:8118"

    /** 学生成绩查询（gnmkdm 已核实） */
    const val URL_GRADES = "$JWPT_BASE/cjcx/cjcx_cxDgXscj.html?gnmkdm=N305005&layout=default"

    /** 学生学业情况查询（gnmkdm 已核实） */
    const val URL_STUDY = "$JWPT_BASE/xsxy/xsxyqk_cxXsxyqkIndex.html?echarts=1&gnmkdm=N105515&layout=default"

    /** 教学执行计划查看（gnmkdm 已核实） */
    const val URL_PLAN = "$JWPT_BASE/jxzxjhgl/jxzxjhck_cxJxzxjhckIndex.html?gnmkdm=N153540&layout=default"

    // TODO(未核实，沿用旧版): 学生课表查询。请在教务系统里打开课表页后，将实测地址填到这里或 App 内「更多→功能页地址」。
    const val URL_TIMETABLE = "$JWPT_BASE/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N2151&layout=default"

    // TODO(未核实，沿用旧版): 学生考试信息查询。请在教务系统里打开考试页后，将实测地址填到这里或 App 内「更多→功能页地址」。
    const val URL_EXAMS = "$JWPT_BASE/kwgl/kscx_cxXsksxxIndex.html?gnmkdm=N358105&layout=default"

    // TODO(未核实): 空教室查询页面地址/gnmkdm 未知，不编造。填入实测地址后，自绘筛选器与后台填表会自动启用。
    const val URL_CLASSROOM = ""

    // TODO(未核实): 培养方案/毕业要求页面地址未知，不编造。填入实测地址后再由 App 提取。
    const val URL_GRADUATION = ""

    /** 提交类功能（选课/报名/评价）直接打开教务首页，由用户在网页里操作 */
    const val URL_JWPT_HOME = "$JWPT_BASE/xtgl/index_initMenu.html"

    /**
     * 课表节次时间兜底。教务课表页若出现「第 N 节 HH:mm-HH:mm」会优先提取并保存在本机；
     * 提取不到时使用此默认表，并允许在课表页逐节手动修改。
     * TODO(真机核对): 请按中国民用航空飞行学院实际上下课时间替换。
     */
    val DEFAULT_SECTION_TIMES: List<Pair<String, String>> = listOf(
        "08:00" to "08:45", "08:50" to "09:35",
        "09:55" to "10:40", "10:45" to "11:30",
        "14:00" to "14:45", "14:50" to "15:35",
        "15:55" to "16:40", "16:45" to "17:30",
        "19:00" to "19:45", "19:50" to "20:35",
        "20:45" to "21:30", "21:35" to "22:20"
    )

    const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
}
