package br.com.yurimedeiros.meufinanceiro.planning

import br.com.yurimedeiros.meufinanceiro.assets.AssetChange
import br.com.yurimedeiros.meufinanceiro.assets.AssetTransferKind
import br.com.yurimedeiros.meufinanceiro.domain.ReserveLocation
import br.com.yurimedeiros.meufinanceiro.importing.DocumentKind
import br.com.yurimedeiros.meufinanceiro.importing.PaymentMatching
import br.com.yurimedeiros.meufinanceiro.importing.ReviewMovement
import br.com.yurimedeiros.meufinanceiro.ledger.DebtDirection
import br.com.yurimedeiros.meufinanceiro.ledger.LedgerAction
import br.com.yurimedeiros.meufinanceiro.ledger.LedgerSnapshot
import java.time.LocalDate
import java.time.YearMonth

internal data class AccountAmount(val title: String, val date: LocalDate, val cents: Long, val category: String = "")
internal data class AccountReceivable(val personId: Long, val month: Long, val total: Long, val overdue: Long)
internal const val SalaryCategory = "Salário"
internal data class AccountBudget(val start: LocalDate, val next: LocalDate?, val spent: Long, val limit: Long) {
    val remaining get() = limit - spent
}
internal data class AccountProjection(val salaryDate: LocalDate, val waitingForDeposit: Boolean, val before: Long?, val endOfDay: Long?)
internal data class AccountOverview(
    val balance: Long?,
    val latestMovement: LocalDate?,
    val safeToSpend: Long?,
    val safeToSpendNote: String?,
    val budget: AccountBudget?,
    val spending: List<AccountAmount>,
    val categories: List<Pair<String, Long>>,
    val saved: List<AccountAmount>,
    val invested: List<AccountAmount>,
    val statement: List<ReviewMovement>,
    val received: Long,
    val expectedSalary: Long,
    val receivables: List<AccountReceivable>,
    val outflows: List<AccountAmount>,
    val forecastIncomplete: Boolean,
    val projection: AccountProjection?,
)

