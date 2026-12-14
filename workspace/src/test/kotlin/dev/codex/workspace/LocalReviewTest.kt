package dev.codex.workspace

import dev.codex.core.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalReviewTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun baselineSurvivesReopeningWithoutEnteringCheckout() {
        val root = temp.newFolder()
        root.resolve("existing").writeText("original")
        Workspace(root).apply {
            write("./existing", "change")
            write("existing", "change again")
            write("added", "new")
        }
        val reopened = Workspace(root)
        assertEquals(listOf("added", "existing"), reopened.changes())
        assertEquals(reopened.changes(), root.list()!!.sorted())
        assertEquals("original", reopened.original("existing"))
        assertNull(reopened.original("added"))
        reopened.restore("added")
        reopened.restore("./existing")
        assertEquals(listOf("existing"), reopened.files())
        assertEquals("original", reopened.read("existing"))
        assertTrue(reopened.changes().isEmpty())
    }

    @Test fun destructiveToolRequiresApprovalAndCanBeReverted() = runBlocking {
        val workspace = Workspace(temp.newFolder())
        workspace.write("src/test", "example")
        workspace.checkpoint()
        val call = CallSpec("a", "delete_file", buildJsonObject { put("path", "src/test") })
        val model = Model { messages, _, _ ->
            if (messages.last().role == "user") Reply(Message("assistant", "", listOf(call)))
            else Reply(Message("assistant", "done"))
        }
        AgentRuntime(model, workspace.tools()).run("delete")
        assertTrue(workspace.changes().isEmpty())
        val allow = AgentPolicy { spec, _ -> spec.risk == Risk.DESTRUCTIVE }
        AgentRuntime(model, workspace.tools(), allow).run("delete")
        assertTrue(workspace.files().isEmpty())
        assertEquals(listOf("src/test"), workspace.changes())
        workspace.restore("src/test")
        assertEquals("example", workspace.read("src/test"))
        assertTrue(runCatching { workspace.delete("src") }.isFailure)
    }

    @Test fun codexUpdateValidatesAllHunksBeforeWriting() = runBlocking {
        val project = Workspace(temp.newFolder())
        val initial = "one\r\ntwo\r\nthree"
        project.write("demo", initial)
        project.checkpoint()
        val tool = project.tools().single { it.spec.name == "apply_codex_patch" }
        val patch = "*** Begin Patch\n*** Update File: demo\n@@\n-one\n+first\n@@\n-three\n+last\n*** End Patch"
        suspend fun apply(update: String) = tool.run(buildJsonObject { put("patch", update) })
        assertTrue(runCatching { apply(patch.replace("three", "incorrect")) }.isFailure)
        assertTrue(runCatching { apply(patch.replace("Update", "Delete")) }.isFailure)
        assertEquals(initial, project.read("demo"))
        assertTrue(project.changes().isEmpty())
        apply(patch)
        assertEquals("first\r\ntwo\r\nlast", project.read("demo"))
        assertEquals(initial, project.original("demo"))
    }

    @Test fun terminalListingHonorsWorkspacePolicy() = runBlocking {
        val root = temp.newFolder()
        root.resolve(".env").writeText("hidden")
        root.resolve(".git").mkdir()
        val project = Workspace(root)
        project.write("public", "ok")
        assertEquals("public", project.command("ls", ".").second)
        assertTrue(runCatching { project.delete(".env") }.isFailure)
    }
}
