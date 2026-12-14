package dev.codex.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProjectWorkspacePathsTest {
    @Test fun mapsUnsafeNamesToStablePrivateChildren() {
        val filesDir = File("/tmp/codex-test")
        val first = ProjectWorkspacePaths.root(filesDir, "../../repo name")
        val second = ProjectWorkspacePaths.root(filesDir, "../../repo name")

        assertEquals(first, second)
        assertEquals(File(filesDir, "projects").canonicalFile, first.parentFile)
        assertTrue(first.name.startsWith("repo-name-"))
    }

    @Test fun distinguishesNamesThatSanitizeToSameSlug() {
        val filesDir = File("/tmp/codex-test")
        assertTrue(ProjectWorkspacePaths.root(filesDir, "my repo") != ProjectWorkspacePaths.root(filesDir, "my/repo"))
    }
}
