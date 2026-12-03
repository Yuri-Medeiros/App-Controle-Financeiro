package br.com.yurimedeiros.meufinanceiro.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import br.com.yurimedeiros.meufinanceiro.planning.AccountAmount
import br.com.yurimedeiros.meufinanceiro.planning.AccountOverviewRules
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

private val accountLocale = Locale.forLanguageTag("pt-BR")
private val shortAccountDate = DateTimeFormatter.ofPattern("dd/MM", accountLocale)
private val fullAccountDate = DateTimeFormatter.ofPattern("dd/MM/uuuu", accountLocale)
private val accountMonth = DateTimeFormatter.ofPattern("MMMM 'de' uuuu", accountLocale)
private enum class AccountDetail(val title: String) {
    SPENDING("Gastos e categorias"), SAVINGS("Reservas e aportes"), FORECAST("Previsão de caixa"), STATEMENT("Extrato da conta"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountOverviewScreen(state: FinanceUiState, onMovements: () -> Unit) {
    val today = LocalDate.now()
    val currentMonth = YearMonth.from(today)
    var monthKey by rememberSaveable { mutableStateOf(currentMonth.toString()) }
    val month = YearMonth.parse(monthKey)
    var visible by rememberSaveable { mutableStateOf(true) }
    var detail by remember { mutableStateOf<AccountDetail?>(null) }
    val interactive = LocalFinanceInteractive.current
    LaunchedEffect(interactive) { if (!interactive) detail = null }
    val view = remember(state.ledger, state.movements, month, today) {
        AccountOverviewRules.build(state.ledger, state.movements, month, today)
    }
    val money: (Long?) -> String = { if (!visible) "••••" else it?.let(::ledgerMoney) ?: "—" }
    val labelMonth = month.format(accountMonth).replaceFirstChar { it.titlecase(accountLocale) }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { monthKey = month.minusMonths(1).toString() }) {
            Text("‹", style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.clearAndSetSemantics { contentDescription = "Mês anterior" })
        }
        Text(labelMonth, Modifier.weight(1f), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        IconButton(enabled = month < currentMonth, onClick = { monthKey = month.plusMonths(1).toString() }) {
            Text("›", style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.clearAndSetSemantics { contentDescription = "Próximo mês" })
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Saldo da conta hoje", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { visible = !visible }) { Text(if (visible) "Ocultar" else "Mostrar") }
        }
        Text(money(view.balance), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
        AccountCaption(view.latestMovement?.let { "Último lançamento importado: ${it.format(fullAccountDate)}" }
            ?: "Nenhum lançamento de conta importado")
    }
    AccountGroup {
        AccountLine("Disponível até o salário", money(view.safeToSpend))
        if (view.safeToSpend == null) view.safeToSpendNote?.let { AccountCaption(it) }
        view.projection?.let {
            AccountCaption(if (it.waitingForDeposit) "Salário ainda não confirmado · previsto para ${it.salaryDate.format(fullAccountDate)}"
                else "Próximo salário previsto: ${it.salaryDate.format(fullAccountDate)}")
        }
        view.budget?.let { budget ->
            HorizontalDivider()
            AccountCaption("Orçamento do ciclo · desde ${budget.start.format(shortAccountDate)}" +
                (budget.next?.let { " até ${it.minusDays(1).format(shortAccountDate)}" } ?: ""))
            AccountLine("Gasto e comprometido", money(budget.spent))
            AccountLine("Meta do ciclo", money(budget.limit))
            AccountLine(if (budget.remaining < 0) "Acima da meta" else "Sobra do orçamento",
                money(if (budget.remaining < 0) -budget.remaining else budget.remaining))
        }
    }
    AccountGroup {
        AccountLink("Gastos no mês", money(view.spending.sumOf { it.cents })) { detail = AccountDetail.SPENDING }
        HorizontalDivider()
        AccountLink("Guardado no mês", money(view.saved.sumOf { it.cents })) { detail = AccountDetail.SAVINGS }
        AccountLink("Aportado no mês", money(view.invested.sumOf { it.cents })) { detail = AccountDetail.SAVINGS }
    }
    AccountGroup {
        AccountLink("Previsão de caixa", null) { detail = AccountDetail.FORECAST }
        AccountLine("A receber no mês", money(view.expectedSalary + view.receivables.sumOf { it.month }))
        AccountLine("Saídas em aberto no mês", money(view.outflows.sumOf { it.cents }))
        if (view.forecastIncomplete) AccountCaption("Há saídas ou vencimentos a confirmar.")
        AccountLink("Extrato do mês", null) { detail = AccountDetail.STATEMENT }
    }

    val openDetail = detail
    if (openDetail != null && interactive) {
        ModalBottomSheet(onDismissRequest = { detail = null }) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Text(openDetail.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                AccountCaption(labelMonth)
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp),
                    contentPadding = PaddingValues(top = 12.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (openDetail) {
                        AccountDetail.SPENDING -> {
                            item { AccountCaption("Compras da conta pela data do extrato; sua parte do cartão pelo vencimento da fatura.") }
                            if (view.spending.isEmpty()) item { AccountCaption("Nenhum gasto confirmado no período.") }
                            if (view.categories.isNotEmpty()) {
                                item { AccountHeading("Por categoria") }
                                items(view.categories.size) { index ->
                                    val (category, cents) = view.categories[index]
                                    AccountLine(category, money(cents))
                                    if (visible) LinearProgressIndicator(
                                        progress = { (cents.toDouble() / view.spending.sumOf { it.cents }).toFloat() },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                            if (view.spending.isNotEmpty()) item { AccountHeading("Por data") }
                            items(view.spending.size) { AccountEntry(view.spending[it], money) }
                        }
                        AccountDetail.SAVINGS -> {
                            item { AccountHeading("Reservas na conta") }
                            item { AccountCaption("O total mostra o que foi reservado menos as liberações. Reservar não faz uma transferência.") }
                            if (view.saved.isEmpty()) item { AccountCaption("Nenhuma reserva registrada no período.") }
                            items(view.saved.size) { AccountEntry(view.saved[it], money) }
                            item { AccountHeading("Aportes confirmados") }
                            if (view.invested.isEmpty()) item { AccountCaption("Nenhum aporte vinculado ao extrato no período.") }
                            items(view.invested.size) { AccountEntry(view.invested[it], money) }
                        }
                        AccountDetail.FORECAST -> {
                            item {
                                AccountHeading("Recebimentos")
                                AccountLine("Salário previsto no mês", money(view.expectedSalary))
                                AccountLine("Já recebido de pessoas no mês", money(view.received))
                                AccountLine("Pessoas · em aberto no mês", money(view.receivables.sumOf { it.month }))
                                AccountLine("Pessoas · total em aberto", money(view.receivables.sumOf { it.total }))
                                AccountLine("Pessoas · vencidos", money(view.receivables.sumOf { it.overdue }))
                            }
                            items(view.receivables.size) { index ->
                                val person = view.receivables[index]
                                AccountHeading(state.people.firstOrNull { it.id == person.personId }?.name ?: "Pessoa")
                                AccountLine("No mês", money(person.month))
                                AccountLine("Em aberto", money(person.total))
                                if (person.overdue > 0) AccountLine("Vencido", money(person.overdue))
                            }
                            item {
                                AccountHeading("Saídas em aberto no mês")
                                if (view.outflows.isEmpty()) AccountCaption("Nenhuma saída confirmada na previsão.")
                                if (view.forecastIncomplete) AccountCaption("Revise pagamentos, importações e datas para completar a previsão.")
                            }
                            items(view.outflows.size) { AccountEntry(view.outflows[it], money) }
                            item {
                                AccountHeading("Próximo salário")
                                view.projection?.let {
                                    AccountCaption(it.salaryDate.format(fullAccountDate))
                                    AccountLine(if (it.waitingForDeposit) "Caixa antes de receber" else "Caixa antes do salário", money(it.before))
                                    AccountLine(if (it.waitingForDeposit) "Se o salário cair hoje" else "Caixa ao fim do dia, com salário", money(it.endOfDay))
                                    AccountCaption("Estimativa conservadora: não conta recebimentos de pessoas antes de chegarem. Ainda não é saldo disponível.")
                                } ?: AccountCaption("Confirme a data em Planejamento.")
                            }
                        }
                        AccountDetail.STATEMENT -> {
                            item {
                                TextButton(onClick = { detail = null; onMovements() }) { Text("Abrir importação e revisão") }
                                if (view.statement.isEmpty()) AccountCaption("Nenhum lançamento da conta neste mês.")
                            }
                            items(view.statement.size, key = { view.statement[it].id }) { index ->
                                val movement = view.statement[index]
                                AccountEntry(AccountAmount(movement.friendlyName.ifBlank { movement.row.description },
                                    movement.row.date, movement.row.cents, if (movement.status == "CONFLICT") "A revisar" else movement.category), money)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.36f)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp), content = content)
    }
}

@Composable
private fun AccountLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End)
    }
}

@Composable
private fun AccountCaption(text: String) = Text(text, style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun AccountHeading(label: String) = Text(label, style = MaterialTheme.typography.titleSmall,
    fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))

@Composable
private fun AccountLink(label: String, value: String?, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = open).heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun AccountEntry(entry: AccountAmount, money: (Long?) -> String) {
    Column {
        AccountLine(entry.title, money(entry.cents))
        AccountCaption(listOf(entry.date.format(shortAccountDate), entry.category).filter(String::isNotBlank).joinToString(" · "))
    }
}
