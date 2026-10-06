package com.deangelis.notificationsync

import android.content.Context
import android.util.Log
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * The app's end of a running [CastServer]: starts it through `app_process` with root or Shizuku,
 * reads its framed output and sends it input. Used by app casting ([AppCastService]) and the second
 * screen ([SecondScreenService]).
 *
 * [onDied] runs if the helper exits by itself (not after [quit]).
 */
class CastHelper private constructor(private val process: Process, private val tag: String) {
    companion object {
        const val IN_TOUCH = 'T'.code.toByte()
        const val IN_KEY = 'K'.code.toByte()
        const val IN_QUIT = 'Q'.code.toByte()
        const val IN_KEYFRAME = 'I'.code.toByte()
        const val IN_KEYCODE = 'C'.code.toByte()
        const val IN_RESIZE = 'S'.code.toByte()
        const val IN_ACTION = 'A'.code.toByte()
        const val OUT_VIDEO = 'V'.code.toByte()
        const val OUT_READY = 'R'.code.toByte()
        const val OUT_SIZE = 'Z'.code.toByte()
        const val OUT_WINDOWS = 'W'.code.toByte()
        const val OUT_HOME = 'H'.code.toByte()
        const val OUT_SYSTEM_DESKTOP = 'D'.code.toByte()

        /** How long the helper gets to create its display and say it's ready. */
        private const val READY_MS = 15_000L

        /**
         * Starts a helper for a [w]×[h] display at [dpi] running [pkg] ([CastServer.DESKTOP] for a
         * desktop) and waits until its display is up. Throws if it can't start.
         */
        fun start(ctx: Context, w: Int, h: Int, dpi: Int, pkg: String, tag: String, onDied: (Int) -> Unit): CastHelper {
            val apk = ctx.applicationInfo.sourceDir
            // "-": talk over the helper's stdin/stdout. A socket of our own would need the helper to
            // connect to it, which SELinux allows root but refuses the ADB shell (Shizuku).
            val cmd = "CLASSPATH=$apk app_process / com.deangelis.notificationsync.CastServer $w $h $dpi $pkg -"
            Log.i(tag, "launching helper: $w x $h")
            val p = Privileged.process(ctx, cmd) ?: throw IllegalStateException("no root or Shizuku")
            val helper = CastHelper(p, tag)
            helper.watch(onDied)
            // The first frame must be READY with the display id; a helper that hangs instead is given up on.
            Thread {
                runCatching { Thread.sleep(READY_MS) }
                if (helper.displayId < 0) p.destroy()
            }.apply { isDaemon = true }.start()
            val ready = helper.read() ?: throw IllegalStateException("helper didn't start")
            if (ready.first != OUT_READY) throw IllegalStateException("unexpected first frame")
            helper.displayId = String(ready.second).trim().toInt()
            Log.i(tag, "helper ready, display ${helper.displayId}")
            return helper
        }
    }

    /** The helper's display, once it's ready. */
    @Volatile var displayId = -1
        private set

    @Volatile private var quitting = false
    private val input = DataInputStream(process.inputStream.buffered(64 * 1024))
    private val output = DataOutputStream(process.outputStream.buffered(64 * 1024))

    private fun watch(onDied: (Int) -> Unit) {
        // The helper's stderr carries its log; drain it so it never blocks and failures show up.
        // Reading stops with an exception when the helper is shut down; that's expected, not a crash.
        Thread {
            runCatching { process.errorStream.bufferedReader().forEachLine { Log.i(tag, "helper| $it") } }
        }.apply { isDaemon = true }.start()
        Thread {
            val code = runCatching { process.waitFor() }.getOrDefault(-1)
            if (!quitting) {
                Log.w(tag, "helper exited ($code)")
                onDied(code)
            }
        }.apply { isDaemon = true }.start()
    }

    /** The helper's next frame, [type] to body; null once it's gone. */
    fun read(): Pair<Byte, ByteArray>? = runCatching {
        val len = input.readInt()
        if (len <= 0 || len > 8 * 1024 * 1024) return null
        val type = input.readByte()
        val body = ByteArray(len - 1)
        input.readFully(body)
        type to body
    }.getOrNull()

    fun send(type: Byte, body: ByteArray = ByteArray(0)) {
        synchronized(output) {
            runCatching {
                output.writeInt(body.size + 1); output.writeByte(type.toInt()); output.write(body); output.flush()
            }
        }
    }

    /** Asks the helper to close its display and stop, then makes sure it's gone. */
    fun quit() {
        quitting = true
        send(IN_QUIT)
        runCatching { output.close() }
        // Give the helper a moment to clean up its display and app.
        Thread { runCatching { Thread.sleep(800) }; process.destroy() }.apply { isDaemon = true }.start()
    }
}
