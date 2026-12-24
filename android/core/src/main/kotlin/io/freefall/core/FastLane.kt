package io.freefall.core

/**
 * The fast lane: simple commands in Hindi, Hinglish or English are understood on the phone itself, with no model and
 * no network, and done at once. Anything else (anything with more than one step) returns null and goes to the brain.
 * Ported from the RedshotAI project's Router and Apps, reshaped so the matching is pure and testable here and the
 * Android calls live in the app (FastExecutor).
 */
data class AppRef(val label: String, val pkg: String)

object AppMatch {
    fun norm(s: String): String = Regex("[^a-z0-9\u0900-\u097F]").replace(s.lowercase(), "")

    private val devMap: Map<Char, Char> = mapOf(
        'क' to 'k', 'ख' to 'k', 'ग' to 'g', 'घ' to 'g', 'च' to 'k', 'छ' to 'k', 'ज' to 'j', 'झ' to 'j',
        'ट' to 't', 'ठ' to 't', 'ड' to 'd', 'ढ' to 'd', 'त' to 't', 'थ' to 't', 'द' to 'd', 'ध' to 'd',
        'न' to 'n', 'प' to 'p', 'फ' to 'p', 'ब' to 'b', 'भ' to 'b', 'म' to 'm', 'य' to 'y', 'र' to 'r',
        'ल' to 'l', 'व' to 'v', 'श' to 's', 'ष' to 's', 'स' to 's', 'ं' to 'n', 'ँ' to 'n', 'ण' to 'n',
    )

    /** Consonant skeleton: "chrome" and "क्रोम" both become "krm". */
    fun skel(s: String): String {
        val sb = StringBuilder()
        for (ch in s.lowercase()) {
            val c: Char? = devMap[ch] ?: when (ch) {
                'c', 'q', 'k', 'x' -> 'k'
                'w' -> 'v'
                'f' -> 'p'
                'z' -> 'j'
                'b', 'd', 'g', 'j', 'l', 'm', 'n', 'p', 'r', 's', 't', 'v', 'y' -> ch
                else -> null
            }
            if (c != null && (sb.isEmpty() || sb.last() != c)) sb.append(c)
        }
        return sb.toString()
    }

    fun dist(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]
            d[0] = i
            for (j in 1..b.length) {
                val tmp = d[j]
                d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return d[b.length]
    }

    /** The longest installed app label that appears inside the spoken sentence. */
    fun findIn(apps: List<AppRef>, utterance: String): AppRef? {
        val u = norm(utterance)
        return apps.filter { val l = norm(it.label); l.length >= 3 && u.contains(l) }.maxByOrNull { norm(it.label).length }
    }

    /** The installed app whose name sounds like one of the words (or pairs of words) spoken. */
    fun findSoundAlike(apps: List<AppRef>, words: List<String>): AppRef? {
        val cands = ArrayList<String>()
        for (i in words.indices) {
            cands.add(skel(words[i]))
            if (i + 1 < words.size) cands.add(skel(words[i] + words[i + 1]))
        }
        var best: AppRef? = null
        var bestScore = 99
        for (app in apps) {
            val sk = skel(app.label)
            if (sk.length < 3) continue
            for (c in cands) {
                if (c.length < 3) continue
                val d = dist(sk, c)
                val ok = d == 0 || (d == 1 && sk.length >= 4 && c.length >= 4)
                if (ok && d < bestScore) { best = app; bestScore = d }
            }
        }
        return best
    }
}

sealed class FastAction {
    data class OpenApp(val app: AppRef) : FastAction()
    data class Timer(val seconds: Int) : FastAction()
    data class Call(val number: String) : FastAction()
    data class CallContact(val name: String) : FastAction()
    data class Torch(val on: Boolean?) : FastAction()
    data class Volume(val up: Boolean) : FastAction()
    data class Media(val name: String) : FastAction()
    /** home, back, recents, notifications, lock, screenshot */
    data class Global(val name: String) : FastAction()
    data class Scroll(val up: Boolean) : FastAction()
    data class Settings(val page: String) : FastAction()
    data class Play(val query: String, val app: String) : FastAction()
    data class HandsFree(val on: Boolean) : FastAction()
    object StopTask : FastAction()
}

/** What was understood: the actions to run and what to say (empty when nothing is to be said). */
class FastResult(val actions: List<FastAction>, val say: String = "", val lang: String = "en-IN")

