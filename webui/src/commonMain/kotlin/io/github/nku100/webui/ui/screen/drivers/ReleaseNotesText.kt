package io.github.nku100.webui.ui.screen.drivers

import io.github.nku100.webui.data.DriverSources

internal const val RELEASE_SUMMARY_MAX_CHARS = 280
private const val RELEASE_URL_MAX_CHARS = 2048
private val alertMarker = Regex("\\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]", RegexOption.IGNORE_CASE)

internal data class ReleaseSummaryResult(val text: String, val isTruncated: Boolean)

internal fun releaseSummary(text: String): String = releaseSummaryResult(text).text

internal fun releaseSummaryResult(text: String): ReleaseSummaryResult {
    val output = StringBuilder(RELEASE_SUMMARY_MAX_CHARS)
    var index = 0
    var lineStart = true
    var pendingSpace = false
    var hiddenTag: String? = null
    var truncated = false

    fun add(value: String) {
        for (character in value) {
            if (character.isWhitespace()) {
                pendingSpace = output.isNotEmpty()
                continue
            }
            val width = if (character.code in 0xD800..0xDBFF) 2 else 1
            val spaceWidth = if (pendingSpace && output.isNotEmpty()) 1 else 0
            if (output.length + spaceWidth + width > RELEASE_SUMMARY_MAX_CHARS) {
                truncated = true
                return
            }
            if (pendingSpace && output.isNotEmpty() && output.length < RELEASE_SUMMARY_MAX_CHARS) output.append(' ')
            pendingSpace = false
            output.append(character)
        }
    }

    while (index < text.length && !truncated) {
        var character = text[index]
        if (character == '\n' || character == '\r') {
            lineStart = true
            pendingSpace = output.isNotEmpty()
            index++
            continue
        }
        if (lineStart) {
            var cursor = index
            while (cursor < text.length && text[cursor].isWhitespace() && text[cursor] != '\n' && text[cursor] != '\r') cursor++
            var labelEnd = -1
            if (text.getOrNull(cursor) == '[') {
                var probe = cursor + 1
                val maxLabelEnd = minOf(text.length, cursor + 513)
                while (probe < maxLabelEnd && text[probe] != ']' && text[probe] != '\n' && text[probe] != '\r') probe++
                if (probe < maxLabelEnd && text[probe] == ']') labelEnd = probe
            }
            val targetStart = if (labelEnd > cursor + 1 && text.getOrNull(labelEnd + 1) == ':') {
                var target = labelEnd + 2
                while (target < text.length && text[target].isWhitespace() && text[target] != '\n' && text[target] != '\r') target++
                target
            } else -1
            if (targetStart >= 0 && targetStart < text.length && text[targetStart] != '\n' && text[targetStart] != '\r') {
                val definitionEnd = text.indexOf('\n', targetStart).let { if (it < 0) text.length else it }
                index = definitionEnd
                lineStart = true
                pendingSpace = output.isNotEmpty()
                continue
            }
            val markerEnd = when {
                cursor < text.length && text[cursor] in "-+*" && text.getOrNull(cursor + 1)?.isWhitespace() == true -> cursor + 2
                cursor < text.length && text[cursor] == '>' -> cursor + 1
                else -> {
                    var digitEnd = cursor
                    while (digitEnd < text.length && text[digitEnd].isDigit()) digitEnd++
                    if (digitEnd > cursor && text.getOrNull(digitEnd) in listOf('.', ')') && text.getOrNull(digitEnd + 1)?.isWhitespace() == true) digitEnd + 2
                    else if (text.startsWith("[ ]", cursor, ignoreCase = true) || text.startsWith("[x]", cursor, ignoreCase = true)) cursor + 3
                    else cursor
                }
            }
            if (markerEnd != cursor) {
                index = markerEnd
                while (index < text.length && text[index].isWhitespace() && text[index] != '\n' && text[index] != '\r') index++
                lineStart = false
                continue
            } else if (cursor != index) index = cursor
            lineStart = false
            if (index >= text.length) break
            character = text[index]
        }

        if (character == '<') {
            val tagEnd = text.indexOf('>', index + 1)
            if (tagEnd >= 0) {
                val raw = text.substring(index + 1, tagEnd).trim()
                val closing = raw.startsWith('/')
                val tag = raw.trimStart('/').takeWhile { it.isLetterOrDigit() }.lowercase()
                if (tag == "script" || tag == "style") {
                    if (closing) {
                        if (hiddenTag == tag) hiddenTag = null
                    } else if (hiddenTag == null) {
                        hiddenTag = tag
                        val closeAt = text.indexOf("</$tag", tagEnd + 1, ignoreCase = true)
                        if (closeAt >= 0) {
                            val closeEnd = text.indexOf('>', closeAt + tag.length + 2)
                            index = if (closeEnd >= 0) closeEnd + 1 else text.length
                            hiddenTag = null
                            continue
                        }
                    }
                } else if (hiddenTag == null && tag == "img") {
                    val altStart = raw.indexOf("alt", ignoreCase = true)
                    if (altStart >= 0) {
                        val equals = raw.indexOf('=', altStart + 3)
                        val quote = raw.getOrNull(equals + 1)
                        if (equals >= 0 && quote in listOf('\"', '\'')) {
                            val altEnd = raw.indexOf(quote!!, equals + 2)
                            if (altEnd > equals + 1) add(raw.substring(equals + 2, altEnd))
                        }
                    }
                } else if (hiddenTag == null) {
                    pendingSpace = output.isNotEmpty()
                }
                index = tagEnd + 1
                continue
            }
        }
        if (hiddenTag != null) {
            index++
            continue
        }

        if (character == '[' && text.getOrNull(index + 1) == '!') {
            val marker = alertMarker.matchAt(text, index)
            if (marker != null) {
                add(marker.groupValues[1])
                index = marker.range.last + 1
                continue
            }
        }
        val image = text.startsWith("![", index)
        val labelStart = index + if (image) 2 else 1
        if ((image || character == '[') && labelStart <= text.length) {
            val labelEnd = text.indexOf(']', labelStart)
            if (labelEnd >= labelStart) {
                val afterLabel = labelEnd + 1
                if (text.getOrNull(afterLabel) == '(') {
                    val targetEnd = text.indexOf(')', afterLabel + 1)
                    if (targetEnd >= 0) {
                        add(text.substring(labelStart, labelEnd))
                        index = targetEnd + 1
                        continue
                    }
                }
                if (text.getOrNull(afterLabel) == '[') {
                    val targetEnd = text.indexOf(']', afterLabel + 1)
                    if (targetEnd >= 0) {
                        add(text.substring(labelStart, labelEnd))
                        index = targetEnd + 1
                        continue
                    }
                }
            }
        }

        if (character == '&') {
            val entityEnd = text.indexOf(';', index + 1).takeIf { it in (index + 2)..(index + 10) }
            if (entityEnd != null) {
                val entity = text.substring(index + 1, entityEnd)
                val decoded = when (entity) {
                    "amp" -> "&"
                    "lt" -> "<"
                    "gt" -> ">"
                    "quot" -> "\""
                    "apos", "#39" -> "'"
                    else -> if (entity.startsWith("#")) {
                        val hexadecimal = entity.startsWith("#x", ignoreCase = true)
                        entity.substring(if (hexadecimal) 2 else 1).toIntOrNull(if (hexadecimal) 16 else 10)?.let(::codePointString)
                    } else null
                }
                if (decoded != null) {
                    add(decoded)
                    index = entityEnd + 1
                    continue
                }
            }
        }

        val literal = when (character) {
            '_' -> text.getOrNull(index - 1)?.isLetterOrDigit() == true && text.getOrNull(index + 1)?.isLetterOrDigit() == true
            '#' -> text.getOrNull(index + 1)?.isDigit() == true
            else -> false
        }
        if (!literal && character in "`*_~#>|") {
            index++
            continue
        }
        if (character == '\\' && index + 1 < text.length) {
            add(text[index + 1].toString())
            index += 2
            continue
        }
        add(character.toString())
        index++
    }
    val summary = output.toString().trimEnd()
    return ReleaseSummaryResult(summary, truncated)
}

