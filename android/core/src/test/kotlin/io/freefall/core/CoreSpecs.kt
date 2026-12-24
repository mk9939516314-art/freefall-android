package io.freefall.core

object CoreSpecs {
    private fun eq(actual: Any?, expected: Any?, what: String = "") = check(actual == expected) { "FAIL $what: expected <$expected> got <$actual>" }
    private fun fails(what: String, block: () -> Unit) {
        val ok = try { block(); false } catch (_: Exception) { true }
        check(ok) { "expected an error: $what" }
    }

    // ---- Json ----
    fun jsonRoundTrips() {
        val text = """{"a":1,"b":[true,false,null,"x\n\"y\"\u00e9\ud83d\ude42"],"c":{"d":-2.5,"e":1e3},"f":""}"""
        val v = Json.parse(text).obj()!!
        eq(v["a"], 1L); eq((v["b"] as List<*>)[3], "x\n\"y\"é🙂"); eq(v["c"].obj()!!["d"], -2.5); eq(v["c"].obj()!!["e"], 1000.0)
        eq(Json.parse(Json.stringify(v)), v, "round trip")
        eq(Json.stringify(linkedMapOf("n" to 3, "d" to 2.0, "s" to "a\u0001b")), """{"n":3,"d":2.0,"s":"a\u0001b"}""")
        for (bad in listOf("", "{", "[1,]", "{\"a\"}", "tru", "\"x", "{\"a\":1} x", "01x", "\"\\q\"", "[1 2]")) fails("json <$bad>") { Json.parse(bad) }
        fails("NaN") { Json.stringify(Double.NaN) }
    }

    // ---- Owner / Media: vectors computed with the Python brain's own functions ----
    fun ownerProofMatchesThePythonBrain() {
        val tok = "0123456789abcdef0123456789abcdef"; val nonce = "Ab3dEf6hIj9lMn2pQr5tUv8xYz1BcD4F"
        eq(Owner.proof(tok, Owner.Role.App, nonce), "87e090ce60294b76eb8644d0eac745447fd68f3fa002b99b221775353473645e", "app proof")
        eq(Owner.proof(tok, Owner.Role.Brain, nonce), "2578d561441118727827f07f120b51ff61d2fdee2a1470eca5a422178efee654", "brain proof")
        val n = Owner.nonce(); check(n.length in 32..128 && n.all { it.isLetterOrDigit() && it.code < 128 }) { "nonce shape" }
        check(Owner.nonce() != n)
        check(Owner.matches("abc", "abc") && !Owner.matches("abc", "abd"))
    }

    fun mediaHeaderMatchesPython() {
        val f = Media.encode(MediaKind.ScreenFrame, 12.5, 7, byteArrayOf(9, 8))
        eq(f.take(13).joinToString("") { "%02x".format(it) }, "01402900000000000000000007")
        val d = Media.decode(f)
        eq(d.kind, MediaKind.ScreenFrame); eq(d.ts, 12.5); eq(d.seq, 7L); eq(d.payload.toList(), listOf<Byte>(9, 8))
        fails("short frame") { Media.decode(ByteArray(5)) }
    }

    // ---- Planner ----
    private val map = Mapping(doubleArrayOf(0.0, 0.0, 1080.0, 2340.0), 540, 1170)
    fun plansTouchActs() {
        val tap = Plan.plan(Lines.parse("click 270 585"), map)
        eq(tap[1], Act.Tap(541.0, 1171.0, 1, false), "frame px -> screen px (x2, centre of pixel)")
        eq(Plan.plan(Lines.parse("click 10 10 right"), map)[1], Act.Tap(21.0, 21.0, 1, true), "right click = long press")
        eq(Plan.plan(Lines.parse("double 10 10"), map)[1], Act.Tap(21.0, 21.0, 2, false))
        val swipe = Plan.plan(Lines.parse("drag 100 100 100 400"), map)[0] as Act.Swipe
        check(swipe.ms in Plan.SWIPE_MIN_MS..Plan.SWIPE_MAX_MS && swipe.y2 > swipe.y1)
        val down = Plan.plan(Lines.parse("scroll 270 585 0 300"), map)[1] as Act.Swipe
        check(down.y1 > down.y2) { "scrolling down swipes the finger up" }
        eq(Plan.plan(Lines.parse("press back"), map), listOf(Act.Keys(listOf("back"))))
        eq(Plan.plan(Lines.parse("hold mouse"), map), listOf(Act.FingerDown))
        eq(Plan.plan(Lines.parse("release all"), map), emptyList<Act>())
        for (bad in listOf("click 540 10", "click -1 5", "click 5 1170", "hold shift", "release control")) fails(bad) { Plan.plan(Lines.parse(bad), map) }
    }

