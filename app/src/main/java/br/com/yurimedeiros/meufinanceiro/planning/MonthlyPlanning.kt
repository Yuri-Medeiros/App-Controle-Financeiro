package br.com.yurimedeiros.meufinanceiro.planning

import br.com.yurimedeiros.meufinanceiro.importing.*
import br.com.yurimedeiros.meufinanceiro.ledger.*
import java.time.LocalDate
import java.time.YearMonth

internal data class CashForecast(val id: String, val title: String, val due: LocalDate, val cents: Long, val income: Boolean, val occurrence: ExpenseOccurrence? = null)
internal data class CashMonth(val month: YearMonth, val actualIn: Long, val actualOut: Long, val pendingIn: Long, val pendingOut: Long, val closing: Long?, val spendable: Long?)
internal data class MonthlyView(val balance: Long?, val months: List<CashMonth>, val pending: List<CashForecast>, val warnings: List<String>)

/** Calendar-month cash accounting. Imported bank rows are the only realized cash flows. */
internal object MonthlyPlanning {
    private fun sum(values: Iterable<Long>) = values.fold(0L, Math::addExact)
    fun occurrences(expense: PlannedExpense, until: LocalDate): List<ExpenseOccurrence> =
        PlanningRules.occurrences(expense, maxOf(until, expense.confirmedDates.keys.map(LocalDate::parse).maxOrNull() ?: until)).map { it.copy(due = expense.confirmedDates[it.nominal.toString()] ?: it.nominal) }
            .filter { it.nominal.toString() !in expense.cancelledDates }

