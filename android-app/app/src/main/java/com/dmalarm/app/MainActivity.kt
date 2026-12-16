package com.dmalarm.app

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var rootFrame: FrameLayout
    private lateinit var extractor: SharePageExtractor

    private lateinit var tabAlarmBtn: TextView
    private lateinit var tabScheduleBtn: TextView
    private lateinit var alarmTabContainer: LinearLayout
    private lateinit var scheduleTabContainer: LinearLayout

    private lateinit var nextScheduleBanner: TextView
    private lateinit var creditProgressText: TextView
    private lateinit var creditSubText: TextView
    private lateinit var creditProgressBar: View
    private lateinit var creditProgressSpacer: View
    private lateinit var creditProgressBg: LinearLayout
    private lateinit var webSyncCard: LinearLayout
    private lateinit var webSyncTitle: TextView
    private lateinit var webSyncSub: TextView
    private lateinit var webSyncActionPill: TextView
    private lateinit var webSyncBtnRow: LinearLayout
    private lateinit var btnWebSyncNow: Button
    private lateinit var btnWebAutoToggle: Button
    private lateinit var urlInput: EditText
    private lateinit var btnPasteParse: Button
    private lateinit var btnParseCurrent: Button
    private lateinit var statusTipView: TextView

    private lateinit var draftContainer: LinearLayout
    private lateinit var alarmsContainer: LinearLayout
    private lateinit var scheduleListContainer: LinearLayout
    private lateinit var scheduleFilterRow: LinearLayout
    private lateinit var schedHeaderTitle: TextView
    private lateinit var schedHeaderSubText: TextView
    private lateinit var schedToolsRow: LinearLayout
    private lateinit var btnBackfillDetails: Button
    private lateinit var btnAiModeToggle: Button
    private lateinit var aiToolbarRow: LinearLayout
    private lateinit var btnAiRunClassify: Button

    private lateinit var permRow: LinearLayout
    private lateinit var setupPanel: LinearLayout
    private lateinit var toggleSetupBtn: TextView
    private lateinit var alarmsCountTitle: TextView

    private var activeTab = 0 // 0 = 抢号闹钟, 1 = 活动时间排序
    private var scheduleFilter = 0 // 0 = 全部待参加, 1 = 仅看已报名
    private var aiCategoryMode = false
    private var isAiClassifying = false
    private var aiStatusHint = ""

    private var draft: ParsedActivity? = null
    private var isParsing = false
    private var isBackfilling = false
    private var isWebSyncing = false
    private var showSetup = false
    private var autoAddAfterParse = true
    private var lastAutoHandledUrl = ""

    private val netExecutor = Executors.newSingleThreadExecutor()
    private val aiExecutor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val tickRunnable = object : Runnable {
        override fun run() {
            renderAlarmList()
            if (!aiCategoryMode) {
                renderScheduleTab()
            }
            handler.postDelayed(this, 15_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#1E40AF")

        val uiPrefs = getSharedPreferences("dmalarm_prefs", Context.MODE_PRIVATE)
        autoAddAfterParse = uiPrefs.getBoolean("auto_add_after_parse", true)
        lastAutoHandledUrl = uiPrefs.getString("last_clip_key", "") ?: ""

        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#F4F6FA"))
        }
        extractor = SharePageExtractor(rootFrame)

        buildMainUi()
        setContentView(rootFrame)

        AlarmStorage.pruneEndedRecords(this, System.currentTimeMillis())
        AlarmHelper.restorePendingAlarms(this)
        WebSyncScheduler.ensureScheduled(this)
        AlarmHelper.requestNotificationPermission(this)
        handleIncomingIntent(intent)
        refreshAll()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) {
            setIntent(intent)
            handleIncomingIntent(intent)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshAll()
        handler.removeCallbacks(tickRunnable)
        handler.postDelayed(tickRunnable, 15_000L)

        val token = WebSyncStorage.getToken(this)
        if (token.isNotEmpty() && !WebSyncStorage.isExpired(this) && !isWebSyncing) {
            WebSyncScheduler.ensureScheduled(this)
            val age = System.currentTimeMillis() - WebSyncStorage.getLastSyncAt(this)
            if (age > 60_000L) {
                triggerWebSync(silent = true)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(tickRunnable)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !isParsing && !isBackfilling) {
            handler.postDelayed({ readClipboardAndParse(silent = true) }, 120L)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshAll()
    }

    override fun onDestroy() {
        super.onDestroy()
        extractor.cancel()
        handler.removeCallbacks(tickRunnable)
    }

    private fun handleIncomingIntent(src: Intent?) {
        if (src == null) return
        if (src.getBooleanExtra(AlarmConstants.EXTRA_OPEN_WEB_LOGIN, false)) {
            handler.post { showWebLoginDialog() }
        }
        if (src.action == Intent.ACTION_SEND) {
            val sharedText = src.getStringExtra(Intent.EXTRA_TEXT)
            val url = ShareTextParser.extractShareUrl(sharedText)
            if (url.isNotEmpty()) {
                urlInput.setText(url)
                parseUrl(url)
            }
        }
    }

    private fun saveLastHandledClipKey(clipKey: String) {
        if (clipKey.isEmpty()) return
        lastAutoHandledUrl = clipKey
        getSharedPreferences("dmalarm_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("last_clip_key", clipKey)
            .apply()
    }

    private fun dp(v: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
    ).toInt()

    private fun cardBg(colorHex: String = "#FFFFFF", radiusDp: Int = 14, strokeHex: String? = null): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(colorHex))
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeHex != null) setStroke(dp(1), Color.parseColor(strokeHex))
        }
    }

    private fun buildMainUi() {
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(28))
        }

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardBg("#1E40AF", 14)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(this).apply {
            text = "到梦抢号闹钟"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = Typeface.DEFAULT_BOLD
        })
        titleCol.addView(TextView(this).apply {
            text = "复制分享链接自动定闹钟 · 活动开始时间排序规划"
            setTextColor(Color.parseColor("#BFDBFE"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(2), 0, 0)
        })
        topBar.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        topBar.addView(TextView(this).apply {
            text = "+ 手动定"
            setTextColor(Color.parseColor("#1E3A8A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            background = cardBg("#DBEAFE", 99)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { openManualDraft() }
        })
        content.addView(topBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        // Top 2-Tab Segmented Switcher
        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = cardBg("#E2E8F0", 12)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        tabAlarmBtn = TextView(this).apply {
            text = "⏰ 抢号闹钟"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(8), dp(9), dp(8), dp(9))
            setOnClickListener { switchTab(0) }
        }
        tabScheduleBtn = TextView(this).apply {
            text = "📅 活动排序"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(8), dp(9), dp(8), dp(9))
            setOnClickListener { switchTab(1) }
        }
        tabBar.addView(tabAlarmBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        tabBar.addView(tabScheduleBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(tabBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        // Compact Credit Progress Card (shared across tabs)
        val creditsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#FFFFFF", 14, "#DBEAFE")
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val creditTopRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val creditTextCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        creditProgressText = TextView(this).apply {
            text = "🎓 素拓学时：0 / 60"
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
        }
        creditSubText = TextView(this).apply {
            text = "完成活动点「完成+学时」或右侧快捷累加"
            setTextColor(Color.parseColor("#64748B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        }
        creditTextCol.addView(creditProgressText)
        creditTextCol.addView(creditSubText)
        creditTopRow.addView(creditTextCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })

        creditTopRow.addView(TextView(this).apply {
            text = "设目标/已修"
            setTextColor(Color.parseColor("#1E40AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            background = cardBg("#EFF6FF", 99, "#BFDBFE")
            setPadding(dp(10), dp(5), dp(10), dp(5))
            setOnClickListener { showCreditsGoalDialog() }
        })
        creditsCard.addView(creditTopRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) })

        creditProgressBg = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 100f
            background = cardBg("#E2E8F0", 99)
        }
        creditProgressBar = View(this).apply {
            background = cardBg("#2563EB", 99)
        }
        creditProgressSpacer = View(this)
        creditProgressBg.addView(creditProgressBar, LinearLayout.LayoutParams(0, dp(6), 0f))
        creditProgressBg.addView(creditProgressSpacer, LinearLayout.LayoutParams(0, dp(6), 100f))
        creditsCard.addView(creditProgressBg, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(6)
        ).apply { bottomMargin = dp(8) })

        val creditAddRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun makeQuickCreditBtn(label: String, bgHex: String, fgHex: String, onTap: () -> Unit): TextView {
            return TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(fgHex))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                background = cardBg(bgHex, 8)
                setPadding(dp(6), dp(6), dp(6), dp(6))
                setOnClickListener { onTap() }
            }
        }
        creditAddRow.addView(makeQuickCreditBtn("+3 学时", "#DCFCE7", "#15803D") {
            AlarmStorage.addBaseCredits(this, 3.0)
            toast("已加 +3 学时")
            renderCreditsCard()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })

        creditAddRow.addView(makeQuickCreditBtn("+9 学时", "#DBEAFE", "#1D4ED8") {
            AlarmStorage.addBaseCredits(this, 9.0)
            toast("已加 +9 学时")
            renderCreditsCard()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })

        creditAddRow.addView(makeQuickCreditBtn("+2 学时", "#E0F2FE", "#0369A1") {
            AlarmStorage.addBaseCredits(this, 2.0)
            toast("已加 +2 学时")
            renderCreditsCard()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })

        creditAddRow.addView(makeQuickCreditBtn("+自定义", "#F1F5F9", "#334155") {
            showCustomAddCreditsDialog()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        creditsCard.addView(creditAddRow)
        content.addView(creditsCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        // Web Account Auto-Sync Card
        webSyncCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#FFFFFF", 14, "#DBEAFE")
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val webTopRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val webTextCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        webSyncTitle = TextView(this).apply {
            text = "🔗 到梦网页同步：未绑定"
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
        }
        webSyncSub = TextView(this).apply {
            text = "绑定后自动将「我关注的(规划中)」转闹钟，并将「我报名的」加入排序"
            setTextColor(Color.parseColor("#64748B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, dp(2), 0, 0)
        }
        webTextCol.addView(webSyncTitle)
        webTextCol.addView(webSyncSub)
        webTopRow.addView(webTextCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })

        webSyncActionPill = TextView(this).apply {
            text = "扫码绑定"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            background = cardBg("#2563EB", 99)
            setPadding(dp(11), dp(6), dp(11), dp(6))
            setOnClickListener { showWebLoginDialog() }
        }
        webTopRow.addView(webSyncActionPill)
        webSyncCard.addView(webTopRow)

        webSyncBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        btnWebSyncNow = Button(this).apply {
            text = "🔄 立即同步网页"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = cardBg("#2563EB", 8)
            setOnClickListener { triggerWebSync(silent = false) }
        }
        btnWebAutoToggle = Button(this).apply {
            text = "⏰ 后台巡检:开"
            setTextColor(Color.parseColor("#1E40AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            isAllCaps = false
            background = cardBg("#EFF6FF", 8)
            setOnClickListener {
                val next = !WebSyncStorage.isAutoSyncEnabled(this@MainActivity)
                WebSyncStorage.setAutoSyncEnabled(this@MainActivity, next)
                renderWebSyncCard()
                toast(if (next) "已开启后台每15分钟自动同步" else "已暂停后台自动巡检（仍可手动同步）")
            }
        }
        webSyncBtnRow.addView(btnWebSyncNow, LinearLayout.LayoutParams(0, dp(34), 1.15f).apply { rightMargin = dp(8) })
        webSyncBtnRow.addView(btnWebAutoToggle, LinearLayout.LayoutParams(0, dp(34), 0.95f))
        webSyncCard.addView(webSyncBtnRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        content.addView(webSyncCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        // ========== TAB 0: 抢号闹钟 ==========
        alarmTabContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Next upcoming activity quick banner
        nextScheduleBanner = TextView(this).apply {
            setTextColor(Color.parseColor("#1E3A8A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            background = cardBg("#EFF6FF", 12, "#BFDBFE")
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
            setOnClickListener { switchTab(1) }
        }
        alarmTabContainer.addView(nextScheduleBanner, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        // Hero Paste Card
        val heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#FFFFFF", 14, "#DBEAFE")
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }

        urlInput = EditText(this).apply {
            hint = "粘贴 https://apph5.5idream.net/share/activity?share=..."
            setHintTextColor(Color.parseColor("#94A3B8"))
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            background = cardBg("#F8FAFC", 10, "#CBD5E1")
            setPadding(dp(12), dp(10), dp(12), dp(10))
            maxLines = 2
        }
        heroCard.addView(urlInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnPasteParse = Button(this).apply {
            text = "粘贴剪贴板并识别"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = cardBg("#2563EB", 10)
            setOnClickListener { readClipboardAndParse(silent = false) }
        }
        btnRow.addView(btnPasteParse, LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(8) })

        btnParseCurrent = Button(this).apply {
            text = "解析当前"
            setTextColor(Color.parseColor("#1E40AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = cardBg("#E0E7FF", 10)
            setPadding(dp(14), 0, dp(14), 0)
            setOnClickListener {
                val u = ShareTextParser.extractShareUrl(urlInput.text.toString())
                if (u.isEmpty()) {
                    toast("请先输入或粘贴有效的 apph5.5idream.net 分享链接")
                } else {
                    urlInput.setText(u)
                    parseUrl(u)
                }
            }
        }
        btnRow.addView(btnParseCurrent, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)))
        heroCard.addView(btnRow)

        val autoRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        autoRow.addView(TextView(this).apply {
            text = "复制链接切回自动定闹钟（准点不提前）"
            setTextColor(Color.parseColor("#334155"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        autoRow.addView(Switch(this).apply {
            isChecked = autoAddAfterParse
            setOnCheckedChangeListener { _, checked ->
                autoAddAfterParse = checked
                getSharedPreferences("dmalarm_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean("auto_add_after_parse", checked)
                    .apply()
            }
        })
        heroCard.addView(autoRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        val calGlobalRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        calGlobalRow.addView(TextView(this).apply {
            text = "同步写入手机系统日历提醒（默认关闭）"
            setTextColor(Color.parseColor("#334155"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        calGlobalRow.addView(Switch(this).apply {
            isChecked = AlarmStorage.isCalendarSyncEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                AlarmStorage.setCalendarSyncEnabled(this@MainActivity, checked)
                draft?.let {
                    it.syncCalendar = checked
                    renderDraftCard()
                }
                if (checked && checkSelfPermission("android.permission.WRITE_CALENDAR") != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf("android.permission.READ_CALENDAR", "android.permission.WRITE_CALENDAR"), 9528)
                }
                toast(if (checked) "已开启系统日历双重提醒" else "已关闭系统日历写入（仅用本软件闹钟）")
            }
        })
        heroCard.addView(calGlobalRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        statusTipView = TextView(this).apply {
            setTextColor(Color.parseColor("#1E40AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            background = cardBg("#EFF6FF", 8)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            visibility = View.GONE
        }
        heroCard.addView(statusTipView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        alarmTabContainer.addView(heroCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })

        // Draft Confirmation Container
        draftContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#FFFFFF", 14, "#93C5FD")
            setPadding(dp(14), dp(14), dp(14), dp(14))
            visibility = View.GONE
        }
        alarmTabContainer.addView(draftContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })

        // Alarms List Card
        val listCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#FFFFFF", 14)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val listHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        alarmsCountTitle = TextView(this).apply {
            text = "已定抢号闹钟（0）"
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
        }
        listHeader.addView(alarmsCountTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        listHeader.addView(TextView(this).apply {
            text = "刷新"
            setTextColor(Color.parseColor("#2563EB"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(8), dp(4), 0, dp(4))
            setOnClickListener { refreshAll() }
        })
        listCard.addView(listHeader, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        alarmsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listCard.addView(alarmsContainer)
        alarmTabContainer.addView(listCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })

        // Redmi Setup Card
        val permCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#FFFFFF", 14)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val permHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener {
                showSetup = !showSetup
                setupPanel.visibility = if (showSetup) View.VISIBLE else View.GONE
                toggleSetupBtn.text = if (showSetup) "收起" else "展开设置"
            }
        }
        permHeader.addView(TextView(this).apply {
            text = "红米/小米防杀后台与响铃测试"
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        toggleSetupBtn = TextView(this).apply {
            text = "展开设置"
            setTextColor(Color.parseColor("#2563EB"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        permHeader.addView(toggleSetupBtn)
        permCard.addView(permHeader, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        permRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        permCard.addView(permRow)

        setupPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        setupPanel.addView(TextView(this).apply {
            text = "小米/澎湃OS 建议开齐「精确闹钟 + 通知权限 + 省电无限制 + 自启动 + 悬浮窗/后台弹出 + 锁屏显示」，一次设好永不漏响："
            setTextColor(Color.parseColor("#64748B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(8), 0, dp(10))
        })

        val miuiRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        miuiRow.addView(Button(this).apply {
            text = "开小米自启动"
            setTextColor(Color.parseColor("#334155"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isAllCaps = false
            background = cardBg("#F1F5F9", 10)
            setOnClickListener { AlarmHelper.openMiuiAutostart(this@MainActivity) }
        }, LinearLayout.LayoutParams(0, dp(38), 1f).apply { rightMargin = dp(8) })
        miuiRow.addView(Button(this).apply {
            text = "系统应用详情页"
            setTextColor(Color.parseColor("#334155"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isAllCaps = false
            background = cardBg("#F1F5F9", 10)
            setOnClickListener { AlarmHelper.openAppDetailsSettings(this@MainActivity) }
        }, LinearLayout.LayoutParams(0, dp(38), 1f))
        setupPanel.addView(miuiRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        val testRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        testRow.addView(Button(this).apply {
            text = "测试 5 秒后锁屏响铃"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = cardBg("#EA580C", 10)
            setOnClickListener { triggerTestAlarm() }
        }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { rightMargin = dp(8) })
        testRow.addView(Button(this).apply {
            text = "停止响铃"
            setTextColor(Color.parseColor("#334155"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isAllCaps = false
            background = cardBg("#F1F5F9", 10)
            setPadding(dp(14), 0, dp(14), 0)
            setOnClickListener { AlarmHelper.stopRinging(this@MainActivity) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)))
        setupPanel.addView(testRow)

        permCard.addView(setupPanel)
        alarmTabContainer.addView(permCard)
        content.addView(alarmTabContainer)

        // ========== TAB 1: 活动时间排序 ==========
        scheduleTabContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        val schedHeaderCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#FFFFFF", 14, "#DBEAFE")
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        schedHeaderTitle = TextView(this).apply {
            text = "按活动开始时间排序（线下签到规划表）"
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
        }
        schedHeaderCard.addView(schedHeaderTitle)
        schedHeaderSubText = TextView(this).apply {
            text = "最早举办的活动排在最前；完全同时段的自动归在同一组方便取舍；部分重叠会自动预警"
            setTextColor(Color.parseColor("#64748B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, dp(10))
        }
        schedHeaderCard.addView(schedHeaderSubText)

        scheduleFilterRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        schedHeaderCard.addView(scheduleFilterRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        schedToolsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnBackfillDetails = Button(this).apply {
            text = "补全缺失时间/地点"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = cardBg("#2563EB", 10)
            visibility = View.GONE
            setOnClickListener { backfillMissingDetails() }
        }
        schedToolsRow.addView(btnBackfillDetails, LinearLayout.LayoutParams(0, dp(36), 1f).apply { rightMargin = dp(8) })

        schedToolsRow.addView(Button(this).apply {
            text = "📋 复制行程清单"
            setTextColor(Color.parseColor("#1E40AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = cardBg("#E0E7FF", 10)
            setPadding(dp(14), 0, dp(14), 0)
            setOnClickListener { copyScheduleSummary() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)))

        schedHeaderCard.addView(schedToolsRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        btnAiModeToggle = Button(this).apply {
            text = "🤖 AI任务分类（区分可提前完成 / 需本人到场）"
            setTextColor(Color.parseColor("#4338CA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = cardBg("#EEF2FF", 10, "#C7D2FE")
            setOnClickListener { toggleAiCategoryMode() }
        }
        schedHeaderCard.addView(btnAiModeToggle, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(38)
        ))

        aiToolbarRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        btnAiRunClassify = Button(this).apply {
            text = "🔄 扫描未分类活动"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = cardBg("#4F46E5", 10)
            setOnClickListener { runAiClassifyEligibleRecords(forceAll = false) }
        }
        aiToolbarRow.addView(btnAiRunClassify, LinearLayout.LayoutParams(0, dp(36), 1.3f).apply { rightMargin = dp(8) })
        aiToolbarRow.addView(Button(this).apply {
            text = "⚙️ 千问设置"
            setTextColor(Color.parseColor("#334155"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = cardBg("#F1F5F9", 10)
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener { showAiConfigDialog(autoScanAfterSave = false) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)))
        schedHeaderCard.addView(aiToolbarRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        scheduleTabContainer.addView(schedHeaderCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })

        scheduleListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scheduleTabContainer.addView(scheduleListContainer)
        content.addView(scheduleTabContainer)

        scroll.addView(content)
        rootFrame.addView(scroll, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        updateTabBarStyle()
    }

    private fun switchTab(tabIndex: Int) {
        activeTab = tabIndex
        alarmTabContainer.visibility = if (tabIndex == 0) View.VISIBLE else View.GONE
        scheduleTabContainer.visibility = if (tabIndex == 1) View.VISIBLE else View.GONE
        updateTabBarStyle()
        if (tabIndex == 1) {
            renderScheduleTab()
        }
    }

    private fun updateTabBarStyle() {
        val all = AlarmStorage.listRecords(this)
        val alarmCount = all.count { it.hasAlarm }
        val schedCount = all.count { it.id != "test_alarm_once" }

        tabAlarmBtn.text = "⏰ 抢号闹钟 ($alarmCount)"
        tabScheduleBtn.text = "📅 活动排序 ($schedCount)"

        if (activeTab == 0) {
            tabAlarmBtn.background = cardBg("#FFFFFF", 10)
            tabAlarmBtn.setTextColor(Color.parseColor("#1E40AF"))
            tabAlarmBtn.typeface = Typeface.DEFAULT_BOLD
            tabScheduleBtn.background = null
            tabScheduleBtn.setTextColor(Color.parseColor("#475569"))
            tabScheduleBtn.typeface = Typeface.DEFAULT
        } else {
            tabScheduleBtn.background = cardBg("#FFFFFF", 10)
            tabScheduleBtn.setTextColor(Color.parseColor("#1E40AF"))
            tabScheduleBtn.typeface = Typeface.DEFAULT_BOLD
            tabAlarmBtn.background = null
            tabAlarmBtn.setTextColor(Color.parseColor("#475569"))
            tabAlarmBtn.typeface = Typeface.DEFAULT
        }
    }

    private fun setStatusTip(msg: String) {
        if (msg.isEmpty()) {
            statusTipView.visibility = View.GONE
        } else {
            statusTipView.text = msg
            statusTipView.visibility = View.VISIBLE
        }
    }

    private fun readClipboardAndParse(silent: Boolean) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = cm.primaryClip
        val raw = if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0).coerceToText(this)?.toString().orEmpty()
        } else ""

        val url = ShareTextParser.extractShareUrl(raw)
        if (url.isEmpty()) {
            if (!silent) toast("剪贴板里没有到梦空间分享链接")
            return
        }
        val clipTs = if (Build.VERSION.SDK_INT >= 26) {
            clip?.description?.timestamp ?: 0L
        } else 0L
        val clipKey = if (clipTs > 0L) "$url@$clipTs" else url
        if (silent && clipKey == lastAutoHandledUrl) return
        urlInput.setText(url)
        parseUrl(url, pendingClipKey = clipKey)
    }

    private fun parseUrl(url: String, pendingClipKey: String = "") {
        if (isParsing) return

        val existingByUrl = AlarmStorage.findByShareUrl(this, url)
        if (existingByUrl != null) {
            saveLastHandledClipKey(pendingClipKey)
            val existingTime = existingByUrl.signupTime.ifEmpty {
                ShareTextParser.formatDateTime(existingByUrl.triggerAt)
            }
            val msg = "已有该活动：《${existingByUrl.title}》（$existingTime），无需重复添加"
            setStatusTip(msg)
            toast(msg)
            return
        }

        isParsing = true
        btnPasteParse.text = "正在读取网页..."
        btnPasteParse.isEnabled = false
        setStatusTip("正在极速解析活动详情、报名与开场时间...")

        extractor.extractParsed(
            shareUrl = url,
            onParsed = { parsed ->
                isParsing = false
                btnPasteParse.text = "粘贴剪贴板并识别"
                btnPasteParse.isEnabled = true
                val signupMs = ShareTextParser.parseLocalDateTime(parsed.dateStr, parsed.timeStr)
                val signupDisplay = if (parsed.dateStr.isNotEmpty() && parsed.timeStr.isNotEmpty()) {
                    "${parsed.dateStr} ${parsed.timeStr}"
                } else ""
                val candidateId = if (parsed.activityId.isNotEmpty()) "act_${parsed.activityId}" else ""

                val dup = AlarmStorage.findDuplicate(
                    context = this,
                    id = candidateId,
                    title = parsed.title,
                    signupTime = signupDisplay,
                    triggerAt = signupMs,
                    shareUrl = url
                )
                if (dup != null) {
                    parsed.syncCalendar = AlarmStorage.isCalendarSyncEnabled(this)
                saveLastHandledClipKey(pendingClipKey)
                    val dupTime = dup.signupTime.ifEmpty { ShareTextParser.formatDateTime(dup.triggerAt) }
                    val dupMsg = "已有相同活动：《${dup.title}》（$dupTime），已跳过重复添加"
                    draft = null
                    setStatusTip(dupMsg)
                    toast(dupMsg)
                    renderDraftCard()
                    return@extractParsed
                }

                parsed.syncCalendar = AlarmStorage.isCalendarSyncEnabled(this)
                saveLastHandledClipKey(pendingClipKey)

                if (autoAddAfterParse && signupMs > System.currentTimeMillis()) {
                    scheduleDraftInternal(parsed, isAuto = true)
                    return@extractParsed
                }

                draft = parsed
                if (parsed.dateStr.isEmpty() || parsed.timeStr.isEmpty()) {
                    setStatusTip("已提取活动名称，但未识别出报名时间，请手动补充")
                } else if (signupMs <= System.currentTimeMillis()) {
                    setStatusTip("该活动报名时间已开始（${parsed.dateStr} ${parsed.timeStr}），可直接报名或加入行程排序表")
                } else {
                    val creditHint = if (parsed.credits > 0.0) " · +${ShareTextParser.formatCredits(parsed.credits)}学时" else ""
                    setStatusTip("提取成功：${parsed.title}（开抢 ${parsed.dateStr} ${parsed.timeStr}$creditHint）")
                }
                renderDraftCard()
            },
            onError = { err ->
                isParsing = false
                btnPasteParse.text = "粘贴剪贴板并识别"
                btnPasteParse.isEnabled = true
                setStatusTip(err)
                toast(err)
            }
        )
    }

    private fun openManualDraft() {
        switchTab(0)
        val cal = Calendar.getInstance().apply { add(Calendar.HOUR_OF_DAY, 1) }
        draft = ParsedActivity(
            isManual = true,
            title = "",
            dateStr = "${cal.get(Calendar.YEAR)}-${ShareTextParser.pad2(cal.get(Calendar.MONTH) + 1)}-${ShareTextParser.pad2(cal.get(Calendar.DAY_OF_MONTH))}",
            timeStr = "${ShareTextParser.pad2(cal.get(Calendar.HOUR_OF_DAY))}:${ShareTextParser.pad2(cal.get(Calendar.MINUTE))}",
            shareUrl = ShareTextParser.extractShareUrl(urlInput.text.toString()),
            advanceMin = 0,
            syncCalendar = AlarmStorage.isCalendarSyncEnabled(this)
        )
        renderDraftCard()
    }

    private fun renderDraftCard() {
        draftContainer.removeAllViews()
        val d = draft
        if (d == null) {
            draftContainer.visibility = View.GONE
            return
        }
        draftContainer.visibility = View.VISIBLE

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(TextView(this).apply {
            text = if (d.isManual) "手动录入活动闹钟" else "已自动提取活动信息"
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(this).apply {
            text = "收起"
            setTextColor(Color.parseColor("#2563EB"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(8), dp(4), 0, dp(4))
            setOnClickListener {
                draft = null
                renderDraftCard()
            }
        })
        draftContainer.addView(head, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        if (d.badges.isNotEmpty()) {
            val badgeWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            for (b in d.badges) {
                val (bg, fg) = when (b.level) {
                    "red" -> "#FEE2E2" to "#B91C1C"
                    "orange" -> "#FFEDD5" to "#C2410C"
                    else -> "#DCFCE7" to "#15803D"
                }
                badgeWrap.addView(TextView(this).apply {
                    text = b.text
                    setTextColor(Color.parseColor(fg))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.DEFAULT_BOLD
                    background = cardBg(bg, 99)
                    setPadding(dp(10), dp(4), dp(10), dp(4))
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(6)
                })
            }
            draftContainer.addView(badgeWrap)
        }

        draftContainer.addView(labelView("活动名称"))
        draftContainer.addView(EditText(this).apply {
            setText(d.title)
            hint = "输入活动名称"
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            background = cardBg("#F8FAFC", 10, "#E2E8F0")
            setPadding(dp(12), dp(10), dp(12), dp(10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    d.title = s?.toString().orEmpty()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        draftContainer.addView(labelView("活动地点（用于行程排序）"))
        draftContainer.addView(EditText(this).apply {
            setText(d.location)
            hint = "例如：东区食堂一楼 / 演艺大厅 / 线上"
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            background = cardBg("#F8FAFC", 10, "#E2E8F0")
            setPadding(dp(12), dp(9), dp(12), dp(9))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    d.location = s?.toString().orEmpty()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        // Meta row
        fun metaBox(lbl: String, valStr: String): LinearLayout {
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBg("#F8FAFC", 10)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                addView(TextView(this@MainActivity).apply {
                    text = lbl
                    setTextColor(Color.parseColor("#64748B"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                })
                addView(TextView(this@MainActivity).apply {
                    text = valStr
                    setTextColor(Color.parseColor("#0F172A"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.DEFAULT_BOLD
                })
            }
        }
        val actTimeDisplay = if (d.activityStartMs > 0L) {
            ShareTextParser.formatSlotHeader(d.activityStartMs, d.activityEndMs)
        } else {
            d.activityTimeStr.ifEmpty { "未识别（点下方可选）" }
        }
        val actTimeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardBg("#F8FAFC", 10, "#E2E8F0")
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setOnClickListener {
                val cal = Calendar.getInstance().apply {
                    if (d.activityStartMs > 0L) timeInMillis = d.activityStartMs
                    else add(Calendar.DAY_OF_MONTH, 1)
                }
                DatePickerDialog(this@MainActivity, { _, py, pm, pd ->
                    TimePickerDialog(this@MainActivity, { _, ph, pmin ->
                        val pickedStart = Calendar.getInstance().apply {
                            set(py, pm, pd, ph, pmin, 0)
                            set(Calendar.MILLISECOND, 0)
                        }.timeInMillis
                        d.activityStartMs = pickedStart
                        if (d.activityEndMs <= pickedStart) {
                            d.activityEndMs = pickedStart + 90 * 60_000L
                        }
                        d.activityTimeStr = ShareTextParser.formatSlotHeader(d.activityStartMs, d.activityEndMs)
                        renderDraftCard()
                    }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show()
                }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
            }
        }
        actTimeRow.addView(metaBox("活动举办时间（点此修改）", actTimeDisplay), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f).apply { rightMargin = dp(8) })
        val creditTxt = if (d.credits > 0.0) "+${ShareTextParser.formatCredits(d.credits)}学时" else "未标注"
        actTimeRow.addView(metaBox("参与学时 / 名额", "$creditTxt · ${d.quota.ifEmpty { "未知" }}"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.95f))
        draftContainer.addView(actTimeRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        // Credits quick selector on Draft
        draftContainer.addView(labelView("参与学时标记（默认按参与者 2/3/9，不含工作人员 4/10）"))
        val credChipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (cOpt in listOf(0.0, 2.0, 3.0, 9.0)) {
            val selected = kotlin.math.abs(d.credits - cOpt) < 0.01
            val lbl = if (cOpt == 0.0) "不标" else "+${ShareTextParser.formatCredits(cOpt)}学时"
            credChipRow.addView(TextView(this).apply {
                text = lbl
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(if (selected) "#15803D" else "#475569"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                background = cardBg(if (selected) "#DCFCE7" else "#F1F5F9", 8, if (selected) "#16A34A" else null)
                setPadding(dp(4), dp(7), dp(4), dp(7))
                setOnClickListener {
                    d.credits = cOpt
                    renderDraftCard()
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })
        }
        credChipRow.addView(TextView(this).apply {
            text = if (d.credits > 0.0 && d.credits !in listOf(2.0, 3.0, 9.0)) "+${ShareTextParser.formatCredits(d.credits)}" else "自定义"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#1E40AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            background = cardBg("#EFF6FF", 8)
            setPadding(dp(4), dp(7), dp(4), dp(7))
            setOnClickListener {
                promptCreditNumber("自定义该活动学时", d.credits) { num ->
                    d.credits = num
                    renderDraftCard()
                }
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        draftContainer.addView(credChipRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        // Date & Time Pickers for signup
        val dtRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val dateCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dateCol.addView(labelView("开抢日期"))
        dateCol.addView(TextView(this).apply {
            text = d.dateStr.ifEmpty { "点击选择日期" }
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            background = cardBg("#F8FAFC", 10, "#E2E8F0")
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener {
                val cal = Calendar.getInstance()
                val parts = d.dateStr.split("-")
                val y = parts.getOrNull(0)?.toIntOrNull() ?: cal.get(Calendar.YEAR)
                val m = (parts.getOrNull(1)?.toIntOrNull() ?: (cal.get(Calendar.MONTH) + 1)) - 1
                val day = parts.getOrNull(2)?.toIntOrNull() ?: cal.get(Calendar.DAY_OF_MONTH)
                DatePickerDialog(this@MainActivity, { _, py, pm, pd ->
                    d.dateStr = "$py-${ShareTextParser.pad2(pm + 1)}-${ShareTextParser.pad2(pd)}"
                    renderDraftCard()
                }, y, m, day).show()
            }
        })
        dtRow.addView(dateCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })

        val timeCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        timeCol.addView(labelView("开抢时间"))
        timeCol.addView(TextView(this).apply {
            text = d.timeStr.ifEmpty { "点击选择时间" }
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            background = cardBg("#F8FAFC", 10, "#E2E8F0")
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener {
                val cal = Calendar.getInstance()
                val parts = d.timeStr.split(":")
                val hh = parts.getOrNull(0)?.toIntOrNull() ?: cal.get(Calendar.HOUR_OF_DAY)
                val mm = parts.getOrNull(1)?.toIntOrNull() ?: cal.get(Calendar.MINUTE)
                TimePickerDialog(this@MainActivity, { _, ph, pmin ->
                    d.timeStr = "${ShareTextParser.pad2(ph)}:${ShareTextParser.pad2(pmin)}"
                    renderDraftCard()
                }, hh, mm, true).show()
            }
        })
        dtRow.addView(timeCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        draftContainer.addView(dtRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        // Advance minutes chips
        draftContainer.addView(labelView("响铃时间偏移（默认准点 0 分，即报名开始时间）"))
        val advRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (m in listOf(0, 1, 2, 3, 5)) {
            val selected = d.advanceMin == m
            advRow.addView(TextView(this).apply {
                text = if (m == 0) "准点" else "早${m}分"
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(if (selected) "#1D4ED8" else "#475569"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                background = cardBg(if (selected) "#DBEAFE" else "#F1F5F9", 8, if (selected) "#2563EB" else null)
                setPadding(dp(4), dp(8), dp(4), dp(8))
                setOnClickListener {
                    d.advanceMin = m
                    renderDraftCard()
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })
        }
        draftContainer.addView(advRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        val swRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        swRow.addView(TextView(this).apply {
            text = "本次同时写入系统日历（默认随全局关闭）"
            setTextColor(Color.parseColor("#334155"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        swRow.addView(Switch(this).apply {
            isChecked = d.syncCalendar
            setOnCheckedChangeListener { _, isChecked -> d.syncCalendar = isChecked }
        })
        draftContainer.addView(swRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        if (d.intro.isNotEmpty()) {
            val introBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBg("#F8FAFC", 10)
                setPadding(dp(10), dp(8), dp(10), dp(8))
            }
            introBox.addView(TextView(this).apply {
                text = "活动介绍：${d.intro}"
                setTextColor(Color.parseColor("#334155"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            })
            draftContainer.addView(introBox, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) })
        }

        addQqAndMediaStrip(
            container = draftContainer,
            title = d.title.ifBlank { "活动配图" },
            numericActivityId = d.activityId,
            intro = d.intro,
            imageUrls = d.imageUrls,
            canFetchMissing = false,
            onFetchMissing = {},
            onOpenImages = { showImagesListDialog(d.title.ifBlank { "活动配图" }, d.imageUrls) },
            bottomMarginDp = 10
        )

        val signupMs = ShareTextParser.parseLocalDateTime(d.dateStr, d.timeStr)
        val alreadyOpen = !d.isManual && signupMs > 0L && signupMs <= System.currentTimeMillis()
        if (alreadyOpen && d.shareUrl.isNotEmpty()) {
            draftContainer.addView(TextView(this).apply {
                text = "该活动已进入报名期！可直接报名，或直接加入「活动排序表」制定线下签到顺序。"
                setTextColor(Color.parseColor("#92400E"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                background = cardBg("#FEF3C7", 8)
                setPadding(dp(10), dp(8), dp(10), dp(8))
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) })

            val openBtnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            openBtnRow.addView(Button(this).apply {
                text = "加入活动排序表"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
                isAllCaps = false
                background = cardBg("#2563EB", 12)
                setOnClickListener { saveDraftToScheduleOnly(d) }
            }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(8) })
            openBtnRow.addView(Button(this).apply {
                text = "立即直达报名"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
                isAllCaps = false
                background = cardBg("#16A34A", 12)
                setOnClickListener {
                    val draftId = if (d.activityId.isNotEmpty()) "act_${d.activityId}" else ""
                    openDirectActivity(d.shareUrl, draftId, "")
                }
            }, LinearLayout.LayoutParams(0, dp(44), 1f))
            draftContainer.addView(openBtnRow)
        } else {
            val triggerMs = signupMs - d.advanceMin * 60_000L
            val triggerPreview = if (signupMs > 0L) ShareTextParser.formatDateTime(triggerMs) else "--:--"
            draftContainer.addView(Button(this).apply {
                text = "确认定闹钟（$triggerPreview 响铃）"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
                isAllCaps = false
                background = cardBg("#2563EB", 12)
                setOnClickListener { confirmScheduleAlarm() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))
        }
    }

    private fun labelView(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            setTextColor(Color.parseColor("#64748B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, 0, 0, dp(4))
        }
    }

    private fun saveDraftToScheduleOnly(d: ParsedActivity) {
        val title = d.title.trim()
        if (title.isEmpty()) {
            toast("请填写活动名称")
            return
        }
        val id = if (d.activityId.isNotEmpty()) "act_${d.activityId}" else "dm_${System.currentTimeMillis()}"
        val signupDisplay = if (d.dateStr.isNotEmpty() && d.timeStr.isNotEmpty()) "${d.dateStr} ${d.timeStr}" else ""
        val dup = AlarmStorage.findDuplicate(this, id, title, signupDisplay, 0L, d.shareUrl)
        if (dup != null) {
            toast("已有相同活动：《${dup.title}》")
            return
        }
        AlarmStorage.clearDismissedWebItem(this, id)
        AlarmHelper.saveScheduleOnly(
            context = this,
            id = id,
            title = title,
            signupTime = signupDisplay,
            quota = d.quota,
            shareUrl = d.shareUrl,
            warnText = d.warnText,
            activityTime = d.activityTimeStr,
            activityStartAt = d.activityStartMs,
            activityEndAt = d.activityEndMs,
            location = d.location.trim(),
            enrolled = true,
            credits = d.credits,
            intro = d.intro,
            imageUrls = d.imageUrls,
            imagesFetched = d.imageUrls.isNotEmpty()
        )
        var extraMsg = ""
        val now = System.currentTimeMillis()
        if (d.activityStartMs - AlarmConstants.PRE_ACTIVITY_OFFSET_MS > now) {
            val actEnd = ShareTextParser.effectiveEndAt(d.activityStartMs, d.activityEndMs)
            val conflictPre = AlarmStorage.listRecords(this).any { other ->
                other.id != id && other.id != "test_alarm_once" && other.checkinReminderEnabled &&
                    other.activityStartAt > 0L &&
                    ShareTextParser.effectiveEndAt(other.activityStartAt, other.activityEndAt) > d.activityStartMs &&
                    other.activityStartAt < actEnd
            }
            if (!conflictPre) {
                if (AlarmHelper.schedulePreActivityReminder(this, id).ok) {
                    extraMsg = "（已自动开启开场前20分提醒）"
                }
            } else {
                extraMsg = "（同时段已有前20分提醒，需要可手动点开）"
            }
        }
        toast("已加入活动排序表$extraMsg")
        draft = null
        setStatusTip("✅ 已加入「活动排序」：《$title》$extraMsg")
        renderDraftCard()
        refreshAll()
    }

    private fun confirmScheduleAlarm() {
        val d = draft ?: return
        scheduleDraftInternal(d, isAuto = false)
    }

    private fun scheduleDraftInternal(d: ParsedActivity, isAuto: Boolean): Boolean {
        val title = d.title.trim()
        if (title.isEmpty()) {
            toast("请填写活动名称")
            return false
        }
        val signupMs = ShareTextParser.parseLocalDateTime(d.dateStr, d.timeStr)
        if (signupMs <= 0L) {
            toast("请选择有效的开抢日期和时间")
            return false
        }
        val triggerMs = signupMs - d.advanceMin * 60_000L
        if (triggerMs <= System.currentTimeMillis()) {
            toast("响铃时间已过，请检查时间或调小提前分钟数")
            return false
        }

        val id = if (d.activityId.isNotEmpty()) "act_${d.activityId}" else "dm_${System.currentTimeMillis()}"
        val signupDisplay = "${d.dateStr} ${d.timeStr}"

        val dup = AlarmStorage.findDuplicate(
            context = this,
            id = id,
            title = title,
            signupTime = signupDisplay,
            triggerAt = triggerMs,
            shareUrl = d.shareUrl
        )
        if (dup != null) {
            val dupTime = dup.signupTime.ifEmpty { ShareTextParser.formatDateTime(dup.triggerAt) }
            val msg = "已有相同活动闹钟：《${dup.title}》（$dupTime），已跳过重复添加"
            setStatusTip(msg)
            toast(msg)
            if (isAuto) {
                draft = null
                renderDraftCard()
            }
            return false
        }

        AlarmStorage.clearDismissedWebAlarm(this, id)
        AlarmStorage.clearDismissedWebItem(this, id)
        val res = AlarmHelper.scheduleAlarm(
            context = this,
            id = id,
            triggerAt = triggerMs,
            title = title,
            signupTime = signupDisplay,
            quota = d.quota,
            shareUrl = d.shareUrl,
            warnText = d.warnText,
            activityTime = d.activityTimeStr,
            activityStartAt = d.activityStartMs,
            activityEndAt = d.activityEndMs,
            location = d.location.trim(),
            enrolled = false,
            credits = d.credits,
            intro = d.intro,
            imageUrls = d.imageUrls,
            imagesFetched = d.imageUrls.isNotEmpty()
        )

        if (!res.ok) {
            if (res.needExactAlarm) {
                if (isAuto) {
                    draft = d
                    renderDraftCard()
                }
                AlertDialog.Builder(this)
                    .setTitle("需要开启精确闹钟权限")
                    .setMessage("请在系统设置中允许本软件“设置闹钟和提醒”，否则无法跨天定时响铃。")
                    .setPositiveButton("去开启") { _, _ -> AlarmHelper.openExactAlarmSettings(this) }
                    .setNegativeButton("取消", null)
                    .show()
            } else {
                toast(res.error)
            }
            return false
        }

        var calNotice = ""
        if (d.syncCalendar) {
            val desc = "报名时间：$signupDisplay\n活动时间：${d.activityTimeStr.ifEmpty { "见详情" }}\n地点：${d.location.ifEmpty { "见详情" }}\n学时：${if (d.credits > 0.0) "+${ShareTextParser.formatCredits(d.credits)}学时" else "见详情"}\n直达链接：${d.shareUrl.ifEmpty { "请在到梦收藏夹查看" }}"
            if (!isAuto && checkSelfPermission("android.permission.WRITE_CALENDAR") != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf("android.permission.READ_CALENDAR", "android.permission.WRITE_CALENDAR"), 9528)
            }
            val calOk = AlarmHelper.addCalendarReminder(
                context = this,
                title = "【抢到梦】$title",
                desc = desc,
                triggerAt = triggerMs,
                allowIntentFallback = !isAuto
            )
            if (!calOk) {
                calNotice = "（系统日历未写入：无权限）"
            }
        }

        val timeText = ShareTextParser.formatDateTime(triggerMs)
        val creditHint = if (d.credits > 0.0) " · +${ShareTextParser.formatCredits(d.credits)}学时" else ""
        val okMsg = if (isAuto) {
            "✅ 已自动定闹钟：《$title》（$timeText 准点响铃$creditHint）$calNotice"
        } else {
            "已定好 $timeText 闹钟$creditHint$calNotice"
        }
        toast(okMsg)
        draft = null
        setStatusTip(okMsg)
        renderDraftCard()
        refreshAll()
        return true
    }

    private fun refreshAll() {
        AlarmStorage.pruneEndedRecords(this, System.currentTimeMillis())
        updateTabBarStyle()
        renderCreditsCard()
        renderWebSyncCard()
        renderCapabilities()
        renderAlarmList()
        renderScheduleTab()
    }

    private fun renderWebSyncCard() {
        val token = WebSyncStorage.getToken(this)
        val expired = WebSyncStorage.isExpired(this)
        val autoSync = WebSyncStorage.isAutoSyncEnabled(this)

        if (token.isEmpty()) {
            webSyncCard.background = cardBg("#FFFFFF", 14, "#DBEAFE")
            webSyncTitle.text = "🔗 绑定到梦网页账号（免抓包）"
            webSyncTitle.setTextColor(Color.parseColor("#0F172A"))
            webSyncSub.text = "绑定后自动把「我关注的(规划中)」转成抢号闹钟，把「我报名的」加入排序"
            webSyncActionPill.text = "扫码绑定"
            webSyncActionPill.background = cardBg("#2563EB", 99)
            webSyncActionPill.setTextColor(Color.WHITE)
            webSyncBtnRow.visibility = View.GONE
            return
        }

        val name = WebSyncStorage.getUserName(this).ifEmpty { "到梦账号" }
        if (expired) {
            webSyncCard.background = cardBg("#FEF2F2", 14, "#F87171")
            webSyncTitle.text = "🔴 网页授权已到期（本地活动与闹钟不受影响）"
            webSyncTitle.setTextColor(Color.parseColor("#991B1B"))
            webSyncSub.text = "原账号：$name · 已同步的收藏闹钟与行程均已保留；需同步新变动点「立即续期」"
            webSyncActionPill.text = "立即续期"
            webSyncActionPill.background = cardBg("#DC2626", 99)
            webSyncActionPill.setTextColor(Color.WHITE)
            webSyncBtnRow.visibility = View.GONE
            return
        }

        webSyncCard.background = cardBg("#FFFFFF", 14, "#BFDBFE")
        webSyncTitle.text = "🟢 已连接：$name"
        webSyncTitle.setTextColor(Color.parseColor("#0F172A"))
        val lastAt = WebSyncStorage.getLastSyncAt(this)
        val lastKeep = WebSyncStorage.getLastKeepAliveAt(this)
        val lastMsg = WebSyncStorage.getLastSyncMsg(this)
        val keepStr = if (lastKeep > lastAt) " · 保活 ${WebSyncStorage.formatTimeShort(lastKeep)}" else ""
        webSyncSub.text = if (lastAt > 0L) {
            "最近同步 ${WebSyncStorage.formatTimeShort(lastAt)}$keepStr · $lastMsg"
        } else {
            "点击下方立即同步「我报名的」与「我关注的(规划中)」"
        }
        webSyncActionPill.text = "重登/解绑"
        webSyncActionPill.background = cardBg("#F1F5F9", 99)
        webSyncActionPill.setTextColor(Color.parseColor("#475569"))

        webSyncBtnRow.visibility = View.VISIBLE
        btnWebSyncNow.text = if (isWebSyncing) "正在同步..." else "🔄 立即同步"
        btnWebSyncNow.isEnabled = !isWebSyncing
        btnWebAutoToggle.text = if (autoSync) "⏰ 后台巡检:开" else "⏸ 后台巡检:关"
        btnWebAutoToggle.background = cardBg(if (autoSync) "#EFF6FF" else "#F1F5F9", 8)
    }

    private fun triggerWebSync(silent: Boolean) {
        if (isWebSyncing) return
        if (WebSyncStorage.getToken(this).isEmpty()) {
            if (!silent) showWebLoginDialog()
            return
        }
        isWebSyncing = true
        renderWebSyncCard()
        WebSyncEngine.syncAsync(this, isBackground = false) { outcome ->
            handler.post {
                if (isFinishing || isDestroyed) return@post
                isWebSyncing = false
                refreshAll()
                if (outcome.authExpired) {
                    toast("登录状态已过期，请重新扫码续期")
                    if (!silent) showWebLoginDialog()
                } else if (!outcome.ok) {
                    if (!silent) toast(outcome.error)
                } else if (!silent || outcome.newAlarmsAdded > 0) {
                    toast(outcome.summary)
                }
            }
        }
    }

    private fun showWebLoginDialog() {
        var currentChallenge: QrLoginChallenge? = null
        var currentBitmap: Bitmap? = null
        var dialogClosed = false
        var pollActive = false
        val dialogHttp = WebPortalHttp()

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(18), dp(14), dp(18), dp(8))
        }

        val statusTv = TextView(this).apply {
            text = "正在获取官网登录二维码..."
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#1E40AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
        }
        box.addView(statusTv, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        val qrFrame = FrameLayout(this).apply {
            background = cardBg("#FFFFFF", 12, "#CBD5E1")
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val qrIv = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        qrFrame.addView(qrIv, FrameLayout.LayoutParams(dp(190), dp(190)))
        box.addView(qrFrame, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        val btnSaveOpen = Button(this).apply {
            text = "💾 保存二维码并打开到梦扫一扫"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = cardBg("#2563EB", 10)
            isEnabled = false
        }
        box.addView(btnSaveOpen, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(40)
        ).apply { bottomMargin = dp(8) })

        val btnRefreshQr = Button(this).apply {
            text = "🔄 刷新二维码"
            setTextColor(Color.parseColor("#334155"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            isAllCaps = false
            background = cardBg("#F1F5F9", 8)
        }
        box.addView(btnRefreshQr, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(36)
        ).apply { bottomMargin = dp(10) })

        box.addView(TextView(this).apply {
            text = "提示：单台手机只需点上方按钮 → 到梦右上角「扫一扫」→ 右下角「相册」选图确认，切回即自动绑定。"
            setTextColor(Color.parseColor("#64748B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        box.addView(labelView("备用方式：或直接粘贴网页 Cookie（dmkj_web_token）"))
        val tokenEt = EditText(this).apply {
            hint = "粘贴 dmkj_web_token 值"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            isSingleLine = true
        }
        val tokenRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tokenRow.addView(tokenEt, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })
        val btnBindToken = Button(this).apply {
            text = "验证绑定"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            isAllCaps = false
            background = cardBg("#0F766E", 8)
        }
        tokenRow.addView(btnBindToken, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)))
        box.addView(tokenRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        val notifyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        notifyRow.addView(TextView(this).apply {
            text = "后台登录到期时发系统通知提醒"
            setTextColor(Color.parseColor("#475569"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        notifyRow.addView(Switch(this).apply {
            isChecked = WebSyncStorage.isNotifyOnExpiredEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                WebSyncStorage.setNotifyOnExpiredEnabled(this@MainActivity, checked)
            }
        })
        box.addView(notifyRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        box.addView(Button(this).apply {
            text = "恢复曾手动删除的网页同步活动"
            setTextColor(Color.parseColor("#475569"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            isAllCaps = false
            background = cardBg("#F1F5F9", 8)
            setOnClickListener {
                AlarmStorage.clearAllDismissedWeb(this@MainActivity)
                toast("已恢复记录，点击「立即同步」即可重新拉回")
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)))

        val dlgScroll = ScrollView(this).apply { addView(box) }
        val builder = AlertDialog.Builder(this)
            .setTitle("绑定到梦网页账号")
            .setView(dlgScroll)
            .setNegativeButton("关闭", null)
        if (WebSyncStorage.getToken(this).isNotEmpty()) {
            builder.setNeutralButton("解绑账号") { _, _ ->
                WebSyncStorage.clearSession(this)
                toast("已解绑到梦网页账号")
                refreshAll()
            }
        }
        val dlg = builder.create()

        var pollRunnable: Runnable? = null
        fun loadChallenge() {
            pollActive = false
            pollRunnable?.let { handler.removeCallbacks(it) }
            statusTv.text = "正在获取官网登录二维码..."
            btnSaveOpen.isEnabled = false
            netExecutor.execute {
                val ch = try { dialogHttp.fetchQrChallenge() } catch (_: Exception) { null }
                val bmp = if (ch != null) QrBitmapHelper.generateQrBitmap(ch.qrContent, 640) else null
                handler.post {
                    if (dialogClosed || isFinishing || isDestroyed) return@post
                    if (ch == null || bmp == null) {
                        statusTv.text = "获取二维码失败，请检查网络或点刷新重试"
                        return@post
                    }
                    currentChallenge = ch
                    currentBitmap = bmp
                    qrIv.setImageBitmap(bmp)
                    btnSaveOpen.isEnabled = true
                    statusTv.text = "请用【到梦空间 App】扫一扫下方二维码"
                    pollActive = true
                    pollRunnable?.let { handler.postDelayed(it, 2_500L) }
                }
            }
        }

        pollRunnable = Runnable {
            if (dialogClosed || !pollActive) return@Runnable
            val secId = currentChallenge?.securityId.orEmpty()
            if (secId.isEmpty()) return@Runnable
            netExecutor.execute {
                val res = try { dialogHttp.pollQrLogin(secId) } catch (e: Exception) {
                    RollPolingResult.Error(e.message ?: "")
                }
                handler.post {
                    if (dialogClosed || !pollActive || isFinishing || isDestroyed) return@post
                    when (res) {
                        is RollPolingResult.Pending -> {
                            pollRunnable?.let { handler.postDelayed(it, 2_500L) }
                        }
                        is RollPolingResult.Expired -> {
                            statusTv.text = "二维码已过期，正在自动刷新..."
                            loadChallenge()
                        }
                        is RollPolingResult.Error -> {
                            pollRunnable?.let { handler.postDelayed(it, 3_500L) }
                        }
                        is RollPolingResult.Success -> {
                            pollActive = false
                            statusTv.text = "扫码成功！正在校验账号信息..."
                            netExecutor.execute {
                                val user = try { dialogHttp.verifyToken(res.token) } catch (_: Exception) { null }
                                handler.post {
                                    if (dialogClosed || isFinishing || isDestroyed) return@post
                                    if (user != null) {
                                        WebSyncStorage.saveSession(this@MainActivity, res.token, user, dialogHttp.exportCookies())
                                        dlg.dismiss()
                                        toast("✅ 绑定成功！欢迎 ${user.name.ifEmpty { "同学" }}，正在首次同步...")
                                        refreshAll()
                                        triggerWebSync(silent = false)
                                    } else {
                                        statusTv.text = "校验失败，请刷新二维码重试"
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        btnRefreshQr.setOnClickListener { loadChallenge() }

        btnSaveOpen.setOnClickListener {
            val bmp = currentBitmap ?: return@setOnClickListener
            val saved = QrBitmapHelper.saveQrToGallery(this, bmp)
            if (saved != null) {
                toast("二维码已保存到相册，请在到梦扫一扫右下角选「相册」")
                if (!AlarmHelper.openDaomengApp(this)) {
                    toast("未检测到到梦空间 App，请手动打开")
                }
            } else {
                toast("保存相册失败，请尝试截图或直接用另一台扫码")
            }
        }

        btnBindToken.setOnClickListener {
            val rawTok = tokenEt.text.toString().trim()
                .removePrefix("dmkj_web_token=")
                .substringBefore(';')
                .trim()
            if (rawTok.isEmpty()) {
                toast("请先粘贴 dmkj_web_token")
                return@setOnClickListener
            }
            btnBindToken.isEnabled = false
            statusTv.text = "正在验证 Token..."
            netExecutor.execute {
                val cookieHttp = WebPortalHttp()
                val user = try { cookieHttp.verifyToken(rawTok) } catch (_: Exception) { null }
                handler.post {
                    btnBindToken.isEnabled = true
                    if (dialogClosed || isFinishing || isDestroyed) return@post
                    if (user != null) {
                        WebSyncStorage.saveSession(this@MainActivity, rawTok, user, cookieHttp.exportCookies())
                        dlg.dismiss()
                        toast("✅ Cookie 验证成功（${user.name}），正在同步...")
                        refreshAll()
                        triggerWebSync(silent = false)
                    } else {
                        statusTv.text = "Token 无效或已过期，请刷新或使用扫码"
                        toast("Token 无效或已过期")
                    }
                }
            }
        }

        dlg.setOnDismissListener {
            dialogClosed = true
            pollActive = false
            pollRunnable?.let { handler.removeCallbacks(it) }
        }
        dlg.show()
        loadChallenge()
    }

    private fun formatHours(v: Double): String {
        val rounded = kotlin.math.round(v * 100.0) / 100.0
        val asInt = rounded.toInt()
        return if (kotlin.math.abs(rounded - asInt) < 0.001) {
            asInt.toString()
        } else {
            rounded.toString().trimEnd('0').trimEnd('.')
        }
    }

    private fun renderCreditsCard() {
        val s = AlarmStorage.getCreditSummary(this)
        val pct = if (s.target > 0.0) ((s.totalEarned / s.target) * 100.0).coerceIn(0.0, 999.0).toInt() else 0
        val barPct = if (s.target > 0.0) ((s.totalEarned / s.target) * 100.0).toFloat().coerceIn(0f, 100f) else 0f

        creditProgressText.text = "🎓 素拓学时：${formatHours(s.totalEarned)} / ${formatHours(s.target)} 学时（${pct}%）"
        val remain = (s.target - s.totalEarned).coerceAtLeast(0.0)
        creditSubText.text = if (remain <= 0.0) {
            "🎉 已达成目标学时！完成活动 ${s.completedCount} 项（+${formatHours(s.activityCredits)}）· 手动累计 ${formatHours(s.baseCredits)}"
        } else {
            "完成活动 ${s.completedCount} 项（+${formatHours(s.activityCredits)}）+ 手动（${formatHours(s.baseCredits)}）· 还差 ${formatHours(remain)} 学时"
        }

        (creditProgressBar.layoutParams as? LinearLayout.LayoutParams)?.weight = barPct
        (creditProgressSpacer.layoutParams as? LinearLayout.LayoutParams)?.weight = (100f - barPct).coerceAtLeast(0f)
        creditProgressBar.background = cardBg(if (remain <= 0.0) "#16A34A" else "#2563EB", 99)
        creditProgressBg.requestLayout()
    }

    private fun promptCreditNumber(title: String, initial: Double, onPicked: (Double) -> Unit) {
        val et = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            if (initial > 0.0) setText(formatHours(initial))
            hint = "请输入学时数（如 2、3、9）"
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
            addView(et)
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("确定") { _, _ ->
                val v = et.text.toString().trim().toDoubleOrNull()
                if (v == null || v < 0.0 || v > 500.0) {
                    toast("请输入有效的学时数字")
                } else {
                    onPicked(v)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showCustomAddCreditsDialog() {
        promptCreditNumber("手动累加学时", 0.0) { v ->
            if (v > 0.0) {
                AlarmStorage.addBaseCredits(this, v)
                toast("已累加 +${formatHours(v)} 学时")
                renderCreditsCard()
            }
        }
    }

    private fun showCreditsGoalDialog() {
        val s = AlarmStorage.getCreditSummary(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val targetEt = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(formatHours(s.target))
            hint = "目标总学时（如 60、80、100）"
        }
        val baseEt = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(formatHours(s.baseCredits))
            hint = "手动/历史基础学时（不含下方列表已完成活动）"
        }

        val presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (p in listOf(40.0, 60.0, 80.0, 100.0, 120.0)) {
            presetRow.addView(TextView(this).apply {
                text = formatHours(p)
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#1E40AF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                background = cardBg("#EFF6FF", 8)
                setPadding(dp(6), dp(6), dp(6), dp(6))
                setOnClickListener { targetEt.setText(formatHours(p)) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(4) })
        }

        box.addView(labelView("目标总学时（可快速点选常用值）"))
        box.addView(presetRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) })
        box.addView(targetEt)
        box.addView(labelView("已修/手动累计基础学时（当前活动已完成另有 +${formatHours(s.activityCredits)} 学时）"))
        box.addView(baseEt)

        AlertDialog.Builder(this)
            .setTitle("素拓学时目标与已修设置")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                val newTarget = targetEt.text.toString().trim().toDoubleOrNull()
                val newBase = baseEt.text.toString().trim().toDoubleOrNull()
                if (newTarget == null || newTarget <= 0.0) {
                    toast("请输入大于 0 的目标总学时")
                    return@setPositiveButton
                }
                if (newBase == null || newBase < 0.0) {
                    toast("基础学时不能为负数")
                    return@setPositiveButton
                }
                AlarmStorage.setTargetCredits(this, newTarget)
                AlarmStorage.setBaseCredits(this, newBase)
                toast("学时目标已更新")
                renderCreditsCard()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun renderCapabilities() {
        permRow.removeAllViews()
        val c = AlarmHelper.getCapabilities(this)
        if (!c.exactAlarm || !c.notifications) {
            showSetup = true
            setupPanel.visibility = View.VISIBLE
            toggleSetupBtn.text = "收起"
        }

        fun makePill(label: String, ok: Boolean, onClick: () -> Unit): TextView {
            return TextView(this).apply {
                text = label
                setTextColor(Color.parseColor(if (ok) "#166534" else "#991B1B"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                background = cardBg(if (ok) "#DCFCE7" else "#FEE2E2", 99)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                setOnClickListener { onClick() }
            }
        }

        val r1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        r1.addView(
            makePill(if (c.exactAlarm) "✓ 精确闹钟已开" else "✕ 点此开精确闹钟", c.exactAlarm) {
                AlarmHelper.openExactAlarmSettings(this)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(8)
                bottomMargin = dp(6)
            }
        )
        r1.addView(
            makePill(if (c.notifications) "✓ 通知权限已开" else "✕ 点此开通知权限", c.notifications) {
                if (Build.VERSION.SDK_INT >= 33) {
                    val prefs = getSharedPreferences("dmalarm_prefs", Context.MODE_PRIVATE)
                    val asked = prefs.getBoolean("notif_asked", false)
                    if (!asked || shouldShowRequestPermissionRationale("android.permission.POST_NOTIFICATIONS")) {
                        prefs.edit().putBoolean("notif_asked", true).apply()
                        AlarmHelper.requestNotificationPermission(this)
                    } else {
                        AlarmHelper.openNotificationSettings(this)
                    }
                } else {
                    AlarmHelper.openNotificationSettings(this)
                }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        )
        permRow.addView(r1)

        val r2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        r2.addView(
            makePill(if (c.ignoringBattery) "✓ 省电无限制" else "✕ 点此设省电无限制", c.ignoringBattery) {
                AlarmHelper.openBatterySettings(this)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(8)
            }
        )
        r2.addView(
            makePill(if (c.overlay) "✓ 悬浮窗已开" else "✕ 点此开悬浮窗", c.overlay) {
                AlarmHelper.openOverlaySettings(this)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        permRow.addView(r2)
    }

    private fun renderAlarmList() {
        alarmsContainer.removeAllViews()
        val list = AlarmStorage.listRecords(this).filter { it.hasAlarm }
        alarmsCountTitle.text = "已定抢号闹钟（${list.size}）"

        if (list.isEmpty()) {
            alarmsContainer.addView(TextView(this).apply {
                text = "还没有待抢闹钟\n在到梦空间点「分享活动 → 复制链接」，切回来就会自动定好闹钟"
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#94A3B8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(dp(10), dp(22), dp(10), dp(22))
            })
            return
        }

        val now = System.currentTimeMillis()
        for (item in list) {
            val itemBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBg("#FAFCFF", 12, "#E2E8F0")
                setPadding(dp(12), dp(12), dp(12), dp(12))
            }

            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            topRow.addView(TextView(this).apply {
                text = item.title
                setTextColor(Color.parseColor("#0F172A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })

            if (item.credits > 0.0) {
                topRow.addView(TextView(this).apply {
                    text = "🎓+${ShareTextParser.formatCredits(item.credits)}学时"
                    setTextColor(Color.parseColor("#15803D"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    typeface = Typeface.DEFAULT_BOLD
                    background = cardBg("#DCFCE7", 99)
                    setPadding(dp(7), dp(3), dp(7), dp(3))
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(5) })
            }

            val (badgeText, badgeBg, badgeFg) = when {
                item.fired -> Triple("已响铃", "#DCFCE7", "#15803D")
                item.triggerAt <= now -> Triple("已过期", "#F1F5F9", "#64748B")
                else -> Triple("等待中", "#DBEAFE", "#1D4ED8")
            }
            topRow.addView(TextView(this).apply {
                text = badgeText
                setTextColor(Color.parseColor(badgeFg))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.DEFAULT_BOLD
                background = cardBg(badgeBg, 99)
                setPadding(dp(9), dp(3), dp(9), dp(3))
            })
            itemBox.addView(topRow, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) })

            itemBox.addView(TextView(this).apply {
                text = "响铃：${ShareTextParser.formatDateTime(item.triggerAt)}（${ShareTextParser.formatCountdown(item.triggerAt, item.fired, now)}）"
                setTextColor(Color.parseColor("#475569"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            })
            if (item.activityStartAt > 0L) {
                itemBox.addView(TextView(this).apply {
                    val locPart = if (item.location.isNotEmpty()) " · ${item.location}" else ""
                    text = "举办：${ShareTextParser.formatSlotHeader(item.activityStartAt, item.activityEndAt, now)}$locPart"
                    setTextColor(Color.parseColor("#2563EB"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(0, dp(2), 0, 0)
                })
            }
            itemBox.addView(TextView(this).apply {
                text = "开抢：${item.signupTime.ifEmpty { "自定义" }} · 名额：${item.quota.ifEmpty { "未标注" }}"
                setTextColor(Color.parseColor("#475569"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, dp(2), 0, dp(4))
            })
            if (item.warnText.isNotEmpty()) {
                itemBox.addView(TextView(this).apply {
                    text = item.warnText
                    setTextColor(Color.parseColor("#DC2626"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(0, 0, 0, dp(4))
                })
            }

            addQqAndMediaStripForRecord(itemBox, item, bottomMarginDp = 4)

            val actRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actRow.addView(Button(this).apply {
                val canDirectOpen = item.shareUrl.isNotEmpty() || AlarmHelper.extractNumericActivityId(item.id, item.shareUrl, item.webUrl).isNotEmpty()
                text = if (canDirectOpen) "直达该活动" else "打开到梦"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                isAllCaps = false
                background = cardBg("#2563EB", 10)
                setOnClickListener { openDirectActivity(item.shareUrl, item.id, item.webUrl) }
            }, LinearLayout.LayoutParams(0, dp(36), 1f).apply { rightMargin = dp(8) })
            actRow.addView(Button(this).apply {
                text = "取消删除"
                setTextColor(Color.parseColor("#475569"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                isAllCaps = false
                background = cardBg("#F1F5F9", 10)
                setOnClickListener {
                    if (item.id == "test_alarm_once" || (!item.enrolled && !item.completed && item.activityStartAt <= 0L)) {
                        AlarmHelper.cancelAlarm(this@MainActivity, item.id)
                        toast("已取消并删除")
                        refreshAll()
                    } else {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("清理闹钟记录")
                            .setMessage("要仅停掉开抢闹钟（活动继续保留在「📅 活动排序」中），还是彻底删除该活动？")
                            .setPositiveButton("仅停闹钟(保留行程)") { _, _ ->
                                AlarmHelper.cancelSignupAlarmOnly(this@MainActivity, item.id)
                                toast("已停用闹钟，活动保留在「活动排序」")
                                refreshAll()
                            }
                            .setNeutralButton("彻底删除活动") { _, _ ->
                                val kept = AlarmHelper.cancelAlarm(this@MainActivity, item.id)
                                if (kept > 0.0) toast("已删除活动（已完成获得的 +${formatHours(kept)} 学时已保留）")
                                else toast("已彻底删除")
                                refreshAll()
                            }
                            .setNegativeButton("取消", null)
                            .show()
                    }
                }
            }, LinearLayout.LayoutParams(0, dp(36), 1f))
            itemBox.addView(actRow, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })

            alarmsContainer.addView(itemBox, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) })
        }
    }

    private fun getFilteredScheduleRecords(now: Long): List<AlarmRecord> {
        val all = AlarmStorage.listRecords(this).filter { it.id != "test_alarm_once" }
        fun isActiveOrFuture(it: AlarmRecord): Boolean {
            if (ShareTextParser.resolveActivityStatus(it, now) == "6") return false
            if (it.activityStartAt <= 0L) return true
            return ShareTextParser.effectiveEndAt(it.activityStartAt, it.activityEndAt) > now - 30 * 60_000L
        }
        return if (scheduleFilter == 1) {
            all.filter { it.enrolled && isActiveOrFuture(it) }
        } else {
            all.filter { isActiveOrFuture(it) }
        }
    }

    private fun renderScheduleTab() {
        val now = System.currentTimeMillis()
        val all = AlarmStorage.listRecords(this).filter { it.id != "test_alarm_once" }

        // Update quick banner on Alarm tab
        val nextAct = all
            .filter { it.activityStartAt > now }
            .minByOrNull { it.activityStartAt }
        if (nextAct != null) {
            val loc = if (nextAct.location.isNotEmpty()) " · ${nextAct.location}" else ""
            nextScheduleBanner.text = "📅 最近活动：${ShareTextParser.formatSlotHeader(nextAct.activityStartAt, nextAct.activityEndAt, now)}$loc 《${nextAct.title}》 → 查看排序表"
            nextScheduleBanner.visibility = View.VISIBLE
        } else {
            nextScheduleBanner.visibility = View.GONE
        }

        if (aiCategoryMode) {
            schedHeaderTitle.text = "AI 活动任务分类（已报名活动规划）"
            schedHeaderSubText.text = "仅扫描「活动规划」中的报名中/等待中/进行中活动；自动按可提前写与需到场分开，结果本地缓存省 Token"
            scheduleFilterRow.visibility = View.GONE
            schedToolsRow.visibility = View.GONE
            btnBackfillDetails.visibility = View.GONE
            aiToolbarRow.visibility = View.VISIBLE
            btnAiModeToggle.text = "📅 返回按时间排序日程表"
            btnAiModeToggle.setTextColor(Color.WHITE)
            btnAiModeToggle.background = cardBg("#2563EB", 10)
            btnAiRunClassify.text = if (isAiClassifying) "正在 AI 扫描归类..." else "🔄 扫描新增/重新归类"
            btnAiRunClassify.isEnabled = !isAiClassifying
            renderAiCategoryContent(now)
            return
        }

        schedHeaderTitle.text = "按活动开始时间排序（线下签到规划表）"
        schedHeaderSubText.text = "最早举办的活动排在最前；完全同时段的自动归在同一组方便取舍；部分重叠会自动预警"
        scheduleFilterRow.visibility = View.VISIBLE
        schedToolsRow.visibility = View.VISIBLE
        aiToolbarRow.visibility = View.GONE
        btnAiModeToggle.text = "🤖 AI任务分类（区分可提前完成 / 需本人到场）"
        btnAiModeToggle.setTextColor(Color.parseColor("#4338CA"))
        btnAiModeToggle.background = cardBg("#EEF2FF", 10, "#C7D2FE")

        // Filter chips (已结束活动已自动清理，不再展示)
        if (scheduleFilter > 1) scheduleFilter = 0
        scheduleFilterRow.removeAllViews()
        val filters = listOf(0 to "全部待参加", 1 to "仅看已报名")
        for ((idx, label) in filters) {
            val selected = scheduleFilter == idx
            scheduleFilterRow.addView(TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(if (selected) "#1D4ED8" else "#475569"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                background = cardBg(if (selected) "#DBEAFE" else "#F1F5F9", 99, if (selected) "#2563EB" else null)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setOnClickListener {
                    scheduleFilter = idx
                    renderScheduleTab()
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = if (idx == 0) dp(6) else 0 })
        }

        // Backfill button visibility
        val needBackfill = all.count { it.activityStartAt <= 0L && it.shareUrl.isNotEmpty() }
        if (needBackfill > 0) {
            btnBackfillDetails.visibility = View.VISIBLE
            btnBackfillDetails.text = if (isBackfilling) "正在补全中..." else "🔄 补全旧活动时间/地点 ($needBackfill)"
            btnBackfillDetails.isEnabled = !isBackfilling
        } else {
            btnBackfillDetails.visibility = View.GONE
        }

        scheduleListContainer.removeAllViews()
        val filtered = getFilteredScheduleRecords(now)
        if (filtered.isEmpty()) {
            scheduleListContainer.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBg("#FFFFFF", 14)
                setPadding(dp(18), dp(28), dp(18), dp(28))
                addView(TextView(this@MainActivity).apply {
                    text = if (scheduleFilter == 1) "暂无标记为「已报名」的活动\n可在活动卡片上点击「待报名」切换为「已报名」" else "暂无活动日程\n复制活动分享链接即可自动识别举办时间与地点并在此排序"
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor("#94A3B8"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                })
            })
            return
        }

        val dayGroups = ShareTextParser.buildScheduleDayGroups(filtered, now)
        for (dayGroup in dayGroups) {
            val isDayEnded = dayGroup.entries.isNotEmpty() && dayGroup.entries.all {
                val s = it.record.activityStartAt
                s > 0L && ShareTextParser.effectiveEndAt(s, it.record.activityEndAt) < now
            }

            val dayCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBg("#FFFFFF", 14, "#E2E8F0")
                setPadding(dp(12), dp(12), dp(12), dp(12))
            }

            // Unified Day Header (all same-day activities share one clean card)
            val dayHead = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            dayHead.addView(TextView(this).apply {
                text = "📅 ${dayGroup.headerText}"
                setTextColor(Color.parseColor(if (isDayEnded) "#94A3B8" else "#1E3A8A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })

            dayHead.addView(TextView(this).apply {
                text = "共 ${dayGroup.entries.size} 项"
                setTextColor(Color.parseColor("#1D4ED8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.DEFAULT_BOLD
                background = cardBg("#EFF6FF", 99)
                setPadding(dp(9), dp(3), dp(9), dp(3))
            })
            dayCard.addView(dayHead, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(9) })

            for ((index, entry) in dayGroup.entries.withIndex()) {
                val item = entry.record
                val isSameSlotMulti = entry.sameSlotIds.size > 1 && item.activityStartAt > 0L
                val isEnded = item.activityStartAt > 0L && ShareTextParser.effectiveEndAt(item.activityStartAt, item.activityEndAt) < now

                val itemBox = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = cardBg(if (item.completed) "#F0FDF4" else "#F8FAFC", 10, if (item.completed) "#86EFAC" else "#E2E8F0")
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                }

                val liveStatus = ShareTextParser.resolveActivityStatus(item, now)
                val statusText = ShareTextParser.statusLabel(liveStatus)

                // Entry time + status badges row
                val timeRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                timeRow.addView(TextView(this).apply {
                    val slotOrderTag = if (isSameSlotMulti) " · 可选#${entry.sameSlotIndex + 1}" else ""
                    text = if (entry.timeRangeText.isNotEmpty()) {
                        "🕒 ${entry.timeRangeText}$slotOrderTag"
                    } else {
                        "🕒 时间待补充"
                    }
                    setTextColor(Color.parseColor(if (isEnded || liveStatus == "6") "#94A3B8" else "#1D4ED8"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.DEFAULT_BOLD
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })

                if (statusText.isNotEmpty()) {
                    val (stBg, stFg) = when (liveStatus) {
                        "5" -> "#DCFCE7" to "#15803D"
                        "4" -> "#DBEAFE" to "#1D4ED8"
                        "3" -> "#E0F2FE" to "#0369A1"
                        "2" -> "#EEF2FF" to "#4338CA"
                        else -> "#F1F5F9" to "#94A3B8"
                    }
                    timeRow.addView(TextView(this).apply {
                        text = if (liveStatus == "5") "● $statusText" else statusText
                        setTextColor(Color.parseColor(stFg))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                        typeface = Typeface.DEFAULT_BOLD
                        background = cardBg(stBg, 99)
                        setPadding(dp(7), dp(3), dp(7), dp(3))
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(5) })
                }

                if (item.credits > 0.0) {
                    timeRow.addView(TextView(this).apply {
                        text = "🎓+${ShareTextParser.formatCredits(item.credits)}"
                        setTextColor(Color.parseColor("#15803D"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        typeface = Typeface.DEFAULT_BOLD
                        background = cardBg("#DCFCE7", 99)
                        setPadding(dp(7), dp(3), dp(7), dp(3))
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(5) })
                }

                if (item.checkedIn && !item.completed) {
                    timeRow.addView(TextView(this).apply {
                        text = "已签到"
                        setTextColor(Color.parseColor("#0369A1"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                        typeface = Typeface.DEFAULT_BOLD
                        background = cardBg("#E0F2FE", 99)
                        setPadding(dp(6), dp(3), dp(6), dp(3))
                    })
                }
                itemBox.addView(timeRow, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(4) })

                val titleRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                titleRow.addView(TextView(this).apply {
                    text = item.title
                    setTextColor(Color.parseColor(if (isEnded || liveStatus == "6") "#64748B" else "#0F172A"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = Typeface.DEFAULT_BOLD
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })

                titleRow.addView(TextView(this).apply {
                    text = if (item.enrolled) "✅ 已报名" else "待报名"
                    setTextColor(Color.parseColor(if (item.enrolled) "#15803D" else "#475569"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    typeface = Typeface.DEFAULT_BOLD
                    background = cardBg(if (item.enrolled) "#DCFCE7" else "#E2E8F0", 99)
                    setPadding(dp(9), dp(3), dp(9), dp(3))
                    setOnClickListener {
                        val nowEnrolled = AlarmStorage.toggleEnrolled(this@MainActivity, item.id)
                        val curNow = System.currentTimeMillis()
                        if (nowEnrolled) {
                            val preTrigger = item.activityStartAt - AlarmConstants.PRE_ACTIVITY_OFFSET_MS
                            if (item.activityStartAt > 0L && preTrigger > curNow && !item.checkinReminderIgnored && !item.checkinReminderEnabled) {
                                val actEnd = ShareTextParser.effectiveEndAt(item.activityStartAt, item.activityEndAt)
                                val hasConflictPre = AlarmStorage.listRecords(this@MainActivity).any { other ->
                                    other.id != item.id && other.id != "test_alarm_once" && other.checkinReminderEnabled &&
                                        other.activityStartAt > 0L &&
                                        ShareTextParser.effectiveEndAt(other.activityStartAt, other.activityEndAt) > item.activityStartAt &&
                                        other.activityStartAt < actEnd
                                }
                                if (!hasConflictPre) {
                                    val preRes = AlarmHelper.schedulePreActivityReminder(this@MainActivity, item.id)
                                    if (preRes.ok) {
                                        toast("已标记报名，并开启活动前20分钟提醒")
                                    }
                                } else {
                                    toast("已标记报名（同时段已有前20分提醒，如需此项请手动点开启）")
                                }
                            }
                        } else if (item.checkinReminderEnabled) {
                            AlarmHelper.cancelPreActivityReminder(this@MainActivity, item.id, markIgnored = false)
                        }
                        renderScheduleTab()
                    }
                })
                itemBox.addView(titleRow, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(4) })

                val locText = item.location.ifEmpty { "未填写地点（点编辑可补充）" }
                itemBox.addView(TextView(this).apply {
                    text = "📍 地点：$locText"
                    setTextColor(Color.parseColor(if (item.location.isNotEmpty()) "#0F766E" else "#94A3B8"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = if (item.location.isNotEmpty()) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                })

                if (item.note.isNotEmpty()) {
                    itemBox.addView(TextView(this).apply {
                        text = "📝 备注：${item.note}"
                        setTextColor(Color.parseColor("#475569"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        setPadding(0, dp(2), 0, 0)
                    })
                }

                if (entry.overlapWarning.isNotEmpty()) {
                    itemBox.addView(TextView(this).apply {
                        text = entry.overlapWarning
                        setTextColor(Color.parseColor("#C2410C"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        setPadding(0, dp(3), 0, 0)
                    })
                }

                itemBox.addView(TextView(this).apply {
                    text = "开抢：${item.signupTime.ifEmpty { "未设置" }} · 名额：${item.quota.ifEmpty { "未标注" }}"
                    setTextColor(Color.parseColor("#64748B"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(0, dp(3), 0, dp(5))
                })

                addQqAndMediaStripForRecord(itemBox, item, bottomMarginDp = 6)

                // Action pills row: 20-min pre-activity reminder toggle + Complete (+credits) button
                val pillsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                if (item.activityStartAt > now) {
                    val preTrigger = item.activityStartAt - AlarmConstants.PRE_ACTIVITY_OFFSET_MS
                    if (item.checkinFired) {
                        pillsRow.addView(TextView(this).apply {
                            text = "✓ 前20分已提醒"
                            setTextColor(Color.parseColor("#64748B"))
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                            background = cardBg("#E2E8F0", 8)
                            setPadding(dp(8), dp(5), dp(8), dp(5))
                        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(6) })
                    } else if (item.checkinReminderEnabled) {
                        pillsRow.addView(TextView(this).apply {
                            text = "🔔 前20分提醒中 · 忽略"
                            setTextColor(Color.parseColor("#1D4ED8"))
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                            typeface = Typeface.DEFAULT_BOLD
                            background = cardBg("#DBEAFE", 8)
                            setPadding(dp(8), dp(5), dp(8), dp(5))
                            setOnClickListener {
                                AlarmHelper.cancelPreActivityReminder(this@MainActivity, item.id, markIgnored = true)
                                toast("已忽略该活动前20分钟提醒")
                                renderScheduleTab()
                            }
                        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(6) })
                    } else if (preTrigger > now) {
                        pillsRow.addView(TextView(this).apply {
                            text = if (item.checkinReminderIgnored) "🔕 已忽略前20分 · 开启" else "⏰ 开场前20分提醒"
                            setTextColor(Color.parseColor(if (item.checkinReminderIgnored) "#64748B" else "#475569"))
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                            typeface = Typeface.DEFAULT_BOLD
                            background = cardBg("#E2E8F0", 8)
                            setPadding(dp(8), dp(5), dp(8), dp(5))
                            setOnClickListener {
                                val r = AlarmHelper.schedulePreActivityReminder(this@MainActivity, item.id)
                                if (r.ok) {
                                    toast("已设置开场前 20 分钟提醒")
                                    renderScheduleTab()
                                } else if (r.needExactAlarm) {
                                    AlertDialog.Builder(this@MainActivity)
                                        .setTitle("需要开启精确闹钟权限")
                                        .setMessage("请在系统设置中允许设置“闹钟与提醒”才能在活动前 20 分钟准时响铃。")
                                        .setPositiveButton("去开启") { _, _ -> AlarmHelper.openExactAlarmSettings(this@MainActivity) }
                                        .setNegativeButton("取消", null)
                                        .show()
                                } else {
                                    toast(r.error)
                                }
                            }
                        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(6) })
                    }
                }

                pillsRow.addView(TextView(this).apply {
                    text = if (item.completed) {
                        "🏆 已完成 +${formatHours(item.credits)}学时"
                    } else if (item.credits > 0.0) {
                        "🏆 完成(+${formatHours(item.credits)}学时)"
                    } else {
                        "🏆 完成(+学时)"
                    }
                    setTextColor(Color.parseColor(if (item.completed) "#15803D" else "#0F766E"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    typeface = Typeface.DEFAULT_BOLD
                    background = cardBg(if (item.completed) "#DCFCE7" else "#CCFBF1", 8)
                    setPadding(dp(9), dp(5), dp(9), dp(5))
                    setOnClickListener {
                        if (item.completed) {
                            AlarmStorage.toggleCompleted(this@MainActivity, item.id)
                            toast("已撤销完成标记")
                            refreshAll()
                        } else if (item.credits > 0.0) {
                            AlarmStorage.toggleCompleted(this@MainActivity, item.id)
                            if (item.checkinReminderEnabled) {
                                AlarmHelper.cancelPreActivityReminder(this@MainActivity, item.id, markIgnored = false)
                            }
                            toast("🎉 已完成！累计 +${formatHours(item.credits)} 学时")
                            refreshAll()
                        } else {
                            showCompleteCreditPickerDialog(item)
                        }
                    }
                })

                itemBox.addView(pillsRow, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(7) })

                val btnLine = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                btnLine.addView(Button(this).apply {
                    val canDirectOpen = item.shareUrl.isNotEmpty() || AlarmHelper.extractNumericActivityId(item.id, item.shareUrl, item.webUrl).isNotEmpty()
                    text = if (canDirectOpen) "直达活动" else "打开到梦"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.DEFAULT_BOLD
                    isAllCaps = false
                    background = cardBg("#2563EB", 8)
                    setOnClickListener { openDirectActivity(item.shareUrl, item.id, item.webUrl) }
                }, LinearLayout.LayoutParams(0, dp(34), 1.1f).apply { rightMargin = dp(6) })

                btnLine.addView(Button(this).apply {
                    text = "编辑"
                    setTextColor(Color.parseColor("#334155"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    isAllCaps = false
                    background = cardBg("#E2E8F0", 8)
                    setOnClickListener { showEditScheduleDialog(item) }
                }, LinearLayout.LayoutParams(0, dp(34), 0.7f).apply { rightMargin = dp(6) })

                if (isSameSlotMulti && entry.sameSlotIndex > 0) {
                    btnLine.addView(Button(this).apply {
                        text = "↑优先"
                        setTextColor(Color.parseColor("#1D4ED8"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        isAllCaps = false
                        background = cardBg("#DBEAFE", 8)
                        setOnClickListener {
                            AlarmStorage.promoteInSlot(this@MainActivity, item.id, entry.sameSlotIds)
                            renderScheduleTab()
                        }
                    }, LinearLayout.LayoutParams(0, dp(34), 0.75f).apply { rightMargin = dp(6) })
                }

                btnLine.addView(Button(this).apply {
                    text = "取消删除"
                    setTextColor(Color.parseColor("#B91C1C"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    isAllCaps = false
                    background = cardBg("#FEE2E2", 8)
                    setOnClickListener {
                        val kept = AlarmHelper.cancelAlarm(this@MainActivity, item.id)
                        if (kept > 0.0) {
                            toast("已删除活动（已完成获得的 +${formatHours(kept)} 学时已保留在总学时）")
                        } else {
                            toast("已取消并删除该活动")
                        }
                        refreshAll()
                    }
                }, LinearLayout.LayoutParams(0, dp(34), 0.9f))

                itemBox.addView(btnLine)
                dayCard.addView(itemBox, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = if (index < dayGroup.entries.lastIndex) dp(8) else 0 })
            }

            scheduleListContainer.addView(dayCard, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) })
        }
    }

    private fun showCompleteCreditPickerDialog(item: AlarmRecord) {
        val options = arrayOf("+3 学时（常规）", "+9 学时（大型）", "+2 学时（较少）", "自定义学时...")
        AlertDialog.Builder(this)
            .setTitle("完成《${item.title}》获得多少学时？")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> markCompletedWithCredits(item, 3.0)
                    1 -> markCompletedWithCredits(item, 9.0)
                    2 -> markCompletedWithCredits(item, 2.0)
                    3 -> promptCreditNumber("输入该活动获得的学时", 3.0) { v ->
                        markCompletedWithCredits(item, v)
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun markCompletedWithCredits(item: AlarmRecord, credits: Double) {
        AlarmStorage.toggleCompleted(this, item.id, creditsOverride = credits)
        if (item.checkinReminderEnabled) {
            AlarmHelper.cancelPreActivityReminder(this, item.id, markIgnored = false)
        }
        toast("🎉 已完成！已累计 +${formatHours(credits)} 学时")
        refreshAll()
    }

    private fun showEditScheduleDialog(item: AlarmRecord) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(6))
        }

        val titleEt = EditText(this).apply {
            setText(item.title)
            hint = "活动名称"
        }
        val locEt = EditText(this).apply {
            setText(item.location)
            hint = "地点（如：东区食堂一楼）"
        }
        val creditEt = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            if (item.credits > 0.0) setText(formatHours(item.credits))
            hint = "参与者学时（如 2、3、9）"
        }
        val noteEt = EditText(this).apply {
            setText(item.note)
            hint = "备注（如：带学生证 / 线上打卡）"
        }

        val quickCredRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (cVal in listOf(2.0, 3.0, 9.0)) {
            quickCredRow.addView(TextView(this).apply {
                text = "+${formatHours(cVal)}学时"
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#15803D"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                background = cardBg("#DCFCE7", 8)
                setPadding(dp(8), dp(5), dp(8), dp(5))
                setOnClickListener { creditEt.setText(formatHours(cVal)) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })
        }

        var startMs = item.activityStartAt
        var endMs = item.activityEndAt
        val startBtn = Button(this).apply {
            isAllCaps = false
            text = if (startMs > 0L) "开始：${ShareTextParser.formatDateTime(startMs)}" else "点击选择活动开始时间"
        }
        val endBtn = Button(this).apply {
            isAllCaps = false
            text = if (endMs > 0L) "结束：${ShareTextParser.formatDateTime(endMs)}" else "点击选择活动结束时间"
        }

        fun pickDateTime(initial: Long, onPicked: (Long) -> Unit) {
            val cal = Calendar.getInstance().apply {
                if (initial > 0L) timeInMillis = initial
            }
            DatePickerDialog(this, { _, y, m, d ->
                TimePickerDialog(this, { _, hh, mm ->
                    val chosen = Calendar.getInstance().apply {
                        set(y, m, d, hh, mm, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
                    onPicked(chosen)
                }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show()
            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
        }

        startBtn.setOnClickListener {
            pickDateTime(startMs) { ms ->
                startMs = ms
                startBtn.text = "开始：${ShareTextParser.formatDateTime(ms)}"
                if (endMs <= startMs) {
                    endMs = startMs + 90 * 60_000L
                    endBtn.text = "结束：${ShareTextParser.formatDateTime(endMs)}"
                }
            }
        }
        endBtn.setOnClickListener {
            pickDateTime(if (endMs > 0L) endMs else startMs) { ms ->
                endMs = ms
                endBtn.text = "结束：${ShareTextParser.formatDateTime(ms)}"
            }
        }

        box.addView(labelView("活动名称"))
        box.addView(titleEt)
        box.addView(labelView("活动地点"))
        box.addView(locEt)
        box.addView(labelView("参与学时（点选或手填）"))
        box.addView(quickCredRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })
        box.addView(creditEt)
        box.addView(labelView("活动备注"))
        box.addView(noteEt)
        box.addView(startBtn)
        box.addView(endBtn)

        val dlgScroll = ScrollView(this).apply { addView(box) }
        val builder = AlertDialog.Builder(this)
            .setTitle("编辑活动信息")
            .setView(dlgScroll)
            .setPositiveButton("保存") { _, _ ->
                val actStr = if (startMs > 0L) {
                    ShareTextParser.formatSlotHeader(startMs, endMs)
                } else item.activityTime
                val parsedCred = creditEt.text.toString().trim().toDoubleOrNull() ?: 0.0
                AlarmStorage.updateDetails(
                    context = this,
                    id = item.id,
                    title = titleEt.text.toString(),
                    activityTime = actStr,
                    activityStartAt = startMs,
                    activityEndAt = endMs,
                    location = locEt.text.toString(),
                    credits = parsedCred.coerceAtLeast(0.0),
                    note = noteEt.text.toString()
                )
                if (item.checkinReminderEnabled && !item.checkinReminderIgnored && startMs > 0L && startMs != item.activityStartAt) {
                    AlarmHelper.schedulePreActivityReminder(this, item.id)
                }
                toast("已保存更新")
                refreshAll()
            }
            .setNegativeButton("取消", null)

        if (item.shareUrl.isNotEmpty()) {
            builder.setNeutralButton("🔄 刷新原网页") { _, _ ->
                refreshSingleActivity(item)
            }
        } else if (item.webUrl.isNotEmpty()) {
            builder.setNeutralButton("🌐 官网详情") { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.webUrl)))
                } catch (_: Exception) {
                }
            }
        }
        builder.show()
    }

    private fun openDirectActivity(shareUrl: String, id: String = "", webUrl: String = "") {
        if (AlarmHelper.extractNumericActivityId(id, shareUrl, webUrl).isNotEmpty()) {
            AlarmHelper.openShareUrl(this, shareUrl, id, webUrl)
            return
        }
        val token = WebSyncParser.extractShareToken(shareUrl)
        if (token.isEmpty()) {
            AlarmHelper.openShareUrl(this, shareUrl, id, webUrl)
            return
        }
        toast("正在直达到梦活动详情...")
        netExecutor.execute {
            val resolved = try {
                WebPortalHttp().fetchApph5ShareContent(shareUrl)
            } catch (_: Exception) {
                null
            }
            handler.post {
                if (isFinishing || isDestroyed) return@post
                val actId = resolved?.activityId.orEmpty()
                if (actId.isNotEmpty()) {
                    val resolvedWebUrl = "https://www.5idream.net/activity/activitydetail.html?activityid=$actId"
                    if (id.isNotEmpty()) {
                        AlarmStorage.updateDetails(
                            context = this,
                            id = id,
                            webUrl = resolvedWebUrl,
                            imageUrls = resolved?.imageUrls?.takeIf { it.isNotEmpty() },
                            imagesFetched = true
                        )
                    }
                    AlarmHelper.openShareUrl(this, shareUrl, "act_$actId", resolvedWebUrl)
                } else {
                    AlarmHelper.openShareUrl(this, shareUrl, id, webUrl)
                }
            }
        }
    }

    private fun refreshSingleActivity(item: AlarmRecord) {
        if (isParsing || isBackfilling || item.shareUrl.isEmpty()) return
        isParsing = true
        toast("正在刷新活动详情...")
        extractor.extractParsed(
            shareUrl = item.shareUrl,
            onParsed = { parsed ->
                isParsing = false
                val signupDisp = if (parsed.dateStr.isNotEmpty() && parsed.timeStr.isNotEmpty()) "${parsed.dateStr} ${parsed.timeStr}" else null
                val resolvedWebUrl = if (parsed.activityId.isNotEmpty()) {
                    "https://www.5idream.net/activity/activitydetail.html?activityid=${parsed.activityId}"
                } else null
                AlarmStorage.updateDetails(
                    context = this,
                    id = item.id,
                    activityTime = parsed.activityTimeStr.ifEmpty { item.activityTime },
                    activityStartAt = if (parsed.activityStartMs > 0L) parsed.activityStartMs else item.activityStartAt,
                    activityEndAt = if (parsed.activityEndMs > 0L) parsed.activityEndMs else item.activityEndAt,
                    location = parsed.location.ifEmpty { item.location },
                    credits = if (parsed.credits > 0.0 && item.credits <= 0.0) parsed.credits else null,
                    quota = parsed.quota.ifEmpty { null },
                    signupTime = signupDisp,
                    webUrl = resolvedWebUrl,
                    intro = parsed.intro.ifEmpty { null },
                    imageUrls = parsed.imageUrls.takeIf { it.isNotEmpty() },
                    imagesFetched = true
                )
                if (item.checkinReminderEnabled && parsed.activityStartMs > 0L && parsed.activityStartMs != item.activityStartAt) {
                    AlarmHelper.schedulePreActivityReminder(this, item.id)
                }
                toast("已刷新活动最新时间/名额/学时")
                refreshAll()
            },
            onError = { err ->
                isParsing = false
                toast(err)
            }
        )
    }

    private fun backfillMissingDetails() {
        if (isBackfilling || isParsing) return
        val targets = AlarmStorage.listRecords(this).filter {
            it.id != "test_alarm_once" &&
                it.shareUrl.isNotEmpty() &&
                (it.activityStartAt <= 0L || AlarmHelper.extractNumericActivityId(it.id, it.shareUrl, it.webUrl).isEmpty())
        }
        if (targets.isEmpty()) {
            toast("没有需要补全的活动")
            return
        }
        isBackfilling = true
        renderScheduleTab()

        var idx = 0
        var updatedCount = 0
        fun next() {
            if (idx >= targets.size) {
                isBackfilling = false
                toast("补全完成，共更新 $updatedCount 条活动信息")
                refreshAll()
                return
            }
            val item = targets[idx++]
            extractor.extractParsed(
                shareUrl = item.shareUrl,
                onParsed = { parsed ->
                    val resolvedWebUrl = if (parsed.activityId.isNotEmpty()) {
                        "https://www.5idream.net/activity/activitydetail.html?activityid=${parsed.activityId}"
                    } else null
                    if (parsed.activityStartMs > 0L || parsed.location.isNotEmpty() || parsed.credits > 0.0 || resolvedWebUrl != null || parsed.intro.isNotEmpty() || parsed.imageUrls.isNotEmpty()) {
                        AlarmStorage.updateDetails(
                            context = this,
                            id = item.id,
                            activityTime = parsed.activityTimeStr.ifEmpty { null },
                            activityStartAt = if (parsed.activityStartMs > 0L) parsed.activityStartMs else null,
                            activityEndAt = if (parsed.activityEndMs > 0L) parsed.activityEndMs else null,
                            location = parsed.location.ifEmpty { null },
                            credits = if (item.credits <= 0.0 && parsed.credits > 0.0) parsed.credits else null,
                            webUrl = resolvedWebUrl,
                            intro = parsed.intro.ifEmpty { null },
                            imageUrls = parsed.imageUrls.takeIf { it.isNotEmpty() },
                            imagesFetched = true
                        )
                        updatedCount++
                    }
                    next()
                },
                onError = { next() }
            )
        }
        next()
    }

    private fun copyScheduleSummary() {
        val now = System.currentTimeMillis()
        val filtered = getFilteredScheduleRecords(now)
        if (filtered.isEmpty()) {
            toast("当前列表为空")
            return
        }
        val dayGroups = ShareTextParser.buildScheduleDayGroups(filtered, now)
        val sb = StringBuilder()
        sb.append("【到梦空间活动行程排序表】\n")
        var num = 1
        for (dg in dayGroups) {
            sb.append("\n📅 ${dg.headerText}（共${dg.entries.size}项）\n")
            for (entry in dg.entries) {
                val item = entry.record
                val stLabel = ShareTextParser.statusLabel(ShareTextParser.resolveActivityStatus(item, now))
                val stPart = if (stLabel.isNotEmpty() && !item.completed) "·$stLabel" else ""
                val mark = when {
                    item.completed -> "[已完成]"
                    item.enrolled -> "[已报名$stPart]"
                    else -> "[待报名$stPart]"
                }
                val cred = if (item.credits > 0.0) " (+${formatHours(item.credits)}学时)" else ""
                val loc = if (item.location.isNotEmpty()) " | 📍${item.location}" else ""
                val timePart = if (entry.timeRangeText.isNotEmpty()) "${entry.timeRangeText} " else ""
                sb.append("${num++}. $mark $timePart${item.title}$cred$loc\n")
            }
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("到梦行程表", sb.toString().trim()))
        toast("已复制 ${filtered.size} 条活动行程到剪贴板")
    }

    private fun triggerTestAlarm() {
        val triggerMs = System.currentTimeMillis() + 5_000L
        val res = AlarmHelper.scheduleAlarm(
            context = this,
            id = "test_alarm_once",
            triggerAt = triggerMs,
            title = "测试活动：思辨青春，向阳生长",
            signupTime = ShareTextParser.formatDateTime(triggerMs + 180_000L),
            quota = "0/50",
            shareUrl = ShareTextParser.extractShareUrl(urlInput.text.toString()),
            warnText = "测试锁屏全屏响铃与一键直达跳转",
            activityTime = ShareTextParser.formatDateTime(triggerMs + 3_600_000L),
            activityStartAt = triggerMs + 3_600_000L,
            activityEndAt = triggerMs + 7_200_000L,
            location = "东区食堂一楼"
        )
        if (!res.ok) {
            if (res.needExactAlarm) AlarmHelper.openExactAlarmSettings(this)
            else toast(res.error)
            return
        }
        refreshAll()
        toast("5 秒后响铃！请立刻按电源键锁屏测试")
    }

    private fun getEligibleAiPlanRecords(now: Long): List<AlarmRecord> {
        return AlarmStorage.listRecords(this).filter { rec ->
            if (rec.id == "test_alarm_once") return@filter false
            if (!rec.enrolled || rec.completed) return@filter false
            val st = ShareTextParser.resolveActivityStatus(rec, now)
            if (st == "6") return@filter false
            if (rec.activityStartAt > 0L && ShareTextParser.effectiveEndAt(rec.activityStartAt, rec.activityEndAt) <= now - 30 * 60_000L) {
                return@filter false
            }
            true
        }.sortedWith(
            compareBy<AlarmRecord>(
                { if (it.activityStartAt > 0L) 0 else 1 },
                { it.activityStartAt },
                { it.title }
            )
        )
    }

    private fun toggleAiCategoryMode() {
        aiCategoryMode = !aiCategoryMode
        renderScheduleTab()
        if (!aiCategoryMode) return

        val cfg = AiConfigStorage.load(this)
        if (cfg.apiKey.isBlank()) {
            toast("请先配置通义千问 API Key")
            showAiConfigDialog(autoScanAfterSave = true)
            return
        }
        val now = System.currentTimeMillis()
        val eligible = getEligibleAiPlanRecords(now)
        val needScan = eligible.any {
            it.intro.isBlank() ||
                !it.aiIntroHash.startsWith("v2_") ||
                it.intro.contains("<br", ignoreCase = true) ||
                it.aiCategory.isEmpty() ||
                it.aiIntroHash != AiLogic.computeContentSignature(it.title, it.intro)
        }
        if (needScan && !isAiClassifying) {
            runAiClassifyEligibleRecords(forceAll = false)
        }
    }

    private fun renderAiCategoryContent(now: Long) {
        scheduleListContainer.removeAllViews()
        val cfg = AiConfigStorage.load(this)
        val eligible = getEligibleAiPlanRecords(now)

        if (isAiClassifying || aiStatusHint.isNotEmpty() || cfg.apiKey.isBlank()) {
            val statusCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBg(if (cfg.apiKey.isBlank()) "#FFF7ED" else "#EEF2FF", 12, if (cfg.apiKey.isBlank()) "#FDBA74" else "#C7D2FE")
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            statusCard.addView(TextView(this).apply {
                text = when {
                    cfg.apiKey.isBlank() -> "尚未配置通义千问 API Key（点右上角「⚙️ 千问设置」填入即可一键分类与完成文稿）"
                    isAiClassifying -> aiStatusHint.ifEmpty { "🤖 千问正在读取简介并自动归类..." }
                    else -> aiStatusHint
                }
                setTextColor(Color.parseColor(if (cfg.apiKey.isBlank()) "#9A3412" else "#3730A3"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            })
            scheduleListContainer.addView(statusCard, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) })
        }

        if (eligible.isEmpty()) {
            scheduleListContainer.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBg("#FFFFFF", 14, "#E2E8F0")
                setPadding(dp(18), dp(28), dp(18), dp(28))
                addView(TextView(this@MainActivity).apply {
                    text = "当前「活动规划」内暂无待完成的已报名活动\n（已排除尚未报名成功的抢号收藏及已结束活动）"
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor("#94A3B8"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                })
            })
            return
        }

        val preItems = eligible.filter { it.aiCategory == "PRE" }
        val onsiteItems = eligible.filter { it.aiCategory == "ONSITE" }
        val unclassified = eligible.filter { it.aiCategory != "PRE" && it.aiCategory != "ONSITE" }

        renderAiBucketCard(
            title = "✍️ 可提前完成（共 ${preItems.size} 项）",
            subtitle = "写感悟、摘抄语录、诗词、手抄报或纯线上即可提前做完后提交",
            accentColor = "#0F766E",
            badgeBg = "#CCFBF1",
            emptyText = if (isAiClassifying) "正在由千问 AI 判断归类中..." else "暂无判定为可提前完成的活动",
            items = preItems,
            now = now,
            primaryBtnText = "✨ AI完成"
        )

        renderAiBucketCard(
            title = "🏃 需要本人到场（共 ${onsiteItems.size} 项）",
            subtitle = "观影、听讲座、游园打卡、比赛等需要亲自去现场参与的活动",
            accentColor = "#1D4ED8",
            badgeBg = "#DBEAFE",
            emptyText = if (isAiClassifying) "正在由千问 AI 判断归类中..." else "暂无判定为需要本人到场的活动",
            items = onsiteItems,
            now = now,
            primaryBtnText = "✨ AI分析/完成"
        )

        if (unclassified.isNotEmpty()) {
            renderAiBucketCard(
                title = "❓ 暂未AI归类（共 ${unclassified.size} 项）",
                subtitle = "点击上方「🔄 扫描新增/重新归类」，将调用千问一次性补充归类",
                accentColor = "#475569",
                badgeBg = "#F1F5F9",
                emptyText = "",
                items = unclassified,
                now = now,
                primaryBtnText = "✨ AI完成"
            )
        }
    }

    private fun renderAiBucketCard(
        title: String,
        subtitle: String,
        accentColor: String,
        badgeBg: String,
        emptyText: String,
        items: List<AlarmRecord>,
        now: Long,
        primaryBtnText: String
    ) {
        val bucketCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg("#FFFFFF", 14, "#E2E8F0")
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        val headRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headRow.addView(TextView(this).apply {
            text = title
            setTextColor(Color.parseColor(accentColor))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        headRow.addView(TextView(this).apply {
            text = "${items.size} 项"
            setTextColor(Color.parseColor(accentColor))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            background = cardBg(badgeBg, 99)
            setPadding(dp(9), dp(3), dp(9), dp(3))
        })
        bucketCard.addView(headRow)

        bucketCard.addView(TextView(this).apply {
            text = subtitle
            setTextColor(Color.parseColor("#64748B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, dp(3), 0, dp(9))
        })

        if (items.isEmpty()) {
            bucketCard.addView(TextView(this).apply {
                text = emptyText
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#94A3B8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                background = cardBg("#F8FAFC", 10)
                setPadding(dp(10), dp(16), dp(10), dp(16))
            })
        } else {
            for ((idx, item) in items.withIndex()) {
                val itemBox = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = cardBg("#F8FAFC", 10, "#E2E8F0")
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                }

                val topRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                topRow.addView(TextView(this).apply {
                    text = item.title
                    setTextColor(Color.parseColor("#0F172A"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = Typeface.DEFAULT_BOLD
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })

                if (item.aiTaskTag.isNotEmpty()) {
                    topRow.addView(TextView(this).apply {
                        text = item.aiTaskTag
                        setTextColor(Color.parseColor(accentColor))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                        typeface = Typeface.DEFAULT_BOLD
                        background = cardBg(badgeBg, 99)
                        setPadding(dp(7), dp(3), dp(7), dp(3))
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(4) })
                }

                val st = ShareTextParser.resolveActivityStatus(item, now)
                val stLabel = ShareTextParser.statusLabel(st)
                if (stLabel.isNotEmpty()) {
                    topRow.addView(TextView(this).apply {
                        text = stLabel
                        setTextColor(Color.parseColor("#475569"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                        typeface = Typeface.DEFAULT_BOLD
                        background = cardBg("#E2E8F0", 99)
                        setPadding(dp(6), dp(3), dp(6), dp(3))
                    })
                }
                itemBox.addView(topRow, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(4) })

                val metaParts = ArrayList<String>()
                if (item.activityStartAt > 0L) {
                    metaParts.add(ShareTextParser.formatSlotHeader(item.activityStartAt, item.activityEndAt, now))
                }
                if (item.location.isNotEmpty()) metaParts.add("📍${item.location}")
                if (item.credits > 0.0) metaParts.add("+${ShareTextParser.formatCredits(item.credits)}学时")
                if (metaParts.isNotEmpty()) {
                    itemBox.addView(TextView(this).apply {
                        text = metaParts.joinToString(" · ")
                        setTextColor(Color.parseColor("#64748B"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                        setPadding(0, 0, 0, dp(5))
                    })
                }

                val introText = item.intro.trim().ifEmpty { "（暂未抓取到文字介绍，点「🔄 扫描」或「直达活动」查看）" }
                itemBox.addView(TextView(this).apply {
                    text = introText
                    setTextColor(Color.parseColor(if (item.intro.isNotBlank()) "#334155" else "#94A3B8"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setLineSpacing(dp(2).toFloat(), 1.0f)
                    background = cardBg("#FFFFFF", 8, "#E2E8F0")
                    setPadding(dp(9), dp(8), dp(9), dp(8))
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) })

                addQqAndMediaStripForRecord(itemBox, item, bottomMarginDp = 8)

                val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                btnRow.addView(Button(this).apply {
                    text = if (item.aiDraftText.isNotEmpty()) "📄 查看/AI完成" else primaryBtnText
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.DEFAULT_BOLD
                    isAllCaps = false
                    background = cardBg("#4F46E5", 8)
                    setOnClickListener { showAiCompleteDialog(item, forceRegenerate = false) }
                }, LinearLayout.LayoutParams(0, dp(34), 1.15f).apply { rightMargin = dp(6) })

                btnRow.addView(Button(this).apply {
                    val canDirectOpen = item.shareUrl.isNotEmpty() || AlarmHelper.extractNumericActivityId(item.id, item.shareUrl, item.webUrl).isNotEmpty()
                    text = if (canDirectOpen) "直达活动" else "打开到梦"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.DEFAULT_BOLD
                    isAllCaps = false
                    background = cardBg("#2563EB", 8)
                    setOnClickListener { openDirectActivity(item.shareUrl, item.id, item.webUrl) }
                }, LinearLayout.LayoutParams(0, dp(34), 0.9f).apply { rightMargin = dp(6) })

                btnRow.addView(Button(this).apply {
                    text = if (item.credits > 0.0) "✓ 完成" else "🏆 完成"
                    setTextColor(Color.parseColor("#0F766E"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.DEFAULT_BOLD
                    isAllCaps = false
                    background = cardBg("#CCFBF1", 8)
                    setOnClickListener {
                        if (item.credits > 0.0) {
                            AlarmStorage.toggleCompleted(this@MainActivity, item.id)
                            if (item.checkinReminderEnabled) {
                                AlarmHelper.cancelPreActivityReminder(this@MainActivity, item.id, markIgnored = false)
                            }
                            toast("🎉 已完成！累计 +${formatHours(item.credits)} 学时")
                            refreshAll()
                        } else {
                            showCompleteCreditPickerDialog(item)
                        }
                    }
                }, LinearLayout.LayoutParams(0, dp(34), 0.7f))

                itemBox.addView(btnRow)
                bucketCard.addView(itemBox, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = if (idx < items.lastIndex) dp(8) else 0 })
            }
        }

        scheduleListContainer.addView(bucketCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })
    }

    private fun runAiClassifyEligibleRecords(forceAll: Boolean = false) {
        if (isAiClassifying) return
        val cfg = AiConfigStorage.load(this)
        if (cfg.apiKey.isBlank()) {
            toast("请先填入通义千问 API Key")
            showAiConfigDialog(autoScanAfterSave = true)
            return
        }

        val nowSnapshot = System.currentTimeMillis()
        val initialEligible = getEligibleAiPlanRecords(nowSnapshot)
        if (initialEligible.isEmpty()) {
            aiStatusHint = "当前「活动规划」内暂无待处理的已报名活动"
            renderScheduleTab()
            return
        }

        isAiClassifying = true
        aiStatusHint = "正在检查并补全活动正文介绍..."
        renderScheduleTab()

        aiExecutor.execute {
            try {
                val token = WebSyncStorage.getToken(this)
                val schoolId = WebSyncStorage.getSchoolId(this)
                val webHttp = WebPortalHttp(
                    token,
                    schoolId,
                    WebSyncStorage.getCookiesMap(this)
                )

                val needIntro = initialEligible.filter {
                    it.intro.isBlank() ||
                        !it.aiIntroHash.startsWith("v2_") ||
                        it.intro.contains("<br", ignoreCase = true) ||
                        !it.intro.contains("【参与须知】") ||
                        !it.imagesFetched
                }
                for ((i, rec) in needIntro.withIndex()) {
                    handler.post {
                        if (!isFinishing && !isDestroyed) {
                            aiStatusHint = "正在读取活动正文介绍 (${i + 1}/${needIntro.size})..."
                            if (aiCategoryMode && activeTab == 1) renderScheduleTab()
                        }
                    }
                    val numId = AlarmHelper.extractNumericActivityId(rec.id, rec.shareUrl, rec.webUrl)
                    var fetchedIntro = ""
                    var fetchedCredits: Double? = null
                    var fetchedQuota: String? = null
                    var fetchedImgs: List<String>? = null
                    var didFetchDetail = false
                    if (numId.isNotEmpty() && token.isNotEmpty()) {
                        val extras = try { webHttp.fetchActivityDetail(numId) } catch (_: Exception) { null }
                        if (extras != null) {
                            didFetchDetail = true
                            fetchedIntro = extras.intro
                            if (extras.credits > 0.0 && rec.credits <= 0.0) fetchedCredits = extras.credits
                            if (extras.quota.isNotEmpty()) fetchedQuota = extras.quota
                            if (extras.imageUrls.isNotEmpty()) fetchedImgs = extras.imageUrls
                        }
                    }
                    if ((fetchedIntro.isBlank() || fetchedImgs.isNullOrEmpty()) && WebSyncParser.extractShareToken(rec.shareUrl).isNotEmpty()) {
                        val parsed = try { WebPortalHttp().fetchApph5ShareContent(rec.shareUrl) } catch (_: Exception) { null }
                        if (parsed != null) {
                            didFetchDetail = true
                            if (fetchedIntro.isBlank()) fetchedIntro = parsed.intro
                            if (parsed.credits > 0.0 && rec.credits <= 0.0) fetchedCredits = parsed.credits
                            if (fetchedImgs.isNullOrEmpty() && parsed.imageUrls.isNotEmpty()) fetchedImgs = parsed.imageUrls
                        }
                    }
                    if (fetchedIntro.isNotBlank() || fetchedCredits != null || fetchedQuota != null || didFetchDetail) {
                        AlarmStorage.updateDetails(
                            context = this,
                            id = rec.id,
                            credits = fetchedCredits,
                            quota = fetchedQuota,
                            intro = fetchedIntro.ifBlank { null },
                            imageUrls = fetchedImgs,
                            imagesFetched = if (didFetchDetail) true else null
                        )
                    }
                }

                val freshEligible = getEligibleAiPlanRecords(System.currentTimeMillis())
                val toClassify = freshEligible.filter { rec ->
                    forceAll ||
                        rec.aiCategory.isEmpty() ||
                        (rec.aiCategory != "PRE" && rec.aiCategory != "ONSITE") ||
                        rec.aiIntroHash != AiLogic.computeContentSignature(rec.title, rec.intro)
                }

                if (toClassify.isEmpty()) {
                    handler.post {
                        isAiClassifying = false
                        val preCnt = freshEligible.count { it.aiCategory == "PRE" }
                        val onsiteCnt = freshEligible.count { it.aiCategory == "ONSITE" }
                        aiStatusHint = "已全部归类（命中本地缓存，0 Token）：可提前完成 $preCnt 项 · 需本人到场 $onsiteCnt 项"
                        renderScheduleTab()
                    }
                    return@execute
                }

                handler.post {
                    if (!isFinishing && !isDestroyed) {
                        aiStatusHint = "正在用「${cfg.model}」批量分析归类 ${toClassify.size} 个活动..."
                        if (aiCategoryMode && activeTab == 1) renderScheduleTab()
                    }
                }

                val res = AiClient.classifyInBatches(cfg, toClassify) { done, total ->
                    handler.post {
                        if (!isFinishing && !isDestroyed) {
                            aiStatusHint = "千问已分析 $done / $total 个活动..."
                            if (aiCategoryMode && activeTab == 1) renderScheduleTab()
                        }
                    }
                }

                if (res.classifications.isNotEmpty()) {
                    for (rec in toClassify) {
                        val hit = res.classifications[rec.id] ?: continue
                        val sig = AiLogic.computeContentSignature(rec.title, rec.intro)
                        AlarmStorage.updateAiClassification(this, rec.id, hit.first, hit.second, sig)
                    }
                }

                val afterEligible = getEligibleAiPlanRecords(System.currentTimeMillis())
                val preCnt = afterEligible.count { it.aiCategory == "PRE" }
                val onsiteCnt = afterEligible.count { it.aiCategory == "ONSITE" }

                handler.post {
                    isAiClassifying = false
                    aiStatusHint = if (res.ok) {
                        "归类完成（新增分析 ${toClassify.size} 项）：可提前完成 $preCnt 项 · 需本人到场 $onsiteCnt 项"
                    } else {
                        "部分失败：${res.error}"
                    }
                    if (!res.ok) toast(res.error)
                    renderScheduleTab()
                }
            } catch (e: Exception) {
                handler.post {
                    isAiClassifying = false
                    aiStatusHint = "AI 分析异常：${e.message ?: "请检查网络"}"
                    toast(aiStatusHint)
                    renderScheduleTab()
                }
            }
        }
    }

    private fun showAiCompleteDialog(item: AlarmRecord, forceRegenerate: Boolean = false, extraHint: String = "") {
        val cfg = AiConfigStorage.load(this)
        if (cfg.apiKey.isBlank()) {
            toast("请先填写通义千问 API Key")
            showAiConfigDialog(autoScanAfterSave = false)
            return
        }

        val latestItem = AlarmStorage.listRecords(this).firstOrNull { it.id == item.id } ?: item
        val cached = latestItem.aiDraftText

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(8))
        }
        val stateTv = TextView(this).apply {
            setTextColor(Color.parseColor("#4F46E5"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
        }
        box.addView(stateTv, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        val resultTv = TextView(this).apply {
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setLineSpacing(dp(3).toFloat(), 1.0f)
            setTextIsSelectable(true)
            background = cardBg("#F8FAFC", 10, "#E2E8F0")
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val scroll = ScrollView(this).apply {
            addView(resultTv)
        }
        box.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(320)
        ).apply { bottomMargin = dp(10) })

        val tweakEt = EditText(this).apply {
            hint = "可选微调要求（如：凑够800字 / 改成两首七言诗 / 口吻再随和点）"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setText(extraHint)
            background = cardBg("#FFFFFF", 8, "#CBD5E1")
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        box.addView(tweakEt, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnCopyBody = Button(this).apply {
            text = "📝 仅复制文稿"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = cardBg("#16A34A", 8)
        }
        val btnCopyAll = Button(this).apply {
            text = "📋 复制全部"
            setTextColor(Color.parseColor("#1E40AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = cardBg("#E0E7FF", 8)
        }
        val btnRegen = Button(this).apply {
            text = "🔄 换一版/重写"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            background = cardBg("#4F46E5", 8)
        }
        actionRow.addView(btnCopyBody, LinearLayout.LayoutParams(0, dp(36), 1.1f).apply { rightMargin = dp(6) })
        actionRow.addView(btnCopyAll, LinearLayout.LayoutParams(0, dp(36), 0.9f).apply { rightMargin = dp(6) })
        actionRow.addView(btnRegen, LinearLayout.LayoutParams(0, dp(36), 1f))
        box.addView(actionRow)

        var dialogClosed = false
        val dlg = AlertDialog.Builder(this)
            .setTitle("✨ AI 辅助完成 · ${latestItem.title}")
            .setView(box)
            .setNegativeButton("关闭", null)
            .create()
        dlg.setOnDismissListener { dialogClosed = true }

        var currentText = ""
        fun generate(hintText: String) {
            stateTv.text = "🤖 正在结合活动要求用「${cfg.model}」生成文稿，请稍候..."
            stateTv.setTextColor(Color.parseColor("#4F46E5"))
            resultTv.text = "生成中..."
            btnRegen.isEnabled = false
            btnCopyBody.isEnabled = false
            btnCopyAll.isEnabled = false

            aiExecutor.execute {
                var targetRec = AlarmStorage.listRecords(this).firstOrNull { it.id == latestItem.id } ?: latestItem
                if (targetRec.intro.isBlank()) {
                    val numId = AlarmHelper.extractNumericActivityId(targetRec.id, targetRec.shareUrl, targetRec.webUrl)
                    val token = WebSyncStorage.getToken(this)
                    var fetched = ""
                    if (numId.isNotEmpty() && token.isNotEmpty()) {
                        fetched = try {
                            WebPortalHttp(token, WebSyncStorage.getSchoolId(this)).fetchActivityDetail(numId)?.intro.orEmpty()
                        } catch (_: Exception) { "" }
                    }
                    if (fetched.isBlank() && WebSyncParser.extractShareToken(targetRec.shareUrl).isNotEmpty()) {
                        fetched = try {
                            WebPortalHttp().fetchApph5ShareContent(targetRec.shareUrl)?.intro.orEmpty()
                        } catch (_: Exception) { "" }
                    }
                    if (fetched.isNotBlank()) {
                        AlarmStorage.updateDetails(this, targetRec.id, intro = fetched)
                        targetRec = targetRec.copy(intro = fetched)
                    }
                }

                val res = AiClient.completeActivity(cfg, targetRec, hintText)
                if (res.ok) {
                    AlarmStorage.updateAiDraft(this, targetRec.id, res.content)
                }
                handler.post {
                    if (dialogClosed || isFinishing || isDestroyed) return@post
                    btnRegen.isEnabled = true
                    if (res.ok) {
                        currentText = res.content
                        stateTv.text = "✅ 已生成（长按文本也可自由选字，已本地缓存）"
                        stateTv.setTextColor(Color.parseColor("#15803D"))
                        resultTv.text = currentText
                        btnCopyBody.isEnabled = true
                        btnCopyAll.isEnabled = true
                        renderScheduleTab()
                    } else {
                        stateTv.text = "❌ 生成失败：${res.error}"
                        stateTv.setTextColor(Color.parseColor("#DC2626"))
                        resultTv.text = res.error
                    }
                }
            }
        }

        btnCopyAll.setOnClickListener {
            if (currentText.isBlank()) return@setOnClickListener
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("AI文稿", currentText))
            toast("已复制全部内容")
        }
        btnCopyBody.setOnClickListener {
            if (currentText.isBlank()) return@setOnClickListener
            val marker = "【可直接参考/抄写文稿】"
            val bodyOnly = if (currentText.contains(marker)) {
                currentText.substringAfter(marker).trim()
            } else currentText
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("AI抄写正文", bodyOnly))
            toast("已仅复制抄写正文")
        }
        btnRegen.setOnClickListener {
            generate(tweakEt.text.toString())
        }

        dlg.show()
        if (cached.isNotBlank() && !forceRegenerate && extraHint.isBlank()) {
            currentText = cached
            stateTv.text = "✅ 已读取本地缓存文稿（0 额外 Token 消耗）"
            stateTv.setTextColor(Color.parseColor("#15803D"))
            resultTv.text = cached
            btnCopyBody.isEnabled = true
            btnCopyAll.isEnabled = true
        } else {
            generate(extraHint)
        }
    }

    private fun showAiConfigDialog(autoScanAfterSave: Boolean = false) {
        val current = AiConfigStorage.load(this)
        var selectedPresetId = current.presetId

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(4))
        }
        box.addView(labelView("快捷选择平台（默认通义千问）"))

        val presetGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val presetButtons = HashMap<String, TextView>()
        val etBaseUrl = EditText(this).apply {
            setText(current.baseUrl)
            hint = "https://dashscope.aliyuncs.com/compatible-mode/v1"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            isSingleLine = true
        }
        val etModel = EditText(this).apply {
            setText(current.model)
            hint = "例如 qwen-plus / qwen-turbo / qwen3-max"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            isSingleLine = true
        }
        val etApiKey = EditText(this).apply {
            setText(current.apiKey)
            hint = "粘贴你的 API Key（如 sk-xxxx）"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            isSingleLine = true
        }

        fun refreshPresetChips() {
            for (p in AiConfigStorage.PRESETS) {
                val tv = presetButtons[p.id] ?: continue
                val sel = selectedPresetId == p.id
                tv.setTextColor(Color.parseColor(if (sel) "#FFFFFF" else "#334155"))
                tv.background = cardBg(if (sel) "#4F46E5" else "#F1F5F9", 8)
            }
        }

        for (chunk in AiConfigStorage.PRESETS.chunked(2)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((idx, preset) in chunk.withIndex()) {
                val chip = TextView(this).apply {
                    text = preset.label
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(8), dp(7), dp(8), dp(7))
                    setOnClickListener {
                        selectedPresetId = preset.id
                        if (preset.baseUrl.isNotEmpty()) etBaseUrl.setText(preset.baseUrl)
                        if (preset.defaultModel.isNotEmpty()) etModel.setText(preset.defaultModel)
                        etModel.hint = preset.modelHint
                        refreshPresetChips()
                    }
                }
                presetButtons[preset.id] = chip
                row.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = if (idx == 0 && chunk.size > 1) dp(6) else 0
                })
            }
            presetGrid.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) })
        }
        refreshPresetChips()
        box.addView(presetGrid, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        box.addView(labelView("API Key（仅保存在手机本地）"))
        box.addView(etApiKey, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        box.addView(labelView("模型名称（阿里云百炼推荐 qwen-plus 或 qwen-turbo）"))
        box.addView(etModel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        box.addView(labelView("接口地址 Base URL（已默认阿里云百炼 OpenAI 兼容端点）"))
        box.addView(etBaseUrl, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        box.addView(Button(this).apply {
            text = "清空本地 AI 分类与草稿缓存"
            setTextColor(Color.parseColor("#B91C1C"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            isAllCaps = false
            background = cardBg("#FEE2E2", 8)
            setOnClickListener {
                AlarmStorage.clearAllAiCache(this@MainActivity)
                aiStatusHint = "已清空本地 AI 缓存，点击「🔄 扫描」可全部重新识别"
                toast("已清空 AI 缓存")
                if (aiCategoryMode) renderScheduleTab()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)))

        val dlgScroll = ScrollView(this).apply { addView(box) }
        AlertDialog.Builder(this)
            .setTitle("配置千问 / 大模型 API")
            .setView(dlgScroll)
            .setPositiveButton("保存") { _, _ ->
                val saved = AiConfig(
                    presetId = selectedPresetId,
                    baseUrl = etBaseUrl.text.toString().trim(),
                    apiKey = etApiKey.text.toString().trim(),
                    model = etModel.text.toString().trim().ifEmpty { "qwen-plus" }
                )
                AiConfigStorage.save(this, saved)
                toast("已保存 AI 配置（${saved.model}）")
                if (autoScanAfterSave && saved.apiKey.isNotBlank()) {
                    runAiClassifyEligibleRecords(forceAll = false)
                } else if (aiCategoryMode) {
                    renderScheduleTab()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun addQqAndMediaStripForRecord(
        container: LinearLayout,
        item: AlarmRecord,
        bottomMarginDp: Int
    ) {
        val numId = AlarmHelper.extractNumericActivityId(item.id, item.shareUrl, item.webUrl)
        val hasEndpoint = item.shareUrl.isNotEmpty() || numId.isNotEmpty()
        val canFetchMissing = hasEndpoint && item.imageUrls.isEmpty() && !item.imagesFetched
        addQqAndMediaStrip(
            container = container,
            title = item.title,
            numericActivityId = numId,
            intro = item.intro,
            imageUrls = item.imageUrls,
            canFetchMissing = canFetchMissing,
            onFetchMissing = { fetchAndShowActivityImages(item) },
            onOpenImages = { showImagesListDialog(item.title, item.imageUrls) },
            bottomMarginDp = bottomMarginDp
        )
    }

    private fun addQqAndMediaStrip(
        container: LinearLayout,
        title: String,
        numericActivityId: String,
        intro: String,
        imageUrls: List<String>,
        canFetchMissing: Boolean,
        onFetchMissing: () -> Unit,
        onOpenImages: () -> Unit,
        bottomMarginDp: Int
    ) {
        val excludeSet = if (numericActivityId.isNotEmpty()) setOf(numericActivityId) else emptySet()
        val groups = ShareTextParser.extractQqGroups(intro, excludeSet)
        if (groups.isEmpty() && imageUrls.isEmpty() && !canFetchMissing) return

        val stripRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        for ((idx, g) in groups.withIndex()) {
            val tagName = when {
                g.label.isNotEmpty() -> g.label
                groups.size > 1 -> "${idx + 1}群"
                else -> "Q群"
            }
            stripRow.addView(TextView(this).apply {
                text = "💬 $tagName:${g.number} 一键加群"
                setTextColor(Color.parseColor("#047857"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.DEFAULT_BOLD
                background = cardBg("#ECFDF5", 8, "#6EE7B7")
                setPadding(dp(9), dp(5), dp(9), dp(5))
                setOnClickListener { openQqGroupWithFeedback(g) }
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(6) })
        }

        if (imageUrls.isNotEmpty()) {
            stripRow.addView(TextView(this).apply {
                text = "🖼️ 活动配图/群码(${imageUrls.size})"
                setTextColor(Color.parseColor("#4338CA"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.DEFAULT_BOLD
                background = cardBg("#EEF2FF", 8, "#C7D2FE")
                setPadding(dp(9), dp(5), dp(9), dp(5))
                setOnClickListener { onOpenImages() }
            })
        } else if (canFetchMissing) {
            stripRow.addView(TextView(this).apply {
                text = "🖼️ 查配图/群二维码"
                setTextColor(Color.parseColor("#475569"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.DEFAULT_BOLD
                background = cardBg("#F1F5F9", 8, "#CBD5E1")
                setPadding(dp(9), dp(5), dp(9), dp(5))
                setOnClickListener { onFetchMissing() }
            })
        }

        val hScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(stripRow)
        }
        container.addView(hScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(bottomMarginDp) })
    }

    private fun openQqGroupWithFeedback(group: QqGroupInfo) {
        val status = AlarmHelper.openQqGroup(this, group.number)
        when (status) {
            1 -> toast("已复制群号 ${group.number} 并拉起 QQ 加群页")
            2 -> toast("已复制群号 ${group.number} 并打开 QQ，请在搜索栏粘贴加群")
            else -> toast("已复制群号 ${group.number}，未检测到 QQ/TIM 客户端")
        }
    }

    private fun fetchAndShowActivityImages(item: AlarmRecord) {
        toast("正在读取活动配图与群二维码...")
        netExecutor.execute {
            var fetchedIntro = ""
            var fetchedImgs: List<String> = emptyList()
            var didFetch = false
            val numId = AlarmHelper.extractNumericActivityId(item.id, item.shareUrl, item.webUrl)
            val token = WebSyncStorage.getToken(this)
            if (numId.isNotEmpty() && token.isNotEmpty()) {
                val client = WebPortalHttp(token, WebSyncStorage.getSchoolId(this), WebSyncStorage.getCookiesMap(this))
                val extras = try { client.fetchActivityDetail(numId) } catch (_: Exception) { null }
                if (extras != null) {
                    didFetch = true
                    fetchedIntro = extras.intro
                    fetchedImgs = extras.imageUrls
                }
            }
            if (fetchedImgs.isEmpty() && WebSyncParser.extractShareToken(item.shareUrl).isNotEmpty()) {
                val parsed = try { WebPortalHttp().fetchApph5ShareContent(item.shareUrl) } catch (_: Exception) { null }
                if (parsed != null) {
                    didFetch = true
                    if (fetchedIntro.isBlank()) fetchedIntro = parsed.intro
                    fetchedImgs = parsed.imageUrls
                }
            }
            if (didFetch) {
                AlarmStorage.updateDetails(
                    context = this,
                    id = item.id,
                    intro = fetchedIntro.ifBlank { null },
                    imageUrls = fetchedImgs,
                    imagesFetched = true
                )
            }
            handler.post {
                if (isFinishing || isDestroyed) return@post
                refreshAll()
                if (fetchedImgs.isNotEmpty()) {
                    showImagesListDialog(item.title, fetchedImgs)
                } else {
                    toast(if (didFetch) "该活动详情页暂无附带图片或二维码" else "获取图片失败，请尝试点「直达活动」查看")
                }
            }
        }
    }

    private fun showImagesListDialog(title: String, urls: List<String>) {
        if (urls.isEmpty()) {
            toast("该活动暂无可展示的配图")
            return
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val imageViews = ArrayList<ImageView>()
        val loadedBitmaps = ArrayList<Bitmap>()
        var dialogDismissed = false

        for ((idx, urlStr) in urls.withIndex()) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBg("#F8FAFC", 12, "#CBD5E1")
                setPadding(dp(10), dp(10), dp(10), dp(10))
            }

            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            topRow.addView(TextView(this).apply {
                text = "图 ${idx + 1} / ${urls.size}"
                setTextColor(Color.parseColor("#0F172A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            var loadedBmp: Bitmap? = null
            val btnSave = Button(this).apply {
                text = "💾 保存相册"
                isEnabled = false
                setTextColor(Color.parseColor("#1D4ED8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.DEFAULT_BOLD
                isAllCaps = false
                background = cardBg("#DBEAFE", 8)
                setPadding(dp(10), 0, dp(10), 0)
                setOnClickListener {
                    val bmp = loadedBmp ?: return@setOnClickListener
                    val fname = "dmkj_act_${System.currentTimeMillis()}_${idx + 1}.jpg"
                    val uri = QrBitmapHelper.saveBitmapToGallery(this@MainActivity, bmp, fname, "到梦活动配图")
                    toast(if (uri != null) "已保存到系统相册 Pictures/DmAlarm" else "保存失败，请检查存储权限")
                }
            }
            topRow.addView(btnSave, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)
            ))
            card.addView(topRow, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) })

            val iv = ImageView(this).apply {
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                maxHeight = dp(380)
                setBackgroundColor(Color.parseColor("#FFFFFF"))
            }
            imageViews.add(iv)
            card.addView(iv, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) })

            val statusTv = TextView(this).apply {
                text = "⏳ 正在加载原图并检测二维码..."
                setTextColor(Color.parseColor("#64748B"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            }
            card.addView(statusTv)

            val qrResultBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBg("#ECFDF5", 10, "#6EE7B7")
                setPadding(dp(9), dp(8), dp(9), dp(8))
                visibility = View.GONE
            }
            val qrTextTv = TextView(this).apply {
                setTextColor(Color.parseColor("#065F46"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                setTextIsSelectable(true)
            }
            qrResultBox.addView(qrTextTv, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) })
            val qrBtnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val btnOpenQr = Button(this).apply {
                text = "🚀 打开二维码链接"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                isAllCaps = false
                background = cardBg("#059669", 8)
            }
            val btnCopyQr = Button(this).apply {
                text = "📋 复制"
                setTextColor(Color.parseColor("#065F46"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                isAllCaps = false
                background = cardBg("#D1FAE5", 8)
            }
            qrBtnRow.addView(btnOpenQr, LinearLayout.LayoutParams(0, dp(32), 1.4f).apply { rightMargin = dp(6) })
            qrBtnRow.addView(btnCopyQr, LinearLayout.LayoutParams(0, dp(32), 0.8f))
            qrResultBox.addView(qrBtnRow)
            card.addView(qrResultBox, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) })

            box.addView(card, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = if (idx < urls.lastIndex) dp(10) else 0 })

            netExecutor.execute {
                val bmp = downloadBitmapSafe(urlStr)
                val qrText = if (bmp != null) AlarmHelper.decodeQrFromBitmap(bmp) else ""
                handler.post {
                    if (isFinishing || isDestroyed || dialogDismissed) {
                        if (bmp != null && !bmp.isRecycled) bmp.recycle()
                        return@post
                    }
                    if (bmp == null) {
                        statusTv.text = "❌ 图片加载失败，请点活动卡片「直达活动」在原页查看"
                        statusTv.setTextColor(Color.parseColor("#DC2626"))
                        return@post
                    }
                    loadedBmp = bmp
                    loadedBitmaps.add(bmp)
                    iv.setImageBitmap(bmp)
                    btnSave.isEnabled = true

                    if (qrText.isNotEmpty()) {
                        statusTv.visibility = View.GONE
                        qrResultBox.visibility = View.VISIBLE
                        qrTextTv.text = "📱 已识别图中二维码：\n$qrText"
                        val isUriLike = qrText.startsWith("http://", true) ||
                            qrText.startsWith("https://", true) ||
                            qrText.startsWith("mqq", true) ||
                            qrText.startsWith("weixin://", true)
                        btnOpenQr.visibility = if (isUriLike) View.VISIBLE else View.GONE
                        btnOpenQr.setOnClickListener {
                            try {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(qrText)).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                })
                            } catch (_: Exception) {
                                toast("未能直接唤起对应应用，请点「保存相册」后用 QQ/微信 扫一扫")
                            }
                        }
                        btnCopyQr.setOnClickListener {
                            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("二维码内容", qrText))
                            toast("已复制二维码内容")
                        }
                    } else {
                        statusTv.text = "未识别出二维码（如果是群二维码，可点右上「💾 保存相册」后用 QQ 扫一扫）"
                    }
                }
            }
        }

        val dlg = AlertDialog.Builder(this)
            .setTitle("🖼️ $title")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("关闭", null)
            .create()
        dlg.setOnDismissListener {
            dialogDismissed = true
            for (v in imageViews) {
                v.setImageDrawable(null)
            }
            for (b in loadedBitmaps) {
                if (!b.isRecycled) b.recycle()
            }
            loadedBitmaps.clear()
        }
        dlg.show()
    }

    private fun downloadBitmapSafe(urlStr: String): Bitmap? {
        val candidates = ArrayList<String>(2).apply {
            add(urlStr)
            if (urlStr.startsWith("http://", ignoreCase = true)) {
                add("https://" + urlStr.substring(7))
            }
        }
        for (targetUrl in candidates) {
            try {
                val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36")
                }
                val bytes = try {
                    if (conn.responseCode in 200..299) {
                        conn.inputStream.use { it.readBytes() }
                    } else {
                        null
                    }
                } finally {
                    conn.disconnect()
                }
                if (bytes == null || bytes.isEmpty()) continue
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                val maxEdge = maxOf(bounds.outWidth, bounds.outHeight)
                while (maxEdge / sample > 1800) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                if (bmp != null) return bmp
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
