package dev.codex.mobile

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.codex.core.Message
import dev.codex.integrations.PluginConfig
import dev.codex.providers.Auth
import dev.codex.providers.ProviderProfile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.codexDataStore by preferencesDataStore(name = "codex_mobile")
private val SNAPSHOT = stringPreferencesKey("snapshot_v1")
private val ENCRYPTED_SECRETS = stringPreferencesKey("provider_secrets_aes_gcm_v1")
private val storageJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

@Serializable
internal data class StoredThread(
    val id: String,
    val project: String = "",
    val title: String = "New chat",
    val updated: Long = 0L,
    val messages: List<Message> = emptyList(),
    val pinned: Boolean = false,
    val inputTokens: Int = 0,
    val outputTokens: Int = 0
)

@Serializable
internal data class StoredAppSnapshot(
    val theme: String = "SYSTEM",
    val permission: String = "CONFIRM",
    val projects: List<String> = emptyList(),
    val project: String = "",
    val threads: List<StoredThread> = emptyList(),
    val activeThreadId: String = "",
    val profiles: List<ProviderProfile> = emptyList(),
    val hiddenPresetNames: List<String> = emptyList(),
    val activeProfileName: String = "",
    val plugins: PluginConfig = PluginConfig(),
    val planOnly: Boolean = false,
    val workerModels: List<String> = emptyList()
)

@Serializable
internal data class ProviderSecret(
    val profileName: String,
    val baseUrl: String,
    val apiKey: String = "",
    val headers: Map<String, String> = emptyMap()
)

internal class AppStorage(context: Context) {
    private val store: DataStore<Preferences> = context.applicationContext.codexDataStore
    private val mutex = Mutex()

    suspend fun loadSnapshot(): StoredAppSnapshot = mutex.withLock {
        val raw = store.data.first()[SNAPSHOT] ?: return StoredAppSnapshot()
        decodeSnapshot(raw)
    }

    suspend fun saveSnapshot(snapshot: StoredAppSnapshot) = mutex.withLock {
        store.edit { preferences -> preferences[SNAPSHOT] = storageJson.encodeToString(snapshot.bounded()) }
    }

    suspend fun saveProfile(profile: ProviderProfile, enteredKey: String, enteredHeaders: String): StoredAppSnapshot =
        mutex.withLock {
            val prefs = store.data.first()
            val snapshot = decodeSnapshot(prefs[SNAPSHOT])
            val secrets = decryptSecrets(prefs[ENCRYPTED_SECRETS]).toMutableList()
            val oldProfile = snapshot.profiles.firstOrNull { it.name == profile.name }
                ?: ProviderProfile.presets.firstOrNull { it.name == profile.name }
            val oldSecret = secrets.firstOrNull { it.profileName == profile.name }
            val sameEndpoint = oldProfile?.baseUrl == profile.baseUrl && oldSecret?.baseUrl == profile.baseUrl
            val merged = mergeProviderSecret(oldSecret.takeIf { sameEndpoint }, profile, enteredKey, enteredHeaders)
            secrets.removeAll { it.profileName == profile.name }
            if (merged.apiKey.isNotEmpty() || merged.headers.isNotEmpty()) secrets += merged
            val updated = snapshot.copy(
                profiles = (snapshot.profiles.filterNot { it.name == profile.name } + profile).takeLast(40),
                hiddenPresetNames = snapshot.hiddenPresetNames - profile.name,
                activeProfileName = profile.name
            )
            store.edit { preferences ->
                preferences[SNAPSHOT] = storageJson.encodeToString(updated.bounded())
                if (secrets.isEmpty()) preferences.remove(ENCRYPTED_SECRETS)
                else preferences[ENCRYPTED_SECRETS] = encryptSecrets(secrets)
            }
            updated
        }

    suspend fun selectProfile(profile: ProviderProfile): StoredAppSnapshot = mutex.withLock {
        val prefs = store.data.first()
        val snapshot = decodeSnapshot(prefs[SNAPSHOT])
        val secrets = decryptSecrets(prefs[ENCRYPTED_SECRETS]).toMutableList()
        val savedProfile = snapshot.profiles.firstOrNull { it.name == profile.name }
            ?: ProviderProfile.presets.firstOrNull { it.name == profile.name }
        if (savedProfile != null && savedProfile.baseUrl != profile.baseUrl) {
            secrets.removeAll { it.profileName == profile.name }
        }
        val updated = snapshot.copy(
            profiles = (snapshot.profiles.filterNot { it.name == profile.name } + profile).takeLast(40),
            hiddenPresetNames = snapshot.hiddenPresetNames - profile.name,
            activeProfileName = profile.name
        )
        store.edit { preferences ->
            preferences[SNAPSHOT] = storageJson.encodeToString(updated.bounded())
            if (secrets.isEmpty()) preferences.remove(ENCRYPTED_SECRETS)
            else preferences[ENCRYPTED_SECRETS] = encryptSecrets(secrets)
        }
        updated
    }