/** What the phone knows, for the answers and for matching names. */
class FastEnv(
    val apps: List<AppRef>,
    val hasContact: (String) -> Boolean = { false },
    val hour24: Int = 12,
    val minute: Int = 0,
    val batteryPct: Int? = null,
    val charging: Boolean = false,
)

object FastLane {
    private val openWords = listOf(
        "khol", "kholo", "kholna", "kholdo", "open", "chalu", "chalao", "start", "launch", "chala",
        "खोल", "खोलो", "खोलना", "खोलदो", "चालू", "चलाओ", "चला", "ओपन", "स्टार्ट",
    )
    private val onWords = listOf("on", "chalu", "jala", "jalao", "jalado", "चालू", "जला", "जलाओ", "ऑन", "आन")
    private val offWords = listOf("off", "band", "bujha", "bujhao", "बंद", "बुझा", "बुझाओ", "ऑफ")
    private val upWords = listOf("up", "badha", "badhao", "zyada", "jyada", "increase", "tez", "बढ़ा", "बढ़ाओ", "ज्यादा", "तेज", "बढ़ाइए")
    private val downWords = listOf("down", "kam", "ghata", "ghatao", "decrease", "dheere", "कम", "घटा", "घटाओ", "धीमा", "धीरे")

    private val aliases = mapOf(
        "क्रोम" to "chrome", "व्हाट्सएप" to "whatsapp", "व्हाट्सऐप" to "whatsapp", "वाट्सएप" to "whatsapp",
        "यूट्यूब" to "youtube", "इंस्टाग्राम" to "instagram", "कैमरा" to "camera", "गैलरी" to "gallery",
        "सेटिंग्स" to "settings", "सेटिंग" to "settings", "फोन" to "phone", "मैसेज" to "messages",
        "जीमेल" to "gmail", "मैप्स" to "maps", "स्पॉटिफाई" to "spotify", "टेलीग्राम" to "telegram",
        "फेसबुक" to "facebook", "डिस्कॉर्ड" to "discord", "कैलकुलेटर" to "calculator", "घड़ी" to "clock",
        "टॉर्च" to "torch", "टार्च" to "torch", "फ्लैशलाइट" to "torch", "वॉल्यूम" to "volume",
        "आवाज़" to "volume", "आवाज" to "volume", "होम" to "home", "वापस" to "back", "पीछे" to "back",
        "टाइमर" to "timer", "स्क्रीनशॉट" to "screenshot", "स्क्रॉल" to "scroll", "बैटरी" to "battery",
        "वाईफाई" to "wifi", "वाइफाई" to "wifi", "ब्लूटूथ" to "bluetooth", "हॉटस्पॉट" to "hotspot",
        "म्यूट" to "mute", "अनम्यूट" to "unmute", "नोटिफिकेशन" to "notification", "लॉक" to "lock",
        "पॉज़" to "pause", "पॉज" to "pause", "प्ले" to "play", "नेक्स्ट" to "next",
    )

    private val numberWords = mapOf(
        "ek" to 1, "एक" to 1, "do" to 2, "दो" to 2, "teen" to 3, "तीन" to 3, "char" to 4, "chaar" to 4, "चार" to 4,
        "paanch" to 5, "panch" to 5, "पांच" to 5, "पाँच" to 5, "chhe" to 6, "chah" to 6, "che" to 6, "छह" to 6, "छे" to 6, "छः" to 6,
        "saat" to 7, "सात" to 7, "aath" to 8, "आठ" to 8, "nau" to 9, "नौ" to 9, "das" to 10, "दस" to 10,
        "gyarah" to 11, "ग्यारह" to 11, "barah" to 12, "बारह" to 12, "pandrah" to 15, "पंद्रह" to 15,
        "bees" to 20, "बीस" to 20, "pachees" to 25, "पच्चीस" to 25, "tees" to 30, "तीस" to 30,
        "chalis" to 40, "चालीस" to 40, "paintalis" to 45, "पैंतालीस" to 45, "pachaas" to 50, "pachas" to 50, "पचास" to 50,
        "saath" to 60, "साठ" to 60, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
        "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "fifteen" to 15, "twenty" to 20, "thirty" to 30,
    )

