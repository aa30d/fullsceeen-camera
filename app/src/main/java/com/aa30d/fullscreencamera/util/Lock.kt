package com.aa30d.fullscreencamera.util

import android.content.Context
import java.security.MessageDigest

/**
 * Password and state of the lock mode. The state is kept on disk so that the screen and the
 * camera service agree on it, even when one of them has been destroyed in the meantime.
 */
object Lock {
    /** Name of the preferences file shared by the whole app. */
    const val PREFS = "settings"

    private const val KEY_ON = "lock_on"
    private const val KEY_HASH = "lock_password_hash"
    private const val SALT = "fullscreen-camera:"

    fun isOn(context: Context): Boolean = prefs(context).getBoolean(KEY_ON, false)

    fun setOn(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_ON, on).apply()
    }

    fun hasPassword(context: Context): Boolean = hash(context) != null

    fun setPassword(context: Context, password: String) {
        prefs(context).edit().putString(KEY_HASH, digest(password)).apply()
    }

    fun check(context: Context, password: String): Boolean {
        val stored = hash(context) ?: return false
        return MessageDigest.isEqual(
            stored.toByteArray(Charsets.UTF_8),
            digest(password).toByteArray(Charsets.UTF_8),
        )
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun hash(context: Context): String? = prefs(context).getString(KEY_HASH, null)

    private fun digest(password: String): String {
        val bytes = MessageDigest.getInstance("SHA-256")
            .digest((SALT + password).toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            hex.append(Character.forDigit(value shr 4, 16))
            hex.append(Character.forDigit(value and 0x0F, 16))
        }
        return hex.toString()
    }
}
