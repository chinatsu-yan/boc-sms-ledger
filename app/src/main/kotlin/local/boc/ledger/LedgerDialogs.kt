package local.boc.ledger

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.View
import android.widget.*
import java.math.BigDecimal
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

private val EDIT_MONTH_DAY_REGEX = Regex("[0-9]{2}-[0-9]{2}")
private val EDIT_FULL_DATE_REGEX = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
private val EDIT_TAIL_REGEX = Regex("[0-9]{4}")

internal fun MainActivity.info(title: String, message: String) {
    LedgerSheet.Builder(this)
        .setTitle(title)
        .setMessage(message)
        .setPositiveButton("关闭", null)
        .show()
}

internal fun MainActivity.choose(
    title: String,
    values: List<String>,
    selected: String?,
    action: (String) -> Unit
) {
    LedgerSheet.Builder(this)
        .setTitle(title)
        .setSelectedItem(values.indexOf(selected))
        .setItems(values.toTypedArray()) { _, i -> action(values[i]) }
        .setNegativeButton("取消", null)
        .show()
}

internal fun MainActivity.chooseDate(initial: LocalDate, onSelected: (LocalDate) -> Unit) {
    val picker = DatePicker(this).apply { init(initial.year, initial.monthValue - 1, initial.dayOfMonth, null) }
    LedgerSheet.Builder(this)
        .setTitle("选择日期")
        .setView(picker)
        .setPositiveButton("确定") { _, _ -> onSelected(LocalDate.of(picker.year, picker.month + 1, picker.dayOfMonth)) }
        .setNegativeButton("取消", null)
        .show()
}

internal fun MainActivity.repaymentLabel(): String {
    val prefs = statementPrefs()
    val statement = prefs.getInt("statement_day", 0)
    val day = prefs.getInt("repayment_day", 0)
    if (statement == 0) return "账单日未设置，尚不能确定还款周期"
    if (day == 0) return "还款日未设置 · 请按银行账单配置"
    val month = prefs.getInt("repayment_month", 1)
    if (!RepaymentDate.valid(statement, month, day)) return "还款日早于账单日，请重新设置"
    val cycle = selectedCycle(statement)
    val due = RepaymentDate.forCycle(cycle, month, day)
    val days = ChronoUnit.DAYS.between(LocalDate.now(), due)
    val countdown = if (days >= 0) "还有 $days 天" else "该计划日期已过 ${-days} 天"
    return "账期 ${cycle.start} — ${cycle.end}\n计划还款 $due · $countdown\n出账${if (month == 0) "当月" else "次月"} $day 日 · 不是银行应还账单"
}

internal fun MainActivity.dueInfo(): Pair<String, String> {
    val p = statementPrefs()
    val s = p.getInt("statement_day", 0)
    val d = p.getInt("repayment_day", 0)
    val m = p.getInt("repayment_month", 1)
    if (!RepaymentDate.valid(s, m, d)) return "未设置" to "设置日期"
    val due = RepaymentDate.forCycle(selectedCycle(s), m, d)
    val days = ChronoUnit.DAYS.between(LocalDate.now(), due)
    return due.format(DateTimeFormatter.ofPattern("MM.dd")) to if (days >= 0) "$days 天后" else "已过 ${-days} 天"
}

internal fun MainActivity.configureStatementDay() {
    val box = column()
    box.addView(text("账单日当天归本期 · 短月取月底"))
    val day = NumberPicker(this).apply {
        minValue = 1
        maxValue = 31
        value = statementPrefs().getInt("statement_day", 1)
    }
    box.addView(day)
    LedgerSheet.Builder(this)
        .setTitle("配置信用卡账单日")
        .setView(box)
        .setPositiveButton("保存") { _, _ ->
            statementPrefs().edit().putInt("statement_day", day.value).apply()
            cycleOffset = 0
            lastFxRequest = null
            refreshCreditEstimate()
            render()
        }
        .setNegativeButton("取消", null)
        .show()
}

