package com.choeh.promptcopier


/**
 * Finds the images a prompt's output format refers to, with their situation codes.
 *
 *  1. Link template whose path uses code names, plus the code lists:
 *       ![](https://…/의상코드/상황코드.webp)   +   의상코드: 교복, 잠옷   +   상황코드: 웃음, 슬픔
 *     → one image per combination (교복/웃음, 교복/슬픔, 잠옷/웃음 …).
 *     Bracketed placeholders work too: …/{상황}.png, …/[code].png, …/<emotion>.png
 *  2. A list of image links, each with its code:  웃음: https://…/a.png  ·  ![웃음](https://…)
 *  3. A link to a page that holds the images (followed by the gallery screen).
 */
object ImageCodes {
    /** [slots] are the exact pieces of [url] to swap out; [names] are how they are shown to the person. */
    data class Template(val url: String, val slots: List<String>, val names: List<String>)

    /** A code that goes into the link (A, 2, smile …) and what it means (평상복, 기쁨 …). */
    data class Code(val code: String, val desc: String)

    data class Result(
        val items: List<GalleryActivity.Item>,
        val missing: List<Template>,      // templates whose code lists were not found
        val formatLinks: List<String>
    )

    private const val MAX_ITEMS = 600

    private val RAW_URL = Regex("""https?://\S+""")
    private val PLACEHOLDER = Regex("""\{\{?[^{}/]{1,40}\}?\}|\[[^\[\]/]{1,40}]|<[^<>/]{1,40}>|%s|\$\{[^}]{1,40}\}""")
    private val IMAGE_EXT = Regex("""\.(png|jpe?g|gif|webp|avif|bmp)(\?|#|$)""", RegexOption.IGNORE_CASE)
    private val IMAGE_HOST = Regex(
        """://(i\.imgur\.com|[a-z0-9-]*\.?namu\.la|i\.ibb\.co|i\.postimg\.cc|files\.catbox\.moe|cdn\.discordapp\.com|media\.discordapp\.net|lh\d\.googleusercontent\.com|i\.pinimg\.com|i\.redd\.it|pbs\.twimg\.com|res\.cloudinary\.com|ik\.imagekit\.io|[a-z0-9-]+\.r2\.dev)/""",
        RegexOption.IGNORE_CASE
    )
    private val FORMAT_HINT = Regex("""(출력|양식|형식|output|format|이미지\s*(코드|링크|목록|모음))""", RegexOption.IGNORE_CASE)
    // Names of code lists: 상황코드, 의상코드, 표정코드, 감정 코드, emotion_code …
    private val CODE_NAME = Regex("""[가-힣A-Za-z_]{1,10}\s?(코드|code)""", RegexOption.IGNORE_CASE)
    private val NOT_A_LIST_NAME = Regex("""^(출력|이미지|형식|양식|상황에\s?맞는|해당)""")
    private val MD_IMG = Regex("""!?\[([^\]]{0,60})]\((https?://[^)\s]+)\)""")
    // "A=평상복", "1-무표정", "smile: 웃음", "3) 화남" — a code followed by its meaning.
    private val PAIR_KEY = Regex("""(?:^|(?<=[\s,|·]))([A-Za-z0-9_]{1,8}|[가-힣]{1,6})\s*(?:=|:|：|-(?=\S)|\.(?=\S)|\))\s*""")
    private val BULLET = Regex("""^\s*([-*•·▶▷○●]|\d+[.)])\s*""")

    /** Consecutive lines of "code + meaning" pairs with plain ASCII codes, e.g. "01 기본 / 02 미소 …" or "레제:REZE". */
    private data class Block(val start: Int, val codes: List<Code>, val heading: String)

