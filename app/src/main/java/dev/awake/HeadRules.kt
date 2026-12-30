package dev.awake

/**
 * Which camera readings Follow face may believe. Directions are in degrees: 0 is your face upright to the phone.
 * In a dark room the detector now and then finds a face that isn't there, or finds yours turned the wrong way.
 */
object HeadRules {
    /**
     * With no direction known yet (an app just opened), may one look hold the screen at [seen]? Only upright to the
     * phone: that's lying down with it, and has to be quick. In a log of 30 Dec 2026 every such reading was right, and
     * every other first look that turned the screen was wrong. Those wait for the usual confirming looks.
     */
    fun oneLookIsEnough(seen: Int): Boolean = seen == 0

    /**
     * Your face can't be upside down while the phone is held upright: [seen] is a misreading.
     * [gravity] is the phone's own direction, null when it lies too flat to say. Upright to the phone is always
     * believed: on your back, the phone can tip past your head.
     */
    fun isImpossible(seen: Int, gravity: Int?): Boolean = seen != 0 && gravity != null && (seen - gravity + 360) % 360 == 180
}
