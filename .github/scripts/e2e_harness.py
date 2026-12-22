"""End-to-end test of the Android port on an emulator, driven over adb like a person would:
the app is launched normally, the system binds the accessibility service, the on-device Python brain runs a
scripted model, and real taps/typing land in a real field. Prints PASS/FAIL per check, exits non-zero on failure."""
import asyncio, hashlib, hmac, json, os, shlex, subprocess, sys, time

PKG = "io.freefall.android"
SCRIPT_PATH = f"/data/data/{PKG}/files/script.txt"
fails = []


def adb(*args, input=None, timeout=60):
    cmd = ["adb"] + list(args)
    r = subprocess.run(cmd, input=input, capture_output=True, timeout=timeout)
    return r.stdout.decode("utf-8", "replace") + r.stderr.decode("utf-8", "replace")


def sh(cmd, **kw):
    return adb("shell", cmd, **kw)


def bc(cmd, **extras):
    parts = ["am", "broadcast", "-n", f"{PKG}/io.freefall.app.DebugControl", "--es", "cmd", cmd]
    for k, v in extras.items():
        parts += ["--es", k, str(v)]
    return sh(" ".join(shlex.quote(p) for p in parts))


def probe():
    out = bc("probe")
    if "Broadcast completed" not in out:
        print("broadcast problem:", out.strip()[:300], flush=True)
    time.sleep(0.5)
    raw = sh(f"run-as {PKG} cat files/probe.json")
    try:
        return json.loads(raw)
    except Exception:
        return {"acc": False, "running": False, "status": "?", "detail": raw[:200], "box": None}


def wait(desc, pred, timeout=60, every=1.0):
    end = time.time() + timeout
    p = {}
    while time.time() < end:
        p = probe()
        if pred(p):
            return p
        time.sleep(every)
    return {**p, "_timeout": desc}


def check(name, ok, info=""):
    print(("PASS " if ok else "FAIL ") + name + (f"  [{info}]" if info and not ok else ""), flush=True)
    if not ok:
        fails.append(name)
    return ok


def write_script(*replies):
    data = "\n---\n".join(replies).encode()
    subprocess.run(["adb", "shell", f"run-as {PKG} sh -c 'cat > files/script.txt'"], input=data, capture_output=True, timeout=30)
    bc("setenv", name="FREEFALL_FAKE_SCRIPT_FILE", value=SCRIPT_PATH)


def start_agent(mode):
    bc("config", provider="fake:script", mode=mode, consent="1" if mode == "drive" else "0")
    bc("start")
    p = wait(f"ready ({mode})", lambda p: str(p.get("status", "")).startswith("Ready"), timeout=420)
    check(f"agent ready in {mode} mode", str(p.get("status", "")).startswith("Ready"), json.dumps(p)[:600])
    return p


def stop_agent():
    bc("shutdown")
    wait("agent stopped", lambda p: not p.get("running"), timeout=30)


def run_task(text, until="Done", timeout=90):
    bc("submit", text=text)
    return wait(f"task {text!r} -> {until}", lambda p: p.get("status") == until, timeout=timeout)


def box():
    t = probe().get("box")
    return "" if t is None else t


# ---- owner-token handshake against the real on-device brain ----
def proof(token, role, nonce):
    return hmac.new(token.encode(), (role + nonce).encode(), hashlib.sha256).hexdigest()


async def handshake(token, nonce, send_proof, wrong=False):
    import websockets
    data = {"client": "harness/1.0", "displays": [{"id": 1, "width_pt": 540.0, "height_pt": 1170.0, "scale": 1.0, "origin": [0.0, 0.0]}],
            "modes": ["dry-run"], "mode": "dry-run", "input_backend": "dry-run", "capabilities": [], "platform": "android"}
    if send_proof:
        data["owner_nonce"] = nonce
        data["owner_proof"] = proof("0" * 64 if wrong else token, "freefall owner app\n", nonce)
    try:
        async with websockets.connect("ws://127.0.0.1:18765/v1/session", max_size=None, open_timeout=10) as ws:
            await ws.send(json.dumps({"type": "session.create", "id": "evt_0000000000000001", "ts": 0.0, "data": data}))
            for _ in range(5):
                msg = json.loads(await asyncio.wait_for(ws.recv(), 10))
                if msg.get("type") == "session.created":
                    return msg["data"]
            return None
    except Exception as e:  # closed, refused, timed out
        return {"_closed": repr(e)[:120]}