    private val callWords = listOf("call", "कॉल", "काल", "कोल", "dial", "डायल")
    private val particles = listOf(
        "ko", "को", "se", "से", "ka", "का", "ki", "की", "ke", "के", "laga", "lagao", "lagana", "लगा", "लगाओ", "लगाना",
        "kar", "karo", "कर", "करो", "de", "दे", "dena", "देना", "please", "plz", "ek", "एक", "zara", "जरा", "ज़रा",
        "jaldi", "जल्दी", "phone", "bhai", "भाई", "yaar", "यार", "mujhe", "मुझे", "hai", "है", "na", "ना", "abhi", "अभी",
        "wo", "वो", "aur", "और", "baat", "बात", "karwa", "करवा", "karna", "करना", "number", "नंबर", "mera", "मेरा", "meri", "मेरी",
        "sunn", "sun", "सुन", "suno", "सुनो", "ab", "अब", "chal", "चल", "ji", "जी", "me", "mein", "में", "par", "pe", "पर", "पे",
        "on", "kisi", "किसी", "the", "a", "my", "app", "ap", "एप", "ऐप", "to", "turn", "do", "दो", "dijiye", "दीजिए",
    )
    private val digitWords = mapOf(
        "zero" to '0', "ज़ीरो" to '0', "जीरो" to '0', "शून्य" to '0', "ek" to '1', "एक" to '1', "do" to '2', "दो" to '2',
        "teen" to '3', "तीन" to '3', "char" to '4', "chaar" to '4', "चार" to '4', "paanch" to '5', "panch" to '5', "पांच" to '5', "पाँच" to '5',
        "chhe" to '6', "chah" to '6', "छह" to '6', "छः" to '6', "छे" to '6', "saat" to '7', "सात" to '7', "aath" to '8', "आठ" to '8',
        "nau" to '9', "नौ" to '9', "one" to '1', "two" to '2', "three" to '3', "four" to '4', "five" to '5', "six" to '6',
        "seven" to '7', "eight" to '8', "nine" to '9',
    )
    private val playWords = listOf(
        "play", "chala", "chalao", "चला", "चलाओ", "baja", "bajao", "बजा", "बजाओ", "suna", "sunao", "सुना", "सुनाओ",
        "laga", "lagao", "लगा", "लगाओ", "sunna", "सुनना", "chalana", "चलाना",
    )
    private val songNouns = listOf(
        "gaana", "gana", "gaane", "gane", "song", "songs", "music", "गाना", "गाने", "गीत", "संगीत", "म्यूजिक", "सॉन्ग", "सोंग", "गाणा",
    )
    private val playStop = particles + playWords + songNouns + listOf(
        "wala", "wali", "vala", "वाला", "वाली", "koi", "kuch", "कोई", "कुछ", "achha", "accha", "अच्छा", "spotify", "youtube",
        "saavn", "jiosaavn", "mere", "मेरे", "pasand", "पसंद", "chalu", "चालू",
    )
    private val hindiMarkers = setOf("kitne", "kitni", "baje", "batao", "bata", "kya", "kitna", "karo", "kar", "kholo", "khol", "badhao", "lagao", "chalao", "hai", "hain", "ka", "ki", "ko", "ke", "laga", "chalu", "band")

    private fun words(s: String) = s.split(Regex("[\\s,.!?।]+")).filter { it.isNotEmpty() }
    private fun hasAny(ws: List<String>, list: List<String>) = ws.any { it in list }
    private fun num(w: String): Int? = w.toIntOrNull() ?: numberWords[w]

    private fun isHindi(raw: String, ws: List<String>) = raw.any { it.code in 0x0900..0x097F } || ws.any { it in hindiMarkers }

    private fun reply(hi: Boolean, hindi: String, english: String) = if (hi) hindi to "hi-IN" else english to "en-IN"

