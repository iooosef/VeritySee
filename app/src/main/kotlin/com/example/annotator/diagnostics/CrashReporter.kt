package com.example.annotator.diagnostics

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes a plain-text .log file under `filesDir/crash_logs/` for every uncaught exception, then
 * hands off to whatever handler was installed before this one (normally Android's own, which
 * shows the system crash dialog and kills the process) so crash behavior is unchanged -- this
 * only adds a file a user can pull off the device afterward.
 */
object CrashReporter {

    private const val LOG_DIR_NAME = "crash_logs"
    private val FILE_NAME_FORMAT = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US)

    /** Most recent crash log, if any -- there's no adb/file-manager access to `filesDir` on a
     *  non-debuggable release build, so the About screen offers this for the user to save
     *  somewhere reachable via the SAF document picker. */
    fun latestLogFile(context: Context): File? =
        File(context.filesDir, LOG_DIR_NAME).listFiles()?.maxByOrNull { it.lastModified() }

    fun install(context: Context) {
        val appContext = context.applicationContext
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { writeLog(appContext, thread, throwable) }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    private fun writeLog(context: Context, thread: Thread, throwable: Throwable) {
        val dir = File(context.filesDir, LOG_DIR_NAME).apply { mkdirs() }
        val fileName = "crash_${FILE_NAME_FORMAT.format(Date())}.log"
        File(dir, fileName).writeText(buildReport(context, thread, throwable))
    }

    private fun buildReport(context: Context, thread: Thread, throwable: Throwable): String {
        val packageInfo = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull()

        val stackTrace = StringWriter().also { throwable.printStackTrace(PrintWriter(it)) }.toString()

        return """
            Time: ${Date()}
            App version: ${packageInfo?.versionName ?: "unknown"} (${packageInfo?.longVersionCode ?: "unknown"})
            Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})
            Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})
            Thread: ${thread.name}

            $stackTrace
        """.trimIndent()
    }
}
