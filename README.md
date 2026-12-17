# LOCK Down

App Android para o Samsung S25 FE: um despertador que só se desliga depois de fazeres desafios,
e um bloqueio de Instagram, Facebook e TikTok que só abre com minutos ganhos a treinar.

## O que faz

A app tem 4 separadores: **Despertar**, **Bloquear**, **Treino** e **Definições**.

**Despertar**
- Vários despertadores, cada um com hora, dias e nome.
- Toca à hora certa mesmo com o telemóvel bloqueado (alarme exato), em ecrã inteiro por cima do ecrã de bloqueio.
- Só pára depois dos desafios: primeiro **agachamentos** (contados pelo acelerómetro), depois contas, memória,
  frase ou números por ordem. A dificuldade muda o tamanho dos desafios de ecrã.
- Enquanto resolves (ou te mexes nos agachamentos) fica em silêncio; 10 s parado e volta a tocar alto.
- Se saíres do ecrã do alarme, volta em 1–2 s. Se parares a app em "Apps ativas" ou reiniciares, volta a tocar
  em ~1 minuto e os desafios recomeçam.
- **Confirmação de acordado**: X minutos depois, uma conta rápida em 60 s, ou o alarme volta.

**Bloquear**
- Escolhes qualquer app (Instagram, Facebook e TikTok vêm marcadas). Juntar é imediato; tirar só conta passadas 24 h.
- Das 11:00 às 22:00 as apps escolhidas só abrem enquanto tiveres minutos. Das 22:00 às 11:00 não abrem.
- Definições, telefone e o próprio LOCK Down nunca são bloqueados.

**Treino (pontos: 1 kcal = 1 ponto, 10 pontos = 1 minuto, sem máximo)**
- **Treino caseiro** (10 min shadow boxing, 100 flexões, 50 abdominais, 100 agachamentos, ajustável): a app marca
  o início e o fim e, quando a Fitbit sincronizar, vai buscar as calorias desse período ao Health Connect.
- **Treinos do relógio** (Samsung Health, Fitbit/Google Health) contam sozinhos. Entradas manuais não contam.
- **Ginásio**: 20+ min no local guardado = 5 pontos por minuto (até 300 por visita).
- **Treino rápido** sem relógio: 20 agachamentos contados pelo telemóvel = 15 min.
- O mesmo período nunca conta duas vezes.

**Emergência**
- Escolhes uma pessoa de confiança. O botão "Emergência" envia-lhe um código por SMS (tu não o vês).
  Com o código, o alarme pára e o bloqueio fica em pausa 1 hora. Mudar de pessoa também precisa de código.

## Instalar no telemóvel (sem PC)

1. No telemóvel, abre <https://github.com/MrSr101/LOCK-Down/releases/tag/ultima>.
2. Toca em **LOCK-Down.apk**. O Chrome pede autorização para instalar apps desta origem: permite.
3. Se o Play Protect avisar que não conhece a app, toca em "Mais detalhes" › "Instalar mesmo assim".
4. Abre o LOCK Down e toca em **Ativar** em cada permissão que estiver a vermelho.
5. Samsung: Definições › Bateria › Limites de utilização em segundo plano ›
   **Apps que nunca entram em suspensão** › adiciona o LOCK Down.

Para atualizar, repete os passos 1 a 3: a versão nova instala por cima e mantém as definições.
(Exceção: da 0.1 para a 0.2 é preciso desinstalar a 0.1 primeiro, porque a assinatura mudou.)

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
- O bloqueio só cobre as apps. Instagram ou TikTok no browser não são bloqueados (podes bloquear o próprio browser).
- A Fitbit só passa dados ao telemóvel quando sincroniza: os pontos do treino caseiro podem demorar.

## Como está feito

- Kotlin, sem bibliotecas externas. Ecrãs construídos em código (`Ui.kt`).
- `AlarmService` toca e vigia; `AlarmActivity` mostra os desafios; `desafios/SquatDetector.kt` conta os
  agachamentos (com testes em `app/src/test`).
- `BlockService` lê a app em primeiro plano com o Acesso de utilização e tapa-a com uma janela por cima.
- O GitHub compila o APK a cada alteração (`.github/workflows/apk.yml`).
