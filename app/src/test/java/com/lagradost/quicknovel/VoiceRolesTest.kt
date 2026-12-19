package com.lagradost.quicknovel

import com.lagradost.quicknovel.TTSHelper.VoiceRole
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceRolesTest {
    private val code = "NQSCWB-K" // Narrator, DoubleQuote, SingleQuote, Corner, WhiteCorner, Bracket, Dash, blocKquote

    /** Each run of one role, as "R:text" with R the role's initial, whitespace-only runs dropped */
    private fun runs(text: String): List<String> {
        val roles = TTSHelper.voiceRoles(text)
        val out = ArrayList<String>()
        var start = 0
        for (i in 1..text.length) {
            if (i < text.length && roles[i] == roles[start]) continue
            val part = text.substring(start, i).trim()
            if (part.isNotEmpty()) out.add("${code[roles[start].toInt()]}:$part")
            start = i
        }
        return out
    }

    @Test
    fun quotes() {
        assertEquals(listOf("Q:“Wait. Don't go.”", "N:she said."), runs("“Wait. Don't go.” she said."))
        assertEquals(listOf("N:He said", "Q:\"hi\"", "N:twice."), runs("He said \"hi\" twice."))
        assertEquals(listOf("S:'I can't,'", "N:he thought, at Kim's."), runs("'I can't,' he thought, at Kim's."))
        assertEquals(listOf("S:‘Odd.’", "N:Don’t mind."), runs("‘Odd.’ Don’t mind."))
        assertEquals(listOf("C:「Quest accepted」", "N:appeared."), runs("「Quest accepted」 appeared."))
        assertEquals(listOf("W:『Skill』", "N:and", "B:[Level up!]", "B:【Title】"), runs("『Skill』 and [Level up!] 【Title】"))
    }

    @Test
    fun unclosedQuoteEndsAtParagraph() {
        assertEquals(listOf("Q:“Never closed", "N:Next line."), runs("“Never closed\nNext line."))
    }

    @Test
    fun spanishDashes() {
        assertEquals(
            listOf("-:―Hola", "N:―dijo Juan―", "-:. ¿Vienes?"),
            runs("―Hola ―dijo Juan―. ¿Vienes?")
        )
        assertEquals(listOf("-:—Sí.", "N:Fin."), runs("—Sí.\nFin."))
        // a dash mid-sentence in English stays narration
        assertEquals(listOf("N:He was—well—tired."), runs("He was—well—tired."))
    }
}
