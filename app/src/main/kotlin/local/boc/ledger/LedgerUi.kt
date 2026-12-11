package local.boc.ledger

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal object LedgerColors {
    val ink = Color.rgb(38, 56, 68)
    val teal = Color.rgb(53, 94, 103)
    val muted = Color.rgb(116, 132, 139)
    val navInactive = Color.rgb(137, 148, 151)
    val pageBackground = Color.rgb(250, 250, 247)
    val divider = Color.rgb(226, 230, 223)
    val buttonBg = Color.rgb(237, 240, 236)
    val tagBg = Color.rgb(231, 239, 236)
    val panelDefault = Color.rgb(241, 239, 233)
    val debitPanel = Color.rgb(238, 234, 225)
    val creditPanel = Color.rgb(40, 74, 84)
    val navActiveBg = Color.rgb(226, 236, 232)
    const val creditMutedText = 0xffc4d5d8.toInt()
    const val softSurface = 0xffedf2ee.toInt()
    const val tileSurface = 0xffeeefe8.toInt()
    const val ruleSurface = 0xffeef1e9.toInt()
    const val creditSummarySurface = 0xffe8efed.toInt()
    const val moreButtonBg = 0xffedf0ee.toInt()
    const val selectedTabBg = 0xffe2ece8.toInt()
    const val unselectedTabBg = 0xfff0eee7.toInt()
    const val selectedMatchBg = 0xffe8efea.toInt()
    const val switchCheckedThumb = 0xff718f82.toInt()
    const val switchUncheckedThumb = 0xffb7c1bd.toInt()
    const val switchTrack = 0xffdce6df.toInt()
    const val avatarStrokeLight = 0xff9fb7ba.toInt()
    const val avatarStrokeDark = 0xffa8b4b1.toInt()
}

internal fun formatMoney(value: BigDecimal?): String = value?.let {
    val scale = maxOf(2, it.stripTrailingZeros().scale())
    DecimalFormat("#,##0." + "0".repeat(scale.coerceAtMost(8))).apply {
        decimalFormatSymbols = DecimalFormatSymbols(Locale.US)
    }.format(it)
} ?: "—"

internal fun formatEstimateMoney(value: BigDecimal?): String =
    formatMoney(value?.setScale(2, RoundingMode.HALF_UP))

internal fun formatReferenceText(event: Event, value: UsdReference): String {
    val amount = value.amount ?: return value.reason.orEmpty()
    val date = value.quote?.date
    val suffix = if (date != null && date != SmsDate.fullDate(event)) {
        " · 参考 " + date.format(DateTimeFormatter.ofPattern("MM.dd"))
    } else {
        ""
    }
    return "≈ US$ " + formatEstimateMoney(amount) + suffix
}

internal fun formatBillingEstimate(e: BillingEstimate): String = buildString {
    append("账期 ${e.cycle.start} 至 ${e.cycle.end}（含首尾）\n")
    fun amount(value: BigDecimal?) = value?.setScale(2, RoundingMode.HALF_UP)?.toPlainString() ?: "暂缺"
    if (e.lines.isEmpty()) {
        append("本周期没有可归入的已识别消费\n")
    } else {
        append(if (e.complete) "参考估算 " else "已覆盖部分 ")
        append("外币 USD ${amount(e.usdSubtotal)} · 参考 CNY ${amount(e.cnySubtotal)}\n人民币单列 CNY ${amount(e.nativeCnySubtotal)}\n")
        append("已换算 ${e.covered}/${e.foreignLines.size} 笔，缺报价/日期异常 ${e.missing} 笔\n")
    }
    if (e.usdSubtotal?.signum() == 0 && e.missing == 0) append("已确认净额为0，无需市场汇率\n")
    if (e.undated > 0) append("另 ${e.undated} 笔缺完整交易日，未归账期\n")
    if (e.unlinkedAdjustments > 0) append("账期内 ${e.unlinkedAdjustments} 笔撤销/退货未关联，未冲减\n")
    if (e.pendingAdjustments > 0) append("${e.pendingAdjustments} 笔关联调整日期待核对，未冲减\n")
    e.latest?.let {
        append("USD/CNY 数据日 ${it.date}${if (it.cached) " · 缓存" else ""}${if (it.stale) "（联网失败/已过期）" else ""}\n")
    }
    e.latestMissing?.let { append("人民币折算暂缺：$it\n") }
    val historical = e.lines.mapNotNull { it.quote }
    if (e.lines.any { line -> line.quote?.let { it.date != line.date } == true }) {
        append("部分使用最近有效报价日，详见明细\n")
    }
    if (historical.any { it.stale }) append("含过期缓存参考率，请核对获取时间\n")
    append("按交易日估算 · 非银行应还额 · 来源 Frankfurter v2\n所选账户全部币种；不随下方接收日期/原币筛选。点击看明细。")
}

