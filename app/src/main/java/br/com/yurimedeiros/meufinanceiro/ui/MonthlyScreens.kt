package br.com.yurimedeiros.meufinanceiro.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import br.com.yurimedeiros.meufinanceiro.importing.*
import br.com.yurimedeiros.meufinanceiro.ledger.*
import br.com.yurimedeiros.meufinanceiro.planning.*
import java.math.BigDecimal
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

private fun inputAmount(value: Long?) = value?.let { BigDecimal.valueOf(it, 2).toPlainString().replace('.', ',') }.orEmpty()
private fun dateLabel(date: LocalDate) = date.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))
private fun monthLabel(month: YearMonth) = month.format(DateTimeFormatter.ofPattern("MMMM/yyyy", Locale.forLanguageTag("pt-BR")))

@Composable
internal fun MonthlyOverviewScreen(state: FinanceUiState, onMovements: () -> Unit, onPlanning: () -> Unit) {
    val today = LocalDate.now()
    val p = state.ledger.planning
    val view = MonthlyPlanning.view(p, state.ledger, state.movements, today)
    var selected by remember { mutableIntStateOf(0) }
    var hidden by remember { mutableStateOf(false) }
    fun money(value: Long?) = if (hidden) "••••" else value?.let(::ledgerMoney) ?: "—"
    val current = view.months[selected]
    GlassPanel(highlighted = true) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Saldo em conta")
            TextButton(onClick = { hidden = !hidden }) { Text(if (hidden) "Mostrar" else "Ocultar") }
        }
        Text(money(view.balance), style = MaterialTheme.typography.headlineLarge)
        Text(if (p.lastImportAt == 0L) "Atualização pelo Gmail ainda não concluída." else "Última atualização: " + Instant.ofEpochMilli(p.lastImportAt).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")), style = MaterialTheme.typography.bodySmall)
        Text("Saldo calculado pelos extratos importados; não é uma consulta bancária em tempo real.", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onPlanning) { Text("Configurar saldo e reserva") }
    }
    view.warnings.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
    LedgerChoice("Mês", monthLabel(current.month), view.months.mapIndexed { i, m -> monthLabel(m.month) to { selected = i } })
    GlassPanel {
        Text("Realizado no mês", style = MaterialTheme.typography.titleMedium)
        Text("Entradas · ${money(current.actualIn)}", color = IncomeColor)
        Text("Saídas · ${money(current.actualOut)}", color = ExpenseColor)
        Text("Inclui pagamentos de fatura e recebimentos de terceiros efetivamente registrados na conta.", style = MaterialTheme.typography.bodySmall)
    }
    GlassPanel(highlighted = true) {
        Text("Quanto ainda pode gastar", style = MaterialTheme.typography.titleMedium)
        Text(money(current.spendable), style = MaterialTheme.typography.headlineMedium, color = if ((current.spendable ?: 0) < 0) ExpenseColor else IncomeColor)
        Text("Saldo previsto − reserva de ${money(p.safetyReserve)}. Depende das entradas previstas, inclusive recebimentos de terceiros.", style = MaterialTheme.typography.bodySmall)
        Text("A receber · ${money(current.pendingIn)}")
        Text("A pagar · ${money(current.pendingOut)}")
        Text("Saldo previsto no fim do mês · ${money(current.closing)}")
        if (selected == 0) Text("Pendências vencidas estão incluídas neste mês.", style = MaterialTheme.typography.bodySmall)
    }
    GlassPanel {
        Text("Próximos seis meses", style = MaterialTheme.typography.titleMedium)
        view.months.forEach { Text("${monthLabel(it.month)} · ${money(it.closing)}") }
        Text("A sobra segue para o mês seguinte. A reserva é mantida uma única vez, sem desconto acumulado.", style = MaterialTheme.typography.bodySmall)
    }
    OutlinedButton(onClick = onMovements, modifier = Modifier.fillMaxWidth()) { Text("Ver extrato e faturas") }
    OutlinedButton(onClick = onPlanning, modifier = Modifier.fillMaxWidth()) { Text("Ver previsões e atrasos") }
}

