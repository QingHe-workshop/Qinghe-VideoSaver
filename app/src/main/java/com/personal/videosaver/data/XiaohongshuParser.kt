package com.personal.videosaver.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

/** Pure parsing helpers for Xiaohongshu share links and SSR note data. */
object XiaohongshuParser {
    sealed interface ParsedInput {
        val raw: String
    }

    data class NormalizedUrl(override val raw: String, val url: String) : ParsedInput
    data class NormalizedId(override val raw: String, val id: String) : ParsedInput
    data class Invalid(override val raw: String, val message: String) : ParsedInput

    private val urlRegex = Regex("""https?://[^\s<>"']+""")
    private val bareHostRegex = Regex(
        """(?i)(?<![@\w.-])(?:(?:[a-z0-9-]+\.)*(?:xiaohongshu\.com|xhslink\.com|xhslink\.cn|rednote\.com))/[^\s<>"']+""",
    )
    private val noteIdRegex = Regex("""^[0-9a-fA-F]{24}$""")
    private val trailingPunctuation = charArrayOf(
        '，', '。', '；', '！', '？', '、', '）', '】', '》', '”', '’',
        '.', ',', ';', '!', '?', ')', ']', '}',
    )

    private const val MAX_STATE_DEPTH = 10

    fun isAllowedHost(host: String): Boolean {
        val clean = host.trim().trimEnd('.').lowercase()
        return clean == "xiaohongshu.com" || clean.endsWith(".xiaohongshu.com") ||
            clean == "xhslink.com" || clean.endsWith(".xhslink.com") ||
            clean == "xhslink.cn" || clean.endsWith(".xhslink.cn") ||
            clean == "rednote.com" || clean.endsWith(".rednote.com")
    }

    fun isShortLinkHost(host: String): Boolean {
        val clean = host.trim().trimEnd('.').lowercase()
        return clean == "xhslink.com" || clean.endsWith(".xhslink.com") ||
            clean == "xhslink.cn" || clean.endsWith(".xhslink.cn")
    }

    fun looksLikeXiaohongshuInput(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("xiaohongshu.com") ||
            lower.contains("xhslink.com") ||
            lower.contains("xhslink.cn") ||
            lower.contains("rednote.com") ||
            text.trim().matches(noteIdRegex) ||
            text.contains("小红书")
    }

