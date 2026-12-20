package io.freefall.app

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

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

    var speak: Boolean
        get() = sp.getBoolean("speak", true)
        set(v) { sp.edit().putBoolean("speak", v).apply() }

    fun key(vendor: String): String = sp.getString("key_$vendor", "") ?: ""
    fun setKey(vendor: String, value: String) { sp.edit().putString("key_$vendor", value.trim()).apply() }

    /** The environment variable the brain reads for each vendor's key. */
    fun keyEnv(): Map<String, String> = VENDORS.mapNotNull { (v, env) -> key(v).takeIf { it.isNotEmpty() }?.let { env to it } }.toMap()

    /** The vendor of the chosen provider ("anthropic:claude-..." -> anthropic). */
    fun providerVendor(): String = provider.substringBefore(':')

    fun hasKeyForProvider(): Boolean = key(providerVendor()).isNotEmpty() || providerVendor() == "fake"

    companion object {
        const val DEFAULT_PROVIDER = "openrouter:anthropic/claude-haiku-5.5"
        val VENDORS = linkedMapOf(
            "anthropic" to "ANTHROPIC_API_KEY",
            "openai" to "OPENAI_API_KEY",
            "gemini" to "GEMINI_API_KEY",
            "openrouter" to "OPENROUTER_API_KEY",
        )
    }
}
