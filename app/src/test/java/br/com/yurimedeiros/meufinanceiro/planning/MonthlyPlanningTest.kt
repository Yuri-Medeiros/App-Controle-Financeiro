package br.com.yurimedeiros.meufinanceiro.planning

import br.com.yurimedeiros.meufinanceiro.importing.*
import br.com.yurimedeiros.meufinanceiro.ledger.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class MonthlyPlanningTest {
    private val today = LocalDate.of(2026, 12, 16)
    private fun settings() = PlanningState(balanceCents = 100000, balanceDate = LocalDate.of(2026, 11, 30), safetyReserve = 20000)
    private fun row(id: Long, cents: Long, date: LocalDate = today, kind: DocumentKind = DocumentKind.NUBANK_ACCOUNT, description: String = "Transferência", reference: LocalDate? = null) =
        ReviewMovement(id, ImportedRow(kind, date, description, cents, statement = reference), "a · arquivo", "PENDING", "", "", 0, 0)
    private fun expense(id: String, cents: Long, due: LocalDate, income: Boolean = false, monthly: Boolean = false) = PlannedExpense(id, id, cents, due, if (monthly) ExpenseFrequency.MONTHLY else ExpenseFrequency.ONCE, "Sem categoria", income = income)
    @Test fun bankOnlyBalanceRealizedTotalsAndContinuousReserve() {
        val rows = listOf(row(1, 50000), row(2, -10000), row(3, 99000, kind = DocumentKind.FLASH), row(4, 900, date = today.plusDays(1)), row(5, 100, date = LocalDate.of(2026, 11, 30)))
        val view = MonthlyPlanning.view(settings(), LedgerSnapshot(), rows, today)
        assertEquals(140000L, view.balance)
        assertEquals(50000L, view.months.first().actualIn)
        assertEquals(10000L, view.months.first().actualOut)
        assertEquals(6, view.months.size)
        assertTrue(view.months.all { it.closing == 140000L && it.spendable == 120000L })
        assertEquals(YearMonth.of(2027, 5), view.months.last().month)
    }
    @Test fun overdueCashFlowsCarryOnlyOnceAndReceivablesAreNotCash() {
        val p = settings().copy(expenses = listOf(expense("salary", 500000, today.plusDays(1), true, true), expense("bill", 10000, today.minusMonths(1))))
        val ledger = FinanceLedger.replay(listOf(LedgerAction.Debt("d", 1, DebtDirection.RECEIVE, "Pessoa", 30000, today.minusDays(2))))
        val view = MonthlyPlanning.view(p, ledger, emptyList(), today)
        assertEquals(100000L, view.balance)
        assertEquals(620000L, view.months[0].closing)
        assertEquals(1120000L, view.months[1].closing)
        assertEquals(600000L, view.months[0].spendable)
    }
    @Test fun matchingActualDifferentIncomeOrExpenseRemovesForecast() {
        listOf(true, false).forEach { income ->
            val e = expense("e", 10000, today, income)
            val p = settings().copy(expenses = listOf(e))
            val ledger = FinanceLedger.replay(listOf(LedgerAction.Planning(p), LedgerAction.ForecastMatch("e", today, 1)))
            val view = MonthlyPlanning.view(p, ledger, listOf(row(1, if (income) 8000 else -8000)), today)
            assertTrue(view.pending.isEmpty())
            assertEquals(if (income) 108000L else 92000L, view.months[0].closing)
        }
    }
    @Test fun cancellationRescheduleAndMonthlyEndPreserveOtherOccurrences() {
        val first = LocalDate.of(2026, 12, 31)
        val e = expense("e", 1000, first, monthly = true).copy(endDate = LocalDate.of(2027, 3, 31), cancelledDates = setOf(first.toString()), confirmedDates = mapOf("2027-01-31" to LocalDate.of(2027, 2, 2)))
        val occurrences = MonthlyPlanning.occurrences(e, LocalDate.of(2027, 5, 31))
        assertEquals(listOf(LocalDate.of(2027, 2, 2), LocalDate.of(2027, 2, 28), LocalDate.of(2027, 3, 31)), occurrences.map { it.due })
        PlanningRules.validate(settings().copy(expenses = listOf(e)), settings())
    }
    @Test fun unassignedInstallmentsProjectThenUniqueImportsReplaceWithoutDuplication() {
        val first = row(1, 10000, kind = DocumentKind.NUBANK_CARD, description = "Loja 3/5", reference = LocalDate.of(2026, 12, 1))
        val next = row(2, 10000, kind = DocumentKind.NUBANK_CARD, description = "Loja 4/5", reference = LocalDate.of(2027, 1, 1))
        val before = MonthlyPlanning.view(settings(), LedgerSnapshot(), listOf(first, next), today)
        assertEquals(listOf(10000L, 10000L, 10000L), before.months.take(3).map { it.pendingOut })
        val parts = InvoiceSchedule.parts(first.row, 3, 5, 1)
        val plan = PurchasePlan("p", "Loja", "Sem categoria", parts, mapOf(0L to List(5) { 4000L }, 1L to List(5) { 6000L }), setOf(3,4,5), parts[2].due)
        val initial = FinanceLedger.replay(listOf(LedgerAction.Purchase(plan)))
        val link = AutomaticInstallments.links(initial, listOf(first, next)).single()
        val ledger = FinanceLedger.apply(initial, link)
        assertTrue(AutomaticInstallments.links(ledger, listOf(first, next)).isEmpty())
        val view = MonthlyPlanning.view(settings(), ledger, listOf(first, next), today)
        assertEquals(listOf(10000L, 10000L, 10000L), view.months.take(3).map { it.pendingOut })
        assertEquals(listOf(6000L, 6000L, 6000L), view.months.take(3).map { it.pendingIn })
        assertEquals(initial.debts, ledger.debts)
        assertTrue(AutomaticInstallments.links(initial, listOf(first, next, next.copy(id = 3))).isEmpty())
    }
    @Test fun cardPaymentSettlesInvoiceButNotFamilyDebt() {
        val first = row(1, 10000, kind = DocumentKind.NUBANK_CARD, reference = LocalDate.of(2026, 12, 1))
        val paid = row(2, -10000, kind = DocumentKind.NUBANK_CARD, description = "Pagamento recebido", reference = LocalDate.of(2026, 12, 1)).copy(pairedMovementId = 3)
        val bank = row(3, -10000, description = "Pagamento de fatura").copy(pairedMovementId = 2)
        val ledger = FinanceLedger.replay(listOf(LedgerAction.Debt("d", 1, DebtDirection.RECEIVE, "Pessoa", 5000, today)))
        val view = MonthlyPlanning.view(settings(), ledger, listOf(first, paid, bank), today)
        assertEquals(90000L, view.balance)
        assertEquals(0L, view.months.first().pendingOut)
        assertEquals(5000L, view.months.first().pendingIn)
        assertEquals(95000L, view.months.first().closing)
    }
    @Test fun paymentFromFollowingStatementNeedsExplicitInvoiceTarget() {
        val charge = row(1, 10000, kind = DocumentKind.NUBANK_CARD, reference = LocalDate.of(2026, 12, 1))
        val paid = row(2, -10000, kind = DocumentKind.NUBANK_CARD, description = "Pagamento recebido", reference = LocalDate.of(2027, 1, 1)).copy(pairedMovementId = 3)
        val bank = row(3, -10000, description = "Pagamento de fatura").copy(pairedMovementId = 2)
        val rows = listOf(charge, paid, bank)
        assertNull(MonthlyPlanning.view(settings(), LedgerSnapshot(), rows, today).months[0].closing)
        val ledger = FinanceLedger.replay(listOf(LedgerAction.InvoicePaid(LocalDate.of(2026, 12, 1), 3, 2)))
        assertEquals(90000L, MonthlyPlanning.view(settings(), ledger, rows, today).months[0].closing)
    }

    @Test fun missingBalanceAndConflictsNeverProduceConfidentTotals() {
        assertNull(MonthlyPlanning.view(PlanningState(), LedgerSnapshot(), emptyList(), today).balance)
        val bad = row(1, 100).copy(status = "CONFLICT")
        assertNull(MonthlyPlanning.view(settings(), LedgerSnapshot(), listOf(bad), today).months.first().closing)
    }
    @Test fun negativeSpendableStaysNegative() {
        val p = settings().copy(expenses = listOf(expense("bill", 200000, today)))
        assertEquals(-120000L, MonthlyPlanning.view(p, LedgerSnapshot(), emptyList(), today).months.first().spendable)
    }
}
