package com.personal.videosaver.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Unified parser that routes pasted Douyin and Xiaohongshu share content. */
object ShareParser {
    sealed interface ShareInput {
        val raw: String
        val platform: SourcePlatform
    }

    data class NormalizedUrl(
        override val raw: String,
        val url: String,
        override val platform: SourcePlatform,
    ) : ShareInput

    data class NormalizedId(
        override val raw: String,
        val id: String,
        override val platform: SourcePlatform,
    ) : ShareInput

    data class Invalid(
        override val raw: String,
        val message: String,
        override val platform: SourcePlatform = SourcePlatform.DOUYIN,
    ) : ShareInput

    private val urlRegex = Regex("""https?://[^\s<>"']+""")
    private val bareHostRegex = Regex(
        """(?i)(?<![@\w.-])(?:(?:[a-z0-9-]+\.)*(?:douyin\.com|iesdouyin\.com|xiaohongshu\.com|xhslink\.com|xhslink\.cn|rednote\.com))/[^\s<>"']+""",
    )
    private val xhsIdRegex = Regex("""^[0-9a-fA-F]{24}$""")
    private val douyinIdRegex = Regex("""^\d{10,}$""")
    private val xhsHostRegex = Regex("""(?i)(^|\.)(xiaohongshu\.com|xhslink\.com|xhslink\.cn|rednote\.com)$""")
    private val douyinHostRegex = Regex("""(?i)(^|\.)(douyin\.com|iesdouyin\.com)$""")
    private val trailingPunctuation = charArrayOf(
        '，', '。', '；', '！', '？', '、', '）', '】', '》', '”', '’',
        '.', ',', ';', '!', '?', ')', ']', '}',
    )

    fun parseInputs(text: String): List<ShareInput> {
        val results = mutableListOf<ShareInput>()
        val seen = mutableSetOf<String>()

        fun add(input: ShareInput) {
            val key = when (input) {
                is NormalizedUrl -> "${input.platform.name}:url:${input.url.lowercase()}"
                is NormalizedId -> "${input.platform.name}:id:${input.id.lowercase()}"
                is Invalid -> "invalid:${input.platform.name}:${input.raw.lowercase()}"
            }
            if (seen.add(key)) results += input
        }

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val urls = extractUrls(line)
            if (urls.isNotEmpty()) {
                for (url in urls) {
                    add(parseUrl(url))
                }
                continue
            }

            val trimmed = line.trim()
            when {
                xhsIdRegex.matches(trimmed) && trimmed.any { it.lowercaseChar() in 'a'..'f' } ->
                    add(NormalizedId(trimmed, trimmed.lowercase(), SourcePlatform.XIAOHONGSHU))
                douyinIdRegex.matches(trimmed) ->
                    add(NormalizedId(trimmed, trimmed, SourcePlatform.DOUYIN))
                xhsIdRegex.matches(trimmed) ->
                    add(NormalizedId(trimmed, trimmed.lowercase(), SourcePlatform.XIAOHONGSHU))
                line.contains("小红书") -> add(
                    Invalid(line, "没有找到小红书分享链接或笔记 ID", SourcePlatform.XIAOHONGSHU),
                )
                line.contains("抖音") -> add(
                    Invalid(line, "没有找到抖音分享链接或视频 ID", SourcePlatform.DOUYIN),
                )
                else -> add(Invalid(line, "没有找到抖音或小红书分享链接或作品 ID"))
            }
        }
        return results
    }

    private fun extractUrls(line: String): List<String> {
        val matches = mutableListOf<String>()
        urlRegex.findAll(line).forEach { matches += it.value }
        if (matches.isEmpty()) {
            bareHostRegex.findAll(line).forEach { matches += it.value }
        }
        return matches.map(::cleanUrlToken).filter { it.isNotBlank() }
    }

    private fun cleanUrlToken(raw: String): String {
        val trimmed = raw.trim().trim('"', '\'', '<', '>')
        val asciiEnd = trimmed.indexOfFirst { it.code > 127 }
        var end = if (asciiEnd >= 0) asciiEnd else trimmed.length
        while (end > 0 && trimmed[end - 1] in trailingPunctuation) end--
        return trimmed.substring(0, end).trimEnd('.', ',', ';', '!', '?', ')', ']', '}')
    }

    private fun parseUrl(raw: String): ShareInput {
        val withScheme = if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) {
            raw
        } else {
            "https://$raw"
        }
        val url = withScheme.toHttpUrlOrNull()
            ?: return Invalid(raw, "链接格式不正确")
        val host = url.host.lowercase()
        return when {
            xhsHostRegex.containsMatchIn(host) -> {
                when (val parsed = XiaohongshuParser.parseInputs(raw).firstOrNull()) {
                    is XiaohongshuParser.NormalizedUrl -> NormalizedUrl(
                        parsed.raw,
                        parsed.url,
                        SourcePlatform.XIAOHONGSHU,
                    )
                    is XiaohongshuParser.NormalizedId -> NormalizedId(
                        parsed.raw,
                        parsed.id,
                        SourcePlatform.XIAOHONGSHU,
                    )
                    is XiaohongshuParser.Invalid -> Invalid(
                        parsed.raw,
                        parsed.message,
                        SourcePlatform.XIAOHONGSHU,
                    )
                    null -> Invalid(raw, "无法识别这条小红书链接", SourcePlatform.XIAOHONGSHU)
                }
            }
            douyinHostRegex.containsMatchIn(host) -> {
                when (val parsed = DouyinParser.parseInputs(raw).firstOrNull()) {
                    is DouyinParser.NormalizedUrl -> NormalizedUrl(
                        parsed.raw,
                        parsed.url,
                        SourcePlatform.DOUYIN,
                    )
                    is DouyinParser.NormalizedId -> NormalizedId(
                        parsed.raw,
                        parsed.id,
                        SourcePlatform.DOUYIN,
                    )
                    is DouyinParser.Invalid -> Invalid(
                        parsed.raw,
                        parsed.message,
                        SourcePlatform.DOUYIN,
                    )
                    null -> Invalid(raw, "无法识别这条抖音链接", SourcePlatform.DOUYIN)
                }
            }
            else -> Invalid(raw, "只支持抖音或小红书分享链接")
        }
    }
}
