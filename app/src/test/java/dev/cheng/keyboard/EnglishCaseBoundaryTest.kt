package dev.cheng.keyboard

import dev.cheng.keyboard.engine.Cmd
import dev.cheng.keyboard.engine.EngineAct
import dev.cheng.keyboard.engine.EngineState
import dev.cheng.keyboard.engine.InputEngine
import dev.cheng.keyboard.engine.LatinDecoder
import dev.cheng.keyboard.model.Choice
import dev.cheng.keyboard.model.EnterKind
import dev.cheng.keyboard.model.Language
import dev.cheng.keyboard.model.ShiftState
import org.junit.Assert.assertEquals
import org.junit.Test

class EnglishCaseBoundaryTest {
    private val engine = InputEngine(LatinDecoder())
    private val english = EngineState(language = Language.English)
    private val a = EngineAct.Letter('a', null, "")

    @Test
    fun startsInLowercaseOnEmptyInputAndAfterSwitchingFromPinyin() {
        val switched = engine.reduce(EngineState(), EngineAct.Language, EnterKind.Newline).state
        assertEquals(Language.English, switched.language)
        for (state in listOf(english, switched)) {
            assertEquals("a", engine.reduce(state, a, EnterKind.Newline).state.raw)
        }
    }

    @Test
    fun startsNextSentenceInLowercaseAfterDirectAndFlickPunctuation() {
        for (symbol in listOf(".", "!", "?", "。", "！", "？")) {
            val actions = listOf(EngineAct.Direct(symbol), EngineAct.Letter('a', Choice.Symbol, symbol))
            for (action in actions) {
                val punctuated = engine.reduce(english, action, EnterKind.Newline)
                assertEquals(listOf(Cmd.Commit(symbol)), punctuated.cmds)
                assertEquals("a", engine.reduce(punctuated.state, a, EnterKind.Newline).state.raw)
            }
        }
    }

    @Test
    fun newlineLeavesRegularAndLiteralEnglishInLowercase() {
        val newline = engine.reduce(english, EngineAct.Enter, EnterKind.Newline)
        assertEquals(listOf(Cmd.Commit("\n")), newline.cmds)
        assertEquals("a", engine.reduce(newline.state, a, EnterKind.Newline).state.raw)

        val literal = engine.reduce(english.copy(literalContext = true), EngineAct.Enter, EnterKind.Newline)
        assertEquals(listOf(Cmd.Commit("\n")), literal.cmds)
        assertEquals(listOf(Cmd.Commit("a")), engine.reduce(literal.state, a, EnterKind.Newline).cmds)
    }

    @Test
    fun manualShiftUppercasesExactlyTheNextLetter() {
        val shifted = engine.reduce(english, EngineAct.Shift, EnterKind.Newline).state
        val first = engine.reduce(shifted, a, EnterKind.Newline).state
        assertEquals("A", first.raw)
        assertEquals("Ab", engine.reduce(first, EngineAct.Letter('b', null, ""), EnterKind.Newline).state.raw)
    }

    @Test
    fun manualCapsLockSurvivesNewlineAndPunctuation() {
        val shifted = engine.reduce(english, EngineAct.Shift, EnterKind.Newline).state
        val caps = engine.reduce(shifted, EngineAct.Shift, EnterKind.Newline).state
        for (boundary in listOf(EngineAct.Enter, EngineAct.Direct("."))) {
            val state = engine.reduce(caps, boundary, EnterKind.Newline).state
            assertEquals(ShiftState.Caps, state.shift)
            assertEquals("A", engine.reduce(state, a, EnterKind.Newline).state.raw)
        }
    }

    @Test
    fun pinyinKeyTapsStillComposeLowercaseSyllables() {
        var state = EngineState()
        for (letter in "ni") {
            state = engine.reduce(state, EngineAct.Letter(letter, null, ""), EnterKind.Newline).state
        }
        assertEquals("ni", state.raw)
    }
}
