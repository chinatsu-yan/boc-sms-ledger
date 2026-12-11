package local.boc.ledger

import java.time.LocalDate

object AutoAssociation {
    fun propose(entries: List<Entry>, existing: List<Link>, blocked: Set<Long> = emptySet()): List<Link> {
        val valid = entries.filter { !it.excluded && it.senderVerified && it.event?.currenciesRecognized == true }
        val purchases = valid.filter { it.event!!.kind == Kind.CREDIT_PURCHASE && it.category == Category.SPENDING }
        val links = existing.toMutableList()
        val linkedAdjustments = existing.mapTo(mutableSetOf()) { it.adjustmentId }
        val proposed = mutableListOf<Link>()
        val adjustments = valid.filter { it.event!!.kind in listOf(Kind.CREDIT_REVERSAL, Kind.CREDIT_REFUND) }.sortedBy { it.id }
        val today = LocalDate.now()
        for (row in adjustments) {
            if (row.id in blocked || row.id in linkedAdjustments) continue
            val a = row.event!!
            val merchant = a.merchant?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val date = SmsDate.fullDate(a) ?: continue
            if (date > today) continue
            // Same amount without a merchant is explicitly insufficient. No fuzzy merchant matching.
            val candidates = purchases.filter { p ->
                val e = p.event!!
                val pd = SmsDate.fullDate(e)
                p.id !in blocked && e.tail == a.tail && e.money.currency == a.money.currency && e.merchant?.trim() == merchant &&
                    pd != null && pd <= date && a.money.amount.compareTo(e.money.amount) == 0
            }
            val purchase = candidates
                .sortedWith(compareBy<Entry> { SmsDate.fullDate(it.event) }.thenBy { it.id })
                .firstOrNull { Accounting.validateLink(valid, links, row.id, it.id) == null } ?: continue
            val link = Link(row.id, purchase.id)
            links += link
            linkedAdjustments += row.id
            proposed += link
        }
        return proposed
    }
}