internal fun MainActivity.configureRepayment() {
    val prefs = statementPrefs()
    val statement = prefs.getInt("statement_day", 0)
    if (statement == 0) {
        toast("请先设置账单日")
        configureStatementDay()
        return
    }
    val box = column()
    box.addView(text("还款月份与日号分开设置 · 短月取月底"))
    val month = LedgerSpinner(this).apply {
        adapter = ArrayAdapter(this@configureRepayment, android.R.layout.simple_spinner_dropdown_item, listOf("出账当月", "出账次月"))
        setSelection(prefs.getInt("repayment_month", 1))
    }
    val day = NumberPicker(this).apply {
        minValue = 1
        maxValue = 31
        value = prefs.getInt("repayment_day", 1).coerceIn(1, 31)
    }
    box.addView(month)
    box.addView(day)
    val preview = text("")
    box.addView(preview)

    val dialog = LedgerSheet.Builder(this)
        .setTitle("设置还款日")
        .setView(ScrollView(this).apply { addView(box) })
        .setNegativeButton("取消", null)
        .setPositiveButton("保存", null)
        .create()

    fun update() {
        val valid = RepaymentDate.valid(statement, month.selectedItemPosition, day.value)
        val cycle = if (valid) {
            RepaymentDate.upcomingCycle(LocalDate.now(), statement, month.selectedItemPosition, day.value, cycleOffset)
        } else {
            BillingCycle.containing(LocalDate.now(), statement)
        }
        preview.text = if (valid) {
            "${cycle.start} — ${cycle.end}\n计划还款 ${RepaymentDate.forCycle(cycle, month.selectedItemPosition, day.value)}"
        } else {
            "还款日早于账单日，请选择次月或调整日号"
        }
        if (dialog.isShowing) dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = valid
    }

    month.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(p: AdapterView<*>?, v: View?, i: Int, id: Long) = update()
        override fun onNothingSelected(p: AdapterView<*>?) {}
    }
    day.setOnValueChangedListener { _, _, _ -> update() }
    dialog.setOnShowListener {
        update()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (RepaymentDate.valid(statement, month.selectedItemPosition, day.value)) {
                prefs.edit()
                    .putInt("repayment_month", month.selectedItemPosition)
                    .putInt("repayment_day", day.value)
                    .apply()
                cycleOffset = 0
                lastFxRequest = null
                dialog.dismiss()
                refreshCreditEstimate()
                render()
            }
        }
    }
    dialog.show()
}

internal fun MainActivity.showDateSettingsDialog() {
    LedgerSheet.Builder(this)
        .setTitle("账单与还款")
        .setItems(arrayOf("设置账单日", "设置还款日", "查看本期日期")) { _, i ->
            when (i) {
                0 -> configureStatementDay()
                1 -> configureRepayment()
                else -> info("本期日期", repaymentLabel() + "\n短月取月底，提醒未启用")
            }
        }
        .setNegativeButton("关闭", null)
        .show()
}

internal fun MainActivity.showPendingAssociationsDialog() {
    val pending = rows.filter {
        it.recognizedTransaction &&
            it.effective?.kind in listOf(Kind.CREDIT_REVERSAL, Kind.CREDIT_REFUND) &&
            (creditAccount == null || it.effective?.account == creditAccount) &&
            links.none { l -> l.adjustmentId == it.id }
    }
    val items = pending.map {
        "${it.effective!!.money} · ${it.effective.merchant ?: "商户未提供"}\n${it.effective.date ?: "日期未知"} · 查看原文与候选"
    }.toTypedArray()
    LedgerSheet.Builder(this)
        .setTitle("待关联（${pending.size}）")
        .setItems(items) { _, i -> openLinkMatch(pending[i]) }
        .setNegativeButton("关闭", null)
        .show()
}

internal fun MainActivity.showStatsAccountsDialog() {
    val accounts = rows.filter { it.recognizedTransaction }.map { it.effective!!.account }.distinct().sorted()
    val choices = listOf("全部借记卡", "全部信用卡") + accounts
    LedgerSheet.Builder(this)
        .setTitle("统计账户")
        .setItems(choices.toTypedArray()) { _, i ->
            if (i < 2) {
                statsKind = if (i == 0) AccountKind.DEBIT else AccountKind.CREDIT
                statsAccount = null
            } else {
                statsAccount = accounts[i - 2]
                statsKind = rows.first { it.effective?.account == statsAccount }.effective!!.accountKind
            }
            renderDashboard()
        }
        .setNegativeButton("取消", null)
        .show()
}

