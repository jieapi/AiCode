package com.aicode.feature.editor.domain.lsp

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LspWorkspaceUrisTest {

    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun roundTripsSpacesUnicodePercentHashQuestionAndAmpersand() {
        val root = temporary.newFolder("workspace")
        val relative = "目录 with space/a b%#?中文&x.kt"
        val file = File(root, relative).apply {
            parentFile.mkdirs()
            writeText("print('x')")
        }

        val document = requireNotNull(LspWorkspaceUris.resolveLocalDocument(root.absolutePath, "~/workspace/$relative"))
        assertEquals(relative, document.relativePath)
        assertEquals(file.absolutePath, document.absolutePath)
        assertEquals("~/workspace/$relative", document.editorPath)
        assertTrue(document.serverUri, document.serverUri.startsWith("file:///root/workspace/"))
        assertTrue(document.serverUri, document.serverUri.all { it.code < 0x80 })
        assertTrue(document.serverUri.contains("a%20b%25%23%3F"))
        assertTrue(document.serverUri.contains("%E4%B8%AD%E6%96%87"))
        assertTrue(document.serverUri.contains("&x.kt"))

        assertEquals(relative, LspWorkspaceUris.relativePathForServerUri(root.absolutePath, document.serverUri))
        assertEquals("~/workspace/$relative", LspWorkspaceUris.editorPathForServerUri(root.absolutePath, document.serverUri))
        assertEquals(document.serverUri, LspWorkspaceUris.serverUriForRelative(relative))
    }

    @Test
    fun acceptsAbsoluteAndRelativeEditorPathsWithoutChangingTheUri() {
        val root = temporary.newFolder("workspace")
        val file = File(root, "src/Main.kt").apply {
            parentFile.mkdirs()
            writeText("fun main() = Unit")
        }

        val relative = requireNotNull(LspWorkspaceUris.resolveLocalDocument(root.absolutePath, "src/Main.kt"))
        val absolute = requireNotNull(LspWorkspaceUris.resolveLocalDocument(root.absolutePath, file.absolutePath))
        assertEquals(relative, absolute)
        assertEquals(relative, LspWorkspaceUris.resolveLocalDocument(root.absolutePath, "~/workspace/src/Main.kt"))
        // 同一文件重复打开必须得到完全相同的 URI。
        assertEquals(relative.serverUri, LspWorkspaceUris.resolveLocalDocument(root.absolutePath, "~/workspace/src/Main.kt")?.serverUri)
    }

    @Test
    fun decodesPercentExactlyOnce() {
        val root = temporary.newFolder("workspace")
        val literalPercentName = "a%20b.kt"
        File(root, literalPercentName).writeText("x")

        val encoded = requireNotNull(LspWorkspaceUris.serverUriForRelative(literalPercentName))
        assertTrue(encoded, encoded.contains("a%2520b.kt"))
        assertEquals(literalPercentName, LspWorkspaceUris.relativePathForServerUri(root.absolutePath, encoded))
    }

    @Test
    fun rejectsAuthoritiesNonFileSchemesQueriesFragmentsAndSingleSlash() {
        val root = temporary.newFolder("workspace")
        File(root, "a.kt").writeText("x")
        val rejected = listOf(
            "file://host/root/workspace/a.kt",
            "file://localhost/root/workspace/a.kt",
            "https://example.com/root/workspace/a.kt",
            "file:/root/workspace/a.kt",
            "file:///root/workspace/a.kt?x=1",
            "file:///root/workspace/a.kt#frag",
            "file:///root/workspace/%2Fetc/passwd",
            "file:///root/workspace/a%5Cb.kt",
            "file:///root/workspace/a%00b.kt",
            "file:///root/workspace/../etc/passwd",
            "file:///root/workspace//etc/passwd",
            "file:///etc/passwd"
        )
        rejected.forEach { uri ->
            assertNull(uri, LspWorkspaceUris.relativePathForServerUri(root.absolutePath, uri))
            assertNull(uri, LspWorkspaceUris.editorPathForServerUri(root.absolutePath, uri))
        }
    }

    @Test
    fun rejectsLexicalTraversalWhitespaceControlsAndRoot() {
        val root = temporary.newFolder("workspace")
        assertNull(LspWorkspaceUris.resolveLocalDocumentLexical(root.absolutePath, "../outside.kt"))
        assertNull(LspWorkspaceUris.resolveLocalDocumentLexical(root.absolutePath, "a/../b.kt"))
        assertNull(LspWorkspaceUris.resolveLocalDocumentLexical(root.absolutePath, "a/./b.kt"))
        assertNull(LspWorkspaceUris.resolveLocalDocumentLexical(root.absolutePath, " a.kt"))
        assertNull(LspWorkspaceUris.resolveLocalDocumentLexical(root.absolutePath, "dir /a.kt"))
        assertNull(LspWorkspaceUris.resolveLocalDocumentLexical(root.absolutePath, "a\tb.kt"))
        assertNull(LspWorkspaceUris.resolveLocalDocumentLexical(root.absolutePath, "~/workspace"))
        assertNull(LspWorkspaceUris.resolveLocalDocumentLexical(root.absolutePath, "/etc/passwd"))
        assertNull(LspWorkspaceUris.resolveLocalDocumentLexical(root.absolutePath, "file:///root/workspace/a.kt"))
    }

    @Test
    fun lexicalResolveIsCheapButValidationRequiresARealRegularFileInsideWorkspace() {
        val root = temporary.newFolder("workspace")
        val lexical = requireNotNull(LspWorkspaceUris.resolveLocalDocumentLexical(root.absolutePath, "not-created.kt"))
        assertFalse(LspWorkspaceUris.validateLocalDocument(lexical))

        File(root, "not-created.kt").writeText("x")
        assertTrue(LspWorkspaceUris.validateLocalDocument(lexical))
        assertEquals(lexical, LspWorkspaceUris.resolveLocalDocument(root.absolutePath, "not-created.kt"))

        val directory = File(root, "dir").apply { mkdirs() }
        assertNull(LspWorkspaceUris.resolveLocalDocument(root.absolutePath, directory.absolutePath))
        assertNull(LspWorkspaceUris.relativePathForServerUri(root.absolutePath, "file:///root/workspace/dir"))
    }

    @Test
    fun rejectsSymlinkEscapesButAllowsInternalLinks() {
        val root = temporary.newFolder("workspace")
        val outside = temporary.newFolder("outside")
        val outsideFile = File(outside, "secret.kt").apply { writeText("secret") }
        val link = File(root, "link.kt")
        Files.createSymbolicLink(link.toPath(), outsideFile.toPath())

        assertNull(LspWorkspaceUris.resolveLocalDocument(root.absolutePath, "link.kt"))
        val lexicalLink = LspWorkspaceUris.resolveLocalDocumentLexical(root.absolutePath, "link.kt")
        assertNotNull(lexicalLink)
        assertFalse(LspWorkspaceUris.validateLocalDocument(requireNotNull(lexicalLink)))
        assertNull(LspWorkspaceUris.relativePathForServerUri(root.absolutePath, "file:///root/workspace/link.kt"))

        val insideFile = File(root, "inside.kt").apply { writeText("x") }
        val insideLink = File(root, "inside-link.kt")
        Files.createSymbolicLink(insideLink.toPath(), insideFile.toPath())
        assertNotNull(LspWorkspaceUris.resolveLocalDocument(root.absolutePath, "inside-link.kt"))
        assertNotNull(LspWorkspaceUris.relativePathForServerUri(root.absolutePath, "file:///root/workspace/inside-link.kt"))
    }

    @Test
    fun rejectsEscapingAbsoluteEditorPathAndOtherWorkspaceRoots() {
        val root = temporary.newFolder("workspace")
        val other = temporary.newFolder("other")
        File(other, "a.kt").writeText("x")
        assertNull(LspWorkspaceUris.resolveLocalDocument(root.absolutePath, File(other, "a.kt").absolutePath))
        assertNull(LspWorkspaceUris.resolveLocalDocument(root.absolutePath, "/root/workspace-outside/a.kt"))
        assertNull(LspWorkspaceUris.resolveLocalDocument(root.absolutePath, "~/workspacex/a.kt"))
    }

    @Test
    fun countsUtf8BytesWithoutCopyingAndHonours512KiBLimit() {
        val limit = LspWorkspaceUris.MAX_FILE_BYTES
        assertFalse(LspWorkspaceUris.isTooLarge("a".repeat(limit.toInt())))
        assertTrue(LspWorkspaceUris.isTooLarge("a".repeat(limit.toInt() + 1)))

        val cjkAtLimit = "中".repeat((limit / 3).toInt())
        assertFalse(LspWorkspaceUris.isTooLarge(cjkAtLimit))
        assertTrue(LspWorkspaceUris.isTooLarge(cjkAtLimit + "中"))

        val emojiAtLimit = "😀".repeat((limit / 4).toInt())
        assertFalse(LspWorkspaceUris.isTooLarge(emojiAtLimit))
        assertTrue(LspWorkspaceUris.isTooLarge(emojiAtLimit + "😀"))
    }

    @Test
    fun serverWorkspaceUriMustBeUnderTheFixedAlias() {
        assertTrue(LspWorkspaceUris.isServerWorkspaceUri("file:///root/workspace/a.kt"))
        assertFalse(LspWorkspaceUris.isServerWorkspaceUri("file:///root/workspace"))
        assertFalse(LspWorkspaceUris.isServerWorkspaceUri("file:///root/workspace-outside/a.kt"))
        assertFalse(LspWorkspaceUris.isServerWorkspaceUri("file:///root/workspace/%2e%2e/a.kt"))
    }
}