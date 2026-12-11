package local.boc.ledger

import java.math.BigDecimal

object Accounting {
    fun validateLink(entries: List<Entry>, links: List<Link>, adjustmentId: Long, purchaseId: Long): String? {
        val eligibleById = entries.filter { !it.excluded && it.senderVerified }.associateBy { it.id }
        val a = eligibleById[adjustmentId]?.event ?: return "调整事件不可用"
        val p = eligibleById[purchaseId]?.event ?: return "消费事件不可用"
        if (!a.currenciesRecognized || !p.currenciesRecognized) return "币种待确认，暂不能关联"
        if (a.kind !in listOf(Kind.CREDIT_REVERSAL, Kind.CREDIT_REFUND) || p.kind != Kind.CREDIT_PURCHASE) return "仅支持撤销/退货关联信用卡消费"
        if (a.tail != p.tail || a.money.currency != p.money.currency) return "账户或币种不一致"
        val ad = SmsDate.fullDate(a)
        val pd = SmsDate.fullDate(p)
        if (ad != null && pd != null && pd > ad) return "消费日期晚于调整日期"
        if (links.any { it.adjustmentId == adjustmentId }) return "此事件已关联，请先解除"
        val used = links.filter { it.purchaseId == purchaseId }.fold(BigDecimal.ZERO) { sum, link ->
            sum + (eligibleById[link.adjustmentId]?.event?.money?.amount ?: BigDecimal.ZERO)
        }
        if (used + a.money.amount > p.money.amount) return "累计撤销/退货超过原消费"
        return null
    }

    // Aggregate first over the complete ledger; filter afterwards so links outside a visible period remain effective.
    fun totals(all: List<Entry>, links: List<Link>, visibleIds: Set<Long> = all.map { it.id }.toSet()): Map<String, CurrencyTotal> {
        val valid = all.filter { !it.excluded && it.senderVerified && it.event?.currenciesRecognized == true }
        val validById = valid.associateBy { it.id }
        val active = links.filter { l -> l.purchaseId in validById && l.adjustmentId in validById }
        val activeAdjustments = active.mapTo(mutableSetOf()) { it.adjustmentId }
        val activeByPurchase = active.groupBy { it.purchaseId }
        val result = sortedMapOf<String, CurrencyTotal>()
        for (row in valid) {
            if (row.id !in visibleIds) continue
            val e = row.event!!
            val c = e.money.currency
            val t = result[c] ?: CurrencyTotal()
            val n = e.money.amount
            result[c] = when {
                e.kind == Kind.CREDIT_REVERSAL -> if (row.id in activeAdjustments) t else t.copy(unlinkedReversal = t.unlinkedReversal + n)
                e.kind == Kind.CREDIT_REFUND -> if (row.id in activeAdjustments) t else t.copy(unlinkedRefund = t.unlinkedRefund + n)
                e.kind == Kind.CREDIT_FX_REPAYMENT -> t.copy(repayment = t.repayment + n)
                row.category == Category.SPENDING -> {
                    val offset = activeByPurchase[row.id].orEmpty().fold(BigDecimal.ZERO) { sum, l ->
                        sum + validById.getValue(l.adjustmentId).event!!.money.amount
                    }
                    t.copy(spending = t.spending + n, confirmedOffset = t.confirmedOffset + offset)
                }
                row.category == Category.INCOME -> t.copy(income = t.income + n)
                else -> t
            }
        }
        return result
    }
}
