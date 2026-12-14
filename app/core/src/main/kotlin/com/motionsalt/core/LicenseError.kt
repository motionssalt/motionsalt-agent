package com.motionsalt.core

/** Antigravity answers "You do not have a valid license of this product ... (#3501)" when the saved login is unusable. */
object LicenseError {
    fun matches(text: String): Boolean =
        text.contains("valid license", ignoreCase = true) || text.contains("#3501")
}