internal fun MainActivity.showCategoryDialog(ids: Set<Long>) {
    if (ids.isEmpty()) {
        toast("先选择流水")
        return
    }
    val selected = rows.filter { it.id in ids }
    val income = selected.all { it.effective?.kind == Kind.DEBIT_TRANSFER_IN }
    if (!income && selected.any { it.effective?.kind == Kind.DEBIT_TRANSFER_IN }) {
        toast("收入和支出请分别批量分类")
        return
    }
    val options = db.categories(income) + (if (income) listOf("待分类", "转账") else listOf("待分类", "转账", "还款"))
    LedgerSheet.Builder(this)
        .setTitle(if (ids.size == 1) "选择分类" else "批量分类 · ${ids.size} 笔")
        .setItems(options.toTypedArray()) { _, i ->
            if (ids.size == 1) {
                safe {
                    db.classify(ids, options[i])
                    LedgerSheet.closeAll()
                }
                return@setItems
            }
            LedgerSheet.Builder(this)
                .setTitle("标记为${options[i]}")
                .setMessage("${ids.size} 笔流水 · 原文保留")
                .setPositiveButton("保存") { _, _ ->
                    safe {
                        db.classify(ids, options[i])
                        batch = false
                        selectedIds.clear()
                        LedgerSheet.closeAll()
                    }
                }
                .setNegativeButton("取消", null)
                .show()
        }
        .setNegativeButton("取消", null)
        .show()
}

internal fun MainActivity.showSearchDialog() {
    val field = EditText(this).apply {
        setText(query)
        hint = "商户、原文、金额"
    }
    LedgerSheet.Builder(this)
        .setTitle("搜索流水")
        .setView(field)
        .setPositiveButton("搜索") { _, _ -> query = field.text.toString(); filtersChanged() }
        .setNeutralButton("清空") { _, _ -> query = ""; filtersChanged() }
        .setNegativeButton("取消", null)
        .show()
}

internal fun MainActivity.showBalancesDialog(debit: List<StoredSms>) {
    val content = DebitDashboard.balances(debit.map { ObservedEntry(it.entry(), it.received) })
        .joinToString("\n\n") { b ->
            val timeText = b.received?.let {
                Instant.ofEpochMilli(it).atZone(zone).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
            } ?: "无快照"
            "${b.account} · ${b.money ?: "未知"}\n$timeText"
        }.ifEmpty { "尚无可用余额快照" }
    info("余额快照", content)
}

internal fun MainActivity.showDebitCategoryDialog(source: List<StoredSms>, category: Category) {
    val selected = source.filter {
        if (category == Category.INCOME) {
            it.effective?.kind == Kind.DEBIT_TRANSFER_IN
        } else {
            it.effective?.kind in listOf(Kind.DEBIT_PAYMENT, Kind.DEBIT_TRANSFER_OUT)
        }
    }
    val items = selected.map {
        "${it.effective!!.money} · ${it.effective.merchant ?: it.effective.kind.label}\n${receivedText(it)}"
    }.toTypedArray()
    LedgerSheet.Builder(this)
        .setTitle("借记卡${category.label}明细（${selected.size}）")
        .setItems(items) { _, i -> detail(selected[i].id) }
        .setNegativeButton("关闭", null)
        .show()
}

internal fun MainActivity.showEditRuleDialog(old: MerchantRule? = null) {
    val box = column()
    fun field(label: String, value: String) = EditText(this).apply {
        hint = label
        setText(value)
        isSingleLine = true
        box.addView(this)
    }
    val merchant = field("原始商户（精确匹配）", old?.merchant.orEmpty()).apply { isEnabled = old == null }
    val alias = field("显示别名", old?.alias.orEmpty())
    val names = db.categories()
    val category = LedgerSpinner(this).apply {
        adapter = ArrayAdapter(this@showEditRuleDialog, android.R.layout.simple_spinner_dropdown_item, names)
        setSelection(names.indexOf(old?.name).coerceAtLeast(0))
    }
    box.addView(category)
    val apply = CheckBox(this).apply {
        text = "套用未人工分类的现有流水"
        isChecked = false
    }
    box.addView(apply)

    val builder = LedgerSheet.Builder(this)
        .setTitle("商户分类规则")
        .setView(box)
        .setPositiveButton("保存") { _, _ ->
            safe {
                db.saveRule(
                    MerchantRule(merchant.text.toString(), alias.text.toString(), names[category.selectedItemPosition]),
                    apply.isChecked
                )
                if (apply.isChecked) db.applyRules()
            }
        }
        .setNegativeButton("取消", null)
    if (old != null) {
        builder.setNeutralButton("删除规则") { _, _ -> safe { db.deleteRule(old.merchant) } }
    }
    builder.show()
}