internal fun formatEstimateDetails(e: BillingEstimate): String = buildString {
    append(formatBillingEstimate(e))
    append("\n\n已关联调整按原消费归属期、原消费日净额折算，不再单列扣减。\n")
    for (line in e.lines) {
        val target = if (line.currency == "CNY") " · 人民币单列" else " → USD " + (line.usd?.toPlainString() ?: "暂缺")
        append("\n#${line.id} ${line.date} ${line.currency} ${line.netAmount.toPlainString()}$target\n")
        line.quote?.let {
            append("${it.base}/${it.quote} ${it.rate.toPlainString()}；有效日 ${it.date}\n")
            append("${it.source}；获取 ${Instant.ofEpochMilli(it.fetchedAt)}${if (it.cached) "（缓存）" else ""}${if (it.stale) "（过期/联网失败）" else ""}\n")
        }
        line.missing?.let { append("$it\n") }
    }
    e.latest?.let {
        append("\n最新可用 USD/CNY ${it.rate.toPlainString()}；有效日 ${it.date}\n${it.source}；获取 ${Instant.ofEpochMilli(it.fetchedAt)}")
    }
}

internal fun MainActivity.dp(n: Int): Int = (n * resources.displayMetrics.density).toInt()

internal fun MainActivity.rounded(color: Int, radius: Int): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

internal fun MainActivity.text(value: String, size: Float = 14f, bold: Boolean = false): TextView =
    TextView(this).apply {
        text = value
        textSize = size
        setTextColor(LedgerColors.ink)
        if (bold) setTypeface(null, Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
    }

internal fun MainActivity.muted(value: String, size: Float = 12f): TextView =
    text(value, size).apply { setTextColor(LedgerColors.muted) }

internal fun MainActivity.number(value: String, size: Int = 36): TextView =
    text(value, size.toFloat(), false).apply {
        maxLines = 1
        setAutoSizeTextTypeUniformWithConfiguration(16, size, 1, TypedValue.COMPLEX_UNIT_SP)
    }

internal fun MainActivity.button(label: String, action: () -> Unit): Button =
    Button(this).apply {
        defaultFocusHighlightEnabled = false
        text = label
        textSize = 12f
        isAllCaps = false
        setTextColor(LedgerColors.teal)
        minHeight = dp(44)
        minimumHeight = dp(44)
        stateListAnimator = null
        elevation = 0f
        background = rounded(LedgerColors.buttonBg, 10)
        setPadding(dp(10), dp(6), dp(10), dp(6))
        setOnClickListener { if (!busy) action() }
    }

internal fun MainActivity.link(label: String, action: () -> Unit): TextView =
    text(label, 12f).apply {
        defaultFocusHighlightEnabled = false
        minHeight = dp(40)
        gravity = Gravity.CENTER_VERTICAL
        setTextColor(LedgerColors.teal)
        isClickable = true
        setOnClickListener { if (!busy) action() }
    }

internal fun MainActivity.tag(label: String, action: () -> Unit): Button =
    button(label, action).apply {
        textSize = 11f
        minHeight = dp(36)
        minimumHeight = dp(36)
        setPadding(dp(8), dp(3), dp(8), dp(3))
        background = rounded(LedgerColors.tagBg, 7)
    }

internal fun MainActivity.filterControl(label: String, action: () -> Unit): Button =
    button(label, action).apply {
        textSize = 12f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        height = dp(44)
        minHeight = dp(44)
        setPadding(dp(12), 0, dp(10), 0)
        compoundDrawablePadding = dp(6)
        setCompoundDrawables(null, null, LedgerArrow().apply { setBounds(0, 0, dp(16), dp(16)) }, null)
    }

internal fun MainActivity.arrow(direction: Int, description: String, action: () -> Unit): ImageView =
    ImageView(this).apply {
        defaultFocusHighlightEnabled = false
        setImageDrawable(LedgerArrow(direction))
        setPadding(dp(13), dp(12), dp(13), dp(12))
        minimumWidth = dp(44)
        minimumHeight = dp(44)
        contentDescription = description
        background = rounded(LedgerColors.softSurface, 12)
        setOnClickListener { action() }
    }

internal fun MainActivity.gap(box: LinearLayout, n: Int = 16) {
    box.addView(View(this), LinearLayout.LayoutParams(1, dp(n)))
}

internal fun MainActivity.rule(box: LinearLayout) {
    box.addView(
        View(this).apply { setBackgroundColor(LedgerColors.divider) },
        LinearLayout.LayoutParams(-1, dp(1))
    )
}

internal fun MainActivity.plainBox(): LinearLayout =
    LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

internal fun MainActivity.column(): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(13), dp(16), dp(13))
    }