def shot(name):
    r = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60)
    open(f"shot_{name}.png", "wb").write(r.stdout)


def tap_tab(i):
    import re
    m = re.search(r"(\d+)x(\d+)", sh("wm size"))
    w, h = (int(m.group(1)), int(m.group(2))) if m else (1080, 2400)
    sh(f"input tap {int(w * (2 * i + 1) / 6)} {h - 150}")
    time.sleep(1.2)


def design_shots():
    """Screenshots of the real product UI for review (light and dark), not part of pass/fail."""
    sh("cmd uimode night no")
    sh(f"am start -n {PKG}/io.freefall.app.MainActivity")
    time.sleep(3)
    shot("home_setup_light")
    tap_tab(1); shot("models_light")
    tap_tab(2); shot("activity_empty_light")
    tap_tab(0)
    sh("cmd uimode night yes"); time.sleep(2)
    shot("home_setup_dark")
    tap_tab(1); shot("models_dark")
    bc("config", provider="fake:script", mode="dry-run", consent="0")
    bc("start")
    wait("ready for shots", lambda p: str(p.get("status", "")).startswith("Ready"), timeout=300)
    tap_tab(0); time.sleep(1.5); shot("home_ready_dark")
    write_script('wait 5000\ndone "x"\n')
    bc("submit", text="show something slow")
    time.sleep(2.5); shot("home_working_dark")
    bc("stopall"); time.sleep(1.5); shot("home_stopped_dark")
    tap_tab(2); time.sleep(1); shot("activity_dark")
    sh("cmd uimode night no"); time.sleep(2)
    tap_tab(0); time.sleep(1.5); shot("home_stopped_light")
    stop_agent()


def real_model_test():
    """The real Gemini model (seeded key) reads the screen and operates the phone: no script, no instant shortcut."""
    if not os.environ.get("FREEFALL_SEED_GEMINI"):
        print("SKIP real model: this build has no seeded key", flush=True)
        return
    sh(f"am force-stop {PKG}"); time.sleep(2)
    svc = f"{PKG}/io.freefall.app.AgentAccessibilityService"
    sh("settings put secure enabled_accessibility_services null"); time.sleep(1)
    sh(f"settings put secure enabled_accessibility_services {svc}"); sh("settings put secure accessibility_enabled 1")
    sh(f"am start -n {PKG}/io.freefall.app.BenchActivity"); time.sleep(4)
    p = wait("service bound again", lambda p: p.get("acc"), timeout=90)
    check("real-model run: accessibility service bound", bool(p.get("acc")), json.dumps(p)[:300])
    bc("config", provider="gemini:gemini-3.1-flash-lite", mode="drive", consent="1")
    bc("clearbox"); bc("pad"); time.sleep(0.5); bc("reveal"); time.sleep(1.5)
    bc("start")
    p = wait("real brain ready", lambda p: str(p.get("status", "")).startswith("Ready"), timeout=420)
    check("real-model run: agent ready (seeded Gemini key)", str(p.get("status", "")).startswith("Ready"), json.dumps(p)[:600])
    bc("submit", text="Put the word hello into the empty text field on this screen.")
    p = wait("model typed", lambda p: "hello" in (p.get("box") or "").lower(), timeout=240, every=2.0)
    check("real Gemini read the screen, tapped the field and typed into it", "hello" in (p.get("box") or "").lower(), json.dumps(p)[:900])
    stop_agent()