internal fun MainActivity.showImportDialog() {
    if (demo) {
        toast("先切回手机账本再导入")
        return
    }
    if (!SmsImport.hasRead(this)) {
        requestSms()
        return
    }
    var start = LocalDate.now().minusMonths(3)
    var end = LocalDate.now()
    val box = column()
    box.addView(text("导入手机现存的中国银行候选短信。接收日期范围含首尾；原文年份缺失时按该条短信时间推断。再次导入不会重复记账。", 14f))
    val a = button("起始：$start") {}
    val b = button("结束：$end") {}
    a.setOnClickListener { chooseDate(start) { start = it; a.text = getString(R.string.start_date, start.toString()) } }
    b.setOnClickListener { chooseDate(end) { end = it; b.text = getString(R.string.end_date, end.toString()) } }
    box.addView(a)
    box.addView(b)

    val dialog = LedgerSheet.Builder(this)
        .setTitle("历史短信导入")
        .setView(box)
        .setNegativeButton("取消", null)
        .setPositiveButton("开始导入", null)
        .create()
    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (start > end) {
                toast("起始日期不能晚于结束日期")
                return@setOnClickListener
            }
            val first = start.atStartOfDay(zone).toInstant().toEpochMilli()
            val last = end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
            dialog.dismiss()
            work("历史导入", {
                val n = SmsImport.scan(this, first, last, cancelled)
                val prefs = getSharedPreferences("import", android.app.Activity.MODE_PRIVATE)
                val oldStart = if (prefs.getBoolean("enabled", false)) prefs.getLong("start", first) else first
                // Historical selection may end in the past: subsequent incremental scans fill the gap up to now.
                val oldWatermark = if (prefs.getBoolean("enabled", false)) prefs.getLong("watermark", last) else last
                prefs.edit()
                    .putBoolean("enabled", true)
                    .putLong("start", minOf(oldStart, first))
                    .putLong("watermark", maxOf(oldWatermark, last))
                    .apply()
                SmsImport.schedule(this)
                n
            }) { "历史导入新增 $it 条；新短信和启动补扫已启用" }
        }
    }
    dialog.show()
}

internal fun MainActivity.showFilterRangeDialog() {
    var a = from ?: LocalDate.now().minusMonths(1)
    var b = to ?: LocalDate.now()
    val box = column()
    box.addView(text("按交易日期筛选；缺失年份依据该条短信时间推断。"))
    val first = button("起始：$a") {}
    val last = button("结束：$b") {}
    first.setOnClickListener { chooseDate(a) { a = it; first.text = getString(R.string.start_date, a.toString()) } }
    last.setOnClickListener { chooseDate(b) { b = it; last.text = getString(R.string.end_date, b.toString()) } }
    box.addView(first)
    box.addView(last)
    LedgerSheet.Builder(this)
        .setTitle("交易日期范围")
        .setView(box)
        .setPositiveButton("应用") { _, _ ->
            if (a <= b) {
                from = a
                to = b
                ledgerUsesCycle = false
                filtersChanged()
            } else {
                toast("日期范围无效")
            }
        }
        .setNeutralButton("全部日期") { _, _ ->
            from = null
            to = null
            ledgerUsesCycle = false
            filtersChanged()
        }
        .setNegativeButton("取消", null)
        .show()
}