    private fun findBlocks(lines: List<String>): List<Block> {
        val out = ArrayList<Block>()
        var cur = ArrayList<Code>()
        var start = -1
        var heading = ""
        var blockHeading = ""
        fun flush() {
            if (cur.isNotEmpty() && cur.all { ASCII_CODE.matches(it.code) }) out.add(Block(start, cur.distinctBy { it.code }, blockHeading))
            cur = ArrayList(); start = -1
        }
        for ((i, l) in lines.withIndex()) {
            if (l.isBlank()) continue   // boards put a blank line between every line; it doesn't end the list
            if (l.contains("http")) { flush(); continue }
            val p = parsePairs(l.replace(BULLET, ""))
            if (p == null || p.isEmpty() || !p.all { ASCII_CODE.matches(it.code) }) {
                flush()
                if (l.trim().length <= 30) heading = l.trim()   // "##감정", "#체위코드" …
                continue
            }
            if (start < 0) { start = i; blockHeading = heading }
            cur.addAll(p)
        }
        flush()
        return out
    }

    private val SMALL_SLOT = Regex("""(캐릭|char|인물|이름|name|who)""", RegexOption.IGNORE_CASE)
    private val BIG_SLOT = Regex("""(상황|표정|감정|emotion|emote|face|situation|이미지|image|pose|포즈)""", RegexOption.IGNORE_CASE)

    /** For link slots with no list named after them, pick lists from the post (usually right below the link). */
    private fun assignBlocks(tpl: Template, lineIdx: Int, known: List<List<Code>?>, blocks: List<Block>, used: MutableSet<Int>): List<List<Code>> {
        val result = known.toMutableList()
        val missing = result.indices.filter { result[it].isNullOrEmpty() }
        for (slot in missing) {
            val free = blocks.indices.filter { it !in used }
            if (free.isEmpty()) break
            val after = free.filter { blocks[it].start > lineIdx }.ifEmpty { free }
            val name = tpl.names[slot]
            val pick = when {
                SMALL_SLOT.containsMatchIn(name) -> after.minByOrNull { blocks[it].codes.size }
                BIG_SLOT.containsMatchIn(name) -> after.maxByOrNull { blocks[it].codes.size }
                else -> after.minByOrNull { blocks[it].start }
            } ?: continue
            used.add(pick)
            result[slot] = blocks[pick].codes
        }
        return result.map { it ?: emptyList() }
    }

    /** The code list written under [name] anywhere in the post: "감정: 웃음, 슬픔" or "##표정" with lines below. */
    private fun findListNamed(lines: List<String>, name: String): List<Code>? {
        val n = norm(name)
        if (n.length < 2 || n.all { it.isDigit() }) return null
        for ((i, line) in lines.withIndex()) {
            val head = line.replace(Regex("""^[\s#*\-•·\[【<(]+"""), "")
            if (!norm(head).startsWith(n)) continue
            var k = 0
            while (k < head.length && norm(head.substring(0, k)).length < n.length) k++
            var after = head.substring(k)
            after = after.replace(Regex("""^\s*(\([^)]*\))?\s*(코드|code)?\s*(목록|리스트|종류|list)?\s*(\([^)]*\))?\s*[\])】>」』*#]*\s*"""), "")
            val rest = when {
                after.isEmpty() -> ""
                after[0] in ":：=" -> after.substring(1).trim()
                else -> continue
            }
            if (rest.contains("http")) continue
            val codes = LinkedHashMap<String, Code>()
            if (rest.isNotEmpty()) parseCodeLine(rest).forEach { codes.putIfAbsent(it.code, it) }
            readListBody(lines, i + 1, name, codes)
            if (codes.isNotEmpty()) return codes.values.toList()
        }
        return null
    }

