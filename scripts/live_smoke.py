"""Live check of every configured model and of failover, with real keys (CI only: keys come from secrets).

Prints PASS/FAIL lines. Never prints a key: errors go through freefall.redact and only their first line is shown.
"""
import asyncio
import io
import os
import sys

from PIL import Image

from freefall.config import Config
from freefall.providers import get_provider
from freefall.redact import redact
from freefall.types import Frame, Message

fails: list[str] = []


def check(name: str, ok: bool, info: str = "") -> bool:
    print(("PASS " if ok else "FAIL ") + name + (f"  [{redact(info)[:160]}]" if info and not ok else ""), flush=True)
    if not ok:
        fails.append(name)
    return ok


def red_frame() -> Frame:
    buf = io.BytesIO()
    Image.new("RGB", (96, 96), (220, 20, 20)).save(buf, "JPEG")
    return Frame(buf.getvalue(), 96, 96, 0.0)


async def ask(provider, text: str, images=()) -> str:
    out = []
    async for d in provider.stream([Message("user", text)], images=images, max_tokens=60):
        out.append(d)
    return "".join(out).strip()


async def main() -> None:
    web = os.environ.get("WEB2API_BASE_URL", "").rstrip("/")
    if web:
        os.environ["FREEFALL_WEB2API_BASE_URL"] = web + "/v1"
    models = [
        ("gemini", "gemini:gemini-3.1-flash-lite", "GEMINI_API_KEY"),
        ("groq", "groq:qwen/qwen3.8-27b", "GROQ_API_KEY"),
        ("web2api", "web2api:gemini-3.1-pro-enhanced", "WEB2API_API_KEY"),
    ]
    live = []
    for label, spec, env in models:
        if not os.environ.get(env):
            print(f"SKIP {label}: no key in this environment")
            continue
        cfg = Config()
        for fn, kind in ((lambda p: ask(p, "Reply with the single word: ok"), "text"),
                         (lambda p: ask(p, "What colour is this image? One word.", [red_frame()]), "image")):
            try:
                reply = await asyncio.wait_for(fn(get_provider(spec, cfg)), 90)
                ok = bool(reply) and (kind == "text" or "red" in reply.lower())
                check(f"{label} {kind}", ok, reply[:80] if not ok else "")
                if ok and kind == "text":
                    live.append(spec)
            except Exception as e:  # noqa: BLE001
                check(f"{label} {kind}", False, f"{type(e).__name__}: {str(e).splitlines()[0] if str(e) else ''}")
    # Failover for real: the primary's key is refused, the chain carries on with the next live model.
    if len(live) >= 2 and "gemini:gemini-3.1-flash-lite" in live:
        good = os.environ["GEMINI_API_KEY"]
        os.environ["GEMINI_API_KEY"] = "AQ.invalid-key-for-the-failover-test"
        os.environ["FREEFALL_FALLBACKS"] = ",".join(s for s in live if not s.startswith("gemini:"))
        try:
            p = get_provider("gemini:gemini-3.1-flash-lite", Config())
            reply = await asyncio.wait_for(ask(p, "Reply with the single word: ok"), 120)
            check("failover: refused primary -> next live model answered", bool(reply) and p.name != "gemini:gemini-3.1-flash-lite", f"served by {p.name}")
            print(f"INFO failover served by {p.name}; switches: {[(a, b, r) for a, b, r in p.switches]}")
        except Exception as e:  # noqa: BLE001
            check("failover: refused primary -> next live model answered", False, f"{type(e).__name__}: {str(e).splitlines()[0] if str(e) else ''}")
        finally:
            os.environ["GEMINI_API_KEY"] = good
            os.environ.pop("FREEFALL_FALLBACKS", None)
    else:
        print("SKIP failover: needs gemini plus one more live model")


if __name__ == "__main__":
    asyncio.run(main())
    print("\n" + ("ALL PASSED" if not fails else f"{len(fails)} FAILED: " + ", ".join(fails)))
    sys.exit(1 if fails else 0)
