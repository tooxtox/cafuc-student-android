package com.tooxtox.cafuc

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Calendar

/**
 * 飞院教务 v0.2：WebView 套壳取数 + 原生自绘，完全本地运行。
 *
 * v0.2 修复（真机反馈：登录能过但四页全空）：
 * 1. WebView 不再 INVISIBLE（隐藏 WebView 会被 Chromium 节流定时器/AJAX，
 *    正方教务 jqGrid 数据靠 AJAX 异步加载，隐藏时经常不回来）；
 *    改为始终 VISIBLE 放在原生界面下层，需要操作时再提到上层。
 * 2. 提取改为 JS 内轮询等待：自动点「查询」、等 jqGrid 行数据出现再回传，
 *    最长等 25 秒；旧版固定等 1.2 秒就抓，抓到的全是空表。
 * 3. jqGrid 表头与表体是两张独立 table，旧版把第一行数据当表头导致列匹配全错；
 *    新版单独抽 htable 表头，并用 textContent（innerText 读不到隐藏列）。
 * 4. 登录判定不再只看 URL（门户 SPA 未登录也会停在 portal 域名造成误判），
 *    改为注入 JS 检查页面内容。
 * 5. 自动填充改为轮询等输入框渲染出来再填（CAS 是 SPA，onPageFinished 时输入框常还没出现）。
 * 6. 提取失败不覆盖旧缓存；每页都有原始文本兜底、诊断信息和「打开网页版」按钮，绝不白屏。
 */
class MainActivity : Activity() {

    private lateinit var store: CredentialStore
    private lateinit var root: FrameLayout
    private lateinit var column: LinearLayout
    private lateinit var webView: WebView
    private lateinit var closeWebBtn: Button
    private lateinit var contentArea: FrameLayout
    private lateinit var statusBar: TextView
    private lateinit var progress: ProgressBar
    private lateinit var webPrompt: TextView

    private var loggedIn = false
    private var currentTab = "grades"
    private var lastAutoFillAt = 0L
    private var loginCheckSeq = 0
    // v0.3 登录状态机：单飞 + 限次 + 手动兜底轮询，避免 v0.2 的循环重试
    private var loginInProgress = false
    private var loginAttempts = 0
    private var manualLoginMode = false
    private var manualPollLeft = 0
    private var checkRetriesLeft = 0
    // v0.4 真实登录流程：官网 → 网上办事大厅 → 等网关/CAS/门户多级跳转，不直达 CAS/教务
    private var entryClicked = false
    private var officialRestarts = 0
    private var loginStartedAt = 0L
    private var pendingDataRefresh = false // 门户登录后点「教务系统」应用走 SSO，落地教务再拉数据
    private var ssoAttempts = 0 // 门户里点教务应用的尝试次数（限次，防循环）
    private var casKickRestarts = 0 // 教务/提取被踢回 CAS 后从官网重走的次数（限 1 次）
    private var lastNavigationAt = 0L // 最近一次页面跳转时刻，SSO 有跳转迹象时不误判手动
    private var selectedGradeTerm: String? = null // 成绩所选学期 key，null=本学期（本机日期推算）
    private var showExamHistory = false
    private var portalRun = 0
    private var formOpen = false
    private val portalScript by lazy { assets.open("portal.js").bufferedReader().use { it.readText() } }
    private val classroomScript by lazy { assets.open("classroom.js").bufferedReader().use { it.readText() } }
    private lateinit var manualDoneBtn: Button

    private val extractQueue = ArrayDeque<Pair<String, String>>()
    private var extractingTab: String? = null
    private var extractStartedAt = 0L
    private var pendingClassroomFilters: Map<String, String> = emptyMap()
    private var pendingNoticeTitle = ""
    private var pendingNoticeUrl = ""
    private var noticeDetailFailed = false
    // 用户手动点击「进入」后实际落地的教务 origin。自动拉取必须沿用这个 origin，
    // 否则 Cookie/SSO 会话可能落在另一个域名（例如带/不带 -s 或带/不带 8118 端口）。
    private var activeJwptBase = ""
    private var selectedPlanTerm: String? = null
    private var selectedTimetableWeek: Int? = null
    private var timetableWeekend = false
    private var timetablePreviewMode = false
    private var calendarImportTerm: String? = null

