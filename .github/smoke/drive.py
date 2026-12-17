"""Passa pela app toda num emulador e mostra os erros que a fecham (FATAL EXCEPTION)."""
import os
import re
import subprocess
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


def swipe_up():
    sh("input", "swipe", "540", "1700", "540", "700", "350")
    time.sleep(1)


def swipe_top():
    for _ in range(4):
        sh("input", "swipe", "540", "700", "540", "1900", "200")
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
    args = ["am", "start", "-W", "-n", f"{PKG}/.MainActivity"]
    if tab is not None:
        args += ["--ei", "tab", str(tab)]
    if section is not None:
        args += ["--ei", "section", str(section)]
    sh(*args)
    time.sleep(4)
    close_dialogs()
    sh("screencap", "-p", f"/sdcard/{label}.png")
    adb("pull", f"/sdcard/{label}.png", f"{OUT}/{label}.png")
    check(label)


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


def main():
    apk = sys.argv[1]
    print(adb("install", "-r", "-g", apk), flush=True)
    sh("appops", "set", PKG, "GET_USAGE_STATS", "allow")
    sh("appops", "set", PKG, "SYSTEM_ALERT_WINDOW", "allow")
    sh("settings", "put", "global", "auto_time", "1")
    adb("logcat", "-c")
    adb("logcat", "-b", "crash", "-c")

    start(label="arranque")
    # separadores principais: 1 Despertar, 2 Bloquear, 3 Treino, 5 Missões, 4 Definições
    plan = [
        (1, [0, 1, 2], "despertar"),
        (2, [None], "bloquear"),
        (3, [0, 1, 2], "treino"),
        (5, [None], "missoes"),
        (4, list(range(0, 8)), "definicoes"),
    ]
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
    sys.exit(1 if crashes else 0)


main()