internal fun MainActivity.horizontal(vararg children: View): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        children.forEachIndexed { i, v ->
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i < children.lastIndex) rightMargin = dp(6)
            }
            addView(v, lp)
        }
    }

internal fun MainActivity.panel(color: Int = LedgerColors.panelDefault): LinearLayout =
    column().apply {
        background = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(18).toFloat()
        }
        val margin = LinearLayout.LayoutParams(-1, -2)
        margin.setMargins(0, dp(10), 0, dp(10))
        layoutParams = margin
    }

internal fun MainActivity.split(left: View, right: View): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(left, LinearLayout.LayoutParams(0, -2, 1f))
        addView(right, LinearLayout.LayoutParams(-2, -2))
    }

internal fun MainActivity.bankTitle(label: String, mark: String, white: Boolean = false): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val badge = text(mark, 14f).apply {
            gravity = Gravity.CENTER
            setTextColor(if (white) Color.WHITE else LedgerColors.ink)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(1), if (white) LedgerColors.avatarStrokeLight else LedgerColors.avatarStrokeDark)
            }
        }
        addView(badge, LinearLayout.LayoutParams(dp(32), dp(32)))
        addView(
            text(label, 14f).apply {
                setPadding(dp(9), 0, 0, 0)
                if (white) setTextColor(Color.WHITE)
            },
            LinearLayout.LayoutParams(0, -2, 1f)
        )
    }

internal fun MainActivity.navItem(label: String, kind: Int, target: String): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(0, dp(8), 0, dp(6))
        contentDescription = label
        addView(LedgerIcon(this@navItem, kind), LinearLayout.LayoutParams(dp(23), dp(23)))
        addView(text(label, 10f).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        })
        setOnClickListener { navigate(target, primary = true) }
    }

internal fun MainActivity.heading(label: String, actionLabel: String = "", action: () -> Unit = {}) {
    gap(dashboard, 18)
    dashboard.addView(split(text(label, 16f, true), link(actionLabel, action)))
    gap(dashboard, 4)
}

internal fun MainActivity.categoryTile(name: String, income: Boolean = false): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(6), dp(12), dp(6), dp(10))
        background = rounded(LedgerColors.tileSurface, 12)
        val iconKind = 5 + (db.categories(income).indexOf(name).coerceAtLeast(0) % 6)
        addView(LedgerIcon(this@categoryTile, iconKind).apply { active = true }, LinearLayout.LayoutParams(dp(24), dp(24)))
        addView(text(name, 13f).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        })
        setOnClickListener { info(name, "在流水中点分类标签，或批量选择后标记。") }
    }

