"""Model failover (providers/failover.py): limits, quotas, outages and refused keys move the turn to the
next model; a started reply never moves; cooldowns are remembered; models that cannot see are skipped."""

import asyncio

import pytest

from freefall.providers.base import ProviderError
from freefall.types import Frame
from freefall.providers.failover import FailoverProvider, classify


class Scripted:
    def __init__(self, name, steps, supports_images=True):
        self.name, self.steps, self.supports_images, self.calls = name, list(steps), supports_images, 0

    async def stream(self, messages, *, images=(), tools=(), max_tokens=800):
        self.calls += 1
        step = self.steps.pop(0) if len(self.steps) > 1 else self.steps[0]
        if isinstance(step, BaseException):
            raise step
        for piece in step:
            if isinstance(piece, BaseException):
                raise piece
            yield piece


class Clock:
    def __init__(self):
        self.t = 1000.0

    def __call__(self):
        return self.t

    async def sleep(self, s):
        self.t += s


def run(coro):
    return asyncio.run(coro)


async def collect(p, **kw):
    return "".join([d async for d in p.stream([], **kw)])


def chain(*providers, clock=None, **kw):
    clock = clock or Clock()
    by_name = {p.name: p for p in providers[1:]}
    return FailoverProvider(providers[0], [p.name for p in providers[1:]], lambda s: by_name[s], clock=clock, sleep=clock.sleep, **kw), clock


def err(status, msg="x", retry_after=None):
    return ProviderError(f"HTTP {status}: {msg}", status=status, retry_after=retry_after)


def test_a_rate_limit_moves_the_turn_to_the_next_model_and_back_after_the_cooldown():
    a, b = Scripted("a", [err(429, "slow down", 30), ["A"]]), Scripted("b", [["B"]])
    p, clock = chain(a, b)
    assert run(collect(p)) == "B" and p.name == "b" and a.calls == 1
    assert run(collect(p)) == "B" and a.calls == 1, "a is cooling: not asked again"
    clock.t += 31
    assert run(collect(p)) == "A" and p.name == "a"


def test_a_daily_quota_cools_for_long_and_an_outage_for_short():
    assert classify(err(429, "You exceeded your current quota, please check your plan and billing")) == ("quota", 900.0)
    assert classify(err(429, "slow down")) == ("limit", 60.0)
    assert classify(err(429, "x", 7)) == ("limit", 7.0)
    assert classify(err(503)) == ("outage", 30.0)
    assert classify(err(401)) == ("auth", 3600.0)
    assert classify(err(403, "quota exceeded")) == ("quota", 900.0)
    assert classify(err(404, "model not found")) == ("missing", 3600.0)
    assert classify(err(400, "bad request")) is None
    assert classify(err(400, "API key not valid. Please pass a valid API key.")) == ("auth", 3600.0)


def test_a_bad_request_is_not_hidden_by_a_fallback():
    a, b = Scripted("a", [err(400, "invalid schema")]), Scripted("b", [["B"]])
    p, _ = chain(a, b)
    with pytest.raises(ProviderError):
        run(collect(p))
    assert b.calls == 0


def test_a_reply_that_has_started_is_never_spliced():
    a, b = Scripted("a", [["par", err(429)]]), Scripted("b", [["B"]])
    p, _ = chain(a, b)

    async def go():
        got = []
        async for d in p.stream([]):
            got.append(d)

    with pytest.raises(ProviderError):
        run(go())
    assert b.calls == 0


def test_models_that_cannot_see_are_skipped_for_a_screenshot_turn():
    a, b, c = Scripted("a", [err(429)]), Scripted("b", [["B"]], supports_images=False), Scripted("c", [["C"]])
    p, _ = chain(a, b, c)
    assert run(collect(p, images=[Frame(b"x", 10, 10, 0.0)])) == "C" and b.calls == 0
    assert run(collect(p)) == "B", "a still cooling; a text-only turn may use b"


def test_a_fallback_that_rejects_the_screenshot_is_cooled_and_skipped():
    a, b, c = Scripted("a", [err(429)]), Scripted("b", [err(400, "image input not supported")]), Scripted("c", [["C"]])
    p, _ = chain(a, b, c)
    assert run(collect(p, images=[Frame(b"x", 10, 10, 0.0)])) == "C"
    assert run(collect(p, images=[Frame(b"x", 10, 10, 0.0)])) == "C" and b.calls == 1


def test_everything_cooling_waits_for_the_soonest_once_then_gives_up():
    a, b = Scripted("a", [err(429, "x", 3), ["A"]]), Scripted("b", [err(429, "x", 5), ["B"]])
    p, clock = chain(a, b, max_wait_s=10)
    assert run(collect(p)) == "A", "waited 3s for a"
    assert clock.t >= 1003
    a2, b2 = Scripted("a2", [err(429, "x", 500)]), Scripted("b2", [err(429, "x", 500)])
    p2, _ = chain(a2, b2, max_wait_s=10)
    with pytest.raises(ProviderError):
        run(collect(p2))


def test_a_model_without_a_key_is_skipped_not_fatal():
    a = Scripted("a", [err(429)])

    def factory(spec):
        raise RuntimeError("no key for " + spec)

    p = FailoverProvider(a, ["nokey:model"], factory, clock=Clock(), sleep=Clock().sleep)
    with pytest.raises(ProviderError):
        run(collect(p))


def test_get_provider_wraps_only_with_fallbacks_set(monkeypatch):
    from freefall.config import Config
    from freefall.providers import get_provider

    monkeypatch.delenv("FREEFALL_FALLBACKS", raising=False)
    assert not isinstance(get_provider("groq:qwen/qwen3.8-27b", Config()), FailoverProvider)
    monkeypatch.setenv("FREEFALL_FALLBACKS", "groq:qwen/qwen3.8-27b, web2api:gemini-3.1-pro-enhanced")
    p = get_provider("gemini:gemini-3.1-flash-lite", Config())
    assert isinstance(p, FailoverProvider) and [e.spec for e in p.entries][1:] == ["groq:qwen/qwen3.8-27b", "web2api:gemini-3.1-pro-enhanced"]
    assert get_provider("fake:demo", Config()).name.startswith("fake"), "scripted models are never chained"
