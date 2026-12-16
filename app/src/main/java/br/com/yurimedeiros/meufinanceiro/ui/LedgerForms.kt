package br.com.yurimedeiros.meufinanceiro.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import br.com.yurimedeiros.meufinanceiro.importing.*
import br.com.yurimedeiros.meufinanceiro.ledger.*
import br.com.yurimedeiros.meufinanceiro.planning.BankCalendar
import br.com.yurimedeiros.meufinanceiro.domain.PurchaseSplit
import java.math.BigDecimal
import java.text.NumberFormat
import java.time.LocalDate
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

internal fun ledgerMoney(cents: Long): String = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("pt-BR")).format(BigDecimal.valueOf(cents, 2))
private fun editMoney(cents: Long) = BigDecimal.valueOf(cents, 2).toPlainString().replace('.', ',')
internal fun personLabel(state: FinanceUiState, id: Long) = if (id == 0L) "Eu" else state.people.firstOrNull { it.id == id }?.name ?: "Pessoa não encontrada"

@Composable
internal fun LedgerField(label: String, value: String, change: (String) -> Unit) {
    OutlinedTextField(value, change, label = { Text(label) }, modifier = Modifier.fillMaxWidth(), shape = FinanceInputShape, singleLine = true)
}

@Composable
internal fun LedgerChoice(label: String, value: String, options: List<Pair<String, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth(), shape = FinanceInputShape) { Text("$label: $value") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (text, action) -> DropdownMenuItem(text = { Text(text) }, onClick = { action(); open = false }) }
        }
    }
}

@Composable
internal fun LedgerDialog(
    title: String, state: FinanceUiState, close: () -> Unit,
    confirmLabel: String = "Confirmar", confirm: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!state.syncing) close() }, title = { Text(title) },
        text = { Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            content()
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        } },
        confirmButton = { if (confirm != null) Button(onClick = confirm, enabled = !state.syncing) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = close, enabled = !state.syncing) { Text(if (confirm == null) "Fechar" else "Cancelar") } },
    )
}

