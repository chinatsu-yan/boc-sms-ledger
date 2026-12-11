package local.boc.ledger

import android.content.res.ColorStateList
import android.graphics.Color
import android.text.SpannableString
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

internal fun MainActivity.renderHomeScreen(debit: List<StoredSms>, due: Pair<String, String>) {
    dashboard.addView(
        horizontal(
            filterControl(if (homeAll) "全部" else "本月") {
                homeAll = !homeAll
                renderDashboard()
            },
            link("借记卡 · ⓘ") {
                info(
                    "收支口径",
                    "借记卡资金流入/流出，包含转账与还款；不是消费统计。按接收日期选择范围，信用卡独立。余额取每卡每币种最近可用短信快照，不是实时余额。"
                )
            }
        )
    )
    val today = LocalDate.now()
    val visible = debit.filter {
        homeAll || Instant.ofEpochMilli(it.received).atZone(zone).toLocalDate() in today.withDayOfMonth(1)..today
    }
    val totals = DebitDashboard.flows(debit.map(StoredSms::entry), visible.map { it.id }.toSet())
    gap(dashboard, 19)
    if (totals.isEmpty()) {
        dashboard.addView(link("暂无借记流水 · 查看扫描设置 →") { navigate("settings") })
    }
    totals.forEach { (currency, total) ->
        val incoming = plainBox().apply {
            addView(muted("总收入 · $currency"))
            addView(number(formatMoney(total.income), 30))
            setOnClickListener { showDebitCategoryDialog(visible, Category.INCOME) }
        }
        val outgoing = plainBox().apply {
            setPadding(dp(18), 0, 0, 0)
            addView(muted("总支出 · $currency"))
            addView(number(formatMoney(total.spending), 30))
            setOnClickListener { showDebitCategoryDialog(visible, Category.SPENDING) }
        }
        dashboard.addView(horizontal(incoming, outgoing))
    }

    gap(dashboard, 20)
    rule(dashboard)
    gap(dashboard, 17)
    dashboard.addView(split(muted("借记卡余额"), tag("短信快照") { showBalancesDialog(debit) }))
    val snapshots = DebitDashboard.balances(debit.map { ObservedEntry(it.entry(), it.received) })
    if (snapshots.isEmpty()) dashboard.addView(number("—", 42))
    snapshots.groupBy { it.currency }.forEach { (currency, group) ->
        val known = group.mapNotNull { it.money }
        val prefix = if (currency == "CNY") "¥" else "$currency "
        val display = if (known.size == group.size) {
            formatMoney(known.fold(BigDecimal.ZERO) { a, b -> a + b.amount })
        } else {
            "—"
        }
        dashboard.addView(number(prefix + display, 42))
        val earliest = group.mapNotNull { it.received }.minOrNull()
        val timeText = earliest?.let {
            Instant.ofEpochMilli(it).atZone(zone).format(DateTimeFormatter.ofPattern("MM.dd HH:mm"))
        } ?: "无快照"
        dashboard.addView(muted("${known.size} / ${group.size} 张卡 · $timeText", 11f))
    }

    heading("我的账户", "查看流水 ↗") { navigate("debit") }
    dashboard.addView(
        panel(LedgerColors.debitPanel).apply {
            addView(split(bankTitle("中国银行 · 借记卡", "中"), muted("${debit.map { it.effective!!.tail }.distinct().size} 张卡")))
            gap(this, 12)
            val points = netPoints(visible).groupBy { it.currency }
            if (points.isEmpty()) {
                addView(split(muted("消费净额"), text("—", 24f)))
            } else {
                points.forEach { (currency, group) ->
                    val sum = group.fold(BigDecimal.ZERO) { a, b -> a + b.amount }
                    addView(split(muted("消费净额 · $currency"), number(formatMoney(sum), 25)))
                }
            }
            setOnClickListener { navigate("debit") }
        }
    )
    dashboard.addView(
        panel(LedgerColors.creditPanel).apply {
            addView(
                split(
                    bankTitle(creditAccount ?: "信用卡 · 本期消费", "V", white = true),
                    muted("参考估算", 11f).apply { setTextColor(LedgerColors.creditMutedText) }
                )
            )
            gap(this, 10)
            addView(number("US$ " + formatEstimateMoney(lastEstimate?.usdSubtotal), 30).apply { setTextColor(Color.WHITE) })
            addView(
                muted("人民币单列  CNY " + formatMoney(lastEstimate?.nativeCnySubtotal), 13f).apply {
                    setTextColor(LedgerColors.creditMutedText)
                }
            )
            gap(this, 10)
            addView(
                split(
                    muted("${due.first} 还款").apply { setTextColor(LedgerColors.creditMutedText) },
                    text(due.second, 12f).apply { setTextColor(Color.WHITE) }
                )
            )
            setOnClickListener { navigate("credit") }
        }
    )
    dashboard.addView(
        link(if (demo) "● 合成演示 · 本地账本" else "● " + scanButton.text.toString()) {
            navigate("settings")
        }.apply { gravity = Gravity.CENTER }
    )
}

