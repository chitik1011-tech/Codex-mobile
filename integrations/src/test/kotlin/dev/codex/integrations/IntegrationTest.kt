package dev.codex.integrations

import dev.codex.core.Risk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64

class IntegrationTest {
    @get:Rule val dir = TemporaryFolder()
    private fun json(data: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(data)

    @Test fun permissionsAndConfig() {
        val root = dir.newFolder()
        val cfg = PluginConfig(githubWrite = true, httpEnabled = true)
            .install(McpServer("docs", "https://example.org/mcp", allowedTools = listOf("lookup")))
        val tools = PluginManager(root, cfg).tools()
        assertFalse(tools.any { it.spec.name == "git_push" })
        assertEquals(Risk.DESTRUCTIVE, tools.single { it.spec.name.startsWith("mcp_") }.spec.risk)
        val imported = PluginConfig.importConfig(cfg.export())
        assertFalse(imported.githubWrite || imported.httpEnabled || imported.servers.single().enabled)
        assertTrue(imported.remove("docs").servers.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { McpServer("docs", "http://example.org") }
        assertThrows(IllegalArgumentException::class.java) { McpServer("docs", "https://example.org/?key=bad") }
        assertThrows(IllegalArgumentException::class.java) { parse("[".repeat(60) + "]".repeat(60)) }
    }

    @Test fun boundaries() {
        val root = dir.newFolder()
        listOf("/etc", "../up", "src/.git/config", "a/../b").forEach { path ->
            assertThrows(IllegalArgumentException::class.java) { fileIn(root, path) }
        }
        assertThrows(IllegalArgumentException::class.java) { ensurePublishable("app/.env.local") }
        assertEquals("e69de29bb2d1d6434b8b29ae775ad8c2e48c5391", blobHash(byteArrayOf()))
    }

    @Test fun mcpArgumentsFollowAdvertisedSchema() {
        val schema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("limit") { put("type", "integer") }
                putJsonObject("query") { put("type", "string") }
            }
            putJsonArray("required") { add("query") }
        }
        validateMcpArguments(schema, buildJsonObject { put("query", "docs"); put("limit", 3) })
        assertThrows(IllegalArgumentException::class.java) {
            validateMcpArguments(schema, buildJsonObject { put("query", "docs"); put("limit", "3") })
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateMcpArguments(schema, buildJsonObject { put("query", "docs"); put("admin", true) })
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateMcpArguments(schema, buildJsonObject {})
        }
    }

    @Test fun mcpCredentialsDoNotFollowCrossOriginRedirects() = runBlocking {
        MockWebServer().use { configured ->
            MockWebServer().use { redirectTarget ->
                redirectTarget.start()
                configured.enqueue(MockResponse().setResponseCode(302).setHeader("Location", redirectTarget.url("/capture")))
                val client = okhttp3.OkHttpClient.Builder().followRedirects(true).followSslRedirects(true).build()
                val server = McpServer("docs", configured.url("/mcp").toString())
                assertThrows(IllegalStateException::class.java) {
                    runBlocking { Mcp(server, "secret-token", client).connect { Unit } }
                }
                val request = configured.takeRequest()
                assertEquals("Bearer secret-token", request.getHeader("Authorization"))
                assertEquals(0, redirectTarget.requestCount)
            }
        }
    }

    @Test fun mcpSessionAndSse() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-06-18","capabilities":{"tools":{}}}}""")
                .setHeader("Mcp-Session-Id", "test-session"))
            server.enqueue(MockResponse().setResponseCode(202))
            val event = """data: {"jsonrpc":"2.0","id":3,"result":{"tools":[{"name":"lookup","inputSchema":{"type":"object"}}]}}"""
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(event + "\n\n"))
            server.enqueue(json("""{"jsonrpc":"2.0","id":4,"result":{"content":[{"type":"text","text":"answer"}]}}"""))
            server.enqueue(MockResponse().setResponseCode(204))
            val cfg = PluginConfig(servers = listOf(McpServer("docs", server.url("/mcp").toString(), allowedTools = listOf("lookup"))))
            val tool = PluginManager(dir.newFolder(), cfg).tools().single { it.spec.name.startsWith("mcp_") }
            assertTrue(tool.run(buildJsonObject {}).contains("answer"))
            assertTrue(server.takeRequest().body.readUtf8().contains("initialize"))
            val initialized = server.takeRequest()
            assertEquals("test-session", initialized.getHeader("Mcp-Session-Id"))
            assertEquals("2025-06-18", initialized.getHeader("MCP-Protocol-Version"))
            assertTrue(server.takeRequest().body.readUtf8().contains("tools/list"))
            assertTrue(server.takeRequest().body.readUtf8().contains("tools/call"))
            assertEquals("DELETE", server.takeRequest().method)
        }
    }

    @Test fun checkoutConflictsAndFastForwardPush() = runBlocking {
        MockWebServer().use { server ->
            fun fetch(text: String, includeBlob: Boolean) {
                val hash = blobHash(text.toByteArray())
                server.enqueue(json("""{"object":{"sha":"head"}}"""))
                server.enqueue(json("""{"tree":{"sha":"tree"}}"""))
                server.enqueue(json("""{"truncated":false,"tree":[{"path":"test.txt","type":"blob","mode":"100644","size":3,"sha":"$hash"}]}"""))
                if (includeBlob) server.enqueue(json("""{"content":"${Base64.getEncoder().encodeToString(text.toByteArray())}"}"""))
            }
            val root = dir.newFolder()
            val git = Repository(root, GitHub("", base = server.url("/")))
            val args = buildJsonObject { put("repo", "org/project"); put("branch", "main") }
            fetch("abc", true)
            git.run("git_clone", args)
            val file = root.resolve("test.txt")
            assertEquals("abc", file.readText())
            file.writeText("xyz")
            fetch("def", false)
            assertTrue(runCatching { git.run("git_pull", args) }.exceptionOrNull()?.message.orEmpty().contains("Conflicts"))
            assertEquals("xyz", file.readText())
            fetch("def", false)
            git.run("git_pull", buildJsonObject { args.forEach { (k, v) -> put(k, v) }; putJsonObject("resolutions") { put("test.txt", "ours") } })
            server.enqueue(json("""{"sha":"${blobHash(file.readBytes())}"}"""))
            server.enqueue(json("""{"sha":"tree2"}"""))
            server.enqueue(json("""{"sha":"commit2"}"""))
            server.enqueue(json("{}"))
            git.run("git_commit", buildJsonObject { args.forEach { (k, v) -> put(k, v) }; put("message", "change"); putJsonArray("paths") { add("test.txt") } })
            git.run("git_push", args)
            repeat(server.requestCount - 1) { server.takeRequest() }
            val push = server.takeRequest()
            assertEquals("PATCH", push.method)
            assertEquals(JsonPrimitive(false), parse(push.body.readUtf8()).jsonObject["force"])
        }
    }
}
