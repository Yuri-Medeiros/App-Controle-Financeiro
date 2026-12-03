package br.com.yurimedeiros.meufinanceiro.planning

import br.com.yurimedeiros.meufinanceiro.assets.*
import br.com.yurimedeiros.meufinanceiro.domain.ReserveLocation
import br.com.yurimedeiros.meufinanceiro.importing.DocumentKind
import br.com.yurimedeiros.meufinanceiro.importing.ImportedRow
import br.com.yurimedeiros.meufinanceiro.importing.ReviewMovement
import br.com.yurimedeiros.meufinanceiro.ledger.*
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.*
import org.junit.Test

class AccountOverviewTest {
    private fun d(text: String) = LocalDate.parse(text)
    private val december = YearMonth.of(2026, 12)
    private val plan = PlanningState(
        balanceCents = 100_000L, balanceDate = d("2026-11-30"), salaryCents = 200_000L,
        budgets = mapOf("Alimentação" to 50_000L),
        salaryDates = mapOf("2026-11" to d("2026-11-05"), "2026-12" to d("2026-12-07")),
        invoiceDates = mapOf("2026-12" to d("2026-12-08")),
    )
    private fun movement(id: Long, date: String, cents: Long, description: String, category: String = "",
        kind: DocumentKind = DocumentKind.NUBANK_ACCOUNT, status: String = "CONFIRMED",
        statement: String? = null, pair: Long = 0,
    ) = ReviewMovement(id, ImportedRow(kind, d(date), description, cents, statement = statement?.let(::d)),
        "teste", status, category, "", 0, pair)

    @Test fun calendarMonthAndInvoiceChangeWithoutResettingBudgetOnDayOne() {
        val rows = listOf(
            movement(1, "2026-11-28", -5_000, "Mercado", "Alimentação"),
            movement(2, "2026-12-01", -10_000, "Padaria", "Alimentação"),
            movement(3, "2026-12-01", 30_000, "Cartão", kind = DocumentKind.NUBANK_CARD, statement = "2026-12-01"),
        )
        val ledger = LedgerSnapshot(
            planning = plan,
            purchases = listOf(PurchasePlan("c", "Cartão", "Alimentação",
                listOf(SchedulePart(1, d("2026-12-08"), 30_000, 3)), mapOf(0L to listOf(10_000L), 1L to listOf(20_000L)))),
            debts = listOf(DebtBalance("debt", 1, DebtDirection.RECEIVE, "Cartão", d("2026-12-08"), 20_000)),
        )
        val view = AccountOverviewRules.build(ledger, rows, december, d("2026-12-04"))
        assertEquals(90_000L, view.balance)
        assertEquals(d("2026-11-05"), view.budget?.start)
        assertEquals(d("2026-12-07"), view.budget?.next)
        assertEquals(15_000L, view.budget?.spent)
        assertEquals(35_000L, view.budget?.remaining)
        assertEquals(listOf("Alimentação" to 20_000L), view.categories)
        assertEquals(listOf(2L), view.statement.map { it.id })
        assertEquals(30_000L, view.outflows.single().cents)
        assertEquals(d("2026-12-08"), view.outflows.single().date)
        assertEquals(20_000L, view.receivables.single().month)
        assertEquals(90_000L, view.projection?.before)
        assertEquals(290_000L, view.projection?.endOfDay)
    }

    @Test fun salaryNeedsAnExplicitDepositAndBudgetWorksWithoutNextYearCalendar() {
        val disguised = movement(1, "2026-12-07", 200_000, "Pix genérico", "Outros")
        val viaSalary = movement(2, "2026-12-09", 200_000, "Empregador", SalaryCategory)
        val ledger = LedgerSnapshot(planning = plan)
        val late = AccountOverviewRules.build(ledger, listOf(disguised), december, d("2026-12-08"))
        assertEquals(d("2026-11-05"), late.budget?.start)
        assertNull(late.budget?.next)
        assertNull(late.safeToSpend)
        assertTrue(late.projection?.waitingForDeposit == true)
        assertEquals(200_000L, late.expectedSalary)
        val posted = AccountOverviewRules.build(ledger, listOf(disguised, viaSalary), december, d("2026-12-09"))
        assertEquals(d("2026-12-09"), posted.budget?.start)
        assertNull(posted.budget?.next)
        assertEquals(0L, posted.expectedSalary)
        assertEquals(500_000L, posted.balance)
    }

    @Test fun knownPaymentsForecastMatchesAndAssetTransfersDoNotDuplicateSpending() {
        val bankPayment = movement(1, "2026-12-03", -20_000, "Pagamento de fatura", status = "PAYMENT", pair = 3)
        val charge = movement(2, "2026-11-28", 20_000, "Compra", kind = DocumentKind.NUBANK_CARD, statement = "2026-12-01")
        val cardPayment = movement(3, "2026-12-03", -20_000, "Pagamento recebido",
            kind = DocumentKind.NUBANK_CARD, status = "PAYMENT", statement = "2026-12-01", pair = 1)
        val asset = movement(4, "2026-12-03", -10_000, "Aporte", status = "ASSET_TRANSFER")
        val matched = movement(5, "2026-12-03", -4_000, "Mercado", "Alimentação")
        val expense = PlannedExpense("one", "Mercado", 5_000, d("2026-12-03"), ExpenseFrequency.ONCE, "Alimentação")
        val reservation = ReserveChange("res", "Reserva", 3_000, ReserveLocation.BANK, d("2026-12-02"))
        val transfer = AssetChange.Transfer("fund", 4, AssetTransferKind.CONTRIBUTION, 10_000, 100, 0, d("2026-12-03"), false)
        val ledger = LedgerSnapshot(
            planning = plan.copy(expenses = listOf(expense), reserves = listOf(reservation)),
            actions = listOf(LedgerAction.ForecastMatch("one", d("2026-12-03"), 5)),
            assets = AssetBook(history = listOf(transfer)),
        )
        val view = AccountOverviewRules.build(ledger, listOf(bankPayment, charge, cardPayment, asset, matched), december, d("2026-12-04"))
        assertEquals(66_000L, view.balance)
        assertTrue(view.outflows.isEmpty())
        assertEquals(4_000L, view.spending.single().cents)
        assertEquals(9_900L, view.invested.single().cents)
        assertEquals(3_000L, view.saved.single().cents)
    }

    @Test fun outflowOnPaydayOnlyAffectsEndOfDayAndConflictsAreNotPresentedAsCertain() {
        val expense = PlannedExpense("one", "Conta", 12_000, d("2026-12-07"), ExpenseFrequency.ONCE, "Moradia")
        val ledger = LedgerSnapshot(planning = plan.copy(expenses = listOf(expense)))
        val view = AccountOverviewRules.build(ledger, emptyList(), december, d("2026-12-04"))
        assertEquals(100_000L, view.projection?.before)
        assertEquals(288_000L, view.projection?.endOfDay)
        val unresolved = movement(1, "2026-12-03", -7_000, "Pagamento de fatura", status = "PAYMENT_PENDING")
        val card = movement(2, "2026-12-01", 7_000, "Compra", kind = DocumentKind.NUBANK_CARD, statement = "2026-12-01")
        val partial = AccountOverviewRules.build(ledger, listOf(unresolved, card), december, d("2026-12-04"))
        assertTrue(partial.forecastIncomplete)
        assertEquals(listOf("Conta"), partial.outflows.map { it.title })
    }
}
