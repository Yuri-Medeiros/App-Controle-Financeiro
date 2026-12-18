# Planejamento mensal — versão de teste 0.32.1

## Escopo
Conta e cartão Nubank; mês calendário; seis meses incluindo o atual. Sem Flash, outros bancos ou categorias nesta interface. Dados históricos de outras áreas são preservados. As PRs #11/#12 não são integradas: foram reaproveitados da #11 apenas identificação/vínculo de parcelas e calendário de vencimentos. O painel da #12 foi analisado, mas usa ciclo salarial e não atende ao planejamento mensal aprovado.

O saldo real parte do saldo informado **ao fim de uma data**, somando apenas movimentos posteriores. Os totais mensais incluem todos os movimentos reais da conta, inclusive recebimentos de terceiros e pagamentos de fatura. Compras do cartão não são outra saída de caixa além da fatura.

As previsões manuais são entradas/saídas bancárias avulsas ou mensais, não compras adicionais de cartão. Confirmar um vínculo retira a previsão e mantém o valor real do extrato. Atrasos permanecem pendentes no mês atual. A reserva é um piso contínuo: não se acumula nem é subtraída do saldo transportado entre meses. O disponível projetado inclui recebíveis, mas o saldo real só muda pelo extrato.

## Testar no Meu Financeiro Teste
1. Use somente dados de teste. Em Planejamento, informe saldo ao fim do mês anterior e reserva mínima. Cadastre uma entrada e uma saída mensais, além de uma previsão avulsa.
2. Em Extrato, use Atualizar pelo Gmail e autorize a leitura. Confira conta, valores e datas. A referência da fatura é obtida do nome `Nubank_AAAA-MM-DD.csv`; nomes não reconhecidos exigem confirmação. Repetir Atualizar não duplica movimentos. A última atualização completa aparece no Resumo.
3. Compare saldo e totais mensais com o extrato. Exemplo sintético: inicial R$1.000 + entrada R$500 − saída R$100 = R$1.400. Reserva R$200 resulta em R$1.200 disponíveis quando não há outras previsões.
4. Cadastre uma pessoa. Em Extrato → Cartão, abra uma compra 3/5, divida por valores ou percentuais e confira as parcelas 4/5 e 5/5 nos meses seguintes. As parcelas anteriores não geram novos recebíveis. Antes da divisão, o valor integral já integra a fatura, sem presumir responsável.
5. Importe a parcela seguinte: correspondência única por conta, descrição original, número, referência e valor vincula automaticamente; ambiguidades ficam para revisão. A previsão deve ser substituída, nunca somada novamente. Divergência de valor exige confirmação explícita da nova divisão.
6. Em Pessoas, confirme um recebimento do extrato, conferindo a sugestão pelas dívidas mais antigas. Teste pagamento parcial e um Pix distribuído entre várias parcelas. A fatura continua independente. Ajuste a data de um recebível e confira que o vencimento bancário permanece igual.
7. Vincule uma previsão manual a um movimento real com valor diferente. Confira que só o valor real altera o saldo e que a previsão deixa de aparecer em aberto.
8. Teste previsão atrasada, reagendamento, cancelamento de uma ocorrência e encerramento de repetição. As pendências anteriores continuam visíveis. Consulte todos os seis meses e confira que a reserva não é descontada cumulativamente.
9. Feche e reabra o app; confirme persistência. Teste backup/restauração em instalação de teste, mantendo a senha de recuperação sob seu controle.

## Limites de validação
Testes JVM e compilação não comprovam autorização Google, instalação, usabilidade ou execução no Android. O saldo depende de extratos completos; a data da sincronização não garante a cobertura deles. A projeção pressupõe recebimentos previstos, não garantia de pagamento. Calendário reutilizado: regras bancárias, SP e Ribeirão Preto; fechamentos excepcionais não publicados não são inferidos.

Diferenças de fatura e pagamentos bancários sem conciliação geram aviso e impedem apresentar o saldo projetado como confiável. Resolver na área de detalhes antes de usar o disponível.

## Interface
Informativos do resumo e do planejamento ficam em ícones (i). Datas editáveis aparecem em dd/mm/aaaa e oferecem seletor de calendário. O botão Atualizar fica com texto no cabeçalho da aba Extrato; a busca no Gmail é iniciada pelo usuário.
