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

    /** The real `freefall serve` (what runs on the phone) with an owner token: Drive is only offered to the app holding it. */
    private fun serve(token: String): Brain? {
        val py = System.getenv("FREEFALL_PYTHON") ?: return null
        val root = repo()
        val home = File(root, ".scratch/serve-home").also { it.mkdirs() }
        val port = java.net.ServerSocket(0).use { it.localPort }
        val pb = ProcessBuilder(py, "-m", "freefall", "serve", "--host", "127.0.0.1", "--port", port.toString(), "--app-provider", "fake:script").directory(root)
        pb.environment()["HOME"] = home.path
        pb.environment()["FREEFALL_OWNER_TOKEN"] = token
        listOf("OPENAI_API_KEY", "ANTHROPIC_API_KEY", "GEMINI_API_KEY", "OPENROUTER_API_KEY").forEach { pb.environment().remove(it) }
        pb.redirectErrorStream(true); pb.redirectOutput(File(home, "serve.log"))
        val p = pb.start()
        val end = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < end) {
            try { java.net.Socket("127.0.0.1", port).close(); return Brain(p, "ws://127.0.0.1:$port/v1/session") } catch (_: Exception) { Thread.sleep(200) }
        }
        p.destroyForcibly(); error("freefall serve did not start: " + File(home, "serve.log").readText().takeLast(500))
    }

    fun driveTypingNeedsTheFocusReportAndThenRuns() {
        val token = Owner.newToken()
        serve(token)?.use { b ->
            // 1. Focused field reported: the gate lets `type` through and the client posts the text.
            val f = Fakes(); f.ax.focused = AxFocus("field", "Message")
            val t = JdkWsTransport(b.url)
            val c = Client(ClientConfig("freefall-test/0.1", mode = Mode.Drive, driveConsent = true, ownerToken = token), t, f.backends)
            c.start(8000); c.captureOnce(); c.sendText("type \"hello from Freefall\"")
            val end = System.currentTimeMillis() + 15_000; var last = 0L
            while (System.currentTimeMillis() < end && f.input.posted.isEmpty()) {
                c.pump(100)
                if (System.currentTimeMillis() - last > 500) { c.captureOnce(); last = System.currentTimeMillis() }
            }
            check(f.input.posted.flatten().contains(Act.Text("hello from Freefall"))) { "typed text posted: ${f.input.posted} log=${c.log}" }
            t.close()
            // 2. Nothing focused: the gate asks, and with no one to ask the answer is no.
            val f2 = Fakes(); val t2 = JdkWsTransport(b.url)
            val c2 = Client(ClientConfig("freefall-test/0.1", mode = Mode.Drive, driveConsent = true, ownerToken = token), t2, f2.backends)
            c2.start(8000); c2.captureOnce(); c2.sendText("type \"hello again\"")
            val end2 = System.currentTimeMillis() + 8_000
            while (System.currentTimeMillis() < end2) c2.pump(100)
            check(f2.input.posted.isEmpty()) { "typing into an unknown focus must not run unasked: ${f2.input.posted}" }
            check(c2.log.any { it.startsWith("confirm false") }) { "the gate asked: ${c2.log}" }
            t2.close()
        }
    }

    fun secondRequestWhileBusyIsNotRefused() {
        val token = Owner.newToken()
        val script = File(repo(), ".scratch/slow-script.txt").also { it.parentFile.mkdirs(); it.writeText("say \"working on it\"\nwait 6000\ndone \"slow\"\n") }
        System.getenv("FREEFALL_PYTHON") ?: return
        val root = repo()
        val home = File(root, ".scratch/serve-home2").also { it.mkdirs() }
        val port = java.net.ServerSocket(0).use { it.localPort }
        val pb = ProcessBuilder(System.getenv("FREEFALL_PYTHON"), "-m", "freefall", "serve", "--host", "127.0.0.1", "--port", port.toString(), "--app-provider", "fake:script").directory(root)
        pb.environment()["HOME"] = home.path; pb.environment()["FREEFALL_OWNER_TOKEN"] = token; pb.environment()["FREEFALL_FAKE_SCRIPT_FILE"] = script.path
        pb.redirectErrorStream(true); pb.redirectOutput(File(home, "serve.log"))
        val p = pb.start()
        try {
            val end = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < end) { try { java.net.Socket("127.0.0.1", port).close(); break } catch (_: Exception) { Thread.sleep(200) } }
            val f = Fakes(); val t = JdkWsTransport("ws://127.0.0.1:$port/v1/session")
            val c = Client(ClientConfig("freefall-test/0.1", ownerToken = token), t, f.backends)
            c.start(8000); c.captureOnce()
            c.sendText("do the first slow thing")
            val until1 = System.currentTimeMillis() + 3000; var last = 0L
            while (System.currentTimeMillis() < until1) { c.pump(100); if (System.currentTimeMillis() - last > 500) { c.captureOnce(); last = System.currentTimeMillis() } }
            // the user asks for something else while it is still working
            c.supersede(); c.sendText("do the second thing")
            val until2 = System.currentTimeMillis() + 15_000
            while (System.currentTimeMillis() < until2 && c.said.size < 2) { c.pump(100); if (System.currentTimeMillis() - last > 500) { c.captureOnce(); last = System.currentTimeMillis() } }
            check(c.log.none { it.contains("bad_event") || it.contains("busy") }) { "second request refused: ${c.log}" }
            check(c.said.size >= 2) { "both requests ran, said=${c.said} log=${c.log}" }
            t.close()
        } finally { p.destroyForcibly() }
    }

    val all: List<Pair<String, () -> Unit>> = listOf(
        "e2e.secondRequestWhileBusyIsNotRefused" to ::secondRequestWhileBusyIsNotRefused,
        "e2e.driveTypingNeedsTheFocusReportAndThenRuns" to ::driveTypingNeedsTheFocusReportAndThenRuns,
        "e2e.dryRunDemoWithTheRealBrainPostsNothing" to ::dryRunDemoWithTheRealBrainPostsNothing,
        "e2e.ownerOnlyBrainServesOnlyTheAppThatHoldsTheToken" to ::ownerOnlyBrainServesOnlyTheAppThatHoldsTheToken,
        "e2e.androidPlatformIsAcceptedAndPlansTouchLines" to ::androidPlatformIsAcceptedAndPlansTouchLines,
    )
}