    // ---- Element table ----
    fun buildsThePrivateElementTable() {
        val r = ElementTable.build(FakeAx.defaultNodes(), 540, 1170)
        eq(r.elements.map { it.role }, listOf("field", "button", "text"), "secure field dropped; enabled controls first in reading order, then text")
        eq(r.elements.map { it.n }, listOf(1, 2, 3))
        check(r.elements.none { it.label == "Password" })
        val off = ElementTable.build(listOf(AxNode("button", x = 600, y = 0, w = 10, h = 10)), 540, 1170)
        eq(off.elements.size, 0, "centre outside the frame")
        val many = ElementTable.build((0 until 200).map { AxNode("button", x = 0, y = it, w = 5, h = 5) }, 540, 1170)
        eq(many.elements.size, ElementTable.MAX_ELEMENTS); check(many.truncated)
        val disabled = ElementTable.build(listOf(AxNode("button", enabled = false, x = 0, y = 0, w = 5, h = 5), AxNode("button", x = 0, y = 50, w = 5, h = 5)), 540, 1170)
        eq(disabled.elements.map { it.enabled }, listOf(null, false), "enabled before disabled")
    }

    // ---- Safety ----
    fun stopTwiceKillsAndUserInterrupts() {
        val a = InputArbiter()
        eq(a.observe(UserEvent.Key(0.0, stop = true), false), Decision.Ignore)
        eq(a.observe(UserEvent.Key(1.5, stop = true), false), Decision.Ignore, "too slow")
        eq(a.observe(UserEvent.Key(2.2, stop = true), true), Decision.KillAll); check(a.kill.stopped)
        val b = InputArbiter()
        eq(b.observe(UserEvent.Touch(0.0, agent = true), true), Decision.Ignore, "the agent's own gesture")
        eq(b.observe(UserEvent.Touch(0.1), true), Decision.Interrupt)
        eq(b.observe(UserEvent.Touch(0.2), false), Decision.Ignore, "idle agent")
        eq(b.observe(UserEvent.Move(1.0), true), Decision.Ignore); eq(b.observe(UserEvent.Move(1.1), true), Decision.Ignore)
        eq(b.observe(UserEvent.Move(1.2), true), Decision.Interrupt)
        eq(Gate.checkMode(Mode.DryRun, Mode.Drive, true, true)?.startsWith("bad_command"), true)
        eq(Gate.checkMode(Mode.Background, null, false, false), "no_target_app")
        eq(Gate.checkMode(Mode.Drive, null, false, true)?.startsWith("bad_command"), true)
        eq(Gate.checkMode(Mode.Drive, null, true, false), null)
        eq(Gate.checkMode(Mode.Guide, Mode.Guide, true, true)?.contains("never acts"), true)
    }

    // ---- Protocol ----
    fun parsesBrainEvents() {
        val t = MemTransport()
        t.brainSays(Ev.COMMANDS, linkedMapOf("cmds" to listOf(linkedMapOf("cmd_id" to "c1", "line" to "click 5 6", "frame_seq" to 3, "mode" to "drive", "element" to linkedMapOf("table" to "t1", "n" to 2)))), "s")
        val ev = Protocol.parseEvent((t.incoming.poll() as Incoming.Text).text) as BrainEvent.Commands
        eq(ev.cmds[0], WireCommand("c1", "click 5 6", null, 3, Mode.Drive, ElementRef("t1", 2)))
        eq(Protocol.parseEvent("""{"type":"mystery","data":{"a":1}}""") is BrainEvent.Other, true)
        fails("not json") { Protocol.parseEvent("nope") }
    }

    // ---- Client against a scripted brain ----
    private fun client(mode: Mode = Mode.DryRun, token: String? = null, consent: Boolean = false, f: Fakes = Fakes(), t: MemTransport = MemTransport()): Triple<Client, MemTransport, Fakes> {
        val c = Client(ClientConfig(mode = mode, driveConsent = consent, ownerToken = token), t, f.backends)
        return Triple(c, t, f)
    }

