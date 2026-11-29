package com.choeh.promptcopier

import android.content.Context

/**
 * Cuts a post down to the prompt itself: from the character-name line
 * to the end of the output-format code (the block with the links).
 * The person can override both ends with their own words in settings.
 */
object PromptTrim {
    // "이름:", "[캐릭터 이름]", "Name:", "# 캐릭터명" …
    private val START_RE = Regex(
        """^\s*[\[(<#*【「\-]*\s*(캐릭터\s*)?(이름|캐릭터명|name|char(acter)?\s*name)\s*[\])>】」]*\s*[:：=\-]""",
        RegexOption.IGNORE_CASE
    )
    // "[캐릭터 정보]", "<character>", "【Character】" …
    private val START_RE2 = Regex("""^\s*[\[<【]\s*(캐릭터|character|char)""", RegexOption.IGNORE_CASE)
    // "출력 양식", "출력형식", "출력 코드", "Output format" …
    private val END_RE = Regex("""(출력\s*(양식|형식|포맷|코드|템플릿)|output\s*(format|template))""", RegexOption.IGNORE_CASE)
    private val LINKISH = Regex("""(https?://|<\s*[a-z/!]|\{\{|```|\[img|!\[)""", RegexOption.IGNORE_CASE)

    fun apply(c: Context, text: String): String {
        if (!Store.trimOn(c)) return text
        return trim(text, Store.startMark(c), Store.endMark(c))
    }

    fun trim(text: String, startMark: String, endMark: String): String {
        val lines = text.lines()
        if (lines.isEmpty()) return text

        var s = if (startMark.isNotBlank()) lines.indexOfFirst { it.contains(startMark, ignoreCase = true) }
        else lines.indexOfFirst { START_RE.containsMatchIn(it) || START_RE2.containsMatchIn(it) }
        if (s < 0) s = 0

        var e = if (endMark.isNotBlank()) lines.indexOfLast { it.contains(endMark, ignoreCase = true) }
        else (s until lines.size).lastOrNull { END_RE.containsMatchIn(lines[it]) } ?: -1

        if (e >= s) {
            // Keep the code / links that follow the output-format heading, stop at the first gap after them.
            var seenLink = LINKISH.containsMatchIn(lines[e])
            var blanks = 0
            var i = e + 1
            var steps = 0
            while (i < lines.size && steps < 80) {
                val l = lines[i]
                steps++
                if (l.isBlank()) {
                    blanks++
                    if ((seenLink && blanks >= 1) || blanks >= 2) break
                    i++
                    continue
                }
                if (seenLink && blanks > 0 && !LINKISH.containsMatchIn(l)) break
                blanks = 0
                if (LINKISH.containsMatchIn(l)) seenLink = true
                e = i
                i++
            }
        } else {
            e = lines.size - 1
        }

        val out = lines.subList(s, e + 1).joinToString("\n").trim()
        // If the cut looks wrong (almost nothing left), fall back to the whole text.
        return if (out.length < 50) text else out
    }
}
