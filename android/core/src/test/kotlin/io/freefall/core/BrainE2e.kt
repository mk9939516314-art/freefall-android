package io.freefall.core

import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

/**
 * The Kotlin client against the REAL Python brain (the fake-model script of the upstream repo).
 * Skipped unless FREEFALL_PYTHON names a Python with the brain installed.
 */
object BrainE2e {
    private class Brain(val proc: Process, val url: String) : AutoCloseable {
        override fun close() { proc.outputStream.close(); if (!proc.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) proc.destroyForcibly() }
    }

    private fun repo(): File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "clients/scripts/fake_brain.py").exists() }

    private fun brain(token: String? = null): Brain? {
        val py = System.getenv("FREEFALL_PYTHON") ?: run { println("skipped: set FREEFALL_PYTHON"); return null }
        val root = repo()
        val data = File(root, ".scratch/fake-brain-kt").also { it.mkdirs() }
        val pb = ProcessBuilder(py, File(root, "clients/scripts/fake_brain.py").path, "--data-dir", data.path).directory(root)
        listOf("OPENAI_API_KEY", "ANTHROPIC_API_KEY", "GEMINI_API_KEY", "OPENROUTER_API_KEY", "FREEFALL_OWNER_TOKEN").forEach { pb.environment().remove(it) }
        token?.let { pb.environment()["FREEFALL_OWNER_TOKEN"] = it }
        pb.redirectError(ProcessBuilder.Redirect.INHERIT)
        val p = pb.start()
        val line = BufferedReader(InputStreamReader(p.inputStream)).readLine() ?: error("fake brain printed nothing")
        check(line.startsWith("PORT ")) { "fake brain said <$line>" }
        return Brain(p, "ws://127.0.0.1:${line.removePrefix("PORT ").trim()}/v1/session")
    }

    private fun runDemo(c: Client) {
        c.captureOnce()
        c.sendText("show me a dry run")
        val deadline = System.currentTimeMillis() + 20_000
        var last = System.currentTimeMillis()
        while (System.currentTimeMillis() < deadline) {
            val ev = c.pump(100)
            if (ev is BrainEvent.TaskUpdated && ev.state == "done") return
            if (System.currentTimeMillis() - last > 500) { c.captureOnce(); last = System.currentTimeMillis() }
        }
        error("task did not finish: results ${c.results} log ${c.log}")
    }

    fun dryRunDemoWithTheRealBrainPostsNothing() {
        brain()?.use { b ->
            val f = Fakes(); val t = JdkWsTransport(b.url)
            val c = Client(ClientConfig("freefall-test/0.1"), t, f.backends)
            val created = c.start(5000)
            check(created.brain.startsWith("freefall/")) { "brain: ${created.brain}" }
            runDemo(c)
            check(c.results.size >= 4) { "results ${c.results}" }
            check(c.results.all { it.ok }) { "results ${c.results}" }
            check(c.results.any { it.observed?.get("planned").toString().contains("tap") }) { "the demo click was planned as a tap: ${c.results}" }
            check(c.said.any { it.contains("dry run") }) { "said ${c.said}" }
            check(f.input.posted.isEmpty()) { "dry-run posts nothing" }
            check(c.log.none { it.contains("bad_event") }) { "the brain accepted every event we sent: ${c.log}" }
            t.close()
        }
    }

    fun ownerOnlyBrainServesOnlyTheAppThatHoldsTheToken() {
        val token = Owner.newToken()
        brain(token)?.use { b ->
            val f = Fakes(); val t = JdkWsTransport(b.url)
            val c = Client(ClientConfig("freefall-test/0.1", ownerToken = token), t, f.backends)
            val created = c.start(5000)
            check(created.ownerProof != null) { "the brain proves the token" }
            t.close()
            // another app on the phone that only holds the port
            val t2 = JdkWsTransport(b.url)
            val intruder = Client(ClientConfig("intruder/1.0"), t2, Fakes().backends)
            val err = try { intruder.start(2000); "" } catch (e: ClientException) { e.message!! }
            check(err.isNotEmpty()) { "a client without the token must not get a session" }
            t2.close()
            // a client with the WRONG token
            val t3 = JdkWsTransport(b.url)
            val wrong = Client(ClientConfig("freefall-test/0.1", ownerToken = Owner.newToken()), t3, Fakes().backends)
            check(try { wrong.start(2000); false } catch (_: ClientException) { true }) { "wrong token refused" }
            t3.close()
        }
    }

    fun androidPlatformIsAcceptedAndPlansTouchLines() {
        brain()?.use { b ->
            val f = Fakes(); val t = JdkWsTransport(b.url)
            val c = Client(ClientConfig("freefall-test/0.1", platform = "android"), t, f.backends)
            c.start(5000)
            runDemo(c)
            check(c.log.none { it.contains("invalid platform") || it.contains("bad_event") }) { c.log.toString() }
            t.close()
        }
    }

    val all: List<Pair<String, () -> Unit>> = listOf(
        "e2e.dryRunDemoWithTheRealBrainPostsNothing" to ::dryRunDemoWithTheRealBrainPostsNothing,
        "e2e.ownerOnlyBrainServesOnlyTheAppThatHoldsTheToken" to ::ownerOnlyBrainServesOnlyTheAppThatHoldsTheToken,
        "e2e.androidPlatformIsAcceptedAndPlansTouchLines" to ::androidPlatformIsAcceptedAndPlansTouchLines,
    )
}
