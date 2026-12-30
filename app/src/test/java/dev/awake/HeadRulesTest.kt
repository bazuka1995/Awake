package dev.awake

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The readings are from a real log (30 Dec 2026): YouTube in a dark room turned upside down after a single look. */
class HeadRulesTest {
    @Test fun oneMisreadLookDoesNotTurnTheScreen() {
        assertFalse("21:37:12, face 180, phone 0", HeadRules.oneLookIsEnough(180))
        assertFalse("13:50:09, face 270, phone 0", HeadRules.oneLookIsEnough(270))
        assertFalse(HeadRules.oneLookIsEnough(90))
    }

    @Test fun lyingDownStillHoldsPortraitAtOnce() {
        assertTrue("28 Dec 22:13:50, face 0, phone 90", HeadRules.oneLookIsEnough(0))
    }

    @Test fun upsideDownToAnUprightPhoneIsNeverBelieved() {
        assertTrue(HeadRules.isImpossible(180, 0))
        assertTrue(HeadRules.isImpossible(270, 90))
        assertTrue(HeadRules.isImpossible(90, 270))
    }

    @Test fun realDirectionsAreBelieved() {
        assertFalse("sitting up", HeadRules.isImpossible(0, 0))
        assertFalse("the phone itself is upside down", HeadRules.isImpossible(180, 180))
        assertFalse("lying on your side", HeadRules.isImpossible(0, 90))
        assertFalse("lying on your side, landscape", HeadRules.isImpossible(90, 0))
        assertFalse("on your back, the phone tipped past your head", HeadRules.isImpossible(0, 180))
        assertFalse("flat: gravity can't say", HeadRules.isImpossible(180, null))
    }
}
