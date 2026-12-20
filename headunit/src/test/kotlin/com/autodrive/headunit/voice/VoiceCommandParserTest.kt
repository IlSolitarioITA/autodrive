package com.autodrive.headunit.voice

import com.autodrive.protocol.MediaAction
import com.autodrive.protocol.NavAction
import com.autodrive.protocol.PlaceCategory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class VoiceCommandParserTest {

    @Test
    fun parsesMediaCommands() {
        val next = assertIs<VoiceIntent.Media>(VoiceCommandParser.parse("cambia canzone"))
        assertEquals(MediaAction.NEXT, next.command.action)

        val next2 = assertIs<VoiceIntent.Media>(VoiceCommandParser.parse("ehi jarvis prossima"))
        assertEquals(MediaAction.NEXT, next2.command.action)

        val prev = assertIs<VoiceIntent.Media>(VoiceCommandParser.parse("precedente"))
        assertEquals(MediaAction.PREV, prev.command.action)

        val pause = assertIs<VoiceIntent.Media>(VoiceCommandParser.parse("ferma musica"))
        assertEquals(MediaAction.PLAY_PAUSE, pause.command.action)

        val play = assertIs<VoiceIntent.Media>(VoiceCommandParser.parse("riprendi"))
        assertEquals(MediaAction.PLAY_PAUSE, play.command.action)

        val fav = assertIs<VoiceIntent.Media>(VoiceCommandParser.parse("aggiungi ai preferiti"))
        assertEquals(MediaAction.TOGGLE_FAVORITE, fav.command.action)

        val volUp = assertIs<VoiceIntent.Media>(VoiceCommandParser.parse("alza volume"))
        assertEquals(MediaAction.VOLUME_UP, volUp.command.action)

        val volDown = assertIs<VoiceIntent.Media>(VoiceCommandParser.parse("abbassa il volume"))
        assertEquals(MediaAction.VOLUME_DOWN, volDown.command.action)

        val playSong = assertIs<VoiceIntent.PlayMusicQuery>(VoiceCommandParser.parse("Ehi Jarvis metti Blinding Lights"))
        assertEquals("blinding lights", playSong.query)

        val playSong2 = assertIs<VoiceIntent.PlayMusicQuery>(VoiceCommandParser.parse("riproduci Vasco Rossi"))
        assertEquals("vasco rossi", playSong2.query)
    }

    @Test
    fun parsesNavigationCommands() {
        val home = assertIs<VoiceIntent.NavigateFavorite>(VoiceCommandParser.parse("Ehi Giarvis portami a casa"))
        assertEquals(PlaceCategory.HOME, home.category)

        val work = assertIs<VoiceIntent.NavigateFavorite>(VoiceCommandParser.parse("vai al lavoro"))
        assertEquals(PlaceCategory.WORK, work.category)

        val dest = assertIs<VoiceIntent.Navigation>(VoiceCommandParser.parse("portami a Piazza del Duomo Milano"))
        assertEquals(NavAction.START_NAVIGATION, dest.command.action)
        assertEquals("piazza del duomo milano", dest.command.query)

        val search = assertIs<VoiceIntent.Navigation>(VoiceCommandParser.parse("cerca benzinaio"))
        assertEquals(NavAction.START_NAVIGATION, search.command.action)
        assertEquals("benzinaio", search.command.query)

        val stop = assertIs<VoiceIntent.Navigation>(VoiceCommandParser.parse("annulla navigazione"))
        assertEquals(NavAction.STOP_NAVIGATION, stop.command.action)
    }

    @Test
    fun detectsWakeWords() {
        assertTrue(VoiceCommandParser.containsWakeWord("Ehi Jarvis"))
        assertTrue(VoiceCommandParser.containsWakeWord("hey jarvis vai a casa"))
        assertTrue(VoiceCommandParser.containsWakeWord("ei jarvis pausa"))
        assertTrue(VoiceCommandParser.containsWakeWord("ehi giarvis"))
        assertTrue(VoiceCommandParser.containsWakeWord("hey giarvis"))
        // Single-word triggers must NOT match to avoid false positives during music playback.
        assertFalse(VoiceCommandParser.containsWakeWord("jarvis avanti"))
        assertFalse(VoiceCommandParser.containsWakeWord("giarvis"))
    }
}