    fun parseInputs(text: String): List<ParsedInput> {
        val results = mutableListOf<ParsedInput>()
        val seen = mutableSetOf<String>()

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val urls = extractUrls(line)
            if (urls.isNotEmpty()) {
                for (url in urls) {
                    val parsed = parseUrl(url)
                    val key = when (parsed) {
                        is NormalizedUrl -> "url:${parsed.url.lowercase()}"
                        is NormalizedId -> "id:${parsed.id.lowercase()}"
                        is Invalid -> "invalid:${parsed.raw.lowercase()}"
                    }
                    if (seen.add(key)) results += parsed
                }
                continue
            }

            when {
                line.matches(noteIdRegex) -> {
                    val id = line.lowercase()
                    if (seen.add("id:$id")) results += NormalizedId(line, id)
                }
                line.contains("小红书") -> {
                    if (seen.add("invalid:${line.lowercase()}")) {
                        results += Invalid(line, "没有找到小红书分享链接或笔记 ID")
                    }
                }
            }
        }
        return results
    }

    fun extractUrls(line: String): List<String> {
        val matches = mutableListOf<String>()
        urlRegex.findAll(line).forEach { matches += it.value }
        if (matches.isEmpty()) {
            bareHostRegex.findAll(line).forEach { matches += it.value }
        }
        return matches.map(::cleanUrlToken).filter { it.isNotBlank() }
    }

    fun cleanUrlToken(raw: String): String {
        val trimmed = raw.trim().trim('"', '\'', '<', '>')
        val asciiEnd = trimmed.indexOfFirst { it.code > 127 }
        var end = if (asciiEnd >= 0) asciiEnd else trimmed.length
        while (end > 0 && trimmed[end - 1] in trailingPunctuation) end--
        return trimmed.substring(0, end).trimEnd('.', ',', ';', '!', '?', ')', ']', '}')
    }

    private fun parseUrl(raw: String): ParsedInput {
        val candidate = when {
            raw.startsWith("https://", ignoreCase = true) ||
                raw.startsWith("http://", ignoreCase = true) -> raw
            else -> "https://$raw"
        }
        val parsed = candidate.toHttpUrlOrNull()
            ?: return Invalid(raw, "链接格式不正确")
        if (!isAllowedHost(parsed.host)) {
            return Invalid(raw, "只支持小红书分享链接")
        }
        val httpsUrl = if (parsed.isHttps) parsed else parsed.newBuilder().scheme("https").build()
        return NormalizedUrl(raw, httpsUrl.toString())
    }

    fun noteIdFromUrl(url: HttpUrl): String? {
        val segments = url.pathSegments
        for (i in 0 until segments.size - 1) {
            val segment = segments[i]
            if ((segment == "explore" || segment == "discovery" || segment == "note") &&
                i + 1 < segments.size
            ) {
                val next = segments[i + 1]
                if (next.matches(noteIdRegex)) return next
            }
        }
        if (url.pathSegments.lastOrNull() == "item") return null
        segments.firstOrNull { it.matches(noteIdRegex) }?.let { return it }
        val queryKeys = listOf("noteId", "note_id", "id")
        for (key in queryKeys) {
            val value = url.queryParameter(key)?.trim().orEmpty()
            if (value.matches(noteIdRegex)) return value
        }
        return null
    }

    fun extractInitialState(html: String): JSONObject {
        val assignment = Regex("""__INITIAL_STATE__\s*=\s*\{""").find(html)
        val start = if (assignment != null) {
            assignment.range.last
        } else {
            val marker = html.indexOf("__INITIAL_STATE__")
            if (marker < 0) {
                throw UserFacingException("小红书页面里没有找到笔记数据，可能已失效或需要登录")
            }
            val equals = html.indexOf('=', marker)
            if (equals < 0) {
                throw UserFacingException("小红书页面数据结构发生变化，暂时无法解析")
            }
            html.indexOf('{', equals).takeIf { it >= 0 }
                ?: throw UserFacingException("小红书页面数据结构发生变化，暂时无法解析")
        }
        val raw = extractBalancedObject(html, start)
            ?: throw UserFacingException("小红书页面数据不完整，请稍后重试")
        val sanitized = sanitizeJsObject(raw)
        return try {
            JSONObject(sanitized)
        } catch (e: Exception) {
            throw UserFacingException("小红书页面数据格式变化，暂时无法解析", e)
        }
    }

    fun extractBalancedObject(text: String, startIndex: Int): String? {
        if (startIndex !in text.indices || text[startIndex] != '{') return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in startIndex until text.length) {
            val c = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return text.substring(startIndex, i + 1)
                }
            }
        }
        return null
    }

    internal fun sanitizeJsObject(raw: String): String {
        val out = StringBuilder(raw.length)
        var i = 0
        var inString = false
        var escaped = false
        while (i < raw.length) {
            val c = raw[i]
            if (inString) {
                out.append(c)
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                i++
                continue
            }
            if (c == '"') {
                inString = true
                out.append(c)
                i++
                continue
            }
            if (raw.startsWith("undefined", i) &&
                isTokenBoundary(raw, i - 1) &&
                isTokenBoundary(raw, i + "undefined".length)
            ) {
                out.append("null")
                i += "undefined".length
                continue
            }
            if (raw.startsWith("NaN", i) &&
                isTokenBoundary(raw, i - 1) &&
                isTokenBoundary(raw, i + "NaN".length)
            ) {
                out.append("null")
                i += "NaN".length
                continue
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    private fun isTokenBoundary(text: String, index: Int): Boolean {
        if (index !in text.indices) return true
        val c = text[index]
        return !(c.isLetterOrDigit() || c == '_' || c == '$')
    }

    fun parsePostInfo(initialState: JSONObject, requestedId: String? = null): PostInfo {
        val targetId = requestedId?.trim()?.takeIf { it.isNotEmpty() }
        val note = findNoteObject(initialState, targetId)
            ?: throw UserFacingException("小红书页面里没有找到笔记数据，可能已失效或设为私密")

        val noteId = targetId
            ?: firstNonBlank(
                stringValue(note, "noteId"),
                stringValue(note, "note_id"),
                stringValue(note, "id"),
            )
            ?: throw UserFacingException("小红书笔记数据不完整，暂时无法解析")

        val desc = stringValue(note, "desc").orEmpty()
        val rawTitle = stringValue(note, "title").orEmpty()
        val title = rawTitle.trim().ifBlank {
            desc.replace(Regex("""\s+"""), " ").trim().take(120).ifBlank { "小红书作品" }
        }
        val author = extractAuthor(note)
        val images = extractImages(note)
        val sources = extractVideoSources(note)
        val type = firstNonBlank(stringValue(note, "type"), stringValue(note, "noteType"))
        val declaresVideo = type.equals("video", ignoreCase = true) ||
            type.equals("videoNote", ignoreCase = true)

        return when {
            declaresVideo && sources.isNotEmpty() -> VideoInfo(
                videoId = noteId,
                title = title,
                author = author,
                sources = sources,
                platform = SourcePlatform.XIAOHONGSHU,
            )
            images.isNotEmpty() -> ImagePostInfo(
                videoId = noteId,
                title = title,
                author = author,
                images = images,
                platform = SourcePlatform.XIAOHONGSHU,
            )
            sources.isNotEmpty() -> VideoInfo(
                videoId = noteId,
                title = title,
                author = author,
                sources = sources,
                platform = SourcePlatform.XIAOHONGSHU,
            )
            else -> throw UserFacingException("小红书笔记里没有可下载的图片或视频，可能已失效或访问受限")
        }
    }

    private fun findNoteObject(root: JSONObject, requestedId: String?): JSONObject? {
        val noteContainer = root.optJSONObject("note")
        val detailMap = noteContainer?.optJSONObject("noteDetailMap")
        if (detailMap != null) {
            if (requestedId != null) {
                detailMap.optJSONObject(requestedId)?.optJSONObject("note")?.let { return it }
                val keys = detailMap.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (key.equals(requestedId, ignoreCase = true)) {
                        detailMap.optJSONObject(key)?.optJSONObject("note")?.let { return it }
                    }
                }
            }
            val keys = detailMap.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                detailMap.optJSONObject(key)?.optJSONObject("note")?.let { return it }
            }
        }

        val directCandidates = mutableListOf<JSONObject>()
        collectFromItems(root.optJSONObject("data")?.optJSONArray("items"), directCandidates)
        collectFromItems(root.optJSONObject("feed")?.optJSONObject("undertakeNote")?.optJSONArray("items"), directCandidates)
        collectFromItems(root.optJSONObject("note")?.optJSONArray("items"), directCandidates)
        root.optJSONObject("noteData")?.optJSONObject("data")?.optJSONObject("noteData")?.let { directCandidates += it }
        root.optJSONObject("data")?.optJSONObject("noteData")?.let { directCandidates += it }
        root.optJSONObject("noteCard")?.let { directCandidates += it }
        root.optJSONObject("note_card")?.let { directCandidates += it }

        if (requestedId != null) {
            directCandidates.firstOrNull { cardId(it).equals(requestedId, ignoreCase = true) }?.let { return it }
        }
        directCandidates.firstOrNull()?.let { return it }

        return searchNoteRecursively(root, requestedId, 0)
    }

    private fun collectFromItems(items: JSONArray?, out: MutableList<JSONObject>) {
        if (items == null) return
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val card = item.optJSONObject("note_card")
                ?: item.optJSONObject("noteCard")
                ?: item.optJSONObject("note")
                ?: item
            out += card
        }
    }

    private fun searchNoteRecursively(node: Any?, requestedId: String?, depth: Int): JSONObject? {
        if (node == null || depth > MAX_STATE_DEPTH) return null
        if (node is JSONObject) {
            for (key in listOf("note_card", "noteCard", "note", "noteData")) {
                val child = node.optJSONObject(key) ?: continue
                if (isTargetCard(child, requestedId)) return child
            }
            if (isTargetCard(node, requestedId)) return node
            val keys = node.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                searchNoteRecursively(node.opt(key), requestedId, depth + 1)?.let { return it }
            }
        } else if (node is JSONArray) {
            for (i in 0 until node.length()) {
                searchNoteRecursively(node.opt(i), requestedId, depth + 1)?.let { return it }
            }
        }
        return null
    }

    private fun isTargetCard(obj: JSONObject, requestedId: String?): Boolean {
        if (!looksLikeNote(obj)) return false
        if (requestedId == null) return true
        val id = cardId(obj)
        return id.isNullOrBlank() || id.equals(requestedId, ignoreCase = true)
    }

    private fun looksLikeNote(obj: JSONObject): Boolean {
        val hasMediaMarker = obj.has("imageList") || obj.has("image_list") || obj.has("video")
        val hasNoteMarker = obj.has("noteId") || obj.has("note_id") || obj.has("id") ||
            obj.has("title") || obj.has("desc") || obj.optString("type").isNotBlank()
        return hasMediaMarker && hasNoteMarker
    }

    private fun cardId(obj: JSONObject): String? = firstNonBlank(
        stringValue(obj, "noteId"),
        stringValue(obj, "note_id"),
        stringValue(obj, "id"),
    )

    private fun extractAuthor(note: JSONObject): String {
        val user = note.optJSONObject("user")
        val authorObj = note.optJSONObject("author")
        return firstNonBlank(
            user?.let { stringValue(it, "nickname") },
            user?.let { stringValue(it, "nickName") },
            user?.let { stringValue(it, "name") },
            authorObj?.let { stringValue(it, "nickname") },
            authorObj?.let { stringValue(it, "nickName") },
            stringValue(note, "nickname"),
            stringValue(note, "nickName"),
        ).orEmpty().trim()
    }

    private fun extractImages(note: JSONObject): List<ImageItem> {
        val array = firstNonEmptyArray(
            note.optJSONArray("imageList"),
            note.optJSONArray("image_list"),
            note.optJSONArray("images"),
        ) ?: return emptyList()
        val images = mutableListOf<ImageItem>()
        var index = 0
        for (i in 0 until array.length()) {
            val entry = array.opt(i)
            val item = when (entry) {
                is JSONObject -> entry
                is String -> JSONObject().put("urlDefault", entry)
                else -> continue
            }
            val rawUrls = collectRawImageUrls(item)
            var fileId = firstNonBlank(
                stringValue(item, "fileId"),
                stringValue(item, "file_id"),
                stringValue(item, "imageId"),
            )
            if (fileId == null) {
                fileId = rawUrls.firstNotNullOfOrNull(::extractFileIdFromUrl)
            }

            val candidates = mutableListOf<String>()
            if (fileId != null) {
                candidates += cleanImageUrl(fileId)
                candidates += ciImageUrl(fileId)
            }
            for (raw in rawUrls) {
                val cleanedRaw = cleanRawImageUrl(raw)
                if (cleanedRaw.isNotBlank()) candidates += cleanedRaw
                normalizeRemoteUrl(raw)?.let { candidates += it }
            }
            val cleaned = candidates
                .filter { it.startsWith("https://") || it.startsWith("http://") }
                .distinct()
            if (cleaned.isEmpty()) continue

            val width = positiveInt(item, "width") ?: imageInfoFirst(item)?.let { positiveInt(it, "width") }
            val height = positiveInt(item, "height") ?: imageInfoFirst(item)?.let { positiveInt(it, "height") }
            images += ImageItem(
                index = index,
                candidates = cleaned,
                width = width,
                height = height,
            )
            index++
        }
        return images
    }

    private fun collectRawImageUrls(item: JSONObject): List<String> {
        val urls = mutableListOf<String>()
        fun add(value: String?) {
            val cleaned = value?.trim().orEmpty()
            if (cleaned.isNotEmpty()) urls += cleaned
        }
        add(stringValue(item, "urlDefault"))
        add(stringValue(item, "url_default"))
        add(stringValue(item, "urlPre"))
        add(stringValue(item, "url_pre"))
        add(stringValue(item, "urlOriginal"))
        add(stringValue(item, "url_original"))
        add(stringValue(item, "url"))
        for (key in listOf("url_list", "urlList", "backupUrls", "backup_urls")) {
            val array = item.optJSONArray(key)
            if (array != null) {
                for (i in 0 until array.length()) {
                    val value = if (array.isNull(i)) "" else array.optString(i)
                    add(value)
                }
            }
        }
        val infoList = item.optJSONArray("infoList") ?: item.optJSONArray("info_list")
        if (infoList != null) {
            // Kedou prefers the last infoList entry, then earlier ones as fallback.
            for (i in infoList.length() - 1 downTo 0) {
                val info = infoList.optJSONObject(i) ?: continue
                add(stringValue(info, "url"))
                add(stringValue(info, "urlDefault"))
                add(stringValue(info, "url_default"))
            }
        }
        return urls.distinct()
    }

    private fun imageInfoFirst(item: JSONObject): JSONObject? {
        val infoList = item.optJSONArray("infoList") ?: item.optJSONArray("info_list") ?: return null
        return if (infoList.length() > 0) infoList.optJSONObject(infoList.length() - 1) else null
    }

    private fun extractVideoSources(note: JSONObject): List<VideoSource> {
        val sources = mutableListOf<VideoSource>()
        val seen = mutableSetOf<String>()
        fun add(url: String?, field: String) {
            val normalized = normalizeRemoteUrl(url ?: return) ?: return
            if (!normalized.startsWith("https://")) return
            if (seen.add(normalized)) {
                sources += VideoSource(url = normalized, field = field, mayHaveWatermark = false)
            }
        }

        val video = note.optJSONObject("video")
            ?: note.optJSONObject("videoInfo")
            ?: note.optJSONObject("video_info")
        if (video != null) {
            val media = video.optJSONObject("media")
            val stream = media?.optJSONObject("stream") ?: video.optJSONObject("stream")
            if (stream != null) {
                val keys = listOf("h264", "h265", "av1", "h266", "h264_hd", "h265_hd", "h266_hd")
                for (key in keys) {
                    if (!stream.has(key) || stream.isNull(key)) continue
                    val streamValue = stream.opt(key)
                    if (streamValue is JSONObject) {
                        addStreamObject(streamValue, "video.media.stream.$key", ::add)
                    } else if (streamValue is JSONArray) {
                        for (i in 0 until streamValue.length()) {
                            val item = streamValue.optJSONObject(i) ?: continue
                            addStreamObject(item, "video.media.stream.$key", ::add)
                        }
                    }
                }
            }
            add(stringValue(video, "masterUrl"), "video.masterUrl")
            add(stringValue(video, "master_url"), "video.master_url")
            add(stringValue(video, "url"), "video.url")
            add(stringValue(video, "videoUrl"), "video.videoUrl")
            add(stringValue(video, "playUrl"), "video.playUrl")
        }

        val originKey = firstNonBlank(
            stringValue(note, "origin_video_key"),
            stringValue(note, "originVideoKey"),
            video?.let { stringValue(it, "origin_video_key") },
            video?.let { stringValue(it, "originVideoKey") },
            video?.optJSONObject("consumer")?.let { stringValue(it, "originVideoKey") },
            note.optJSONObject("consumer")?.let { stringValue(it, "originVideoKey") },
        )
        if (originKey != null) {
            if (originKey.startsWith("http://", true) || originKey.startsWith("https://", true)) {
                add(originKey, "origin_video_key")
            } else {
                val key = originKey.trim().trimStart('/')
                add("https://sns-video-bd.xhscdn.com/$key", "origin_video_key")
                add("https://sns-video-hw.xhscdn.com/$key", "origin_video_key")
            }
        }
        return sources
    }

    private fun addStreamObject(obj: JSONObject, field: String, add: (String?, String) -> Unit) {
        add(stringValue(obj, "masterUrl"), field)
        add(stringValue(obj, "master_url"), field)
        add(stringValue(obj, "url"), field)
        add(stringValue(obj, "videoUrl"), field)
        add(stringValue(obj, "playUrl"), field)
        for (key in listOf("backupUrls", "backup_urls")) {
            val array = obj.optJSONArray(key)
            if (array != null) {
                for (i in 0 until array.length()) {
                    add(if (array.isNull(i)) null else array.optString(i), field)
                }
            }
        }
    }

    private fun cleanImageUrl(fileId: String): String {
        val cleanId = fileId.trim().trimStart('/')
        return "https://sns-img-qc.xhscdn.com/$cleanId?imageView2/2/w/1920/format/jpg"
    }

    private fun ciImageUrl(fileId: String): String {
        val cleanId = fileId.trim().trimStart('/')
        return "https://ci.xiaohongshu.com/$cleanId?imageView2/format/jfif"
    }

    internal fun cleanRawImageUrl(raw: String): String {
        val normalized = normalizeRemoteUrl(raw) ?: return ""
        return normalized.replace(Regex("""![^?]*"""), "")
    }

    internal fun extractFileIdFromUrl(raw: String): String? {
        val normalized = normalizeRemoteUrl(raw) ?: return null
        val special = Regex("""(?:^|/)(notes_pre_post|spectrum)/([A-Za-z0-9_-]+)""").find(normalized)
        if (special != null) {
            return "${special.groupValues[1]}/${special.groupValues[2]}"
        }
        val hexPrefixed = Regex("""/[0-9a-fA-F]{32}/([^!?/#]+)""").find(normalized)
        if (hexPrefixed != null) return hexPrefixed.groupValues[1]

        val withoutQuery = normalized.substringBefore('?').substringBefore('#')
        val segment = withoutQuery.substringAfterLast('/').substringBefore('!')
        if (segment.matches(Regex("""[A-Za-z0-9_-]{16,}""")) &&
            (segment.startsWith("1040") || segment.length >= 24)
        ) {
            return segment
        }
        return null
    }

    private fun normalizeRemoteUrl(raw: String): String? {
        var value = raw.trim().trim('"', '\'')
        if (value.isBlank()) return null
        value = value.replace("\\u002F", "/", ignoreCase = true)
            .replace("\\u0026", "&", ignoreCase = true)
        when {
            value.startsWith("//") -> value = "https:$value"
            value.startsWith("http://", ignoreCase = true) -> value = "https://" + value.substring("http://".length)
        }
        if (!value.startsWith("https://", ignoreCase = true)) return null
        return value
    }

    private fun firstNonEmptyArray(vararg arrays: JSONArray?): JSONArray? =
        arrays.firstOrNull { it != null && it.length() > 0 }

    private fun stringValue(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val value = obj.optString(key, "").trim()
        return value.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
    }

    private fun positiveInt(obj: JSONObject, key: String): Int? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val value = obj.optInt(key, 0)
        return value.takeIf { it > 0 }
    }

    private fun firstNonBlank(vararg values: String?): String? =
        values.firstOrNull { !it.isNullOrBlank() }?.trim()
}