internal object AccountOverviewRules {
    fun build(ledger: LedgerSnapshot, rows: List<ReviewMovement>, month: YearMonth, today: LocalDate): AccountOverview {
        val p = ledger.planning
        val activeRows = rows.filter { it.status != "IGNORED" }
        val bank = activeRows.filter { it.row.kind == DocumentKind.NUBANK_ACCOUNT && it.row.date <= today }
        val validBank = bank.filter { it.status != "CONFLICT" }
        val credits = mutableMapOf<String, Long>()
        ledger.actions.filterIsInstance<LedgerAction.Refund>().filter { it.date <= today }.forEach { refund ->
            refund.credits.forEach { (key, cents) -> credits[key] = (credits[key] ?: 0L) + cents }
        }
        val bankSpending = validBank.filter {
            it.status == "CONFIRMED" && it.category.isNotBlank() && it.row.cents < 0 && !PaymentMatching.isPayment(it.row)
        }.map { AccountAmount(it.friendlyName.ifBlank { it.row.description }, it.row.date, -it.row.cents, it.category) }
        val cardSpending = ledger.purchases.flatMap { purchase ->
            purchase.parts.mapNotNull { part ->
                val own = (purchase.shares[0L]?.getOrNull(part.number - 1) ?: 0L) - (credits["${purchase.id}:${part.number}:0"] ?: 0L)
                val due = p.invoiceDates[YearMonth.from(part.due).toString()] ?: part.due
                (part.movementId to AccountAmount(purchase.title, due, own, purchase.category)).takeIf { own > 0 }
            }
        }
        val importedIds = validBank.mapTo(mutableSetOf()) { it.id }
        val confirmedCards = activeRows.filter { it.row.kind == DocumentKind.NUBANK_CARD && it.status != "CONFLICT" && it.row.date <= today }
            .mapTo(mutableSetOf()) { it.id }
        val spending = (bankSpending + cardSpending.filter { it.first in confirmedCards }.map { it.second })
            .filter { YearMonth.from(it.date) == month }.sortedByDescending { it.date }
        val categories = spending.groupingBy { it.category.substringBefore(" / ") }
            .fold(0L) { sum, item -> sum + item.cents }.toList().sortedByDescending { it.second }

        // Never infer salary from a value or a generic transfer. The user classifies the deposit once.
        val current = YearMonth.from(today)
        val receivedSalary = validBank.filter { it.status == "CONFIRMED" && it.row.cents > 0 && it.category == SalaryCategory }
            .groupBy { YearMonth.from(it.row.date) }.mapValues { (_, deposits) -> deposits.minOf { it.row.date } }
        val prior = current.minusMonths(1)
        val actualTodayMonth = receivedSalary[current]
        val expectedTodayMonth = PlanningRules.salary(p, current)
        val waitingForDeposit = actualTodayMonth == null
        val nextSalaryDate = if (waitingForDeposit) expectedTodayMonth else PlanningRules.salary(p, current.plusMonths(1))
        val start = actualTodayMonth ?: receivedSalary[prior] ?: PlanningRules.salary(p, prior)
        val cutoff = if (waitingForDeposit && nextSalaryDate?.isAfter(today) != true) null else nextSalaryDate
        val actualPlan = p.copy(salaryDates = p.salaryDates + receivedSalary.mapKeys { it.key.toString() })
        val cash = PlanningRules.view(actualPlan, ledger, rows, today)
        val matchesCurrentCycle = cash.nextSalary == cutoff && cutoff?.isAfter(today) == true
        val budget = start?.takeIf { p.budgets.isNotEmpty() }?.let { cycleStart ->
            val spent = (bankSpending + cardSpending.map { it.second })
                .filter { it.date >= cycleStart && if (cutoff != null) it.date < cutoff else it.date <= today }.sumOf { it.cents }
            AccountBudget(cycleStart, cutoff, spent, p.budgets.values.sum())
        }
        val saved = p.reserves.filter { it.date <= today && YearMonth.from(it.date) == month && it.location == ReserveLocation.BANK }
            .map { AccountAmount(it.title, it.date, it.cents) }.sortedByDescending { it.date }
        val invested = ledger.assets.history.filterIsInstance<AssetChange.Transfer>()
            .filter { it.kind == AssetTransferKind.CONTRIBUTION && it.movementId in importedIds && it.date <= today && YearMonth.from(it.date) == month }
            .map { transfer ->
                val name = ledger.assets.assets.firstOrNull { it.id == transfer.id }?.name ?: "Investimento"
                AccountAmount(name, transfer.date, transfer.bankCents - transfer.feesCents)
            }.sortedByDescending { it.date }
        val debts = ledger.debts.filter { it.direction == DebtDirection.RECEIVE && it.remaining > 0 }
        val receivables = debts.groupBy { it.personId }.map { (person, open) ->
            AccountReceivable(person, open.filter { YearMonth.from(it.due) == month }.sumOf { it.remaining },
                open.sumOf { it.remaining }, open.filter { it.due < today }.sumOf { it.remaining })
        }.sortedByDescending { it.total }
        val through = maxOf(month.atEndOfMonth(), nextSalaryDate ?: today, today)
        val out = openOutflows(ledger, activeRows, validBank, today, through)
        val next = nextSalaryDate
        val nextMonth = next?.let(YearMonth::from)
        val projection = next?.let { date ->
            val effective = maxOf(date, today)
            val before = cash.balance?.takeIf { !out.incompleteThrough(effective.minusDays(1)) }
                ?.minus(out.items.filter { it.date < effective }.sumOf { it.cents })
            val after = before?.takeIf { p.salaryCents > 0 && !out.incompleteThrough(effective) }?.plus(p.salaryCents)
                ?.minus(out.items.filter { it.date == effective }.sumOf { it.cents })
            AccountProjection(date, waitingForDeposit && date <= today, before, after)
        }
        return AccountOverview(
            cash.balance, validBank.maxOfOrNull { it.row.date }, cash.available.takeIf { matchesCurrentCycle },
            if (waitingForDeposit && nextSalaryDate != null && nextSalaryDate <= today)
                "Classifique a entrada como Salário no extrato para iniciar o novo ciclo."
            else cash.warnings.firstOrNull(), budget,
            spending, categories, saved, invested,
            bank.filter { YearMonth.from(it.row.date) == month }.sortedWith(compareByDescending<ReviewMovement> { it.row.date }.thenByDescending { it.id }),
            validBank.filter { it.status == "FAMILY_PAYMENT" && it.row.cents > 0 && YearMonth.from(it.row.date) == month }.sumOf { it.row.cents },
            p.salaryCents.takeIf { nextMonth == month } ?: 0L,
            receivables, out.items.filter { YearMonth.from(it.date) == month }.sortedBy { it.date },
            out.uncertain.any { it <= month.atEndOfMonth() }, projection,
        )
    }