internal fun resolveReleaseNotesLink(link: String, repository: String, tag: String): String? {
    val raw = link.trim()
    if (raw.isEmpty() || raw.length > RELEASE_URL_MAX_CHARS || raw.any { it <= ' ' || it == '\\' }) return null
    val absolute = when {
        Regex("(?i)^https?://").containsMatchIn(raw) -> raw
        Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(raw) -> return null
        raw.startsWith("//") -> "https:$raw"
        raw.startsWith('#') -> return null
        DriverSources.normalize(repository) != repository -> return null
        else -> "https://github.com/$repository/${releaseNotesPath(raw, tag) ?: return null}"
    }
    return safeReleaseUrl(absolute)
}

private fun releaseNotesPath(link: String, tag: String): String? {
    val path = link.substringBefore('?').substringBefore('#')
    val suffix = link.substring(path.length)
    if (path == "/") return suffix

    // From /releases/tag/<tag>, ../../blob/main/... explicitly targets another ref.
    val fromRelease = path.startsWith("../../")
    val target = if (fromRelease) path.removePrefix("../../") else path.removePrefix("/")
    val route = if (fromRelease || path.startsWith('/')) target.substringBefore('/') else null
    val protectedSegments = when (route) {
        "blob", "tree", "raw" -> 2 // Keep both the route and its ref.
        "issues", "pull", "pulls", "releases", "commit", "commits", "compare",
        "discussions", "actions", "wiki", "tags", "branches" -> 1
        else -> 0
    }
    if (fromRelease && protectedSegments == 0) return null

    val segments = mutableListOf<String>()
    for (part in target.split('/')) {
        // Browsers also treat percent-encoded dots as navigation, even in mixed forms.
        when (part.replace("%2e", ".", ignoreCase = true)) {
            "", "." -> if (segments.size < protectedSegments) return null
            ".." -> {
                if (segments.size <= protectedSegments) return null
                segments.removeAt(segments.lastIndex)
            }
            else -> segments += part
        }
    }
    if (segments.isEmpty() || segments.size < protectedSegments) return null
    if ((route == "blob" || route == "raw") && segments.size == protectedSegments) return null
    val normalized = segments.joinToString("/") + suffix
    if (protectedSegments > 0) return normalized
    if (tag.isBlank() || tag == "." || tag == "..") return null
    return "blob/${encodeReleasePathPart(tag)}/$normalized"
}

