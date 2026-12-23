package dev.awake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the Island says an app rule is doing. */
class RuleDoingTest {
    private val face = Status(ruleRotation = true, rotationMode = RotationMode.FACE, phoneUpAngle = 0)
    private fun text(s: Status) = ruleDoing(s)?.text

    @Test fun followFace() {
        assertEquals("Searching", text(face))
        assertEquals("Following face", text(face.copy(faceFollowed = true)))
        // Lying on your side: the phone is sideways and the screen stays the way your eyes are.
        val lying = face.copy(faceFollowed = true, eyesHold = true, phoneUpAngle = 90)
        assertEquals("Keeping portrait", text(lying.copy(orientationLabel = "Portrait")))
        assertEquals("Keeping landscape", text(lying.copy(orientationLabel = "Landscape (flipped)")))
        assertEquals(R.drawable.ic_landscape, ruleDoing(lying.copy(orientationLabel = "Landscape"))!!.icon)
    }

    @Test fun followFaceWithoutTheCamera() {
        assertEquals("Dark", text(face.copy(dark = true)))
        assertEquals("Camera paused", text(face.copy(batteryGuardReason = "Battery at 10%")))
        assertEquals("Following tilt", text(face.copy(followsTilt = true)))
        // Seen a moment ago counts for more than the light.
        assertEquals("Following face", text(face.copy(dark = true, faceFollowed = true)))
    }

    @Test fun portraitAndAuto() {
        val portrait = face.copy(rotationMode = RotationMode.PORTRAIT)
        assertEquals("Portrait", text(portrait))
        assertEquals("Keeping portrait", text(portrait.copy(phoneUpAngle = 270)))
        assertEquals("Auto-rotate", text(face.copy(rotationMode = RotationMode.AUTO)))
    }

    @Test fun twoWordsAtMost() {
        for (way in listOf("Portrait", "Landscape", "Landscape (flipped)", "Upside down"))
            assert(text(face.copy(eyesHold = true, orientationLabel = way))!!.split(" ").size <= 2)
    }

    @Test fun leftToYouOrNoRotationInTheRule() {
        assertEquals("Overridden", text(face.copy(rotationHandsOffSec = 60, eyesHold = true)))
        assertNull(ruleDoing(face.copy(ruleRotation = false)))
        assertNull(ruleDoing(face.copy(rotationMode = RotationMode.SYSTEM)))
    }
}