    fun parse(text: String): Result {
        val lines = text.lines()
        val named = findNamedLists(lines)
        val lookups = HashMap<String, List<Code>?>()
        // Every list the post defines, looked up lazily by name (상황코드, 감정, 표정 …).
        val lists = object : AbstractMap<String, List<Code>>() {
            override val entries get() = named.entries
            override fun get(key: String): List<Code>? =
                named[key] ?: named.entries.firstOrNull { norm(it.key) == norm(key) }?.value
                ?: lookups.getOrPut(norm(key)) { findListNamed(lines, key.trim('{', '}', '[', ']', '<', '>', '$', ' ', '\u0000')) }
            override fun containsKey(key: String) = get(key) != null
        }
        val namedCodeSets = named.values.map { l -> l.map { it.code }.toSet() }
        val blocks = findBlocks(lines).filter { b -> b.codes.map { it.code }.toSet() !in namedCodeSets }
        val usedBlocks = HashSet<Int>()
        val items = LinkedHashMap<String, GalleryActivity.Item>()
        val missing = ArrayList<Template>()
        val formatLinks = LinkedHashSet<String>()

        lines.forEachIndexed { idx, line ->
            for (m in RAW_URL.findAll(line)) {
                val url = cleanUrl(m.value)
                val tpl = templateOf(url, lists)
                if (tpl != null) {
                    val known = tpl.names.map { n ->
                        if (n == GENERIC) genericCodes(lines, idx, lists, blocks).ifEmpty { null }
                        else lists[n] ?: enumeratedCodes(n).ifEmpty { null }
                    }
                    val codeLists = if (known.any { it == null }) assignBlocks(tpl, idx, known, blocks, usedBlocks) else known.map { it!! }
                    if (codeLists.any { it.isEmpty() }) missing.add(tpl)
                    else expand(tpl, codeLists).forEach { if (items.size < MAX_ITEMS) items.putIfAbsent(it.src, it) }
                    continue
                }
                if (!looksImage(url)) {
                    val near = line + " " + (if (idx > 0) lines[idx - 1] else "")
                    if (FORMAT_HINT.containsMatchIn(near)) formatLinks.add(url)
                    continue
                }
                if (!items.containsKey(url)) items[url] = GalleryActivity.Item(url, labelFor(line, url, lines, idx), false)
            }
        }
        return Result(items.values.toList(), missing, formatLinks.toList())
    }

    /** One image per combination of codes, in the order the slots appear in the link. */
    fun expand(tpl: Template, codeLists: List<List<Code>>): List<GalleryActivity.Item> {
        var combos: List<List<Code>> = listOf(emptyList())
        for (codes in codeLists) {
            combos = combos.flatMap { prev -> codes.map { prev + it } }
            if (combos.size > MAX_ITEMS) { combos = combos.take(MAX_ITEMS); break }
        }
        return combos.map { combo ->
            var url = tpl.url
            tpl.slots.forEachIndexed { i, slot -> url = url.replace(slot, Pct.encode(combo[i].code)) }
            val codes = combo.joinToString("/") { it.code }
            val label = if (combo.all { it.desc.isBlank() }) codes
            else combo.joinToString(" / ") { it.desc.ifBlank { it.code } } + "  ($codes)"
            GalleryActivity.Item(url, label, false)
        }
    }

