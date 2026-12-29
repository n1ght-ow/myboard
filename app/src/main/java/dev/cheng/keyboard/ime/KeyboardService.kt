package dev.cheng.keyboard.ime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Size
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.cheng.keyboard.ime.gesture.HapticKind
import dev.cheng.keyboard.ime.ui.KeyboardRoot
import dev.cheng.keyboard.model.Language
import dev.cheng.keyboard.model.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.math.roundToInt

internal class InputViewRestoreGate {
    private var restorePending = false

    fun onInputStarted() {
        restorePending = false
    }

    fun onInputViewFinished() {
        restorePending = true
    }

    fun shouldRestoreOnWindowShown(inputStarted: Boolean): Boolean {
        if (!inputStarted) {
            restorePending = false
            return false
        }
        val restore = restorePending
        restorePending = false
        return restore
    }
}

class KeyboardService : InputMethodService(), LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val inputViewRestoreGate = InputViewRestoreGate()
    private val inlineSuggestionViews = mutableStateOf<List<View>>(emptyList())
    private val consumedHardwareKeys = HashSet<Int>()
    private var inlineSuggestionToken = 0
    private var unlockReceiver: BroadcastReceiver? = null
    private var controller: KeyboardController? = null
    private var inputView: View? = null
    private var lastBoardArgb: Int? = null
    private var lastBoardDark: Boolean? = null
    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Vibrator::class.java)
        }
    }

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val viewModelStore: ViewModelStore get() = store
    override val savedStateRegistry: SavedStateRegistry get() = savedStateRegistryController.savedStateRegistry

    override fun onCreate() {
        super.onCreate()
        savedStateRegistryController.performAttach()
        savedStateRegistryController.performRestore(null)
        moveTo(Lifecycle.State.CREATED)
        controller = KeyboardController(
            applicationContext,
            scope,
            { currentInputConnection },
            ::performKeyboardHaptic,
            { requestHideSelf(0) },
            ::showInputMethodPickerOrSwitch,
        )
        if (!isUserUnlocked(this)) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent?.action == Intent.ACTION_USER_UNLOCKED) {
                        controller?.onUserUnlocked()
                        unregisterUnlockReceiver()
                    }
                }
            }
            unlockReceiver = receiver
            runCatching {
                ContextCompat.registerReceiver(
                    this,
                    receiver,
                    IntentFilter(Intent.ACTION_USER_UNLOCKED),
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
            }
        }
        moveTo(Lifecycle.State.STARTED)
    }

    override fun onCreateInputView(): View {
        val view = ComposeView(this)
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                clearImeWindowBackgrounds(v)
            }

            override fun onViewDetachedFromWindow(v: View) = Unit
        })
        inputView = view
        window?.window?.decorView?.let(::installOwners)
        installOwners(view)
        clearImeWindowBackgrounds(view)
        val active = controller
        if (active != null) {
            view.setContent {
                KeyboardRoot(
                    controller = active,
                    inlineSuggestions = inlineSuggestionViews.value,
                    onDismissInlineSuggestions = ::clearInlineSuggestions,
                    onBoardSurfaceChanged = ::syncImeNavigationBar,
                )
            }
        }
        return view
    }

    override fun onStartInput(info: EditorInfo, restarting: Boolean) {
        super.onStartInput(info, restarting)
        if (!restarting) clearInlineSuggestions()
        inputViewRestoreGate.onInputStarted()
        controller?.startInput(info, restarting)
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        clearImeWindowBackgrounds(inputView)
        moveTo(Lifecycle.State.RESUMED)
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        controller?.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
    }

    override fun onWindowShown() {
        super.onWindowShown()
        if (inputViewRestoreGate.shouldRestoreOnWindowShown(currentInputStarted)) {
            currentInputEditorInfo?.let { controller?.startInput(it, restarting = true) }
        }
        clearImeWindowBackgrounds(inputView)
        val argb = lastBoardArgb
        val dark = lastBoardDark
        if (argb != null && dark != null) syncImeNavigationBar(argb, dark)
        moveTo(Lifecycle.State.RESUMED)
    }

    override fun onWindowHidden() {
        moveTo(Lifecycle.State.STARTED)
        super.onWindowHidden()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        clearInlineSuggestions()
        consumedHardwareKeys.clear()
        if (lifecycleRegistry.currentState != Lifecycle.State.DESTROYED) {
            controller?.onHidden()
            inputViewRestoreGate.onInputViewFinished()
        }
    }

    override fun onCurrentInputMethodSubtypeChanged(newSubtype: InputMethodSubtype) {
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
        val locale = newSubtype.languageTag.ifBlank { "zh" }
        val language = if (locale.startsWith("zh")) Language.Chinese else Language.English
        controller?.setLanguage(language)
    }

    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching { buildInlineSuggestionsRequest(this, isDarkTheme()) }.getOrNull()
    }

    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val ticket = ++inlineSuggestionToken
        val suggestions = response.inlineSuggestions.take(6)
        if (suggestions.isEmpty()) {
            inlineSuggestionViews.value = emptyList()
            return false
        }
        inlineSuggestionViews.value = emptyList()
        val heightPx = (36f * resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
        val size = Size(ViewGroup.LayoutParams.WRAP_CONTENT, heightPx)
        val slots = arrayOfNulls<View>(suggestions.size)
        suggestions.forEachIndexed { index, suggestion ->
            runCatching {
                suggestion.inflate(this, size, mainExecutor) { contentView ->
                    if (ticket != inlineSuggestionToken || contentView == null) return@inflate
                    runCatching { contentView.setZOrderedOnTop(false) }
                    slots[index] = contentView
                    inlineSuggestionViews.value = slots.filterNotNull()
                }
            }
        }
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (currentInputStarted && controller?.onHardwareKeyDown(event) == true) {
            consumedHardwareKeys.add(keyCode)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (consumedHardwareKeys.remove(keyCode)) return true
        return super.onKeyUp(keyCode, event)
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onDestroy() {
        unregisterUnlockReceiver()
        clearInlineSuggestions()
        consumedHardwareKeys.clear()
        controller?.close()
        scope.cancel()
        moveTo(Lifecycle.State.DESTROYED)
        store.clear()
        super.onDestroy()
    }

    private fun clearInlineSuggestions() {
        inlineSuggestionToken++
        inlineSuggestionViews.value = emptyList()
    }

    private fun unregisterUnlockReceiver() {
        val receiver = unlockReceiver ?: return
        unlockReceiver = null
        runCatching { unregisterReceiver(receiver) }
    }

    private fun isDarkTheme(): Boolean {
        return when (controller?.state?.theme ?: ThemeMode.System) {
            ThemeMode.Dark -> true
            ThemeMode.Light -> false
            ThemeMode.System -> {
                (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            }
        }
    }

    private fun clearImeWindowBackgrounds(view: View?) {
        runCatching {
            window?.window?.let { win ->
                win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                win.decorView.background = null
                win.decorView.setBackgroundColor(Color.TRANSPARENT)
            }
            var current: View? = view
            while (current != null) {
                current.background = null
                current.setBackgroundColor(Color.TRANSPARENT)
                current = current.parent as? View
            }
        }
    }

    private fun syncImeNavigationBar(boardArgb: Int, dark: Boolean) {
        lastBoardArgb = boardArgb
        lastBoardDark = dark
        clearImeWindowBackgrounds(inputView)
        val win = window?.window ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                win.isNavigationBarContrastEnforced = false
            }
            @Suppress("DEPRECATION")
            win.navigationBarColor = boardArgb
            WindowCompat.getInsetsController(win, win.decorView).isAppearanceLightNavigationBars = !dark
        }
    }

    private fun showInputMethodPickerOrSwitch() {
        val imm = getSystemService(InputMethodManager::class.java)
        if (imm != null) {
            runCatching { imm.showInputMethodPicker() }
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { switchToNextInputMethod(false) }
        }
    }

    private fun installOwners(view: View) {
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeViewModelStoreOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
    }

    private fun moveTo(state: Lifecycle.State) {
        if (lifecycleRegistry.currentState == Lifecycle.State.DESTROYED && state != Lifecycle.State.DESTROYED) return
        lifecycleRegistry.currentState = state
    }

    private fun performKeyboardHaptic(kind: HapticKind) {
        val strength = (controller?.state?.hapticStrength ?: 1f).coerceIn(0.2f, 1.5f)
        val vib = vibrator
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val (primitive, baseScale) = when (kind) {
                HapticKind.Down -> VibrationEffect.Composition.PRIMITIVE_LOW_TICK to 0.50f
                HapticKind.Action -> VibrationEffect.Composition.PRIMITIVE_LOW_TICK to 0.68f
                HapticKind.Delete -> VibrationEffect.Composition.PRIMITIVE_LOW_TICK to 0.42f
                HapticKind.Step -> VibrationEffect.Composition.PRIMITIVE_TICK to 0.36f
                HapticKind.Arm -> VibrationEffect.Composition.PRIMITIVE_CLICK to 0.62f
            }
            val scale = (baseScale * strength).coerceIn(0.08f, 1.0f)
            val composed = runCatching {
                if (vib != null && vib.hasVibrator() && vib.areAllPrimitivesSupported(primitive)) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(primitive, scale)
                        .compose()
                    vib.vibrate(effect)
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
            if (composed) return
        }
        val ampPlayed = runCatching {
            if (vib != null && vib.hasVibrator() && vib.hasAmplitudeControl()) {
                val (durationMs, baseAmp) = when (kind) {
                    HapticKind.Down -> 10L to 105
                    HapticKind.Action -> 13L to 135
                    HapticKind.Delete -> 9L to 95
                    HapticKind.Step -> 7L to 80
                    HapticKind.Arm -> 16L to 165
                }
                val amp = (baseAmp * strength).roundToInt().coerceIn(1, 255)
                vib.vibrate(VibrationEffect.createOneShot(durationMs, amp))
                true
            } else {
                false
            }
        }.getOrDefault(false)
        if (ampPlayed) return
        val view = inputView ?: return
        val constant = when (kind) {
            HapticKind.Down, HapticKind.Action -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                HapticFeedbackConstants.KEYBOARD_PRESS
            } else {
                HapticFeedbackConstants.KEYBOARD_TAP
            }
            HapticKind.Delete -> HapticFeedbackConstants.KEYBOARD_TAP
            HapticKind.Step -> HapticFeedbackConstants.CLOCK_TICK
            HapticKind.Arm -> HapticFeedbackConstants.LONG_PRESS
        }
        @Suppress("DEPRECATION")
        view.performHapticFeedback(constant, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING)
    }
}
