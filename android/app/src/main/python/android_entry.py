"""Starts the unchanged upstream Freefall brain inside the Android app (Chaquopy).

The brain keeps a private control channel under ~/.freefall; on Android HOME is the app's
private files directory. FREEFALL_OWNER_TOKEN (set by the app before this runs) makes the brain
serve only the app that proves it holds the token, so no other app on the phone can use it.
"""
import os


def set_env(name: str, value: str) -> None:
    """API keys arrive here so they never touch disk in the clear."""
    if value:
        os.environ[name] = value
    else:
        os.environ.pop(name, None)


def _write_config(home: str) -> None:
    """Settings the brain reads from ~/.config/freefall/config.toml (HOME is the app's private directory)."""
    stt = os.environ.get("FREEFALL_STT", "").strip()
    if not stt:
        return
    cfg_dir = os.path.join(home, ".config", "freefall")
    os.makedirs(cfg_dir, exist_ok=True)
    with open(os.path.join(cfg_dir, "config.toml"), "w", encoding="utf-8") as f:
        f.write('stt = "%s"\n' % stt.replace('"', ""))


def serve(home: str, port: int = 8765, provider: str = "") -> None:
    os.environ["HOME"] = home
    state = os.path.join(home, ".freefall")
    os.makedirs(state, mode=0o700, exist_ok=True)
    os.chmod(state, 0o700)
    _write_config(home)
    from freefall.cli import main

    argv = ["serve", "--host", "127.0.0.1", "--port", str(port)]
    if provider:
        argv += ["--app-provider", provider]
    main(argv)
