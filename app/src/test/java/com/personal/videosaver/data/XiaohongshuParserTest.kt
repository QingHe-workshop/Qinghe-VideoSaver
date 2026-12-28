package com.personal.videosaver.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class XiaohongshuParserTest {
    private val noteId = "64a1b2c3d4e5f60718293a4b"

    @Test
    fun parsesShareInputAndKeepsNoteQueryTokens() {
        val inputs = XiaohongshuParser.parseInputs(
            "$noteId\n" +
                "https://www.xiaohongshu.com/explore/$noteId?xsec_token=TOKEN&xsec_source=pc_share。",
        )

        assertEquals(2, inputs.size)
        assertTrue(inputs[0] is XiaohongshuParser.NormalizedId)
        val url = inputs[1] as XiaohongshuParser.NormalizedUrl
        assertTrue(url.url.contains("/explore/$noteId"))
        assertTrue(url.url.contains("xsec_token=TOKEN"))
        assertTrue(url.url.contains("xsec_source=pc_share"))
    }

    @Test
    fun shareParserRoutesDouyinAndXiaohongshuTogether() {
        val inputs = ShareParser.parseInputs(
            "https://v.douyin.com/abc123/ 复制打开抖音\n" +
                "https://www.xiaohongshu.com/explore/$noteId?xsec_token=TOKEN\n" +
                "https://example.com/not-supported",
        )

        assertEquals(3, inputs.size)
        val douyin = inputs[0] as ShareParser.NormalizedUrl
        assertEquals(SourcePlatform.DOUYIN, douyin.platform)
        val xhs = inputs[1] as ShareParser.NormalizedUrl
        assertEquals(SourcePlatform.XIAOHONGSHU, xhs.platform)
        assertTrue(xhs.url.contains("xsec_token=TOKEN"))
        val invalid = inputs[2] as ShareParser.Invalid
        assertTrue(invalid.message.contains("只支持抖音或小红书"))
    }

    @Test
    fun shareParserRecognizesBareDouyinIdAndXhsHexId() {
        val inputs = ShareParser.parseInputs("7412345678901234567\n$noteId")

        val douyin = inputs[0] as ShareParser.NormalizedId
        assertEquals(SourcePlatform.DOUYIN, douyin.platform)
        val xhs = inputs[1] as ShareParser.NormalizedId
        assertEquals(SourcePlatform.XIAOHONGSHU, xhs.platform)
        assertEquals(noteId, xhs.id)
    }

    @Test
    fun parsesNoteDetailMapImagesAndRewritesCleanCdnCandidates() {
        val html = """
            <html><script>
            window.__INITIAL_STATE__ = {
              "note": {
                "noteDetailMap": {
                  "$noteId": {
                    "note": {
                      "noteId": "$noteId",
                      "type": "normal",
                      "title": "周末散步",
                      "desc": "正文",
                      "user": {"nickname": "摄影作者"},
                      "imageList": [
                        {
                          "fileId": "notes_pre_post/first_image",
                          "width": 1080,
                          "height": 1440
                        },
                        {
                          "urlDefault": "http://sns-webpic-qc.xhscdn.com/2024/notes_pre_post/second_image!nd_dft_wlteh_webp_3"
                        }
                      ],
                      "ignored": undefined
                    }
                  }
                }
              }
            };
            </script></html>
        """.trimIndent()

        val state = XiaohongshuParser.extractInitialState(html)
        val post = XiaohongshuParser.parsePostInfo(state, noteId) as ImagePostInfo

        assertEquals(SourcePlatform.XIAOHONGSHU, post.platform)
        assertEquals(noteId, post.videoId)
        assertEquals("周末散步", post.title)
        assertEquals("摄影作者", post.author)
        assertEquals(2, post.images.size)
        assertEquals(1080, post.images[0].width)
        assertEquals(1440, post.images[0].height)
        assertEquals(
            "https://sns-img-qc.xhscdn.com/notes_pre_post/first_image?imageView2/2/w/1920/format/jpg",
            post.images[0].candidates.first(),
        )
        assertTrue(post.images[0].candidates.contains("https://ci.xiaohongshu.com/notes_pre_post/first_image?imageView2/format/jfif"))
        assertEquals(
            "https://sns-img-qc.xhscdn.com/notes_pre_post/second_image?imageView2/2/w/1920/format/jpg",
            post.images[1].candidates.first(),
        )
        assertTrue(post.images[1].candidates.any { !it.contains("!nd_dft") })
        assertEquals("摄影作者-$noteId-1.jpg", post.imageFileName(0, "jpg"))
    }

    @Test
    fun parsesFeedNoteCardVideoAndUpgradesStreamUrl() {
        val html = """
            <script>window.__INITIAL_STATE__ = {
              "feed": {
                "undertakeNote": {
                  "items": [{
                    "noteCard": {
                      "noteId": "$noteId",
                      "type": "video",
                      "title": "视频笔记",
                      "desc": "描述",
                      "user": {"nickname": "视频作者"},
                      "imageList": [{"fileId": "cover_file"}],
                      "video": {
                        "media": {
                          "stream": {
                            "h264": [{"masterUrl": "http://sns-video-bd.xhscdn.com/stream/demo"}]
                          }
                        }
                      }
                    }
                  }]
                }
              }
            };</script>
        """.trimIndent()

        val post = XiaohongshuParser.parsePostInfo(
            XiaohongshuParser.extractInitialState(html),
            noteId,
        ) as VideoInfo

        assertEquals(SourcePlatform.XIAOHONGSHU, post.platform)
        assertEquals("视频笔记", post.title)
        assertEquals("视频作者", post.author)
        assertEquals(
            "https://sns-video-bd.xhscdn.com/stream/demo",
            post.sources.first().url,
        )
    }

    @Test
    fun supportsDataItemsNoteCardShape() {
        val state = JSONObject(
            """
            {
              "data": {
                "items": [{
                  "note_card": {
                    "note_id": "$noteId",
                    "type": "normal",
                    "title": "卡片标题",
                    "nickname": "卡片作者",
                    "image_list": [{"url_default": "https://sns-webpic-qc.xhscdn.com/abc/1040g2sg31abcdefghijklmnop!nd_dft_wgth_webp_3"}]
                  }
                }]
              }
            }
            """.trimIndent(),
        )

        val post = XiaohongshuParser.parsePostInfo(state, noteId) as ImagePostInfo
        assertEquals("卡片标题", post.title)
        assertEquals("卡片作者", post.author)
        assertEquals(1, post.images.size)
        assertNotNull(post.images.first().candidates.firstOrNull())
    }

    @Test
    fun parsesMobileNoteDataAndUsesMobileUserAgent() {
        val html = """
            <html><script>
            window.__INITIAL_STATE__ = {
              "noteData": {
                "data": {
                  "noteData": {
                    "noteId": "$noteId",
                    "type": "normal",
                    "title": "移动端笔记",
                    "desc": "移动端正文",
                    "user": {"userId": "u1", "nickName": "手机作者"},
                    "imageList": [{
                      "fileId": "notes_pre_post/mobile_image",
                      "width": 1080,
                      "height": 1440,
                      "url": "http://sns-webpic-qc.xhscdn.com/2024/notes_pre_post/mobile_image!nd_dft_wgth_webp_3",
                      "infoList": [{"imageScene": "WB_DFT", "url": "http://sns-webpic-qc.xhscdn.com/mobile_fallback"}]
                    }]
                  }
                }
              }
            };
            </script></html>
        """.trimIndent()

        val post = XiaohongshuParser.parsePostInfo(
            XiaohongshuParser.extractInitialState(html),
            noteId,
        ) as ImagePostInfo
        assertEquals("移动端笔记", post.title)
        assertEquals("手机作者", post.author)
        assertEquals(
            "https://sns-img-qc.xhscdn.com/notes_pre_post/mobile_image?imageView2/2/w/1920/format/jpg",
            post.images.single().candidates.first(),
        )
        assertTrue(XiaohongshuRepository.USER_AGENT.contains("iPhone"))
        assertTrue(XiaohongshuRepository.USER_AGENT.contains("Safari"))
    }

    @Test
    fun rejectsUnsupportedHostAndMissingState() {
        val parsed = XiaohongshuParser.parseInputs("https://example.com/explore/$noteId").single()
        assertTrue(parsed is XiaohongshuParser.Invalid)
        assertEquals("只支持小红书分享链接", (parsed as XiaohongshuParser.Invalid).message)

        try {
            XiaohongshuParser.extractInitialState("<html>nothing</html>")
            fail("Expected UserFacingException")
        } catch (e: UserFacingException) {
            assertTrue(e.message.orEmpty().contains("没有找到笔记数据"))
        }
    }
}
