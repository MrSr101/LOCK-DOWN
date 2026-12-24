"""Passa pela app toda num emulador e mostra os erros que a fecham (FATAL EXCEPTION)."""
import base64
import json
import os
import re
import secrets
import subprocess
import urllib.request
import sys
import time
import xml.etree.ElementTree as ET

PKG = "pt.lockdown.app"
OUT = "smoke-out"
os.makedirs(OUT, exist_ok=True)
crashes = []


def adb(*a, timeout=60):
    try:
        return subprocess.run(["adb", *a], capture_output=True, text=True, timeout=timeout).stdout
    except subprocess.TimeoutExpired:
        return ""


def sh(*a):
    return adb("shell", *a)


def dump():
    sh("uiautomator", "dump", "/sdcard/ui.xml")
    x = adb("exec-out", "cat", "/sdcard/ui.xml")
    try:
        return ET.fromstring(x)
    except Exception:
        return None


def nodes(root):
    return list(root.iter("node")) if root is not None else []


def center(n):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
    return (x1 + x2) // 2, (y1 + y2) // 2


def tap(n, wait=1.5):
    x, y = center(n)
    sh("input", "tap", str(x), str(y))
    time.sleep(wait)


def check(where):
    log = adb("logcat", "-d", "-b", "crash")
    if "FATAL EXCEPTION" in log or "Process: " + PKG in log:
        print(f"\n===== ERRO depois de: {where} =====\n{log}\n", flush=True)
        crashes.append((where, log))
        adb("logcat", "-b", "crash", "-c")
        return True
    return False


def close_dialogs():
    for _ in range(3):
        r = dump()
        hit = False
        for n in nodes(r):
            t = n.get("text", "")
            if t in ("Percebi", "OK", "Ok", "Boa!", "Cancelar", "Agora não", "Fechar", "Continuar", "Mais tarde"):
                tap(n)
                hit = True
                break
        if not hit:
            return


SCREEN = [0, 0]
PARTE = os.environ.get("PARTE", "")  # "pontos" ou "ecras": as duas metades correm ao mesmo tempo


def screen():
    """Tamanho do ecrã do emulador (os gestos com números fixos caíam fora do ecrã)."""
    if SCREEN[0] == 0:
        m = re.search(r"(\d+)x(\d+)", sh("wm", "size"))
        SCREEN[:] = [int(m.group(1)), int(m.group(2))] if m else [1080, 2400]
    return SCREEN


