# LOCK Down

App Android para o Samsung S25 FE: um despertador que só se desliga depois de fazeres desafios,
e um bloqueio de Instagram, Facebook e TikTok que só abre com minutos ganhos a treinar.

## O que faz

**Despertador**
- Toca à hora certa mesmo com o telemóvel bloqueado ou em poupança de energia (alarme exato do Android).
- Aparece em ecrã inteiro por cima do ecrã de bloqueio. Os botões de volume e o "voltar" não fazem nada.
- Só pára depois dos desafios: primeiro **agachamentos** (contados pelo acelerómetro), depois contas,
  memória, escrever uma frase ou tocar nos números por ordem.
- O som sobe aos poucos, baixa enquanto estás a resolver e volta a subir se parares.
- Se saíres do ecrã do alarme, ele volta a abrir em 1–2 segundos.
- Se parares a app em "Apps ativas" ou reiniciares o telemóvel, o alarme volta a tocar em cerca de 1 minuto
  e os desafios começam do zero.
- **Confirmação de acordado**: 10 minutos depois de desligares, a app vibra e pede uma conta rápida.
  Se não responderes em 60 segundos, o alarme volta com todos os desafios.

**Agachamentos e batota**
- Segura o telemóvel junto ao peito com as duas mãos.
- Conta quando o telemóvel desce pelo menos 25 cm e volta a subir (podes ajustar).
- Não conta: abanar o telemóvel, movimentos curtos, demasiado rápidos, de lado ou a rodar o telemóvel.
- Não distingue um agachamento de baixares e subires o braço 25 cm devagar. Isso é batota consciente 🙂

**Bloqueio**
- Instagram, Facebook e TikTok (e as versões Lite) estão sempre fechados.
- Das 11:00 às 22:00 abrem enquanto tiveres minutos: cada treino (20 agachamentos) dá 15 minutos.
  Os minutos só se gastam enquanto usas essas apps. Máximo de 60 minutos guardados.
- Das 22:00 às 11:00 não abrem, nem com minutos.
- Não há botão para desligar. Se pararem o serviço, volta sozinho em cerca de 1,5 minutos.

## Instalar no telemóvel (sem PC)

1. No telemóvel, abre <https://github.com/MrSr101/LOCK-Down/releases/tag/ultima>.
2. Toca em **LOCK-Down.apk**. O Chrome pede autorização para instalar apps desta origem: permite.
3. Se o Play Protect avisar que não conhece a app, toca em "Mais detalhes" › "Instalar mesmo assim".
4. Abre o LOCK Down e toca em **Ativar** em cada permissão que estiver a vermelho.
5. Samsung: Definições › Bateria › Limites de utilização em segundo plano ›
   **Apps que nunca entram em suspensão** › adiciona o LOCK Down.

Para atualizar, repete os passos 1 a 3: a versão nova instala por cima e mantém as definições.

Se ao ativar o "Acesso de utilização" aparecer "Definição restrita": Definições › Aplicações › LOCK Down ›
menu ⋮ (canto superior direito) › **Permitir definições restritas**, e tenta outra vez.

## Instalar com o PC (Android Studio)

1. Instala o Android Studio e abre esta pasta (File › Open).
2. No telemóvel: Definições › Acerca do telemóvel › Informações do software › toca 7 vezes em
   "Número de compilação". Depois Definições › Opções de programador › **Depuração USB**.
3. Liga o telemóvel por USB, aceita a autorização no ecrã e carrega no ▶ (Run).

## Limites conhecidos

- Quem tiver acesso às Definições pode desinstalar a app ou forçar a paragem. O alarme e o bloqueio
  voltam sozinhos depois de "Parar" em Apps ativas, mas **não** depois de "Forçar paragem" nas Definições da app:
  o Android apaga os alarmes dessa app e só voltam quando abrires o LOCK Down outra vez (nem o despertador
  do dia seguinte toca).
- O bloqueio só cobre as apps. Instagram ou TikTok no browser não são bloqueados.

## Como está feito

- Kotlin, sem bibliotecas externas. Ecrãs construídos em código (`Ui.kt`).
- `AlarmService` toca e vigia; `AlarmActivity` mostra os desafios; `desafios/SquatDetector.kt` conta os
  agachamentos (com testes em `app/src/test`).
- `BlockService` lê a app em primeiro plano com o Acesso de utilização e tapa-a com uma janela por cima.
- O GitHub compila o APK a cada alteração (`.github/workflows/apk.yml`).
