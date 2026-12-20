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


def serve(home: str, port: int = 8765, provider: str = "") -> None:
    os.environ["HOME"] = home
    state = os.path.join(home, ".freefall")
    os.makedirs(state, mode=0o700, exist_ok=True)
    os.chmod(state, 0o700)
    from freefall.cli import main

    argv = ["serve", "--host", "127.0.0.1", "--port", str(port)]
    if provider:
        argv += ["--app-provider", provider]
    main(argv)