internal fun MainActivity.showMenuDialog() {
    val options = arrayOf(
        if (demo) "切回手机账本" else "打开合成演示",
        "短信权限与设置",
        "重新解析（保留人工修正）",
        if (SmsImport.enabled(this)) "暂停自动扫描" else "恢复自动扫描",
        "补读历史范围（可选）",
        "保留的原始记录",
        "刷新公开参考汇率",
        "使用说明"
    )
    LedgerSheet.Builder(this)
        .setTitle("账本工具")
        .setItems(options) { _, which ->
            when (which) {
                0 -> toggleDemoMode()
                1 -> if (SmsImport.hasRead(this)) {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                } else {
                    requestSms()
                }
                2 -> work("重新解析", { db.reparse(); Unit }) { "已重新解析；人工修正保留，已关联记录冻结" }
                3 -> toggleAutoScan()
                4 -> showImportDialog()
                5 -> showRawRecordsDialog()
                6 -> {
                    rowReferences.clear()
                    lastFxRequest = null
                    refreshCreditEstimate(force = true)
                    render()
                }
                7 -> LedgerSheet.Builder(this)
                    .setTitle("本地短信账本")
                    .setMessage(
                        "默认只展示成功识别或人工确认、来源/币种已确认且未排除的交易；借记卡与信用卡分开。其它原文保留在工具菜单，可重新解析。\n\n" +
                            "自动扫描：授权后首次读取现存候选短信；收到短信、短信库变化或回到应用时补扫。系统后台限制、强行停止或权限撤销仍可能延迟，下次打开恢复。可以主动暂停。\n\n" +
                            "账期按短信交易日估算，账单日当天归本期，短月使用月底。人民币消费单列；外币每笔净消费按原消费日参考率折 USD，再用最新可用 USD/CNY 折人民币，显示两位而中间不先舍入；已关联撤销/退货随原消费冲减，未关联调整单列，信用卡本金还款不计消费。\n\n" +
                            "Frankfurter v2 公开参考率不是银行牌价或官方应还额。仅查询币种/日期，不上传短信、账户、商户或金额。优先ECB近14天内不晚于目标日的参考报价；未覆盖币种使用综合参考价，节假日标注实际参考日；缺失显示覆盖范围，离线可用缓存，历史及缓存时间可查看。\n\n" +
                            "数据只在本地，关闭系统备份；卸载会删除账本，尚无导出功能。还款双通知关联未实现，疑似借记卡本金扣款默认用途待确认。"
                    )
                    .setPositiveButton("知道了", null)
                    .show()
            }
        }
        .show()
}

internal fun MainActivity.showRawRecordsDialog() {
    val records = db.all()
    val labels = records.map {
        "#${it.id} ${it.parsed.status.label}${if (it.manual) " · 人工更正" else ""}\n接收 ${receivedText(it)}"
    }.toTypedArray()
    LedgerSheet.Builder(this)
        .setTitle("保留的原始记录（${records.size}）")
        .setItems(labels) { _, index ->
            rows = records
            detail(records[index].id)
        }
        .setNegativeButton("关闭", null)
        .show()
}

internal fun MainActivity.showEstimateDetailsDialog() {
    val estimate = lastEstimate ?: return
    LedgerSheet.Builder(this)
        .setTitle("参考估算明细")
        .setMessage(formatEstimateDetails(estimate))
        .setPositiveButton("关闭", null)
        .show()
}

