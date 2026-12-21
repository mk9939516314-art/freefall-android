"""Model failover: when a model's rate limit or quota runs out, planning goes on with the next one.

`FREEFALL_FALLBACKS` is a comma-separated list of provider specs tried in order after the primary
(`gemini:gemini-3.1-flash-lite,groq:qwen/qwen3.8-27b`). The rules:

* A turn is only moved to the next model when the failure happened before any text arrived. A reply that
  has started is never spliced onto another model's.
* A model that hit its limit is left alone for a cooldown (Retry-After when given, a minute for a rate
  limit, fifteen minutes when the message talks about a daily quota, an hour for a refused key or a
  missing model, thirty seconds for an outage), so a spent daily quota is not asked again every turn.
* Models that cannot read images are skipped for a turn that has a screenshot.
* When every model is cooling and the soonest comes back within `max_wait_s`, the turn waits for it once.
"""

from __future__ import annotations

import asyncio
import logging
import time
from collections.abc import AsyncIterator, Callable, Sequence
from typing import Any

from .base import Frame, Message, ProviderError, ToolSpec, _chain, _network, _status

log = logging.getLogger("freefall.failover")

_QUOTA_WORDS = ("quota", "billing", "insufficient", "per day", "daily", "exceeded your current", "credit")
_LIMIT_WORDS = _QUOTA_WORDS + ("rate limit", "rate_limit", "resource_exhausted", "resource exhausted", "too many requests")


def classify(exc: BaseException) -> tuple[str, float] | None:
    """(reason, cooldown seconds) for a failure another model could cover, None for one it could not
    (a bad request is bad for every model)."""
    for e in _chain(exc):
        text = str(e).lower()
        status = _status(e)
        if status == 429:
            wait = getattr(e, "retry_after", None)
            daily = any(w in text for w in _QUOTA_WORDS)
            return ("quota" if daily else "limit", float(wait) if wait else (900.0 if daily else 60.0))
        if status == 402:
            return "quota", 3600.0
        if status == 400 and any(w in text for w in ("api key not valid", "api_key_invalid", "invalid api key", "incorrect api key")):
            return "auth", 3600.0  # Gemini answers a bad key with 400
        if status in (401, 403):
            return ("quota", 900.0) if any(w in text for w in _QUOTA_WORDS) else ("auth", 3600.0)
        if status == 404:
            return "missing", 3600.0
        if status is not None and status >= 500:
            return "outage", 30.0
        if _network(e):
            return "outage", 30.0
        if status is None and any(w in text for w in _LIMIT_WORDS):
            return "limit", 60.0
    return None


class _Entry:
    def __init__(self, spec: str, factory: Callable[[str], Any], provider: Any = None) -> None:
        self.spec = spec
        self._factory = factory
        self._provider = provider
        self.until = 0.0
        self.reason = ""

    def provider(self) -> Any:
        if self._provider is None:
            self._provider = self._factory(self.spec)
        return self._provider

    def cool(self, reason: str, seconds: float, now: float) -> None:
        self.reason, self.until = reason, now + seconds


class FailoverProvider:
    """A provider that is a chain of providers. Looks like any one of them to the planner."""

    def __init__(
        self,
        primary: Any,
        fallback_specs: Sequence[str],
        factory: Callable[[str], Any],
        *,
        clock: Callable[[], float] = time.monotonic,
        sleep: Callable[[float], Any] = asyncio.sleep,
        max_wait_s: float = 10.0,
    ) -> None:
        self._clock, self._sleep, self.max_wait_s = clock, sleep, max_wait_s
        names = {getattr(primary, "name", "")}
        self.entries = [_Entry(getattr(primary, "name", "primary"), factory, primary)]
        for spec in fallback_specs:
            if spec and spec not in names:
                names.add(spec)
                self.entries.append(_Entry(spec, factory))
        self.active = 0
        self.switches: list[tuple[str, str, str]] = []  # (from, to, reason): for the log and tests

    # -- looks like the primary -------------------------------------------------------------
    @property
    def name(self) -> str:
        return self.entries[self.active].spec

    @property
    def supports_images(self) -> bool:
        return bool(getattr(self.entries[0].provider(), "supports_images", True))

    @property
    def supports_audio_in(self) -> bool:
        return bool(getattr(self.entries[0].provider(), "supports_audio_in", False))

    def __getattr__(self, item: str) -> Any:
        if item.startswith("_") or item in ("entries", "active"):
            raise AttributeError(item)
        return getattr(self.entries[self.active].provider(), item)

    async def warm(self) -> None:
        warm = getattr(self.entries[0].provider(), "warm", None)
        if callable(warm):
            await warm()

    # -- the chain --------------------------------------------------------------------------
    async def stream(
        self,
        messages: list[Message],
        *,
        images: Sequence[Frame] = (),
        tools: Sequence[ToolSpec] = (),
        max_tokens: int = 800,
    ) -> AsyncIterator[str]:
        errors: list[BaseException] = []
        for round_ in range(2):
            now = self._clock()
            for i, entry in enumerate(self.entries):
                if entry.until > now:
                    continue
                try:
                    provider = entry.provider()
                except Exception as exc:  # no such vendor, no key: not this model, not now
                    entry.cool("unavailable", 3600.0, now)
                    errors.append(exc)
                    continue
                if images and not getattr(provider, "supports_images", True):
                    continue
                started = False
                try:
                    async for delta in provider.stream(messages, images=images, tools=tools, max_tokens=max_tokens):
                        started = True
                        yield delta
                    if i != self.active:
                        self.switches.append((self.entries[self.active].spec, entry.spec, "back"))
                    self.active = i
                    return
                except Exception as exc:
                    if started:
                        raise  # never splice a half-written reply onto another model
                    verdict = classify(exc)
                    if verdict is None and i != 0 and images and _status(exc) in (400, 415, 422):
                        # A gateway or text-only model that cannot take a screenshot: not for this task's turns for a while.
                        verdict = ("incompatible", 600.0)
                    if verdict is None:
                        raise
                    reason, seconds = verdict
                    entry.cool(reason, seconds, self._clock())
                    errors.append(exc)
                    nxt = next((e.spec for e in self.entries[i + 1 :] if e.until <= self._clock()), None)
                    self.switches.append((entry.spec, nxt or "-", reason))
                    log.warning("model %s unavailable (%s), cooling %.0fs, next: %s", entry.spec, reason, seconds, nxt)
            now = self._clock()
            soonest = min((e.until for e in self.entries), default=now) - now
            if round_ == 0 and 0 < soonest <= self.max_wait_s:
                await self._sleep(soonest)
                continue
            break
        failed = next((e for e in reversed(errors) if isinstance(e, ProviderError)), None)
        if failed is not None:
            raise failed
        raise ProviderError("no model in the failover chain could take this turn (no key, or none reads images)") from (errors[-1] if errors else None)
