package local.boc.ledger

import java.math.BigDecimal
import java.time.LocalDate

data class CategoryPoint(val id: Long, val currency: String, val category: String, val amount: BigDecimal)

object Income {
    fun points(all: List<Entry>, labels: Map<Long, String>, visible: Set<Long>): List<CategoryPoint> = all.filter {
        it.id in visible && !it.excluded && it.senderVerified && it.event?.currenciesRecognized == true &&
            it.event.kind == Kind.DEBIT_TRANSFER_IN && it.category in listOf(Category.PENDING, Category.INCOME)
    }.map { row ->
        val event = row.event!!
        val label = labels[row.id] ?: if (row.category == Category.INCOME) "收入" else "待分类"
        CategoryPoint(row.id, event.money.currency, label, event.money.amount)
    }
}

object Spending {
    fun points(
        all: List<Entry>,
        links: List<Link>,
        labels: Map<Long, String>,
        visible: Set<Long>,
        today: LocalDate = LocalDate.now()
    ): List<CategoryPoint> {
        val valid = all.filter { !it.excluded && it.senderVerified && it.event?.currenciesRecognized == true }
        val validById = valid.associateBy { it.id }
        val linksByPurchase = links.groupBy { it.purchaseId }
        return valid.filter { it.id in visible }.mapNotNull { r ->
            val e = r.event!!
            if (e.kind !in listOf(Kind.CREDIT_PURCHASE, Kind.DEBIT_PAYMENT, Kind.DEBIT_TRANSFER_OUT)) return@mapNotNull null
            if (r.category != Category.SPENDING && !(e.kind == Kind.DEBIT_PAYMENT && r.category == Category.PENDING)) return@mapNotNull null
            val offset = linksByPurchase[r.id].orEmpty().fold(BigDecimal.ZERO) { s, l ->
                val a = validById[l.adjustmentId]?.event
                val d = SmsDate.fullDate(a)
                s + if (a != null && d != null && d <= today) a.money.amount else BigDecimal.ZERO
            }
            val label = labels[r.id]?.takeUnless { it in listOf("转账", "还款") } ?: "待分类"
            CategoryPoint(r.id, e.money.currency, label, (e.money.amount - offset).coerceAtLeast(BigDecimal.ZERO))
        }
    }
}