internal fun releaseNotesTextFallback(markdown: String): String = markdown
    .replace(Regex("(?is)<script\\b[^>]*>.*?</script\\s*>"), "")
    .replace(Regex("(?is)<style\\b[^>]*>.*?</style\\s*>"), "")
    .replace(Regex("(?is)<img\\b[^>]*alt\\s*=\\s*(['\"])(.*?)\\1[^>]*>"), "$2 ")
    .replace(Regex("(?is)<img\\b[^>]*>"), "")
    .replace(Regex("!?\\[([^]]*)]\\(([^)]*)\\)"), "$1")
    .replace(Regex("!?\\[([^]]*)]\\s*\\[([^]]*)]"), "$1")
    .replace(Regex("(?i)<br\\s*/?>|</p\\s*>"), "\n")
    .replace(Regex("(?s)<[^>]*>"), "")
    .replace(Regex("[\\t\\r ]+"), " ")
    .trim()

internal fun markdownReferenceDefinitions(markdown: String): String =
    Regex("(?m)^[ \\t]{0,3}\\[[^]\\r\\n]+]:[ \\t]*\\S[^\\r\\n]*$")
        .findAll(markdown).joinToString("\n\n") { it.value }

internal fun safeReleaseUrl(url: String): String? {
    val value = url.trim()
    if (value.length > RELEASE_URL_MAX_CHARS || value.any { it <= ' ' || it == '\\' }) return null
    val match = Regex("(?i)^(https?)://([^/?#]+)(?:[/?#].*)?$").matchEntire(value) ?: return null
    val authority = match.groupValues[2]
    if ('@' in authority || authority.startsWith('.') || authority.endsWith('.')) return null
    val ipv6 = Regex("^\\[([A-Fa-f0-9:.]+)](?::([0-9]{1,5}))?$").matchEntire(authority)
    val hostAndPort = ipv6 ?: Regex("^([A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?)(?::([0-9]{1,5}))?$").matchEntire(authority) ?: return null
    val host = hostAndPort.groupValues[1]
    if (ipv6 == null && (host.contains("..") || host.split('.').any { it.startsWith('-') || it.endsWith('-') })) return null
    hostAndPort.groupValues[2].takeIf(String::isNotEmpty)?.toIntOrNull()?.let { if (it !in 1..65535) return null }
    return value.replace("'", "%27")
}

private fun codePointString(codePoint: Int): String? {
    if (codePoint !in 0..0x10FFFF || codePoint in 0xD800..0xDFFF) return null
    if (codePoint <= 0xFFFF) return codePoint.toChar().toString()
    val adjusted = codePoint - 0x10000
    return buildString {
        append((0xD800 + (adjusted shr 10)).toChar())
        append((0xDC00 + (adjusted and 0x3FF)).toChar())
    }
}

