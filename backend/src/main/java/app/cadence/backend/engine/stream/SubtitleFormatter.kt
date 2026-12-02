package app.cadence.backend.engine.stream

import app.cadence.backend.model.Lyrics
import java.util.Locale

/** Serializes [Lyrics] into standard subtitle/lyric sidecar formats (`srt`, `vtt`, `lrc`, `ttml`, `txt`). */
object SubtitleFormatter {
    fun format(lyrics: Lyrics, format: String): String = when (lyrics) {
        is Lyrics.None -> ""
        is Lyrics.Plain -> lyrics.text
        is Lyrics.Synced -> {
            val lines = lyrics.lines
            if (lines.isEmpty()) return ""
            when (format.lowercase(Locale.ROOT)) {
                "vtt" -> buildString {
                    append("WEBVTT\n\n")
                    lines.forEachIndexed { idx, line ->
                        val end = if (line.endMs > line.startMs) line.endMs else lines.getOrNull(idx + 1)?.startMs ?: (line.startMs + 4_000L)
                        append(vttTime(line.startMs)).append(" --> ").append(vttTime(end)).append('\n')
                        append(line.text).append("\n\n")
                    }
                }
                "lrc" -> buildString {
                    lines.forEach { line ->
                        val totalSec = line.startMs / 1000
                        val min = totalSec / 60
                        val sec = totalSec % 60
                        val cs = (line.startMs % 1000) / 10
                        append(String.format(Locale.US, "[%02d:%02d.%02d]%s\n", min, sec, cs, line.text))
                    }
                }
                "ttml" -> buildString {
                    append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
                    append("""<tt xmlns="http://www.w3.org/ns/ttml"><body><div>""").append('\n')
                    lines.forEachIndexed { idx, line ->
                        val end = if (line.endMs > line.startMs) line.endMs else lines.getOrNull(idx + 1)?.startMs ?: (line.startMs + 4_000L)
                        append("""  <p begin="${vttTime(line.startMs)}" end="${vttTime(end)}">${escapeXml(line.text)}</p>""").append('\n')
                    }
                    append("</div></body></tt>\n")
                }
                "txt" -> lines.joinToString("\n") { it.text }
                else -> buildString {
                    lines.forEachIndexed { idx, line ->
                        val end = if (line.endMs > line.startMs) line.endMs else lines.getOrNull(idx + 1)?.startMs ?: (line.startMs + 4_000L)
                        append(idx + 1).append('\n')
                        append(srtTime(line.startMs)).append(" --> ").append(srtTime(end)).append('\n')
                        append(line.text).append("\n\n")
                    }
                }
            }
        }
    }

    private fun srtTime(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val h = clamped / 3_600_000L
        val m = (clamped % 3_600_000L) / 60_000L
        val s = (clamped % 60_000L) / 1_000L
        val millis = clamped % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", h, m, s, millis)
    }

    private fun vttTime(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val h = clamped / 3_600_000L
        val m = (clamped % 3_600_000L) / 60_000L
        val s = (clamped % 60_000L) / 1_000L
        val millis = clamped % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", h, m, s, millis)
    }

    private fun escapeXml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
