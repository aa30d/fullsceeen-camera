package com.aa30d.fullscreencamera.util

import android.content.Context

/**
 * State of the lock mode. It is kept on disk so that the screen and the camera service
 * agree on it, even when one of them has been destroyed in the meantime. Leaving the mode
 * is confirmed by the lock of the device (fingerprint, PIN, pattern or password), so the
 * app itself keeps no secret.
 */
object Lock {
    /** Name of the preferences file shared by the whole app. */
    const val PREFS = "settings"

    private const val KEY_ON = "lock_on"
    private const val KEY_OLD_HASH = "lock_password_hash"

    fun isOn(context: Context): Boolean = prefs(context).getBoolean(KEY_ON, false)

    fun setOn(context: Context, on: Boolean) {
        // Earlier versions kept a password of the app here; it is not used any more.
        prefs(context).edit().putBoolean(KEY_ON, on).remove(KEY_OLD_HASH).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
