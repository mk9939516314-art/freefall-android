"""Starts the unchanged upstream Freefall brain inside the Android app (Chaquopy).

The brain keeps a private control channel under ~/.freefall; on Android HOME is
the app's private files directory.
"""
import os


def serve(home: str, port: int = 8765) -> None:
    os.environ["HOME"] = home
    state = os.path.join(home, ".freefall")
    os.makedirs(state, mode=0o700, exist_ok=True)
    os.chmod(state, 0o700)
    from freefall.cli import main

    main(["serve", "--host", "127.0.0.1", "--port", str(port)])