    private val navButtons = mutableMapOf<String, TextView>()
    private val settingsPrefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val cachePrefs by lazy { getSharedPreferences("data_cache", MODE_PRIVATE) }
    private val debugLog by lazy { ArrayDeque<String>() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = CredentialStore(this)
        activeJwptBase = settingsPrefs.getString("active_jwpt_base", "") ?: ""
        // v0.7 抽取格式修复：清掉旧版可能存入的分页/下拉乱码缓存（账号在另一存储，不受影响）
        if (cachePrefs.getInt("cache_version", 0) != 8) {
            cachePrefs.edit().clear().putInt("cache_version", 8).apply()
        }
        buildUi()
        setupWebView()
        switchTab("grades")
        if (store.hasCredentials()) startAutoLogin() else showCredentialForm(firstTime = true)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /** 日志里脱敏：去掉 ticket/uid/verify 等敏感查询参数值，只留路径与参数名。 */
    private fun safeUrl(u: String): String = LogPrivacy.safeUrl(u)

    private fun log(msg: String) {
        val line = SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date()) + " " + msg
        synchronized(debugLog) {
            debugLog.addLast(line)
            while (debugLog.size > 60) debugLog.removeFirst()
        }
    }

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(UiPalette.BG) }
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiPalette.BG)
        }
        val titleBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(14), dp(14), dp(14))
            background = GradientDrawable().apply {
                orientation = GradientDrawable.Orientation.TL_BR
                setColors(intArrayOf(UiPalette.PRIMARY_DARK, UiPalette.PRIMARY))
            }
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(TextView(this).apply {
            text = "飞院教务"; textSize = 21f; setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
        })
        titles.addView(TextView(this).apply {
            text = "CAFUC · 中国民用航空飞行学院"; textSize = 11f
            setTextColor(Color.parseColor("#C7DEF5"))
        })
        titleBar.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        titleBar.addView(TextView(this).apply {
            text = "同步"; textSize = 12f; setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = rounded(Color.parseColor("#33FFFFFF"), 18)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            setOnClickListener {
                if (::webView.isInitialized) refreshAllData()
                else Toast.makeText(this@MainActivity, "正在准备中", Toast.LENGTH_SHORT).show()
            }
        })
        column.addView(titleBar)

        statusBar = TextView(this).apply {
            textSize = 12f; setTextColor(UiPalette.PRIMARY_DARK)
            background = rounded(UiPalette.PRIMARY_LIGHT, 14)
            setPadding(dp(12), dp(8), dp(12), dp(8)); text = "准备中…"
            maxLines = 2
        }
        column.addView(statusBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(dp(12), dp(10), dp(12), dp(4)) })

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true; visibility = View.GONE
            progressTintList = ColorStateList.valueOf(UiPalette.PRIMARY)
        }
        column.addView(progress, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(3)))

        contentArea = FrameLayout(this).apply { setBackgroundColor(UiPalette.BG) }
        column.addView(contentArea, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val navScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(UiPalette.CARD)
            elevation = dp(8).toFloat()
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        val navBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for ((key, label) in listOf(
            "grades" to "成绩", "timetable" to "课表", "exams" to "考试",
            "study" to "学业", "plan" to "计划", "classroom" to "空教室",
            "notices" to "通知", "more" to "更多")) {
            val item = TextView(this).apply {
                text = label; textSize = 13f; gravity = Gravity.CENTER
                setPadding(dp(15), dp(9), dp(15), dp(9))
                setOnClickListener { switchTab(key) }
            }
            navButtons[key] = item
            navBar.addView(item, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
        navScroll.addView(navBar)
        column.addView(navScroll)
        updateNav(currentTab)
        root.addView(column, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        closeWebBtn = appButton("关闭网页，回到 App", true) {
            showWebView(false)
            if (pendingDataRefresh && loggedIn) {
                switchTab("more")
                setStatus("已暂时离开门户。请点「融合门户」重新打开门户，再点击教务系统右侧的「进入」。")
            } else {
                switchTab(currentTab)
            }
        }.apply { visibility = View.GONE }
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        lp.bottomMargin = dp(24)
        root.addView(closeWebBtn, lp)
        manualDoneBtn = appButton("我已登录，继续", false) {
            log("手动确认已登录，立即判定")
            checkRetriesLeft = 6
            setStatus("正在确认登录状态，请稍候…")
            scheduleLoginCheck()
        }.apply { visibility = View.GONE }
        val lp2 = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp2.gravity = Gravity.BOTTOM or Gravity.END
        lp2.bottomMargin = dp(76); lp2.rightMargin = dp(16)
        root.addView(manualDoneBtn, lp2)

        // WebView 置顶时会盖住原生状态栏，手动登录/滑块/点击入口期间需要这条覆盖提示。
        webPrompt = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.WHITE)
            background = rounded(Color.parseColor("#E6083B66"), 14)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            maxLines = 5
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        val promptLp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP
            setMargins(dp(12), dp(10), dp(12), 0)
        }
        root.addView(webPrompt, promptLp)
        setContentView(root)
    }

    private fun setStatus(s: String) = runOnUiThread {
        statusBar.text = s
        if (::webPrompt.isInitialized) webPrompt.text = s
        log(s)
    }
    private fun setBusy(b: Boolean) = runOnUiThread {
        progress.visibility = if (b) View.VISIBLE else View.GONE
    }

    private fun rounded(color: Int, radiusDp: Int, strokeColor: Int? = null, strokeDp: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (strokeColor != null) setStroke(dp(strokeDp), strokeColor)
        }

    private fun appButton(text: String, primary: Boolean = true, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 13f
            setTextColor(if (primary) Color.WHITE else UiPalette.PRIMARY)
            background = rounded(
                if (primary) UiPalette.PRIMARY else UiPalette.CARD, 12,
                if (primary) null else UiPalette.BORDER
            )
            stateListAnimator = null
            minWidth = 0; minimumWidth = 0
            minHeight = 0; minimumHeight = 0
            setPadding(dp(16), dp(9), dp(16), dp(9))
            setOnClickListener { onClick() }
        }

    private fun addButton(parent: LinearLayout, text: String, primary: Boolean = true, onClick: () -> Unit) {
        parent.addView(appButton(text, primary, onClick), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4); bottomMargin = dp(8) })
    }

    private fun inputField(hint: String, value: String = "", numeric: Boolean = false): EditText =
        EditText(this).apply {
            this.hint = hint
            setText(value)
            textSize = 13f
            setTextColor(UiPalette.TEXT)
            setHintTextColor(UiPalette.MUTED)
            background = rounded(UiPalette.INPUT_BG, 10, UiPalette.BORDER)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            minHeight = 0; minimumHeight = 0
            if (numeric) inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }

    private fun chip(text: String, selected: Boolean): TextView = TextView(this).apply {
        this.text = text; textSize = 12f; gravity = Gravity.CENTER
        setTextColor(if (selected) Color.WHITE else UiPalette.MUTED)
        background = rounded(if (selected) UiPalette.PRIMARY else UiPalette.CARD, 18,
            if (selected) null else UiPalette.BORDER)
        setPadding(dp(12), dp(7), dp(12), dp(7))
    }

    private fun addChips(
        parent: LinearLayout, items: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(2), dp(2), dp(2), dp(4))
        }
        for ((key, label) in items) row.addView(chip(label, key == selected).apply {
            setOnClickListener { onSelect(key) }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, 0, dp(8), 0) })
        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
        parent.addView(scroller, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })
    }

    private fun pageHead(parent: LinearLayout, title: String, subtitle: String = "") {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(10))
        }
        box.addView(TextView(this).apply {
            text = title; textSize = 21f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(UiPalette.TEXT)
        })
        if (subtitle.isNotEmpty()) box.addView(TextView(this).apply {
            text = subtitle; textSize = 12f; setTextColor(UiPalette.MUTED)
            setPadding(0, dp(2), 0, 0)
        })
        parent.addView(box)
    }

    private fun updateNav(tab: String) {
        for ((key, view) in navButtons) {
            val selected = key == tab
            view.setTextColor(if (selected) Color.WHITE else UiPalette.MUTED)
            view.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            view.background = if (selected) rounded(UiPalette.PRIMARY, 18) else null
        }
    }

    private fun scrollContent(): LinearLayout {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(UiPalette.BG)
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(28))
        }
        scroll.addView(inner)
        contentArea.removeAllViews()
        contentArea.addView(scroll)
        return inner
    }

    private fun card(parent: LinearLayout, title: String, body: String, titleSize: Float = 15f): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(UiPalette.CARD, 16, UiPalette.BORDER)
            elevation = dp(1).toFloat()
            setPadding(dp(16), dp(13), dp(16), dp(13))
        }
        box.addView(TextView(this).apply {
            text = title; textSize = titleSize; typeface = Typeface.DEFAULT_BOLD
            setTextColor(UiPalette.TEXT)
        })
        if (body.isNotEmpty()) box.addView(TextView(this).apply {
            text = body; textSize = 13f; setTextColor(UiPalette.MUTED)
            setPadding(0, dp(6), 0, 0)
            setLineSpacing(0f, 1.25f)
        })
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.bottomMargin = dp(11)
        parent.addView(box, lp)
        return box
    }

    private fun clickableCard(parent: LinearLayout, title: String, body: String, onClick: () -> Unit) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(UiPalette.CARD, 16, UiPalette.BORDER)
            elevation = dp(1).toFloat()
            setPadding(dp(16), dp(13), dp(16), dp(13))
            setOnClickListener { onClick() }
        }
        box.addView(TextView(this).apply {
            text = title; textSize = 15f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(UiPalette.TEXT)
        })
        if (body.isNotEmpty()) box.addView(TextView(this).apply {
            text = body; textSize = 12f; setTextColor(UiPalette.MUTED)
            setPadding(0, dp(5), 0, 0)
        })
        parent.addView(box, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })
    }

    private fun addProgressRow(
        parent: LinearLayout, label: String, earned: Double, required: Double,
        color: Int = UiPalette.PRIMARY
    ) {
        val pct = if (required > 0) (earned / required * 100).coerceIn(0.0, 100.0) else 0.0
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(7))
        }
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        line.addView(TextView(this).apply {
            text = label; textSize = 13f; setTextColor(UiPalette.TEXT)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val value = TextView(this).apply {
            text = if (required > 0)
                "已获 ${fmtNum(earned)} / 要求 ${fmtNum(required)} 学分 · ${pct.toInt()}%"
            else "已获 ${fmtNum(earned)} / 要求 0 学分 · 未设学分要求"
            textSize = 11f; setTextColor(UiPalette.MUTED)
        }
        line.addView(value)
        box.addView(line)
        if (required > 0) {
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progress = (pct * 10).toInt()
                progressTintList = ColorStateList.valueOf(color)
                background = rounded(UiPalette.BORDER, 4)
                minHeight = dp(8); minimumHeight = dp(8)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(8)
                ).apply { topMargin = dp(4) }
            }
            box.addView(bar)
        }
        parent.addView(box)
    }

    private fun fmtNum(v: Double): String =
        if (v == v.toLong().toDouble()) v.toLong().toString() else String.format(Locale.CHINA, "%.1f", v)

    // ---------- 账号表单 ----------

    private fun showCredentialForm(firstTime: Boolean) {
        timetablePreviewMode = false
        formOpen = true
        showWebView(false)
        val inner = scrollContent()
        pageHead(inner,
            if (firstTime) "绑定教务账号" else "修改账号",
            "账号密码只在本机 Android Keystore 加密保存，不外发")
        val box = card(inner, "登录信息",
            "从学校官网 → 网上办事大厅 → 统一身份认证进入；滑块验证码需要手动拖动。")
        box.addView(TextView(this).apply {
            text = "学号 / 统一身份认证账号"; textSize = 12f; setTextColor(UiPalette.MUTED)
            setPadding(0, dp(8), 0, dp(3))
        })
        val userInput = inputField("学号 / 统一身份认证账号", store.username() ?: "")
        box.addView(userInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        box.addView(TextView(this).apply {
            text = "密码"; textSize = 12f; setTextColor(UiPalette.MUTED)
            setPadding(0, dp(10), 0, dp(3))
        })
        val passInput = inputField("密码").apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        box.addView(passInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        addButton(inner, "保存并登录", true) {
            val u = userInput.text.toString().trim()
            val p = passInput.text.toString()
            if (u.isEmpty() || p.isEmpty()) {
                Toast.makeText(this@MainActivity, "账号和密码不能为空", Toast.LENGTH_SHORT).show()
                return@addButton
            }
            if (store.username() != u) {
                cachePrefs.edit().clear().putInt("cache_version", 8).apply()
                activeJwptBase = ""
                settingsPrefs.edit().remove("active_jwpt_base").apply()
                selectedGradeTerm = null; showExamHistory = false
                CookieManager.getInstance().removeAllCookies(null)
            }
            try {
                store.save(u, p)
            } catch (e: Exception) {
                log("保存账号失败: ${e.javaClass.simpleName}")
                Toast.makeText(this@MainActivity, "保存账号失败，请重试", Toast.LENGTH_LONG).show()
                return@addButton
            }
            loggedIn = false; lastAutoFillAt = 0
            startAutoLogin(force = true)
        }
        if (packageName.endsWith(".weektest")) {
            addButton(inner, "先体验新课表（虚构示例）", false) {
                timetablePreviewMode = true
                selectedTimetableWeek = null
                timetableWeekend = false
                switchTab("timetable")
                setStatus("虚构示例 · 不连接学校、不保存示例数据")
            }
        }
        setStatus("请填写学号和密码，然后点击「保存并登录」；保存后会打开学校官网。")
    }

    // ---------- WebView 与登录 ----------

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView = WebView(this)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            userAgentString = Config.DESKTOP_UA
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            // 后台取数时页面在原生界面下层，允许其正常跑定时器/AJAX
            mediaPlaybackRequiresUserGesture = false
            // 官网入口可能 window.open 新窗口：允许并在 onCreateWindow 里同窗打开，避免点击被吞
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.addJavascriptInterface(Bridge(), "CafucBridge")
        webView.webChromeClient = object : WebChromeClient() {
            // 页面 window.open / target=_blank 时把目标 URL 加载进当前 WebView，不丢跳转
            override fun onCreateWindow(
                view: WebView, isDialog: Boolean, isUserGesture: Boolean,
                resultMsg: android.os.Message
            ): Boolean {
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                val popup = WebView(this@MainActivity)
                // 弹窗 WebView 也要同等配置（桌面 UA/JS/DomStorage/第三方 Cookie），
                // 否则门户应用 window.open 的 SSO 跳转会在弹窗里丢 Cookie/打不开
                popup.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    userAgentString = Config.DESKTOP_UA
                }
                CookieManager.getInstance().setAcceptThirdPartyCookies(popup, true)
                var redirected = false
                popup.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        v: WebView, request: WebResourceRequest
                    ): Boolean {
                        if (!request.isForMainFrame || request.url.scheme !in listOf("http", "https")) return false
                        if (!redirected) {
                            redirected = true
                            webView.loadUrl(request.url.toString())
                        }
                        return true

                    }
                    override fun onPageStarted(v: WebView, url: String, fav: android.graphics.Bitmap?) {
                        // window.open 的首个 URL 不走 shouldOverrideUrlLoading，在这里转同窗
                        if (!redirected && url.startsWith("http")) {
                            redirected = true
                            log("新窗口首跳改为同窗打开: " + safeUrl(url))
                            v.stopLoading()
                            webView.loadUrl(url)
                        }
                    }
                }
                transport.webView = popup
                resultMsg.sendToTarget()
                return true
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView, request: WebResourceRequest): Boolean {
                if (request.isForMainFrame) lastNavigationAt = System.currentTimeMillis()
                log("跳转: " + safeUrl(request.url.toString()))
                return false // 不拦截，让网关/CAS/门户自己跳完
            }

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                lastNavigationAt = System.currentTimeMillis()
                log("开始加载: " + safeUrl(url))
                if (loginInProgress && !loggedIn) {
                    when {
                        url == "about:blank" || url.isBlank() ->
                            setStatus("网关中转中，等待跳转…")
                        url.contains("www.cafuc.edu.cn") ->
                            setStatus("已打开学校官网，准备进入网上办事大厅…")
                        url.contains("cas-") || url.contains("lyuapServer") ->
                            setStatus("已跳转到统一身份认证，等待登录页…")
                        url.contains("portal-") ->
                            setStatus("已跳转到融合门户，等待加载完成…")
                        isJwptUrl(url) ->
                            setStatus("已进入教务系统，等待加载…")
                        url.contains("vpn.cafuc.edu.cn") ->
                            setStatus("学校网关跳转中，请稍等…")
                    }
                } else if (pendingDataRefresh && loggedIn) {
                    when {
                        url.contains("authserver", true) || url.contains("auth-cafuc", true) ||
                            url.contains("cas-", true) || url.contains("lyuapServer", true) ->
                            setStatus("正在打开认证登录页，请稍候…")
                        url.contains("/sso/jznewsixlogin", true) ->
                            setStatus("正在进入教务系统，请稍候…")
                        url.contains("xtgl/index_initMenu.html") ->
                            setStatus("已进入教务首页，正在准备拉取数据…")
                    }
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                CookieManager.getInstance().flush()
                log("页面完成: " + safeUrl(url))
                handlePageFinished(url)
            }

            override fun onReceivedError(
                view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    log("加载错误 ${error.errorCode} ${error.description} ${safeUrl(request.url.toString())}")
                    setStatus("页面加载失败（${error.description}），检查网络后点刷新重试")
                    setBusy(false)
                    if (extractingTab == "noticeDetail") {
                        extractingTab = null
                        noticeDetailFailed = true
                        if (currentTab == "noticeDetail") switchTab("noticeDetail")
                    }
                }
            }
        }
        // 关键修复：WebView 保持 VISIBLE，放在原生界面下层（column 不透明遮住它），
        // 避免 INVISIBLE 时 Chromium 节流导致 jqGrid AJAX 数据不回来。
        root.addView(webView, 0, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun showWebView(show: Boolean) {
        if (show) {
            webView.bringToFront()
            webPrompt.text = statusBar.text
            webPrompt.visibility = View.VISIBLE
            webPrompt.bringToFront()
            closeWebBtn.visibility = View.VISIBLE
            closeWebBtn.bringToFront()
            if (manualLoginMode) {
                manualDoneBtn.visibility = View.VISIBLE; manualDoneBtn.bringToFront()
            } else {
                manualDoneBtn.visibility = View.GONE
            }
        } else {
            webPrompt.visibility = View.GONE
            closeWebBtn.visibility = View.GONE
            manualDoneBtn.visibility = View.GONE
            column.bringToFront()
        }
    }

    private fun startAutoLogin(force: Boolean = false) {
        if (loginInProgress && !force) {
            log("自动登录进行中，忽略重复触发")
            return
        }
        if (!store.hasCredentials()) { showCredentialForm(firstTime = true); return }
        loginInProgress = true
        formOpen = false
        manualLoginMode = false
        loginAttempts = 0
        officialRestarts = 0
        entryClicked = false
        ssoAttempts = 0
        pendingDataRefresh = false
        activeJwptBase = ""
        settingsPrefs.edit().remove("active_jwpt_base").apply()
        lastAutoFillAt = 0
        loginStartedAt = System.currentTimeMillis()
        setBusy(true)
        setStatus("正在打开学校官网，请稍候…")
        showWebView(false)
        // 真实流程（用户纠正）：从官网进入，点「网上办事大厅」，再耐心等它多级跳转；
        // 不能直达 CAS/教务。跳转期间不重载、不急判定，避免打断网关跳转链。
        log("登录流程启动：打开官网 " + Config.OFFICIAL_URL)
        webView.loadUrl(Config.OFFICIAL_URL)
        // 总看门狗：120 秒还没登录成功且不在手动模式 -> 显示网页手动兜底（不重载打断）
        webView.postDelayed({
            if (loginInProgress && !loggedIn && !manualLoginMode &&
                System.currentTimeMillis() - loginStartedAt >= 115000) {
                enterManualLogin("等待跳转时间较久")
            }
        }, 120000)
    }

    private fun handlePageFinished(url: String) {
        val uri = android.net.Uri.parse(url)
        val host = uri.host.orEmpty()
        val isCas = host.startsWith("cas-") || host == "cas.cafuc.edu.cn" ||
            uri.path.orEmpty().contains("lyuapServer")
        val isOfficial = host == "www.cafuc.edu.cn" || host == "cafuc.edu.cn"
        val isJwpt = isJwptUrl(url)
        val isPortal = host.startsWith("portal-") || host == "portal.cafuc.edu.cn"
        val isAuthServer = host.contains("authserver", true) ||
            host.contains("auth-cafuc", true) ||
            url.contains("authserver", true)

        when {
            // 网关 SSO 中转页：只等待，不判失败、不重载
            url == "about:blank" || url.isBlank() -> {
                log("网关中转页 about:blank，等待跳转完成")
                setStatus("网关中转中，等待跳转…")
            }
            // 门户登录后的“进入”由用户手动点击。这里只展示页面和明确提示，
            // 不再自动点击、不再因 authserver/CAS 登录而重走官网流程。
            pendingDataRefresh && loggedIn -> {
                when {
                    isJwpt && url.contains("xtgl/index_initMenu.html") -> {
                        beginJwptDataPull()
                    }
                    isAuthServer || isCas -> {
                        setBusy(false)
                        showWebView(true)
                        setStatus("首次进入需在认证页再登录一次；登录完成后请回到门户，再点一次教务系统右侧的「进入」")
                    }
                    isPortal -> {
                        setBusy(false)
                        showWebView(true)
                        setStatus("门户已登录，请点击教务系统右侧的「进入」；首次进入如出现认证页，请登录后再点一次")
                    }
                    isJwpt -> {
                        setBusy(false)
                        showWebView(true)
                        setStatus("已打开教务页面，正在等待进入教务首页；如要求登录，请先手动登录后按提示操作")
                    }
                    else -> {
                        setBusy(false)
                        showWebView(true)
                        setStatus("正在等待教务认证页面，请完成页面上的手动操作；完成后回到门户再点一次「进入」")
                    }
                }
            }
            isOfficial && !loggedIn -> {
                setStatus("官网已打开，正在进入网上办事大厅…")
                clickPortalEntry()
            }
            isCas -> {
                if (loggedIn) { // 数据阶段会话过期：仍保留原来的限次重走官网兜底
                    loggedIn = false; extractingTab = null; extractQueue.clear()
                    pendingDataRefresh = false
                    if (casKickRestarts < 1) {
                        casKickRestarts++
                        log("被踢回 CAS，从官网重走完整流程（第 $casKickRestarts 次）url=" + safeUrl(url))
                        setStatus("教务会话已过期，正在重新打开官网登录流程…")
                        startAutoLogin(force = true)
                    } else {
                        log("再次被踢回 CAS，进手动模式 url=" + safeUrl(url))
                        enterManualLogin("教务会话需要重新登录")
                    }
                    return
                }
                setStatus("已到统一身份认证登录页，正在自动填写；请拖动滑块完成验证，完成后会自动继续")
                maybeAutoFill()
            }
            extractingTab != null && (isJwpt || extractingTab == "noticeDetail") -> injectExtractor()
            !loggedIn && (url.contains("portal-") || isJwpt ||
                url.contains("vpn.cafuc.edu.cn")) -> {
                // 门户 SPA 渲染慢：耐心判定，unknown 多等几轮，不急着判失败/重载
                setStatus("已跳转到融合门户，等待学生主页加载…")
                checkRetriesLeft = 15
                webView.postDelayed({ scheduleLoginCheck() }, 2000)
            }
        }
    }

    private fun isJwptUrl(url: String): Boolean {
        val host = android.net.Uri.parse(url).host.orEmpty().lowercase()
        return host.startsWith("jwpt-") || host == "jwpt.cafuc.edu.cn"
    }

    /** 用户手动点击「进入」并真正落到教务首页后，才开始后台拉取全部数据。 */
    private fun beginJwptDataPull() {
        if (!pendingDataRefresh) return
        // 以实际落地 origin 为准：手动进入能打开页面，说明 SSO 会话绑定在这个 origin 上。
        // 后续成绩/课表等自动拉取全部沿用同一 origin，避免 Cookie 因域名/端口不同而丢失。
        val landed = webView.url.orEmpty()
        val uri = android.net.Uri.parse(landed)
        val host = uri.host.orEmpty().lowercase()
        if (uri.scheme in listOf("http", "https") &&
            (host.startsWith("jwpt-") || host == "jwpt.cafuc.edu.cn")) {
            val port = if (uri.port >= 0) ":${uri.port}" else ""
            activeJwptBase = "${uri.scheme}://${uri.host}$port"
            settingsPrefs.edit().putString("active_jwpt_base", activeJwptBase).apply()
            log("教务落地 origin=${safeUrl(activeJwptBase)}，后续自动拉取沿用该域名")
        }
        pendingDataRefresh = false
        manualLoginMode = false
        jwptCheckRetriesLeft = 0
        casKickRestarts = 0
        extractingTab = null
        extractQueue.clear()
        CookieManager.getInstance().flush()
        showWebView(false)
        setBusy(true)
        setStatus("已进入教务首页，正在按当前教务域名拉取成绩、课表等数据，请稍候，不要关闭 App")
        refreshAllData()
        switchTab(currentTab)
    }

    /**
     * 在官网页面里找「网上办事大厅」入口并进入；轮询等元素渲染，最长约 18 秒。
     * v0.4 真机日志：匹配到的元素 href=javascript:void(0)，普通 click() 后无任何跳转。
     * 修复：收集全部匹配元素并记录 href/onclick/target，优先选真实 http 目标；
     * 用完整鼠标事件序列触发；若只有 javascript:void(0) 元素，仍触发其事件，
     * 并由 Kotlin 侧看门狗在数秒无跳转时导航到官网入口真实目标 PORTAL_ENTRY_URL（#/index1），
     * 随后继续等网关/CAS/门户跳转链（不是直达 CAS/教务）。
     */
    private fun clickPortalEntry() {
        if (entryClicked) { log("网上办事大厅已点击，等待跳转"); return }
        entryClicked = true
        val js = """
            (function(){
              var tries = 0;
              function fire(el){
                var opts = {bubbles:true, cancelable:true, view:window};
                ['mouseover','mousedown','mouseup'].forEach(function(n){
                  try { el.dispatchEvent(new MouseEvent(n, opts)); } catch(e) {}
                });
                try { el.click(); } catch(e) {}
              }
              var timer = setInterval(function(){
                tries++;
                var els = document.querySelectorAll('a, button, [onclick]');
                var matches = [];
                for (var i = 0; i < els.length; i++) {
                  var txt = (els[i].innerText || els[i].textContent || '').trim();
                  if (txt.indexOf('网上办事大厅') >= 0 && txt.length < 30) matches.push(els[i]);
                }
                if (matches.length) {
                  clearInterval(timer);

                  var real = null;
                  for (var j = 0; j < matches.length; j++) {
                    var h = matches[j].href || '';
                    if (h.indexOf('http') === 0 && h.indexOf('javascript') < 0) { real = matches[j]; break; }
                  }
                  var el = real || matches[0];
                  CafucBridge.onEntryClick('clicked:' + el.tagName);
                  el.removeAttribute('target');
                  fire(el);
                  return;
                }
                if (tries >= 30) {
                  clearInterval(timer);
                  CafucBridge.onEntryClick('not-found');
                }
              }, 600);
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    /**
     * 登录判定：单次注入、Kotlin 侧调度重试。
     * v0.2 用 JS 内 700ms×12 长轮询，期间页面被网关跳到 about:blank，
     * location.href 变成 about:blank 且文本为空，最终误报 ok=false 并触发循环重载。
     * 新版每次只查当前页面状态：loggedin / needlogin / unknown(SPA 还没渲染完，稍后再查)。
     */
    private fun scheduleLoginCheck() {
        val cur = webView.url ?: ""
        if (cur.isBlank() || cur == "about:blank") {
            log("判定跳过：当前为中转页 $cur")
            return
        }
        val seq = ++loginCheckSeq
        val js = """
            (function(){
              var t = document.body ? (document.body.innerText || '') : '';
              var hasPass = !!document.querySelector('input[type=password]');
              var logged = !hasPass && (t.indexOf('学生主页') >= 0 || t.indexOf('应用中心') >= 0 ||
                           t.indexOf('事务中心') >= 0 || t.indexOf('教务系统') >= 0);
              var need = hasPass || t.indexOf('请输入您的账号') >= 0 ||
                         (t.indexOf('统一身份认证') >= 0 && t.indexOf('登录') >= 0);
              var state = logged ? 'loggedin' : (need ? 'needlogin' : 'unknown');
              CafucBridge.onLoginCheck($seq, state, location.href, t.slice(0, 160));
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    /** 自动登录限次失败后进入手动模式：网页置顶，用户手动登录/拖滑块，后台轮询自动续上。 */
    private fun enterManualLogin(reason: String) {
        manualLoginMode = true
        manualPollLeft = 60 // 3 秒一次，最长约 3 分钟
        setBusy(false)
        setStatus(reason + "。请在网页里手动输入账号密码并拖动滑块完成登录，登录成功后会自动继续；完成后也可点「我已登录，继续」。")
        showWebView(true)
        pollManualLogin()
    }

    private fun pollManualLogin() {
        webView.postDelayed({
            if (!manualLoginMode || loggedIn) return@postDelayed
            if (manualPollLeft-- <= 0) {
                log("手动登录轮询超时")
                setStatus("还没检测到登录成功，登录后点「我已登录，继续」或「更多→重新登录」")
                return@postDelayed
            }
            checkRetriesLeft = 0
            scheduleLoginCheck()
            pollManualLogin()
        }, 3000)
    }

    /** 自动填充：轮询等 CAS SPA 输入框渲染出来再填，填完点登录；滑块出现时显示页面。 */
    private fun maybeAutoFill() {
        val now = System.currentTimeMillis()
        if (now - lastAutoFillAt < 6000) { log("自动填充节流，跳过"); return }
        lastAutoFillAt = now
        val user = store.username(); val pass = store.password()
        if (user.isNullOrEmpty() || pass.isNullOrEmpty()) {
            setStatus("未保存账号，请先输入"); showCredentialForm(firstTime = true); return
        }
        setStatus("正在自动填写账号密码，请稍候…出现滑块后请拖动完成验证。")
        showWebView(true)
        val js = """
            (function(){
              var tries = 0;
              function setVal(el, v){
                var proto = Object.getPrototypeOf(el);
                var desc = Object.getOwnPropertyDescriptor(proto, 'value');
                if (desc && desc.set) desc.set.call(el, v); else el.value = v;
                el.dispatchEvent(new Event('input', {bubbles:true}));
                el.dispatchEvent(new Event('change', {bubbles:true}));
              }
              var timer = setInterval(function(){
                tries++;
                var passEl = document.querySelector('input[type=password]');
                var userEl = null;
                document.querySelectorAll('input').forEach(function(el){
                  var t = (el.type || '').toLowerCase();
                  if (t !== 'text' && t !== '') return;
                  var hint = (el.placeholder || '') + (el.name || '') + (el.id || '');
                  if (/账号|学号|user|account|login/i.test(hint)) userEl = el;
                  else if (!userEl && el.offsetParent !== null) userEl = el;
                });
                if (userEl && passEl) {
                  clearInterval(timer);
                  if (userEl.value && passEl.value) {
                    CafucBridge.onAutoFill('already-filled'); return;
                  }
                  setVal(userEl, ${JSONObject.quote(user)});
                  setVal(passEl, ${JSONObject.quote(pass)});
                  document.querySelectorAll('input[type=checkbox]').forEach(function(c){
                    if (!c.checked) c.click();
                  });
                  CafucBridge.onAutoFill('filled');
                  setTimeout(function(){
                    var btns = document.querySelectorAll('button, input[type=submit], a, div, span');
                    for (var i = 0; i < btns.length; i++) {
                      var txt = (btns[i].innerText || btns[i].value || '').trim();
                      if (txt === '登录' || txt === '登 录') { btns[i].click(); return; }
                    }
                    CafucBridge.onAutoFill('no-button');
                  }, 700);
                } else if (tries >= 25) {
                  clearInterval(timer);
                  CafucBridge.onAutoFill('no-inputs');
                }
              }, 600);
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    // ---------- 数据提取 ----------

    private fun refreshAllData() {
        if (!loggedIn) { startAutoLogin(); return }
        extractQueue.clear()
        for (tab in listOf("grades", "study", "timetable", "exams", "plan", "notices")) {
            val url = featureUrl(tab)
            if (url.isNotBlank()) extractQueue.add(tab to url)
        }
        nextExtraction()
    }

    private fun featureUrl(tab: String): String {
        val fallback = when (tab) {
            "grades" -> Config.URL_GRADES
            "study" -> Config.URL_STUDY
            "plan" -> Config.URL_PLAN
            "timetable" -> Config.URL_TIMETABLE
            "exams" -> Config.URL_EXAMS
            "classroom" -> Config.URL_CLASSROOM
            "graduation" -> Config.URL_GRADUATION
            "notices" -> Config.URL_JWPT_HOME
            "noticeDetail" -> pendingNoticeUrl
            else -> ""
        }
        val configured = settingsPrefs.getString("url_$tab", fallback)?.trim().orEmpty()
        if (configured.isEmpty()) return ""
        val base = activeJwptBase.ifBlank { Config.JWPT_BASE }
        return JwptUrl.accessible(configured, base)
    }

    private fun startSingleExtraction(tab: String) {
        val url = featureUrl(tab)
        if (url.isBlank()) {
            Toast.makeText(this, "这个功能页地址尚未配置，请在「更多→功能页地址」填写实测地址", Toast.LENGTH_LONG).show()
            return
        }
        if (extractingTab != null) {
            Toast.makeText(this, "正在拉取${tabLabel(extractingTab)}，请稍候", Toast.LENGTH_SHORT).show()
            return
        }
        extractQueue.clear()
        extractQueue.add(tab to url)
        nextExtraction()
    }

    /** 通知/教务网页链接统一改写到本次手动进入后实际落地的教务域名。 */
    private fun accessibleJwptUrl(url: String): String =
        JwptUrl.accessible(url, activeJwptBase.ifBlank { Config.JWPT_BASE })

    private fun openNoticeDetail(title: String, url: String) {
        if (extractingTab != null) {
            Toast.makeText(this, "正在拉取${tabLabel(extractingTab)}，请稍候", Toast.LENGTH_SHORT).show()
            return
        }
        val target = accessibleJwptUrl(url)
        pendingNoticeTitle = title
        pendingNoticeUrl = target
        noticeDetailFailed = false
        extractingTab = "noticeDetail"
        extractStartedAt = System.currentTimeMillis()
        currentTab = "noticeDetail"
        updateNav("notices")
        formOpen = false
        showWebView(false)
        setBusy(true)
        setStatus("正在打开通知：${title.take(24)}…")
        scrollContent().let { inner ->
            card(inner, title, "正在加载正文…")
        }
        webView.loadUrl(target)
        webView.postDelayed({
            if (extractingTab == "noticeDetail") {
                log("通知正文提取超时")
                extractingTab = null
                noticeDetailFailed = true
                setBusy(false)
                setStatus("通知正文自动提取超时，可打开网页版或重试")
                if (currentTab == "noticeDetail") switchTab("noticeDetail")
            }
        }, 50000)
    }

    private fun nextExtraction() {
        if (extractingTab != null) return
        val next = extractQueue.removeFirstOrNull()
        if (next == null) {
            setBusy(false); setStatus("数据已更新完成，可继续查看 · " + nowText())
            switchTab(currentTab); return
        }
        extractingTab = next.first
        extractStartedAt = System.currentTimeMillis()
        setBusy(true)
        setStatus("正在拉取${tabLabel(next.first)}，请稍候，不要关闭 App")
        log("提取 ${next.first}: ${next.second}")
        webView.loadUrl(next.second)
        // Kotlin 侧超时兜底 50 秒（JS 轮询最长约 36 秒）
        webView.postDelayed({
            if (extractingTab == next.first) {
                log("提取超时: ${next.first}")
                setStatus("${tabLabel(next.first)}拉取超时，已跳过（可点刷新重试）")
                extractingTab = null; nextExtraction()
            }
        }, 50000)
    }

    private fun tabLabel(tab: String?) = when (tab) {
        "grades" -> "成绩"; "study" -> "学业"; "timetable" -> "课表"
        "exams" -> "考试"; "plan" -> "教学执行计划"; "classroom" -> "空教室"
        "notices" -> "通知公告"; "noticeDetail" -> "通知正文"; "graduation" -> "毕业要求"
        else -> tab ?: ""
    }

    /**
     * 提取脚本：轮询等待数据。
     * v0.7 修复（真机成绩页全是「共0页152030...」乱码）：
     * - 单元格文本先剔除 select/input/button，分页条与学年学期下拉的选项数字串不再混入；
     * - 跳过 jqGrid 分页表(.ui-jqgrid-pager)，dataRows 只数 jqGrid 数据行(jqgrow)/
     *   课表课程单元格，不再被分页行骗到「已有数据」而提前结束、错过 AJAX 返回；
     * - 成绩页把学年/学期下拉设为全部并反复点查询，等查询后数据稳定再回传；
     * - 表格按 rowspan/colspan 展开成规整网格，课表星期/节次列不再错位。
     */
    private fun injectExtractor() {
        val tab = extractingTab ?: return
        if (tab == "notices") { injectNoticesExtractor(); return }
        val classroomHelper = if (tab == "classroom") classroomScript else ""
        val classroomFilters = JSONObject(pendingClassroomFilters).toString()
        val js = """
            (function(){
              if (window.__cafucExtracting) return;
              window.__cafucExtracting = true;
              $classroomHelper
              var TAB = ${JSONObject.quote(tab)};
              var CLASSROOM_FILTERS = $classroomFilters;
              var filterReport = '';
              var queryClicks = 0, lastQueryTry = -99, tries = 0;
              var pages = {}, waitingFor = 0;
              function collectPages(tables) {
                if (TAB !== 'grades' && TAB !== 'exams' && TAB !== 'plan' && TAB !== 'classroom') return true;
                var grid = document.querySelector('table.ui-jqgrid-btable');
                var body = tables.find(t => grid && t.id === grid.id && /btable/.test(t.cls));
                if (!body || !grid.p || !grid.p.lastpage || !window.jQuery) return true;
                var page = Number(grid.p.page), last = Number(grid.p.lastpage);
                if (grid.grid && grid.grid.hDiv && grid.grid.hDiv.loading) return false;
                if (waitingFor && page !== waitingFor && tries < 45) return false;
                pages[page] = body.rows;
                // 每抓一页就合并已有分页，超时兜底时也不会丢掉已读取的成绩。
                body.rows = [].concat.apply([], Object.keys(pages).map(k => pages[k]));
                if (page < last && tries < 40 && !pages[page+1]) {
                  waitingFor = page + 1;
                  lastQueryTry = tries;
                  jQuery(grid).trigger('reloadGrid', [{page:waitingFor}]);
                  return false;
                }
                return true;
              }
              function cellText(c){
                if (TAB === 'timetable') {
                  var parts = c.querySelectorAll('.kbcontent');
                  if (parts.length) return Array.from(parts).map(function(n){
                    var copy = n.cloneNode(true);
                    copy.querySelectorAll('[title]').forEach(function(f){
                      if (/^(周数|上课地点|教师|校区)$/.test(f.title) && !f.textContent.includes(f.title))
                        f.textContent = ' ' + f.title + '：' + f.textContent;
                    });
                    return copy.textContent.trim().replace(/\s+/g,' ');
                  }).join('\n');
                }
                var clone = c.cloneNode(true);
                clone.querySelectorAll('select,input,button,script,style,textarea')
                  .forEach(function(n){ n.remove(); });
                return (clone.textContent || '').trim().replace(/\s+/g, ' ');
              }
              function collect(){
                var tables = [];
                document.querySelectorAll('table').forEach(function(t){
                  if (t.closest && t.closest('.ui-jqgrid-pager,.ui-pg-table')) return;
                  if (/pager/.test(t.className || '')) return;
                  var rows = [], rowCls = [], spans = {};
                  var trs = t.rows;
                  for (var r = 0; r < trs.length; r++) {
                    var cells = [], col = 0;
                    var tds = trs[r].cells;
                    for (var c = 0; c < tds.length; c++) {
                      while (spans[col] && spans[col].left > 0) {
                        cells[col] = spans[col].text; spans[col].left--; col++;
                      }
                      var txt = cellText(tds[c]);
                      var rs = tds[c].rowSpan || 1, cs = tds[c].colSpan || 1;
                      for (var k = 0; k < cs; k++) {
                        cells[col] = txt;
                        if (rs > 1) spans[col] = {text: txt, left: rs - 1};
                        col++;
                      }
                    }
                    while (spans[col] && spans[col].left > 0) {
                      cells[col] = spans[col].text; spans[col].left--; col++;
                    }
                    for (var m = 0; m < cells.length; m++) if (cells[m] == null) cells[m] = '';
                    if (cells.length && cells.some(function(x){ return x; })) {
                      rows.push(cells); rowCls.push(trs[r].className || '');
                    }
                  }
                  if (rows.length) tables.push({
                    cls: t.className || '', id: t.id || '', rows: rows, rowCls: rowCls});
                });
                return tables;
              }
              function isJunk(r){
                var j = r.join('');
                return /共\d+页/.test(j) ||
                       /没有符合条件|暂无数据|无记录/.test(j);
              }
              function dataRowCount(tables){
                var n = 0, regular = 0;
                var generic = TAB === 'plan' || TAB === 'classroom' || TAB === 'graduation';
                tables.forEach(function(t){
                  if (/htable|pager|ui-pg-table/.test(t.cls)) return;
                  t.rows.forEach(function(r, idx){
                    if (isJunk(r)) return;
                    if (TAB === 'timetable') {
                      r.forEach(function(c){
                        if (/上课地点|周数[:：]/.test(c)) n++;
                      });
                    } else if (/btable/.test(t.cls)) {
                      if (/jqgrow/.test(t.rowCls[idx] || '') && r.length >= 4) n++;
                    } else if (TAB === 'study') {
                      if (r.join('').length > 3) n++;
                    } else if (generic) {
                      if (r.join('').replace(/\s/g, '').length > 3) regular++;
                    }
                  });
                });
                // 普通表格首行通常是表头，等待去掉表头后仍有数据行。
                if (generic && n === 0) return Math.max(0, regular - 1);
                return n;
              }
              function tryQuery(){
                if (TAB === 'classroom' && window.__cafucFillClassroom) {
                  filterReport = window.__cafucFillClassroom(CLASSROOM_FILTERS);
                }
                if (TAB === 'grades' || TAB === 'plan') {
                  // 学年/学期下拉设为全部（空值或「全部」选项），查询全部学期
                  document.querySelectorAll('select').forEach(function(s){
                    var key = (s.id || '') + ' ' + (s.name || '');
                    if (!/(^|\s)(xnm?|xqm?)(\s|$)/i.test(key)) return;
                    for (var i = 0; i < s.options.length; i++) {
                      if (s.options[i].value === '' ||
                          /全部/.test(s.options[i].text || '')) {
                        s.selectedIndex = i; break;
                      }
                    }
                    s.dispatchEvent(new Event('change', {bubbles:true}));

                  });
                }
                if (TAB === 'grades' || TAB === 'plan') {
                  document.querySelectorAll('.ui-pg-selbox').forEach(function(s){
                    var max = Array.from(s.options).map(o=>Number(o.value)).filter(n=>n>0 && n<=1000).sort((a,b)=>b-a)[0];
                    if (max && Number(s.value)!==max) { s.value=String(max); s.dispatchEvent(new Event('change',{bubbles:true})); }
                  });
                }
                var btn = document.getElementById('search_go') ||
                          document.getElementById('btn_cx') ||
                          document.querySelector('button[name=searchButton]');
                if (!btn) {
                  var btns = document.querySelectorAll('button, a, input[type=button]');
                  for (var i = 0; i < btns.length; i++) {
                    var txt = (btns[i].innerText || btns[i].value || '').trim();
                    if (txt === '查询' || txt === '查 询') { btn = btns[i]; break; }
                  }
                }
                if (btn) { queryClicks++; lastQueryTry = tries; btn.click(); }
              }
              var timer = setInterval(function(){
                tries++;
                var tables = collect();
                var rows = dataRowCount(tables);
                if (TAB !== 'noticeDetail' &&
                    (tries === 2 || ((tries === 7 || tries === 14) && rows === 0)) &&
                    (TAB === 'grades' || TAB === 'plan' || TAB === 'classroom' || rows === 0)) tryQuery();

                var bodyText = document.body ? (document.body.innerText || '') : '';
                var article = document.querySelector('#vsb_content,.v_news_content,.article,.content,.detail-content,.wp_articlecontent');
                var text = TAB === 'noticeDetail' && article
                  ? (article.innerText || article.textContent || '') : bodyText;
                // 查询点击后至少等约 3 秒让 AJAX 返回，避免只抓到默认数据。
                var settled = tries >= (TAB === 'grades' ? 6 : 2) && tries - lastQueryTry >= 4 &&
                  !(window.jQuery && jQuery.active) && !document.querySelector('[aria-busy=true]');
                var emptyClassroom = TAB === 'classroom' && queryClicks > 0 && tries - lastQueryTry >= 6;
                var enough = settled && (rows >= 1 || emptyClassroom ||
                              (TAB === 'study' && text.length > 400 && text.indexOf('学分') >= 0) ||
                              (TAB === 'noticeDetail' && tries >= 4 && text.trim().length > 80));
                if (enough || tries >= 45) {
                  if (!collectPages(tables) && tries < 45) return;
                  clearInterval(timer);
                  window.__cafucExtracting = false;
                  CafucBridge.onExtracted(TAB, JSON.stringify({
                    tables: tables, text: text.slice(0, 12000), url: location.origin + location.pathname,
                    year: (document.querySelector('select#xnm,select[name=xnm]') || {}).value || '',
                    semester: (document.querySelector('select#xqm,select[name=xqm]') || {}).value || '',
                    title: document.title || '', dataRows: rows,
                    filterReport: filterReport,
                    clickedQuery: queryClicks > 0, queryAttempted: queryClicks > 0, tries: tries
                  }));
                }
              }, 800);
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun injectNoticesExtractor() {
        val js = """
            (function(){
              if (window.__cafucExtracting) return;
              window.__cafucExtracting = true;
              var tries = 0;
              function absolute(href){
                try { return new URL(href, location.href).href; } catch(e) { return ''; }
              }
              function read(){
                var out = [], seen = {};
                document.querySelectorAll('a[href]').forEach(function(a){
                  var title = (a.innerText || a.textContent || '').trim().replace(/\s+/g, ' ');
                  if (title.length < 4 || title.length > 120) return;
                  var raw = a.getAttribute('href') || '';
                  if (/^javascript:/i.test(raw) || raw === '#') return;
                  var href = absolute(raw);
                  if (!/^https?:/i.test(href)) return;
                  var box = a.closest('li,tr,.news-item,.notice-item,.list-item,.el-table__row,.ant-list-item') || a.parentElement;
                  var ctx = box ? (box.innerText || '').replace(/\s+/g, ' ').slice(0, 320) : '';
                  var date = '';
                  var m = ctx.match(/((?:19|20)\d{2})[-/年.](\d{1,2})[-/月.](\d{1,2})/);
                  if (m) date = m[1] + '-' + ('0' + m[2]).slice(-2) + '-' + ('0' + m[3]).slice(-2);
                  else {
                    var m2 = ctx.match(/[\[(](\d{1,2})[-/](\d{1,2})[\])]/);
                    if (m2) date = ('0' + m2[1]).slice(-2) + '-' + ('0' + m2[2]).slice(-2);
                  }
                  if (!date) return;
                  if (/教务系统|网上办事|统一身份认证|用户登录|退出登录|返回首页/.test(title)) return;
                  if (seen[href]) return;
                  seen[href] = 1;
                  out.push({title: title, url: href, date: date});
                });
                return out.slice(0, 80);
              }
              var timer = setInterval(function(){
                tries++;
                var list = read();
                if ((list.length && tries >= 2) || tries >= 20) {
                  clearInterval(timer);
                  window.__cafucExtracting = false;
                  var text = document.body ? (document.body.innerText || '') : '';
                  CafucBridge.onExtracted('notices', JSON.stringify({
                    notices: list, text: text.slice(0, 12000),
                    url: location.origin + location.pathname, title: document.title || '',
                    dataRows: list.length, tries: tries
                  }));
                }
              }, 800);
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    // Only the top-level school portal may trigger a tap. Coordinates are obtained
    // through evaluateJavascript, never from an exposed JavaScriptInterface.
    private fun onPortal(): Boolean {
        val uri = android.net.Uri.parse(webView.url.orEmpty())
        return uri.scheme == "https" && uri.host in listOf(android.net.Uri.parse(Config.PORTAL_URL).host, "portal.cafuc.edu.cn")
    }

    private fun clickJwptAppInPortal() {
        if (!loggedIn || !pendingDataRefresh || manualLoginMode) return
        val run = ++portalRun
        val attempt = ++ssoAttempts
        var centerClicked = false
        val start = android.os.SystemClock.uptimeMillis()
        setStatus("正在定位教务系统入口（$attempt/3）…")
        fun active() = run == portalRun && pendingDataRefresh && loggedIn && !manualLoginMode && !isDestroyed
        fun retry() {
            if (!active()) return
            if (attempt < 3) clickJwptAppInPortal() else enterManualJwptEntry("未能自动打开教务系统")
        }
        fun poll() {
            if (!active()) return
            val elapsed = android.os.SystemClock.uptimeMillis() - start
            if (elapsed > 24000) { retry(); return }
            // 已经离开门户（SSO 正在跳转/落地教务）就停止点击轮询，交给落地核对处理，
            // 避免在已成功跳走的页面上超时后重复点击、误退到手动模式。
            if (!onPortal()) return
            if (!hasWindowFocus() || webView.width == 0) {
                webView.postDelayed({ poll() }, 600); return
            }
            val page = webView.url
            webView.evaluateJavascript("$portalScript(${elapsed > 4000 && !centerClicked},$attempt)") { result ->
                if (!active()) return@evaluateJavascript
                val hit = runCatching { JSONObject(result) }.getOrNull()
                if (hit == null || page != webView.url || !onPortal()) {
                    webView.postDelayed({ poll() }, 600); return@evaluateJavascript
                }
                val kind = hit.optString("kind")
                if (kind != "js") {
                    val x = hit.optDouble("x").toFloat(); val y = hit.optDouble("y").toFloat()
                    if (x !in 0f..1f || y !in 0f..1f) {
                        webView.postDelayed({ poll() }, 600); return@evaluateJavascript
                    }
                    val down = android.os.SystemClock.uptimeMillis()
                    fun touch(action: Int) {
                        val event = android.view.MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action,
                            x * webView.width, y * webView.height, 0)
                        event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                        try { webView.dispatchTouchEvent(event) } finally { event.recycle() }
                    }
                    touch(android.view.MotionEvent.ACTION_DOWN)
                    webView.postDelayed({
                        touch(if (active() && page == webView.url) android.view.MotionEvent.ACTION_UP else android.view.MotionEvent.ACTION_CANCEL)
                    }, 75)
                }
                if (kind == "center") {
                    centerClicked = true; webView.postDelayed({ poll() }, 1300)
                } else {
                    setStatus("已点击教务系统，等待单点登录…")
                    webView.postDelayed({ if (active() && onPortal()) retry() }, 25000)
                }
            }
        }
        CookieManager.getInstance().flush()
        poll()
    }

    /** SSO 落地教务后核对页面：已登录菜单 / 教务登录页 / 还没渲染完。 */
    private fun checkJwptLanding(retriesLeft: Int) {
        if (!pendingDataRefresh) return
        val cur = webView.url ?: ""
        if (!isJwptUrl(cur)) {
            log("教务落地核对跳过，当前页: " + safeUrl(cur))
            return
        }
        val js = """
            (function(){
              var t = document.body ? (document.body.innerText || '') : '';
              var hasPass = !!document.querySelector('input[type=password]');
              var need = hasPass || t.indexOf('用户登录') >= 0 || t.indexOf('请输入密码') >= 0;
              var ok = !need && (t.indexOf('学生成绩') >= 0 || t.indexOf('选课') >= 0 ||
                       t.indexOf('个人信息') >= 0 || t.indexOf('退出') >= 0 ||
                       t.indexOf('教学') >= 0 || t.length > 300);
              CafucBridge.onJwptLanding(need ? 'needlogin' : (ok ? 'ok' : 'unknown'),
                location.href, t.slice(0, 160));
            })();
        """.trimIndent()
        // retriesLeft 通过闭包计数：unknown 时由 Bridge 回调决定是否再查，这里记录剩余次数
        jwptCheckRetriesLeft = retriesLeft
        webView.evaluateJavascript(js, null)
    }

    private var jwptCheckRetriesLeft = 0

    /** 自动点教务应用失败时：把门户显示出来让用户手动点，落地教务自动续上拉数据。 */
    private fun enterManualJwptEntry(reason: String) {
        manualLoginMode = true
        setBusy(false)
        setStatus(reason + "。请在门户页面里点「教务系统」，进入后会自动拉取数据")
        showWebView(true)
        // 若当前不在门户页，先回门户学生主页（门户会话已登录，不会要求再登）
        val cur = webView.url ?: ""
        if (!cur.contains("portal-")) {
            log("手动点教务：先回门户主页 " + Config.PORTAL_URL)
            webView.loadUrl(Config.PORTAL_URL)
        }
    }

    inner class Bridge {
        @JavascriptInterface
        fun onEntryClick(state: String) {
            runOnUiThread {
                log("网上办事大厅入口: " + state.take(300))
                if (state.startsWith("clicked")) {
                    setStatus("已点击网上办事大厅，等待网关跳转到统一身份认证…")
                    // 看门狗：官网入口 href=javascript:void(0) 时点击可能无跳转；
                    // 6 秒后仍停在官网，就导航到该入口真实目标（门户 #/index1），再等跳转链。
                    webView.postDelayed({
                        val cur = webView.url ?: ""
                        if (loginInProgress && !loggedIn && !manualLoginMode &&
                            cur.contains("cafuc.edu.cn") && !cur.contains("vpn.cafuc.edu.cn")) {
                            log("点击后无跳转，导航到官网入口目标: " + Config.PORTAL_ENTRY_URL)
                            setStatus("正在进入网上办事大厅，等待网关跳转…")
                            webView.loadUrl(Config.PORTAL_ENTRY_URL)
                        }
                    }, 6000)
                } else {
                    // 没找到入口元素也直接走官网入口目标，不卡死在手动
                    log("官网未找到入口元素，导航到官网入口目标: " + Config.PORTAL_ENTRY_URL)
                    setStatus("正在进入网上办事大厅，等待网关跳转…")
                    webView.loadUrl(Config.PORTAL_ENTRY_URL)
                }
            }
        }

        @JavascriptInterface
        fun onAutoFill(state: String) {
            runOnUiThread {
                log("自动填充: $state")
                when (state) {
                    "filled", "already-filled" -> {
                        setStatus("请拖动滑块完成验证，完成后会自动继续；不要关闭 App。")
                        webView.postDelayed({
                            val cur = webView.url ?: ""
                            if (!loggedIn && !manualLoginMode &&
                                (cur.contains("cas-") || cur.contains("lyuapServer"))) {
                                enterManualLogin("登录页停留较久（滑块未完成或密码有误）")
                            }
                        }, 25000)
                    }
                    "no-inputs" -> enterManualLogin("没找到登录输入框")
                    "no-button" -> enterManualLogin("已填充账号密码但没找到登录按钮")
                }
            }
        }

        @JavascriptInterface
        fun onLoginCheck(seq: Int, state: String, url: String, snippet: String) {
            runOnUiThread {
                if (seq != loginCheckSeq || loggedIn) return@runOnUiThread
                log("登录判定 state=$state url=${safeUrl(url)}")
                when (state) {
                    "loggedin" -> {
                        loggedIn = true; loginInProgress = false; manualLoginMode = false
                        pendingDataRefresh = true
                        checkRetriesLeft = 0
                        CookieManager.getInstance().flush()
                        setBusy(false)
                        showWebView(true)
                        setStatus("门户已登录。请点击教务系统右侧的「进入」；首次进入如弹出认证登录，请先登录后再点一次「进入」。")
                    }
                    "needlogin" -> {
                        if (manualLoginMode) return@runOnUiThread // 等用户手动登录，轮询会再查
                        // 不直达 CAS：可能还在跳转链中，先耐心等；长时间停在未登录页才从官网重走一次
                        if (checkRetriesLeft > 0) {
                            checkRetriesLeft--
                            setStatus("等待跳转到登录页…（还等 ${checkRetriesLeft} 轮）")
                            webView.postDelayed({ scheduleLoginCheck() }, 2000)
                        } else if (officialRestarts < 1) {
                            officialRestarts++
                            setStatus("还没跳到登录页，从官网重新进入…")
                            entryClicked = false
                            webView.loadUrl(Config.OFFICIAL_URL)
                        } else {
                            enterManualLogin("自动登录没成功")
                        }
                    }
                    else -> { // unknown：SPA 未渲染完，退避重试，不当失败
                        if (checkRetriesLeft > 0) {
                            checkRetriesLeft--
                            setStatus("等待门户页面加载…（还等 ${checkRetriesLeft} 轮）")
                            webView.postDelayed({ scheduleLoginCheck() }, 2000)
                        } else if (!manualLoginMode && loginInProgress) {
                            enterManualLogin("页面状态不明确")
                        }
                    }
                }
            }
        }

        @JavascriptInterface
        fun onJwptLanding(state: String, url: String, snippet: String) {
            runOnUiThread {
                if (!pendingDataRefresh) return@runOnUiThread
                log("教务落地核对 state=$state url=${safeUrl(url)}")
                when (state) {
                    "ok" -> beginJwptDataPull()
                    "needlogin" -> {
                        // 首次点击可能进入认证页；不要重走官网，也不自动点击，只让用户手动处理。
                        setBusy(false)
                        showWebView(true)
                        setStatus("首次进入需在认证页再登录一次；登录完成后请回到门户，再点一次教务系统右侧的「进入」")
                    }
                    else -> {
                        if (jwptCheckRetriesLeft > 0) {
                            webView.postDelayed({ checkJwptLanding(jwptCheckRetriesLeft - 1) }, 2000)
                        } else {
                            setBusy(false)
                            showWebView(true)
                            setStatus("正在等待教务页面加载；如页面要求登录，请手动登录后回到门户再点一次「进入」")
                        }
                    }
                }
            }
        }

        @JavascriptInterface
        fun onExtracted(tab: String, json: String) {
            runOnUiThread {
                if (tab != extractingTab) return@runOnUiThread
                val obj = try { JSONObject(json) } catch (_: Exception) { JSONObject() }
                if (tab == "noticeDetail") noticeDetailFailed = false
                val rows = obj.optInt("dataRows", 0)
                val textLen = obj.optString("text").length
                log("提取完成 $tab rows=$rows text=$textLen url=${safeUrl(obj.optString("url"))}")
                val hasData = rows > 0 ||
                    (tab == "study" && textLen > 400) ||
                    (tab == "graduation" && textLen > 200) ||
                    (tab == "noticeDetail" && textLen > 80) ||
                    (tab == "classroom" && obj.optBoolean("queryAttempted"))
                val old = cached(tab)
                val oldRows = old?.optInt("dataRows", 0) ?: 0
                if (hasData || old == null || oldRows == 0) {
                    if (tab == "exams") archiveExams(examRows(old) + examRows(obj))
                    cachePrefs.edit().putString("data_$tab", json)
                        .putLong("time_$tab", System.currentTimeMillis()).apply()
                } else {
                    log("提取为空，保留旧缓存 $tab")
                    setStatus("${tabLabel(tab)}本次拉取为空，显示上次缓存")
                }
                if (extractingTab == tab) extractingTab = null
                if (currentTab == tab) switchTab(tab)
                nextExtraction()
            }
        }
    }

    private fun cached(tab: String): JSONObject? =
        cachePrefs.getString("data_$tab", null)?.let {
            try { JSONObject(it) } catch (_: Exception) { null }
        }

    private fun cacheTimeText(tab: String): String {
        val t = cachePrefs.getLong("time_$tab", 0)
        return if (t == 0L) "暂无缓存" else "更新于 " +
            SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(t))
    }

    private fun nowText(): String =
        SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date())

    // ---------- 自绘页面 ----------

    private fun switchTab(tab: String) {
        if (tab != "timetable") timetablePreviewMode = false
        if (currentTab != tab) {
            selectedGradeTerm = null; showExamHistory = false; selectedPlanTerm = null
            selectedTimetableWeek = null; timetableWeekend = false
        }
        formOpen = false
        currentTab = tab
        updateNav(when (tab) { "noticeDetail" -> "notices"; "graduation" -> "more"; else -> tab })
        showWebView(false)
        when (tab) {
            "grades" -> renderGrades()
            "timetable" -> renderTimetable()
            "study" -> renderStudy()
            "exams" -> renderExams()
            "plan" -> renderPlan()
            "classroom" -> renderClassroom()
            "notices" -> renderNotices()
            "noticeDetail" -> renderNoticeDetail()
            "graduation" -> renderGraduation()
            "more" -> renderMore()
        }
    }

    /** 分页条/下拉选项拼成的乱码行判定（真机成绩页「共0页152030...」即此类）。 */
    private fun isJunkRow(r: List<String>): Boolean {
        val j = r.joinToString("")
        return Regex("共\\d+页").containsMatchIn(j) ||
            j.contains("没有符合条件") || j.contains("暂无数据") || j.contains("无记录")
    }

    private fun tableRows(t: JSONObject): List<List<String>> {
        val rs = t.optJSONArray("rows") ?: return emptyList()
        return (0 until rs.length()).mapNotNull { i ->
            rs.optJSONArray(i)?.let { r -> (0 until r.length()).map { r.optString(it).trim() } }
        }
    }

    private fun allTableRows(data: JSONObject?): List<List<String>> {
        val tables = data?.optJSONArray("tables") ?: return emptyList()
        val result = mutableListOf<List<String>>()
        for (i in 0 until tables.length()) {
            val t = tables.optJSONObject(i) ?: continue
            if (t.optString("cls").contains("pager")) continue
            result.addAll(tableRows(t).filter { !isJunkRow(it) })
        }
        return result
    }

    /**
     * 解析抽取结果，返回 (表头, 数据行)。
     * v0.7：按表头关键词给每张表打分选表（不再无脑选行数最多的，分页/查询表单会胜出）；
     * 过滤乱码行；jqGrid 独立表头只在列数与表体匹配时采用，表体首行像表头时用首行，
     * 避免课表被别的表的「学年/学期」表头错位标注。
     */
    private fun bestTable(
        data: JSONObject?, keywords: List<String> = emptyList()
    ): Pair<List<String>, List<List<String>>>? {
        val tables = data?.optJSONArray("tables") ?: return null
        val headers = mutableListOf<List<String>>()
        val bodies = mutableListOf<List<List<String>>>()
        for (i in 0 until tables.length()) {
            val t = tables.optJSONObject(i) ?: continue
            val cls = t.optString("cls")
            if (cls.contains("pager")) continue
            val rows = tableRows(t).filter { !isJunkRow(it) }
            if (rows.isEmpty()) continue
            if (cls.contains("htable")) headers.add(rows.first()) else bodies.add(rows)
        }
        fun looksHeader(r: List<String>): Boolean = r.count { c ->
            listOf("课程", "学分", "成绩", "学期", "学年", "星期", "节次", "课表信息",
                "考试", "地点", "名称", "教师", "时间", "日期").any { c.contains(it) }
        } >= 2

        var best: Pair<List<String>, List<List<String>>>? = null
        var bestScore = Int.MIN_VALUE
        for (rows in bodies) {
            val width = rows.maxOf { it.size }
            val ownHeader = rows.firstOrNull()?.takeIf { looksHeader(it) }
            val header = ownHeader
                ?: headers.firstOrNull { it.size == width }
                ?: headers.minByOrNull { kotlin.math.abs(it.size - width) }
                ?: emptyList()
            val dataRows = if (ownHeader != null) rows.drop(1) else rows
            if (dataRows.isEmpty()) continue
            val kwHits = keywords.count { k -> header.any { it.contains(k) } }
            val score = kwHits * 100 + dataRows.size.coerceAtMost(60) -
                kotlin.math.abs(header.size - width) * 5
            if (score > bestScore) { bestScore = score; best = header to dataRows }
        }
        return best
    }

    private fun colIndex(header: List<String>, vararg names: String): Int {
        for (n in names) {
            val exact = header.indexOfFirst { it.trim() == n }
            if (exact >= 0) return exact
        }
        return header.indexOfFirst { h ->
            names.any { n -> h.contains(n) && !(n == "绩点" && h.contains("学分绩点")) &&
                !(n == "学分" && h.contains("绩点")) }
        }
    }

    /** 提取失败/为空时的兜底：过滤乱码后的原始文本 + 诊断 + 打开网页版 + 刷新，绝不白屏。 */
    private fun renderFallback(inner: LinearLayout, tab: String, title: String, url: String) {
        val data = cached(tab)
        val rawText = data?.optString("text")?.lines()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() && !Regex("\\d{15,}").containsMatchIn(it) &&
                !Regex("共\\d+页").containsMatchIn(it) }
            ?.take(80)?.joinToString("\n").orEmpty()
        card(inner, "暂无${title}数据",
            "可能原因：还没登录成功、教务页地址不对、或学校服务器没返回数据。\n" +
            "状态：${if (loggedIn) "已登录" else "未登录"} · ${cacheTimeText(tab)}")
        if (rawText.isNotEmpty()) {
            card(inner, "页面原始文本（兜底显示）", rawText.take(3000))
        }
        val diag = buildString {
            append("诊断：url=").append(data?.optString("url") ?: "无")
            append("\ntitle=").append(data?.optString("title") ?: "无")
            append("\ndataRows=").append(data?.optInt("dataRows", -1))
            append(" clickedQuery=").append(data?.optBoolean("clickedQuery"))
            append(" tries=").append(data?.optInt("tries", -1))
        }
        card(inner, "诊断信息", diag)
        addButton(inner, "打开网页版$title", false) {
            showWebView(true); setStatus("网页版$title（点下方按钮回到 App）")
            webView.loadUrl(url)
        }
        addRefreshButton(inner, tab)
    }

    private fun renderGrades() {
        val inner = scrollContent()
        pageHead(inner, "成绩查询", "默认本学期 · 按本机时间推算 · 可切换学期")
        card(inner, "数据状态", cacheTimeText("grades") +
            if (loggedIn) "" else "（未登录，显示缓存）")
        val parsed = bestTable(cached("grades"), listOf("课程名称", "成绩", "学分", "绩点"))
        val header = parsed?.first ?: emptyList()
        val iCourse = colIndex(header, "课程名称", "课程名", "课程")
        val iCredit = colIndex(header, "学分")
        val iScore = colIndex(header, "成绩", "总评成绩", "最终成绩")
        val iGpa = colIndex(header, "绩点")
        val iYear = colIndex(header, "学年", "学年学期")
        val iTerm = colIndex(header, "学期", "学年学期")

        // 只保留真实成绩行：课程名非空、学分可解析、非乱码；抽不到就走诊断兜底，不显示乱码卡片
        val rows = (parsed?.second ?: emptyList()).filter { r ->
            iCourse >= 0 && !r.getOrNull(iCourse).isNullOrBlank() &&
                !r.getOrNull(iScore).isNullOrBlank() && !isJunkRow(r)
        }.distinctBy { r ->
            listOf(r.getOrNull(iYear), r.getOrNull(iTerm),
                r.getOrNull(iCourse), r.getOrNull(iScore)).joinToString("|")
        }

        data class G(val year: String, val term: String, val credit: Double, val gpa: Double?)
        val gs = rows.map { r ->
            G(r.getOrNull(iYear) ?: "", r.getOrNull(iTerm) ?: "",
                r.getOrNull(iCredit)?.toDoubleOrNull() ?: 0.0,
                r.getOrNull(iGpa)?.toDoubleOrNull())
        }
        fun weighted(list: List<G>): String {
            val valid = list.filter { it.gpa != null && it.credit > 0 }
            val c = valid.sumOf { it.credit }
            return if (c > 0) String.format(Locale.CHINA, "%.2f",
                valid.sumOf { it.credit * (it.gpa ?: 0.0) } / c) else "-"
        }
        val curKey = SchoolClock.term()
        fun termKey(year: String, term: String) = SchoolClock.gradeKey(year, term)
        val termKeys = (gs.map { termKey(it.year, it.term) } + curKey).distinct()
            .sortedByDescending { if (it == "?") "" else it }
        val selKey = selectedGradeTerm?.takeIf { it in termKeys } ?: curKey
        fun termLabel(key: String): String {
            if (key == "?") return "学期待核对"
            val year = key.substringBefore('-').toInt()
            return "$year-${year + 1}学年第${key.substringAfter('-')}学期" + if (key == curKey) "（本学期）" else ""
        }
        val selGs = gs.filter { termKey(it.year, it.term) == selKey }
        card(inner, termLabel(selKey), "已出 ${selGs.size} 门 · 加权绩点 ${weighted(selGs)}\n已读取全部学期 GPA ${weighted(gs)}", 16f)

        addChips(inner, termKeys.map { it to termLabel(it) }, selKey) { k ->
            selectedGradeTerm = k.takeUnless { it == curKey }
            renderGrades()
        }
        val selRows = rows.filter {
            termKey(it.getOrNull(iYear) ?: "", it.getOrNull(iTerm) ?: "") == selKey
        }
        if (rows.isEmpty()) {
            card(inner, "尚未读取到成绩", "登录后刷新，或打开教务网页核对。")
            addButton(inner, "查看网页版成绩", false) {
                showWebView(true); webView.loadUrl(featureUrl("grades"))
            }
        } else if (selRows.isEmpty()) card(inner, "该学期暂无已出成绩", "可在上方左右滑动选择其他学期")
        for (r in selRows) {
            val course = r.getOrNull(iCourse)?.takeIf { it.isNotBlank() } ?: continue
            val detail = listOfNotNull(
                r.getOrNull(iScore)?.takeIf { it.isNotBlank() }?.let { "成绩 $it" },
                r.getOrNull(iCredit)?.takeIf { it.isNotBlank() }?.let { "学分 $it" },
                r.getOrNull(iGpa)?.takeIf { it.isNotBlank() }?.let { "绩点 $it" }
            ).joinToString(" · ")
            card(inner, course, detail)
        }
        addRefreshButton(inner, "grades")
    }

    /**
     * 1.0.5: five weekdays in view, horizontal scroll to the weekend, an actual
     * period grid, individual course spans and explicit overlap/week status.
     * Read the same local cache; no changes to login/query/credential storage.
     */
    private fun renderTimetable() {
        val inner = scrollContent()
        inner.setPadding(dp(6), dp(10), dp(6), dp(24))
        val snapshot = if (timetablePreviewMode) null else cached("timetable")
        val rawTables = snapshot?.optJSONArray("tables")
        val tables = mutableListOf<List<List<String>>>()
        if (rawTables != null) for (i in 0 until rawTables.length()) {
            val table = rawTables.optJSONObject(i) ?: continue
            val cls = table.optString("cls")
            if (!cls.contains("htable") && !cls.contains("pager")) {
                tables.add(tableRows(table).filter { !isJunkRow(it) })
            }
        }
        val today = Calendar.getInstance()
        val builtIn = SchoolClock.builtinSemester(today)
        val term = builtIn.key
        val overrideStart = parseSavedDate(settingsPrefs.getString("cal_start_$term", ""))
            ?: parseSavedDate(settingsPrefs.getString("start_$term", ""))
        val semester = if (overrideStart != null) SchoolClock.overrideSemester(builtIn, overrideStart, today) else builtIn
        val courses = if (timetablePreviewMode) previewTimetable(semester.week.coerceIn(1,53)) else TimetableData.best(tables)
        // The current week is always the initial choice. Swapping weeks never changes the school calendar.
        val weekLimit = maxOf(20, semester.week, courses.flatMap { it.weeks }.maxOrNull() ?: 1).coerceIn(1, 53)
        val week = (selectedTimetableWeek ?: semester.week).coerceIn(1, weekLimit)
        val dates = TimetableData.dates(semester.termStart, week)
        val isCurrent = week == semester.week
        val todayIndex = SchoolClock.day(today).takeIf { isCurrent }

        val savedBells = parseBellConfig(settingsPrefs.getString("bell_sections", null))
        val manualBells = settingsPrefs.getBoolean("bell_manual", false) ||
            settingsPrefs.getString("bell_source", "") == "manual"
        val extractedBells = SchoolClock.extractSectionTimes(tables.flatten(), snapshot?.optString("text").orEmpty())
        val bells = TimetableData.bells(savedBells, manualBells, extractedBells)
        val bellSource = when {
            manualBells -> "手动设置"
            (9..12).any { it in extractedBells } -> "新默认时间 · 晚课参考教务"
            else -> "新默认时间"
        }

        fun chooseWeek(n: Int) {
            selectedTimetableWeek = n.coerceIn(1, weekLimit)
            renderTimetable()
        }
        fun control(label: String, color: Int = UiPalette.TEXT, active: Boolean = false,
                    action: () -> Unit): TextView = TextView(this).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(color)
            typeface = Typeface.DEFAULT_BOLD
            background = rounded(if (active) UiPalette.PRIMARY_LIGHT else UiPalette.CARD, 10, UiPalette.BORDER)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            minHeight = dp(38)
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }

        val weekRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), 0)
        }
        weekRow.addView(TextView(this).apply {
            text = "课表"; textSize = 22f; typeface = Typeface.DEFAULT_BOLD; setTextColor(UiPalette.TEXT)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        fun addWeekControl(v: View) {
            weekRow.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(5) })
        }
        addWeekControl(control("‹") { chooseWeek(week - 1) }.apply {
            contentDescription = "上一周"; isEnabled = week > 1; alpha = if (isEnabled) 1f else .4f
        })
        addWeekControl(control("第${week}周 ▾", UiPalette.PRIMARY, true) {
            val format = SimpleDateFormat("M/d", Locale.CHINA)
            val options = (1..weekLimit).map { n ->
                val dayList = TimetableData.dates(semester.termStart, n)
                "第${n}周  ${format.format(dayList.first().time)} – ${format.format(dayList.last().time)}" +
                    if (n == semester.week) "  · 本周" else ""
            }.toTypedArray()
            AlertDialog.Builder(this).setTitle("选择教学周")
                .setSingleChoiceItems(options, week - 1) { dialog, which ->
                    dialog.dismiss(); chooseWeek(which + 1)
                }.setNegativeButton("取消", null).show()
        })
        addWeekControl(control("›") { chooseWeek(week + 1) }.apply {
            contentDescription = "下一周"; isEnabled = week < weekLimit; alpha = if (isEnabled) 1f else .4f
        })
        addWeekControl(control("本周", UiPalette.PRIMARY, isCurrent) {
            selectedTimetableWeek = null; renderTimetable()
        })
        inner.addView(weekRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(5) })

        val weekMeta = TextView(this).apply {
            text = if (timetablePreviewMode) "虚构示例 · 不含个人资料" else semester.label + " · " + cacheTimeText("timetable") +
                (if (semester.overridden) " · 已校准" else "") + if (loggedIn) "" else " · 本地缓存"
            textSize = 11f; setTextColor(UiPalette.MUTED); setPadding(dp(4), 0, dp(4), dp(5))
        }
        inner.addView(weekMeta)
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        actionRow.addView(TextView(this).apply {
            val counts = courses.count { it.day in 0..6 && it.span != null && it.status(week) == TimetableData.Status.CURRENT }
            text = "${counts} 门课程安排 · $bellSource"
            textSize = 11f; setTextColor(UiPalette.MUTED); setPadding(dp(4), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        actionRow.addView(control("时间 / 校历", UiPalette.PRIMARY) {
            showTimetableOptions(semester, bells)
        })
        var grid: TimetableGrid? = null
        val weekendButton = control(if (timetableWeekend) "← 工作日" else "周末 →", UiPalette.PRIMARY) {
            grid?.let { it.showWeekend(!it.isWeekendVisible()) }
        }
        actionRow.addView(weekendButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(5) })
        inner.addView(actionRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })

        val fetched = cachePrefs.getLong("time_timetable", 0)
        val snapshotTerm = SchoolClock.gradeKey(snapshot?.optString("year").orEmpty(), snapshot?.optString("semester").orEmpty())
        if (!timetablePreviewMode && ((snapshotTerm != "?" && snapshotTerm != term) || (snapshotTerm == "?" && fetched > 0 &&
                SchoolClock.builtinSemester(Calendar.getInstance().apply { timeInMillis = fetched }).key != term))) {
            weekendButton.visibility = View.GONE
            card(inner, "课表不是本学期的数据", "当前是 ${semester.label}。请刷新以获取本学期课表。")
            addRefreshButton(inner, "timetable")
            return
        }
        val placed = courses.filter { it.day in 0..6 && it.span != null }
        val unplaced = courses.filterNot { it.day in 0..6 && it.span != null }
        if (courses.isEmpty()) {
            weekendButton.visibility = View.GONE
            renderFallback(inner, "timetable", "课表", featureUrl("timetable"))
            return
        }
        val available = (contentArea.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) -
            inner.paddingLeft - inner.paddingRight
        grid = TimetableGrid(this, placed, week, dates, todayIndex, bells, available, timetableWeekend,
            onCourse = { cluster -> showCourseDetails(cluster, week, dates, bells) },
            onWeekendVisible = { visible ->
                timetableWeekend = visible
                weekendButton.text = if (visible) "← 工作日" else "周末 →"
            })
        inner.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))
        inner.addView(TextView(this).apply {
            text = "彩色：本周课程    灰色：非本周 / 周次待核对    ·    点按查看详情"
            textSize = 10.5f; setTextColor(UiPalette.MUTED)
            setPadding(dp(4), dp(8), dp(4), dp(8))
        })
        if (timetablePreviewMode) {
            addButton(inner, "退出示例，绑定账号", false) {
                timetablePreviewMode = false
                showCredentialForm(firstTime = true)
            }
            return
        }
        if (unplaced.isNotEmpty()) {
            clickableCard(inner, "${unplaced.size} 项课程的星期或节次未识别", "点按查看原始课程信息，不会擅自安排到错误时间。") {
                AlertDialog.Builder(this).setTitle("待核对的课程")
                    .setMessage(unplaced.joinToString("\n\n") { it.raw }).setPositiveButton("关闭", null).show()
            }
        }

        // Preserve the useful prior remaining-lessons calculation, now kept out of the grid.
        data class Next(val course: TimetableData.Course, val weeks: List<Int>)
        val remaining = placed.mapNotNull { e ->
            val end = e.span?.last?.let { bells.getOrNull(it - 1) }?.second?.let(SchoolClock::minutes)
            val left = SchoolClock.remaining(e.weeks, semester.week, e.day, end, today)
            left.takeIf { it.isNotEmpty() }?.let { Next(e, it) }
        }.sortedWith(compareBy({ it.weeks.first() }, { it.course.day }, { it.course.span!!.first }))
        clickableCard(inner, "还需要上的课 ${remaining.sumOf { it.weeks.size }} 次",
            "按当前教学周和节次时间计算 · 点按查看列表") {
            val fmt = SimpleDateFormat("MM-dd", Locale.CHINA)
            val body = remaining.joinToString("\n\n") { next ->
                val e = next.course
                val date = TimetableData.dates(semester.termStart, next.weeks.first())[e.day]
                "${fmt.format(date.time)}  第${next.weeks.first()}周  ${dayLabel(e.day)}  ${e.span!!.label}\n${e.name}" +
                    "\n剩余周次：${next.weeks.joinToString("、")}" +
                    if (e.room.isBlank()) "" else " · ${e.room}"
            }.ifBlank { "本学期暂无已识别的剩余课次。" }
            AlertDialog.Builder(this).setTitle("剩余课次").setMessage(body).setPositiveButton("关闭", null).show()
        }
        addButton(inner, "查看教务课表", false) {
            showWebView(true); webView.loadUrl(featureUrl("timetable"))
        }
        addRefreshButton(inner, "timetable")
    }

    /** The fixture asset is packaged only in src/weektest, never the release APK. */
    private fun previewTimetable(current: Int): List<TimetableData.Course> {
        if (!packageName.endsWith(".weektest")) return emptyList()
        val other = if (current > 1) current - 1 else current + 1
        return runCatching {
            val raw = assets.open("weektest-timetable.json").bufferedReader().use { it.readText() }
                .replace("@CURRENT@", current.toString()).replace("@OTHER@", other.toString())
            val array = JSONArray(raw)
            TimetableData.parse((0 until array.length()).map { i ->
                val row = array.getJSONArray(i)
                (0 until row.length()).map { col -> row.getString(col) }
            })
        }.getOrDefault(emptyList())
    }
    private fun dayLabel(day: Int) = listOf("星期一","星期二","星期三","星期四","星期五","星期六","星期日")
        .getOrElse(day) { "星期待核对" }

    private fun showCourseDetails(cluster: TimetableData.Cluster, week: Int, dates: List<Calendar>,
                                  bells: List<Pair<String, String>>) {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        val list = cluster.courses.sortedWith(compareBy({ it.status(week) != TimetableData.Status.CURRENT },
            { it.span?.first }, { it.name }))
        val detail = list.joinToString("\n\n") { e ->
            val span = e.span
            val range = span?.let { bells.getOrNull(it.first - 1)?.first to bells.getOrNull(it.last - 1)?.second }
            listOfNotNull(
                e.name,
                "${dayLabel(e.day)}  ${span?.label ?: "节次待核对"}" +
                    if (range?.first != null && range.second != null) "  ${range.first}–${range.second}" else "",
                if (e.status(week) == TimetableData.Status.CURRENT) "第${week}周 · ${fmt.format(dates[e.day].time)}"
                else if (e.status(week) == TimetableData.Status.OTHER) "非本周 · 第${week}周不上此课"
                else "周次待核对",
                "上课周次：${e.weekText.ifBlank { "未识别" }}",
                e.room.takeIf { it.isNotBlank() }?.let { "地点：$it" },
                e.teacher.takeIf { it.isNotBlank() }?.let { "教师：$it" },
                e.campus.takeIf { it.isNotBlank() }?.let { "校区：$it" }
            ).joinToString("\n")
        }
        AlertDialog.Builder(this).setTitle(if (list.size > 1) "重叠课程 · ${list.size} 门" else "课程详情")
            .setMessage(detail).setPositiveButton("关闭", null).show()
    }

    private fun showTimetableOptions(semester: SchoolClock.SemesterInfo, bells: List<Pair<String, String>>) {
        val actions = mutableListOf("编辑节次时间", "恢复最新默认节次时间", "手动校准当前周 / 导入校历")
        if (semester.overridden) actions.add("恢复内置校历")
        AlertDialog.Builder(this).setTitle("课程时间与校历")
            .setItems(actions.toTypedArray()) { _, index ->
                when (actions[index]) {
                    "编辑节次时间" -> showBellTimeDialog(bells)
                    "恢复最新默认节次时间" -> AlertDialog.Builder(this)
                        .setTitle("恢复默认时间？").setMessage("将清除你手动设置的节次时间，恢复最新的内置作息表。")
                        .setNegativeButton("取消", null).setPositiveButton("恢复") { _, _ ->
                            settingsPrefs.edit().remove("bell_sections").remove("bell_manual").remove("bell_source").apply()
                            renderTimetable()
                        }.show()
                    "手动校准当前周 / 导入校历" -> showWeekCalibrationDialog(semester)
                    "恢复内置校历" -> {
                        settingsPrefs.edit().remove("cal_start_${semester.key}").remove("start_${semester.key}").apply()
                        selectedTimetableWeek = null
                        renderTimetable()
                    }
                }
            }.setNegativeButton("关闭", null).show()
    }

    private fun parseSavedDate(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        return runCatching {
            SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).apply { isLenient = false }.parse(value.trim())?.time
        }.getOrNull()
    }

    private fun parseBellConfig(raw: String?): List<Pair<String, String>>? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val array = JSONArray(raw)
            (0 until 12).map { i ->
                val fallback = Config.DEFAULT_SECTION_TIMES[i]
                val row = array.optJSONArray(i) ?: return@map fallback
                val a = row.optString(0); val b = row.optString(1)
                val sm = SchoolClock.minutes(a); val em = SchoolClock.minutes(b)
                if (sm == null || em == null || sm >= em) fallback else a to b
            }
        }.getOrNull()
    }

    private fun encodeBellConfig(list: List<Pair<String, String>>): String {
        val array = JSONArray()
        list.forEach { array.put(JSONArray(listOf(it.first, it.second))) }
        return array.toString()
    }

    private fun showBellTimeDialog(current: List<Pair<String, String>>) {
        val scroll = ScrollView(this)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(8))
        }
        val rows = mutableListOf<Pair<EditText, EditText>>()
        for (i in 1..12) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(3), 0, dp(3))
            }
            row.addView(TextView(this).apply {
                text = "第${i}节"; textSize = 13f; setTextColor(UiPalette.TEXT)
            }, LinearLayout.LayoutParams(dp(52), ViewGroup.LayoutParams.WRAP_CONTENT))
            val pair = current.getOrNull(i - 1) ?: Config.DEFAULT_SECTION_TIMES[i - 1]
            val a = inputField("开始 HH:mm", pair.first).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val b = inputField("结束 HH:mm", pair.second).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setPadding(dp(8), dp(9), dp(8), dp(9))
            }
            row.addView(a); row.addView(b)
            list.addView(row)
            rows.add(a to b)
        }
        scroll.addView(list)
        val dialog = AlertDialog.Builder(this)
            .setTitle("逐节填写开始/结束时间")
            .setMessage("第1–8节使用最新内置时间，第9–12节保留原默认；这里可手动修正全部12节。")
            .setView(scroll)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val result = mutableListOf<Pair<String, String>>()
                for ((idx, pair) in rows.withIndex()) {
                    val s = pair.first.text.toString().trim()
                    val e = pair.second.text.toString().trim()
                    val sm = SchoolClock.minutes(s); val em = SchoolClock.minutes(e)
                    if (sm == null || em == null || sm >= em) {
                        pair.first.error = "格式 HH:mm 且开始早于结束"
                        Toast.makeText(this, "第${idx + 1}节时间不正确", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    result.add(s to e)
                }
                settingsPrefs.edit().putString("bell_sections", encodeBellConfig(result))
                    .putBoolean("bell_manual", true).putString("bell_source", "manual").apply()
                dialog.dismiss()
                renderTimetable()
            }
        }
        dialog.show()
    }

    private fun showWeekCalibrationDialog(semester: SchoolClock.SemesterInfo) {
        val input = inputField("当前是第几周（1–30）", semester.week.coerceAtLeast(1).toString(), true)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        box.addView(TextView(this).apply {
            text = "按本机日期反推第1周周一；保存后覆盖内置校历，可随时恢复。"
            textSize = 12f; setTextColor(UiPalette.MUTED)
        })
        box.addView(input, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(18), dp(4), dp(18), dp(2))
        }
        actions.addView(appButton("导入 ICS 校历", false) {
            startCalendarImport(semester)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(actions, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })
        AlertDialog.Builder(this)
            .setTitle("手动校准当前周")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ ->
                val week = input.text.toString().trim().toIntOrNull()
                if (week == null || week !in 1..30) {
                    Toast.makeText(this, "请输入 1–30", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val monday = Calendar.getInstance().apply {
                    add(Calendar.DAY_OF_MONTH, -7 * (week - 1))
                    timeInMillis = SchoolClock.normalizeWeekStart(timeInMillis)
                }
                val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
                settingsPrefs.edit().putString("cal_start_${semester.key}", fmt.format(monday.time)).apply()
                selectedTimetableWeek = null
                renderTimetable()
            }
            .show()
    }

    private fun startCalendarImport(semester: SchoolClock.SemesterInfo) {
        calendarImportTerm = semester.key
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(intent, REQ_IMPORT_CALENDAR)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_IMPORT_CALENDAR || resultCode != RESULT_OK) return
        val uri = data?.data
        if (uri == null) {
            Toast.makeText(this, "没有选择文件", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val text = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }.orEmpty()
            val raw = SchoolClock.importCalendarStart(text)
            if (raw == null) {
                Toast.makeText(this, "没有在文件中识别到「开学/第1周」及日期", Toast.LENGTH_LONG).show()
                return
            }
            val term = calendarImportTerm ?: SchoolClock.term()
            val monday = SchoolClock.normalizeWeekStart(raw)
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
            settingsPrefs.edit().putString("cal_start_$term", fmt.format(Date(monday))).apply()
            Toast.makeText(this, "已导入校历：第1周从 ${fmt.format(Date(monday))} 开始", Toast.LENGTH_LONG).show()
            calendarImportTerm = null
            selectedTimetableWeek = null
            if (currentTab == "timetable") renderTimetable()
        } catch (e: Exception) {
            Toast.makeText(this, "读取校历失败：${e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
        }
    }

    private fun renderStudy() {
        val inner = scrollContent()
        pageHead(inner, "学业情况", "读取教务学业页的 GPA、已获得学分和课程类别进度")
        val data = cached("study")
        card(inner, "数据状态", cacheTimeText("study"))
        val text = data?.optString("text")?.trim().orEmpty()
        val rows = allTableRows(data)
        if (text.isBlank() && rows.isEmpty()) {
            renderFallback(inner, "study", "学业", featureUrl("study")); return
        }
        val summary = AcademicParsers.parseStudy(rows, text)
        val earned = summary.earnedTotal
        val required = summary.requiredTotal
        val overview = buildList {
            summary.gpa?.let { add("平均学分绩点（GPA）：${fmtNum(it)}") }
            earned?.let { add("已获得学分：${fmtNum(it)}") }
            required?.let { add("明确标注的毕业要求学分：${fmtNum(it)}") }
            if (summary.plannedCourses != null) {
                add("计划总课程 ${summary.plannedCourses} 门 · 通过 ${summary.passedCourses ?: "-"} 门 · " +
                    "未通过 ${summary.failedCourses ?: "-"} 门 · 未修 ${summary.unstudiedCourses ?: "-"} 门 · " +
                    "在读 ${summary.studyingCourses ?: "-"} 门")
            }
        }
        if (overview.isNotEmpty()) {
            val box = card(inner, "学业概览", overview.joinToString("\n"))
            if (earned != null && required != null) {
                addProgressRow(box, "已获 / 毕业要求", earned, required, UiPalette.PRIMARY)
            }
        } else {
            card(inner, "暂未识别到 GPA 或已获学分", "可能是页面结构变化；下面显示页面摘要和原始文本。")
        }
        if (summary.categories.isNotEmpty()) {
            val box = card(inner, "课程类别完成进度",
                "要求学分、获得学分均按教务页面原值展示；部分类别是“最低要求”，已获可高于要求。")
            summary.categories.forEachIndexed { idx, c ->
                addProgressRow(box, c.name, c.earned, c.required,
                    if (idx % 2 == 0) UiPalette.PRIMARY else UiPalette.SUCCESS)
            }
        } else {
            val lines = text.lines().map { it.trim() }.filter {
                it.isNotEmpty() && (it.contains("学分") || it.contains("已获") ||
                    it.contains("要求") || it.contains("GPA") || it.contains("绩点"))
            }.distinct().take(30)
            if (lines.isNotEmpty()) card(inner, "页面摘要", lines.joinToString("\n"))
            else card(inner, "页面原始文本", text.take(1500))
        }
        addRefreshButton(inner, "study")
    }

    private data class Exam(val title: String, val body: String, val stamp: String) {
        val interval = SchoolClock.exam(stamp)
        val key get() = title + "|" + (interval?.first ?: body)
    }

    private fun examRows(data: JSONObject?): List<Exam> {
        val (header, rows) = bestTable(data, listOf("课程", "考试", "时间", "地点")) ?: return emptyList()
        val course = colIndex(header, "课程名称", "考试科目", "课程名", "科目")
        val timing = header.indices.filter { i ->
            val h = header[i]
            (h.contains("日期") || h.contains("时间") || h == "考试安排") &&
                listOf("发布", "打印", "报名", "更新", "录入").none { h.contains(it) }
        }.sortedBy { if (header[it].contains("结束")) 1 else 0 }
        return rows.mapNotNull { r ->
            val title = r.getOrNull(course)?.takeIf { it.isNotBlank() }
                ?: r.firstOrNull { it.isNotBlank() && it.toIntOrNull() == null } ?: return@mapNotNull null
            val stamp = if (timing.isEmpty()) r.joinToString(" ") else timing.joinToString(" ") { r.getOrNull(it).orEmpty() }
            val body = r.mapIndexedNotNull { i, value ->
                if (value.isBlank() || i == course) null else header.getOrNull(i)?.takeIf { it.isNotBlank() }?.let { "$it：$value" } ?: value
            }.joinToString("\n")
            Exam(title, body, stamp)
        }.distinctBy { it.key }
    }

    private fun historyRows(): List<Exam> {
        val data = runCatching { org.json.JSONArray(cachePrefs.getString("exam_archive", "[]")) }.getOrNull() ?: return emptyList()
        return (0 until data.length()).mapNotNull { i -> data.optJSONArray(i)?.let {
            Exam(it.optString(0), it.optString(1), it.optString(2))
        } }
    }

    private fun archiveExams(rows: List<Exam>) {
        val now = System.currentTimeMillis()
        val archive = org.json.JSONArray()
        (rows + historyRows()).distinctBy { it.key }.filter { (it.interval?.second ?: Long.MAX_VALUE) <= now }
            .forEach { archive.put(org.json.JSONArray(listOf(it.title, it.body, it.stamp))) }
        cachePrefs.edit().putString("exam_archive", archive.toString()).apply()
    }

    private fun renderExams() {
        val inner = scrollContent()
        pageHead(inner, "考试安排", "按本机时间过滤 · 已考过的收进历史记录")
        card(inner, "数据状态", cacheTimeText("exams") + " · 本机 " + nowText())
        val exams = examRows(cached("exams"))
        val now = System.currentTimeMillis()
        val upcoming = exams.filter { (it.interval?.second ?: 0L) > now }.sortedBy { it.interval?.first }
        val history = (exams + historyRows()).distinctBy { it.key }.filter { (it.interval?.second ?: Long.MAX_VALUE) <= now }
            .sortedByDescending { it.interval?.first }
        val unknownExams = exams.filter { it.interval == null }
        if (!showExamHistory) {
            card(inner, if (upcoming.isEmpty()) "暂无待考考试" else "待考及进行中（${upcoming.size} 场）",
                if (upcoming.isEmpty()) "当前没有未来考试安排" else "按考试时间升序排列")
            upcoming.forEach { card(inner, it.title, it.body) }
            if (unknownExams.isNotEmpty()) {
                card(inner, "时间待核对（${unknownExams.size} 场）",
                    "教务没有给出可识别的时间，暂不自动归档；请到教务网页核对", 14f)
                unknownExams.forEach { card(inner, it.title, it.body) }
            }
            if (unknownExams.isNotEmpty() || exams.isEmpty()) addButton(
                inner,
                if (unknownExams.isNotEmpty()) "查看教务网页核对考试时间" else "未读取到考试 · 查看教务网页",
                false
            ) { showWebView(true); webView.loadUrl(featureUrl("exams")) }
        }
        addButton(inner, if (showExamHistory) "返回待考" else "历史记录（已考 ${history.size} 场）", false) {
            showExamHistory = !showExamHistory; renderExams()
        }
        if (showExamHistory) {
            card(inner, "历史记录 · ${history.size} 场", "按考试时间倒序排列")
            history.forEach { card(inner, it.title, it.body) }
        }
        addRefreshButton(inner, "exams")
    }

    private fun semesterLabel(key: String): String {
        if (key == "?") return "未标学期"
        val y = key.substringBefore('-').toIntOrNull() ?: return "未标学期"
        val n = key.substringAfter('-')
        return "$y-${y + 1}学年第${if (n == "1") "一" else "二"}学期"
    }

    private fun renderPlan() {
        val inner = scrollContent()
        pageHead(inner, "教学执行计划", "按学期列出课程、学分和开课单位")
        card(inner, "数据状态", cacheTimeText("plan"))
        val data = cached("plan")
        val parsed = bestTable(data, listOf("课程", "学分", "开课单位", "学期"))
        if (parsed == null || parsed.second.isEmpty()) {
            renderFallback(inner, "plan", "教学执行计划", featureUrl("plan")); return
        }
        val (header, rows) = parsed
        val iCourse = colIndex(header, "课程名称", "课程名", "课程")
        val iCredit = colIndex(header, "学分")
        val iUnit = colIndex(header, "开课单位", "开课学院", "承担单位")
        val iYear = colIndex(header, "学年")
        val iTerm = colIndex(header, "学期", "开课学期")
        val iType = colIndex(header, "课程性质", "课程类别", "课程类型")
        data class PlanCourse(
            val course: String, val credit: String, val unit: String,
            val type: String, val key: String
        )
        val plans = rows.mapNotNull { r ->
            val course = r.getOrNull(iCourse)?.takeIf { it.isNotBlank() }
                ?: r.firstOrNull { it.isNotBlank() && it.toIntOrNull() == null } ?: return@mapNotNull null
            val year = if (iYear >= 0) r.getOrNull(iYear).orEmpty() else ""
            val term = if (iTerm >= 0) r.getOrNull(iTerm).orEmpty() else ""
            PlanCourse(
                course,
                if (iCredit >= 0) r.getOrNull(iCredit).orEmpty() else "",
                if (iUnit >= 0) r.getOrNull(iUnit).orEmpty() else "",
                if (iType >= 0) r.getOrNull(iType).orEmpty() else "",
                SchoolClock.gradeKey(year, term)
            )
        }
        if (plans.isEmpty()) {
            renderFallback(inner, "plan", "教学执行计划", featureUrl("plan")); return
        }
        val keys = plans.map { it.key }.distinct()
            .sortedByDescending { if (it == "?") "" else it }
        val allKey = "__all__"
        val selected = selectedPlanTerm?.takeIf { it == allKey || it in keys } ?: allKey
        addChips(inner, listOf(allKey to "全部学期") + keys.map { it to semesterLabel(it) }, selected) { key ->
            selectedPlanTerm = if (key == allKey) null else key
            renderPlan()
        }
        val filtered = if (selected == allKey) plans else plans.filter { it.key == selected }
        val creditSum = filtered.mapNotNull { it.credit.toDoubleOrNull() }.sum()
        card(inner, "共 ${filtered.size} 门课程",
            if (creditSum > 0) "合计 ${fmtNum(creditSum)} 学分 · 按教务执行计划显示" else "按教务执行计划显示")
        val groups = filtered.groupBy { it.key }
            .toList().sortedByDescending { if (it.first == "?") "" else it.first }
        for ((key, list) in groups) {
            card(inner, semesterLabel(key), "共 ${list.size} 门", 14f)
            for (p in list) {
                val body = listOfNotNull(
                    p.credit.takeIf { it.isNotBlank() }?.let { "学分：$it" },
                    p.unit.takeIf { it.isNotBlank() }?.let { "开课单位：$it" },
                    p.type.takeIf { it.isNotBlank() }?.let { "课程性质：$it" }
                ).joinToString("\n").ifEmpty { "学分与开课单位暂未识别" }
                card(inner, p.course, body)
            }
        }
        addRefreshButton(inner, "plan")
    }

    private fun renderGraduation() {
        val inner = scrollContent()
        pageHead(inner, "培养方案 / 毕业要求", "页面可达时显示各类别完成情况")
        val url = featureUrl("graduation")
        card(inner, "数据状态", cacheTimeText("graduation"))
        if (url.isBlank()) {
            card(inner, "功能页地址尚未配置",
                "培养方案/毕业要求页面的实测 URL 尚未确认，没有编造地址。\n" +
                    "请在「更多 → 功能页地址」填入完整地址，或在 Config.URL_GRADUATION 中配置。")
            addButton(inner, "填写功能页地址", true) { showUrlConfigDialog() }
            addButton(inner, "打开教务首页手动查找", false) {
                showWebView(true); webView.loadUrl(accessibleJwptUrl(Config.URL_JWPT_HOME))
            }
            return
        }
        val data = cached("graduation")
        if (data == null) {
            card(inner, "尚未抓取培养方案页", "已配置地址：${url.take(90)}")
            addButton(inner, "抓取/刷新此页", true) { startSingleExtraction("graduation") }
            addButton(inner, "打开网页版", false) {
                showWebView(true); webView.loadUrl(url)
            }
            return
        }
        val text = data.optString("text").trim()
        val rows = allTableRows(data)
        if (text.isBlank() && rows.isEmpty()) {
            renderFallback(inner, "graduation", "毕业要求", url); return
        }
        val summary = AcademicParsers.parseStudy(rows, text)
        if (summary.earnedTotal != null || summary.requiredTotal != null) {
            val box = card(inner, "毕业要求完成情况",
                "已获 ${summary.earnedTotal?.let { fmtNum(it) + " 学分" } ?: "未识别"} · " +
                    "要求 ${summary.requiredTotal?.let { fmtNum(it) + " 学分" } ?: "未识别"}")
            if (summary.earnedTotal != null && summary.requiredTotal != null) {
                addProgressRow(box, "总学分", summary.earnedTotal, summary.requiredTotal)
            }
        }
        if (summary.categories.isNotEmpty()) {
            val box = card(inner, "分类完成情况", "按页面识别，最终以教务审核为准")
            summary.categories.forEachIndexed { i, c ->
                addProgressRow(box, c.name, c.earned, c.required,
                    if (i % 2 == 0) UiPalette.PRIMARY else UiPalette.SUCCESS)
            }
        }
        val parsed = bestTable(data, listOf("课程", "学分", "要求", "类别"))
        if (parsed != null && parsed.second.isNotEmpty() && summary.categories.isEmpty()) {
            val (header, bodyRows) = parsed
            card(inner, "页面明细细表", "共 ${bodyRows.size} 行")
            for (r in bodyRows.take(80)) {
                val title = r.firstOrNull { it.isNotBlank() } ?: continue
                val body = r.mapIndexedNotNull { idx, cell ->
                    if (cell.isBlank() || cell == title) null
                    else header.getOrNull(idx)?.takeIf { it.isNotBlank() }?.let { "$it：$cell" } ?: cell
                }.joinToString("\n")
                card(inner, title, body)
            }
        }
        if (summary.earnedTotal == null && summary.categories.isEmpty() && (parsed == null || parsed.second.isEmpty())) {
            card(inner, "暂未识别到学分要求", "页面结构可能不同，请查看原文或打开网页版。")
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() && it.length > 4 }
                .distinct().take(30)
            if (lines.isNotEmpty()) card(inner, "页面摘要", lines.joinToString("\n"))
        }
        addButton(inner, "重新抓取此页", false) { startSingleExtraction("graduation") }
        addButton(inner, "打开网页版", false) { showWebView(true); webView.loadUrl(url) }
    }

    private fun renderClassroom() {
        val inner = scrollContent()
        pageHead(inner, "空教室查询", "自绘筛选器 · 后台填表 · 结果仍由原生卡片呈现")
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())
        val date = settingsPrefs.getString("classroom_date", today) ?: today
        val start = settingsPrefs.getString("classroom_start", "1") ?: "1"
        val end = settingsPrefs.getString("classroom_end", "4") ?: "4"
        val building = settingsPrefs.getString("classroom_building", "") ?: ""
        val filterBox = card(inner, "筛选条件",
            "日期、节次、教学楼。若教务页字段名不同，会显示填写诊断，可在网页版核对。")
        fun addField(label: String, field: EditText) {
            val wrap = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            wrap.addView(TextView(this).apply {
                text = label; textSize = 12f; setTextColor(UiPalette.MUTED)
            })
            wrap.addView(field, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) })
            filterBox.addView(wrap)
        }
        val dateInput = inputField("yyyy-MM-dd", date)
        val startInput = inputField("开始节（1–12）", start, true)
        val endInput = inputField("结束节（1–12）", end, true)
        val buildingInput = inputField("教学楼（可留空）", building)
        addField("日期", dateInput)
        val sectionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val startWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; addView(TextView(this@MainActivity).apply {
                text = "开始节"; textSize = 12f; setTextColor(UiPalette.MUTED)
            }); addView(startInput)
        }
        val endWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; addView(TextView(this@MainActivity).apply {
                text = "结束节"; textSize = 12f; setTextColor(UiPalette.MUTED)
            }); addView(endInput)
        }
        sectionRow.addView(startWrap, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            .apply { rightMargin = dp(8) })
        sectionRow.addView(endWrap, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        filterBox.addView(sectionRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })
        addField("教学楼", buildingInput)
        addButton(inner, "查询空教室", true) {
            val d = dateInput.text.toString().trim()
            val s = startInput.text.toString().trim().toIntOrNull()
            val e = endInput.text.toString().trim().toIntOrNull()
            val b = buildingInput.text.toString().trim()
            if (!Regex("""\d{4}-\d{2}-\d{2}""").matches(d) || parseSavedDate(d) == null) {
                dateInput.error = "格式 yyyy-MM-dd"; return@addButton
            }
            if (s == null || e == null || s !in 1..12 || e !in 1..12 || s > e) {
                startInput.error = "检查节次范围"; return@addButton
            }
            if (featureUrl("classroom").isBlank()) {
                Toast.makeText(this, "请在「更多→功能页地址」填写空教室查询地址", Toast.LENGTH_LONG).show()
                return@addButton
            }
            settingsPrefs.edit()
                .putString("classroom_date", d)
                .putString("classroom_start", s.toString())
                .putString("classroom_end", e.toString())
                .putString("classroom_building", b).apply()
            pendingClassroomFilters = mapOf(
                "date" to d, "start" to s.toString(), "end" to e.toString(), "building" to b
            )
            startSingleExtraction("classroom")
        }
        val url = featureUrl("classroom")
        if (url.isBlank()) {
            card(inner, "空教室查询地址尚未配置",
                "该功能页 URL/gnmkdm 尚未确认，没有编造地址。请在「更多 → 功能页地址」或 Config.URL_CLASSROOM 中填入实测地址。")
            addButton(inner, "填写功能页地址", false) { showUrlConfigDialog() }
            addButton(inner, "打开教务首页查找入口", false) {
                showWebView(true); webView.loadUrl(accessibleJwptUrl(Config.URL_JWPT_HOME))
            }
        }
        val data = cached("classroom")
        if (data != null) {
            val report = data.optString("filterReport")
            val parsed = bestTable(data, listOf("教室", "教学楼", "节次", "容量"))
            card(inner, "查询结果", cacheTimeText("classroom") +
                if (report.isNotBlank()) " · 填表：$report" else "")
            if (!data.optBoolean("queryAttempted")) {
                card(inner, "未确认自动点击查询",
                    "页面可能没有「查询」按钮或地址不是空教室页；下面的结果可能不是本次筛选。请打开网页版核对。")
            }
            if (parsed == null || parsed.second.isEmpty()) {
                if (data.optBoolean("queryAttempted")) {
                    if (report.contains("未找到")) {
                        card(inner, "筛选字段未能全部自动识别",
                            "后台填表诊断：$report\n请打开网页版核对，或在「更多→功能页地址」更换页面地址。")
                    } else {
                        card(inner, "没有符合条件的空教室", "可调整日期、节次或教学楼后重新查询。")
                    }
                } else {
                    card(inner, "暂未读取到查询结果",
                        "页面可能没有自动点查询或结果表格结构不同。可打开网页版核对。")
                    val raw = data.optString("text").trim()
                    if (raw.isNotEmpty()) card(inner, "页面原始文本", raw.take(1500))
                }
            } else {
                val (header, rows) = parsed
                card(inner, "找到 ${rows.size} 间（或 ${rows.size} 条）空教室", "按页面筛选结果展示")
                for (r in rows.take(100)) {
                    val titleIdx = header.indexOfFirst { it.contains("教室") || it.contains("房间") }
                    val title = r.getOrNull(titleIdx)?.takeIf { it.isNotBlank() }
                        ?: r.firstOrNull { it.isNotBlank() } ?: continue
                    val body = r.mapIndexedNotNull { i, cell ->
                        if (cell.isBlank() || cell == title) null
                        else header.getOrNull(i)?.takeIf { it.isNotBlank() }?.let { "$it：$cell" } ?: cell
                    }.joinToString("\n")
                    card(inner, title, body)
                }
            }
        }
        if (url.isNotBlank()) {
            addButton(inner, "打开网页版核对", false) { showWebView(true); webView.loadUrl(url) }
        }
    }

    private fun renderNotices() {
        val inner = scrollContent()
        pageHead(inner, "通知公告", "教务首页通知列表 · 点开在 App 内自绘查看正文")
        card(inner, "数据状态", cacheTimeText("notices"))
        val data = cached("notices")
        val array = data?.optJSONArray("notices")
        if (array == null || array.length() == 0) {
            renderFallback(inner, "notices", "通知公告", featureUrl("notices")); return
        }
        card(inner, "共 ${array.length()} 条通知", "点击卡片查看正文")
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val title = item.optString("title").trim()
            if (title.isEmpty()) continue
            val date = item.optString("date").trim()
            val url = item.optString("url").trim()
            if (url.isBlank()) continue
            clickableCard(inner, title,
                (if (date.isNotBlank()) "发布日期：$date · " else "") + "点击查看正文") {
                openNoticeDetail(title, url)
            }
        }
        addRefreshButton(inner, "notices")
    }

    private fun renderNoticeDetail() {
        val inner = scrollContent()
        val data = cached("noticeDetail")
        val title = pendingNoticeTitle.ifBlank { data?.optString("title").orEmpty() }
            .ifBlank { "通知正文" }
        pageHead(inner, title, "教务通知 · 本地缓存")
        val text = data?.optString("text")?.trim().orEmpty()
        val targetUrl = pendingNoticeUrl.ifBlank { accessibleJwptUrl(featureUrl("noticeDetail")) }
        if (text.isBlank() || noticeDetailFailed) {
            card(inner,
                if (noticeDetailFailed) "自动打开正文失败" else "暂未读取到正文",
                "可能是通知链接域名需要走 VPN 会话、页面结构变化或登录失效。\n" +
                    "已把通知链接中的 jwpt.cafuc.edu.cn 统一改写到当前教务 VPN 域名，仍失败时可直接打开网页版。")
            if (targetUrl.isNotBlank()) addButton(inner, "打开通知网页版", true) {
                showWebView(true); webView.loadUrl(targetUrl)
            }
            addButton(inner, "返回通知列表", false) { switchTab("notices") }
            if (targetUrl.isNotBlank()) addButton(inner, "重新加载正文", false) {
                openNoticeDetail(pendingNoticeTitle, targetUrl)
            }
            return
        }
        val cleaned = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        card(inner, "通知正文", cleaned)
        addButton(inner, "返回通知列表", false) { switchTab("notices") }
        if (targetUrl.isNotBlank()) {
            addButton(inner, "打开网页版", false) { showWebView(true); webView.loadUrl(targetUrl) }
            addButton(inner, "刷新正文", false) { openNoticeDetail(title, targetUrl) }
        }
    }

    private fun renderGeneric(
        tab: String, title: String, url: String, keywords: List<String> = emptyList()
    ) {
        val inner = scrollContent()
        pageHead(inner, title, "自绘查看 · 本地缓存")
        card(inner, "数据状态", cacheTimeText(tab))
        val parsed = bestTable(cached(tab), keywords)
        if (parsed == null || parsed.second.isEmpty()) {
            renderFallback(inner, tab, title, url); return
        }
        val (header, rows) = parsed
        for (r in rows.take(100)) {
            val titleCell = r.firstOrNull { it.isNotBlank() } ?: continue
            val body = r.mapIndexed { idx, cell ->
                val h = header.getOrNull(idx) ?: ""
                if (cell.isBlank() || cell == titleCell || h.isBlank()) ""
                else "$h：$cell"
            }.filter { it.isNotBlank() }.joinToString("\n")
            card(inner, titleCell, body)
        }
        addRefreshButton(inner, tab)
    }

    private fun addRefreshButton(inner: LinearLayout, tab: String? = null) {
        addButton(inner, if (tab == null) "刷新全部数据" else "刷新${tabLabel(tab)}", false) {
            if (tab == null) refreshAllData() else startSingleExtraction(tab)
        }
    }

    private fun showUrlConfigDialog() {
        val targets = listOf(
            "timetable" to "课表查询",
            "exams" to "考试安排",
            "classroom" to "空教室查询",
            "graduation" to "培养方案 / 毕业要求"
        )
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(8))
        }
        val fields = mutableListOf<Triple<String, EditText, String>>()
        box.addView(TextView(this).apply {
            text = "从教务系统菜单打开对应页面，复制地址栏完整 URL 填入。留空恢复 Config.kt 默认值；未知地址不要猜测。"
            textSize = 12f; setTextColor(UiPalette.MUTED)
        })
        for ((key, label) in targets) {
            val wrap = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(7), 0, dp(2))
            }
            wrap.addView(TextView(this).apply {
                text = label; textSize = 12f; setTextColor(UiPalette.TEXT)
            })
            val input = inputField("https://…", featureUrl(key))
            wrap.addView(input, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(3) })
            box.addView(wrap)
            fields.add(Triple(key, input, label))
        }
        scroll.addView(box)
        val dialog = AlertDialog.Builder(this)
            .setTitle("功能页地址配置")
            .setView(scroll)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val editor = settingsPrefs.edit()
                for ((key, input, label) in fields) {
                    val value = input.text.toString().trim()
                    if (value.isNotEmpty() && !value.startsWith("http://") && !value.startsWith("https://")) {
                        input.error = "$label 需要完整 http(s) 地址"
                        return@setOnClickListener
                    }
                    if (value.isEmpty()) editor.remove("url_$key") else editor.putString("url_$key", value)
                }
                editor.apply()
                dialog.dismiss()
                Toast.makeText(this, "地址已保存", Toast.LENGTH_SHORT).show()
                if (currentTab in listOf("timetable", "exams", "classroom", "graduation")) {
                    switchTab(currentTab)
                }
            }
        }
        dialog.show()
    }

    private fun renderMore() {
        val inner = scrollContent()
        pageHead(inner, "更多", "扩展功能、网页地址、账号与调试信息")
        card(inner, "扩展功能", "培养方案和空教室地址需真机核对后配置；页面可达时自动提取。")
        addButton(inner, "培养方案 / 毕业要求（自绘）", false) { switchTab("graduation") }
        addButton(inner, "空教室查询（自绘筛选）", false) { switchTab("classroom") }
        addButton(inner, "功能页地址（真机核对后填写）", false) { showUrlConfigDialog() }
        card(inner, "教务网页", "提交类操作仍在网页版中完成（桌面版布局，可缩放）")
        fun webButton(label: String, url: String) {
            addButton(inner, label, false) {
                showWebView(true); setStatus("教务网页：$label（点下方按钮回到 App）")
                webView.loadUrl(url)
            }
        }
        webButton("打开教务系统（选课/报名/教学评价）", accessibleJwptUrl(Config.URL_JWPT_HOME))
        webButton("教学执行计划网页版", featureUrl("plan"))
        webButton("融合门户", Config.PORTAL_URL)
        card(inner, "账号", "当前账号：${store.username() ?: "未保存"} · " +
            if (loggedIn) "已登录" else "未登录")
        addButton(inner, "重新登录", false) {
            loggedIn = false; lastAutoFillAt = 0; startAutoLogin(force = true)
        }
        addButton(inner, "修改账号密码", false) { showCredentialForm(firstTime = false) }
        addButton(inner, "退出登录并清除保存的账号密码", false) {
            store.clear(); loggedIn = false; pendingDataRefresh = false
            activeJwptBase = ""
            settingsPrefs.edit().remove("active_jwpt_base").apply()
            extractingTab = null; extractQueue.clear(); portalRun++
            cachePrefs.edit().clear().putInt("cache_version", 8).apply()
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            Toast.makeText(this, "已清除", Toast.LENGTH_SHORT).show()
            showCredentialForm(firstTime = true)
        }
        val logText = synchronized(debugLog) { debugLog.joinToString("\n") }
        card(inner, "调试日志", logText.ifEmpty { "暂无" })
        card(inner, "关于", "飞院教务 v1.0.5 · 本地运行 · 账号密码 Keystore 加密存本机")
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (currentTab == "timetable" && !formOpen && closeWebBtn.visibility != View.VISIBLE) {
            contentArea.post { if (currentTab == "timetable" && !formOpen && closeWebBtn.visibility != View.VISIBLE) renderTimetable() }
        }
    }

    override fun onBackPressed() {
        if (currentTab == "noticeDetail") {
            switchTab("notices")
            return
        }
        if (currentTab == "graduation") {
            switchTab("more")
            return
        }
        if (closeWebBtn.visibility == View.VISIBLE) {
            if (webView.canGoBack()) webView.goBack()
            else { showWebView(false); switchTab(currentTab) }
        } else super.onBackPressed()
    }

    private val updateClock = object : Runnable {
        override fun run() {
            if (!formOpen && closeWebBtn.visibility != View.VISIBLE && currentFocus !is EditText &&
                currentTab in listOf("grades", "exams", "timetable")) {
                val old = contentArea.getChildAt(0)?.scrollY ?: 0
                switchTab(currentTab)
                contentArea.getChildAt(0)?.let { view -> view.post { view.scrollTo(0, old) } }
            }
            webView.postDelayed(this, 60000L - System.currentTimeMillis() % 60000L)
        }
    }
    override fun onResume() {
        super.onResume()
        webView.post(updateClock)
    }
    override fun onPause() {
        webView.removeCallbacks(updateClock)
        super.onPause()

        CookieManager.getInstance().flush()
    }
}

private const val REQ_IMPORT_CALENDAR = 7301