    fun startSendsAndroidSessionCreate() {
        val (c, t, _) = client()
        t.brainSays(Ev.SESSION_CREATED, linkedMapOf("session" to "s1", "brain" to "freefall/0.2"))
        val created = c.start(1000)
        eq(created.session, "s1")
        val sc = t.sent(Ev.SESSION_CREATE)[0]
        eq(sc.str("platform"), "android"); eq(sc.str("input_backend"), "dry-run"); eq(sc["modes"], listOf("dry-run"))
        eq(sc["capabilities"], listOf("ax.query", "ax.elements"))
        eq(sc["displays"].list()!![0].obj()!!.int("width_pt"), 540)
    }

    fun ownerProofIsSentAndTheBrainMustAnswerIt() {
        val tok = Owner.newToken()
        val (c, t, _) = client(token = tok)
        val sendThenAnswer = Thread {
            while (t.sentText.isEmpty()) Thread.sleep(5)
            val sc = Json.parse(t.sentText[0]).obj()!!["data"].obj()!!
            val nonce = sc.str("owner_nonce")!!
            eq(sc.str("owner_proof"), Owner.proof(tok, Owner.Role.App, nonce), "app proof")
            check(!t.sentText[0].contains(tok)) { "the raw token is never sent" }
            t.brainSays(Ev.SESSION_CREATED, linkedMapOf("session" to "s1", "brain" to "b", "owner_proof" to Owner.proof(tok, Owner.Role.Brain, nonce)))
        }.also { it.start() }
        c.start(2000); sendThenAnswer.join()
        // a brain that cannot prove the token is refused
        val (c2, t2, _) = client(token = tok)
        t2.brainSays(Ev.SESSION_CREATED, linkedMapOf("session" to "s1", "brain" to "b", "owner_proof" to "0".repeat(64)))
        val err = try { c2.start(500); "" } catch (e: ClientException) { e.message!! }
        check(err.startsWith("brain not verified")) { "got <$err>" }
        val (c3, t3, _) = client(token = tok)
        t3.brainSays(Ev.SESSION_CREATED, linkedMapOf("session" to "s1", "brain" to "b"))
        check(try { c3.start(300); false } catch (_: ClientException) { true }) { "no proof at all is refused" }
    }

    private fun started(mode: Mode = Mode.DryRun, consent: Boolean = false): Triple<Client, MemTransport, Fakes> {
        val r = client(mode, consent = consent)
        r.second.brainSays(Ev.SESSION_CREATED, linkedMapOf("session" to "s1", "brain" to "b")); r.first.start(500)
        r.second.sentText.clear()
        return r
    }

    private fun cmds(vararg lines: String, mode: String? = null, frame: Int = 1): Map<String, Any?> = linkedMapOf(
        "cmds" to lines.mapIndexed { i, l -> linkedMapOf<String, Any?>("cmd_id" to "c${i + 1}", "line" to l, "frame_seq" to frame).also { m -> if (mode != null) m["mode"] = mode } },
    )

    fun captureSendsFrameMetaAndTable() {
        val (c, t, _) = started()
        check(c.captureOnce())
        eq(t.sentBinary.size, 1); eq(Media.decode(t.sentBinary[0]).seq, 1L)
        eq(t.sentTypes(), listOf(Ev.FRAME_META, Ev.AX_ELEMENTS, Ev.CLIENT_STATE))
        val table = t.sent(Ev.AX_ELEMENTS)[0]
        eq(table.str("table"), "t1"); eq(table["elements"].list()!!.size, 3)
        c.captureOnce()
        eq(t.sent(Ev.AX_ELEMENTS)[1].bool("unchanged"), true, "same screen: unchanged table")
    }

    fun dryRunPlansAndPostsNothing() {
        val (c, t, f) = started()
        c.captureOnce(); t.sentText.clear()
        t.brainSays(Ev.COMMANDS, cmds("click 270 585", "type \"hi\"", "say \"ok\"", "press back"))
        c.pump(500)
        val res = t.sent(Ev.COMMAND_RESULTS)[0]["results"].list()!!.map { it.obj()!! }
        eq(res.map { it.bool("ok") }, listOf(true, true, true, true), res.toString())
        eq(res[0]["observed"].obj()!!["planned"].list()!![1].toString().startsWith("tap"), true)
        eq(res[2]["observed"].obj()!!.str("via"), "noop")
        check(f.input.posted.isEmpty()) { "dry-run posts nothing" }
    }

