package app.nagisumi.kakehashi.tools

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bridge to Termux via its `com.termux.RUN_COMMAND` intent.
 *
 * This is the command route that needs no new runtime dependency: the
 * command runs in Termux's own app context, never in Kakehashi's
 * process, starting in a staging copy of the SAF workspace (see
 * [WorkspaceTools] and [StagingRules]). The staging folder only sets
 * the working directory; it does not confine the command, which can do
 * anything Termux can: read and write whatever Termux's storage access
 * reaches, use the network, and change Termux's own files. It only
 * works when the user has set Termux up for it:
 *
 * 1. Termux >= 0.109 installed (result extras need that version).
 * 2. `allow-external-apps = true` in `~/.termux/termux.properties`.
 * 3. The `com.termux.permission.RUN_COMMAND` permission granted to
 *    Kakehashi in Android Settings (declared in the manifest).
 * 4. Termux storage access (`termux-setup-storage`), and a shared
 *    staging folder picked in Settings that Termux can read and write.
 *    App-specific external storage (`Android/data/<app>/...`) does not
 *    work: since Android 11 other apps cannot read it.
 *
 * Every run still needs the user's per-call approval in the chat; this
 * class only dispatches a command the user already approved. A `timeout`
 * wrapper inside Termux enforces the time limit even if this process
 * stops waiting, and captured output is capped by [CommandRules].
 */
class TermuxBridge(private val context: Context) {
    data class Result(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
        val errorCode: Int,
        val errorMessage: String,
        val timedOut: Boolean,
        val outputTruncated: Boolean,
    )

