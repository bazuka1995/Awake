package dev.awake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings that cover or contradict each other: which one the screens switch off, and why. */
class SettingsClashTest {
    private fun schedule(c: Overrides, end: TriggerKind = TriggerKind.TIME, on: Boolean = true) =
        Schedule("1", "Test", enabled = on, end = Trigger(end), changes = c)

    @Test fun turningEverythingOffCanBeUndone() {
        val on = Settings(keepOn = true, timerEndsAt = 5, whileCharging = true, tiltMode = true, heldMode = true, faceMode = true,
            asleepMode = true, rotation = RotationMode.FACE, unfoldedKeepOn = true, unfoldedRotation = RotationMode.AUTO,
            appRulesOn = true, schedulesOn = true, schedules = listOf(schedule(Overrides())))
        assertFalse(on.allOff().copy(statusNotification = false).needsService)
        assertEquals(on, on.allOff().switchesFrom(on))
        // Something changed in between stays changed.
        assertEquals(40, on.allOff().copy(minBattery = 40).switchesFrom(on).minBattery)
    }

    @Test fun holdingItCoversTheAngle() {
        assertTrue(Settings(heldMode = true).angleCovered)
        assertFalse(Settings(heldMode = false).angleCovered)
        // On a stand the angle still adds something.
        assertFalse(Settings(heldMode = true, ignoreResting = false).angleCovered)
    }

    @Test fun theAngleCountsAgainWhenAScheduleSwitchesHoldingOff() {
        val off = schedule(Overrides(heldMode = false))
        assertFalse(Settings(heldMode = true, schedules = listOf(off)).angleCovered)
        assertFalse(Settings(heldMode = true, schedules = listOf(off)).darkHandCovered)
        assertTrue(Settings(heldMode = true, schedules = listOf(off.copy(enabled = false))).angleCovered)
        assertTrue(Settings(heldMode = true, schedules = listOf(off), schedulesOn = false).angleCovered)
    }

    @Test fun theAngleBlocksHoldingOnlyWhileItLimitsIt() {
        assertTrue(Settings(tiltMode = true).heldBlocked)
        assertFalse(Settings(tiltMode = true, ignoreResting = false).heldBlocked)
        // Both on already: either can be switched off.
        assertFalse(Settings(tiltMode = true, heldMode = true).heldBlocked)
    }

    /** Whatever is on, at least one of the two switches can be used. */
    @Test fun neverBothBlocked() {
        for (a in listOf(true, false)) for (h in listOf(true, false)) for (r in listOf(true, false)) {
            val s = Settings(tiltMode = a, heldMode = h, ignoreResting = r)
            assertFalse(s.angleBlocked && s.heldBlocked)
        }
    }

    @Test fun aSightingLastsToTheNextCheck() {
        assertEquals(15, Settings(faceGraceSec = 15, faceIntervalSec = 5).faceHoldSec())
        assertEquals(66, Settings(faceGraceSec = 15, faceIntervalSec = 60).faceHoldSec())
        assertEquals(126, Settings(faceGraceSec = 15, faceIntervalSec = 60).faceHoldSec(warm = true))
    }

    @Test fun fallingAsleepTakesTwoChecks() {
        assertEquals(60, Settings(asleepSec = 60, faceIntervalSec = 15).asleepAfterSec)
        assertEquals(120, Settings(asleepSec = 15, faceIntervalSec = 120).asleepAfterSec)
    }

    @Test fun schedulesCountAsUsingAFeature() {
        val s = Settings(schedules = listOf(schedule(Overrides(faceMode = true, asleepMode = true, tiltMode = true))))
        assertTrue(s.usesEyes && s.usesAsleep && s.usesAngle)
        assertFalse(s.copy(schedulesOn = false).let { it.usesEyes || it.usesAsleep || it.usesAngle })
    }

    @Test fun endingAtSleepNeedsFallingAsleep() {
        val s = schedule(Overrides(), TriggerKind.ASLEEP)
        assertTrue(s.cannotSeeSleep(Settings()))
        assertFalse(s.cannotSeeSleep(Settings(asleepMode = true)))
        assertTrue(s.copy(changes = Overrides(asleepMode = false)).cannotSeeSleep(Settings(asleepMode = true)))
        assertFalse(s.settled().cannotSeeSleep(Settings()))
        assertFalse(schedule(Overrides()).cannotSeeSleep(Settings()))
    }

    @Test fun theAlwaysPillKeepsAwakeRunning() {
        val s = Settings(statusNotification = false, islandEnabled = true, islandCaffeinate = IslandCaffeinate.ALWAYS)
        assertTrue(s.alwaysRunsForIsland && s.needsService)
        assertFalse(s.copy(islandEnabled = false).alwaysRunsForIsland)
    }
}