@Composable
internal fun MonthlyMovementsScreen(state: FinanceUiState, model: FinanceViewModel) {
    var month by remember { mutableStateOf(YearMonth.now()) }
    var card by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<ReviewMovement?>(null) }
    val rows = state.movements.filter { it.row.kind == if (card) DocumentKind.NUBANK_CARD else DocumentKind.NUBANK_ACCOUNT }
        .filter { YearMonth.from(if (card) it.row.statement ?: it.row.date else it.row.date) == month }
        .sortedWith(compareByDescending<ReviewMovement> { it.row.date }.thenByDescending { it.id })
    var limit by remember(month, card) { mutableIntStateOf(40) }
    PillTabs(listOf("Conta", "Cartão"), if (card) 1 else 0) { card = it == 1 }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { month = month.minusMonths(1) }) { Text("Anterior") }
        Text(monthLabel(month))
        TextButton(onClick = { month = month.plusMonths(1) }) { Text("Próximo") }
    }
    if (card) {
        Text("Fecha dia 1 · vence ${dateLabel(InvoiceDueCalendar.due(month))}")
        Text("Compras sem divisão ficam A revisar. O valor integral já compõe a obrigação da fatura.", style = MaterialTheme.typography.bodySmall)
    }
    if (rows.isEmpty()) Text("Nenhum lançamento importado neste mês. Use Atualizar pelo Gmail.")
    rows.take(limit).forEach { m -> GlassPanel {
        Text(m.friendlyName.ifBlank { m.row.description }, style = MaterialTheme.typography.titleSmall)
        Text("${dateLabel(m.row.date)} · ${ledgerMoney(m.row.cents)}")
        Text(when {
            m.status == "CONFLICT" -> "Divergência: revisar"
            m.status == "IGNORED" -> "Desconsiderado"
            card && m.row.cents > 0 && m.id !in state.ledger.usedMovementIds -> "A revisar · definir responsáveis"
            else -> m.origin
        }, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { selected = m }) { Text(if (card && m.row.cents > 0 && m.id !in state.ledger.usedMovementIds && m.status != "CONFLICT") "Dividir compra" else "Detalhes / conciliar") }
    } }
    if (rows.size > limit) TextButton(onClick = { limit += 40 }) { Text("Mostrar mais") }
    if (card) {
        val automatic = AutomaticInstallments.forecasts(state.ledger, state.movements)[month].orEmpty()
        val modeled = state.ledger.purchases.flatMap { p ->
            val first = p.parts.filter { it.movementId > 0 }.minOfOrNull { it.number } ?: 1
            p.parts.filter { it.movementId == 0L && it.number >= first && YearMonth.from(it.due) == month }.map { "${p.title} · ${it.number}/${p.parts.size}" to it.cents }
        }
        (automatic.map { it.title to it.cents } + modeled).forEach { (title, cents) -> GlassPanel {
            Text(title); Text("Previsto · ${ledgerMoney(cents)}")
            Text("Será conciliado quando a parcela real for importada.", style = MaterialTheme.typography.bodySmall)
        } }
    }
    selected?.let { m ->
        if (m.row.kind == DocumentKind.NUBANK_CARD && m.row.cents > 0 && m.id !in state.ledger.usedMovementIds && m.status !in setOf("CONFLICT", "IGNORED")) PurchaseDialog(m, state, model) { selected = null }
        else MovementFinanceDialog(m, state, model) { selected = null }
    }
}

