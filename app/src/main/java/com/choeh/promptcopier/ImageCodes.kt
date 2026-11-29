package com.choeh.promptcopier

import android.net.Uri

/**
 * Finds the images a prompt's output format refers to, with their situation codes.
 *
 * Two shapes are handled:
 *  1. A list of image links, each with its code:   웃음: https://…/a.png   ·   ![웃음](https://…)   ·   <img src="https://…"> 웃음
 *  2. A link template plus a list of codes:        <img src="https://…/{상황코드}.png">   +   상황코드: 웃음, 슬픔, 화남
 *     → one image per code.
 */
object ImageCodes {
    data class Result(val items: List<GalleryActivity.Item>, val templates: List<String>, val formatLinks: List<String>)

    private val RAW_URL = Regex("""https?://[^\s"'`]+""")
    private val PLACEHOLDER = Regex("""\{\{?[^{}/]{1,40}\}?\}|\[[^\[\]/]{1,40}]|<[^<>/]{1,40}>|%s|\$\{[^}]{1,40}\}|\([^()/]{1,40}\)""")
    private val IMAGE_EXT = Regex("""\.(png|jpe?g|gif|webp|avif|bmp)(\?|#|$)""", RegexOption.IGNORE_CASE)
    // Hosts that serve the image file itself (not a page around it).
    private val IMAGE_HOST = Regex(
        """://(i\.imgur\.com|[a-z0-9-]*\.?namu\.la|i\.ibb\.co|i\.postimg\.cc|files\.catbox\.moe|cdn\.discordapp\.com|media\.discordapp\.net|lh\d\.googleusercontent\.com|i\.pinimg\.com|i\.redd\.it|pbs\.twimg\.com|res\.cloudinary\.com|ik\.imagekit\.io)/""",
        RegexOption.IGNORE_CASE
    )
    // Words that mark the output-format part of a prompt.
    private val FORMAT_HINT = Regex("""(출력|양식|형식|output|format|이미지\s*(코드|링크|목록|모음))""", RegexOption.IGNORE_CASE)
    private val MD_IMG = Regex("""!?\[([^\]]{1,60})]\((https?://[^)\s]+)\)""")
    private val CODE_HEAD = Regex(
        """(상황\s*코드|이미지\s*코드|코드\s*(목록|리스트)|상황\s*(목록|리스트)?|감정\s*(목록|리스트)?|표정\s*(목록|리스트)?|emotions?|codes?|tags?|keywords?)\s*[:：=]""",
        RegexOption.IGNORE_CASE
    )
    private val BULLET = Regex("""^\s*([-*•·▶▷○●]|\d+[.)])\s*""")

    fun parse(text: String): Result {
        val lines = text.lines()
        val items = LinkedHashMap<String, GalleryActivity.Item>()
        val templates = LinkedHashSet<String>()
        val formatLinks = LinkedHashSet<String>()

        lines.forEachIndexed { idx, line ->
            for (m in RAW_URL.findAll(line)) {
                val url = cleanUrl(m.value)
                if (PLACEHOLDER.containsMatchIn(url.substringAfter("://").substringAfter('/'))) {
                    templates.add(url)
                    continue
                }
                if (!looksImage(url)) {
                    val near = line + " " + (if (idx > 0) lines[idx - 1] else "")
                    if (FORMAT_HINT.containsMatchIn(near)) formatLinks.add(url)
                    continue
                }
                if (items.containsKey(url)) continue
                items[url] = GalleryActivity.Item(url, labelFor(line, url, lines, idx), false)
            }
        }

        if (templates.isNotEmpty()) {
            val codes = findCodes(lines)
            for (tpl in templates) {
                val ph = PLACEHOLDER.findAll(tpl.substringAfter("://")).lastOrNull()?.value ?: continue
                val own = enumeratedCodes(ph)
                for (code in (if (own.isNotEmpty()) own else codes)) {
                    val url = tpl.replace(ph, Uri.encode(code))
                    if (!items.containsKey(url)) items[url] = GalleryActivity.Item(url, code, false)
                }
            }
        }
        return Result(items.values.toList(), templates.toList(), formatLinks.toList())
    }