    fun driveNeedsConsentAndPostsTouchActs() {
        val (c, t, f) = started(Mode.Drive, consent = false)
        c.captureOnce(); t.sentText.clear()
        t.brainSays(Ev.COMMANDS, cmds("click 5 5")); c.pump(500)
        eq(t.sent(Ev.COMMAND_RESULTS)[0]["results"].list()!![0].obj()!!.str("error"), "bad_command: drive needs consent")
        val (c2, t2, f2) = started(Mode.Drive, consent = true)
        c2.captureOnce(); t2.sentText.clear()
        t2.brainSays(Ev.COMMANDS, cmds("click 5 5", "press home", "open \"Chrome\"")); c2.pump(500)
        val res = t2.sent(Ev.COMMAND_RESULTS)[0]["results"].list()!!.map { it.obj()!! }
        eq(res.map { it.bool("ok") }, listOf(true, true, true), res.toString())
        eq(f2.input.posted.size, 2); eq(f2.device.opened, listOf("Chrome"))
        check(f.input.posted.isEmpty())
    }

    fun refusesWhatItCannotMap() {
        val (c, t, _) = started(Mode.Drive, consent = true)
        c.captureOnce(); t.sentText.clear()
        t.brainSays(Ev.COMMANDS, cmds("click 9999 5", "click 5 5", "rm -rf /", "hold shift", "type #4 \"x\"", mode = null, frame = 1)); c.pump(500)
        val res = t.sent(Ev.COMMAND_RESULTS)[0]["results"].list()!!.map { it.obj()!! }
        eq(res.map { it.bool("ok") }, listOf(false, true, false, false, false), res.toString())
        eq(res[0].str("error"), "bad_command: point outside the frame")
        check(res[2].str("error")!!.startsWith("bad_command: unknown verb"))
        eq(res[4].str("error"), "bad_command: element line without a table")
        val noFrame = cmds("click 5 5", frame = 99)
        t.brainSays(Ev.COMMANDS, noFrame); t.sentText.clear(); c.pump(500)
        eq(t.sent(Ev.COMMAND_RESULTS)[0]["results"].list()!![0].obj()!!.str("error"), "no_frame_mapping")
    }

    fun elementCommandsActOnTheLiveNodeAndSecureFieldsAreNeverReachable() {
        val (c, t, f) = started(Mode.Drive, consent = true)
        c.captureOnce(); t.sentText.clear()
        val send = linkedMapOf("cmd_id" to "c1", "line" to "press #2", "frame_seq" to 1, "element" to linkedMapOf("table" to "t1", "n" to 2))
        val type = linkedMapOf("cmd_id" to "c2", "line" to "type #1 \"hello\"", "frame_seq" to 1, "element" to linkedMapOf("table" to "t1", "n" to 1))
        val stale = linkedMapOf("cmd_id" to "c3", "line" to "press #2", "frame_seq" to 1, "element" to linkedMapOf("table" to "t9", "n" to 2))
        t.brainSays(Ev.COMMANDS, linkedMapOf("cmds" to listOf(send, type, stale))); c.pump(500)
        val res = t.sent(Ev.COMMAND_RESULTS)[0]["results"].list()!!.map { it.obj()!! }
        eq(res.map { it.bool("ok") }, listOf(true, true, false), res.toString())
        eq(res[2].str("error"), "stale_target")
        eq(f.ax.acted.map { it.first.role to it.second }, listOf("button" to AxAction.Press, "field" to AxAction.Insert("hello")))
        // the screen changed under the table: the element is gone
        f.ax.nodes = emptyList(); t.sentText.clear()
        t.brainSays(Ev.COMMANDS, linkedMapOf("cmds" to listOf(send))); c.pump(500)
        eq(t.sent(Ev.COMMAND_RESULTS)[0]["results"].list()!![0].obj()!!.str("error"), "stale_target")
    }

