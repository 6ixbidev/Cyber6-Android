package com.cyber6.client

import java.io.File

/**
 * Cyber6 v1.2.9 — the Xray engine's session log, read back for
 * the hero LOG card's log view.
 *
 * Why files: libXray exposes NO log-line feed (the v1.0 design
 * showed "—" for Xray sessions and called it honesty). Xray-core
 * itself, though, has a perfectly ordinary file log: the config's
 * `log` block takes `access` / `error` file paths (infra/conf
 * LogConfig — fields `access`, `error`, `logLevel`), and
 * [XrayConfigBuilder] now points both at files under filesDir
 * with loglevel `info` for connect sessions. The :xray process's
 * core appends to them (common/log's file writer opens
 * O_APPEND|O_CREATE); this object is the main process's reader.
 *
 * Both writers stamp lines with Go's stdlib log prefix
 * (`2006/01/02 15:04:05.000000 ` — Ldate|Ltime|Lmicroseconds),
 * so the two files merge chronologically by plain string
 * comparison of the prefix. The view discipline mirrors
 * [CoreLog]: at most [CAP] lines shown, an errors-only variant,
 * and the buffer survives disconnect (the files stay on disk
 * until the next Xray session's start rotates them away).
 */
object XrayLog {

    const val ERROR_LOG_FILE = "xray-error.log"
    const val ACCESS_LOG_FILE = "xray-access.log"

    /** Shown-line cap, mirroring CoreLog's ring size. */
    const val CAP = 1000

    /**
     * Per-file tail bound when reading: a long session's access
     * log can outgrow the view cap; only the newest lines of
     * each file can survive the merge cap anyway.
     */
    private const val READ_TAIL = 2000

    /** Go stdlib log prefix: `yyyy/MM/dd HH:mm:ss.` — the sort key. */
    private val STAMP = Regex("^\\d{4}/\\d{2}/\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d+")

    /** Xray level tags ([Error]/[Warning]) + sing-box-style levels. */
    private val ERROR_LEVEL =
        Regex("\\[(Error|Warning|Fatal)\\]|\\b(ERROR|FATAL|PANIC|WARNING|WARN)\\b")

    /** Fresh session: drop both files (the core appends). */
    fun rotateSessionLogs(filesDir: File) {
        runCatching { File(filesDir, ERROR_LOG_FILE).delete() }
        runCatching { File(filesDir, ACCESS_LOG_FILE).delete() }
    }

    /**
     * The session's lines for the log view: the error log and the
     * access log merged chronologically, newest [CAP] kept; with
     * [errorsOnly], only warning/error-class lines.
     */
    fun readLines(filesDir: File, errorsOnly: Boolean): List<String> {
        val errorLines = tailLines(File(filesDir, ERROR_LOG_FILE))
        val accessLines = tailLines(File(filesDir, ACCESS_LOG_FILE))
        val merged = merge(errorLines, accessLines)
        val picked = if (errorsOnly) merged.filter { isErrorLine(it) } else merged
        return if (picked.size > CAP) picked.takeLast(CAP) else picked
    }

    /** Total log lines across both files (the hero LOG count). */
    fun countLines(filesDir: File): Int {
        var n = 0
        for (name in listOf(ERROR_LOG_FILE, ACCESS_LOG_FILE)) {
            val f = File(filesDir, name)
            if (!f.exists()) continue
            try {
                f.bufferedReader().useLines { seq ->
                    for (line in seq) {
                        if (line.isNotEmpty()) n++
                    }
                }
            } catch (e: Exception) {
                // A file being appended to concurrently is fine to
                // read on Android; a vanished one just counts 0.
            }
        }
        return n
    }

    /** Pure: is this line warning/error class? (JVM-tested.) */
    fun isErrorLine(line: String): Boolean = ERROR_LEVEL.containsMatchIn(line)

    /**
     * Pure: merge two timestamp-prefixed line streams into one
     * chronological stream. A line without a parseable stamp
     * (a continuation of a multi-line message) inherits the
     * previous line's key, so it stays glued to its parent; the
     * merge is stable, so equal keys keep file order (error log
     * before access log). (JVM-tested in XrayTestMain.)
     */
    fun merge(a: List<String>, b: List<String>): List<String> {
        val out = ArrayList<String>(a.size + b.size)
        var i = 0
        var j = 0
        // Each side's pending-line key: the line's own stamp, or
        // the side's last seen stamp when the line has none
        // (continuation lines stay glued to their parent).
        var lastA = ""
        var lastB = ""
        fun keyA(): String {
            if (i < a.size) stampOf(a[i])?.let { lastA = it }
            return lastA
        }
        fun keyB(): String {
            if (j < b.size) stampOf(b[j])?.let { lastB = it }
            return lastB
        }
        while (i < a.size || j < b.size) {
            when {
                j >= b.size -> out.add(a[i++])
                i >= a.size -> out.add(b[j++])
                keyA() <= keyB() -> out.add(a[i++])
                else -> out.add(b[j++])
            }
        }
        return out
    }

    private fun stampOf(line: String): String? =
        STAMP.find(line)?.value

    private fun tailLines(file: File): List<String> {
        if (!file.exists()) return emptyList()
        return try {
            val all = file.readLines()
            if (all.size > READ_TAIL) all.takeLast(READ_TAIL) else all
        } catch (e: Exception) {
            emptyList()
        }
    }
}