    suspend fun deleteProfile(name: String): StoredAppSnapshot = mutex.withLock {
        val prefs = store.data.first()
        val snapshot = decodeSnapshot(prefs[SNAPSHOT])
        val secrets = decryptSecrets(prefs[ENCRYPTED_SECRETS]).filterNot { it.profileName == name }
        val isPreset = ProviderProfile.presets.any { it.name == name }
        val updated = snapshot.copy(
            profiles = snapshot.profiles.filterNot { it.name == name },
            hiddenPresetNames = if (isPreset) (snapshot.hiddenPresetNames + name).distinct() else snapshot.hiddenPresetNames,
            activeProfileName = snapshot.activeProfileName.takeUnless { it == name }.orEmpty()
        )
        store.edit { preferences ->
            preferences[SNAPSHOT] = storageJson.encodeToString(updated.bounded())
            if (secrets.isEmpty()) preferences.remove(ENCRYPTED_SECRETS)
            else preferences[ENCRYPTED_SECRETS] = encryptSecrets(secrets)
        }
        updated
    }

    suspend fun clearProviderKey(profileName: String): StoredAppSnapshot = mutex.withLock {
        val prefs = store.data.first()
        val snapshot = decodeSnapshot(prefs[SNAPSHOT])
        val secrets = decryptSecrets(prefs[ENCRYPTED_SECRETS])
            .mapNotNull { secret -> if (secret.profileName == profileName) clearApiKey(secret) else secret }
        store.edit { preferences ->
            if (secrets.isEmpty()) preferences.remove(ENCRYPTED_SECRETS)
            else preferences[ENCRYPTED_SECRETS] = encryptSecrets(secrets)
        }
        snapshot
    }

    suspend fun credentials(profileName: String, baseUrl: String): ProviderSecret? = mutex.withLock {
        val encrypted = store.data.first()[ENCRYPTED_SECRETS] ?: return null
        decryptSecrets(encrypted).firstOrNull { it.profileName == profileName && it.baseUrl == baseUrl }
    }

    private val pluginKey = stringPreferencesKey("plugin_credentials_aes_gcm_v1")

    suspend fun storeSecret(id: String, value: String) = mutex.withLock {
        require(id.length in 1..1024 && value.length <= 32_768)
        store.edit { prefs ->
            val secrets = decryptSecrets(prefs[pluginKey], "plugins").filterNot { it.profileName == id }.toMutableList()
            if (value.isNotBlank()) secrets += ProviderSecret(id, "", value)
            if (secrets.isEmpty()) prefs.remove(pluginKey)
            else prefs[pluginKey] = encryptSecrets(secrets, "plugins")
        }
        Unit
    }

    suspend fun secret(id: String): String = mutex.withLock {
        decryptSecrets(store.data.first()[pluginKey], "plugins").firstOrNull { it.profileName == id }?.apiKey.orEmpty()
    }

    private fun decodeSnapshot(raw: String?): StoredAppSnapshot {
        if (raw == null) return StoredAppSnapshot()
        return try {
            storageJson.decodeFromString<StoredAppSnapshot>(raw)
        } catch (_: SerializationException) {
            StoredAppSnapshot()
        } catch (_: IllegalArgumentException) {
            StoredAppSnapshot()
        }
    }

    private fun StoredAppSnapshot.bounded(): StoredAppSnapshot = copy(
        projects = projects.distinct().takeLast(100),
        threads = threads.take(64).map { thread ->
            thread.copy(
                title = thread.title.take(160),
                messages = dev.codex.core.compactHistory(thread.messages, 64, 96_000).map { it.copy(image = null) }
            )
        },
        profiles = profiles.takeLast(40),
        hiddenPresetNames = hiddenPresetNames.distinct().take(40)
    )
}

