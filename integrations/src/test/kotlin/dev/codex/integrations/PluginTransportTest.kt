package dev.codex.integrations

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64

class PluginTransportTest {
    @get:Rule val directory = TemporaryFolder()

    private fun events(body: String) = MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body)

    @Test fun legacySessionPostsToSameOriginAndUsesConfiguredHeaders() = runBlocking {
        MockWebServer().use { web ->
            val init = """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2024-11-05","capabilities":{"tools":{}}}}"""
            val tools = """{"jsonrpc":"2.0","id":3,"result":{"tools":[{"name":"lookup","inputSchema":{"type":"object"}}]}}"""
            web.enqueue(events("event: endpoint\ndata: /messages?session=demo\n\ndata: $init\n\ndata: $tools\n\n"))
            repeat(3) { web.enqueue(MockResponse().setResponseCode(202)) }
            val server = McpServer("docs", web.url("/events").toString(), transportType = McpTransport.SSE)
            val plugins = PluginManager(directory.newFolder(), PluginConfig(servers = listOf(server)),
                mcpHeaders = mapOf("docs" to """{"X-Workspace":"sample"}"""))
            assertEquals(listOf("lookup"), plugins.discover("docs"))
            val initial = web.takeRequest()
            assertEquals("GET", initial.method)
            assertEquals("text/event-stream", initial.getHeader("Accept"))
            assertEquals("sample", initial.getHeader("X-Workspace"))
            for (method in listOf("initialize", "notifications/initialized", "tools/list")) {
                val req = web.takeRequest()
                assertEquals("POST", req.method)
                assertEquals("/messages?session=demo", req.path)
                assertEquals("sample", req.getHeader("X-Workspace"))
                val envelope = parse(req.body.readUtf8()).jsonObject
                assertEquals(method, envelope.str("method"))
                if (method == "initialize") assertEquals("2024-11-05", envelope.getValue("params").jsonObject.str("protocolVersion"))
            }
        }
    }

    @Test fun legacySessionRejectsDifferentMessageOrigin() {
        MockWebServer().use { web ->
            MockWebServer().use { other ->
                val destination = other.url("/messages")
                web.enqueue(events("event: endpoint\ndata: $destination\n\n"))
                val server = McpServer("docs", web.url("/events").toString(), transportType = McpTransport.SSE)
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { Mcp(server, "").connect { schemas() } }
                }
                assertEquals(1, web.requestCount)
                assertEquals(0, other.requestCount)
            }
        }
    }

    @Test fun headerValidationReservesTransportAndSessionFields() {
        assertTrue(parseMcpHeaders("").isEmpty())
        assertEquals(mapOf("x-api-key" to "example"), parseMcpHeaders("""{"x-api-key":"example"}"""))
        listOf("""{"x-test":42}""", """{"X-Key":"a","x-key":"b"}""", """{"Host":"localhost"}""",
            """{"mcp-Session-Id":"custom"}""", """{"Content-Length":"0"}""", """{"X-Test":"one\ntwo"}""").forEach {
            assertThrows(IllegalArgumentException::class.java) { parseMcpHeaders(it) }
        }
    }

    @Test fun stdioOnlyAllowsAvailableBundledExecutables() {
        val empty = directory.newFolder().absolutePath
        assertTrue(stdioServers(empty).isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            McpServer("docs", "../libmcp_test.so", transportType = McpTransport.STDIO)
        }
        val server = McpServer("docs", "libmcp_test.so", transportType = McpTransport.STDIO)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { Mcp(server, "", nativeDir = empty).connect { schemas() } }
        }
    }

    @Test fun gitStatusAndBranchSwitchRespectLocalEdits() = runBlocking {
        MockWebServer().use { web ->
            fun revision(head: String, content: String) {
                val bytes = content.toByteArray()
                val sha = blobHash(bytes)
                val encoded = Base64.getEncoder().encodeToString(bytes)
                web.enqueue(MockResponse().setBody("""{"object":{"sha":"$head"}}"""))
                web.enqueue(MockResponse().setBody("""{"tree":{"sha":"tree"}}"""))
                web.enqueue(MockResponse().setBody("""{"truncated":false,"tree":[{"path":"file.txt","type":"blob","mode":"100644","size":3,"sha":"$sha"}]}"""))
                web.enqueue(MockResponse().setBody("""{"content":"$encoded"}"""))
            }
            val root = directory.newFolder()
            val git = Repository(root, GitHub("", base = web.url("/")))
            fun args(branch: String) = buildJsonObject { put("repo", "org/repo"); put("branch", branch) }
            assertNull(git.status())
            revision("first", "abc")
            git.run("git_clone", args("main"))
            assertTrue(checkNotNull(git.status()).changed.isEmpty())
            val tracked = root.resolve("file.txt")
            tracked.writeText("edited")
            root.resolve("extra").writeText("other")
            assertEquals(mapOf("file.txt" to "M", "extra" to "?"), checkNotNull(git.status()).changed)
            val blocked = runCatching { git.run("git_switch", args("next")) }.exceptionOrNull()
            assertTrue(blocked is IllegalArgumentException)
            assertEquals(4, web.requestCount)
            assertEquals("edited", tracked.readText())
            tracked.delete()
            assertEquals("D", checkNotNull(git.status()).changed["file.txt"])
            tracked.writeText("abc")
            revision("second", "def")
            git.run("git_switch", args("next"))
            val updated = checkNotNull(git.status())
            assertEquals("next", updated.branch)
            assertEquals("second", updated.head)
            assertEquals("def", tracked.readText())
            assertEquals(mapOf("extra" to "?"), updated.changed)
        }
    }

    @Test fun githubReadAccountAndBranchHistory() = runBlocking {
        MockWebServer().use { web ->
            val github = GitHub("", base = web.url("/"))
            web.enqueue(MockResponse().setBody("""{"login":"octo","email":"not-in-result"}"""))
            val account = parse(github.read(buildJsonObject { put("action", "account") })).jsonObject
            assertEquals("octo", account.str("login"))
            assertFalse("email" in account)
            assertEquals("/user", web.takeRequest().path)
            web.enqueue(MockResponse().setBody("""[{"sha":"abc","commit":{"message":"Update docs"}}]"""))
            fun history(branch: String) = buildJsonObject {
                put("action", "commits"); put("repo", "org/repo"); put("branch", branch)
            }
            val commit = parse(github.read(history("feature/docs"))).jsonArray.single().jsonObject
            assertEquals("abc", commit.str("sha"))
            assertEquals("Update docs", commit.str("message"))
            val request = checkNotNull(web.takeRequest().requestUrl)
            assertEquals("/repos/org/repo/commits", request.encodedPath)
            assertEquals("feature/docs", request.queryParameter("sha"))
            assertTrue(runCatching { github.read(history("../invalid")) }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(2, web.requestCount)
        }
    }
}