    private fun templateOf(url: String, lists: Map<String, List<Code>>): Template? {
        val path = url.substringAfter("://").substringAfter('/', "")
        if (path.isEmpty()) return null
        // Quotes and backticks are never part of a real link; writers use them to mark the slot: /NY/'상황코드'.webp
        val decodedPath = Pct.decode(path).replace("'", "").replace("\"", "").replace("`", "")
        val base = url.substring(0, url.length - path.length)

        // Bracketed placeholders: {상황}, [code], <emotion> …
        val brackets = PLACEHOLDER.findAll(decodedPath).map { it.value }.toList()
        if (brackets.isNotEmpty()) {
            val names = brackets.map { ph ->
                val inner = ph.trim('{', '}', '[', ']', '<', '>', '$', ' ')
                if (enumeratedCodes(ph).isNotEmpty()) ph else lists.keys.firstOrNull { norm(it) == norm(inner) } ?: inner
            }
            return Template(base + decodedPath, brackets, names)
        }

        // A slot simply called "코드" / "code": …/N/코드.webp
        GENERIC_SLOT.find(decodedPath)?.let {
            if (CODE_NAME.find(decodedPath) == null) return Template(base + decodedPath, listOf(it.value), listOf(GENERIC))
        }

        // Bare code names written into the path: …/의상코드/상황코드.webp
        val found = CODE_NAME.findAll(decodedPath)
            .map { it.value }
            .filter { !NOT_A_LIST_NAME.containsMatchIn(it) }
            .toList()
        if (found.isEmpty()) {
            // A whole path piece that is the name of a list in the post: …/감정.webp with "감정: 웃음, 슬픔"
            val pieces = decodedPath.split('/').map { it.substringBeforeLast('.') }
            val namedPieces = pieces.filter { p -> p.length >= 2 && p.any { it in '가'..'힣' } && lists.containsKey(p) }
            if (namedPieces.isEmpty()) return null
            return Template(base + decodedPath, namedPieces, namedPieces)
        }
        val names = found.map { n -> lists.keys.firstOrNull { norm(it) == norm(n) } ?: n }
        return Template(base + decodedPath, found, names)
    }

    private const val GENERIC = "\u0000코드"
    private val GENERIC_SLOT = Regex("""(?<=/)(코드|code|CODE|Code)(?=[./]|$)""")
    // "최종코드=체위코드+단계코드": final codes are made by joining codes from two lists.
    private val COMPOSE = Regex("""([가-힣A-Za-z]+)\s?(?:코드|code)\s*[=:]\s*([가-힣A-Za-z]+)\s?(?:코드|code)\s*\+\s*([가-힣A-Za-z]+)\s?(?:코드|code)""", RegexOption.IGNORE_CASE)

    /** Codes for a slot just called "코드": every code list below the link, plus joined codes from a compose rule. */
    private fun genericCodes(lines: List<String>, lineIdx: Int, lists: Map<String, List<Code>>, blocks: List<Block>): List<Code> {
        val usedParts = HashSet<Int>()
        val out = LinkedHashMap<String, Code>()
        fun partList(part: String): List<Code>? {
            lists.entries.firstOrNull { norm(it.key).startsWith(norm(part)) }?.let { return it.value }
            val i = blocks.indices.firstOrNull { it !in usedParts && norm(blocks[it].heading).contains(norm(part)) } ?: return null
            usedParts.add(i)
            return blocks[i].codes
        }
        for (l in lines) {
            val m = COMPOSE.find(l) ?: continue
            val a = partList(m.groupValues[2]) ?: continue
            val b = partList(m.groupValues[3]) ?: continue
            for (x in a) for (y in b) {
                val code = x.code + y.code
                out.putIfAbsent(code, Code(code, listOf(x.desc, y.desc).filter { it.isNotBlank() }.joinToString(" ")))
            }
        }
        val below = blocks.indices.filter { it !in usedParts && blocks[it].start > lineIdx }
            .ifEmpty { blocks.indices.filter { it !in usedParts } }
        for (i in below) for (c in blocks[i].codes) out.putIfAbsent(c.code, c)
        return out.values.toList()
    }

    private fun norm(s: String) = s.replace(" ", "").replace("_", "").lowercase()

