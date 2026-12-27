package dev.awake

import dev.awake.ui.Tab
import dev.awake.ui.iconsThatFit
import dev.awake.ui.liveLinesFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the "Right now" cards say. */
class RightNowTest {
    /** As the service has it while Follow face isn't holding the screen: plain auto-rotate, so that's its label. */
    private val face = Status(running = true, rotationMode = RotationMode.FACE, orientationLabel = "Auto-rotate", phoneUpAngle = 0)
    private fun rotate(st: Status) = liveLinesFor(Tab.Rotate, Settings(rotation = RotationMode.FACE), st).map { it.text }
    private fun eyes(st: Status, s: Settings = Settings(faceMode = true)) = liveLinesFor(Tab.Eyes, s, st)

    @Test fun followFaceNeverSaysItTurnedToAutoRotate() {
        for (head in listOf(null, 0, 90, 180, 270)) for (up in listOf(null, 0, 90, 180, 270)) for (flat in listOf(true, false)) {
            val lines = rotate(face.copy(headAngle = head, phoneUpAngle = up, phoneFlat = flat))
            assertFalse("eyes $head, phone $up, flat $flat: $lines", lines.any { Regex("(to|Showing|count:|eyes:) auto-rotate").containsMatchIn(it) })
            // Nothing is held, so nothing may say it's held the way your eyes are.
            assertFalse("eyes $head, phone $up, flat $flat: $lines", lines.any { "match your eyes" in it })
        }
    }

    @Test fun followFaceSaysWhatItHolds() {
        val lying = face.copy(eyesHold = true, headAngle = 0, phoneUpAngle = 90, orientationLabel = "Portrait")
        assertTrue(rotate(lying).any { "stays portrait to your eyes" in it })
        assertTrue(rotate(lying.copy(headAngle = 270, phoneUpAngle = 0, orientationLabel = "Landscape")).any { "shows landscape to match your eyes" in it })
        assertTrue(rotate(lying.copy(phoneUpAngle = null, phoneFlat = true)).any { "only your eyes count: portrait" in it })
    }

    @Test fun aPausedCameraIsSaid() {
        val low = Status(running = true, batteryGuardReason = "Battery at 12%", faceSecondsAgo = 4000)
        val hot = Status(running = true, heat = "Phone is hot: camera paused")
        for (st in listOf(low, hot)) {
            assertTrue(eyes(st).any { !it.detail && "Camera paused" in it.text || "camera paused" in it.text })
            assertFalse(eyes(st).any { "no camera access" in it.text })
            assertTrue(rotate(face.copy(batteryGuardReason = st.batteryGuardReason, heat = st.heat)).any { "auto-rotate follows it" in it })
        }
        // Only warm: fewer checks, not none.
        assertFalse(eyes(Status(running = true, heat = "Phone is warm: camera checks half as often")).any { "paused" in it.text })
        // By its tilt, Follow face doesn't need the camera.
        assertFalse(rotate(face.copy(heat = hot.heat, followsTilt = true, headAngle = 0)).any { "paused" in it })
    }

    @Test fun longAgoIsInMinutesOrHours() {
        fun seen(sec: Int) = eyes(Status(running = true, faceSecondsAgo = sec)).first().text
        assertEquals("Last saw you 40 s ago · no longer keeping on", seen(40))
        assertEquals("Last saw you 66 min ago · no longer keeping on", seen(4000))
        assertEquals("Last saw you 3 h ago · no longer keeping on", seen(3 * 3600 + 5))
    }

    @Test fun presetIconsLeaveRoomForHowManyMore() {
        assertEquals(3, iconsThatFit(250f, 3))
        assertEquals(7, iconsThatFit(300f, 14))
        for (width in 60..400) for (count in 1..20) {
            val n = iconsThatFit(width.toFloat(), count)
            assertTrue("$n of $count in $width", n in 1..minOf(count, 7) && n * 34 - 6 + (if (count > n) 6 + 32 else 0) <= width || n == 1)
        }
    }

    @Test fun aBackupFromBeforeSigningInWaits() {
        assertTrue(isOlder(lastBackup = 0, found = true))
        // The first backup ever, or signing in again on a phone that backs up already.
        assertFalse(isOlder(lastBackup = 0, found = false))
        assertFalse(isOlder(lastBackup = 1, found = true))
    }
}