internal fun clearApiKey(secret: ProviderSecret): ProviderSecret? =
    secret.copy(apiKey = "").takeIf { it.headers.isNotEmpty() }

internal fun mergeProviderSecret(
    existing: ProviderSecret?,
    profile: ProviderProfile,
    enteredKey: String,
    enteredHeaders: String
): ProviderSecret {
    val apiKey = when {
        profile.auth == Auth.NONE -> ""
        enteredKey.isNotBlank() -> enteredKey.trim()
        existing?.baseUrl == profile.baseUrl -> existing.apiKey
        else -> ""
    }
    val headers = when {
        enteredHeaders.trim() == "{}" -> emptyMap()
        enteredHeaders.isBlank() && existing?.baseUrl == profile.baseUrl -> existing.headers
        enteredHeaders.isBlank() -> emptyMap()
        else -> parseCustomHeaders(enteredHeaders)
    }
    return ProviderSecret(profile.name, profile.baseUrl, apiKey, headers)
}

private fun parseCustomHeaders(raw: String): Map<String, String> {
    require(raw.length <= 16_384) { "Custom headers are too large." }
    val json = try {
        storageJson.parseToJsonElement(raw).jsonObject
    } catch (_: Exception) {
        throw IllegalArgumentException("Custom headers must be a JSON object of string values.")
    }
    require(json.size <= 64) { "At most 64 custom headers are allowed." }
    return json.mapValues { (name, value) ->
        require(name.matches(Regex("^[A-Za-z0-9-]{1,128}$"))) { "Invalid custom header name." }
        require(name.lowercase() !in setOf("host", "content-length", "transfer-encoding", "connection", "proxy-authorization")) {
            "Custom header cannot override a transport header."
        }
        val primitive = value as? JsonPrimitive
        require(primitive != null && primitive.isString) { "Custom header values must be strings." }
        val headerValue = primitive.content
        require(headerValue.length <= 8192 && headerValue.none { it == '\r' || it == '\n' }) { "Invalid custom header value." }
        headerValue
    }
}

private fun encryptSecrets(secrets: List<ProviderSecret>, scope: String = "provider"): String {
    val cleartext = storageJson.encodeToString(secrets).toByteArray(Charsets.UTF_8)
    try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keystoreKey())
        cipher.updateAAD(aad(scope))
        require(cleartext.size <= 1_048_548) { "Credential storage limit reached" }
        val encrypted = cipher.doFinal(cleartext)
        val iv = cipher.iv
        require(iv.size == 12) { "Unexpected AES/GCM nonce size." }
        val payload = ByteBuffer.allocate(iv.size + encrypted.size).put(iv).put(encrypted).array()
        return Base64.encodeToString(payload, Base64.NO_WRAP)
    } catch (_: Exception) {
        throw IllegalStateException("Could not encrypt provider credentials. Nothing was saved.")
    } finally {
        cleartext.fill(0)
    }
}

private fun decryptSecrets(encoded: String?, scope: String = "provider"): List<ProviderSecret> {
    if (encoded.isNullOrBlank()) return emptyList()
    val sealed = try {
        Base64.decode(encoded, Base64.NO_WRAP)
    } catch (_: IllegalArgumentException) {
        throw IllegalStateException("Saved provider credentials are unreadable. Re-enter them before sending.")
    }
    require(sealed.size in 29..1_048_576) { "Saved provider credentials are unreadable." }
    val nonce = sealed.copyOfRange(0, 12)
    val ciphertext = sealed.copyOfRange(12, sealed.size)
    val cleartext = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keystoreKey(), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad(scope))
        cipher.doFinal(ciphertext)
    } catch (_: Exception) {
        throw IllegalStateException("Saved provider credentials could not be decrypted. Re-enter them before sending.")
    }
    return try {
        storageJson.decodeFromString<List<ProviderSecret>>(cleartext.toString(Charsets.UTF_8))
    } catch (_: Exception) {
        throw IllegalStateException("Saved provider credentials could not be decoded. Re-enter them before sending.")
    } finally {
        cleartext.fill(0)
        sealed.fill(0)
    }
}

private fun keystoreKey(): SecretKey {
    val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    generator.init(
        KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build()
    )
    return generator.generateKey()
}

private fun aad(scope: String): ByteArray =
    "codex-mobile:$scope-secrets:v1".toByteArray(Charsets.UTF_8)

private const val KEY_ALIAS = "codex-mobile-provider-secrets-v1"
