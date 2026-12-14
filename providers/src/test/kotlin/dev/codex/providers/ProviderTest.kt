package dev.codex.providers

import dev.codex.core.*
import kotlinx.coroutines.*
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class ProviderTest {
    private val prompt = listOf(Message("user", "Hello"))
    private val tools = listOf(ToolSpec("read", "Read a file", json("type" to "object"), Risk.READ))
    private fun MockWebServer.profile(protocol: Protocol = Protocol.CHAT) = ProviderProfile("Custom", url("/v1").toString(), "custom.v3", protocol)
    private fun MockWebServer.sse(vararg events: String) = enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
        .setChunkedBody(events.joinToString("") { "data: " + it + "\n\n" }, 5))
    private fun server(test: suspend MockWebServer.() -> Unit) = runBlocking {
        MockWebServer().use { server -> server.start(); server.test() }
    }

    @Test fun streamedChat() = server {
        sse(
            """{"choices":[{"delta":{"content":"Привет"}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"id1","function":{"name":"read","arguments":"{\"path\":"}}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"file\"}"}}]},"finish_reason":"tool_calls"}]}""",
            """{"choices":[],"usage":{"prompt_tokens":18,"completion_tokens":7}}""", "[DONE]"
        )
        val text = StringBuilder()
        val reply = ProviderEngine(profile(), "example", mapOf("X-Project" to "android")).complete(prompt, tools) { text.append(it) }
        assertEquals("Привет", text.toString())
        assertEquals("file", reply.message.calls.single().args.text("path"))
        assertEquals(18, reply.inputTokens)
        assertEquals(7, reply.outputTokens)
        val request = takeRequest()
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("Bearer example", request.getHeader("Authorization"))
        assertEquals("android", request.getHeader("X-Project"))
        assertEquals("custom.v3", parseObject(request.body.readUtf8()).text("model"))
    }

    @Test fun responsesDeduplicatesFinalTextAndCarriesCalls() = server {
        sse(
            """{"type":"response.output_text.delta","delta":"one"}""",
            """{"type":"response.completed","response":{"status":"completed","output":[{"type":"message","content":[{"text":"one"}]},{"type":"function_call","name":"read","call_id":"x","arguments":"{}"}]}}"""
        )
        val engine = ProviderEngine(profile(Protocol.RESPONSES))
        val answer = engine.complete(prompt, tools) {}
        assertEquals("one", answer.message.text)
        assertEquals("x", answer.message.calls.single().id)
        assertEquals("/v1/responses", takeRequest().path)
        sse("""{"type":"response.completed","response":{"output":[{"type":"message","content":[{"text":"two"}]}]}}""")
        engine.complete(prompt + answer.message + Message("tool", "data", callId = "x", name = "read"), tools) {}
        val result = parseObject(takeRequest().body.readUtf8()).list("input").last()
        assertEquals("function_call_output", result.text("type"))
        assertEquals("x", result.text("call_id"))
    }

    @Test fun anthropicUsageAndToolInput() = server {
        sse(
            """{"type":"message_start","message":{"usage":{"input_tokens":21}}}""",
            """{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","name":"read","id":"t","input":{}}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{\"a\":1}"}}""",
            """{"type":"message_delta","usage":{"output_tokens":6}}""", """{"type":"message_stop"}"""
        )
        val reply = ProviderEngine(profile(Protocol.ANTHROPIC).copy(auth = Auth.API_KEY), "example").complete(prompt, tools) {}
        assertEquals(21, reply.inputTokens)
        assertEquals(6, reply.outputTokens)
        assertEquals(1, reply.message.calls.single().args.num("a"))
        val request = takeRequest()
        assertEquals("/v1/messages", request.path)
        assertEquals("example", request.getHeader("x-api-key"))
        assertEquals("2023-06-01", request.getHeader("anthropic-version"))
    }

    @Test fun geminiCarriesSignatureAndAvoidsThoughtText() = server {
        sse("""{"candidates":[{"content":{"parts":[{"thought":true,"text":"omitted"},{"functionCall":{"name":"read","args":{}},"thoughtSignature":"signature"}]},"finishReason":"STOP"}]}""")
        val reply = ProviderEngine(profile(Protocol.GEMINI).copy(auth = Auth.GOOGLE), "example").complete(prompt, tools) {}
        assertEquals("signature", reply.message.calls.single().signature)
        assertEquals("", reply.message.text)
        val request = takeRequest()
        assertEquals("/v1/models/custom.v3:streamGenerateContent?alt=sse", request.path)
        assertEquals("example", request.getHeader("x-goog-api-key"))
        assertNull(request.getHeader("Authorization"))
    }

    @Test fun fallbackStaysWithinProvider() = server {
        enqueue(MockResponse().setResponseCode(429))
        enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"ok"},"finish_reason":"stop"}]}"""))
        val reply = ProviderEngine(profile().copy(streaming = false, fallback = "local")).complete(prompt, tools) {}
        assertEquals("ok", reply.message.text)
        assertEquals("custom.v3", parseObject(takeRequest().body.readUtf8()).text("model"))
        assertEquals("local", parseObject(takeRequest().body.readUtf8()).text("model"))
    }

    @Test fun modelDiscoveryBeforeSelectingModel() = server {
        enqueue(MockResponse().setBody("""{"models":[{"name":"models/a"}],"nextPageToken":"p"}"""))
        enqueue(MockResponse().setBody("""{"models":[{"name":"models/b"}]}"""))
        assertEquals(listOf("a", "b"), ProviderEngine(profile(Protocol.GEMINI).copy(model = "")).models())
        assertEquals("/v1/models", takeRequest().path)
        assertEquals("/v1/models?pageToken=p", takeRequest().path)
    }

    @Test fun cancellationInterruptsRead() = server {
        enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        coroutineScope {
            val job = launch(Dispatchers.IO) { ProviderEngine(profile()).complete(prompt, tools) {} }
            assertNotNull(takeRequest(5, TimeUnit.SECONDS))
            withTimeout(5000) { job.cancelAndJoin() }
        }
    }

    @Test fun refusesRedirectsAndIncompleteCalls() = server {
        enqueue(MockResponse().setResponseCode(302).setHeader("Location", url("/leak")))
        sse("""{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"read","arguments":"{}"}}]}}]}""")
        val engine = ProviderEngine(profile(), "example")
        assertTrue(runCatching { engine.models() }.exceptionOrNull() is IOException)
        assertTrue(runCatching { engine.complete(prompt, tools) {} }.exceptionOrNull() is IllegalStateException)
        assertEquals(2, requestCount)
    }

    @Test fun customAuthenticationHeaderIsConfigurableAndValidated() = server {
        enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"ok"},"finish_reason":"stop"}]}"""))
        val selected = profile().copy(
            auth = Auth.CUSTOM_HEADER,
            authHeaderName = "X-Api-Key",
            authPrefix = "Token "
        )
        val reply = ProviderEngine(selected, "secret-value").complete(prompt, tools) {}
        assertEquals("ok", reply.message.text)
        val request = takeRequest()
        assertEquals("Token secret-value", request.getHeader("X-Api-Key"))
        assertNull(request.getHeader("Authorization"))

        assertThrows(IllegalArgumentException::class.java) {
            selected.copy(authHeaderName = "Bad Header").validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            selected.copy(authHeaderName = "Host").validate()
        }
    }

    @Test fun blocksPlaintextAndUrlCredentials() {
        for (bad in listOf("http://example.org", "https://user:pass@example.org", "https://example.org/?key=a")) {
            assertThrows(IllegalArgumentException::class.java) { ProviderProfile("test", bad, "id").validate() }
        }
    }

    @Test fun disabledToolsAndMissingFinishNeverRun() = server {
        val partial = """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"read","arguments":"{}"}}]}}]}"""
        sse(partial, "[DONE]")
        sse(partial, """{"choices":[{"finish_reason":"tool_calls","delta":{}}]}""", "[DONE]")
        assertThrows(IllegalStateException::class.java) {
            runBlocking { ProviderEngine(profile()).complete(prompt, tools) {} }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { ProviderEngine(profile().copy(tools = false)).complete(prompt, tools) {} }
        }
        takeRequest()
        assertNull(parseObject(takeRequest().body.readUtf8())["tools"])
    }

    @Test fun imagesRequireConsentAndUseInlineData() = server {
        val image = listOf(Message("user", "Caption", image = "data:image/png;base64,YWJj"))
        assertTrue(runCatching { ProviderEngine(profile()).complete(image, tools) {} }.isFailure)
        assertEquals(0, requestCount)
        enqueue(MockResponse().setBody("""{"type":"message","content":[{"type":"text","text":"caption"}]}"""))
        val reply = ProviderEngine(profile(Protocol.ANTHROPIC).copy(streaming = false, images = true)).complete(image, tools) {}
        assertEquals("caption", reply.message.text)
        val part = parseObject(takeRequest().body.readUtf8()).list("messages").single().list("content").first()
        assertEquals("YWJj", part.obj("source")?.text("data"))
    }
}
