package com.ayar.agent.runtime

import java.io.Reader

/**
 * 3.0.1: line reading with a hard cap per line. `readLine()` keeps reading until a newline, so one command printing
 * hundreds of MB without a newline (a binary `cat`, minified JSON, `yes | tr -d '\n'`) filled the heap and the app was
 * killed with OutOfMemoryError. Longer lines are split into chunks of [maxLine] chars; '\r' (progress bars) is kept
 * inside a line like before (callers take the part after the last '\r').
 */
object BoundedLines {
    const val DEFAULT_MAX = 16_384

    /** Calls [onLine] for each line (or chunk); stops when it returns false. */
    inline fun forEach(r: Reader, maxLine: Int = DEFAULT_MAX, onLine: (String) -> Boolean) {
        val buf = CharArray(8192)
        val sb = StringBuilder()
        while (true) {
            val n = r.read(buf)
            if (n < 0) break
            var start = 0
            for (i in 0 until n) {
                if (buf[i] == '\n') {
                    sb.append(buf, start, i - start)
                    if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') sb.setLength(sb.length - 1) // CRLF
                    if (!onLine(sb.toString())) return
                    sb.setLength(0)
                    start = i + 1
                } else if (sb.length + (i - start + 1) >= maxLine) {
                    sb.append(buf, start, i - start + 1)
                    if (!onLine(sb.toString())) return
                    sb.setLength(0)
                    start = i + 1
                }
            }
            if (start < n) sb.append(buf, start, n - start)
        }
        if (sb.isNotEmpty()) onLine(sb.toString())
    }
}
