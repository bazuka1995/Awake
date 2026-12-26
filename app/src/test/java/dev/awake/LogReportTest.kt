package dev.awake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LogReportTest {
    @get:Rule val folder = TemporaryFolder()

    private fun report(history: List<LogEntry>, files: List<java.io.File>) =
        java.io.StringWriter().also { Diag.writeReport(it, "Awake 1.0", history, files) }.toString()

    /** The history is kept newest first and the diagnostics in two files: the shared file runs oldest to newest. */
    @Test fun oldestFirst() {
        val old = folder.newFile("old").apply { writeText("first\n") }
        val new = folder.newFile("new").apply { writeText("second\n") }
        val text = report(listOf(LogEntry(2_000, LogKind.ROTATE, "later"), LogEntry(1_000, LogKind.APP, "earlier")), listOf(old, new))
        val at = listOf("Awake 1.0", "APP: earlier", "ROTATE: later", "=== Diagnostics", "first", "second").map { text.indexOf(it) }
        assertTrue("$at", at.none { it < 0 })
        assertEquals(at.sorted(), at)
    }

    /** Signing in to Drive writes the account in the history, which is copied into the diagnostics too. */
    @Test fun leavesOutEmailAddresses() {
        val signedIn = "signed in as some.one@example.com"
        val file = folder.newFile("log").apply { writeText("$signedIn\n") }
        val text = report(listOf(LogEntry(1_000, LogKind.INFO, signedIn)), listOf(file))
        assertTrue(text, "example" !in text && "some.one" !in text)
        assertEquals(2, text.split("signed in as (email)").size - 1)
    }

    @Test fun saysSoWithoutDiagnostics() =
        assertTrue(report(emptyList(), listOf(java.io.File(folder.root, "missing"))).endsWith("(nothing recorded)\n"))
}