    /** The understood command, or null when it is for the brain. [handsFreeOn] tells the wake-up phrase from chatter. */
    fun parse(raw: String, env: FastEnv, handsFreeOn: Boolean = true): FastResult? {
        var t = raw.lowercase().trim()
        for ((k, v) in aliases) t = t.replace(k, v)
        val ws = words(t)
        if (ws.isEmpty()) return null
        val hi = isHindi(raw, ws)

        // wake-up phrase, whatever else is going on
        if (!handsFreeOn && hasAny(ws, listOf("unmute", "jaag", "jag", "uth", "freefall", "जाग", "उठ")) && ws.size <= 4) {
            val (s, l) = reply(hi, "हाँ, बोलिए।", "Yes, I'm listening.")
            return FastResult(listOf(FastAction.HandsFree(true)), s, l)
        }
        if (ws.size > 16) return null

        // stop what is running
        if (ws.size <= 2 && hasAny(ws, listOf("stop", "ruko", "ruk", "cancel", "रुको", "रुक", "बस", "रोको", "रोक"))) {
            return FastResult(listOf(FastAction.StopTask))
        }

        // stop listening: "chup ho ja", "mute", "so ja", "stop listening"
        if ((hasAny(ws, listOf("chup", "चुप", "mute", "shant", "शांत")) && ws.size <= 4) ||
            ("so" in ws && "ja" in ws) || ("सो" in ws && "जा" in ws) || ("stop" in ws && "listening" in ws)
        ) {
            val (s, l) = reply(hi, "ठीक है, चुप हो गया। जगाना हो तो बोलना जाग जा।", "Okay, I'll stay quiet. Say wake up when you need me.")
            return FastResult(listOf(FastAction.HandsFree(false)), s, l)
        }

        // torch
        if (ws.size <= 7 && ("torch" in ws || "flashlight" in ws || ("flash" in ws && "light" in ws))) {
            val on = hasAny(ws, onWords); val off = hasAny(ws, offWords)
            return FastResult(listOf(FastAction.Torch(if (on && !off) true else if (off && !on) false else null)))
        }

        // volume
        if (ws.size <= 7 && "volume" in ws) {
            val up = hasAny(ws, upWords); val down = hasAny(ws, downWords)
            if (up || down) return FastResult(listOf(FastAction.Volume(up && !down)))
        }

        // what time is it
        if (ws.size <= 8 && (("kitne" in ws || "कितने" in ws) && ("baje" in ws || "बजे" in ws)) ||
            ("time" in ws && hasAny(ws, listOf("kya", "kitna", "batao", "bata", "what", "whats", "what's", "tell", "क्या", "बताओ", "बता"))) ||
            ("टाइम" in ws && hasAny(ws, listOf("क्या", "कितना", "बताओ", "बता")))
        ) {
            var h = env.hour24 % 12; if (h == 0) h = 12
            val m = env.minute
            val ampm = if (env.hour24 < 12) "AM" else "PM"
            val (s, l) = reply(hi, if (m == 0) "अभी $h बजे हैं।" else "अभी $h बजकर $m मिनट हुए हैं।", if (m == 0) "It's $h $ampm." else "It's $h:%02d $ampm.".format(m))
            return FastResult(emptyList(), s, l)
        }

        // battery
        if ("battery" in ws && ws.size <= 6 && !hasAny(ws, listOf("saver", "setting", "settings", "सेवर"))) {
            val pct = env.batteryPct
            if (pct != null) {
                val (s, l) = reply(hi, "बैटरी $pct प्रतिशत है" + (if (env.charging) ", चार्ज हो रही है।" else "।"), "Battery is at $pct percent" + (if (env.charging) " and charging." else "."))
                return FastResult(emptyList(), s, l)
            }
        }

        // timer: "5 minute ka timer", "do ghante ka timer"
        if (ws.size <= 10 && "timer" in ws) {
            var total = 0
            val parts = ArrayList<String>()
            for (i in 1 until ws.size) {
                val n = num(ws[i - 1]) ?: continue
                when (ws[i]) {
                    "minute", "minutes", "min", "mint", "मिनट" -> { total += n * 60; parts.add("$n ${if (hi) "मिनट" else "minute" + (if (n == 1) "" else "s")}") }
                    "second", "seconds", "sec", "सेकंड", "सेकण्ड", "सेकेंड" -> { total += n; parts.add("$n ${if (hi) "सेकंड" else "seconds"}") }
                    "ghanta", "ghante", "hour", "hours", "घंटा", "घंटे" -> { total += n * 3600; parts.add("$n ${if (hi) "घंटे" else "hour" + (if (n == 1) "" else "s")}") }
                }
            }
            if (total > 0) {
                val (s, l) = reply(hi, "ठीक है, " + parts.joinToString(" ") + " का टाइमर लगा दिया।", "Okay, timer set for " + parts.joinToString(" ") + ".")
                return FastResult(listOf(FastAction.Timer(total)), s, l)
            }
            return null
        }

        tryCall(ws, env)?.let { return it }
        tryPlay(ws)?.let { return it }

        // media controls (short sentences only; "play <song name>" is the play command above)
        if (ws.size <= 4) {
            val musicNoun = hasAny(ws, listOf("gaana", "gana", "song", "music", "गाना", "गाने", "म्यूजिक"))
            val media = when {
                "pause" in ws || (musicNoun && hasAny(ws, offWords)) -> "pause"
                ws.size == 1 && (ws[0] == "play" || ws[0] == "resume") -> "play"
                hasAny(ws, listOf("next", "agla", "अगला", "skip")) -> "next"
                hasAny(ws, listOf("previous", "prev", "pichla", "पिछला")) -> "previous"
                else -> null
            }
            if (media != null) return FastResult(listOf(FastAction.Media(media)))
        }

        // scroll
        val downW = listOf("down", "neeche", "niche", "नीचे")
        val upW = listOf("up", "upar", "ऊपर", "उपर")
        if (("scroll" in ws && ws.size <= 5) || (ws.size == 1 && (ws[0] in downW || ws[0] in upW))) {
            return FastResult(listOf(FastAction.Scroll(hasAny(ws, upW))))
        }

        // screen utilities
        if ("screenshot" in ws && ws.size <= 5) return FastResult(listOf(FastAction.Global("screenshot")))
        if (("notification" in ws || "notifications" in ws) && ws.size <= 5) return FastResult(listOf(FastAction.Global("notifications")))
        if ("lock" in ws && ("phone" in ws || "screen" in ws) && ws.size <= 5) return FastResult(listOf(FastAction.Global("lock")))

        // settings pages: "wifi settings", "bluetooth khol"
        val page = when { "wifi" in ws -> "wifi"; "bluetooth" in ws -> "bluetooth"; "hotspot" in ws -> "hotspot"; else -> null }
        if (page != null && ws.size <= 5 && (hasAny(ws, openWords) || "settings" in ws || hasAny(ws, onWords) || hasAny(ws, offWords))) {
            val toggle = hasAny(ws, onWords) || hasAny(ws, offWords)
            val (s, l) = if (toggle) reply(hi, "Android अब ये खुद चालू-बंद नहीं करने देता, इसलिए settings खोल दी है, वहाँ से कर लीजिए।", "Android doesn't let apps flip this, so I opened the settings page.") else "" to "en-IN"
            return FastResult(listOf(FastAction.Settings(page)), s, l)
        }

        // navigation: only very short sentences, so ordinary talk about "home" does not trigger it
        if (ws.size <= 3) {
            val nav = when { "home" in ws -> "home"; "back" in ws || "wapas" in ws -> "back"; "recent" in ws || "recents" in ws -> "recents"; else -> null }
            if (nav != null) return FastResult(listOf(FastAction.Global(nav)))
        }

        // open an app, but only when that is the whole request: "open youtube and search ..." is for the brain
        if (hasAny(ws, openWords) && ws.size <= 7) {
            val app = AppMatch.findIn(env.apps, t) ?: AppMatch.findSoundAlike(env.apps, ws.filter { it !in openWords })
            if (app != null) {
                val nameTokens = words(app.label.lowercase()).toSet() + AppMatch.norm(app.label)
                val leftover = ws.filter { it !in openWords && it !in particles && it !in nameTokens && AppMatch.norm(it) != AppMatch.norm(app.label) &&
                    !AppMatch.norm(app.label).contains(AppMatch.norm(it)) && AppMatch.skel(it) != AppMatch.skel(app.label) }
                if (leftover.isEmpty()) return FastResult(listOf(FastAction.OpenApp(app)))
            }
        }
        return null
    }

