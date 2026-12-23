package io.freefall.app

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import io.freefall.core.KeyImport

/** Settings. API keys live in encrypted preferences and never leave the phone except to the vendor you chose. */
class Prefs(ctx: Context) {
    private val sp: SharedPreferences = try {
        val key = MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            ctx, "freefall_secure", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (_: Exception) {
        ctx.getSharedPreferences("freefall_plain", Context.MODE_PRIVATE)
    }

    init { seedOnce() }

    /** A private build ships with its owner's keys (BuildConfig is empty in public builds). Applied once, so removing a key sticks. */
    private fun seedOnce() {
        if (sp.getBoolean("seeded_v1", false)) return
        val e = sp.edit()
        if (BuildConfig.SEED_GEMINI.isNotEmpty()) e.putString("key_gemini", BuildConfig.SEED_GEMINI)
        if (BuildConfig.SEED_GROQ.isNotEmpty()) e.putString("key_groq", BuildConfig.SEED_GROQ)
        e.putString("provider", DEFAULT_PROVIDER).putString("fallbacks", DEFAULT_FALLBACKS)
        if (BuildConfig.SEED_GEMINI.isNotEmpty()) e.putString("mode", "drive").putBoolean("drive_consent", true).putBoolean("hands_free", true)
        e.putBoolean("seeded_v1", true).apply()
    }

    var provider: String
        get() = sp.getString("provider", DEFAULT_PROVIDER) ?: DEFAULT_PROVIDER
        set(v) { sp.edit().putString("provider", v.trim()).apply() }

    /** "dry-run" plans and shows, "drive" acts. */
    var mode: String
        get() = sp.getString("mode", "dry-run") ?: "dry-run"
        set(v) { sp.edit().putString("mode", v).apply() }

    var driveConsent: Boolean
        get() = sp.getBoolean("drive_consent", false)
        set(v) { sp.edit().putBoolean("drive_consent", v).apply() }

    /** Keep the microphone open and act on what is said (needs the microphone permission). */
    var handsFree: Boolean
        get() = sp.getBoolean("hands_free", false)
        set(v) { sp.edit().putBoolean("hands_free", v).apply() }

    var speak: Boolean
        get() = sp.getBoolean("speak", true)
        set(v) { sp.edit().putBoolean("speak", v).apply() }

    /** Models tried, in order, when the main one hits its limit, quota or an outage. Comma-separated vendor:model. */
    var fallbacks: String
        get() = sp.getString("fallbacks", DEFAULT_FALLBACKS) ?: DEFAULT_FALLBACKS
        set(v) { sp.edit().putString("fallbacks", v.trim()).apply() }

    /** Base URL of a self-hosted OpenAI-style gateway (the web2api vendor). */
    var gatewayUrl: String
        get() = sp.getString("web2api_url", "") ?: ""
        set(v) { sp.edit().putString("web2api_url", v.trim()).apply() }

    /** Saves every key found in pasted text. Returns the vendors that were set. */
    fun importKeys(text: String): List<String> {
        val found = KeyImport.parse(text)
        found.keys.forEach { (v, k) -> setKey(v, k) }
        found.urls["web2api"]?.let { gatewayUrl = it }
        return found.keys.keys.toList()
    }

    fun key(vendor: String): String = sp.getString("key_$vendor", "") ?: ""
    fun setKey(vendor: String, value: String) { sp.edit().putString("key_$vendor", value.trim()).apply() }

    /** The environment variable the brain reads for each vendor's key. */
    fun keyEnv(): Map<String, String> = VENDORS.mapNotNull { (v, env) -> key(v).takeIf { it.isNotEmpty() }?.let { env to it } }.toMap()

    /** Everything the brain reads from its environment: keys, the fallback chain (only models that have a key), the gateway URL. */
    fun brainEnv(): Map<String, String> {
        val env = LinkedHashMap(keyEnv())
        val chain = fallbacks.split(',').map { it.trim() }.filter { it.isNotEmpty() && key(it.substringBefore(':')).isNotEmpty() }
        env["FREEFALL_FALLBACKS"] = chain.joinToString(",")
        // Speech to text for any language: Whisper on Groq when there is a Groq key.
        if (key("groq").isNotEmpty()) env["FREEFALL_STT"] = "groq:whisper-large-v3-turbo"
        if (gatewayUrl.isNotEmpty()) env["FREEFALL_WEB2API_BASE_URL"] = KeyImport.openAiBase(gatewayUrl)
        return env
    }

    /** The vendor of the chosen provider ("anthropic:claude-..." -> anthropic). */
    fun providerVendor(): String = provider.substringBefore(':')

    fun hasKeyForProvider(): Boolean = key(providerVendor()).isNotEmpty() || providerVendor() == "fake" ||
        fallbacks.split(',').any { it.isNotBlank() && key(it.trim().substringBefore(':')).isNotEmpty() }

    companion object {
        const val DEFAULT_PROVIDER = "gemini:gemini-3.1-flash-lite"
        const val DEFAULT_FALLBACKS = "groq:qwen/qwen3.8-27b"
        val VENDORS = linkedMapOf(
            "gemini" to "GEMINI_API_KEY",
            "groq" to "GROQ_API_KEY",
            "anthropic" to "ANTHROPIC_API_KEY",
            "openai" to "OPENAI_API_KEY",
            "openrouter" to "OPENROUTER_API_KEY",
        )
    }
}
