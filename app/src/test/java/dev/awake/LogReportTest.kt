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

    /** A full log is too large for Android to copy: the newest whole lines of both parts are kept, and the settings. */
    @Test fun copiesOnlyTheLatestPart() {
        val file = folder.newFile("big").apply { writeText((1..50_000).joinToString("") { "line $it of the log\n" }) }
        val history = (1_000 downTo 1).map { LogEntry(it * 1_000L, LogKind.INFO, "entry $it by some.one@example.com " + "x".repeat(60)) }
        val text = Diag.recentReport("Awake 1.0", history, listOf(file))
        assertTrue("${text.length}", text.length in 95_000..101_000)
        assertTrue(text.startsWith("Awake 1.0\n\n=== History\n(older lines left out)\n01-01 "))
        assertTrue("entry 1000 by (email)" in text && "entry 1 by" !in text && "example" !in text)
        assertTrue(Regex("=== Diagnostics\n\\(older lines left out\\)\nline \\d+ of the log\n").containsMatchIn(text))
        assertTrue(text.endsWith("line 50000 of the log\n"))
    }

    @Test fun copiesAllOfASmallLog() {
        val file = folder.newFile("small").apply { writeText("one\n") }
        val history = listOf(LogEntry(1_000, LogKind.APP, "opened"))
        assertEquals(report(history, listOf(file)), Diag.recentReport("Awake 1.0", history, listOf(file)))
    }

    @Test fun saysSoWithoutDiagnostics() =
        assertTrue(report(emptyList(), listOf(java.io.File(folder.root, "missing"))).endsWith("(nothing recorded)\n"))
}