@Composable
internal fun PurchaseDialog(movement: ReviewMovement, state: FinanceUiState, model: FinanceViewModel, close: () -> Unit) {
    val schedule = remember(movement.id) { runCatching { ImportedInstallments.schedule(movement.row.description) }.getOrNull() }
    var title by remember { mutableStateOf(movement.friendlyName.ifBlank { movement.row.description }) }
    var participants by remember { mutableStateOf(listOf(0L)) }
    var split by remember { mutableIntStateOf(0) }
    val values = remember { mutableStateMapOf<Long, String>() }
    var error by remember { mutableStateOf<String?>(null) }
    val id = remember { UUID.randomUUID().toString() }
    val options = ImportedInstallments.options(state.ledger, movement, state.movements)
    LedgerDialog("Dividir compra", state, close, confirmLabel = "Salvar divisão", confirm = {
        try {
            require(schedule != null) { "Numeração de parcelas inválida na origem." }
            require(options.isEmpty()) { "Há uma parcela prevista: confira os vínculos abaixo antes de cadastrar outra compra." }
            require(title.isNotBlank() && participants.isNotEmpty())
            val amounts = when (split) {
                0 -> PurchaseSplit.equally(movement.row.cents, participants.size)
                1 -> PurchaseSplit.byPercentages(movement.row.cents, participants.map { BigDecimal(values[it].orEmpty().replace(',', '.')) })
                else -> participants.map { FinanceLedger.money(values[it].orEmpty()) }.also { require(it.fold(0L, Math::addExact) == movement.row.cents) }
            }
            val parts = InvoiceSchedule.parts(movement.row, schedule.number, schedule.count, movement.id, state.ledger.planning.invoiceDates)
            val plan = PurchasePlan(id, title.trim(), "Sem categoria", parts,
                participants.mapIndexed { i, person -> person to List(schedule.count) { amounts[i] } }.toMap(),
                (schedule.number..schedule.count).toSet(), parts[schedule.number - 1].due)
            model.saveLedger(LedgerAction.Purchase(plan), close)
        } catch (e: Exception) { error = e.message ?: "Revise a divisão. Percentuais somam 100; valores somam a parcela." }
    }) {
        LedgerField("Descrição", title) { title = it }
        Text("${ledgerMoney(movement.row.cents)} · parcela ${schedule?.number ?: "?"}/${schedule?.count ?: "?"}")
        Text("As próximas parcelas repetem esta divisão. Parcelas anteriores não geram novas dívidas. A fatura inteira continua sua obrigação com o banco.", style = MaterialTheme.typography.bodySmall)
        LedgerChoice("Adicionar pessoa", "Escolher", (listOf(0L) + state.people.map { it.id }).filter { it !in participants }.map { person -> personLabel(state, person) to { participants = participants + person } })
        participants.forEach { person -> Row {
            Text(personLabel(state, person), Modifier.weight(1f))
            TextButton(onClick = { if (participants.size > 1) participants = participants - person }) { Text("Remover") }
        } }
        Text("Cadastre outras pessoas na aba Pessoas.", style = MaterialTheme.typography.bodySmall)
        LedgerChoice("Divisão", listOf("Igual", "Percentuais", "Valores")[split], listOf("Igual", "Percentuais", "Valores").mapIndexed { i, label -> label to { split = i } })
        if (split != 0) participants.forEach { person -> LedgerField("${personLabel(state, person)} ${if (split == 1) "%" else "R$"}", values[person].orEmpty()) { values[person] = it } }
        options.forEach { (plan, part) ->
            Text("Parcela prevista: ${plan.title} · ${part.number}/${plan.parts.size} · ${ledgerMoney(part.cents)}")
            if (part.cents == movement.row.cents) OutlinedButton(onClick = { model.saveLedger(LedgerAction.Link(plan.id, part.number, movement.id), close) }, enabled = !state.syncing) { Text("Confirmar vínculo com esta parcela") }
            else {
                val ids = plan.shares.keys.toList()
                val divided = PurchaseSplit.proportionally(movement.row.cents, ids.map { plan.shares.getValue(it)[part.number - 1] })
                Text("Valor importado diferente. Confira a nova divisão proporcional:", color = MaterialTheme.colorScheme.error)
                ids.forEachIndexed { i, person -> Text("${personLabel(state, person)} · ${ledgerMoney(divided[i])}") }
                OutlinedButton(onClick = { model.saveLedger(InvoiceSchedule.linkAction(state.ledger, plan.id, part.number, movement, ids.mapIndexed { i, person -> person to divided[i] }.toMap()), close) }, enabled = !state.syncing) { Text("Confirmar novo valor e vínculo") }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
internal fun PaymentDialog(personId: Long, direction: DebtDirection, state: FinanceUiState, model: FinanceViewModel, close: () -> Unit, initialMovement: Long = 0) {
    var movementId by remember { mutableLongStateOf(initialMovement) }
    val allocations = remember { mutableStateMapOf<String, String>() }
    val debts = state.ledger.debts.filter { it.personId == personId && it.direction == direction && it.remaining > 0 }.sortedBy { it.due }
    val sources = state.movements.filter { it.row.kind == DocumentKind.NUBANK_ACCOUNT && it.id !in state.ledger.usedMovementIds && it.status !in setOf("CONFLICT", "IGNORED") && !PaymentMatching.isPayment(it.row) && if (direction == DebtDirection.RECEIVE) it.row.cents > 0 else it.row.cents < 0 }
    val source = sources.firstOrNull { it.id == movementId }
    LaunchedEffect(movementId) {
        allocations.clear()
        var remaining = source?.row?.cents?.let(::abs) ?: 0L
        debts.forEach { d -> val amount = minOf(remaining, d.remaining); if (amount > 0) allocations[d.id] = editMoney(amount); remaining -= amount }
    }
    var localError by remember { mutableStateOf<String?>(null) }
    LedgerDialog(if (direction == DebtDirection.RECEIVE) "Registrar recebimento" else "Registrar pagamento", state, close, confirm = {
        try {
            require(source != null) { "Selecione a transferência." }
            val choices = allocations.filterValues { it.isNotBlank() }.mapValues { FinanceLedger.money(it.value) }.filterValues { it > 0 }
            require(choices.values.sum() == abs(source.row.cents)) { "Distribua exatamente ${ledgerMoney(abs(source.row.cents))}." }
            model.saveLedger(LedgerAction.Payment(personId, direction, source.id, source.row.date, choices), close)
        } catch (e: Exception) { localError = e.message ?: "Revise os valores." }
    }) {
        Text(personLabel(state, personId))
        LedgerChoice("Transferência", source?.let { "${it.row.date} · ${ledgerMoney(abs(it.row.cents))}" } ?: "Escolher", sources.map { m -> "${m.row.date} · ${ledgerMoney(abs(m.row.cents))} · ${m.friendlyName.ifBlank { m.row.description }}" to { movementId = m.id } })
        Text("Sugestão: dívidas mais antigas primeiro. Confira e ajuste antes de confirmar. Receber e pagar são controles separados.", style = MaterialTheme.typography.bodySmall)
        if (debts.isEmpty()) Text("Nenhuma dívida em aberto nesta direção.")
        debts.forEach { d -> LedgerField("${d.title} · aberto ${ledgerMoney(d.remaining)}", allocations[d.id].orEmpty()) { allocations[d.id] = it } }
        localError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
internal fun ManualDebtDialog(personId: Long, state: FinanceUiState, model: FinanceViewModel, close: () -> Unit) {
    var title by remember { mutableStateOf("") }; var amount by remember { mutableStateOf("") }
    var due by remember { mutableStateOf(LocalDate.now().withDayOfMonth(8).let { if (it < LocalDate.now()) it.plusMonths(1) else it }.let { BankCalendar.propose(it) }.toString()) }
    var direction by remember { mutableStateOf(DebtDirection.RECEIVE) }; var error by remember { mutableStateOf<String?>(null) }
    val id = remember { UUID.randomUUID().toString() }
    LedgerDialog("Nova dívida", state, close, confirm = {
        try { model.saveLedger(LedgerAction.Debt(id, personId, direction, title.trim(), FinanceLedger.money(amount), LocalDate.parse(due)), close) }
        catch (_: Exception) { error = "Revise descrição, valor e vencimento." }
    }) {
        Text(personLabel(state, personId))
        LedgerChoice("Direção", if (direction == DebtDirection.RECEIVE) "A receber" else "Eu devo", DebtDirection.entries.map { d -> (if (d == DebtDirection.RECEIVE) "A receber" else "Eu devo") to { direction = d } })
        LedgerField("Origem / descrição", title) { title = it }; LedgerField("Valor R$", amount) { amount = it }
        LedgerField("Vencimento AAAA-MM-DD", due) { due = it }
        Text("Confirme a data, inclusive ajustes por dia útil. Não há juros nem compensação automática.", style = MaterialTheme.typography.bodySmall)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
internal fun RefundDialog(movement: ReviewMovement, state: FinanceUiState, model: FinanceViewModel, close: () -> Unit) {
    var purchaseId by remember { mutableStateOf("") }
    val credits = remember { mutableStateMapOf<String, String>() }
    val selectedParts = remember { mutableStateListOf<Int>() }
    var error by remember { mutableStateOf<String?>(null) }
    val p = state.ledger.purchases.firstOrNull { it.id == purchaseId }
    LedgerDialog("Revisar estorno", state, close, confirm = {
        try {
            require(p != null) { "Escolha a compra original." }
            val amounts = credits.filterValues { it.isNotBlank() }.mapValues { FinanceLedger.money(it.value) }.filterValues { it > 0 }
            require(amounts.values.sum() == abs(movement.row.cents)) { "A distribuição precisa somar ${ledgerMoney(abs(movement.row.cents))}." }
            require(amounts.keys.all { key -> selectedParts.any { key.startsWith("${p.id}:$it:") } }) { "Selecione as parcelas afetadas." }
            model.saveLedger(LedgerAction.Refund(p.id, movement.id, movement.row.date, amounts), close)
        } catch (e: Exception) { error = e.message ?: "Revise os valores do estorno." }
    }) {
        Text("Crédito: ${ledgerMoney(abs(movement.row.cents))}")
        LedgerChoice("Compra original", p?.title ?: "Escolher", state.ledger.purchases.map { plan -> plan.title to { purchaseId = plan.id; credits.clear(); selectedParts.clear() } })
        Text("Selecione expressamente as parcelas afetadas. As próximas parcelas não são canceladas automaticamente.", style = MaterialTheme.typography.bodySmall)
        p?.parts?.forEach { part ->
            OutlinedButton(onClick = { if (part.number in selectedParts) { selectedParts.remove(part.number); p.shares.keys.forEach { credits.remove("${p.id}:${part.number}:$it") } } else selectedParts.add(part.number) }) {
                Text("${if (part.number in selectedParts) "✓ " else ""}${part.number}/${p.parts.size} · ${part.due}")
            }
            if (part.number in selectedParts) p.shares.forEach { (person, amounts) ->
                val id = "${p.id}:${part.number}:$person"
                val refunded = state.ledger.actions.filterIsInstance<LedgerAction.Refund>().sumOf { it.credits[id] ?: 0 }
                if (amounts[part.number - 1] > refunded) LedgerField("${personLabel(state, person)} · limite ${ledgerMoney(amounts[part.number - 1] - refunded)}", credits[id].orEmpty()) { credits[id] = it }
            }
        }
        if (p != null && selectedParts.isNotEmpty()) OutlinedButton(onClick = {
            try {
                val suggestion = FinanceLedger.suggestRefund(state.ledger, p.id, selectedParts.toSet(), abs(movement.row.cents))
                credits.clear(); suggestion.forEach { (id, cents) -> credits[id] = editMoney(cents) }
                error = null
            } catch (e: Exception) { error = e.message ?: "Revise as parcelas selecionadas." }
        }) { Text("Sugerir divisão proporcional") }
        Text("Pagamentos anteriores são preservados. Se uma parte registrada já foi paga, o valor a devolver aparece separado em Pessoas. Partes históricas sem conciliação não presumem pagamentos: confirme eventuais valores a devolver por dívida identificada.", style = MaterialTheme.typography.bodySmall)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
internal fun MovementFinanceDialog(movement: ReviewMovement, state: FinanceUiState, model: FinanceViewModel, close: () -> Unit) {
    var step by remember { mutableStateOf("") }
    var person by remember { mutableLongStateOf(0) }
    var creditReason by remember { mutableStateOf("") }
    val row = movement.row
    when (step) {
        "purchase" -> PurchaseDialog(movement, state, model, close)
        "refund" -> RefundDialog(movement, state, model, close)
        "other-credit" -> LedgerDialog("Outro crédito da fatura", state, close, confirm = { model.saveLedger(LedgerAction.CardCredit(movement.id, creditReason.trim()), close) }) {
            Text("${row.description} · ${ledgerMoney(-row.cents)}")
            LedgerField("Natureza / motivo", creditReason) { creditReason = it }
            Text("Não será tratado como estorno de compra nem alterará dívidas de familiares.", style = MaterialTheme.typography.bodySmall)
        }
        "payment" -> PaymentDialog(person, if (row.cents > 0) DebtDirection.RECEIVE else DebtDirection.PAY, state, model, close, movement.id)
        else -> LedgerDialog("Detalhes da movimentação", state, close) {
            Text(movement.friendlyName.ifBlank { row.description })
            Text("${row.date} · ${ledgerMoney(row.cents)}")
            Text("Original: ${row.description}", style = MaterialTheme.typography.bodySmall)
            val plan = state.ledger.purchases.firstOrNull { p -> p.parts.any { it.movementId == movement.id } }
            when {
                plan != null -> {
                    Text("Compra vinculada · ${plan.parts.size} parcela(s)")
                    plan.shares.forEach { (id, values) -> Text("${personLabel(state, id)} · ${ledgerMoney(values.sum())}") }
                    Text("As parcelas seguintes devem ser vinculadas ao importar a próxima fatura.", style = MaterialTheme.typography.bodySmall)
                }
                movement.id in state.ledger.usedMovementIds -> Text("Movimentação já vinculada ao histórico financeiro.")
                movement.status == "CONFLICT" -> {
                    Text("Esta versão diverge do histórico. Desconsiderar não apaga o arquivo nem o registro original. Manter como distinta acrescenta uma operação separada; confirme apenas se ela realmente ocorreu.")
                    OutlinedButton(onClick = { model.saveLedger(LedgerAction.ResolveConflict(movement.id, false), close) }, enabled = !state.syncing) { Text("Desconsiderar esta versão") }
                    OutlinedButton(onClick = { model.saveLedger(LedgerAction.ResolveConflict(movement.id, true), close) }, enabled = !state.syncing) { Text("Manter como operação distinta") }
                }
                movement.status == "IGNORED" -> Text("Versão desconsiderada nos cálculos; registro original preservado para auditoria.")
                row.kind == DocumentKind.NUBANK_CARD && row.cents > 0 -> Button(onClick = { step = "purchase" }) { Text("Responsáveis e parcelas") }
                row.kind == DocumentKind.NUBANK_CARD && row.cents < 0 && !PaymentMatching.isPayment(row) -> {
                    Button(onClick = { step = "refund" }) { Text("Vincular estorno") }
                    OutlinedButton(onClick = { step = "other-credit" }) { Text("Outro crédito da fatura") }
                }
                row.kind == DocumentKind.NUBANK_ACCOUNT && !PaymentMatching.isPayment(row) -> {
                    val identity = CounterpartySuggestion.identify(row)
                    val suggested = state.people.firstOrNull { br.com.yurimedeiros.meufinanceiro.people.PersonNames.key(it.name) == br.com.yurimedeiros.meufinanceiro.people.PersonNames.key(identity.displayName) }
                    suggested?.let { TextButton(onClick = { person = it.id }) { Text("Possível responsável: ${it.name}") } }
                    LedgerChoice("Responsável", if (person == 0L) "Escolher" else personLabel(state, person), state.people.map { p -> p.name to { person = p.id } })
                    Button(onClick = { step = "payment" }, enabled = person > 0) { Text(if (row.cents > 0) "Abater dívidas a receber" else "Abater valores que devo") }
                }
            }
            if (PaymentMatching.isPayment(row) && movement.id !in state.ledger.usedMovementIds) {
                Text("Escolha a contrapartida de mesma quantia. Datas diferentes exigem esta confirmação manual.", style = MaterialTheme.typography.bodySmall)
                var reference by remember(movement.id) { mutableStateOf(java.time.YearMonth.from(row.date)) }
                val references = (state.movements.mapNotNull { it.row.statement?.let(java.time.YearMonth::from) } + reference).distinct().sorted()
                LedgerChoice("Fatura que este pagamento quita", reference.toString(), references.map { month -> month.toString() to { reference = month } })
                Text("A referência do arquivo pode ser diferente da fatura paga. Confira o mês antes de confirmar.")
                val candidates = state.movements.filter { it.id != movement.id && it.id !in state.ledger.usedMovementIds && it.status in setOf("PAYMENT_PENDING", "PAYMENT") && it.row.kind != row.kind && it.row.cents == row.cents && PaymentMatching.isPayment(it.row) && (it.pairedMovementId == 0L || it.pairedMovementId == movement.id) }
                if (candidates.isEmpty()) Text("Sem contrapartida disponível no extrato.")
                candidates.forEach { other -> Button(onClick = {
                    val account = if (row.kind == DocumentKind.NUBANK_ACCOUNT) movement else other
                    val card = if (row.kind == DocumentKind.NUBANK_CARD) movement else other
                    model.saveLedger(LedgerAction.InvoicePaid(reference.atDay(1), account.id, card.id), close)
                }, enabled = !state.syncing) { Text("Conciliar com ${other.row.date} · ${ledgerMoney(abs(other.row.cents))}") } }
            }
        }
    }
}