internal fun MainActivity.showDetailDialog(id: Long) {
    val r = rows.firstOrNull { it.id == id } ?: return
    val e = r.effective
    val box = column()
    if (e != null) {
        box.addView(number(e.money.currency + " " + formatMoney(e.money.amount), 32))
        box.addView(text(merchant(r), 18f, true))
        box.addView(muted("${e.date ?: "日期待确认"} · ${e.accountKind.label} ${e.tail}", 12f))
        gap(box, 10)
        box.addView(split(muted("分类"), filterControl(labelFor(r)) { categoryDialog(setOf(r.id)) }))
        if (e.accountKind == AccountKind.CREDIT && e.money.currency !in listOf("USD", "CNY") && e.kind != Kind.CREDIT_FX_REPAYMENT) {
            box.addView(muted("").also { bindReference(e, it) })
        }
        links.find { it.adjustmentId == id }?.let { box.addView(muted("已关联原消费 #${it.purchaseId}")) }
        if (r.excluded) box.addView(muted("已排除统计"))
        e.sourceMoney?.let { box.addView(text("实际扣款 $it · 偿债 ${e.money}", 14f)) }
    } else {
        box.addView(text(r.parsed.status.label, 20f, true))
    }
    gap(box, 12)
    box.addView(text("短信原文", 15f, true))
    box.addView(text(r.body, 14f).apply { setTextIsSelectable(true) })

    val scroll = ScrollView(this).apply { addView(box) }
    val dialog = LedgerSheet.Builder(this)
        .setTitle("流水详情")
        .setView(scroll)
        .setPositiveButton("关闭", null)
        .create()

    fun action(label: String, block: () -> Unit) {
        box.addView(button(label) { block() })
    }
    if (!r.verified) {
        action("确认本条短信来源") {
            LedgerSheet.Builder(this)
                .setTitle("确认来源")
                .setMessage("请先核对发送方与原文。确认后本条识别事件可按分类计入账本；不会信任同号码的其他记录。")
                .setPositiveButton("确认本条") { _, _ -> safe { db.verify(id) } }
                .setNegativeButton("取消", null)
                .show()
        }
    }
    action("修正字段 / 分类") { showEditDialog(r) }
    if (r.manual) action("恢复原解析结果") { safe { db.restoreCorrection(id) } }
    if (e?.kind in listOf(Kind.CREDIT_REVERSAL, Kind.CREDIT_REFUND)) {
        val linked = links.any { it.adjustmentId == id }
        action(if (linked) "解除与原消费的关联" else "选择原消费并确认关联") {
            if (linked) safe { db.unlink(id) } else openLinkMatch(r, returnToDetail = true)
        }
    }
    links.filter { it.purchaseId == id }.forEach { link ->
        action("解除调整 #${link.adjustmentId}") { safe { db.unlink(link.adjustmentId) } }
    }
    action(if (r.excluded) "恢复统计" else "排除统计（保留原文）") { safe { db.toggleExcluded(id) } }
    action("来源信息") {
        val details = buildString {
            append("#${r.id} · ${e?.kind?.label ?: r.parsed.status.label}\n")
            append("发送方 ${r.sender} · SIM ${r.sim}\n")
            append("接收 ${receivedText(r)}\n")
            append("来源 ${r.source}\n")
            append("解析器 v${r.parserVersion} · ${r.parsed.status.label}\n")
            append("${r.parsed.reason}\n")
            append(if (r.verified) "来源已确认" else "来源未确认，不计入汇总")
            if (r.manual) append("\n人工修正优先，原解析保留")
            if (r.dateInferred) append("\n年份按该条短信时间（北京时间）推断")
            append("\n分类口径 ${r.category.label}\n清算 / 入账状态未知")
        }
        info("来源信息", details)
    }
    action("查看修正与关联历史") {
        val history = db.history(id)
        LedgerSheet.Builder(this)
            .setTitle("操作历史 #$id")
            .setMessage(if (history.isEmpty()) "尚无人工操作" else history.joinToString("\n\n"))
            .setPositiveButton("关闭", null)
            .show()
    }
    dialog.show()
}

internal fun MainActivity.openLinkMatch(row: StoredSms, returnToDetail: Boolean = false) {
    LedgerSheet.closeAll()
    matchId = row.id
    matchChoice = null
    otherAmounts = false
    navigate("match")
    if (returnToDetail) {
        backStack.addLast(backStack.removeLast().copy(detailId = row.id))
    }
}