    /**
     * "상황코드: 웃음, 슬픔", or a heading ("###상황코드", "[상황코드]") with the codes on the lines below:
     * one per line, bullets, or pairs like "A=평상복 B=바니걸복" / "1-무표정 2-기쁨".
     */
    private fun findNamedLists(lines: List<String>): Map<String, List<Code>> {
        val out = LinkedHashMap<String, List<Code>>()
        for ((i, line) in lines.withIndex()) {
            for (m in CODE_NAME.findAll(line)) {
                val name = m.value
                if (NOT_A_LIST_NAME.containsMatchIn(name)) continue
                if (out.keys.any { norm(it) == norm(name) }) continue
                var after = line.substring(m.range.last + 1)
                after = after.replace(Regex("""^\s*(\([^)]*\))?\s*(목록|리스트|종류|list)?\s*(\([^)]*\))?\s*[\])】>」』*#]*\s*"""), "")
                val rest: String = when {
                    after.isEmpty() -> ""
                    after[0] in ":：=" -> after.substring(1).trim()
                    else -> continue  // just a mention inside a sentence
                }
                if (rest.contains("http")) continue
                val codes = LinkedHashMap<String, Code>()
                if (rest.isNotEmpty()) parseCodeLine(rest).forEach { codes.putIfAbsent(it.code, it) }

                readListBody(lines, i + 1, name, codes)
                if (codes.isNotEmpty()) out[name] = codes.values.toList()
            }
        }
        return out
    }

    /** Reads the codes written on the lines below a list heading. */
    private fun readListBody(lines: List<String>, from: Int, name: String, codes: LinkedHashMap<String, Code>) {
        var j = from
        var taken = 0
        var blanks = 0
        while (j < lines.size && taken < 300) {
            val l = lines[j]
            if (l.isBlank()) {
                blanks++
                if (blanks >= 3 && (taken > 0 || codes.isNotEmpty())) break
                j++
                continue
            }
            blanks = 0
            if (l.contains("http")) break
            if (Regex("""^\s*(#|\[|【|<)""").containsMatchIn(l) && !BULLET.containsMatchIn(l)) break  // next heading
            val other = CODE_NAME.find(l)
            if (other != null && parsePairs(l.replace(BULLET, "")) == null) {
                if (norm(other.value) == norm(name)) { j++; continue }   // "상황코드(일반코드)" sub-heading
                if (other.range.first <= 3) break                          // the next list starts
            }
            val parsed = parseCodeLine(l.replace(BULLET, ""))
            if (parsed.isEmpty()) break
            parsed.forEach { codes.putIfAbsent(it.code, it) }
            taken++
            j++
        }
    }

    /** One line of a code list → its codes. */
    private fun parseCodeLine(raw: String): List<Code> = parsePairs(raw) ?: parseLoose(raw)

    // "01 기본", "A1 웃음" — a short code, a space, then what it means.
    private val SPACE_PAIR = Regex("""^([0-9]{1,3}|[A-Za-z][A-Za-z0-9_]{0,7})\s+(\S.{0,30})$""")
    private val NAME_CODE = Regex("""^([^:：=]{1,20}?)\s*[:：=]\s*([A-Za-z0-9_\-]{1,30})$""")
    private val ASCII_CODE = Regex("""^[A-Za-z0-9_\-]{1,30}$""")

    /** Lines that are clearly "code + meaning" pairs. Returns null when the line isn't one. */
    private fun parsePairs(raw: String): List<Code>? {
        val line = raw.trim()
        if (line.isEmpty()) return null
        // "기본:0", "놀람,당황:5", "레제:REZE" — a name (may contain commas) then a plain code.
        NAME_CODE.find(line)?.let {
            val name = it.groupValues[1].trim()
            if (!ASCII_CODE.matches(name)) return listOf(Code(it.groupValues[2], name))
        }
        val keys = PAIR_KEY.findAll(line).toList()
        if (keys.size >= 2 || (keys.size == 1 && keys[0].range.first == 0 && line.length <= 60)) {
            return keys.mapIndexed { k, m ->
                val end = if (k + 1 < keys.size) keys[k + 1].range.first else line.length
                val desc = line.substring(m.range.last + 1, end).trim().trim(',', '|', '·', ' ', '"')
                val key = m.groupValues[1]
                // "레제:REZE" — the name comes first and the code after it.
                if (!ASCII_CODE.matches(key) && ASCII_CODE.matches(desc)) Code(desc, key) else Code(key, desc)
            }
        }
        SPACE_PAIR.find(line)?.let { return listOf(Code(it.groupValues[1], it.groupValues[2].trim())) }
        return null
    }