def swipe_up():
    w, h = screen()
    sh("input", "swipe", str(w // 2), str(int(h * 0.72)), str(w // 2), str(int(h * 0.30)), "350")
    time.sleep(1)


def swipe_top():
    w, h = screen()
    for _ in range(4):
        sh("input", "swipe", str(w // 2), str(int(h * 0.30)), str(w // 2), str(int(h * 0.80)), "200")
    time.sleep(1)


def expand_everything(where):
    """Abre todas as secções que fecham (content-desc "Toca para abrir") e desce o ecrã."""
    seen = set()
    for _ in range(7):
        r = dump()
        opened = False
        for n in nodes(r):
            cd = n.get("content-desc", "")
            if "Toca para abrir" in cd and cd not in seen:
                seen.add(cd)
                print("  abrir:", cd, flush=True)
                tap(n)
                check(f"{where} › abrir {cd}")
                opened = True
                break
        if not opened:
            swipe_up()
    swipe_top()


def start(tab=None, section=None, label=""):
    # clear-top + single-top: a app já aberta recebe o separador pedido (sem isto o Android só a traz para a frente).
    args = ["am", "start", "-W", "--activity-clear-top", "--activity-single-top", "-n", f"{PKG}/.MainActivity"]
    if tab is not None:
        args += ["--ei", "tab", str(tab)]
    if section is not None:
        args += ["--ei", "section", str(section)]
    sh(*args)
    time.sleep(4)
    close_dialogs()
    sh("screencap", "-p", f"/sdcard/{label}.png")
    adb("pull", f"/sdcard/{label}.png", f"{OUT}/{label}.png")
    emit(label)
    check(label)


def emit(label):
    """Imprime o ecrã em JPEG pequeno (base64) no registo, para ver o aspeto sem descarregar artefactos."""
    if label.endswith("-volta"):
        return
    try:
        from PIL import Image
        import io
        im = Image.open(f"{OUT}/{label}.png").convert("RGB")
        im = im.resize((360, int(im.height * 360 / im.width)))
        buf = io.BytesIO()
        im.save(buf, "JPEG", quality=55)
        print(f"IMG {label} {base64.b64encode(buf.getvalue()).decode()}", flush=True)
    except Exception as ex:
        print(f"IMG {label} erro {ex}", flush=True)


def tap_text(text, where, back=True):
    r = dump()
    for n in nodes(r):
        if n.get("text", "") == text or n.get("content-desc", "") == text:
            print("  tocar:", text, flush=True)
            tap(n, 3)
            close_dialogs()
            check(f"{where} › {text}")
            if back:
                sh("input", "keyevent", "4")
                time.sleep(2)
            return True
    return False


# ---------------------------------------------------------------------------
# Testes de pontos: cada forma de ganhar ou gastar pontos, com PASSOU/FALHOU
# ---------------------------------------------------------------------------

PREFS = f"/data/data/{PKG}/shared_prefs"
results = []


def result(name, ok, detail):
    results.append((name, ok, detail))
    print(f"[{'PASSOU' if ok else 'FALHOU'}] {name}: {detail}", flush=True)


def read_prefs(name="bloqueio"):
    x = adb("shell", f"cat {PREFS}/{name}.xml")
    try:
        root = ET.fromstring(x)
    except Exception:
        return {}
    d = {}
    for el in root:
        n = el.get("name")
        if el.tag == "string":
            d[n] = el.text or ""
        elif el.tag == "set":
            d[n] = [c.text for c in el]
        else:
            d[n] = el.get("value")
    return d


def bank():
    v = read_prefs().get("bankMs")
    return int(v) // 6000 if v else 0


def device_ms():
    out = adb("shell", "date", "+%s").strip()
    return int(out) * 1000 if out.isdigit() else int(time.time() * 1000)


def edit_prefs(name, changes):
    """Muda as preferências da app com ela parada. changes = {chave: (tipo, valor)}; valor None apaga."""
    sh("am", "force-stop", PKG)
    time.sleep(1)
    x = adb("shell", f"cat {PREFS}/{name}.xml")
    try:
        root = ET.fromstring(x)
    except Exception:
        root = ET.Element("map")
    for k, (tag, v) in changes.items():
        for el in list(root):
            if el.get("name") == k:
                root.remove(el)
        if v is not None:
            el = ET.SubElement(root, tag, {"name": k})
            if tag == "string":
                el.text = str(v)
            else:
                el.set("value", str(v))
    with open("/tmp/p.xml", "wb") as f:
        f.write(b"<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n" + ET.tostring(root))
    adb("push", "/tmp/p.xml", "/data/local/tmp/p.xml")
    adb("shell", f"cat /data/local/tmp/p.xml > {PREFS}/{name}.xml; rm -f {PREFS}/{name}.xml.bak")


def find(pred, scroll=0):
    for i in range(scroll + 1):
        for n in nodes(dump()):
            if pred(n):
                return n
        if i < scroll:
            swipe_up()
    return None


def by_text(t, scroll=0):
    return find(lambda n: n.get("text", "") == t, scroll)


def tap_node(n, wait=2):
    if n is None:
        return False
    tap(n, wait)
    return True


def hide_keyboard():
    if "mInputShown=true" in sh("dumpsys", "input_method"):
        sh("input", "keyevent", "111")
        time.sleep(1)


def type_into(n, text):
    tap(n, 1)
    sh("input", "text", text.replace(" ", "%s"))
    time.sleep(1)
    hide_keyboard()


def edit_texts():
    return [n for n in nodes(dump()) if n.get("class", "").endswith("EditText")]


def texts():
    return [n.get("text", "") for n in nodes(dump()) if n.get("text")]


def screenshot(label):
    sh("screencap", "-p", f"/sdcard/{label}.png")
    adb("pull", f"/sdcard/{label}.png", f"{OUT}/{label}.png")


def gift():
    start(4, None, "p-presente")
    b0 = bank()
    ok = tap_node(by_text("Resgatar"), 3)
    b1 = bank()
    result("Presente de 2000 pontos", ok and b1 - b0 >= 2000, f"saldo {b0} → {b1}")


def water():
    start(5, None, "p-agua")
    b0 = bank()
    ok = tap_node(by_text("+1 copo", scroll=2), 3)
    b1 = bank()
    result("Água: +1 copo = +5", ok and b1 - b0 >= 5, f"saldo {b0} → {b1}")


def shop():
    start(3, 1, "p-loja")
    b0 = bank()
    btn = find(lambda n: n.get("text", "") == "Trocar" and n.get("enabled") == "true", scroll=5)
    if btn is None:
        result("Loja: trocar pontos", False, f"nenhum \"Trocar\" ativo (saldo {b0})")
        return
    tap(btn, 2)
    confirm = find(lambda n: n.get("text", "") == "Trocar" and n.get("resource-id", "") == "android:id/button1")
    tap_node(confirm, 3)
    b1 = bank()
    red = read_prefs().get("redeemed", "")
    screenshot("p-loja-depois")
    result("Loja: trocar pontos", confirm is not None and b1 < b0 and bool(red), f"saldo {b0} → {b1}, trocas: {red}")

    # Desconto de nível de 25% guardado: com o interruptor ligado, a troca de 300 custa 225 e o desconto acaba.
    edit_prefs("bloqueio", {"couponPct": ("int", 25), "couponOn": ("boolean", "true")})
    start(3, 1, "p-loja-desconto")
    b0 = bank()
    # o botão "Nova recompensa" fica por cima do fundo do ecrã: só serve um "Trocar" acima dele
    fab = find(lambda n: n.get("text", "") == "Nova recompensa")
    limit = int(re.findall(r"\d+", fab.get("bounds"))[1]) - 20 if fab is not None else 10_000
    btn = find(lambda n: n.get("text", "") == "Trocar" and n.get("enabled") == "true" and center(n)[1] < limit, scroll=5)
    tap_node(btn, 2)
    tap_node(find(lambda n: n.get("text", "") == "Trocar" and n.get("resource-id", "") == "android:id/button1"), 3)
    b1 = bank()
    p = read_prefs()
    result("Loja: usar o desconto de 25% guardado", b0 - b1 == 225 and p.get("couponPct") == "0",
           f"saldo {b0} → {b1}, desconto agora {p.get('couponPct')}")


GYM = ("-9.1393", "38.7223")  # Lisboa (longitude, latitude)


def geo(lon, lat):
    for _ in range(3):
        adb("emu", "geo", "fix", lon, lat)
        time.sleep(1)


def gym():
    sh("cmd", "location", "set-location-enabled", "true")
    geo(*GYM)
    start(4, 2, "p-ginasio-def")
    head = find(lambda n: "Sítio do ginásio" in n.get("content-desc", ""), scroll=3)
    if head is not None and "abrir" in head.get("content-desc", ""):
        tap(head)
    geo(*GYM)
    save = find(lambda n: n.get("text", "").startswith("Guardar o ginásio") or n.get("text", "") == "Mudar o ginásio para aqui", 3)
    tap_node(save, 8)
    p = read_prefs()
    result("Ginásio: guardar o sítio", "gymLat" in p, f"lat={p.get('gymLat')}")
    if "gymLat" not in p:
        return

    start(3, 0, "p-ginasio-on")
    geo(*GYM)
    row = find(lambda n: n.get("text", "").startswith("Estou no ginásio"), scroll=4)
    sw = None
    if row is not None:
        y = center(row)[1]
        sw = find(lambda n: "Switch" in n.get("class", "") and abs(center(n)[1] - y) < 80)
    tap_node(sw, 10)
    all_text = " | ".join(texts())
    p = read_prefs()
    screenshot("p-ginasio-on")
    result("Ginásio: \"Estou no ginásio\" confirma onde estou", "Confirmei" in all_text and int(p.get("gymEnter") or 0) > 0,
           f"gymEnter={p.get('gymEnter')} · ecrã: {all_text[:300]}")
    tap_node(by_text("Ok"), 2)
    if int(p.get("gymEnter") or 0) == 0:
        return

    # Finge que já lá estás há 25 minutos e desliga: 25 × 5 = 125 pontos.
    now = device_ms()
    edit_prefs("bloqueio", {"gymEnter": ("long", now - 25 * 60_000), "gymSeen": ("long", now - 60_000)})
    start(3, 0, "p-ginasio-off")
    geo(*GYM)
    b0 = bank()
    row = find(lambda n: n.get("text", "").startswith("Estou no ginásio"), scroll=4)
    sw = None
    if row is not None:
        y = center(row)[1]
        sw = find(lambda n: "Switch" in n.get("class", "") and abs(center(n)[1] - y) < 80)
    tap_node(sw, 10)
    close_dialogs()
    b1 = bank()
    for _ in range(6):  # os pontos do ginásio podem chegar uns segundos depois
        if b1 - b0 >= 125:
            break
        time.sleep(5)
        b1 = bank()
    p = read_prefs()
    result("Ginásio: 25 min = +125 pontos", b1 - b0 >= 125 and int(p.get("gymEnter") or 0) == 0, f"saldo {b0} → {b1}")


def duolingo():
    # O Duolingo falso também é uma "app boa" (escolhida antes de hoje): os mesmos minutos dão 3 pontos cada.
    edit_prefs("bloqueio", {"appsBoas": ("string", "com.duolingo|2020-01-01")})
    sh("am", "start", "-n", "com.duolingo/.HomeActivity")
    time.sleep(20)
    screenshot("p-duolingo-licao")
    seen = " | ".join(texts())
    time.sleep(130)
    sh("input", "keyevent", "3")
    time.sleep(3)
    ev = sh("dumpsys", "usagestats")
    lines = [l.strip() for l in ev.splitlines() if "com.duolingo" in l and "ACTIVITY_" in l]
    print("eventos do Duolingo:\n  " + "\n  ".join(lines[-12:]), flush=True)
    start(4, 8, "p-duolingo")
    t = " | ".join(texts())
    m = re.search(r"Hoje: (\d+) de (\d+) min", t)
    mins = int(m.group(1)) if m else -1
    result("Duolingo: 2,5 min com ecrã inicial + lição", mins >= 2, f"conta {mins} min · no Duolingo via: {seen[:120]}")
    start(3, 0, "p-apps-boas")
    time.sleep(3)
    log = read_prefs().get("log:boas") or ""
    good = max([int(x.split("=")[1]) for x in log.split(",") if "=" in x] or [0])
    result("Apps boas: 2,5 min numa app escolhida = +3 pontos por minuto", good >= 2,
           f"log:boas={log} · ecrã: {' | '.join(t for t in texts() if 'min hoje' in t or 'Apps boas' in t)[:160]}")


def health():
    pk = sh("pm", "list", "packages")
    print("Health Connect:", [l for l in pk.splitlines() if "health" in l], flush=True)
    start(3, 0, "p-relogio-1")
    time.sleep(5)
    since = int(read_prefs().get("healthSince") or 0)
    if since == 0:
        start(4, 8, "p-relogio-diag")
        result("Relógio: treino da Fitbit dá pontos", False, "o LOCK Down não ficou ligado ao Health Connect · " +
               " | ".join(texts())[:400])
        return
    while device_ms() < since + 70_000:
        time.sleep(5)
    b0 = bank()
    # Como a Google Health (Fitbit): treino + calorias totais (300 kcal em ~1 min → 300 - 1,2 de repouso).
    sh("am", "start", "-n", "com.duolingo/.FitActivity", "--el", "desde", str(since), "--ei", "kcal", "300")
    time.sleep(10)
    print(adb("logcat", "-d", "-s", "FAKEFIT"), flush=True)
    sh("input", "keyevent", "3")
    time.sleep(2)
    start(3, 0, "p-relogio-2")
    time.sleep(10)
    b1 = bank()
    p = read_prefs()
    # O ginásio do teste anterior apanha o mesmo período: só conta a diferença (298 − 125 = ~170).
    result("Relógio: treino com 300 kcal totais = +298 pontos (menos o ginásio no mesmo período)", b1 - b0 >= 160,
           f"saldo {b0} → {b1} · última leitura {p.get('lastHealthSync')} · erro {p.get('healthError')}")


def football():
    """Futebol sem treino gravado (só calorias) + treino escrito à mão: contam pelo que o relógio mediu, uma vez."""
    since = device_ms() - 3 * 86_400_000
    edit_prefs("bloqueio", {"healthSince": ("long", since), "detetarDesde3": ("long", 0)})
    sh("am", "start", "-n", "com.duolingo/.FitActivity", "--ez", "futebol", "true")
    time.sleep(8)
    print(adb("logcat", "-d", "-s", "FAKEFIT"), flush=True)
    sh("input", "keyevent", "3")
    b0 = bank()
    start(3, 0, "p-futebol")
    time.sleep(12)
    b1 = bank()
    p = read_prefs()
    # jogo: 4x250 + 42 + 22 + 32 = 1096; à mão: 3x100 = 300
    result("Futebol sem treino gravado + treino à mão = ~1396 pontos, sem repetir", 1330 <= b1 - b0 <= 1460,
           f"saldo {b0} → {b1} · erro {p.get('healthError')} · {p.get('treinosRecentes')}")
    start(4, 2, "p-futebol-def")
    head = find(lambda n: "Relógio e apps" in n.get("content-desc", "") and "abrir" in n.get("content-desc", ""), scroll=3)
    if head is not None:
        tap(head)
    tap_node(by_text("Ver o que chegou (7 dias)", scroll=4), 8)
    t = " | ".join(texts())
    screenshot("p-futebol-relatorio")
    emit("p-futebol-relatorio")
    result("Ver o que chegou: mostra o esforço do futebol", "esforço" in t and "escrito à mão" in t, t[:700])
    tap_node(by_text("OK"))
    tap_node(find(lambda n: n.get("text", "") == "Falta um treino?", scroll=2), 3)
    screenshot("p-futebol-falta")
    emit("p-futebol-falta")
    tap_node(by_text("Ver o que o relógio mediu"), 8)
    t = " | ".join(texts())
    result("Falta um treino?: responde", "Não contou" in t or "Contou" in t, t[:300])
    b2 = bank()
    start(3, 0, "p-futebol-2")
    time.sleep(8)
    result("Futebol: ler outra vez não dá pontos a dobrar", bank() - b2 <= 5, f"saldo {b2} → {bank()}")


def duolingo_minutes():
    start(4, 2, "p-duo-min")
    head = find(lambda n: n.get("content-desc", "").startswith("Duolingo") and "abrir" in n.get("content-desc", ""), scroll=5)
    if head is not None:
        tap(head)
    row = by_text("Minutos por dia", scroll=2)
    if row is None:
        result("Duolingo: baixar de 10 para 9 conta logo", False, "não encontrei a linha")
        return
    y = center(row)[1]
    minus = min((n for n in nodes(dump()) if n.get("text", "") == "−"), key=lambda n: abs(center(n)[1] - y))
    tap(minus, 2)
    p = read_prefs()
    result("Duolingo: baixar de 10 para 9 conta logo", p.get("duoMin") == "9" and "duoMinNext" not in p,
           f"duoMin={p.get('duoMin')} amanhã={p.get('duoMinNext')}")


def vpn():
    def row():
        def name(n):
            return n.get("text", "").startswith("VPN dos sites")
        r = find(name, scroll=6)
        # meio tapada pela barra de baixo (acontece de noite): sobe-a, senão o toque cai na barra
        if r is not None and center(r)[1] > screen()[1] * 0.75:
            swipe_up()
            r = find(name)
        return r

    def switch():
        r = row()
        if r is None:
            return None
        y = center(r)[1]
        sw = [n for n in nodes(dump()) if n.get("class", "").endswith("Switch")]
        return min(sw, key=lambda n: abs(center(n)[1] - y)) if sw else None

    def state():
        on_text = any(t.startswith("Ligada: os sites") for t in texts())
        return read_prefs().get("webBlock"), "tun0" in sh("ip", "-o", "link"), on_text

    def press():
        s = switch()
        return tap_node(s, 4)

    start(2, None, "p-vpn")
    seen = press()
    # primeira vez: o Android pede autorização. Recusar deixa tudo desligado.
    no = find(lambda n: n.get("resource-id", "") == "android:id/button2")
    tap_node(no, 4)
    row()
    refused = state()
    press()
    tap_node(find(lambda n: n.get("resource-id", "") == "android:id/button1"), 6)
    row()
    on = state()
    screenshot("p-vpn-on")
    emit("p-vpn-on")
    press()
    row()
    off = state()
    # segunda vez: já autorizada, liga sem perguntar
    press()
    time.sleep(3)
    row()
    again = state()
    press()
    row()
    end = state()
    good = (seen and refused[0] != "1" and not refused[1] and on == ("1", True, True) and off == ("0", False, False)
            and again == ("1", True, True) and end == ("0", False, False))
    result("VPN: um só interruptor liga e desliga", good,
           f"tocou={seen} recusada={refused} ligada={on} desligada={off} outra vez={again} fim={end}")


SUMMARY = ("O livro comeca com o Joao a chegar a uma aldeia pequena perto do mar. Ele procura o irmao que "
           "desapareceu ha muitos anos e fala com a velha dona da pensao. Ela conta que o irmao trabalhava no porto "
           "e que tinha medo de alguma coisa que viu no barco do pai.")


def reading():
    sh("am", "start", "-n", f"{PKG}/.ReadingActivity")
    time.sleep(4)
    b0 = bank()
    e = edit_texts()
    if not e:
        result("Leitura: 3 páginas = +60 pontos", False, "não encontrei a caixa do título · " + " | ".join(texts())[:300])
        return
    type_into(e[0], "O Jardim dos Testes")
    tap_node(by_text("Procurar"), 10)
    tap_node(by_text("Não está aqui: escrever à mão", scroll=8), 3)
    e = edit_texts()
    if len(e) >= 4:
        type_into(e[3], "300")
    tap_node(by_text("Continuar", scroll=2), 3)
    tap_node(find(lambda n: n.get("text", "") == "Começar" and n.get("resource-id", "") == "android:id/button1"), 3)
    e = edit_texts()
    if len(e) < 2:
        result("Leitura: 3 páginas = +60 pontos", False, "não cheguei ao ecrã do resumo · " + " | ".join(texts())[:300])
        return
    type_into(e[0], "3")
    e = edit_texts()
    type_into(e[1], SUMMARY)
    screenshot("p-leitura-resumo")
    tap_node(by_text("Enviar resumo", scroll=3), 10)
    b1 = bank()
    shown = " | ".join(texts())
    result("Leitura: 3 páginas = +60 pontos", b1 - b0 >= 60, f"saldo {b0} → {b1} · ecrã: {shown[:200]}")
    sh("input", "keyevent", "4")
    time.sleep(1)


def b64d(s):
    return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))


def b64e(b):
    return base64.urlsafe_b64encode(b).decode().rstrip("=")


def relay():
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    start(4, 5, "p-dispositivos")
    head = find(lambda n: "Outros dispositivos teus" in n.get("content-desc", ""), scroll=4)
    if head is not None and "abrir" in head.get("content-desc", ""):
        tap(head)
    tap_node(by_text("Ligar outro dispositivo", scroll=3), 3)
    screenshot("p-dispositivos-codigo")
    tap_node(by_text("Fechar"), 2)
    r = read_prefs("relay")
    if not r.get("canal") or not r.get("chave"):
        result("Outros dispositivos: viagem de mota dá pontos", False, f"sem código: {r}")
        return
    canal, key = r["canal"], b64d(r["chave"])
    now = device_ms()
    # Uma viagem de 30 min feita há 1 h, depois de ligar (a ligação passa a ter 2 h).
    edit_prefs("relay", {"desde": ("long", now - 2 * 3600_000), "ultimo": ("string", None)})
    trip = {"v": 1, "tipo": "mota", "id": "teste-" + secrets.token_hex(4), "inicio": now - 90 * 60_000,
            "fim": now - 60 * 60_000, "minutos": 30, "km": 20.0, "disp": "Tablet de teste"}
    nonce = secrets.token_bytes(12)
    sealed = b64e(nonce + AESGCM(key).encrypt(nonce, json.dumps(trip).encode(), None))
    urllib.request.urlopen(urllib.request.Request(f"https://ntfy.sh/{canal}", data=sealed.encode(), method="POST"),
                           timeout=30).read()
    b0 = bank()
    b1 = b0
    for _ in range(4):  # o ntfy.sh às vezes demora: tenta até ~60 s
        start(4, 5, "p-dispositivos-2")
        time.sleep(15)
        b1 = bank()
        if b1 - b0 >= 150:
            break
    replies = []
    try:
        raw = urllib.request.urlopen(f"https://ntfy.sh/{canal}-r/json?poll=1&since=all", timeout=30).read().decode()
        for line in raw.splitlines():
            m = json.loads(line)
            if m.get("event") == "message":
                blob = b64d(m["message"])
                replies.append(json.loads(AESGCM(key).decrypt(blob[:12], blob[12:], None)))
    except Exception as ex:
        replies.append(f"erro: {ex}")
    result("Outros dispositivos: viagem de mota de 30 min = +150", b1 - b0 >= 150, f"saldo {b0} → {b1} · resposta: {replies}")


def timer():
    sh("am", "start", "-n", f"{PKG}/.DoActivity")
    time.sleep(3)
    e = edit_texts()
    if e:
        type_into(e[0], "Teste do temporizador")
    tap_node(by_text("Começar", scroll=3), 3)
    screenshot("p-temporizador")
    emit("p-temporizador")
    sh("input", "keyevent", "3")
    time.sleep(5)
    top = sh("dumpsys", "activity", "activities")
    resumed = [l.strip() for l in top.splitlines() if "ResumedActivity" in l][:2]
    result("Temporizador: não deixa sair (volta ao temporizador)", any("DoActivity" in l for l in resumed), " | ".join(resumed)[:200])
    tap_node(by_text("Parar", scroll=3), 2)
    tap_node(find(lambda n: n.get("text", "") == "Parar" and n.get("resource-id", "") == "android:id/button1"), 2)
    time.sleep(2)


def no_free_points():
    """Marcar, gastar, desmarcar e marcar outra vez não pode dar pontos segunda vez."""
    edit_prefs("bloqueio", {"missions": ("string", "90|Teste pontos|1,2,3,4,5,6,7@1||"), "bankMs": ("long", 0)})
    start(5, None, "p-desmarcar")
    box = lambda: find(lambda n: n.get("class", "").endswith("CheckBox"))
    ok = tap_node(box(), 3)
    b1 = bank()
    edit_prefs("bloqueio", {"bankMs": ("long", 0)})
    start(5, None, "p-desmarcar")
    ok = tap_node(box(), 3) and ok
    b2 = bank()
    ok = tap_node(box(), 3) and ok
    b3 = bank()
    done = [x for x in read_prefs().get("missionsDone", []) or []]
    result("Pontos: gastar, desmarcar e marcar não dá outra vez", ok and b1 >= 50 and b2 == 0 and b3 == 0,
           f"1.ª vez +{b1} · desmarcada {b2} · marcada outra vez {b3} · {done}")


def stuck_timer():
    """Temporizador depois de a app ir abaixo: continua se ainda houver tempo, acaba se já passou."""
    now = device_ms()
    edit_prefs("bloqueio", {"doStart": ("long", now - 60_000), "doUntil": ("long", now + 20 * 60_000),
                            "doName": ("string", "Continua"), "doKey": ("string", "")})
    start(5, None, "p-continua")
    time.sleep(14)
    alive = "DoService" in sh("dumpsys", "activity", "services", PKG)
    now = device_ms()
    edit_prefs("bloqueio", {"doStart": ("long", now - 3 * 3_600_000), "doUntil": ("long", now - 2 * 3_600_000),
                            "doName": ("string", "Preso"), "doKey": ("string", "")})
    start(5, None, "p-preso")
    time.sleep(14)
    left = read_prefs().get("doStart")
    result("Temporizador: continua depois de a app ir abaixo e não fica preso", alive and left in (None, "0"),
           f"serviço a correr={alive} · doStart={left}")


def diagnostics():
    start(4, 8, "p-diagnostico")
    rows = []
    for _ in range(3):
        rows += [t for t in texts() if t not in rows]
        swipe_up()
    print("Está tudo a funcionar?\n  " + "\n  ".join(rows), flush=True)


def local_link():
    """Rota Curva no mesmo telemóvel: chama a ligação do LOCK Down como a app dela faz (LockDown.java)."""
    now = device_ms()
    out = sh("content", "call", "--uri", "content://pt.lockdown.app.ligacoes", "--method", "atividade",
             "--extra", "tipo:s:mota", "--extra", "id:s:local-teste", "--extra", f"inicio:l:{now - 90 * 60_000}",
             "--extra", f"fim:l:{now - 60 * 60_000}", "--extra", "minutos:i:30")
    st = sh("content", "call", "--uri", "content://pt.lockdown.app.ligacoes", "--method", "estado")
    result("Ligação no mesmo telemóvel (como a Rota Curva): responde e fica à espera de aceitares",
           "pendente" in out and "pendente" in st, f"atividade: {out.strip()[:160]} · estado: {st.strip()[:80]}")


def kinds():
    """Caminhada não conta (nem gravada nem só pelas calorias); o treino de força da MetaboPulse conta: 3x(60-18) = 126."""
    edit_prefs("bloqueio", {"healthSince": ("long", device_ms() - 3 * 86_400_000), "detetarDesde3": ("long", 0)})
    start(3, 0, "p-tipos-antes")
    time.sleep(8)
    sh("input", "keyevent", "3")
    sh("am", "start", "-n", "com.duolingo/.FitActivity", "--ez", "tipos", "true")
    time.sleep(8)
    print(adb("logcat", "-d", "-s", "FAKEFIT")[-400:], flush=True)
    b0 = bank()
    edit_prefs("bloqueio", {"detetarDesde3": ("long", 0)})
    start(3, 0, "p-tipos")
    time.sleep(12)
    b1 = bank()
    p = read_prefs()
    rec = p.get("treinosRecentes") or ""
    result("Caminhada não conta; treino de força da MetaboPulse conta (+126)",
           120 <= b1 - b0 <= 130 and "MetaboPulse" in rec and "Caminhada" not in rec,
           f"saldo {b0} → {b1} · erro {p.get('healthError')} · {rec[-300:]}")
    start(4, 2, "p-tipos-def")
    head = find(lambda n: "Relógio e apps" in n.get("content-desc", "") and "abrir" in n.get("content-desc", ""), scroll=3)
    if head is not None:
        tap(head)
    tap_node(by_text("Ver o que chegou (7 dias)", scroll=4), 8)
    t = " | ".join(texts())
    screenshot("p-tipos-relatorio")
    emit("p-tipos-relatorio")
    walk = [l for l in t.replace(" | ", "\n").splitlines() if "Caminhada" in l]
    result("Ver o que chegou: a caminhada aparece como \"não conta\"", any("não conta" in l for l in walk), str(walk) + t[:300])
    tap_node(by_text("OK"))


def sleep_link():
    """Método "sono" (Rota Curva): só depois de aceite; 23:40-06:10 com 20 min acordado = 6 h 10."""
    def ask():
        return sh("content", "call", "--uri", "content://pt.lockdown.app.ligacoes", "--method", "sono").strip()

    sh("am", "start", "-n", "com.duolingo/.FitActivity", "--ez", "sono", "true")
    time.sleep(6)
    print(adb("logcat", "-d", "-s", "FAKEFIT")[-600:], flush=True)
    local = "horas" not in sh("content", "call", "--uri", "content://pt.lockdown.app.ligacoes", "--method", "estado")
    sh("content", "call", "--uri", "content://pt.lockdown.app.ligacoes", "--method", "atividade",
       "--extra", "tipo:s:mota", "--extra", "id:s:sono-teste", "--extra", f"inicio:l:{device_ms() - 90 * 60_000}",
       "--extra", f"fim:l:{device_ms() - 60 * 60_000}", "--extra", "minutos:i:30")
    before = ask()
    t = device_ms()
    six = t - t % 86_400_000 + 370 * 60_000
    due = "06:10" if six <= t - 600_000 else None  # de madrugada a noite de teste acaba há 10 min
    start(3, 0, "p-sono")
    time.sleep(8)
    still = ask()
    start(4, 5, "p-sono-ligacoes")
    accept = by_text("Aceitar", scroll=6)
    screenshot("p-sono-aceitar")
    emit("p-sono-aceitar")
    ok = tap_node(accept, 3)
    after = ask()
    screenshot("p-sono-aceite")
    emit("p-sono-aceite")
    m = re.search(r"horas=([0-9.]+)", after)
    w = re.search(r"acordou=(\d+)", after)
    hours = float(m[1]) if m else 0
    woke = time.strftime("%H:%M", time.gmtime(int(w[1]) / 1000)) if w else "?"
    if due is None and w and 9 * 60_000 <= t - int(w[1]) <= 13 * 60_000:
        due = woke
    result("Sono para a Rota Curva: 6 h 10 e acordou às 06:10, só depois de aceite",
           local and ok and "horas" not in before and "horas" not in still and abs(hours - 6.1667) < 0.02 and woke == due,
           f"antes={before} · por aceitar={still} · aceite={after} · acordou {woke} · {read_prefs().get('noite')}")
    # desligar a ligação: deixa logo de responder
    # (pode haver outros cartões, ex.: "Tablet de teste": o interruptor certo é o primeiro abaixo de "root")
    card = find(lambda n: n.get("text", "").endswith(" root"), scroll=5)
    if card is not None and center(card)[1] > screen()[1] * 0.5:
        swipe_up()
        card = find(lambda n: n.get("text", "").endswith(" root"))
    y = center(card)[1] if card is not None else 0
    sw = [n for n in nodes(dump()) if n.get("class", "").endswith("Switch") and center(n)[1] > y]
    off = tap_node(min(sw, key=lambda n: center(n)[1]) if sw else None, 3)
    end = ask()
    result("Sono: com a ligação desligada não responde", off and "horas" not in end, f"desligou={off} · {end}")


def language():
    """Idioma inglês: o modelo é transferido no telemóvel e a app aparece traduzida."""
    edit_prefs("bloqueio", {"idioma": ("string", "en")})
    start(4, None, "en-definicoes")
    seen = []
    ok_gloss = ok_ml = False
    for _ in range(18):  # até 3 min para transferir o idioma
        seen = texts()
        ok_gloss = "Settings" in seen
        ok_ml = any(s.startswith("Is everything") or s.startswith("Everything") for s in seen)
        if ok_gloss and ok_ml:
            break
        time.sleep(10)
        start(4, None, "en-definicoes")
    files = sh("ls", "-l", f"/data/data/{PKG}/files/idiomas/")
    result("Idioma inglês: separadores e frases traduzidas", ok_gloss and ok_ml,
           f"{' | '.join(seen)[:260]} · ficheiros: {files.strip()[:120]}")
    for tab, s, label in [(3, 0, "en-treino"), (5, None, "en-missoes"), (1, 0, "en-despertar"), (2, None, "en-bloquear"),
                          (4, 10, "en-idioma"), (3, 2, "en-progresso")]:
        start(tab, s, label)
        check("idioma › " + label)
    edit_prefs("bloqueio", {"idioma": ("string", "pt")})


def onboarding():
    """Instalação nova: a primeira abertura guiada aparece e chega ao fim com Seguinte/Pronto."""
    seen = []
    for i in range(6):
        screenshot(f"guia-{i}")
        emit(f"guia-{i}")
        b = find(lambda n: n.get("text", "") in ("Começar", "Seguinte", "Pronto"), scroll=3)
        if b is None:
            break
        seen.append(b.get("text"))
        tap_node(b, 2)
    p = read_prefs()
    result("Primeira abertura guiada", p.get("onboarded") == "true" and "Pronto" in seen, f"botões {seen} · onboarded={p.get('onboarded')}")


def points_tests():
    # O ecrã inteiro das missões tapava o Duolingo falso: desligado só no teste.
    edit_prefs("bloqueio", {"coverDelay": ("int", -1)})
    for name, f in [("presente", gift), ("agua", water), ("loja", shop), ("ginasio", gym), ("leitura", reading),
                    ("dispositivos", relay), ("temporizador", timer), ("sem_fim", no_free_points), ("preso", stuck_timer), ("duolingo", duolingo), ("relogio", health), ("futebol", football), ("tipos", kinds), ("duo_min", duolingo_minutes), ("vpn", vpn), ("diagnostico", diagnostics),
                    ("ligacao_local", local_link), ("sono", sleep_link), ("idioma", language)]:
        if PARTE in ("vpn", "sono", "tipos") and name != PARTE:
            continue
        print(f"== pontos: {name}", flush=True)
        try:
            f()
        except Exception as ex:
            result(name, False, f"o teste falhou: {ex!r}")
        check("pontos › " + name)
        sh("input", "keyevent", "3")
        time.sleep(2)
    print("\n### Pontos")
    for name, ok, detail in results:
        print(f"{'PASSOU' if ok else 'FALHOU'}  {name}  ({detail[:200]})")
    print(f"### {sum(1 for r in results if r[1])} passou, {sum(1 for r in results if not r[1])} falhou\n", flush=True)



def main():
    apk = sys.argv[1]
    print(adb("root"), flush=True)
    adb("wait-for-device")
    time.sleep(3)
    print(adb("install", "-r", "-g", apk), flush=True)
    if len(sys.argv) > 2:
        print(adb("install", "-r", "-g", sys.argv[2]), flush=True)
        for perm in ["READ_EXERCISE", "READ_ACTIVE_CALORIES_BURNED", "READ_TOTAL_CALORIES_BURNED",
                     "READ_HEALTH_DATA_IN_BACKGROUND", "READ_SLEEP", "READ_HEART_RATE"]:
            print(perm, sh("pm", "grant", PKG, "android.permission.health." + perm).strip(), flush=True)
        for perm in ["WRITE_EXERCISE", "WRITE_ACTIVE_CALORIES_BURNED", "WRITE_TOTAL_CALORIES_BURNED", "WRITE_SLEEP"]:
            print(perm, sh("pm", "grant", "com.duolingo", "android.permission.health." + perm).strip(), flush=True)
    sh("appops", "set", PKG, "GET_USAGE_STATS", "allow")
    sh("appops", "set", PKG, "SYSTEM_ALERT_WINDOW", "allow")
    sh("settings", "put", "global", "auto_time", "1")
    adb("logcat", "-c")
    adb("logcat", "-b", "crash", "-c")

    start(label="arranque")
    try:
        onboarding()
    except Exception as ex:
        result("Primeira abertura guiada", False, f"o teste falhou: {ex!r}")
        edit_prefs("bloqueio", {"onboarded": ("boolean", "true")})
    if PARTE != "ecras":
        points_tests()
    # separadores principais: 1 Despertar, 2 Bloquear, 3 Treino, 5 Missões, 4 Definições
    plan = [
        (1, [0, 1, 2], "despertar"),
        (2, [None], "bloquear"),
        (3, [0, 1, 2], "treino"),
        (5, [None], "missoes"),
        (4, list(range(0, 11)), "definicoes"),
    ]
    if PARTE in ("pontos", "vpn", "sono", "tipos"):
        plan = []
    for tab, sections, name in plan:
        for s in sections:
            label = f"{name}-{s}" if s is not None else name
            print(f"== {label}", flush=True)
            start(tab, s, label)
            expand_everything(label)
            if name == "missoes":
                tap_text("+1 copo", label, back=False)
                tap_text("Estou a fazer outra coisa", label)
            if name == "despertar" and s == 0:
                tap_text("Planear amanhã", label)
                tap_text("Mudar", label)
            if name == "treino" and s == 0:
                tap_text("Ler", label)
            # sair e voltar (pausa/retoma da app): o ecrã de bloqueio pode aparecer por cima de outra app
            sh("input", "keyevent", "3")
            time.sleep(3)
            check(label + " › ecrã inicial")
            start(tab, s, label + "-volta")
    # abrir uma app que não seja o LOCK Down (o bloqueio/ecrã das missões pode aparecer)
    sh("am", "start", "-a", "android.settings.SETTINGS")
    time.sleep(5)
    check("abrir outra app")
    sh("screencap", "-p", "/sdcard/outra.png")
    adb("pull", "/sdcard/outra.png", f"{OUT}/outra.png")

    # rodar o ecrã: a app deve ficar na vertical sem fechar
    sh("settings", "put", "system", "accelerometer_rotation", "0")
    sh("settings", "put", "system", "user_rotation", "1")
    time.sleep(3)
    check("rodar o ecrã")
    sh("settings", "put", "system", "user_rotation", "0")

    time.sleep(20)  # deixa o serviço do bloqueio trabalhar um bocado
    check("serviço em segundo plano")
    full = adb("logcat", "-d")
    open(f"{OUT}/logcat.txt", "w").write(full)
    errs = [l for l in full.splitlines() if " E AndroidRuntime" in l or "FATAL" in l or (PKG in l and " E " in l)]
    open(f"{OUT}/erros.txt", "w").write("\n".join(errs))
    print("\n".join(errs[-80:]))
    print(f"\n### {len(crashes)} erro(s) que fecharam a app")
    for where, log in crashes:
        print(f"--- {where}\n{log[:3000]}")
    failed = [r for r in results if not r[1]]
    if failed:
        print("\n### Pontos que FALHARAM:\n" + "\n".join(f"- {n}: {d[:300]}" for n, _, d in failed))
    sys.exit(1 if crashes or failed else 0)


main()