    /** Builds images for a template with codes the person typed in. */
    fun expand(template: String, codes: List<String>): List<GalleryActivity.Item> {
        val ph = PLACEHOLDER.findAll(template.substringAfter("://")).lastOrNull()?.value ?: return emptyList()
        return codes.map { GalleryActivity.Item(template.replace(ph, Uri.encode(it)), it, false) }
    }

    private fun cleanUrl(u: String): String {
        var s = u
        val hasAngle = s.substringAfter("://").contains('<')
        while (s.isNotEmpty() && s.last() in ").,;!>]}") {
            if (s.last() == '>' && hasAngle && s.count { it == '<' } >= s.count { it == '>' }) break
            if (s.last() == ')' && s.count { it == '(' } >= s.count { it == ')' }) break
            if (s.last() == ']' && s.count { it == '[' } >= s.count { it == ']' }) break
            if (s.last() == '}' && s.count { it == '{' } >= s.count { it == '}' }) break
            s = s.dropLast(1)
        }
        return s
    }

    private fun looksImage(url: String) = IMAGE_EXT.containsMatchIn(url) || IMAGE_HOST.containsMatchIn(url)

    private fun labelFor(line: String, url: String, lines: List<String>, idx: Int): String {
        MD_IMG.findAll(line).firstOrNull { it.groupValues[2].startsWith(url) || url.startsWith(it.groupValues[2]) }
            ?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }

        val rest = line.replace(url, " ")
            .replace(Regex("""<[^>]*>"""), " ")
            .replace(Regex("""\b(src|href|alt|img|url)\s*=?"""), " ")
            .replace(Regex("""[\[\](){}"'`|:=：\-–—>•·*#!]+"""), " ")
            .replace(Regex("""\s+"""), " ").trim()
        if (rest.isNotEmpty() && rest.length <= 40) return rest

        if (idx > 0) {
            val prev = lines[idx - 1].trim()
            if (prev.isNotEmpty() && prev.length <= 40 && !prev.contains("http")) {
                return prev.trim(':', '：', '-', ' ', '[', ']', '#', '*')
            }
        }
        return Uri.decode(url.substringBefore('?').substringAfterLast('/').substringBeforeLast('.'))
    }

    /** {웃음|슬픔|화남} or [웃음/슬픔] style placeholders already list the codes. */
    private fun enumeratedCodes(ph: String): List<String> {
        val inner = ph.trim('{', '}', '[', ']', '<', '>', '(', ')', '$', ' ')
        if (!Regex("""[|,]""").containsMatchIn(inner)) return emptyList()
        return inner.split('|', ',').map { cleanCode(it) }.filter { it.isNotEmpty() }
    }

    private fun findCodes(lines: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        for ((i, line) in lines.withIndex()) {
            val m = CODE_HEAD.find(line) ?: continue
            val after = line.substring(m.range.last + 1).trim()
            if (after.isNotEmpty() && !after.contains("http")) {
                after.split(Regex("""[,/|、，;]|\s{2,}""")).let { parts ->
                    val list = if (parts.size == 1) after.split(Regex("""\s+""")) else parts
                    list.map { cleanCode(it) }.filter { it.isNotEmpty() }.forEach { out.add(it) }
                }
            }
            // Bullet / one-per-line list right below the heading.
            var j = i + 1
            var taken = 0
            while (j < lines.size && taken < 200) {
                val l = lines[j]
                if (l.isBlank()) { if (taken > 0) break; j++; continue }
                if (l.contains("http") || CODE_HEAD.containsMatchIn(l)) break
                val isBullet = BULLET.containsMatchIn(l)
                val stripped = l.replace(BULLET, "").trim()
                if (!isBullet && stripped.length > 30) break
                stripped.split(Regex("""[,/|、，;]""")).map { cleanCode(it) }.filter { it.isNotEmpty() }.forEach { out.add(it) }
                taken++
                j++
            }
        }
        return out.toList()
    }

    private fun cleanCode(s: String): String {
        var t = s.trim().trim('"', '\'', '`', '[', ']', '{', '}', '<', '>', '(', ')', '.', ' ')
        // "smile(웃을 때)", "smile - 웃음", "smile: 웃음" → "smile"
        t = t.split(Regex("""\s*[(（:：]\s*|\s+[-–—]\s+""")).first().trim()
        return if (t.length in 1..30 && !t.contains(' ')) t else ""
    }
}
