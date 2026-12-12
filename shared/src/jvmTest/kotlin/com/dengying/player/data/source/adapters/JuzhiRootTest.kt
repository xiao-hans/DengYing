package com.dengying.player.data.source.adapters

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 校验 `JuzhiRoot.parseRoss` 对根域下发配置的纯解析逻辑。
 *
 * 覆盖真实样本 `juzhi_ross.txt` 与负向用例，确保正确处理跨行 JSON 及 `domain` 值前后的空白字符。
 */
class JuzhiRootTest {

    @Test
    fun realSampleYieldsDomain() {
        val body = Golden.text("juzhi_ross")
        assertEquals("http://fuckducai.biosyne.cn", JuzhiRoot.parseRoss(body))
    }

    @Test
    fun realSampleIsNotTheFallback() {
        val body = Golden.text("juzhi_ross")
        assertEquals(false, JuzhiRoot.parseRoss(body).contains("103.36.167.27"))
    }

    @Test
    fun trailingSlashIsStripped() {
        assertEquals(
            "http://a.example",
            JuzhiRoot.parseRoss("""{"domain":"http://a.example/","enabled":true}"""),
        )
    }

    @Test
    fun multipleTrailingSlashesAreStripped() {
        assertEquals(
            "https://a.example",
            JuzhiRoot.parseRoss("""{"domain":"https://a.example///","enabled":true}"""),
        )
    }

    @Test
    fun surroundingWhitespaceIsTrimmed() {
        assertEquals(
            "https://a.example",
            JuzhiRoot.parseRoss("""{"domain":"  https://a.example  ","enabled":true}"""),
        )
    }

    @Test
    fun missingEnabledDefaultsToTrue() {
        assertEquals(
            "https://a.example",
            JuzhiRoot.parseRoss("""{"domain":"https://a.example"}"""),
        )
    }

    @Test
    fun httpSchemeIsAccepted() {
        assertEquals(
            "http://a.example",
            JuzhiRoot.parseRoss("""{"domain":"http://a.example","enabled":true}"""),
        )
    }

    @Test
    fun extraFieldsAreIgnored() {
        assertEquals(
            "https://a.example",
            JuzhiRoot.parseRoss(
                """{"domain":"https://a.example","enabled":true,"offlineUrl":"https://x.example"}""",
            ),
        )
    }

    @Test
    fun enabledFalseYieldsEmpty() {
        assertEquals(
            "",
            JuzhiRoot.parseRoss("""{"domain":"https://a.example","enabled":false}"""),
        )
    }

    @Test
    fun enabledStringFalseYieldsEmpty() {
        assertEquals(
            "",
            JuzhiRoot.parseRoss("""{"domain":"https://a.example","enabled":"false"}"""),
        )
    }

    @Test
    fun missingDomainYieldsEmpty() {
        assertEquals("", JuzhiRoot.parseRoss("""{"enabled":true}"""))
    }

    @Test
    fun emptyDomainYieldsEmpty() {
        assertEquals("", JuzhiRoot.parseRoss("""{"domain":"","enabled":true}"""))
    }

    @Test
    fun whitespaceOnlyDomainYieldsEmpty() {
        assertEquals("", JuzhiRoot.parseRoss("""{"domain":"   ","enabled":true}"""))
    }

    @Test
    fun nonHttpDomainYieldsEmpty() {
        assertEquals("", JuzhiRoot.parseRoss("""{"domain":"//a.example","enabled":true}"""))
        assertEquals("", JuzhiRoot.parseRoss("""{"domain":"/api","enabled":true}"""))
        assertEquals("", JuzhiRoot.parseRoss("""{"domain":"a.example","enabled":true}"""))
    }

    @Test
    fun domainWithOnlySchemeAndSlashesYieldsHttpPrefix() {
        assertEquals("http:", JuzhiRoot.parseRoss("""{"domain":"http://","enabled":true}"""))
    }

    @Test
    fun emptyBodyYieldsEmpty() {
        assertEquals("", JuzhiRoot.parseRoss(""))
    }

    @Test
    fun plainTextYieldsEmpty() {
        assertEquals("", JuzhiRoot.parseRoss("0903-1030"))
    }

    @Test
    fun jsonArrayYieldsEmpty() {
        assertEquals("", JuzhiRoot.parseRoss("""[{"domain":"https://a.example"}]"""))
    }

    @Test
    fun htmlErrorPageYieldsEmpty() {
        assertEquals("", JuzhiRoot.parseRoss("<html><body>502 Bad Gateway</body></html>"))
    }

    @Test
    fun brokenJsonYieldsEmpty() {
        assertEquals("", JuzhiRoot.parseRoss("""{"domain": "https://a.example","""))
    }

    @Test
    fun domainAsNumberYieldsEmpty() {
        assertEquals("", JuzhiRoot.parseRoss("""{"domain":123,"enabled":true}"""))
    }

    @Test
    fun domainAsNullYieldsEmpty() {
        assertEquals("", JuzhiRoot.parseRoss("""{"domain":null,"enabled":true}"""))
    }
}