    fun userTouchInterruptsAndStopTwiceStops() {
        val (c, t, f) = started(Mode.Drive, consent = true)
        c.captureOnce(); t.sentText.clear()
        f.input.heldNow.add("mouse_left")
        c.postUserEvent(UserEvent.Touch(c.now()))
        t.brainSays(Ev.COMMANDS, cmds("click 5 5", "click 6 6")); c.pump(500)
        val nack = t.sent(Ev.INPUT_NACK)[0]
        eq(nack.str("scope"), "user-input"); eq(nack["released"], listOf("mouse_left"))
        eq(nack["cmd_ids"], listOf("c1", "c2"))
        check(f.input.posted.isEmpty()) { "nothing ran after the user touched the phone" }
        c.stopPressed(); c.stopPressed()
        f.input.heldNow.add("mouse_left")
        t.brainSays(Ev.COMMANDS, cmds("click 5 5")); c.pump(500)
        check(c.stopped) { "stop twice stops" }
        t.sentText.clear()
        t.brainSays(Ev.COMMANDS, cmds("click 7 7")); c.pump(500)
        eq(t.sent(Ev.COMMAND_RESULTS).flatMap { it["results"].list()!! }.map { it.obj()!!.str("error") }, listOf("bad_command: stopped by the user"))
        c.resume(); check(!c.stopped)
    }

    fun confirmationsUseThePolicyOrTheUi() {
        val (c, t, _) = started()
        t.brainSays(Ev.CONFIRM_REQUEST, linkedMapOf("confirm_id" to "k1", "summary" to "send it", "countdown_s" to 5)); c.pump(500)
        eq(t.sent(Ev.CONFIRM_REPLY)[0].bool("approved"), false, "no UI: denied")
        c.cfg.confirmer = { it.summary == "send it" }
        t.sentText.clear(); t.brainSays(Ev.CONFIRM_REQUEST, linkedMapOf("confirm_id" to "k2", "summary" to "send it", "countdown_s" to 5)); c.pump(500)
        eq(t.sent(Ev.CONFIRM_REPLY)[0].bool("approved"), true)
    }

    fun stateReportsTheFocusedElementButNeverItsValue() {
        val (c, t, f) = started(Mode.Drive, consent = true)
        f.ax.focused = AxFocus("field", "Message", "New message")
        c.captureOnce()
        val st = t.sent(Ev.CLIENT_STATE)[0]
        eq(st["ax_focus"].obj()!!.str("role"), "field"); eq(st["ax_focus"].obj()!!.str("title"), "Message")
        eq(st["ax_focus"].obj()!!.str("context"), "New message"); eq(st.bool("drive_consent"), true)
        check(!st["ax_focus"].obj()!!.containsKey("value")) { "never a value" }
        t.sentText.clear()
        t.brainSays(Ev.COMMANDS, cmds("click 5 5")); c.pump(500)
        val after = t.sent(Ev.CLIENT_STATE)[0]["ax_focus"].obj()!!
        eq(after.str("after_cmd"), "c1", "focus read after a command is tagged with it")
        eq(t.sentTypes(), listOf(Ev.CLIENT_STATE, Ev.COMMAND_RESULTS), "state goes before the result")
        f.ax.focused = null; t.sentText.clear(); c.captureOnce()
        check(!t.sent(Ev.CLIENT_STATE)[0].containsKey("ax_focus")) { "nothing focused: no ax_focus" }
    }

    fun importsKeysFromPastedText() {
        val text = "groq:- gsk_ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789abcdef\ngemini AQ.Ab8RN6aaaBBBcccDDDeeeFFF_ggg-hhh\n" +
            "web2api https://gemini-web2api.example.workers.dev sk-IMBtw_fVY_uEVZcJqtMtB5HU6VqCyxFN1-im8lyzsDs\n\njust some words 12345"
        val f = KeyImport.parse(text)
        eq(f.keys.keys.toList(), listOf("groq", "gemini", "web2api"), f.keys.toString())
        check(f.keys["groq"]!!.startsWith("gsk_") && f.keys["gemini"]!!.startsWith("AQ.") && f.keys["web2api"]!!.startsWith("sk-IMBtw"))
        eq(f.urls["web2api"], "https://gemini-web2api.example.workers.dev")
        eq(KeyImport.openAiBase("https://h.dev/"), "https://h.dev/v1"); eq(KeyImport.openAiBase("https://h.dev/v1"), "https://h.dev/v1")
        eq(KeyImport.parse("sk-ant-api03-xxxxxxxxxxxxxxxxxxxx9").keys.keys.toList(), listOf("anthropic"), "key shape alone")
        eq(KeyImport.parse("hello there general kenobi").count, 0)
    }

