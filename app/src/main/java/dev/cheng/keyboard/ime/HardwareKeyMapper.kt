package dev.cheng.keyboard.ime

import dev.cheng.keyboard.engine.EngineAct
import dev.cheng.keyboard.engine.EngineState
import dev.cheng.keyboard.model.Choice
import dev.cheng.keyboard.model.Language

object HardwareKeyCodes {
    const val KEYCODE_1 = 8
    const val KEYCODE_9 = 16
    const val KEYCODE_A = 29
    const val KEYCODE_Z = 54
    const val KEYCODE_SPACE = 62
    const val KEYCODE_ENTER = 66
    const val KEYCODE_DEL = 67
    const val KEYCODE_APOSTROPHE = 75
    const val KEYCODE_ESCAPE = 111
    const val KEYCODE_NUMPAD_ENTER = 160
}

data class HardwareKeyInput(
    val keyCode: Int,
    val unicodeChar: Int = 0,
    val shiftPressed: Boolean = false,
    val ctrlPressed: Boolean = false,
    val altPressed: Boolean = false,
    val metaPressed: Boolean = false,
)

fun mapHardwareKey(input: HardwareKeyInput, state: EngineState): EngineAct? {
    if (input.ctrlPressed && !input.altPressed && !input.metaPressed && input.keyCode == HardwareKeyCodes.KEYCODE_SPACE) {
        return EngineAct.Language
    }
    if (input.ctrlPressed || input.altPressed || input.metaPressed) return null
    if (state.password || state.literalContext || state.uriOrEmail) return null
    if (state.language != Language.Chinese && state.raw.isEmpty()) return null

    return when (input.keyCode) {
        in HardwareKeyCodes.KEYCODE_A..HardwareKeyCodes.KEYCODE_Z -> {
            val ch = ('a' + (input.keyCode - HardwareKeyCodes.KEYCODE_A))
            when {
                !input.shiftPressed -> EngineAct.Letter(ch, null, "")
                state.raw.isNotEmpty() -> EngineAct.Letter(ch, Choice.Upper, "")
                else -> null
            }
        }
        HardwareKeyCodes.KEYCODE_DEL -> if (state.raw.isNotEmpty()) EngineAct.Backspace else null
        HardwareKeyCodes.KEYCODE_SPACE -> {
            if (state.raw.isNotEmpty() || (state.associating && state.candidates.isNotEmpty())) {
                EngineAct.Space
            } else {
                null
            }
        }
        HardwareKeyCodes.KEYCODE_ENTER,
        HardwareKeyCodes.KEYCODE_NUMPAD_ENTER -> if (state.raw.isNotEmpty()) EngineAct.Enter else null
        HardwareKeyCodes.KEYCODE_ESCAPE -> if (state.raw.isNotEmpty()) EngineAct.BackspaceWord else null
        HardwareKeyCodes.KEYCODE_APOSTROPHE -> if (state.raw.isNotEmpty()) EngineAct.Shift else null
        in HardwareKeyCodes.KEYCODE_1..HardwareKeyCodes.KEYCODE_9 -> {
            val index = input.keyCode - HardwareKeyCodes.KEYCODE_1
            if (state.raw.isNotEmpty() && index in state.candidates.indices) {
                EngineAct.Pick(index)
            } else {
                null
            }
        }
        else -> null
    }
}