    private data class Outflows(val items: List<AccountAmount>, val uncertain: List<LocalDate>) {
        fun incompleteThrough(date: LocalDate) = uncertain.any { it <= date }
    }

    private fun openOutflows(
        ledger: LedgerSnapshot, rows: List<ReviewMovement>, bank: List<ReviewMovement>, today: LocalDate, through: LocalDate,
    ): Outflows {
        val p = ledger.planning
        val result = mutableListOf<AccountAmount>()
        val uncertain = mutableListOf<LocalDate>()
        val matched = ledger.actions.filterIsInstance<LedgerAction.ForecastMatch>().map { it.expenseId to it.nominal }.toSet()
        for (expense in p.expenses) {
            for (occurrence in PlanningRules.occurrences(expense, through)) {
                if ((expense.id to occurrence.nominal) in matched) continue
                val date = occurrence.due
                if (date == null) uncertain += occurrence.nominal
                else if (date <= through) result += AccountAmount(expense.title, date, expense.cents)
            }
        }
        ledger.debts.filter { it.direction == DebtDirection.PAY && it.remaining > 0 && it.due <= through }.forEach {
            result += AccountAmount(it.title, it.due, it.remaining)
        }
        val accountIds = bank.mapTo(mutableSetOf()) { it.id }
        val card = rows.filter { it.row.kind == DocumentKind.NUBANK_CARD }.groupBy { it.row.statement?.let(YearMonth::from) }
        if (card[null].orEmpty().isNotEmpty()) uncertain += today
        val projected = ledger.purchases.flatMap { it.parts }.filter { it.movementId == 0L }.groupBy { YearMonth.from(it.due) }
        val unmatchedPayment = bank.any { PaymentMatching.isPayment(it.row) && it.status != "PAYMENT" }
        for (month in (card.keys.filterNotNull() + projected.keys).distinct()) {
            val expected = projected[month].orEmpty()
            val date = p.invoiceDates[month.toString()] ?: expected.map { it.due }.distinct().singleOrNull() ?: BankCalendar.adjust(month.atDay(8))
            if (date == null) { if (month.atDay(1) <= through) uncertain += month.atDay(1); continue }
            if (date > through) continue
            val imported = card[month].orEmpty()
            val ambiguous = imported.any { it.status == "CONFLICT" || (PaymentMatching.isPayment(it.row) && it.row.date <= today && it.pairedMovementId !in accountIds) } ||
                (expected.isNotEmpty() && imported.any { it.row.cents > 0 && it.id !in ledger.usedMovementIds })
            if (ambiguous) { uncertain += date; continue }
            val charges = imported.filterNot { PaymentMatching.isPayment(it.row) }.sumOf { it.row.cents } + expected.sumOf { it.cents }
            val paid = imported.filter { it.status == "PAYMENT" && it.pairedMovementId in accountIds }.sumOf { -it.row.cents }
            val remaining = (charges - paid).coerceAtLeast(0)
            if (remaining > 0 && unmatchedPayment) { uncertain += date; continue }
            if (remaining > 0) result += AccountAmount("Fatura do cartão", date, remaining)
        }
        return Outflows(result, uncertain)
    }
}