internal fun encodeReleasePathPart(part: String): String = buildString {
    for (byte in part.encodeToByteArray()) {
        val value = byte.toInt() and 0xff
        if (value in 0x41..0x5a || value in 0x61..0x7a || value in 0x30..0x39 || value in listOf(45, 46, 95, 126)) append(value.toChar())
        else append("%" + value.toString(16).uppercase().padStart(2, '0'))
    }
}

internal data class NotesSection(val summary: String, val body: String)
internal data class NotesBlock(val markdown: String? = null, val detailIndex: Int? = null)
internal data class NotesDocument(val blocks: List<NotesBlock>, val sections: List<NotesSection>)

// Exclude fenced code from HTML processing without building Markdown trees for
// closed sections. A closing fence may be longer than the opening one.
private fun protectCode(text: String, literalAngle: String): String {
    if ('<' !in text || ("```" !in text && "~~~" !in text)) return text
    val fence = Regex(" {0,3}(`{3,}|~{3,})(.*)")
    var open: String? = null
    return text.lineSequence().joinToString("\n") { line ->
        val marker = fence.matchEntire(line)
        val active = open
        if (marker != null) {
            val delimiter = marker.groupValues[1]
            if (active == null) open = delimiter
            else if (delimiter.startsWith(active) && marker.groupValues[2].isBlank()) open = null
        }
        if (active != null || open != null) line.replace("<", literalAngle) else line
    }
}

internal fun parseNotes(text: String): NotesDocument {
    val literalAngle = generateSequence("\uE000") { it + it }.first { it !in text }
    fun clean(value: String) = cleanHtml(value).replace(literalAngle, "<").trim()
    val source = protectCode(text, literalAngle)
        .replace(Regex("(?is)<script\\b[^>]*>.*?</script\\s*>"), "")
        .replace(Regex("(?is)<style\\b[^>]*>.*?</style\\s*>"), "")
        .replace(Regex("(?is)<img\\b[^>]*alt\\s*=\\s*(['\"])(.*?)\\1[^>]*>"), "$2 ")
        .replace(Regex("(?is)<img\\b[^>]*>"), "")
    val blocks = mutableListOf<NotesBlock>()
    val sections = mutableListOf<NotesSection>()
    var cursor = 0
    val opening = Regex("(?is)<details\\b[^>]*>")
    val tag = Regex("(?is)<details\\b[^>]*>|</details\\s*>")
    while (cursor < source.length) {
        val open = opening.find(source, cursor) ?: break
        clean(source.substring(cursor, open.range.first)).takeIf(String::isNotBlank)?.let { blocks += NotesBlock(markdown = it) }
        var depth = 1
        var scan = open.range.last + 1
        var close: MatchResult? = null
        while (depth > 0) {
            val next = tag.find(source, scan) ?: break
            if (next.value.startsWith("</", ignoreCase = true)) {
                depth--
                if (depth == 0) close = next
            } else depth++
            scan = next.range.last + 1
        }
        if (close == null) {
            cursor = open.range.first
            break
        }
        val inside = source.substring(open.range.last + 1, close.range.first)
        val summaryMatch = Regex("(?is)<summary\\b[^>]*>(.*?)</summary\\s*>").find(inside)
        val summary = summaryMatch?.groupValues?.get(1)
            ?.replace(Regex("(?i)</?(?:b|strong)>"), "**")
            ?.replace(Regex("!?\\[([^]]*)]\\([^)]+\\)"), "$1")
            ?.let(::clean).orEmpty()
        val body = clean(if (summaryMatch == null) inside else inside.removeRange(summaryMatch.range))
        val index = sections.size
        sections += NotesSection(summary, body)
        blocks += NotesBlock(detailIndex = index)
        cursor = close.range.last + 1
    }
    clean(source.substring(cursor)).takeIf(String::isNotBlank)?.let { blocks += NotesBlock(markdown = it) }
    val referenceDefinitions = markdownReferenceDefinitions(text)
    if (referenceDefinitions.isNotBlank()) {
        for (index in blocks.indices) blocks[index] = blocks[index].copy(markdown = blocks[index].markdown?.let { "$it\n\n$referenceDefinitions" })
        for (index in sections.indices) sections[index] = sections[index].copy(body = "${sections[index].body}\n\n$referenceDefinitions")
    }
    return NotesDocument(blocks, sections)
}

private fun cleanHtml(text: String): String = text
    .replace(Regex("(?is)<(?:iframe|object|embed)\\b[^>]*>.*?</(?:iframe|object|embed)\\s*>"), "")
    .replace(Regex("(?i)<br\\s*/?>|</p\\s*>|</div\\s*>|</li\\s*>"), "\n")
    .replace(Regex("(?s)<[^>]*>"), "")