@Composable
internal fun MonthlyPlanningScreen(state: FinanceUiState, model: FinanceViewModel) {
    val p = state.ledger.planning
    val today = LocalDate.now()
    val view = MonthlyPlanning.view(p, state.ledger, state.movements, today)
    var dialog by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf<CashForecast?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    OutlinedButton(onClick = { dialog = "settings"; error = null }) { Text("Saldo inicial e reserva") }
    Button(onClick = { dialog = "new"; error = null }) { Text("Adicionar previsão") }
    Text("Cadastre aqui entradas e saídas da conta. Compras no cartão já entram pela fatura; não cadastre a mesma despesa novamente.", style = MaterialTheme.typography.bodySmall)
    if (view.pending.isEmpty()) Text("Nenhuma previsão pendente nos próximos seis meses.")
    var limit by remember { mutableIntStateOf(40) }
    view.pending.take(limit).forEach { item -> GlassPanel {
        Text(item.title, style = MaterialTheme.typography.titleMedium)
        Text("${if (item.income) "A receber" else "A pagar"} · ${ledgerMoney(item.cents)}", color = if (item.income) IncomeColor else ExpenseColor)
        Text("${dateLabel(item.due)}${if (item.due < today) " · Atrasado" else ""}")
        if (item.occurrence != null) TextButton(onClick = { chosen = item; error = null }) { Text("Conciliar, reagendar ou cancelar") }
        else Text(if (item.id.startsWith("invoice:")) "Confira a fatura e os pagamentos em Extrato." else "Recebimento e prazo podem ser ajustados em Pessoas.", style = MaterialTheme.typography.bodySmall)
    } }
    if (view.pending.size > limit) TextButton(onClick = { limit += 40 }) { Text("Mostrar mais") }
    if (dialog == "settings") {
        var balance by remember { mutableStateOf(inputAmount(p.balanceCents)) }
        var date by remember { mutableStateOf((p.balanceDate ?: today.minusDays(1)).toString()) }
        var reserve by remember { mutableStateOf(inputAmount(p.safetyReserve)) }
        LedgerDialog("Saldo inicial e reserva", state, { dialog = "" }, confirmLabel = "Salvar", confirm = {
            try {
                val d = LocalDate.parse(date); require(d <= today)
                val cents = if (balance.trim().startsWith('-')) -FinanceLedger.money(balance.trim().removePrefix("-")) else FinanceLedger.money(balance)
                model.saveLedger(LedgerAction.Planning(p.copy(balanceCents = cents, balanceDate = d, safetyReserve = FinanceLedger.money(reserve)))) { dialog = "" }
            } catch (_: Exception) { error = "Revise valores e data. A data não pode estar no futuro." }
        }) {
            LedgerField("Saldo ao fim da data R$", balance) { balance = it }
            LedgerField("Data AAAA-MM-DD", date) { date = it }
            Text("Somente movimentações posteriores à data alteram esse saldo. Use um dia fechado e importe o período completo.")
            LedgerField("Reserva mínima na conta R$", reserve) { reserve = it }
            Text("Reserva fixa, sem acumular descontos mensais. Não transfere dinheiro.")
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
    if (dialog == "new") {
        var title by remember { mutableStateOf("") }; var amount by remember { mutableStateOf("") }
        var date by remember { mutableStateOf(today.toString()) }; var end by remember { mutableStateOf("") }
        var income by remember { mutableStateOf(false) }; var monthly by remember { mutableStateOf(false) }
        val id = remember { UUID.randomUUID().toString() }
        LedgerDialog("Nova previsão", state, { dialog = "" }, confirmLabel = "Salvar", confirm = {
            try {
                val first = LocalDate.parse(date); val last = end.takeIf { it.isNotBlank() }?.let(LocalDate::parse)
                require(title.isNotBlank() && (last == null || last >= first))
                val expense = PlannedExpense(id, title.trim(), FinanceLedger.money(amount), first, if (monthly) ExpenseFrequency.MONTHLY else ExpenseFrequency.ONCE, "Sem categoria", endDate = last, income = income)
                model.saveLedger(LedgerAction.Planning(p.copy(expenses = p.expenses + expense))) { dialog = "" }
            } catch (_: Exception) { error = "Revise descrição, valor positivo e datas." }
        }) {
            PillTabs(listOf("Saída", "Entrada"), if (income) 1 else 0) { income = it == 1 }
            LedgerField("Descrição", title) { title = it }; LedgerField("Valor R$", amount) { amount = it }
            LedgerField("Data AAAA-MM-DD", date) { date = it }
            Row { Checkbox(monthly, { monthly = it }); Text("Repetir mensalmente") }
            if (monthly) LedgerField("Última data (opcional) AAAA-MM-DD", end) { end = it }
            Text("O lançamento permanece previsto até você confirmar o vínculo com o extrato.")
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
    chosen?.let { item ->
        val occurrence = item.occurrence!!
        var newDate by remember(item.id) { mutableStateOf(item.due.toString()) }
        var movementId by remember(item.id) { mutableLongStateOf(0) }
        val sources = state.movements.filter { it.row.kind == DocumentKind.NUBANK_ACCOUNT && it.status !in setOf("CONFLICT", "IGNORED") && it.id !in state.ledger.usedMovementIds && !PaymentMatching.isPayment(it.row) && if (item.income) it.row.cents > 0 else it.row.cents < 0 }
            .sortedWith(compareBy<ReviewMovement> { kotlin.math.abs(it.row.cents) != item.cents }.thenByDescending { it.row.date })
        fun save(expense: PlannedExpense) { model.saveLedger(LedgerAction.Planning(p.copy(expenses = p.expenses.map { if (it.id == expense.id) expense else it }))) { chosen = null } }
        LedgerDialog(item.title, state, { chosen = null }) {
            Text("Previsto ${ledgerMoney(item.cents)} · ${dateLabel(item.due)}")
            LedgerChoice("Lançamento real", sources.firstOrNull { it.id == movementId }?.let { "${dateLabel(it.row.date)} · ${ledgerMoney(it.row.cents)}" } ?: "Escolher", sources.map { m -> "${dateLabel(m.row.date)} · ${ledgerMoney(m.row.cents)} · ${m.friendlyName.ifBlank { m.row.description }}" to { movementId = m.id } })
            Text("O valor real substitui a previsão, mesmo quando diferente. Confira descrição, valor e data antes de confirmar.")
            Button(onClick = { model.saveLedger(LedgerAction.ForecastMatch(occurrence.expense.id, occurrence.nominal, movementId)) { chosen = null } }, enabled = movementId > 0 && !state.syncing) { Text("Confirmar vínculo") }
            LedgerField("Nova data AAAA-MM-DD", newDate) { newDate = it }
            OutlinedButton(onClick = {
                try { save(occurrence.expense.copy(confirmedDates = occurrence.expense.confirmedDates + (occurrence.nominal.toString() to LocalDate.parse(newDate)))) }
                catch (_: Exception) { error = "Data inválida." }
            }, enabled = !state.syncing) { Text("Reagendar esta ocorrência") }
            OutlinedButton(onClick = { save(occurrence.expense.copy(cancelledDates = occurrence.expense.cancelledDates + occurrence.nominal.toString())) }, enabled = !state.syncing) { Text("Cancelar esta ocorrência") }
            if (occurrence.expense.frequency == ExpenseFrequency.MONTHLY) OutlinedButton(onClick = {
                save(occurrence.expense.copy(active = false, endDate = if (today < occurrence.expense.firstDue) null else today))
            }, enabled = !state.syncing) { Text("Encerrar repetição após hoje") }
            Text("Encerrar preserva pendências já vencidas. Cancelar uma ocorrência preserva seu histórico.", style = MaterialTheme.typography.bodySmall)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}
