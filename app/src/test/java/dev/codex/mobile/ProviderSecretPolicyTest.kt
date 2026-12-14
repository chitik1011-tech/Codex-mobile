package dev.codex.mobile

import dev.codex.providers.Auth
import dev.codex.providers.ProviderProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ProviderSecretPolicyTest {
    private val profile = ProviderProfile.presets.first().copy(baseUrl = "https://api.example.test/v1")

    @Test
    fun blankFieldsRetainCredentialsOnlyForTheSameEndpoint() {
        val existing = ProviderSecret(profile.name, profile.baseUrl, "secret", mapOf("X-Tenant" to "tenant-a"))
        val retained = mergeProviderSecret(existing, profile, "", "")
        assertEquals("secret", retained.apiKey)
        assertEquals(mapOf("X-Tenant" to "tenant-a"), retained.headers)

        val changedEndpoint = profile.copy(baseUrl = "https://other.example.test/v1")
        val cleared = mergeProviderSecret(existing, changedEndpoint, "", "")
        assertEquals("", cleared.apiKey)
        assertEquals(emptyMap<String, String>(), cleared.headers)
    }

    @Test
    fun explicitEmptyObjectClearsCustomHeadersButKeepsApiKey() {
        val existing = ProviderSecret(profile.name, profile.baseUrl, "secret", mapOf("X-Tenant" to "tenant-a"))
        val updated = mergeProviderSecret(existing, profile, "", "{}")
        assertEquals("secret", updated.apiKey)
        assertEquals(emptyMap<String, String>(), updated.headers)
    }

    @Test
    fun customHeadersMustBeStringValuesAndCannotOverrideTransport() {
        assertThrows(IllegalArgumentException::class.java) {
            mergeProviderSecret(null, profile, "", """{"X-Tenant": 42}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            mergeProviderSecret(null, profile, "", """{"Host":"attacker.example"}""")
        }
    }

    @Test
    fun noAuthenticationProfileDoesNotRetainAnApiKey() {
        val noAuth = mergeProviderSecret(null, profile.copy(auth = Auth.NONE), "secret", "")
        assertEquals("", noAuth.apiKey)
    }

    @Test
    fun apiKeyFormatsAreNotReservedForClearCommands() {
        val literal = mergeProviderSecret(null, profile, "{}", "")
        assertEquals("{}", literal.apiKey)
    }

    @Test
    fun explicitClearRemovesOnlyTheApiKeyAndPreservesCustomHeaders() {
        val existing = ProviderSecret(profile.name, profile.baseUrl, "secret", mapOf("X-Tenant" to "tenant-a"))
        val cleared = clearApiKey(existing)
        assertEquals("", cleared?.apiKey)
        assertEquals(mapOf("X-Tenant" to "tenant-a"), cleared?.headers)
        assertEquals(null, clearApiKey(ProviderSecret(profile.name, profile.baseUrl, "secret")))
    }
}