internal fun MainActivity.renderLedgerScreen() {
    dashboard.addView(
        button(if (query.isEmpty()) "搜索商户、原文、金额" else query) { searchDialog() }.apply {
            gravity = Gravity.START
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            height = dp(44)
        }
    )
    gap(dashboard, 10)
    dashboard.addView(
        horizontal(
            filterControl(accountKind.label) {
                choose("账户类型", AccountKind.entries.map { it.label }, accountKind.label) { chosen ->
                    selectLedgerKind(AccountKind.entries.first { kind -> kind.label == chosen })
                }
            },
            filterControl(selectedAccount ?: "全部账户") { pickLedgerAccount() }
        )
    )
    gap(dashboard, 8)
    dashboard.addView(
        horizontal(
            filterControl(selectedCurrency ?: "全部币种") { pickLedgerCurrency() },
            filterControl(selectedCategory ?: "全部分类") { pickLedgerCategory() }
        )
    )
    gap(dashboard, 8)
    if (accountKind == AccountKind.CREDIT && ledgerUsesCycle) {
        dashboard.addView(cycleBar())
        dashboard.addView(split(muted("按交易日 · 当前账期", 11f), link("自选日期") { filterRangeDialog() }))
    } else {
        dashboard.addView(filterControl(rangeName()) { filterRangeDialog() })
    }
    dashboard.addView(
        horizontal(
            muted("${shown.size} 笔流水", 12f),
            link("清除筛选") { clearFilters() },
            link(if (batch) "取消批量" else "批量分类") {
                batch = !batch
                selectedIds.clear()
                render()
            }
        )
    )
    val amounts = netPoints(shown)
        .groupBy { it.currency }
        .mapValues { (_, group) -> group.fold(BigDecimal.ZERO) { a, b -> a + b.amount } }
    val summaryLabel = when {
        amounts.size == 1 -> amounts.entries.single().let { "${it.key} ${formatMoney(it.value)} · 消费净额" }
        amounts.isEmpty() -> "暂无消费净额"
        else -> "${amounts.size} 种原币 · 查看消费净额"
    }
    dashboard.addView(
        filterControl(summaryLabel) {
            info(
                "筛选内消费净额",
                amounts.entries.joinToString("\n") { "${it.key}  ${formatMoney(it.value)}" }.ifEmpty { "暂无符合条件的消费" }
            )
        }
    )
    gap(dashboard, 10)
    if (batch) {
        dashboard.addView(button("已选 ${selectedIds.size} 笔 · 选择分类") { categoryDialog(selectedIds.toSet()) })
    }
    if (shown.isEmpty()) {
        gap(dashboard, 20)
        dashboard.addView(text("暂无符合条件的流水", 16f))
        dashboard.addView(link("清除筛选 →") { clearFilters() })
    }
}