    private fun tryCall(ws: List<String>, env: FastEnv): FastResult? {
        val hasCall = hasAny(ws, callWords) || ("phone" in ws && hasAny(ws, listOf("laga", "lagao", "लगा", "लगाओ", "kar", "कर")))
        if (!hasCall) return null
        val digits = StringBuilder()
        for (w in ws) { if (w.all { it.isDigit() }) digits.append(w) else digitWords[w]?.let { digits.append(it) } }
        if (digits.length >= 7) return FastResult(listOf(FastAction.Call(digits.toString())))
        val name = ws.filter { it !in callWords && it !in particles }.joinToString(" ").trim()
        if (name.isEmpty()) return null
        if (!env.hasContact(name)) return null   // not sure who: the brain can look at the screen and ask
        return FastResult(listOf(FastAction.CallContact(name)))
    }

    private fun tryPlay(ws: List<String>): FastResult? {
        val noun = hasAny(ws, songNouns)
        val verb = hasAny(ws, playWords)
        if (!(verb && (noun || "play" in ws))) return null
        val query = ws.filter { it !in playStop }.joinToString(" ").trim()
        val app = when {
            "spotify" in ws -> "Spotify"
            "youtube" in ws && "music" in ws -> "YouTube Music"
            "youtube" in ws -> "YouTube"
            "saavn" in ws || "jiosaavn" in ws -> "JioSaavn"
            else -> ""
        }
        return FastResult(listOf(FastAction.Play(query, app)))
    }
}
