package com.wangzan101.mika.voice.ondevice

import org.junit.Assert.assertEquals
import org.junit.Test

class UyghurSpeechTextTest {
    private fun texts(s: String) = UyghurSpeechText.segments(s).map { it.text }

    @Test
    fun punctuationBecomesPauses() {
        val segments = UyghurSpeechText.segments("ياخشىمۇسىز، مەن مۇكا. بۈگۈن نېمە ياردەم قىلالايمەن؟")
        assertEquals(listOf("ياخشىمۇسىز", "مەن مۇكا", "بۈگۈن نېمە ياردەم قىلالايمەن"), segments.map { it.text })
        assertEquals(
            listOf(UyghurSpeechText.SHORT_PAUSE_MS, UyghurSpeechText.LONG_PAUSE_MS, UyghurSpeechText.LONG_PAUSE_MS),
            segments.map { it.pauseMs },
        )
    }

    @Test
    fun latinScriptIsConvertedBack() {
        assertEquals("ياخشىمۇسىز", UyghurSpeechText.fromLatin("yaxshimusiz"))
        assertEquals("ئۇيغۇرچە", UyghurSpeechText.fromLatin("uyghurche"))
        assertEquals("سائەت", UyghurSpeechText.fromLatin("sa'et"))
        assertEquals("مەسئۇل", UyghurSpeechText.fromLatin("mes'ul"))
        assertEquals("ئۆزگەرتىش", UyghurSpeechText.fromLatin("özgertish"))
        assertEquals("يېڭى", UyghurSpeechText.fromLatin("yéngi"))
        assertEquals("ئىنگلىز", UyghurSpeechText.fromLatin("in'gliz"))
        assertEquals(listOf("مەن مۇكا", "سىزنىڭ ياردەمچىڭىز"), texts("Men Muka, sizning yardemchingiz."))
    }

    @Test
    fun numbersAreSpelledOut() {
        assertEquals("نۆل", UyghurSpeechText.spell("0"))
        assertEquals("ئون بەش", UyghurSpeechText.spell("15"))
        assertEquals("يۈز", UyghurSpeechText.spell("100"))
        assertEquals("ئىككى مىڭ يىگىرمە ئالتە", UyghurSpeechText.spell("2026"))
        assertEquals("مىڭ ئۈچ يۈز", UyghurSpeechText.spell("1300"))
        assertEquals("بىر مىليون", UyghurSpeechText.spell("1000000"))
        assertEquals("ئۈچ چېكىت بىر تۆت", UyghurSpeechText.spell("3.14"))
        assertEquals("نۆل بىر نۆل", UyghurSpeechText.spell("010"))
        assertEquals(listOf("سائەت ئۈچ"), texts("سائەت 3"))
    }

    @Test
    fun unreadableTextIsDropped() {
        assertEquals(emptyList<String>(), texts("微信 😀 …"))
        assertEquals(listOf("تېلېفون"), texts("تېلېفون（电话）"))
        assertEquals(listOf("كىتاب"), texts("کىتاب"))
    }

    @Test
    fun arabicScriptIsWrittenInLatin() {
        assertEquals("Sizning ish qiliwatisiz", UyghurSpeechText.toLatin("سىزنىڭ ئىش قىلىۋاتىسىز"))
        assertEquals("Mes'ul, özgertish?", UyghurSpeechText.toLatin("مەسئۇل، ئۆزگەرتىش؟"))
        assertEquals("Yën'gil is'haq", UyghurSpeechText.toLatin("يېنگىل ئىسھاق"))
        assertEquals("WeChat 5", UyghurSpeechText.toLatin("WeChat 5"))
    }
}
