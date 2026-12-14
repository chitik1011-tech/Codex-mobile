package dev.codex.providers

import dev.codex.core.Message
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class CapabilitiesTest {
    private val prompt = listOf(Message("user", "hello"))
    private fun preset(name: String) = ProviderProfile.presets.single { it.name == name }
    private fun ProviderProfile.payload() = adapter.body(this, prompt, emptyList())

    @Test fun fastTierRequiresAnExplicitSupportedChoice() {
        val original = preset("OpenAI").selectModel("gpt-6.3-astra")
        assertNull(original.payload()["service_tier"])
        val fast = original.copy(speed = "priority", effort = "max")
        fast.validate()
        assertEquals("max", fast.payload().obj("reasoning")?.text("effort"))
        assertEquals("priority", fast.payload().text("service_tier"))
        assertThrows(IllegalArgumentException::class.java) { fast.copy(speed = "ultrafast").validate() }
        assertThrows(IllegalArgumentException::class.java) { fast.copy(baseUrl = "https://example.org/v1").validate() }
        val unknown = fast.selectModel("Astra 6.3")
        assertEquals("Astra 6.3", unknown.payload().text("model"))
        assertEquals("", unknown.effort)
        assertNull(unknown.payload()["service_tier"])
        assertFalse(unknown.supportsFast)
        assertTrue(unknown.efforts.isEmpty())
    }

    @Test fun fieldsFollowTheWireProtocol() {
        val chat = preset("OpenAI Chat").copy(effort = "high", speed = "priority")
        chat.validate()
        assertEquals("high", chat.payload().text("reasoning_effort"))
        assertEquals("priority", chat.payload().text("service_tier"))
        assertNotNull(chat.payload().obj("stream_options"))
        val claude = preset("Anthropic").selectModel("claude-opus-5-5").copy(speed = "priority", effort = "low")
        claude.validate()
        assertEquals("fast", claude.payload().text("speed"))
        assertEquals("low", claude.payload().obj("output_config")?.text("effort"))
        val gemini = preset("Google Gemini").copy(effort = "minimal")
        gemini.validate()
        assertEquals("MINIMAL", gemini.payload().obj("generationConfig")?.obj("thinkingConfig")?.text("thinkingLevel"))
        assertThrows(IllegalArgumentException::class.java) { gemini.copy(model = "gemini-2.5-flash").validate() }
        val router = preset("OpenRouter").copy(effort = "medium")
        assertEquals("medium", router.payload().obj("reasoning")?.text("effort"))
        assertNull(router.payload()["reasoning_effort"])
    }

    @Test fun catalogRestrictsCapabilitiesOnlyForMatchingEndpoint() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody("""{"data":[{"id":"vendor/alpha","supported_parameters":["reasoning"],
                "reasoning":{"supported_efforts":["high","low"],"mandatory":true},"architecture":{"input_modalities":["text"]},
                "context_length":8192,"top_provider":{"max_completion_tokens":900}}]}"""))
            val custom = preset("OpenRouter").copy(baseUrl = server.url("/v1").toString(), images = true)
            val catalog = ProviderEngine(custom).catalog()
            assertEquals("/v1/models", server.takeRequest().path)
            val selected = custom.selectModel("vendor/alpha", catalog)
            assertFalse(selected.images)
            assertFalse(selected.tools)
            assertEquals(8192, selected.context)
            assertEquals(900, selected.maxOutput)
            assertEquals(listOf("low", "high"), selected.efforts)
            assertThrows(IllegalArgumentException::class.java) { selected.copy(effort = "medium").validate() }
            assertTrue(preset("OpenRouter").selectModel("vendor/alpha", catalog).tools)
        }
    }

    @Test fun googleCatalogOmitsEmbeddingsAndDeduplicatesIds() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody("""{"models":[
                {"name":"models/embedding","supportedGenerationMethods":["embedContent"]},
                {"name":"models/text","supportedGenerationMethods":["generateContent"]}, {"name":"models/text"}]}"""))
            val profile = preset("Google Gemini").copy(baseUrl = server.url("/v1beta").toString(), model = "")
            assertEquals(listOf("text"), ProviderEngine(profile).models())
        }
    }

    @Test fun azureV1UsesDeploymentIdAndApiKey() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody("""{"output":[{"type":"message","content":[{"text":"ok"}]}]}"""))
            val azure = preset("Azure OpenAI").copy(baseUrl = server.url("/openai/v1/").toString(), model = "deployment A", streaming = false)
            ProviderEngine(azure, "test-key").complete(prompt, emptyList()) {}
            val request = server.takeRequest()
            assertEquals("/openai/v1/responses", request.path)
            assertEquals("test-key", request.getHeader("api-key"))
            assertNull(request.getHeader("Authorization"))
            assertEquals("deployment A", parseObject(request.body.readUtf8()).text("model"))
            val azureChat = azure.copy(protocol = Protocol.CHAT, baseUrl = "https://sample.openai.azure.com/openai/v1")
            assertEquals(4096, azureChat.payload().num("max_completion_tokens"))
            assertNull(azureChat.payload()["max_tokens"])
        }
    }

    @Test fun ollamaUsesKeylessOpenAIEndpoint() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"ok"},"finish_reason":"stop"}]}"""))
            val local = preset("Ollama").copy(baseUrl = server.url("/v1").toString(), model = "llama3.2", streaming = false)
            ProviderEngine(local).complete(prompt, emptyList()) {}
            val request = server.takeRequest()
            assertEquals("/v1/chat/completions", request.path)
            assertNull(request.getHeader("Authorization"))
            val body = parseObject(request.body.readUtf8())
            assertEquals("false", body.text("stream"))
            assertNull(body["service_tier"])
        }
    }
}
