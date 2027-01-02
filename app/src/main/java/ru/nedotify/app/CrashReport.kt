package ru.nedotify.app

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Process
import android.text.method.ScrollingMovementMethod
import android.util.Log
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File

/**
 * Temporary launch-crash reporter for debug builds only: the host's adb channel to the test
 * emulator drops bulk transfers, so the stack trace is shown on screen instead of pulled over
 * the wire. Remove once the launch regression is diagnosed.
 */
object CrashReport {
    private const val CRASH_FILE = "last-crash.txt"

    /** The trace of the most recent uncaught exception, handed to the report screen. */
    @Volatile
    var trace: String? = null

    fun readPersisted(context: Context): String? = runCatching {
        File(context.filesDir, CRASH_FILE).takeIf { it.isFile && it.length() > 0L }?.readText()
    }.getOrNull()

    fun clear(context: Context) {
        trace = null
        runCatching { File(context.filesDir, CRASH_FILE).delete() }
    }

    fun install(app: Application) {
        val debuggable = (app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!debuggable) return
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            val formatted = buildString {
                append("Thread: ").append(thread.name).append('\n')
                append(Log.getStackTraceString(error))
                error.cause?.let {
                    append("\n\nCaused by:\n")
                    append(Log.getStackTraceString(it))
                }
            }
            if (trace == null) {
                trace = formatted
            }
            runCatching { Log.e("NeDotifyCrash", formatted) }
            runCatching { File(app.filesDir, CRASH_FILE).writeText(trace ?: formatted) }
            try {
                app.startActivity(Intent(app, CrashReportActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            } catch (_: Exception) {}
            Process.killProcess(Process.myPid())
        }
    }
}

/** Plain-view error screen: renders even when the Compose tree is what crashed. */
class CrashReportActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try { setTheme(android.R.style.Theme_DeviceDefault_NoActionBar) } catch (_: Exception) {}
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
        }
        column.addView(TextView(this).apply {
            text = "NeDotify — сбой запуска.\nНажмите «Скопировать» и отправьте текст (или скриншот этого экрана)."
            textSize = 16f
            setPadding(0, 0, 0, 32)
        })
        val body = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            movementMethod = ScrollingMovementMethod()
            text = CrashReport.trace ?: CrashReport.readPersisted(this@CrashReportActivity)
                ?: "Стектрейс не перехвачен — запустите приложение ещё раз."
        }
        column.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        column.addView(Button(this).apply {
            text = "Скопировать текст"
            setOnClickListener {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("NeDotify crash", body.text))
            }
        })
        column.addView(Button(this).apply {
            text = "Открыть приложение"
            setOnClickListener {
                CrashReport.clear(this@CrashReportActivity)
                try { startActivity(Intent(this@CrashReportActivity, MainActivity::class.java)) } catch (_: Exception) {}
            }
        })
        column.addView(Button(this).apply {
            text = "Закрыть приложение"
            setOnClickListener {
                CrashReport.clear(this@CrashReportActivity)
                finish()
                Process.killProcess(Process.myPid())
            }
        })
        setContentView(ScrollView(this).apply { addView(column) })
    }
}