internal fun MainActivity.cycleBar(): View {
    val day = statementPrefs().getInt("statement_day", 0)
    if (day == 0) return filterControl("设置账单日") { configureStatementDay() }
    val cycle = selectedCycle(day)
    return LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(arrow(-1, "上一账期") { changeCycle(-1) }, LinearLayout.LayoutParams(dp(44), dp(44)))
        val title = text("${cycle.start} — ${cycle.end}", 13f, true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(10, 13, 1, TypedValue.COMPLEX_UNIT_SP)
        }
        addView(title, LinearLayout.LayoutParams(0, dp(44), 1f))
        addView(arrow(1, "下一账期") { changeCycle(1) }, LinearLayout.LayoutParams(dp(44), dp(44)))
    }
}

internal fun MainActivity.transactionRow(r: StoredSms, selectable: Boolean = true): View {
    val e = r.effective!!
    val incoming = e.kind in listOf(Kind.DEBIT_TRANSFER_IN, Kind.CREDIT_REFUND, Kind.CREDIT_REVERSAL)
    val classifiable = e.kind in listOf(
        Kind.DEBIT_TRANSFER_IN,
        Kind.DEBIT_PAYMENT,
        Kind.DEBIT_TRANSFER_OUT,
        Kind.CREDIT_PURCHASE
    )
    return plainBox().apply {
        setPadding(0, dp(13), 0, dp(12))
        val name = text(merchant(r), 15f, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setOnClickListener { detail(r.id) }
        }
        val amount = text((if (incoming) "+ " else "− ") + e.money.currency + " " + formatMoney(e.money.amount), 20f, true).apply {
            gravity = Gravity.END
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(14, 20, 1, TypedValue.COMPLEX_UNIT_SP)
            setTextColor(if (incoming) LedgerColors.teal else LedgerColors.ink)
        }
        addView(name)
        addView(amount, LinearLayout.LayoutParams(-1, -2))

        val metadata = plainBox().apply {
            addView(muted((e.date?.toString() ?: "日期待确认") + " · " + e.tail, 11f))
        }
        val reference = muted("", 12f).apply { gravity = Gravity.END }
        if (e.accountKind == AccountKind.CREDIT && e.kind != Kind.CREDIT_FX_REPAYMENT) {
            if (e.money.currency == "CNY") {
                reference.text = "人民币单列"
            } else if (e.money.currency != "USD") {
                bindReference(e, reference)
            }
        }
        addView(split(metadata, reference))

        val category = if (classifiable) {
            filterControl(labelFor(r)) { categoryDialog(setOf(r.id)) }
        } else {
            val statusLabel = when {
                links.any { it.adjustmentId == r.id } -> "已关联"
                e.kind in listOf(Kind.CREDIT_REFUND, Kind.CREDIT_REVERSAL) -> "待关联"
                else -> labelFor(r)
            }
            muted(statusLabel, 11f)
        }
        if (batch && selectable && classifiable) {
            val check = CheckBox(this@transactionRow).apply {
                isChecked = r.id in selectedIds
                contentDescription = "选择流水 ${r.id}"
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selectedIds.add(r.id) else selectedIds.remove(r.id)
                    renderDashboard()
                }
            }
            addView(split(category, check))
        } else {
            addView(category, LinearLayout.LayoutParams(-2, -2))
        }
        gap(this, 9)
        rule(this)
        setOnClickListener { detail(r.id) }
    }
}

internal fun MainActivity.setChoices(
    spinner: Spinner,
    values: List<String>,
    selection: String? = spinner.selectedItem?.toString()
) {
    spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, values)
    spinner.setSelection(values.indexOf(selection).coerceAtLeast(0))
}

internal fun MainActivity.receivedText(r: StoredSms): String =
    Instant.ofEpochMilli(r.received).atZone(zone).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
