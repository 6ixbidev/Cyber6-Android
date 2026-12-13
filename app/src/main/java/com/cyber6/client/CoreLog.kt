package com.cyber6.client

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * v1.2.2: in-memory ring buffer holding the last [CAP] log lines of
 * the running sing-box session, so a field failure can be inspected
 * and copied from the device itself (hero LOG card → log view).
 *
 * Fed from two existing streams, no new dependencies:
 *  - [LiveStats]' status client (`writeLogs` — the core's session
 *    log feed; previously the lines were only counted, then dropped);
 *  - [BoxRunner.writeDebugMessage] (core lifecycle/debug messages).
 *
 * The buffer survives disconnect (so a failed session can still be
 * read afterwards) and is cleared when a new sing-box session starts
 * ([LiveStats.start]).
 *
 * v1.2.3: three upgrades for field diagnosis —
 *  - ANSI colour escapes are stripped at ingestion (the core emits
 *    SGR-coloured level tags; in the v1.2.2 field report they made
 *    the copied log hard to read and to grep);
 *  - the ring grows to [CAP] = 1000 lines (a DNS retry flood can
 *    emit ~200 lines per SECOND — 200 lines of history was one
 *    second of context);
 *  - a separate errors ring ([ERRORS_CAP] lines) keeps only the
 *    WARN/ERROR-class lines, so the decisive lines survive even
 *    when the main ring is flooded by retries; the log view can
 *    toggle between the two and Copy copies what is shown.
 */
object CoreLog {

    private const val CAP = 1000
    private const val ERRORS_CAP = 100

    /** CSI sequences (SGR colour codes incl.), OSC sequences, lone ESC. */
    private val ANSI = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]|\u001B\\][^\u0007\u001B]*(\u0007|\u001B\\\\)|\u001B")

    /** sing-box level tags as they appear after ANSI stripping. */
    private val ERROR_LEVEL = Regex("\\b(ERROR|FATAL|PANIC|WARNING|WARN)\\b")

    private val lines = ArrayDeque<String>()
    private val errorLines = ArrayDeque<String>()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Synchronized
    fun add(message: String?) {
        val text = message?.replace(ANSI, "")?.trim().orEmpty()
        if (text.isEmpty()) return
        val stamped = "[${timeFmt.format(Date())}] $text"
        lines.addLast(stamped)
        while (lines.size > CAP) lines.removeFirst()
        if (ERROR_LEVEL.containsMatchIn(text)) {
            errorLines.addLast(stamped)
            while (errorLines.size > ERRORS_CAP) errorLines.removeFirst()
        }
    }

    @Synchronized
    fun snapshot(): List<String> = ArrayList(lines)

    @Synchronized
    fun snapshotErrors(): List<String> = ArrayList(errorLines)

    @Synchronized
    fun isEmpty(): Boolean = lines.isEmpty()

    @Synchronized
    fun clear() {
        lines.clear()
        errorLines.clear()
    }
}
