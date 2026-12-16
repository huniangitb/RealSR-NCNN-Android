package com.tumuyan.ncnn.realsr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AboutSummaryTest {
    @Test
    fun parsesIntroAndLinkRows() {
        val text = "支持 MNN 超分。\n\n[项目与使用指南](https://example.com/guide)\n[支持项目](https://example.com/support)（赞助不会解锁额外功能）"
        val (intro, links) = parseAboutSummary(text)
        assertEquals("支持 MNN 超分。", intro)
        assertEquals(2, links.size)
        assertEquals(AboutLink("项目与使用指南", "https://example.com/guide"), links[0])
        assertEquals("支持项目", links[1].label)
        assertEquals("https://example.com/support", links[1].url)
        assertEquals("（赞助不会解锁额外功能）", links[1].note)
    }

    @Test
    fun keepsTextWithoutLinks() {
        val (intro, links) = parseAboutSummary("Plain text\nsecond line")
        assertEquals("Plain text\nsecond line", intro)
        assertTrue(links.isEmpty())
    }
}
