package io.freefall.core

/**
 * Turns pasted text (an api.txt, a chat message, notes) into keys per vendor, so keys are entered once and
 * never typed on a phone keyboard. Recognises a vendor by a label on the line ("groq:- gsk_...",
 * "gemini AQ.xxx") or by the key's own shape (gsk_ is Groq, AQ. and AIza are Gemini, sk-ant- is Anthropic,
 * sk-or- is OpenRouter). A line with a label and a URL sets that vendor's base URL (web2api style gateways).
 */
object KeyImport {
    class Found(val keys: Map<String, String>, val urls: Map<String, String>) {
        val count: Int get() = keys.size
    }

    private val LABELS = mapOf(
        "groq" to "groq", "gemini" to "gemini", "google" to "gemini", "anthropic" to "anthropic", "claude" to "anthropic",
        "openai" to "openai", "openrouter" to "openrouter", "web2api" to "web2api", "gemini-web2api" to "web2api",
    )
    private val TOKEN = Regex("""[A-Za-z0-9][A-Za-z0-9_\-.]{15,}""")
    private val URL = Regex("""https?://[^\s"'<>]+""")

    fun vendorOfKey(key: String): String? = when {
        key.startsWith("gsk_") -> "groq"
        key.startsWith("AIza") || key.startsWith("AQ.") -> "gemini"
        key.startsWith("sk-ant-") -> "anthropic"
        key.startsWith("sk-or-") -> "openrouter"
        key.startsWith("sk-proj-") -> "openai"
        else -> null
    }

    fun parse(text: String): Found {
        val keys = LinkedHashMap<String, String>()
        val urls = LinkedHashMap<String, String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val label = Regex("""[A-Za-z][A-Za-z0-9\-]*""").find(line)?.value?.lowercase()?.let { LABELS[it] }
            val url = URL.find(line)?.value
            if (label != null && url != null) urls[label] = url.trimEnd('/', ',', ';')
            val candidates = TOKEN.findAll(line.replace(URL, " ")).map { it.value.trimEnd('.', ',', ';') }
                .filter { it.any { c -> c.isDigit() } && it.any { c -> c.isLetter() } && !it.equals(label, true) }
                .toList()
            for (c in candidates) {
                val vendor = vendorOfKey(c) ?: label ?: continue
                keys.putIfAbsent(vendor, c)
            }
        }
        return Found(keys, urls)
    }

    /** "https://host" or "https://host/v1" -> the base the OpenAI-style client wants (…/v1). */
    fun openAiBase(url: String): String {
        val u = url.trim().trimEnd('/')
        return if (u.endsWith("/v1")) u else "$u/v1"
    }
}
