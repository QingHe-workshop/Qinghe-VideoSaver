package com.personal.videosaver.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Resolves Xiaohongshu share links and reads the public note page's SSR state. */
class XiaohongshuRepository(
    private val client: OkHttpClient,
    private val tracker: ActiveCallTracker,
) {
    private val noRedirectClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private data class Target(
        val id: String?,
        val urls: List<HttpUrl>,
        val prefetchedHtml: String? = null,
    )

    suspend fun fetchPost(parsed: XiaohongshuParser.ParsedInput): PostInfo {
        val target = try {
            resolveTarget(parsed)
        } catch (e: IOException) {
            throw mapNetworkError(e)
        }

        var lastError: UserFacingException? = null
        if (!target.prefetchedHtml.isNullOrBlank()) {
            try {
                val state = XiaohongshuParser.extractInitialState(target.prefetchedHtml)
                return XiaohongshuParser.parsePostInfo(state, target.id)
            } catch (e: UserFacingException) {
                lastError = e
            }
        }

        for (url in target.urls) {
            try {
                val html = fetchNoteHtml(url)
                val state = XiaohongshuParser.extractInitialState(html)
                return XiaohongshuParser.parsePostInfo(state, target.id)
            } catch (e: UserFacingException) {
                lastError = e
                val message = e.message.orEmpty()
                if (e.cause is IOException || message.contains("暂时拒绝了访问")) {
                    throw e
                }
            } catch (e: IOException) {
                throw mapNetworkError(e)
            }
        }
        throw lastError ?: UserFacingException("获取小红书笔记失败，请稍后重试")
    }

    private fun resolveTarget(parsed: XiaohongshuParser.ParsedInput): Target {
        return when (parsed) {
            is XiaohongshuParser.Invalid -> throw UserFacingException(parsed.message)
            is XiaohongshuParser.NormalizedId -> {
                val id = parsed.id.trim().lowercase()
                Target(
                    id = id,
                    urls = buildNoteUrls(
                        id = id,
                        host = DEFAULT_HOST,
                        querySource = null,
                        preferred = null,
                    ),
                )
            }
            is XiaohongshuParser.NormalizedUrl -> {
                val url = parsed.url.toHttpUrlOrNull()
                    ?: throw UserFacingException("链接格式不正确")
                if (!url.isHttps || !XiaohongshuParser.isAllowedHost(url.host)) {
                    throw UserFacingException("只支持小红书分享链接")
                }
                val directId = XiaohongshuParser.noteIdFromUrl(url)
                if (directId != null) {
                    Target(
                        id = directId,
                        urls = buildNoteUrls(
                            id = directId,
                            host = url.host,
                            querySource = url,
                            preferred = url,
                        ),
                    )
                } else if (XiaohongshuParser.isShortLinkHost(url.host)) {
                    resolveShortLink(url)
                } else {
                    throw UserFacingException("无法从这条链接识别小红书笔记，请使用笔记分享链接")
                }
            }
        }
    }

    private fun resolveShortLink(initialUrl: HttpUrl): Target {
        var current = initialUrl
        var redirects = 0
        while (true) {
            var nextUrl: HttpUrl? = null
            val request = Request.Builder()
                .url(current)
                .headers(pageHeaders())
                .build()
            val response = tracker.execute(noRedirectClient, request)
            response.use { result ->
                val code = result.code
                val location = result.header("Location")
                if (code in 300..399 && !location.isNullOrBlank()) {
                    if (redirects >= MAX_REDIRECTS) {
                        throw UserFacingException("短链接跳转次数过多，已停止访问")
                    }
                    val next = current.resolve(location.trim())
                        ?: throw UserFacingException("短链接跳转地址无效")
                    if (!next.isHttps || !XiaohongshuParser.isAllowedHost(next.host)) {
                        throw UserFacingException("短链接跳转到了非小红书地址，已停止访问")
                    }
                    redirects++
                    nextUrl = mergeXsecParams(next, initialUrl)
                    return@use
                }
                if (code == 200) {
                    val html = readHtml(result)
                    val id = XiaohongshuParser.noteIdFromUrl(current)
                    val urls = if (id != null) {
                        buildNoteUrls(
                            id = id,
                            host = current.host,
                            querySource = current,
                            preferred = current,
                        )
                    } else {
                        listOf(current)
                    }
                    return Target(id = id, urls = urls, prefetchedHtml = html)
                }
                throw httpError(code)
            }
            current = nextUrl ?: throw UserFacingException("短链接跳转信息不完整")
        }
    }

    private fun buildNoteUrls(
        id: String,
        host: String,
        querySource: HttpUrl?,
        preferred: HttpUrl?,
    ): List<HttpUrl> {
        val targetHost = host.takeIf { XiaohongshuParser.isAllowedHost(it) && !XiaohongshuParser.isShortLinkHost(it) }
            ?: DEFAULT_HOST
        val base = querySource ?: preferred ?: "https://$targetHost".toHttpUrlOrNull()!!
        val builderBase = base.newBuilder().scheme("https").host(targetHost)
        val explore = builderBase.encodedPath("/explore/$id").build()
        val discovery = builderBase.encodedPath("/discovery/item/$id").build()
        val result = mutableListOf<HttpUrl>()
        if (preferred != null && isNotePage(preferred, id)) result += preferred
        result += explore
        result += discovery
        return result.distinctBy { it.toString() }
    }

    private fun isNotePage(url: HttpUrl, id: String): Boolean {
        val segments = url.pathSegments
        val index = segments.indexOf(id)
        if (index <= 0) return false
        val previous = segments[index - 1]
        return previous == "explore" || previous == "discovery" || previous == "note"
    }

    private fun mergeXsecParams(target: HttpUrl, original: HttpUrl): HttpUrl {
        if (target.queryParameter("xsec_token") != null) return target
        val token = original.queryParameter("xsec_token") ?: return target
        val builder = target.newBuilder().setQueryParameter("xsec_token", token)
        original.queryParameter("xsec_source")?.let {
            builder.setQueryParameter("xsec_source", it)
        }
        return builder.build()
    }

    private fun pageHeaders(): okhttp3.Headers = okhttp3.Headers.Builder()
        .add("User-Agent", USER_AGENT)
        .add("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .add("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
        .add("Referer", REFERER)
        .add("Connection", "keep-alive")
        .build()

    private fun fetchNoteHtml(url: HttpUrl): String {
        val request = Request.Builder()
            .url(url)
            .headers(pageHeaders())
            .build()
        val response = tracker.execute(client, request)
        response.use { result ->
            if (result.code != 200) throw httpError(result.code)
            val finalUrl = result.request.url
            val path = finalUrl.encodedPath.lowercase()
            if (finalUrl.host.contains("passport", ignoreCase = true) ||
                path.contains("login", ignoreCase = true)
            ) {
                throw UserFacingException("小红书返回了登录页面，暂时无法解析这条笔记")
            }
            return readHtml(result)
        }
    }

    private fun readHtml(response: Response): String {
        val body = response.body ?: throw UserFacingException("小红书页面内容为空，请稍后重试")
        if (body.contentLength() > MAX_SHARE_PAGE_BYTES) {
            throw UserFacingException("小红书页面内容过大，暂时无法解析")
        }
        try {
            val source = body.source()
            source.request(MAX_SHARE_PAGE_BYTES + 1)
            if (source.buffer.size > MAX_SHARE_PAGE_BYTES) {
                throw UserFacingException("小红书页面内容过大，暂时无法解析")
            }
            val html = source.readUtf8()
            if (html.isBlank()) throw UserFacingException("小红书页面内容为空，请稍后重试")
            return html
        } catch (e: IOException) {
            throw mapNetworkError(e)
        }
    }

    private fun httpError(code: Int): UserFacingException = when (code) {
        403, 429, 461 -> UserFacingException("小红书暂时拒绝了访问（HTTP $code），可能触发了风控，请稍后再试")
        404, 410 -> UserFacingException("笔记不存在、已删除或暂时不可访问（HTTP $code）")
        401 -> UserFacingException("小红书要求登录后才能访问这条笔记（HTTP 401）")
        else -> UserFacingException("获取小红书页面失败（HTTP $code），请稍后重试")
    }

    private fun mapNetworkError(error: IOException): UserFacingException = when (error) {
        is SocketTimeoutException -> UserFacingException("请求小红书超时，请检查网络后重试", error)
        is UnknownHostException -> UserFacingException("无法连接小红书，请检查网络", error)
        else -> UserFacingException("连接小红书失败，请检查网络后重试", error)
    }

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"
        const val REFERER = "https://www.xiaohongshu.com/"
        private const val DEFAULT_HOST = "www.xiaohongshu.com"
        private const val MAX_REDIRECTS = 6
        private const val MAX_SHARE_PAGE_BYTES = 8L * 1024 * 1024
    }
}
