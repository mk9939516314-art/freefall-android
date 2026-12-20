"""End-to-end test of the Android port on an emulator, driven over adb like a person would:
the app is launched normally, the system binds the accessibility service, the on-device Python brain runs a
scripted model, and real taps/typing land in a real field. Prints PASS/FAIL per check, exits non-zero on failure."""
import asyncio, hashlib, hmac, json, shlex, subprocess, sys, time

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


def main():
    sh("pm grant io.freefall.android android.permission.POST_NOTIFICATIONS")
    sh("input keyevent 82")
    print(sh(f"am start -n {PKG}/io.freefall.app.MainActivity").strip()[:300], flush=True)
    time.sleep(4)
    p = wait("accessibility service bound", lambda p: p.get("acc"), timeout=120)
    if not check("accessibility service is bound by the system", bool(p.get("acc")), json.dumps(p)[:500]):
        sh(f"dumpsys accessibility | grep -iE 'freefall|Enabled|Bound' | head -20")
        return
    p = probe()
    fx, fy = p.get("fx"), p.get("fy")
    check("task box located on screen", fx is not None and fy is not None, json.dumps(p)[:300])
    type_it = f'click {fx} {fy}\nwait 400\ntype "hello from Freefall"\ndone "typed"\n'

    # 1. Plan only: nothing is touched.
    start_agent("dry-run")
    write_script(type_it)
    run_task("put a friendly greeting in the message box")
    time.sleep(1)
    check("plan-only run finished", probe().get("status") == "Done", json.dumps(probe())[:500])
    check("plan-only posts nothing", box() == "", box())
    stop_agent()

    # 2. Act: a real tap focuses the field and the text lands in it.
    start_agent("drive")
    write_script(type_it)
    run_task("put a friendly greeting in the message box")
    p = wait("typed text", lambda p: p.get("box") == "hello from Freefall", timeout=15)
    check("a real tap + typing through accessibility filled the field", p.get("box") == "hello from Freefall", json.dumps(p)[:700])
    bc("clearbox")

    # 3. Stop mid-plan drops what has not run.
    write_script('wait 6000\ntype "SHOULD NOT APPEAR"\ndone "x"\n')
    bc("submit", text="slow")
    time.sleep(1.5)
    bc("stopall")
    p = wait("Stopped", lambda p: p.get("status") == "Stopped", timeout=15)
    check("Stop reaches 'Stopped'", p.get("status") == "Stopped", json.dumps(p)[:400])
    time.sleep(7)
    check("a stopped agent never types", "SHOULD NOT" not in box(), box())
    stop_agent()

    # 4. Open an app by name.
    start_agent("drive")
    write_script('open "Settings"\nwait 800\ndone "opened"\n')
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


if __name__ == "__main__":
    try:
        main()
    except Exception as e:
        check(f"harness crashed: {e!r}", False)
    print(f"\n{'ALL PASSED' if not fails else str(len(fails)) + ' FAILED: ' + ', '.join(fails)}")
    sys.exit(1 if fails else 0)
