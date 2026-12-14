package dev.codex.workspace

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class WorkspaceTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun pathsAndSymlinks() {
        val root = temp.newFolder()
        val other = temp.newFolder()
        val workspace = Workspace(root)
        Files.createSymbolicLink(root.resolve("link").toPath(), other.toPath())
        listOf("../escape", "link/nested", "/absolute", "secrets/.env", "key.jks", ".git/config").forEach { path ->
            assertThrows(IllegalArgumentException::class.java) { workspace.write(path, "no") }
        }
        assertTrue(workspace.files().isEmpty())
        assertFalse(other.resolve("nested").exists())
    }

    @Test fun patchAndSearch() = runBlocking {
        val workspace = Workspace(temp.newFolder())
        val tools = workspace.tools().associateBy { it.spec.name }
        val path = "src/main.kt"
        workspace.write(path, "fun main() = 111")
        assertEquals(listOf(path), workspace.files())
        suspend fun replace(before: String) = tools.getValue("apply_patch").run(buildJsonObject {
            put("path", path); put("oldText", before); put("newText", "42")
        })
        assertTrue(runCatching { replace("11") }.isFailure)
        assertTrue(runCatching { replace("123") }.isFailure)
        replace("111")
        assertEquals("fun main() = 42", workspace.read(path))
        val result = tools.getValue("search_files").run(buildJsonObject { put("query", "MAIN") })
        assertTrue(result.contains("src/main.kt:1:"))
    }

    @Test fun realCommandWithBoundedCwdAndArguments() = runBlocking {
        val workspace = Workspace(temp.newFolder())
        workspace.write("source/test input", "one\ntwo")
        val cwd = workspace.command("cd source", ".").first
        assertEquals("source", cwd)
        assertEquals("one\ntwo\n[exit 0]", workspace.command("cat 'test input'", cwd).second)
        assertEquals(".", workspace.command("cd ..", cwd).first)
        for (line in listOf("cd ../..", "cat /etc/passwd", "cat ../../file", "sh -c echo", "echo hello | wc", "ls -R", "cat .env")) {
            assertTrue(line, runCatching { workspace.command(line, cwd) }.isFailure)
        }
    }
}