internal fun MainActivity.renderStatsScreen() {
    val available = scopeRows(statsKind)
    val currencies = available.map { it.effective!!.money.currency }.distinct().sorted()
    if (statsCurrency !in currencies && currencies.isNotEmpty()) statsCurrency = currencies.first()

    dashboard.addView(filterControl(rangeName()) { filterRangeDialog() })
    gap(dashboard, 8)
    dashboard.addView(
        horizontal(
            filterControl(statsAccount ?: statsKind.label) { showStatsAccountsDialog() },
            filterControl(statsCurrency) {
                LedgerSheet.Builder(this)
                    .setTitle("原币统计")
                    .setItems(currencies.toTypedArray()) { _, i ->
                        statsCurrency = currencies[i]
                        renderDashboard()
                    }
                    .show()
            }
        )
    )
    gap(dashboard, 16)

    val visible = available.filter { it.effective!!.money.currency == statsCurrency }
    if (statsKind == AccountKind.CREDIT) statsIncome = false
    val spending = netPoints(visible)
    val income = Income.points(visible.map(StoredSms::entry), expenseLabels, visible.map { it.id }.toSet())
    if (statsKind == AccountKind.DEBIT) {
        fun summaryCard(title: String, points: List<CategoryPoint>, selected: Boolean, action: () -> Unit) =
            plainBox().apply {
                setPadding(dp(12), dp(12), dp(12), dp(12))
                background = rounded(
                    if (selected) LedgerColors.selectedTabBg else LedgerColors.unselectedTabBg,
                    12
                )
                addView(muted(title, 12f))
                addView(number(formatMoney(points.fold(BigDecimal.ZERO) { a, b -> a + b.amount }), 22))
                setOnClickListener { action() }
                contentDescription = "${title}统计"
            }
        dashboard.addView(
            horizontal(
                summaryCard("收入", income, statsIncome) { statsIncome = true; renderDashboard() },
                summaryCard("支出", spending, !statsIncome) { statsIncome = false; renderDashboard() }
            )
        )
        gap(dashboard, 12)
    }

    val points = if (statsIncome) income else spending
    val groups = points.groupBy { it.category }
        .mapValues { (_, group) -> group.fold(BigDecimal.ZERO) { a, b -> a + b.amount } }
        .entries
        .sortedByDescending { it.value }
        .map { it.key to it.value }
    val total = points.fold(BigDecimal.ZERO) { a, b -> a + b.amount }

    dashboard.addView(
        link(if (statsIncome) "收入 · 原币 ⓘ" else "消费净额 · 原币 ⓘ") {
            info(
                "统计口径",
                if (statsIncome) {
                    "借记卡收入按交易日期、账户和币种统计。未分类转入纳入待分类，已标为转账或其他非收支的记录不计入。信用卡退款和还款不算收入。"
                } else {
                    "按交易日期筛选原消费；正文缺年时以短信时间推断。已关联调整归原消费并只扣一次。转账与还款排除；用途未知的跨行支取不擅自视为消费，网上支付待分类仍计入。不同币种独立；参考折算请看信用卡。未来或日期不全的调整暂不扣减。"
                }
            )
        }.apply { gravity = Gravity.CENTER }
    )
    dashboard.addView(
        number((if (statsCurrency == "CNY") "¥" else "$statsCurrency ") + formatMoney(total), 36).apply {
            gravity = Gravity.CENTER
        }
    )
    dashboard.addView(SpendingChart(this, groups, income = statsIncome), LinearLayout.LayoutParams(-1, dp(156)))

    groups.forEachIndexed { i, (name, amount) ->
        val left = text("●  $name", 13f).apply {
            val styled = SpannableString(text)
            styled.setSpan(ForegroundColorSpan(SpendingChart.colors[i % SpendingChart.colors.size]), 0, 1, 0)
            text = styled
            setOnClickListener {
                val breakdown = points.filter { it.category == name }.joinToString("\n") { point ->
                    val row = rows.first { it.id == point.id }
                    "${merchant(row)} · ${formatMoney(point.amount)} $statsCurrency"
                }
                info(name, breakdown)
            }
        }
        val pct = if (total.signum() == 0) {
            "0"
        } else {
            amount.multiply(BigDecimal(100)).divide(total, 1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        }
        dashboard.addView(split(left, text("${formatMoney(amount)}    $pct%", 13f)))
    }

    heading(if (statsIncome) "收入趋势" else "支出趋势", statsCurrency)
    val days = visible.mapNotNull(::statsDate)
    val first = from ?: days.minOrNull() ?: LocalDate.now()
    val last = to ?: days.maxOrNull() ?: first
    val span = (ChronoUnit.DAYS.between(first, last) + 1).coerceAtLeast(1)
    val step = (span + 3) / 4
    val bins = (0..3).map { i ->
        val a = first.plusDays(i * step)
        val b = minOf(last, a.plusDays(step - 1))
        val ids = visible.filter { statsDate(it)?.let { d -> d in a..b } == true }.map { it.id }.toSet()
        a.format(DateTimeFormatter.ofPattern("M/d")) to points.filter { it.id in ids }.fold(BigDecimal.ZERO) { s, p -> s + p.amount }
    }
    dashboard.addView(SpendingChart(this, bins, true), LinearLayout.LayoutParams(-1, dp(138)))

    val pendingAmount = groups.find { it.first == "待分类" }?.second ?: BigDecimal.ZERO
    dashboard.addView(
        link("待分类 ${formatMoney(pendingAmount)} · 去整理 →") {
            navigate("debit")
            accountKind = statsKind
            reload()
        }
    )
    if (statsKind == AccountKind.CREDIT) {
        val unknown = rows.count { it.recognizedTransaction && it.effective!!.kind == Kind.CREDIT_PURCHASE && statsDate(it) == null }
        if (unknown > 0) dashboard.addView(link("日期待确认 $unknown 笔 →") { showRawRecordsDialog() })
    }
    val unresolved = visible.count { it.effective!!.kind == Kind.DEBIT_TRANSFER_OUT && it.category == Category.PENDING }
    if (unresolved > 0) dashboard.addView(link("用途待确认 $unresolved 笔 →") { navigate("debit") })
}

internal fun MainActivity.renderCreditScreen(due: Pair<String, String>) {
    dashboard.addView(
        horizontal(
            filterControl(creditAccount ?: "全部信用卡") {
                val values = listOf("全部信用卡") + rows
                    .filter { it.recognizedTransaction && it.effective!!.accountKind == AccountKind.CREDIT }
                    .map { it.effective!!.account }
                    .distinct()
                    .sorted()
                choose("信用卡账户", values, creditAccount) { chosen ->
                    creditAccount = chosen.takeUnless { it == "全部信用卡" }
                    lastFxRequest = null
                    refreshCreditEstimate()
                    renderDashboard()
                }
            },
            button("日期设置") { dateSettings() }
        )
    )
    val day = statementPrefs().getInt("statement_day", 0)
    gap(dashboard, 14)
    dashboard.addView(cycleBar())
    gap(dashboard, 12)
    dashboard.addView(
        panel(LedgerColors.creditSummarySurface).apply {
            addView(split(muted("外币消费"), link("ⓘ") { showEstimateDetailsDialog() }))
            addView(number("US$ " + formatEstimateMoney(lastEstimate?.usdSubtotal), 40))
            addView(muted("≈ CNY " + formatEstimateMoney(lastEstimate?.cnySubtotal) + " · 参考", 14f))
        }
    )
    dashboard.addView(
        split(
            plainBox().apply {
                addView(muted("人民币消费"))
                addView(number("CNY " + formatMoney(lastEstimate?.nativeCnySubtotal), 27))
            },
            tag("人民币单列") {
                info(
                    "人民币消费",
                    "短信明确为 CNY / RMB / 人民币的消费单列，不计入外币美元合计。这里只按短信所示币种，不猜测银行最终结算币种。"
                )
            }
        )
    )
    val coverageLabel = lastEstimate?.let {
        "已覆盖 ${it.covered} / ${it.foreignLines.size} 笔外币" + (if (!it.complete) " · 待补全" else "")
    } ?: "设置账期后查看估算"
    dashboard.addView(link(coverageLabel) { showEstimateDetailsDialog() })
    dashboard.addView(
        panel(LedgerColors.debitPanel).apply {
            addView(muted("下次还款"))
            addView(split(number(due.first, 30), tag(due.second) { configureRepayment() }))
        }
    )
    val pending = rows.count {
        it.recognizedTransaction &&
            it.effective!!.kind in listOf(Kind.CREDIT_REVERSAL, Kind.CREDIT_REFUND) &&
            (creditAccount == null || it.effective?.account == creditAccount) &&
            links.none { l -> l.adjustmentId == it.id }
    }
    dashboard.addView(split(text("撤销 / 退货待关联", 14f), tag("$pending 笔 →") { showPendingAssociationsDialog() }))
    gap(dashboard, 12)
    rule(dashboard)
    dashboard.addView(
        split(
            text("本期分类", 14f),
            link("查看 →") {
                val cycle = day.takeIf { it > 0 }?.let(::selectedCycle)
                navigate("stats")
                statsKind = AccountKind.CREDIT
                statsAccount = creditAccount
                from = cycle?.start
                to = cycle?.end
                renderDashboard()
            }
        )
    )
    rule(dashboard)
    heading("本期流水", "查看全部") { openCreditLedger() }
    rows.filter {
        it.recognizedTransaction &&
            it.effective!!.accountKind == AccountKind.CREDIT &&
            (creditAccount == null || it.effective?.account == creditAccount) &&
            day > 0 &&
            statsDate(it)?.let(selectedCycle(day)::contains) == true
    }.take(3).forEach { dashboard.addView(transactionRow(it, selectable = false)) }
    dashboard.addView(link("查看本期流水 →") { openCreditLedger() })
}

internal fun MainActivity.renderMatchScreen() {
    val current = rows.find { it.id == matchId } ?: run {
        dashboard.addView(text("请选择待关联记录"))
        return
    }
    fun sourceCard(r: StoredSms, title: String, selected: Boolean = false) =
        panel(if (selected) LedgerColors.selectedMatchBg else LedgerColors.unselectedTabBg).apply {
            addView(muted(title, 11f))
            addView(split(text(merchant(r), 15f, true), muted(r.effective?.date?.toString() ?: "日期未知", 11f)))
            addView(number((if (r.effective?.kind == Kind.CREDIT_PURCHASE) "− " else "+ ") + r.effective?.money.toString(), 25))
            addView(muted("卡 ${r.effective?.tail}", 11f))
            addView(text(r.body, 12f).apply { setTextIsSelectable(true) })
        }

    dashboard.addView(sourceCard(current, "本次退货 / 撤销"))
    heading("选择原消费", if (otherAmounts) "其他金额" else "同金额") {
        otherAmounts = !otherAmounts
        matchChoice = null
        renderDashboard()
    }
    val candidates = rows.filter { r ->
        r.sim == current.sim &&
            r.source.startsWith("demo:") == current.source.startsWith("demo:") &&
            Accounting.validateLink(rows.map(StoredSms::entry), links, current.id, r.id) == null &&
            (otherAmounts || r.effective!!.money.amount.compareTo(current.effective!!.money.amount) == 0)
    }.sortedWith(
        compareBy<StoredSms> {
            it.effective!!.date?.let { d -> d.year?.let { LocalDate.of(it, d.month, d.day) } } ?: LocalDate.MAX
        }.thenBy { it.id }
    )

    if (matchChoice !in candidates.map { it.id }) matchChoice = candidates.firstOrNull()?.id
    candidates.forEachIndexed { i, r ->
        val label = (if (r.id == matchChoice) "● " else "○ ") + (if (i == 0) "最早一笔" else "候选消费")
        dashboard.addView(
            sourceCard(r, label, selected = r.id == matchChoice).apply {
                setOnClickListener {
                    matchChoice = r.id
                    renderDashboard()
                }
                contentDescription = "选择消费 ${r.id}"
            }
        )
    }
    if (candidates.isEmpty()) dashboard.addView(text("暂无符合条件的原消费", 15f))
    if (candidates.isNotEmpty()) {
        dashboard.addView(
            button("确认关联") {
                val id = matchChoice ?: return@button
                safe { db.link(current.id, id) }
                onBackPressed()
            }.apply {
                setTextColor(Color.WHITE)
                background = rounded(LedgerColors.teal, 13)
            }
        )
    }
    dashboard.addView(
        link("关联规则 ⓘ") {
            info(
                "关联规则",
                "同卡同币种、同商户同金额自动关联最早尚可冲销的消费。无商户仅同额需人工确认；部分退款选择其他金额。日期不完整仅人工核对，不能关联晚于退款的消费。原文保留，详情可解除。"
            )
        }
    )
}

internal fun MainActivity.renderSettingsScreen() {
    for (income in listOf(false, true)) {
        heading(if (income) "收入分类" else "支出分类", "＋ 自定义") {
            val input = EditText(this)
            LedgerSheet.Builder(this)
                .setTitle(if (income) "新建收入分类" else "新建支出分类")
                .setView(input)
                .setPositiveButton("保存") { _, _ -> safe { db.addCategory(input.text.toString(), income) } }
                .setNegativeButton("取消", null)
                .show()
        }
        db.categories(income).chunked(3).forEach { group ->
            dashboard.addView(horizontal(*group.map { categoryTile(it, income) }.toTypedArray()))
            gap(dashboard, 7)
        }
    }
    heading("商户规则", "＋ 添加") { showEditRuleDialog() }
    merchantRules.forEach { r ->
        dashboard.addView(
            panel(LedgerColors.ruleSurface).apply {
                addView(split(text(r.alias.ifBlank { r.merchant }, 14f, true), tag(r.name) { showEditRuleDialog(r) }))
                addView(muted(r.merchant, 11f))
                setOnClickListener { showEditRuleDialog(r) }
            }
        )
    }
    if (merchantRules.isEmpty()) {
        dashboard.addView(link("添加商户别名与默认分类 →") { showEditRuleDialog() })
    }
    val prefs = getSharedPreferences(if (demo) "rules-demo" else "rules", 0)
    dashboard.addView(
        Switch(this).apply {
            text = "自动套用默认分类"
            textSize = 14f
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(LedgerColors.switchCheckedThumb, LedgerColors.switchUncheckedThumb)
            )
            trackTintList = ColorStateList.valueOf(LedgerColors.switchTrack)
            isChecked = prefs.getBoolean("enabled", true)
            setOnCheckedChangeListener { _, enabled ->
                prefs.edit().putBoolean("enabled", enabled).apply()
                if (enabled) safe { db.applyRules() }
            }
        }
    )
    dashboard.addView(split(text("人工分类优先", 14f), muted("始终保留")))
    gap(dashboard, 15)
    rule(dashboard)

    heading("账单与还款", "修改 →") { dateSettings() }
    val p = statementPrefs()
    val stmtText = p.getInt("statement_day", 0).takeIf { it > 0 }?.toString() ?: "—"
    val repayText = p.getInt("repayment_day", 0).takeIf { it > 0 }?.let {
        "${if (p.getInt("repayment_month", 1) == 1) "次月" else "当月"} $it 日"
    } ?: "—"
    dashboard.addView(split(text("账单日 / 还款日", 14f), link("$stmtText 日 / $repayText") { dateSettings() }))

    heading("短信与本地账本")
    dashboard.addView(
        button(scanButton.text.toString()) {
            if (!demo) {
                if (!SmsImport.hasRead(this)) {
                    requestSms()
                } else {
                    SmsImport.enableAutomatic(this)
                    observeSms()
                    requestAutomaticScan()
                }
            }
        }
    )
    dashboard.addView(link("原文 / 重解析 / 权限 / 工具 →") { showMenuDialog() })
}
