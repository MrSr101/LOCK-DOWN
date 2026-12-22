# Ligações: outras apps dão pontos ao LOCK Down

Qualquer app tua pode mandar atividades ao LOCK Down. O LOCK Down decide quantos pontos valem
(a outra app só diz o que fez) e só conta apps que aceitaste em **Definições › Ligações**.
Uma app aceite também pode perguntar quanto dormiste ([método `sono`](#método-sono)).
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

## Método `sono`

Sem extras. Quanto o David dormiu na última noite (vem do relógio, pelo Health Connect). A Rota Curva usa isto para
lembrar mais pausas.

| Na resposta (`Bundle`) | Tipo | |
|---|---|---|
| `horas` | double | horas a dormir, sem o tempo acordado na cama (ex.: 6.5) |
| `acordou` | long | hora a que acordou, ms desde 1970 |
| `versao` | int | 1 |

Devolve `null` se:

- a app não estiver **ligada** em Definições › Ligações (por aceitar, desligada ou desconhecida; perguntar pelo sono
  não faz aparecer o pedido para aceitar, isso só acontece com `atividade`);
- não houver sono dessa noite, ou o David não tiver autorizado o LOCK Down a ler o sono;
- já tiverem passado mais de 20 h desde que acordou.

Se a noite de hoje ainda não chegou do relógio, o LOCK Down tenta lê-la nessa altura e pode demorar até 2 s a responder:
chama fora da thread principal.

Só existe nesta ligação, no mesmo telemóvel. Nunca é enviado pelo relé dos outros dispositivos.

## Tipos

| `tipo` | Pontos | Máximo | Velocidade média aceite |
|---|---|---|---|
| `mota` | 5 por minuto em andamento (300 por hora) | 6 h por dia | 8–250 km/h |

Para um tipo novo, acrescenta-o a `Links.TYPES` (`Links.kt`).

## Outros dispositivos (versão `ld1`, pelo relé ntfy.sh)

Para um dispositivo teu **sem** o LOCK Down (ex.: a Rota Curva noutro telemóvel ou num tablet na mota).
No mesmo telemóvel continua a usar-se o `ContentProvider` acima.

### Emparelhar

Em **Definições › Ligações › Outros dispositivos teus › Ligar outro dispositivo**, o LOCK Down gera uma vez
um canal aleatório (16 bytes em base32 minúsculo, sem `=`, 26 letras) e uma chave aleatória de 32 bytes, e mostra
um QR com o código:

```
ld1:<canal>:<chave em base64url sem "=">
```

Só quem tiver o código consegue dar pontos. **Desligar todos** faz canal e chave novos: os antigos deixam logo de funcionar.

### Cifra

Cada mensagem é texto `base64url( nonce de 12 bytes + AES-256-GCM(chave, json em UTF-8) )`, com a etiqueta
de 16 bytes do GCM no fim (como o `Cipher` do Java a devolve). Sem dados adicionais (AAD).
O que não decifrar com a chave é ignorado.

### Mandar uma viagem

`POST https://ntfy.sh/<canal>` com o corpo = texto cifrado de:

```json
{"v":1,"tipo":"mota","id":"t123","inicio":1734430000000,"fim":1734433600000,"minutos":55,"km":48.2,"disp":"Tablet da mota"}
```

Os campos são os mesmos do método `atividade` mais `disp` (nome do dispositivo, aparece no LOCK Down).
Conta igual à ligação no mesmo telemóvel (300 pontos/h, máximo 6 h por dia, repetidas ignoradas pelo `id`,
até 7 dias), mas **só viagens que começaram depois de emparelhar**.

O LOCK Down lê o canal ao abrir a app e de 15 em 15 minutos
(`GET https://ntfy.sh/<canal>/json?poll=1&since=<último id lido>`).

### Resposta

O LOCK Down responde em `POST https://ntfy.sh/<canal>-r`, cifrado da mesma forma:

```json
{"v":1,"id":"t123","estado":"aceite","pontos":275}
```

`estado` é `aceite` (contou, mesmo que `pontos` seja 0 por já teres chegado ao máximo do dia), `repetida` ou `invalida`.
Com qualquer resposta a viagem sai da fila. Sem resposta, manda outra vez mais tarde (o ntfy.sh só guarda 12 h).

### Ping

`{"v":1,"tipo":"ping","disp":"Tablet da mota"}` → resposta `{"v":1,"tipo":"estado","estado":"ligada"}`
(ou `desligada`, se desligaste esse dispositivo em Definições › Ligações). Serve para mostrar "Ligado ao LOCK Down".