    private fun tone(ms: Int, amp: Int, hz: Double = 440.0, rate: Int = 24_000): ShortArray =
        ShortArray(rate * ms / 1000) { (amp * Math.sin(2 * Math.PI * hz * it / rate)).toInt().toShort() }
    private fun hiss(ms: Int, amp: Int, seed: Long = 1, rate: Int = 24_000): ShortArray {
        val r = java.util.Random(seed); return ShortArray(rate * ms / 1000) { ((r.nextDouble() * 2 - 1) * amp).toInt().toShort() }
    }
    private fun feed(v: Vad, pcm: ShortArray): List<ByteArray> {
        val out = ArrayList<ByteArray>(); var i = 0
        while (i + v.frameSamples <= pcm.size) { v.push(pcm.copyOfRange(i, i + v.frameSamples))?.let(out::add); i += v.frameSamples }
        return out
    }

    fun vadCutsSpeechIntoUtterancesAndIgnoresNoise() {
        val v = Vad()
        val said = feed(v, hiss(1000, 120) + tone(1000, 6000) + hiss(1200, 120, 2))
        eq(said.size, 1, "one utterance")
        val ms = said[0].size / 2 * 1000 / 24_000
        check(ms in 1100..1700) { "length $ms ms includes pre-roll and a little tail, not the whole hangover" }
        eq(feed(Vad(), hiss(500, 120) + tone(100, 6000) + hiss(1500, 120, 3)).size, 0, "a 100 ms click is not speech")
        // a pause inside a sentence does not split it
        val two = feed(Vad(), hiss(300, 100) + tone(700, 6000) + hiss(500, 100, 4) + tone(700, 6000) + hiss(1200, 100, 5))
        eq(two.size, 1, "a half-second pause stays one utterance")
        // two separate sentences
        eq(feed(Vad(), hiss(300, 100) + tone(600, 6000) + hiss(1500, 100, 6) + tone(600, 6000) + hiss(1500, 100, 7)).size, 2)
        // steady loud background (a fan at 1500) is learned as the floor, then speech on top of it still triggers
        val vf = Vad()
        eq(feed(vf, hiss(6000, 1500, 8)).size, 0, "steady noise alone never triggers")
        eq(feed(vf, tone(900, 9000) + hiss(1200, 1500, 9)).size, 1, "speech above the learned floor")
        // a never-ending tone is cut at the length cap
        val cut = feed(Vad(maxUtteranceMs = 2000), tone(5000, 6000))
        check(cut.isNotEmpty() && cut[0].size / 2 * 1000 / 24_000 <= 2400) { "length cap" }
    }

    fun sendAudioStreamsPcmFramesThenEndsTheUtterance() {
        val (c, t, _) = started()
        c.sendAudio(ByteArray(25_000) { 1 })
        eq(t.sentBinary.size, 3, "9600 + 9600 + 5800 bytes")
        val f = Media.decode(t.sentBinary[0]); eq(f.kind, MediaKind.AudioIn); eq(f.payload.size, 9600)
        eq(Media.decode(t.sentBinary[2]).seq, 3L)
        eq(t.sentTypes(), listOf(Ev.INPUT_AUDIO_END))
        t.brainSays(Ev.ERROR, linkedMapOf("code" to "audio", "message" to "no speech", "speech_fallback" to true))
        val e = Protocol.parseEvent((t.incoming.poll() as Incoming.Text).text) as BrainEvent.Error
        eq(e.speechFallback, true)
    }

    fun aNewRequestSupersedesTheRunningOne() {
        val (c, t, f) = started(Mode.Drive, consent = true)
        c.captureOnce(); t.sentText.clear()
        t.brainSays(Ev.COMMANDS, cmds("wait 5000", "click 5 5")); c.pump(50)
        c.supersede()
        val nack = t.sent(Ev.INPUT_NACK)[0]
        eq(nack.str("scope"), "user-input"); eq(nack["cmd_ids"], listOf("c1", "c2"))
        check(f.input.posted.isEmpty()) { "nothing of the replaced request ran" }
        c.sendText("something else")
        eq(t.sentTypes().takeLast(2), listOf(Ev.INPUT_NACK, Ev.INPUT_TEXT_APPEND).let { listOf(Ev.COMMAND_RESULTS, Ev.INPUT_TEXT_APPEND) }, "nack, results, then the new text")
    }

    private val apps = listOf(
        AppRef("YouTube", "com.google.android.youtube"), AppRef("Chrome", "com.android.chrome"), AppRef("WhatsApp", "com.whatsapp"),
        AppRef("Settings", "com.android.settings"), AppRef("Camera", "com.android.camera"), AppRef("Spotify", "com.spotify.music"),
        AppRef("Phone", "com.android.dialer"), AppRef("Instagram", "com.instagram.android"),
    )
    private fun env(contacts: Set<String> = setOf("mummy", "rahul")) = FastEnv(apps, { n -> n in contacts }, hour24 = 15, minute = 5, batteryPct = 64, charging = true)
    private fun fast(s: String, handsFree: Boolean = true) = FastLane.parse(s, env(), handsFree)
    private fun act(s: String): List<FastAction> = fast(s)?.actions ?: emptyList()

