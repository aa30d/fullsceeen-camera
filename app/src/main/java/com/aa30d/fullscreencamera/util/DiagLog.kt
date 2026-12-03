package com.aa30d.fullscreencamera.util

import android.content.ContentValues
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import com.aa30d.fullscreencamera.R
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Reads the log of this app from logcat and stores it as a text file. Why a library failed
 * is only visible in the log, and this makes it possible to read the log without a
 * computer: an app may read its own log entries, and nothing else.
 */
object DiagLog {
    private const val MAX_LINES = 6000
    private const val MAX_CHARS = 400_000
    private const val SHARE_CHARS = 200_000
    private const val FLOGGER = "com.google.common.flogger.FluentLogger"

    /** The log of this process, newest entries last, behind a few lines about the device. */
    fun read(context: Context): String {
        val header = StringBuilder()
        header.appendLine("Fullscreen Camera log")
        header.appendLine("Time: ${stamp("yyyy-MM-dd HH:mm:ss")}")
        header.appendLine("App: ${version(context)}, debuggable: ${isDebuggable(context)}")
        header.appendLine("Build: ${context.getString(R.string.build_id)}")
        header.appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        header.appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
        header.appendLine("ABI: ${Build.SUPPORTED_ABIS.joinToString(", ")}")
        header.appendLine("Flogger kept: ${hasClass(FLOGGER)}")
        header.appendLine("---- logcat ----")
        return header.toString() + logcat()
    }

    /**
     * Writes [text] to the Downloads folder and returns where it was stored, or null when
     * that did not work. Android 9 and older do not let an app write to Downloads without
     * a permission, so the file goes to the documents folder of the app instead.
     */
    fun save(context: Context, text: String): String? {
        val name = "fullscreen-camera-log-${stamp("yyyyMMdd-HHmmss")}.txt"
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveToDownloads(context, name, text)
        } else {
            saveToAppFolder(context, name, text)
        }
    }

    /** [text] cut to a size that a share intent can carry. */
    fun shareText(text: String): String {
        if (text.length <= SHARE_CHARS) return text
        return "(…)\n" + text.takeLast(SHARE_CHARS)
    }

    private fun logcat(): String {
        // The first form only looks at this process; the second is there for devices whose
        // logcat does not know the option. Either way only the entries of this app are read.
        val commands = listOf(
            listOf("logcat", "-d", "-v", "threadtime", "--pid=${Process.myPid()}"),
            listOf("logcat", "-d", "-v", "threadtime"),
        )
        for (command in commands) {
            val output = try {
                val process = ProcessBuilder(command).redirectErrorStream(true).start()
                val text = process.inputStream.bufferedReader().use { it.readText() }
                if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroy()
                text
            } catch (e: Exception) {
                ""
            }
            if (output.isNotBlank()) return tail(output)
        }
        return "(logcat could not be read on this device)\n"
    }

    /** Keeps the end of [text], where the most recent entries are. */
    private fun tail(text: String): String {
        val lines = text.lines()
        val kept = if (lines.size > MAX_LINES) lines.takeLast(MAX_LINES) else lines
        val joined = kept.joinToString("\n")
        return if (joined.length > MAX_CHARS) joined.takeLast(MAX_CHARS) else joined
    }

    private fun saveToDownloads(context: Context, name: String, text: String): String? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        } catch (e: Exception) {
            null
        } ?: return null
        return try {
            val stream = resolver.openOutputStream(uri)
                ?: throw IllegalStateException("no stream for $uri")
            stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            "${Environment.DIRECTORY_DOWNLOADS}/$name"
        } catch (e: Exception) {
            try {
                resolver.delete(uri, null, null)
            } catch (ignored: Exception) {
                // Nothing left to clean up.
            }
            null
        }
    }

    private fun saveToAppFolder(context: Context, name: String, text: String): String? = try {
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
        if (dir == null) {
            null
        } else {
            val file = File(dir, name)
            file.writeText(text)
            file.absolutePath
        }
    } catch (e: Exception) {
        null
    }

    private fun version(context: Context): String = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode
        }
        "${info.versionName} ($code)"
    } catch (e: Exception) {
        "?"
    }

    private fun isDebuggable(context: Context): Boolean =
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    /** Whether [name] can be loaded; false in a release build that renamed or dropped it. */
    private fun hasClass(name: String): Boolean = try {
        Class.forName(name)
        true
    } catch (t: Throwable) {
        false
    }

    private fun stamp(pattern: String): String = SimpleDateFormat(pattern, Locale.US).format(Date())
}