def main():
    sh("pm grant io.freefall.android android.permission.POST_NOTIFICATIONS")
    sh("input keyevent 82")
    print(sh(f"am start -n {PKG}/io.freefall.app.BenchActivity").strip()[:300], flush=True)
    time.sleep(4)
    p = wait("accessibility service bound", lambda p: p.get("acc"), timeout=120)
    if not check("accessibility service is bound by the system", bool(p.get("acc")), json.dumps(p)[:500]):
        sh(f"dumpsys accessibility | grep -iE 'freefall|Enabled|Bound' | head -20")
        return
    bc("pad"); time.sleep(0.5); bc("reveal"); time.sleep(1.5)   # bring the field fully on screen
    p = probe()
    fx, fy = p.get("fx"), p.get("fy")
    check("task box located on screen", fx is not None and fy is not None, json.dumps(p)[:300])
    type_it = f'click {fx} {fy}\nwait 400\ntype "hello from Freefall"\ndone "typed"\n'

    # 1. Plan only: a scripted plan is planned and nothing is touched.
    start_agent("dry-run")
    write_script(type_it)
    run_task("put a friendly greeting in the message box")
    time.sleep(1)
    check("plan-only run finished", probe().get("status") == "Done", json.dumps(probe())[:500])
    check("plan-only posts nothing", box() == "", box())

    # 2. Stop mid-plan: the rest of the plan never runs (its final `done` would make the status Done).
    write_script('wait 6000\ndone "x"\n')
    bc("submit", text="a slow job")
    time.sleep(1.5)
    bc("stopall")
    p = wait("Stopped", lambda p: p.get("status") == "Stopped", timeout=15)
    check("Stop reaches 'Stopped'", p.get("status") == "Stopped", json.dumps(p)[:400])
    time.sleep(8)
    check("after Stop the queued plan never completes", probe().get("status") == "Stopped", json.dumps(probe())[:400])
    stop_agent()

    # 3. A real accessibility tap (the agent's click) focuses the field.
    bc("reveal"); time.sleep(1.5)
    p = probe()
    check("field is not focused before the tap", not p.get("focused"), json.dumps(p)[:300])
    bc("tap", x=p["sx"], y=p["sy"])
    p = wait("focus after tap", lambda p: p.get("focused"), timeout=15)
    check("a real accessibility tap focused the field", bool(p.get("focused")), json.dumps(p)[:500])

    # 4. Acting through the brain with no model (instant commands): type, scroll, open an app.
    start_agent("drive")
    run_task('type "hello from Freefall"')
    p = wait("typed text", lambda p: p.get("box") == "hello from Freefall", timeout=15)
    check("brain -> client -> accessibility typed into the focused field", p.get("box") == "hello from Freefall", json.dumps(p)[:700])
    before = probe().get("scrolly", 0)
    run_task("scroll down")
    p = wait("scrolled", lambda p: p.get("scrolly", 0) > before, timeout=15)
    check("a swipe gesture scrolled the screen", p.get("scrolly", 0) > before, f"before={before} " + json.dumps(p)[:500])
    run_task("open settings")
    time.sleep(2)
    focus = sh("dumpsys window | grep -E 'mCurrentFocus'")
    check("open \"Settings\" brought Settings to the front", "settings" in focus.lower(), focus.strip()[:200])
    sh("input keyevent KEYCODE_HOME")
    stop_agent()

    # 5. The brain serves only the app that holds the owner token.
    adb("forward", "tcp:18765", "tcp:8765")
    token = sh(f"run-as {PKG} cat files/owner_token").strip()
    check("debug build exposes the owner token to the harness", len(token) == 64, token[:8])
    nonce = "Zq8mWp3nXr5tYv7aBc9dEf2gHj4kLs6M"
    ok = asyncio.run(handshake(token, nonce, True))
    check("brain on the phone proves the owner token and opens a session",
          bool(ok) and ok.get("owner_proof") == proof(token, "freefall owner brain\n", nonce) and ok.get("brain", "").startswith("freefall"), str(ok)[:300])
    bad = asyncio.run(handshake(token, nonce, False))
    check("a client without the token gets no session", bad is None or "session" not in bad, str(bad)[:300])
    wrong = asyncio.run(handshake(token, nonce, True, wrong=True))
    check("a client with a wrong token gets no session", wrong is None or "session" not in wrong, str(wrong)[:300])
    try:
        design_shots()
    except Exception as e:
        print("design shots skipped:", repr(e)[:200], flush=True)
    real_model_test()


if __name__ == "__main__":
    try:
        main()
    except Exception as e:
        check(f"harness crashed: {e!r}", False)
    print(f"\n{'ALL PASSED' if not fails else str(len(fails)) + ' FAILED: ' + ', '.join(fails)}")
    sys.exit(1 if fails else 0)