    fun fastLaneOpensAppsInHindiHinglishAndEnglish() {
        val yt = FastAction.OpenApp(AppRef("YouTube", "com.google.android.youtube"))
        eq(act("youtube kholo"), listOf(yt)); eq(act("यूट्यूब खोलो"), listOf(yt)); eq(act("open YouTube"), listOf(yt))
        eq(act("यूट्यूब खोल दो"), listOf(yt), "Devanagari with a filler word")
        eq(act("वाट्सएप खोलो"), listOf(FastAction.OpenApp(AppRef("WhatsApp", "com.whatsapp"))))
        eq(act("kroom kholo"), listOf(FastAction.OpenApp(AppRef("Chrome", "com.android.chrome"))), "sound-alike: a misheard name still finds the app")
        eq(act("camera chalu karo"), listOf(FastAction.OpenApp(AppRef("Camera", "com.android.camera"))))
    }

    fun fastLaneLeavesMultiStepRequestsToTheBrain() {
        for (s in listOf(
            "open youtube and search carryminati", "youtube kholo aur carryminati search karo", "यूट्यूब खोलो और कैरीमिनाती सर्च करो",
            "open chrome and go to google", "whatsapp kholo aur rahul ko message bhejo", "open settings and turn on dark mode",
            "tell me a joke", "what is the capital of france", "mujhe ek email likh do",
        )) check(fast(s) == null) { "should go to the brain: <$s> got ${fast(s)?.actions}" }
    }

    fun fastLaneDoesDeviceThingsAtOnce() {
        eq(act("torch on karo"), listOf(FastAction.Torch(true))); eq(act("टॉर्च बंद करो"), listOf(FastAction.Torch(false))); eq(act("torch"), listOf(FastAction.Torch(null)))
        eq(act("volume badhao"), listOf(FastAction.Volume(true))); eq(act("आवाज़ कम करो"), listOf(FastAction.Volume(false))); eq(act("volume up"), listOf(FastAction.Volume(true)))
        eq(act("5 minute ka timer lagao"), listOf(FastAction.Timer(300))); eq(act("do ghante ka timer"), listOf(FastAction.Timer(7200)))
        eq(act("scroll down"), listOf(FastAction.Scroll(false))); eq(act("ऊपर"), listOf(FastAction.Scroll(true)))
        eq(act("wifi settings kholo"), listOf(FastAction.Settings("wifi"))); eq(act("bluetooth khol"), listOf(FastAction.Settings("bluetooth")))
        eq(act("home"), listOf(FastAction.Global("home"))); eq(act("take a screenshot"), listOf(FastAction.Global("screenshot")))
        eq(act("next"), listOf(FastAction.Media("next"))); eq(act("pause"), listOf(FastAction.Media("pause")))
        eq(act("stop"), listOf(FastAction.StopTask)); eq(act("ruko"), listOf(FastAction.StopTask))
        eq(act("chup ho ja"), listOf(FastAction.HandsFree(false)))
        eq(FastLane.parse("jaag ja", env(), handsFreeOn = false)?.actions, listOf(FastAction.HandsFree(true)))
    }

    fun fastLaneCallsAndPlays() {
        eq(act("9876543210 call karo"), listOf(FastAction.Call("9876543210")))
        eq(act("call nau aath saat chhe paanch char teen do ek"), listOf(FastAction.Call("987654321")))
        eq(act("mummy ko call karo"), listOf(FastAction.CallContact("mummy")))
        check(fast("sharmaji ko call karo") == null) { "an unknown contact goes to the brain" }
        eq(act("arijit singh ke gaane chalao"), listOf(FastAction.Play("arijit singh", "")))
        eq(act("play kesariya on spotify"), listOf(FastAction.Play("kesariya", "Spotify")))
    }

