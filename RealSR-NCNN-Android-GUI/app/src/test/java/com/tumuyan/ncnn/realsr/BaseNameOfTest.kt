package com.tumuyan.ncnn.realsr

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 多图/分享导出文件名的回归测试: 扩展名必须被剥掉。
 *
 * 历史 bug(v60 真机实测): `name.replaceFirst("\\.[^.]+$", "")` 解析到**字面量**重载(不认正则),
 * 匹配不到就把原名原样返回, 导出结果成了 `9710.png_1128_213844.png`(扩展名留在中间)。
 */
class BaseNameOfTest {

    @Test
    fun stripsPngExtension() = assertEquals("9710", baseNameOf("9710.png"))

    @Test
    fun stripsJpegExtension() = assertEquals("photo", baseNameOf("photo.jpeg"))

    @Test
    fun keepsNameWithoutExtension() = assertEquals("noext", baseNameOf("noext"))

    @Test
    fun keepsHiddenFileDot() = assertEquals(".hidden", baseNameOf(".hidden"))

    @Test
    fun nullBecomesEmpty() = assertEquals("", baseNameOf(null))

    /** 只剥最后一层: a.b.png -> a.b;无扩展名的点也算分隔符时不应吃掉整名。 */
    @Test
    fun stripsOnlyLastExtension() = assertEquals("a.b", baseNameOf("a.b.png"))
}
