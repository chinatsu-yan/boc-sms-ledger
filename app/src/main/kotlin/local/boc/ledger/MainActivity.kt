package local.boc.ledger

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.provider.Telephony
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.*
import org.json.JSONObject
import java.io.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : Activity() {
    internal data class Screen(
        val page: String,
        val kind: AccountKind,
        val from: LocalDate?,
        val to: LocalDate?,
        val query: String,
        val statsKind: AccountKind,
        val statsCurrency: String,
        val statsAccount: String?,
        val cycle: Int,
        val account: String?,
        val currency: String?,
        val position: Int,
        val top: Int,
        val detailId: Long? = null,
        val category: String? = null,
        val usesCycle: Boolean = false,
        val creditAccount: String? = null,
        val income: Boolean = false
    ) : Serializable

    private val worker = Executors.newSingleThreadExecutor()
    internal val cancelled = AtomicBoolean(false)
    internal lateinit var db: LedgerDb
    private lateinit var status: TextView
    private lateinit var summary: TextView
    internal lateinit var list: ListView
    internal var selectedAccount: String? = null
    internal var selectedCurrency: String? = null
    internal var selectedCategory: String? = null
    internal var creditAccount: String? = null
    internal var ledgerUsesCycle = false
    internal lateinit var scanButton: Button
    private lateinit var billingBox: LinearLayout
    private lateinit var billingText: TextView
    private lateinit var billingDayButton: Button
    internal var page = "home"
    internal var homeAll = true
    internal lateinit var dashboard: LinearLayout
    private lateinit var ledgerControls: LinearLayout
    private lateinit var pageTitle: TextView
    private lateinit var backButton: TextView
    private lateinit var navigation: LinearLayout
    private lateinit var eyebrow: TextView
    internal var accountKind = AccountKind.CREDIT
    internal var cycleOffset = 0
    @Volatile private var foreground = false
    private var observing = false
    private var rescanRequested = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val autoScan = Runnable { startAutomaticScan() }
    private val smsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            requestAutomaticScan(2000L)
        }
    }
    private val fxWorker = Executors.newSingleThreadExecutor()
    private val fxEpoch = AtomicInteger(0)
    private var fxTask: Future<*>? = null
    internal var lastFxRequest: String? = null
    internal var lastEstimate: BillingEstimate? = null
    private lateinit var rangeButton: Button
    internal var rows = emptyList<StoredSms>()
    internal var links = emptyList<Link>()
    internal var shown = emptyList<StoredSms>()
    internal var demo = false
    internal var busy = false
    internal var from: LocalDate? = null
    internal var to: LocalDate? = null
    internal val zone: ZoneId get() = ZoneId.systemDefault()

    internal val backStack = ArrayDeque<Screen>()
    private val tabStates = mutableMapOf<String, Screen>()
    private var lastBack = 0L
    internal val rowReferences = mutableMapOf<Event, UsdReference>()
    private val referenceWaiters = mutableMapOf<Event, MutableList<TextView>>()

    internal var expenseLabels = emptyMap<Long, String>()
    internal var merchantRules = emptyList<MerchantRule>()
    internal var batch = false
    internal val selectedIds = mutableSetOf<Long>()
    internal var query = ""
    internal var matchId: Long? = null
    internal var matchChoice: Long? = null
    internal var otherAmounts = false
    internal var statsKind = AccountKind.DEBIT
    internal var statsCurrency = "CNY"
    internal var statsIncome = false
    internal var statsAccount: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        demo = savedInstanceState?.getBoolean("demo") ?: false
        accountKind = savedInstanceState?.getString("account_kind")?.let(AccountKind::valueOf) ?: AccountKind.CREDIT
        cycleOffset = savedInstanceState?.getInt("cycle_offset") ?: 0
        from = savedInstanceState?.getString("from")?.let(LocalDate::parse)
        to = savedInstanceState?.getString("to")?.let(LocalDate::parse)
        db = LedgerDb(this, if (demo) "demo.db" else "ledger.db")
        page = savedInstanceState?.getString("page") ?: "home"
        homeAll = savedInstanceState?.getBoolean("home_all") ?: true
        buildUi()
        reload()
        @Suppress("DEPRECATION")
        (savedInstanceState?.getSerializable("navigation_stack") as? ArrayList<*>)
            ?.filterIsInstance<Screen>()
            ?.forEach { backStack.addLast(it) }
        @Suppress("DEPRECATION")
        (savedInstanceState?.getSerializable("active_screen") as? Screen)?.let(::restore)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("page", page)
        outState.putBoolean("home_all", homeAll)
        outState.putBoolean("demo", demo)
        outState.putString("from", from?.toString())
        outState.putString("to", to?.toString())
        outState.putString("account_kind", accountKind.name)
        outState.putInt("cycle_offset", cycleOffset)
        outState.putSerializable("navigation_stack", ArrayList(backStack))
        outState.putSerializable("active_screen", snapshot())
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        observeSms()
        requestAutomaticScan()
        refreshCreditEstimate()
    }

    override fun onPause() {
        foreground = false
        mainHandler.removeCallbacks(autoScan)
        if (observing) {
            contentResolver.unregisterContentObserver(smsObserver)
            observing = false
        }
        fxEpoch.incrementAndGet()
        fxTask?.cancel(true)
        lastFxRequest = null
        super.onPause()
    }

    override fun onDestroy() {
        cancelled.set(true)
        mainHandler.removeCallbacksAndMessages(null)
        worker.shutdownNow()
        fxWorker.shutdownNow()
        if (!busy) db.close()
        super.onDestroy()
    }

    internal fun observeSms() {
        if (!demo && foreground && SmsImport.hasRead(this) && !observing) {
            try {
                contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, smsObserver)
                observing = true
            } catch (_: SecurityException) {
                updateStatus()
            }
        }
    }

    internal fun requestAutomaticScan(delay: Long = 0L) {
        if (!foreground || demo || !SmsImport.prepareAutomatic(this)) {
            if (::status.isInitialized) updateStatus()
            return
        }
        if (busy) {
            rescanRequested = true
            return
        }
        mainHandler.removeCallbacks(autoScan)
        mainHandler.postDelayed(autoScan, delay)
    }

    private fun startAutomaticScan() {
        if (!foreground || demo || !SmsImport.prepareAutomatic(this)) return
        if (busy) {
            rescanRequested = true
            return
        }
        rescanRequested = false
        work("自动扫描本机银行短信", { SmsImport.incremental(this, cancelled) }) { "自动扫描完成，新增 $it 条来源记录" }
    }

    private fun snapshot() = Screen(
        page = page,
        kind = accountKind,
        from = from,
        to = to,
        query = query,
        statsKind = statsKind,
        statsCurrency = statsCurrency,
        statsAccount = statsAccount,
        cycle = cycleOffset,
        account = selectedAccount,
        currency = selectedCurrency,
        position = list.firstVisiblePosition,
        top = list.getChildAt(0)?.top ?: 0,
        category = selectedCategory,
        usesCycle = ledgerUsesCycle,
        creditAccount = creditAccount,
        income = statsIncome
    )

    private fun invalidateEstimate() {
        fxEpoch.incrementAndGet()
        fxTask?.cancel(true)
        lastFxRequest = null
        lastEstimate = null
    }

    private fun restore(screen: Screen) {
        page = screen.page
        accountKind = screen.kind
        from = screen.from
        to = screen.to
        query = screen.query
        statsKind = screen.statsKind
        statsCurrency = screen.statsCurrency
        statsAccount = screen.statsAccount
        cycleOffset = screen.cycle
        selectedAccount = screen.account
        selectedCurrency = screen.currency
        selectedCategory = screen.category
        ledgerUsesCycle = screen.usesCycle
        creditAccount = screen.creditAccount
        statsIncome = screen.income
        batch = false
        selectedIds.clear()
        invalidateEstimate()
        reload()
        list.post {
            list.setSelectionFromTop(screen.position, screen.top)
            screen.detailId?.let(::detail)
        }
    }

    fun navigate(target: String, primary: Boolean = false) {
        lastBack = 0
        if (primary) {
            if (target == "credit" && page == "debit" && ledgerUsesCycle) {
                tabStates[target]?.let { tabStates[target] = it.copy(cycle = cycleOffset, creditAccount = selectedAccount) }
            }
            tabStates[page] = snapshot()
            backStack.clear()
            tabStates[target]?.let {
                restore(it)
                return
            }
        } else {
            backStack.addLast(snapshot())
        }
        page = target
        batch = false
        selectedIds.clear()
        if (target == "debit") {
            accountKind = AccountKind.DEBIT
            selectedAccount = null
            selectedCurrency = null
            selectedCategory = null
            ledgerUsesCycle = false
            from = null
            to = null
            query = ""
        } else if (target in listOf("home", "credit")) {
            accountKind = AccountKind.CREDIT
        }
        if (primary) {
            from = null
            to = null
            query = ""
        }
        invalidateEstimate()
        reload()
        list.post { list.setSelectionFromTop(0, 0) }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        val visible = Rect()
        window.decorView.getWindowVisibleDisplayFrame(visible)
        if (window.decorView.height - visible.height() > dp(160)) {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(window.decorView.windowToken, 0)
            return
        }
        if (backStack.isNotEmpty()) {
            val previous = backStack.removeLast()
            val target = if (page == "debit" && ledgerUsesCycle && previous.page == "credit") {
                previous.copy(cycle = cycleOffset, creditAccount = selectedAccount)
            } else {
                previous
            }
            restore(target)
            return
        }
        if (page != "home") {
            navigate("home", primary = true)
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (lastBack != 0L && now - lastBack < 2000) finish() else {
            lastBack = now
            toast("再按一次返回退出")
        }
    }

    private fun buildUi() {
        val root = column().apply { setPadding(dp(24), dp(4), dp(24), dp(16)) }
        eyebrow = muted("LOCAL LEDGER", 10f).apply { letterSpacing = 0.16f }
        root.addView(eyebrow)
        pageTitle = text("概览", 25f, true)
        backButton = link("‹") { onBackPressed() }.apply {
            textSize = 30f
            contentDescription = "返回上一页"
            gravity = Gravity.CENTER
        }
        val moreButton = link("⋯") { showMenuDialog() }.apply {
            contentDescription = "更多"
            textSize = 22f
            gravity = Gravity.CENTER
            background = rounded(LedgerColors.moreButtonBg, 20)
        }
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(24), dp(12))
            addView(backButton, LinearLayout.LayoutParams(dp(32), dp(44)))
            addView(pageTitle, LinearLayout.LayoutParams(0, -2, 1f))
            addView(moreButton, LinearLayout.LayoutParams(dp(44), -2))
        }
        gap(root, 8)
        status = text("", 12f)
        scanButton = button("授权自动扫描") {
            if (!SmsImport.hasRead(this)) {
                requestSms()
            } else {
                SmsImport.enableAutomatic(this)
                observeSms()
                requestAutomaticScan()
            }
        }

        dashboard = column().apply { setPadding(0, 0, 0, 0) }
        root.addView(dashboard)
        ledgerControls = column().apply { setPadding(0, 0, 0, 0) }
        root.addView(ledgerControls)

        billingBox = column().apply { setPadding(0, 0, 0, 0) }
        billingDayButton = button("设置账单日") { configureStatementDay() }
        billingBox.addView(
            horizontal(
                button("上一账期") { cycleOffset--; lastFxRequest = null; refreshCreditEstimate(); renderDashboard() },
                billingDayButton,
                button("下一账期") { cycleOffset++; lastFxRequest = null; refreshCreditEstimate(); renderDashboard() }
            )
        )
        billingText = text("", 15f).apply { setOnClickListener { showEstimateDetailsDialog() } }
        billingBox.addView(billingText)
        ledgerControls.addView(billingBox)
        rangeButton = button("接收时间：全部") { filterRangeDialog() }
        ledgerControls.addView(rangeButton)
        summary = text("", 12f)
        ledgerControls.addView(summary)

        list = ListView(this).apply {
            setSelector(ColorDrawable(Color.TRANSPARENT))
            setItemsCanFocus(true)
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            dividerHeight = dp(5)
            divider = null
            setBackgroundColor(Color.TRANSPARENT)
            setOnItemClickListener { _, _, position, _ ->
                val index = position - headerViewsCount
                if (index in shown.indices && page in listOf("debit", "credit")) detail(shown[index].id)
            }
        }
        list.addHeaderView(root, null, true)
        navigation = horizontal(
            navItem("概览", 0, "home"),
            navItem("流水", 1, "debit"),
            navItem("统计", 4, "stats"),
            navItem("信用卡", 2, "credit"),
            navItem("设置", 3, "settings")
        )
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(LedgerColors.pageBackground)
            addView(heading)
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(navigation)
        }
        setContentView(container)
        container.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsets.CONSUMED
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(
                    insets.systemWindowInsetLeft,
                    insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,
                    insets.systemWindowInsetBottom
                )
                @Suppress("DEPRECATION")
                insets.consumeSystemWindowInsets()
            }
        }
    }

    internal fun statementPrefs(): SharedPreferences =
        getSharedPreferences(if (demo) "billing-demo" else "billing", MODE_PRIVATE)

    internal fun selectedCycle(statement: Int): BillingCycle {
        val prefs = statementPrefs()
        val day = prefs.getInt("repayment_day", 0)
        val month = prefs.getInt("repayment_month", 1)
        return if (RepaymentDate.valid(statement, month, day)) {
            RepaymentDate.upcomingCycle(LocalDate.now(), statement, month, day, cycleOffset)
        } else {
            BillingCycle.containing(LocalDate.now(), statement, cycleOffset)
        }
    }

    internal fun labelFor(r: StoredSms): String = when (r.category) {
        Category.TRANSFER -> "转账"
        Category.REPAYMENT -> "还款"
        Category.INCOME -> expenseLabels[r.id] ?: "收入"
        Category.OTHER -> "其他非收支"
        else -> expenseLabels[r.id] ?: "待分类"
    }

    internal fun merchant(r: StoredSms): String =
        merchantRules.find { it.merchant == r.effective?.merchant }?.alias?.takeIf { it.isNotBlank() }
            ?: r.effective?.merchant
            ?: r.effective?.kind?.label
            ?: "待确认"

    internal fun statsDate(r: StoredSms): LocalDate? = SmsDate.fullDate(r.effective)

    internal fun scopeRows(kind: AccountKind): List<StoredSms> = rows.filter { r ->
        val day = statsDate(r)
        r.recognizedTransaction &&
            r.effective!!.accountKind == kind &&
            day != null &&
            (from == null || day >= from) &&
            (to == null || day <= to) &&
            (statsAccount == null || r.effective.account == statsAccount)
    }

    internal fun netPoints(source: List<StoredSms>): List<CategoryPoint> =
        Spending.points(rows.map(StoredSms::entry), links, expenseLabels, source.map { it.id }.toSet())

    internal fun rangeName(): String = if (from == null && to == null) "全部日期" else "${from ?: "…"} — ${to ?: "…"}"

    internal fun filtersChanged() {
        batch = false
        selectedIds.clear()
        render()
        list.post { list.setSelectionFromTop(0, 0) }
    }

    internal fun clearFilters() {
        selectedAccount = null
        selectedCurrency = null
        selectedCategory = null
        query = ""
        from = null
        to = null
        ledgerUsesCycle = false
        filtersChanged()
    }

    internal fun pickLedgerAccount() {
        val values = listOf("全部账户") + rows
            .filter { it.recognizedTransaction && it.effective!!.accountKind == accountKind }
            .map { it.effective!!.account }
            .distinct()
            .sorted()
        choose("选择账户", values, selectedAccount) { chosen ->
            selectedAccount = chosen.takeUnless { it == "全部账户" }
            filtersChanged()
        }
    }

    internal fun pickLedgerCurrency() {
        val values = listOf("全部币种") + rows
            .filter { it.recognizedTransaction && it.effective!!.accountKind == accountKind }
            .map { it.effective!!.money.currency }
            .distinct()
            .sorted()
        choose("选择币种", values, selectedCurrency) { chosen ->
            selectedCurrency = chosen.takeUnless { it == "全部币种" }
            filtersChanged()
        }
    }

    internal fun pickLedgerCategory() {
        val values = listOf("全部分类") + db.categories() + db.categories(true) + listOf("待分类", "转账", "还款", "收入", "其他非收支")
        choose("筛选分类", values, selectedCategory) { chosen ->
            selectedCategory = chosen.takeUnless { it == "全部分类" }
            filtersChanged()
        }
    }

    internal fun selectLedgerKind(kind: AccountKind) {
        accountKind = kind
        selectedAccount = null
        selectedCurrency = null
        selectedCategory = null
        from = null
        to = null
        query = ""
        ledgerUsesCycle = kind == AccountKind.CREDIT
        filtersChanged()
    }

    fun openCreditLedger() {
        navigate("debit")
        accountKind = AccountKind.CREDIT
        selectedAccount = creditAccount
        selectedCurrency = null
        selectedCategory = null
        ledgerUsesCycle = true
        filtersChanged()
    }

    internal fun changeCycle(delta: Int) {
        cycleOffset += delta
        lastFxRequest = null
        if (page == "debit") {
            filtersChanged()
        } else {
            refreshCreditEstimate()
            renderDashboard()
        }
    }

    fun renderDashboard() {
        if (!::dashboard.isInitialized) return
        dashboard.removeAllViews()
        ledgerControls.visibility = View.GONE
        eyebrow.visibility = View.GONE
        backButton.visibility = if (page == "home" && backStack.isEmpty()) View.GONE else View.VISIBLE
        pageTitle.text = when (page) {
            "home" -> "概览"
            "debit" -> "流水"
            "stats" -> "统计"
            "credit" -> "信用卡"
            "match" -> "核对关联"
            else -> "分类与规则"
        }
        if (demo) pageTitle.contentDescription = pageTitle.text.toString() + " · 合成演示"
        val tabs = listOf("home", "debit", "stats", "credit", "settings")
        val activePage = if (page == "match") "credit" else page
        for (i in 0 until navigation.childCount) {
            val cell = navigation.getChildAt(i) as LinearLayout
            val active = tabs[i] == activePage
            (cell.getChildAt(0) as LedgerIcon).active = active
            cell.getChildAt(0).background = if (active) rounded(LedgerColors.navActiveBg, 11) else null
            (cell.getChildAt(1) as TextView).setTextColor(if (active) LedgerColors.teal else LedgerColors.navInactive)
        }
        val debit = rows.filter { it.recognizedTransaction && it.effective!!.accountKind == AccountKind.DEBIT }
        val due = dueInfo()
        when (page) {
            "home" -> renderHomeScreen(debit, due)
            "debit" -> renderLedgerScreen()
            "stats" -> renderStatsScreen()
            "credit" -> renderCreditScreen(due)
            "match" -> renderMatchScreen()
            "settings" -> renderSettingsScreen()
        }
    }

    internal fun bindReference(e: Event, label: TextView) {
        fun display(value: UsdReference) {
            label.text = formatReferenceText(e, value)
            label.setOnClickListener {
                val message = value.quote?.let { "${e.money.currency}/USD ${it.rate}\n有效日 ${it.date}\n${it.source}" }
                    ?: value.reason.orEmpty()
                info("美元参考", message)
            }
        }
        rowReferences[e]?.let {
            display(it)
            return
        }
        label.text = "美元参考…"
        referenceWaiters[e]?.let {
            it.add(label)
            return
        }
        referenceWaiters[e] = mutableListOf(label)
        val isDemo = demo
        fxWorker.execute {
            val result = FxCache(this).use { cache ->
                CreditReference.convert(e, LocalDate.now(), FxRepository(cache, network = !isDemo))
            }
            runOnUiThread {
                rowReferences[e] = result
                referenceWaiters.remove(e)?.forEach { view ->
                    view.text = formatReferenceText(e, result)
                    view.setOnClickListener {
                        val message = result.quote?.let { "${e.money.currency}/USD ${it.rate}\n有效日 ${it.date}\n${it.source}" }
                            ?: result.reason.orEmpty()
                        info("美元参考", message)
                    }
                }
            }
        }
    }

    fun reload() {
        if (isDestroyed || isFinishing) return
        if (getSharedPreferences(if (demo) "rules-demo" else "rules", 0).getBoolean("enabled", true)) {
            db.applyRules()
        }
        db.autoAssociate()
        rows = db.all()
        links = db.links()
        expenseLabels = db.labels()
        merchantRules = db.rules()
        render()
        updateStatus()
    }

    fun render() {
        if (!::list.isInitialized) return
        if (page == "debit" && accountKind == AccountKind.CREDIT && ledgerUsesCycle) {
            statementPrefs().getInt("statement_day", 0).takeIf { it > 0 }?.let {
                val cycle = selectedCycle(it)
                from = cycle.start
                to = cycle.end
            }
        }
        val account = selectedAccount
        val currency = selectedCurrency
        val savedPosition = list.firstVisiblePosition
        val savedTop = list.getChildAt(0)?.top ?: 0
        shown = rows.filter { r ->
            val day = statsDate(r)
            r.recognizedTransaction &&
                r.effective?.accountKind == accountKind &&
                (account == null || account == "全部账户" || r.effective.account == account) &&
                (currency == null || currency == "全部币种" || r.effective?.money?.currency == currency) &&
                (from == null || day != null && day >= from) &&
                (to == null || day != null && day <= to) &&
                (selectedCategory == null || labelFor(r) == selectedCategory) &&
                (query.isBlank() || (merchant(r) + r.body + r.effective?.money.toString()).contains(query, ignoreCase = true))
        }
        if (accountKind == AccountKind.CREDIT) {
            shown = shown.sortedBy { if (it.effective!!.money.currency == "CNY") 0 else 1 }
        }
        rangeButton.text = getString(R.string.received_range, from?.toString() ?: "不限", to?.toString() ?: "不限")
        list.adapter = object : BaseAdapter() {
            override fun getCount() = if (page == "debit") shown.size else 0
            override fun getItem(position: Int) = shown[position]
            override fun getItemId(position: Int) = shown[position].id
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View = plainBox().apply {
                setPadding(dp(24), 0, dp(24), 0)
                val currentIsCny = shown[position].effective!!.money.currency == "CNY"
                val showHeader = accountKind == AccountKind.CREDIT &&
                    (position == 0 || (shown[position - 1].effective!!.money.currency == "CNY") != currentIsCny)
                if (showHeader) {
                    addView(
                        text(if (currentIsCny) "人民币部分" else "外币部分", 14f, true).apply {
                            setPadding(0, dp(16), 0, dp(8))
                        }
                    )
                }
                addView(transactionRow(shown[position]))
            }
        }
        list.setSelectionFromTop(savedPosition.coerceAtMost(shown.size), savedTop)
        billingBox.visibility = View.GONE
        refreshCreditEstimate()
        renderDashboard()
    }

    internal fun updateStatus(message: String? = null) {
        if (::scanButton.isInitialized) {
            scanButton.text = when {
                demo -> "合成演示"
                !SmsImport.hasRead(this) -> "授权自动扫描"
                !SmsImport.enabled(this) -> "启用自动扫描"
                else -> "自动扫描已启用"
            }
            scanButton.isEnabled = !demo && (!SmsImport.hasRead(this) || !SmsImport.enabled(this))
        }
        status.text = message ?: if (demo) {
            "合成样例与手机账本分库保存"
        } else {
            val prefs = getSharedPreferences("import", MODE_PRIVATE)
            val base = when {
                !SmsImport.hasRead(this) -> "尚未授权读取短信；已存账目仍可查看"
                !prefs.getBoolean("enabled", false) -> "自动扫描已暂停；已存交易仍可查看"
                else -> "自动扫描已启用 · 后台短信接收${if (checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED) "已授权" else "未授权"}"
            }
            base + (prefs.getString("background_error", null)?.let { "\n$it" } ?: "")
        }
    }

    internal fun <T> work(label: String, task: () -> T, done: (T) -> String) {
        if (busy) return
        busy = true
        cancelled.set(false)
        updateStatus("$label…")
        worker.execute {
            val result = runCatching(task)
            runOnUiThread {
                busy = false
                if (!isDestroyed && !isFinishing) {
                    result.fold(
                        onSuccess = {
                            reload()
                            updateStatus(done(it))
                        },
                        onFailure = {
                            reload()
                            val errorText = when (it) {
                                is SecurityException -> "短信权限不足或已撤销，请重新授权"
                                is InterruptedException -> "已停止；已保存记录可安全重扫"
                                else -> "$label 未完成，请稍后重试"
                            }
                            updateStatus(errorText)
                        }
                    )
                } else {
                    db.close()
                }
                if (rescanRequested && !isDestroyed && !isFinishing) {
                    rescanRequested = false
                    requestAutomaticScan()
                }
            }
        }
    }

    internal fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    internal fun safe(action: () -> Unit) {
        try {
            action()
            reload()
        } catch (e: IllegalArgumentException) {
            toast(e.message ?: "输入无效")
        } catch (e: IllegalStateException) {
            toast(e.message ?: "操作无效")
        }
    }

    internal fun requestSms() {
        LedgerSheet.Builder(this)
            .setTitle("读取本机银行短信")
            .setMessage("授权后自动读取本机现存的中行候选短信，并在新短信或回到 App 时补扫；首次读取全部现存记录，既有起始范围会保留。短信原文只留在本机，其他发送方需确认。仅币种和日期用于查询公开参考汇率。不会修改系统短信；拒绝后仍可查看已有账目。")
            .setPositiveButton("申请权限") { _, _ ->
                requestPermissions(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS), 10)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 10) {
            updateStatus()
            if (SmsImport.hasRead(this)) {
                SmsImport.enableAutomatic(this)
                observeSms()
                requestAutomaticScan()
            } else {
                LedgerSheet.Builder(this)
                    .setTitle("未获短信读取权限")
                    .setMessage("可以继续查看已存账本和合成演示。如系统不再弹出授权，请到应用设置检查权限。")
                    .setPositiveButton("应用设置") { _, _ ->
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    }
                    .setNegativeButton("继续查看", null)
                    .show()
            }
        }
    }

    internal fun toggleDemoMode() {
        fxEpoch.incrementAndGet()
        fxTask?.cancel(true)
        lastEstimate = null
        demo = !demo
        backStack.clear()
        tabStates.clear()
        rowReferences.clear()
        db.close()
        db = LedgerDb(this, if (demo) "demo.db" else "ledger.db")
        from = null
        to = null
        selectedAccount = null
        selectedCurrency = null
        selectedCategory = null
        creditAccount = null
        ledgerUsesCycle = false
        cycleOffset = 0
        lastFxRequest = null
        buildUi()
        reload()
        if (demo) {
            loadDemo()
        } else {
            reload()
            observeSms()
            requestAutomaticScan()
        }
    }

    internal fun toggleAutoScan() {
        when {
            demo -> toast("请先切回手机账本")
            SmsImport.enabled(this) -> {
                SmsImport.pauseAutomatic(this)
                mainHandler.removeCallbacks(autoScan)
                updateStatus("自动扫描已暂停，已有交易保留")
            }
            !SmsImport.hasRead(this) -> requestSms()
            else -> {
                SmsImport.enableAutomatic(this)
                observeSms()
                requestAutomaticScan()
            }
        }
    }

    internal fun refreshCreditEstimate(force: Boolean = false) {
        if (!::billingText.isInitialized || page !in listOf("home", "credit") || !foreground) return
        val day = statementPrefs().getInt("statement_day", 0)
        billingDayButton.text = if (day == 0) "设置账单日" else "账单日 $day 日"
        if (day == 0) {
            fxEpoch.incrementAndGet()
            fxTask?.cancel(true)
            lastEstimate = null
            billingText.text = getString(R.string.bill_unconfigured)
            return
        }
        val today = LocalDate.now()
        val cycle = selectedCycle(day)
        val account: String? = creditAccount
        val input = rows.filter {
            it.recognizedTransaction &&
                it.effective?.accountKind == AccountKind.CREDIT &&
                (account == null || account == "全部账户" || it.effective.account == account)
        }.map(StoredSms::entry)
        val token = "$day/$cycle/$account/${input.hashCode()}/${links.hashCode()}/${System.currentTimeMillis() / 3600000}"
        if (token == lastFxRequest && !force) return
        lastFxRequest = token
        lastEstimate = null
        val epoch = fxEpoch.incrementAndGet()
        fxTask?.cancel(true)
        val snapshotLinks = links.toList()
        val isDemo = demo
        billingText.text = getString(R.string.bill_loading, cycle.start.toString(), cycle.end.toString())
        fxTask = fxWorker.submit {
            val result = runCatching {
                FxCache(this).use { cache ->
                    BillingEstimator.estimate(
                        input,
                        snapshotLinks,
                        cycle,
                        today,
                        FxRepository(cache, network = !isDemo, force = force, cancelled = { epoch != fxEpoch.get() })
                    )
                }
            }
            runOnUiThread {
                if (epoch != fxEpoch.get() || !foreground || isDestroyed) return@runOnUiThread
                result.fold(
                    onSuccess = { value ->
                        lastEstimate = value
                        billingText.text = formatBillingEstimate(value)
                        renderDashboard()
                    },
                    onFailure = {
                        billingText.text = getString(R.string.bill_failed, cycle.start.toString(), cycle.end.toString())
                        renderDashboard()
                    }
                )
            }
        }
    }

    private fun loadDemo() = work("加载合成样例", {
        val json = assets.open("boc-sms.json").bufferedReader().use { JSONObject(it.readText()) }
        var n = 0
        var i = 0
        for (key in listOf("cases", "boundary_cases")) {
            val cases = json.getJSONArray(key)
            for (index in 0 until cases.length()) {
                val c = cases.getJSONObject(index)
                val ts = Instant.parse("2026-06-12T12:00:00Z").toEpochMilli() + i++ * 1000
                if (db.ingest(c.getString("id"), "95566", c.getString("text"), ts, "synthetic", true)) n++
            }
        }
        n
    }) { "合成演示已打开，新增 $it 条；与手机账本分开" }

    // Kept on MainActivity for direct calls and instrumentation test entrypoints.
    fun categoryDialog(ids: Set<Long>) = showCategoryDialog(ids)
    fun searchDialog() = showSearchDialog()
    fun filterRangeDialog() = showFilterRangeDialog()
    fun dateSettings() = showDateSettingsDialog()
    fun detail(id: Long) = showDetailDialog(id)
}