    fun fastLaneAnswersInTheLanguageOfTheQuestion() {
        eq(fast("kitne baje hain")?.say, "अभी 3 बजकर 5 मिनट हुए हैं।"); eq(fast("kitne baje hain")?.lang, "hi-IN")
        eq(fast("what time is it")?.say, "It's 3:05 PM."); eq(fast("what time is it")?.lang, "en-IN")
        eq(fast("battery kitni hai")?.say, "बैटरी 64 प्रतिशत है, चार्ज हो रही है।")
        eq(fast("how is the battery")?.say, "Battery is at 64 percent and charging.")
        eq(fast("5 minute ka timer")?.say, "ठीक है, 5 मिनट का टाइमर लगा दिया।"); eq(fast("set a timer for 2 minutes")?.say, "Okay, timer set for 2 minutes.")
    }

    fun waitCommandsPauseTheQueue() {
        val (c, t, _) = started()
        c.captureOnce(); t.sentText.clear()
        t.brainSays(Ev.COMMANDS, cmds("wait 150", "say \"after\"")); c.pump(50)
        check(t.sent(Ev.COMMAND_RESULTS).isEmpty()) { "still waiting" }
        Thread.sleep(180); c.pump(50)
        eq(t.sent(Ev.COMMAND_RESULTS).flatMap { it["results"].list()!! }.size, 2)
    }

    val all: List<Pair<String, () -> Unit>> = listOf(
        "jsonRoundTrips" to ::jsonRoundTrips,
        "ownerProofMatchesThePythonBrain" to ::ownerProofMatchesThePythonBrain,
        "mediaHeaderMatchesPython" to ::mediaHeaderMatchesPython,
        "plansTouchActs" to ::plansTouchActs,
        "buildsThePrivateElementTable" to ::buildsThePrivateElementTable,
        "stopTwiceKillsAndUserInterrupts" to ::stopTwiceKillsAndUserInterrupts,
        "parsesBrainEvents" to ::parsesBrainEvents,
        "startSendsAndroidSessionCreate" to ::startSendsAndroidSessionCreate,
        "ownerProofIsSentAndTheBrainMustAnswerIt" to ::ownerProofIsSentAndTheBrainMustAnswerIt,
        "captureSendsFrameMetaAndTable" to ::captureSendsFrameMetaAndTable,
        "dryRunPlansAndPostsNothing" to ::dryRunPlansAndPostsNothing,
        "driveNeedsConsentAndPostsTouchActs" to ::driveNeedsConsentAndPostsTouchActs,
        "refusesWhatItCannotMap" to ::refusesWhatItCannotMap,
        "elementCommandsActOnTheLiveNodeAndSecureFieldsAreNeverReachable" to ::elementCommandsActOnTheLiveNodeAndSecureFieldsAreNeverReachable,
        "userTouchInterruptsAndStopTwiceStops" to ::userTouchInterruptsAndStopTwiceStops,
        "confirmationsUseThePolicyOrTheUi" to ::confirmationsUseThePolicyOrTheUi,
        "stateReportsTheFocusedElementButNeverItsValue" to ::stateReportsTheFocusedElementButNeverItsValue,
        "importsKeysFromPastedText" to ::importsKeysFromPastedText,
        "vadCutsSpeechIntoUtterancesAndIgnoresNoise" to ::vadCutsSpeechIntoUtterancesAndIgnoresNoise,
        "sendAudioStreamsPcmFramesThenEndsTheUtterance" to ::sendAudioStreamsPcmFramesThenEndsTheUtterance,
        "aNewRequestSupersedesTheRunningOne" to ::aNewRequestSupersedesTheRunningOne,
        "fastLaneOpensAppsInHindiHinglishAndEnglish" to ::fastLaneOpensAppsInHindiHinglishAndEnglish,
        "fastLaneLeavesMultiStepRequestsToTheBrain" to ::fastLaneLeavesMultiStepRequestsToTheBrain,
        "fastLaneDoesDeviceThingsAtOnce" to ::fastLaneDoesDeviceThingsAtOnce,
        "fastLaneCallsAndPlays" to ::fastLaneCallsAndPlays,
        "fastLaneAnswersInTheLanguageOfTheQuestion" to ::fastLaneAnswersInTheLanguageOfTheQuestion,
        "waitCommandsPauseTheQueue" to ::waitCommandsPauseTheQueue,
    )

    fun runAll(): Int {
        var failed = 0
        for ((name, t) in all + BrainE2e.all) {
            try { t(); println("ok   $name") } catch (e: Throwable) { failed++; println("FAIL $name: ${e.message ?: e}") }
        }
        return failed + LinesSpec.runAll()
    }
}