    /** Null when Termux looks usable, otherwise a setup explanation. */
    @Suppress("DEPRECATION")
    fun unavailableReason(): String? {
        val installed = try {
            context.packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
            true
        } catch (error: PackageManager.NameNotFoundException) {
            false
        }
        if (!installed) {
            return "Termux is not installed. Install Termux (>= 0.109), set " +
                "allow-external-apps = true in ~/.termux/termux.properties, and grant " +
                "Kakehashi the 'Run commands in Termux environment' permission in " +
                "Android Settings."
        }
        val granted = context.checkSelfPermission(RUN_COMMAND_PERMISSION) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            return "Kakehashi does not hold the com.termux.permission.RUN_COMMAND " +
                "permission. Grant it in Android Settings > Apps > Kakehashi > " +
                "Permissions (additional permissions), and set " +
                "allow-external-apps = true in ~/.termux/termux.properties."
        }
        return null
    }

    /**
     * Runs [command] with bash starting in [workDirPath] (the staging
     * copy of the workspace, as a real shared-storage path Termux can
     * reach) and blocks the calling (agent) thread until Termux reports
     * back or the timeout plus a grace period passes. The path is only
     * the working directory; the command is not confined to it.
     */
    fun run(command: String, workDirPath: String, timeoutSeconds: Int): Result {
        val safeCommand = CommandRules.validateCommand(command)
        val timeout = CommandRules.clampTimeout(timeoutSeconds)
        unavailableReason()?.let { throw IllegalStateException(it) }
        require(workDirPath.startsWith("/storage/")) {
            "Staging folder is not a shared-storage path: $workDirPath"
        }

        val executionId = NEXT_EXECUTION_ID.incrementAndGet()
        val pending = PendingResult()
        PENDING[executionId] = pending
        try {
            val resultIntent = Intent(context, TermuxResultReceiver::class.java)
                .putExtra(EXTRA_EXECUTION_ID, executionId)
            var flags = PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_UPDATE_CURRENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Termux fills the result extras into this intent, so it
                // must stay mutable.
                flags = flags or PendingIntent.FLAG_MUTABLE
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                executionId,
                resultIntent,
                flags,
            )
            // `timeout` enforces the limit inside Termux itself; bash -c
            // gives the model a normal shell. Both are Termux prefix paths.
            val intent = Intent(ACTION_RUN_COMMAND).apply {
                setClassName(TERMUX_PACKAGE, RUN_COMMAND_SERVICE)
                putExtra(EXTRA_COMMAND_PATH, "$TERMUX_PREFIX/bin/timeout")
                putExtra(
                    EXTRA_ARGUMENTS,
                    arrayOf(
                        "-k", "5", timeout.toString(),
                        "$TERMUX_PREFIX/bin/bash", "-c", safeCommand,
                    ),
                )
                putExtra(EXTRA_WORKDIR, workDirPath)
                putExtra(EXTRA_BACKGROUND, true)
                putExtra(EXTRA_COMMAND_LABEL, "Kakehashi workspace command")
                putExtra(EXTRA_PENDING_INTENT, pendingIntent)
            }
            val started = try {
                context.startService(intent)
            } catch (error: Exception) {
                throw IllegalStateException(
                    "Could not start Termux RunCommandService: ${error.message}. " +
                        "Check allow-external-apps = true in ~/.termux/termux.properties.",
                )
            }
            if (started == null) {
                throw IllegalStateException(
                    "Termux RunCommandService was not found. Update Termux and check " +
                        "allow-external-apps = true in ~/.termux/termux.properties.",
                )
            }
            val finished = pending.latch.await(
                timeout + RESULT_GRACE_SECONDS,
                TimeUnit.SECONDS,
            )
            if (!finished) {
                return Result(
                    exitCode = -1,
                    stdout = "",
                    stderr = "",
                    errorCode = 0,
                    errorMessage = "No result from Termux within ${timeout}s " +
                        "(+${RESULT_GRACE_SECONDS}s grace). The command may still " +
                        "be running there; workspace changes were not synced back.",
                    timedOut = true,
                    outputTruncated = false,
                )
            }
            val raw = pending.result
                ?: throw IllegalStateException("Termux returned no result")
            val (stdout, stdoutTruncated) = CommandRules.capOutput(raw.stdout)
            val (stderr, stderrTruncated) = CommandRules.capOutput(raw.stderr)
            return raw.copy(
                stdout = stdout,
                stderr = stderr,
                // GNU timeout exits 124 when it has to kill the command.
                timedOut = raw.exitCode == 124,
                outputTruncated = stdoutTruncated || stderrTruncated,
            )
        } finally {
            PENDING.remove(executionId)
        }
    }

    internal class PendingResult {
        val latch = CountDownLatch(1)
        @Volatile var result: Result? = null
    }

    companion object {
        const val TERMUX_PACKAGE = "com.termux"
        const val RUN_COMMAND_PERMISSION = "com.termux.permission.RUN_COMMAND"
        const val EXTRA_EXECUTION_ID = "app.nagisumi.kakehashi.TERMUX_EXECUTION_ID"

        private const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
        private const val RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
        private const val TERMUX_PREFIX = "/data/data/com.termux/files/usr"
        private const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
        private const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
        private const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
        private const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
        private const val EXTRA_COMMAND_LABEL = "com.termux.RUN_COMMAND_COMMAND_LABEL"
        private const val EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT"
        private const val RESULT_GRACE_SECONDS = 15L

        private val NEXT_EXECUTION_ID = AtomicInteger(1_000)
        internal val PENDING = ConcurrentHashMap<Int, PendingResult>()

        /**
         * Parses Termux's plugin result bundle. The documented keys are
         * `stdout`, `stderr`, `exitCode`, `err` and `errmsg` inside a
         * `result` bundle; any bundle extra carrying those keys is
         * accepted so a key rename degrades gracefully. An intent with no
         * result bundle is an acknowledgement, not a result: returns null
         * and the caller keeps waiting.
         */
        internal fun parseResult(intent: Intent): Result? {
            val extras = intent.extras ?: return null
            val bundle = findResultBundle(extras) ?: return null
            return Result(
                exitCode = bundle.getInt("exitCode", -1),
                stdout = bundle.getString("stdout") ?: "",
                stderr = bundle.getString("stderr") ?: "",
                // Termux reports err = -1 (RESULT_OK) when nothing failed
                // outside the shell itself.
                errorCode = bundle.getInt("err", -1),
                errorMessage = bundle.getString("errmsg") ?: "",
                timedOut = false,
                outputTruncated = false,
            )
        }

        private fun findResultBundle(extras: Bundle): Bundle? {
            extras.getBundle("result")?.let { return it }
            for (key in extras.keySet()) {
                @Suppress("DEPRECATION")
                val value = extras.get(key)
                if (value is Bundle &&
                    (value.containsKey("stdout") || value.containsKey("exitCode"))
                ) {
                    return value
                }
            }
            return null
        }
    }
}

/** Receives the result Termux sends back through our PendingIntent. */
class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val executionId = intent.getIntExtra(TermuxBridge.EXTRA_EXECUTION_ID, -1)
        val pending = TermuxBridge.PENDING[executionId] ?: return
        val result = TermuxBridge.parseResult(intent) ?: return
        pending.result = result
        pending.latch.countDown()
    }
}