    fun view(p: PlanningState, ledger: LedgerSnapshot, rows: List<ReviewMovement>, today: LocalDate): MonthlyView = try {
        calculate(p, ledger, rows, today)
    } catch (_: ArithmeticException) {
        MonthlyView(null, (0L..5L).map { CashMonth(YearMonth.from(today).plusMonths(it), 0, 0, 0, 0, null, null) }, emptyList(), listOf("Valores excedem o limite de cálculo. Revise os lançamentos importados."))
    }
    private fun calculate(p: PlanningState, ledger: LedgerSnapshot, rows: List<ReviewMovement>, today: LocalDate): MonthlyView {
        val warnings = mutableListOf<String>()
        val start = YearMonth.from(today)
        val end = start.plusMonths(5).atEndOfMonth()
        val valid = rows.filter { it.status !in setOf("IGNORED", "CONFLICT", "ARCHIVED") }
        val bank = valid.filter { it.row.kind == DocumentKind.NUBANK_ACCOUNT && it.row.date <= today }
        if (p.balanceDate == null) warnings += "Informe o saldo inicial e a data de referência."
        if (p.balanceDate != null && p.balanceDate > today) warnings += "A data do saldo inicial não pode estar no futuro."
        if (rows.any { it.row.kind == DocumentKind.NUBANK_ACCOUNT && it.status == "CONFLICT" && p.balanceDate?.let { d -> it.row.date > d } == true }) warnings += "Resolva as divergências do extrato para calcular o saldo."
        if (bank.map { it.origin.substringBefore(" · ") }.distinct().size > 1) warnings += "Há extratos de mais de uma conta Google. Revise a origem antes de consolidar."
        val balance = if (warnings.isNotEmpty()) null else p.balanceCents?.let { base -> Math.addExact(base, sum(bank.filter { it.row.date > p.balanceDate!! }.map { it.row.cents })) }
        val forecasts = mutableListOf<CashForecast>()
        val matched = ledger.actions.filterIsInstance<LedgerAction.ForecastMatch>().map { it.expenseId to it.nominal }.toSet()
        p.expenses.forEach { expense -> occurrences(expense, end).filter { (expense.id to it.nominal) !in matched }.forEach { o ->
            forecasts += CashForecast("manual:${expense.id}:${o.nominal}", expense.title, o.due!!, expense.cents, expense.income, o)
        } }
        ledger.debts.filter { it.remaining > 0 }.forEach { d -> forecasts += CashForecast(d.id, d.title, d.due, d.remaining, d.direction == DebtDirection.RECEIVE) }
        val card = valid.filter { it.row.kind == DocumentKind.NUBANK_CARD }
        val allocations = ledger.actions.filterIsInstance<LedgerAction.InvoicePaid>().associateBy { it.cardMovementId }
        val cardPayments = card.filter { PaymentMatching.isPayment(it.row) && it.row.date <= today }
        fun paymentMonth(payment: ReviewMovement): YearMonth? {
            allocations[payment.id]?.let { return YearMonth.from(it.reference) }
            val reference = payment.row.statement?.let(YearMonth::from)
            val paired = bank.any { it.id == payment.pairedMovementId && it.pairedMovementId == payment.id && it.row.cents == payment.row.cents }
            return reference?.takeIf { paired && it == YearMonth.from(payment.row.date) }
        }
        if (cardPayments.any { paymentMonth(it) == null }) warnings += "Confirme a fatura quitada pelos pagamentos importados em Extrato."
        val unassigned = AutomaticInstallments.forecasts(ledger, valid)
        val references = (card.mapNotNull { it.row.statement?.let(YearMonth::from) } + ledger.purchases.flatMap { it.parts.map { p -> YearMonth.from(p.due) } } + unassigned.keys).distinct()
        references.sorted().forEach { month ->
            val actual = card.filter { it.row.statement?.let(YearMonth::from) == month }
            val planned = ledger.purchases.flatMap { plan ->
                val first = plan.parts.filter { it.movementId > 0 }.minOfOrNull { it.number } ?: 1
                plan.parts.filter { it.number >= first && it.movementId == 0L && YearMonth.from(it.due) == month }
            }
            val charges = sum(actual.filter { !PaymentMatching.isPayment(it.row) }.map { it.row.cents })
            // Payment rows on the invoice settle the bank obligation, never another person's debt.
            val paid = Math.negateExact(sum(cardPayments.filter { paymentMonth(it) == month }.map { it.row.cents }))
            val total = Math.subtractExact(Math.addExact(Math.addExact(charges, sum(planned.map { it.cents })), sum(unassigned[month].orEmpty().map { it.cents })), paid).coerceAtLeast(0)
            if (total > 0) forecasts += CashForecast("invoice:$month", "Fatura $month", InvoiceDueCalendar.due(month, p.invoiceDates[month.toString()]), total, false)
        }
        if (rows.any { it.row.kind == DocumentKind.NUBANK_CARD && it.status == "CONFLICT" }) warnings += "Há divergências na fatura; a projeção está incompleta."
        if (bank.any { PaymentMatching.isPayment(it.row) && it.pairedMovementId == 0L }) warnings += "Há pagamentos de fatura sem conciliação. Confira os vínculos antes de usar a projeção."
        if (card.any { it.id !in ledger.usedMovementIds && ImportedInstallments.options(ledger, it, valid).isNotEmpty() }) warnings += "Há parcelas importadas com vínculo pendente; revise a fatura para evitar duplicação."
        val pending = forecasts.filter { it.due <= end }.sortedWith(compareBy<CashForecast> { it.due }.thenBy { it.title })
        var carry = balance
        val uncertain = warnings.any { "fatura" in it || "parcelas" in it }
        if (uncertain) carry = null
        val months = (0L..5L).map { offset ->
            val month = start.plusMonths(offset)
            val actual = bank.filter { YearMonth.from(it.row.date) == month }
            // Overdue amounts enter the current month once and stay visible until settled.
            val planned = pending.filter { (if (it.due < today) start else YearMonth.from(it.due)) == month }
            val incoming = sum(planned.filter { it.income }.map { it.cents })
            val outgoing = sum(planned.filter { !it.income }.map { it.cents })
            carry = carry?.let { Math.subtractExact(Math.addExact(it, incoming), outgoing) }
            CashMonth(month, sum(actual.filter { it.row.cents > 0 }.map { it.row.cents }), -sum(actual.filter { it.row.cents < 0 }.map { it.row.cents }), incoming, outgoing, carry, carry?.let { Math.subtractExact(it, p.safetyReserve) })
        }
        return MonthlyView(balance, months, pending, warnings.distinct())
    }
}