    private fun parseLoose(raw: String): List<Code> {
        val line = raw.trim()
        if (line.isEmpty()) return emptyList()
        if (line.length > 60 && !line.contains(',')) return emptyList()  // a sentence, not a list
        var parts = line.split(Regex("""[,/|、，;]"""))
        if (parts.size == 1) {
            val words = line.split(Regex("""\s+"""))
            if (words.size >= 3) parts = words
        }
        return parts.map { cleanCode(it) }.filter { it.isNotEmpty() }.map { Code(it, "") }
    }

    /** {웃음|슬픔|화남} style placeholders already list their codes. */
    private fun enumeratedCodes(ph: String): List<Code> {
        val inner = ph.trim('{', '}', '[', ']', '<', '>', '$', ' ')
        if (!Regex("""[|,]""").containsMatchIn(inner)) return emptyList()
        return inner.split('|', ',').map { cleanCode(it) }.filter { it.isNotEmpty() }.map { Code(it, "") }
    }

    /**
     * Cuts a link out of whatever surrounds it: ![](link)"대사", <img src="link">, 'link', `link`.
     * Quotes inside the path that wrap a slot (/'상황코드'.webp) are kept for templateOf to read.
     */
    fun cleanUrl(u: String): String {
        var s = u
        // Cut at a closing bracket that has no opening partner inside the link.
        var depthParen = 0; var depthSq = 0; var depthCurly = 0; var depthAngle = 0
        for ((i, ch) in s.withIndex()) {
            when (ch) {
                '(' -> depthParen++; ')' -> if (--depthParen < 0) { s = s.substring(0, i); break }
                '[' -> depthSq++; ']' -> if (--depthSq < 0) { s = s.substring(0, i); break }
                '{' -> depthCurly++; '}' -> if (--depthCurly < 0) { s = s.substring(0, i); break }
                '<' -> depthAngle++; '>' -> if (--depthAngle < 0) { s = s.substring(0, i); break }
            }
        }
        // Cut at a quote that ends the link ("…png"> or "…png"/> or 'link' followed by nothing).
        for ((i, ch) in s.withIndex()) {
            if (ch == '"' || ch == '`' || ch == '\'') {
                val rest = s.substring(i + 1)
                if (rest.isEmpty() || rest[0] in "/>),; " || !rest.any { it.isLetterOrDigit() || it == '.' }) { s = s.substring(0, i); break }
            }
        }
        while (s.isNotEmpty() && s.last() in ".,;!:*") s = s.dropLast(1)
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
        return Pct.decode(url.substringBefore('?').substringAfterLast('/').substringBeforeLast('.'))
    }

    private fun cleanCode(s: String): String {
        var t = s.trim().trim('"', '\'', '`', '[', ']', '{', '}', '<', '>', '(', ')', '.', ' ')
        // "smile(웃을 때)", "smile - 웃음", "smile: 웃음", "smile = 웃음" → "smile"
        t = t.split(Regex("""\s*[(（:：=]\s*|\s+[-–—]\s+""")).first().trim()
        return if (t.length in 1..30 && !t.contains(' ')) t else ""
    }
}

/** Percent-encoding helpers that work the same on Android and in plain JVM tests. */
object Pct {
    fun decode(s: String): String {
        if (!s.contains('%')) return s
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val v = s.substring(i + 1, i + 3).toIntOrNull(16)
                if (v != null) { out.write(v); i += 3; continue }
            }
            out.write(c.toString().toByteArray(Charsets.UTF_8))
            i++
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    fun encode(s: String): String {
        val sb = StringBuilder()
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val ch = (b.toInt() and 0xff).toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch in "-_.~") sb.append(ch)
            else sb.append("%%%02X".format(b.toInt() and 0xff))
        }
        return sb.toString()
    }
}