internal fun MainActivity.showEditDialog(row: StoredSms) {
    val old = row.effective
    val box = column()
    box.addView(text("所有修正保留原文和操作历史。人工日期留空表示未知；不自动补年。已有关联请先解除。"))
    fun input(label: String, value: String = ""): EditText {
        box.addView(text(label, 12f))
        return EditText(this).apply {
            setText(value)
            isSingleLine = true
            box.addView(this)
        }
    }

    val kind = LedgerSpinner(this).apply {
        adapter = ArrayAdapter(this@showEditDialog, android.R.layout.simple_spinner_dropdown_item, Kind.entries.map { it.label })
        setSelection(old?.kind?.ordinal ?: 0)
    }
    box.addView(text("事件类型", 12f))
    box.addView(kind)

    val tail = input("卡尾号（4位）", old?.tail.orEmpty())
    val currency = input("币种（大写三字母标准代码，如 CNY / USD / EUR）", old?.money?.currency ?: "CNY")
    val amount = input("正数金额", old?.money?.amount?.toPlainString().orEmpty())
    val formattedDate = old?.date?.let {
        if (it.year == null) "%02d-%02d".format(it.month, it.day) else "%04d-%02d-%02d".format(it.year, it.month, it.day)
    }.orEmpty()
    val date = input("正文日期 yyyy-MM-dd 或 MM-dd，可留空", formattedDate)
    val merchant = input("商户，可留空", old?.merchant.orEmpty())
    val sourceTail = input("仅购汇还款：来源借记卡尾号", old?.sourceTail.orEmpty())
    val sourceCurrency = input("仅购汇还款：来源币种", old?.sourceMoney?.currency ?: "CNY")
    val sourceAmount = input("仅购汇还款：实际扣款金额", old?.sourceMoney?.amount?.toPlainString().orEmpty())
    val rate = input("仅购汇还款：短信汇率，可留空", old?.reportedRate?.toPlainString().orEmpty())

    val category = LedgerSpinner(this)
    box.addView(text("经济分类", 12f))
    box.addView(category)

    fun choices() {
        val k = Kind.entries[kind.selectedItemPosition]
        val allowed = LedgerDb.allowedCategories(k)
        setChoices(category, allowed.map { it.label }, row.category.label)
    }
    kind.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = choices()
        override fun onNothingSelected(parent: AdapterView<*>?) {}
    }
    choices()

    val scroll = ScrollView(this).apply { addView(box) }
    val dialog = LedgerSheet.Builder(this)
        .setTitle("人工修正 #${row.id}")
        .setView(scroll)
        .setNegativeButton("取消", null)
        .setPositiveButton("保存", null)
        .create()
    dialog.setOnShowListener {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            try {
                val k = Kind.entries[kind.selectedItemPosition]
                val m = BocParser.money(currency.text.toString().trim().uppercase(), amount.text.toString().trim())
                val d = date.text.toString().trim().let { s ->
                    when {
                        s.isEmpty() -> null
                        EDIT_MONTH_DAY_REGEX.matches(s) -> BodyDate(null, s.substring(0, 2).toInt(), s.substring(3).toInt())
                        EDIT_FULL_DATE_REGEX.matches(s) -> LocalDate.parse(s).let { BodyDate(it.year, it.monthValue, it.dayOfMonth) }
                        else -> throw IllegalArgumentException("日期格式无效")
                    }
                }
                val fx = k == Kind.CREDIT_FX_REPAYMENT
                if (fx) require(EDIT_TAIL_REGEX.matches(sourceTail.text.toString())) { "来源尾号需为4位" }
                val outgoing = if (fx) {
                    BocParser.money(sourceCurrency.text.toString().trim().uppercase(), sourceAmount.text.toString().trim())
                } else {
                    null
                }
                val reported = if (fx && rate.text.isNotBlank()) {
                    BigDecimal(rate.text.toString()).also { require(it > BigDecimal.ZERO) }
                } else {
                    null
                }
                val trimmedTail = tail.text.toString().trim()
                val event = Event(
                    kind = k,
                    tail = trimmedTail,
                    date = d,
                    money = m,
                    merchant = merchant.text.toString().trim().ifEmpty { null },
                    balance = old?.balance?.takeIf { old.kind == k && old.tail == trimmedTail && it.currency == m.currency },
                    channel = old?.channel?.takeIf { old.kind == k },
                    sourceTail = if (fx) sourceTail.text.toString() else null,
                    sourceMoney = outgoing,
                    reportedRate = reported
                )
                db.correct(row.id, LedgerDb.allowedCategories(k)[category.selectedItemPosition], event)
                LedgerSheet.closeAll()
                reload()
            } catch (_: DateTimeException) {
                toast("日期无效")
            } catch (e: IllegalArgumentException) {
                toast(e.message ?: "字段无效")
            } catch (e: IllegalStateException) {
                toast(e.message ?: "字段无效")
            }
        }
    }
    dialog.show()
}
