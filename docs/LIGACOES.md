# Ligações: outras apps dão pontos ao LOCK Down

Qualquer app tua pode mandar atividades ao LOCK Down. O LOCK Down decide quantos pontos valem
(a outra app só diz o que fez) e só conta apps que aceitaste em **Definições › Ligações**.
O que uma app nova mandar antes de a aceitares fica à espera e conta quando aceitas.

## Como chamar

Um `ContentProvider` com a autoridade `pt.lockdown.app.ligacoes`, só com `call()`:

```java
Uri uri = Uri.parse("content://pt.lockdown.app.ligacoes");
Bundle r = context.getContentResolver().call(uri, "atividade", null, extras);
```

No `AndroidManifest.xml` da outra app (Android 11+ esconde as outras apps):

```xml
<queries>
    <package android:name="pt.lockdown.app" />
</queries>
```

Se o LOCK Down não estiver instalado, `call` lança `IllegalArgumentException` (ou devolve `null`):
guarda a atividade numa fila e tenta outra vez mais tarde. Mandar a mesma atividade duas vezes não faz mal.

O Android diz ao LOCK Down qual é a app que chama (`callingPackage`), por isso uma app não se faz passar por outra.

## Método `atividade`

| Extra | Tipo | |
|---|---|---|
| `tipo` | String | o que fizeste (tabela abaixo) |
| `id` | String | único na tua app (ex.: id da viagem); repetido = ignorado |
| `inicio` | long | ms desde 1970 |
| `fim` | long | ms desde 1970 |
| `minutos` | int | minutos em andamento (opcional; por omissão fim − início) |
| `km` | double | opcional; se vier, a velocidade média tem de ser possível |

Resposta (`Bundle`): `estado` (String), `pontos` (int), `mensagem` (String, para mostrar), `versao` (int, 1).

| `estado` | Quer dizer |
|---|---|
| `aceite` | contou: `pontos` dados |
| `pendente` | a app ainda não foi aceite; ficou guardada e conta quando aceitares |
| `repetida` | já tinha sido contada (o mesmo id, ou o mesmo tempo já contado por outra viagem) |
| `limite` | já chegaste ao máximo do dia para este tipo |
| `desligada` | desligaste esta app em Definições › Ligações |
| `invalida` | dados impossíveis (`mensagem` diz porquê) |

Em todos os casos, menos `null`/exceção, a atividade pode sair da fila da outra app.

Regras: fim depois do início, nada no futuro, nada com mais de 7 dias, no máximo 12 h seguidas,
`minutos` ≤ fim − início, e o tempo que se sobrepõe a outra atividade do mesmo tipo já contada não conta outra vez.

## Método `estado`

Sem extras. Devolve `estado` (`nova`, `pendente`, `ligada` ou `desligada`), `ligada` (boolean),
`pontos` (int, total que esta app já deu) e `tipos` (lista `"id:pontosPorMinuto"`).

## Tipos

| `tipo` | Pontos | Máximo | Velocidade média aceite |
|---|---|---|---|
| `mota` | 5 por minuto em andamento (300 por hora) | 6 h por dia | 8–250 km/h |

Para um tipo novo, acrescenta-o a `Links.TYPES` (`Links.kt`).
