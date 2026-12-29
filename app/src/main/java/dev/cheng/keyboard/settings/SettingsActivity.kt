package dev.cheng.keyboard.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.WindowCompat
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import dev.cheng.keyboard.R
import dev.cheng.keyboard.ai.MODEL_FLASH
import dev.cheng.keyboard.ai.MODEL_PRO
import dev.cheng.keyboard.data.DictPackStore
import dev.cheng.keyboard.data.ExternalLmResult
import dev.cheng.keyboard.data.ExternalLmStatus
import dev.cheng.keyboard.data.HotPackSyncResult
import dev.cheng.keyboard.data.HotPackUpdater
import dev.cheng.keyboard.data.LanguageModelStore
import dev.cheng.keyboard.data.PrefKeys
import dev.cheng.keyboard.engine.FuzzyConfig
import dev.cheng.keyboard.engine.FuzzyPair
import dev.cheng.keyboard.data.Secrets
import dev.cheng.keyboard.data.UserStore
import dev.cheng.keyboard.engine.DictPack
import dev.cheng.keyboard.engine.DictPackCodec
import dev.cheng.keyboard.engine.UserWordRecord
import dev.cheng.keyboard.data.oneHandMode
import dev.cheng.keyboard.data.settingsStore
import dev.cheng.keyboard.data.themeMode
import dev.cheng.keyboard.data.themeStyle
import dev.cheng.keyboard.ime.ui.CheckIcon
import dev.cheng.keyboard.ime.ui.CycleIcon
import dev.cheng.keyboard.ime.ui.GridIcon
import dev.cheng.keyboard.ime.ui.KeyIcon
import dev.cheng.keyboard.ime.ui.LockIcon
import dev.cheng.keyboard.ime.ui.PolishIcon
import dev.cheng.keyboard.ime.ui.SettingsIcon
import dev.cheng.keyboard.ime.ui.TrashIcon
import dev.cheng.keyboard.model.OneHandMode
import dev.cheng.keyboard.model.ThemeMode
import dev.cheng.keyboard.model.ThemeStyle
import kotlin.math.roundToInt
import dev.cheng.keyboard.update.InstallCoordinator
import dev.cheng.keyboard.update.UpdateClient
import dev.cheng.keyboard.update.UpdateDownload
import dev.cheng.keyboard.update.UpdatePhase
import dev.cheng.keyboard.update.checkForUpdate
import dev.cheng.keyboard.update.findDownloadedNewerApk
import dev.cheng.keyboard.update.installedVersionCode
import dev.cheng.keyboard.update.installedVersionName
import dev.cheng.keyboard.update.markDownloaded
import dev.cheng.keyboard.update.openInstallPermission
import dev.cheng.keyboard.update.prepareInstall
import dev.cheng.keyboard.update.updateApk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private data class SettingsColors(
    val bg: Color,
    val card: Color,
    val cardBorder: Color,
    val field: Color,
    val fieldBorder: Color,
    val text: Color,
    val subtle: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val success: Color,
    val successSoft: Color,
    val danger: Color,
    val dangerSoft: Color,
    val divider: Color,
)

private val DarkSettingsColors = SettingsColors(
    bg = Color(0xFF11131A),
    card = Color(0xFF1A1E29),
    cardBorder = Color(0x18FFFFFF),
    field = Color(0xFF131620),
    fieldBorder = Color(0x1FFFFFFF),
    text = Color(0xFFF2F4F8),
    subtle = Color(0xFF949EB4),
    accent = Color(0xFF4D8DF7),
    accentSoft = Color(0x264D8DF7),
    onAccent = Color(0xFFFFFFFF),
    success = Color(0xFF4ADE80),
    successSoft = Color(0x244ADE80),
    danger = Color(0xFFF87171),
    dangerSoft = Color(0x24F87171),
    divider = Color(0x14FFFFFF),
)

private val LightSettingsColors = SettingsColors(
    bg = Color(0xFFF3F5F9),
    card = Color(0xFFFFFFFF),
    cardBorder = Color(0x12141C2E),
    field = Color(0xFFF1F3F8),
    fieldBorder = Color(0x16141C2E),
    text = Color(0xFF151822),
    subtle = Color(0xFF5E677A),
    accent = Color(0xFF2B6DE8),
    accentSoft = Color(0x182B6DE8),
    onAccent = Color(0xFFFFFFFF),
    success = Color(0xFF16A34A),
    successSoft = Color(0x1A16A34A),
    danger = Color(0xFFDC2626),
    dangerSoft = Color(0x16DC2626),
    divider = Color(0x12141C2E),
)

private data class ImeStatus(val enabled: Boolean, val selected: Boolean)

private fun queryImeStatus(context: Context): ImeStatus {
    val manager = context.getSystemService(InputMethodManager::class.java)
    val enabled = runCatching {
        manager?.enabledInputMethodList?.any { it.packageName == context.packageName } == true
    }.getOrDefault(false)
    val selected = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            manager?.currentInputMethodInfo?.let { return@runCatching it.packageName == context.packageName }
        }
        val current = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        current?.startsWith("${context.packageName}/") == true
    }.getOrDefault(false)
    return ImeStatus(enabled = enabled, selected = selected)
}

private fun Context.tryOpenInputMethodSettings(): Boolean = runCatching {
    startActivity(
        Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}.isSuccess

private fun Context.tryShowInputMethodPicker(): Boolean = runCatching {
    val manager = getSystemService(InputMethodManager::class.java) ?: return@runCatching false
    manager.showInputMethodPicker()
    true
}.getOrDefault(false)

private fun Secrets.readApiKeySafely(): String = runCatching { get().orEmpty() }.getOrDefault("")

private fun previewHaptic(context: Context, strength: Float) {
    val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Vibrator::class.java)
    } ?: return
    if (!vib.hasVibrator()) return
    val s = strength.coerceIn(0.2f, 1.5f)
    runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
        ) {
            val scale = (0.50f * s).coerceIn(0.08f, 1.0f)
            vib.vibrate(
                VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, scale)
                    .compose(),
            )
        } else if (vib.hasAmplitudeControl()) {
            val amp = (105 * s).roundToInt().coerceIn(1, 255)
            vib.vibrate(VibrationEffect.createOneShot(10L, amp))
        }
    }
}

class SettingsActivity : ComponentActivity() {
    private val focusTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
        }
        setContent { SettingsRoot(focusTick.intValue) }
    }

    override fun onStart() {
        super.onStart()
        InstallCoordinator.attachActivity(this)
    }

    override fun onStop() {
        InstallCoordinator.detachActivity(this)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        focusTick.intValue++
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) focusTick.intValue++
    }
}

@Composable
private fun SettingsRoot(refreshTick: Int) {
    val context = LocalContext.current
    val prefs by context.settingsStore.data.collectAsState(initial = null)
    val systemDark = isSystemInDarkTheme()
    val dark = when (prefs?.themeMode() ?: ThemeMode.System) {
        ThemeMode.Dark -> true
        ThemeMode.Light -> false
        ThemeMode.System -> systemDark
    }
    val target = if (dark) DarkSettingsColors else LightSettingsColors
    val bgColor by animateColorAsState(target.bg, label = "settingsBg")
    val colors = target.copy(bg = bgColor)

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val activity = view.context as? ComponentActivity ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(activity.window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }

    val secrets = remember { Secrets(context) }
    val key = remember { mutableStateOf(secrets.readApiKeySafely()) }
    val imeStatus = remember(refreshTick) { queryImeStatus(context) }
    val version = remember { installedVersionName(context) }
    val scope = rememberCoroutineScope()
    val wide = LocalConfiguration.current.screenWidthDp >= 800

    Box(
        Modifier
            .fillMaxSize()
            .background(colors.bg),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.systemBars)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = if (wide) 28.dp else 18.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            BrandHeader(version = version, imeStatus = imeStatus, colors = colors)
            if (wide && prefs != null) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    Column(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        SetupCard(context, imeStatus, colors)
                        TryFieldCard(colors)
                        LexiconAndUpdateSection(context, version, refreshTick, colors, scope)
                        UserWordsCard(context, colors, scope)
                        HighOrderLmCard(context, colors, scope)
                        DictPacksCard(context, colors, scope)
                    }
                    Column(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        AppearanceAndInputSection(context, prefs, scope, colors)
                        AiConfigCard(context, prefs, scope, secrets, key, colors)
                        FooterNotice(colors)
                    }
                }
            } else {
                SetupCard(context, imeStatus, colors)
                TryFieldCard(colors)
                prefs?.let { current ->
                    AppearanceAndInputSection(context, current, scope, colors)
                    AiConfigCard(context, current, scope, secrets, key, colors)
                }
                LexiconAndUpdateSection(context, version, refreshTick, colors, scope)
                UserWordsCard(context, colors, scope)
                HighOrderLmCard(context, colors, scope)
                DictPacksCard(context, colors, scope)
                FooterNotice(colors)
            }
        }
    }
}

@Composable
private fun BrandMark(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val bitmap = remember(context) {
        val drawable = checkNotNull(ContextCompat.getDrawable(context, R.drawable.ic_brand_badge))
        val pixels = (96 * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        drawable.toBitmap(width = pixels, height = pixels).asImageBitmap()
    }
    Image(bitmap = bitmap, contentDescription = null, modifier = modifier)
}

@Composable
private fun BrandHeader(version: String, imeStatus: ImeStatus, colors: SettingsColors) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        BrandMark(
            Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(14.dp)),
        )
        Column(Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "N1ghtKey",
                    color = colors.text,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                StatusBadge(
                    label = "v$version",
                    bg = colors.accentSoft,
                    fg = colors.accent,
                )
            }
            Text(
                "轻量、纯净的本地拼音英文与 AI 增强键盘",
                color = colors.subtle,
                fontSize = 13.5.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        val ready = imeStatus.enabled && imeStatus.selected
        StatusBadge(
            label = if (ready) "正在使用" else if (imeStatus.enabled) "待切换" else "未启用",
            bg = if (ready) colors.successSoft else colors.accentSoft,
            fg = if (ready) colors.success else colors.accent,
        )
    }
}

@Composable
private fun SetupCard(context: Context, imeStatus: ImeStatus, colors: SettingsColors) {
    var actionError by remember { mutableStateOf<String?>(null) }
    val openSettings: () -> Unit = {
        actionError = if (context.tryOpenInputMethodSettings()) {
            null
        } else {
            "无法打开系统输入法设置，请从系统设置中手动进入。"
        }
    }
    val chooseKeyboard: () -> Unit = {
        actionError = if (context.tryShowInputMethodPicker()) {
            null
        } else {
            "无法打开输入法选择器，请从系统设置中切换当前键盘。"
        }
    }
    SettingsCard(colors) {
        CardHeader(
            title = "启用与切换",
            subtitle = "先在系统设置里启用 N1ghtKey，再将其选为当前输入法。小米路径：设置 → 更多设置 → 语言与输入法 → 输入法管理。",
            colors = colors,
        ) {
            SettingsIcon(colors.accent, Modifier.size(18.dp))
        }
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StepStatusPill(
                step = "1",
                title = "系统启用",
                done = imeStatus.enabled,
                doneLabel = "已启用",
                todoLabel = "去开启",
                colors = colors,
                modifier = Modifier.weight(1f),
                onClick = openSettings,
            )
            StepStatusPill(
                step = "2",
                title = "当前键盘",
                done = imeStatus.selected,
                doneLabel = "已选中",
                todoLabel = "去选择",
                colors = colors,
                modifier = Modifier.weight(1f),
                onClick = chooseKeyboard,
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ActionButton(
                label = "打开输入法设置",
                primary = !imeStatus.enabled,
                colors = colors,
                modifier = Modifier.weight(1f),
                onClick = openSettings,
            )
            ActionButton(
                label = "选择当前输入法",
                primary = imeStatus.enabled && !imeStatus.selected,
                colors = colors,
                modifier = Modifier.weight(1f),
                onClick = chooseKeyboard,
            )
        }
        actionError?.let {
            StatusNote(it, colors.danger)
        }
    }
}

@Composable
private fun StepStatusPill(
    step: String,
    title: String,
    done: Boolean,
    doneLabel: String,
    todoLabel: String,
    colors: SettingsColors,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier
            .clip(shape)
            .background(colors.field)
            .border(0.8.dp, if (done) colors.success.copy(alpha = 0.35f) else colors.fieldBorder, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(if (done) colors.successSoft else colors.accentSoft),
            contentAlignment = Alignment.Center,
        ) {
            if (done) {
                CheckIcon(colors.success, Modifier.size(13.dp))
            } else {
                Text(step, color = colors.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = colors.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(
                if (done) doneLabel else todoLabel,
                color = if (done) colors.success else colors.subtle,
                fontSize = 11.5.sp,
            )
        }
    }
}

@Composable
private fun TryFieldCard(colors: SettingsColors) {
    var scratch by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue())
    }
    val view = LocalView.current
    var clearGeneration by remember { mutableIntStateOf(0) }
    LaunchedEffect(clearGeneration) {
        if (clearGeneration > 0) {
            view.context.getSystemService(InputMethodManager::class.java)?.restartInput(view)
        }
    }
    SettingsCard(colors) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("试打字", color = colors.text, fontSize = 16.5.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "测试拼音、英文，以及 AI 询问、翻译与润色效果",
                    color = colors.subtle,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (scratch.text.isNotEmpty()) {
                SmallChipButton("清空", colors) {
                    scratch = TextFieldValue(text = "", selection = TextRange.Zero)
                    clearGeneration++
                }
            }
        }
        val fieldShape = RoundedCornerShape(13.dp)
        BasicTextField(
            value = scratch,
            onValueChange = { scratch = it },
            maxLines = 8,
            textStyle = TextStyle(color = colors.text, fontSize = 16.sp, lineHeight = 23.sp),
            cursorBrush = SolidColor(colors.accent),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .heightIn(min = 96.dp)
                .clip(fieldShape)
                .background(colors.field)
                .border(0.8.dp, colors.fieldBorder, fieldShape)
                .padding(14.dp),
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth()) {
                    if (scratch.text.isEmpty()) {
                        Text("点这里唤起键盘体验输入…", color = colors.subtle, fontSize = 15.5.sp)
                    }
                    inner()
                }
            },
        )
    }
}

@Composable
private fun AppearanceAndInputSection(
    context: Context,
    current: Preferences?,
    scope: CoroutineScope,
    colors: SettingsColors,
) {
    if (current == null) return
    var calibResetNotice by remember { mutableStateOf(false) }
    var calibResetError by remember { mutableStateOf(false) }
    SettingsCard(colors) {
        CardHeader(
            title = "外观与手感",
            subtitle = "自定义深浅色主题、键盘高度比例与输入辅助偏好",
            colors = colors,
        ) {
            GridIcon(colors.accent, Modifier.size(18.dp))
        }
        Spacer(Modifier.height(14.dp))
        Text("外观主题", color = colors.subtle, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(8.dp))
        Segment(
            labels = listOf("跟随系统", "深色", "浅色"),
            selected = ThemeMode.entries.indexOf(current.themeMode()).coerceAtLeast(0),
            colors = colors,
        ) { index ->
            val mode = ThemeMode.entries[index]
            scope.launch { context.settingsStore.edit { it[PrefKeys.theme] = mode.name } }
        }

        val activeStyle = current.themeStyle()
        val styleOptions = remember {
            buildList {
                add(Triple(ThemeStyle.Classic, "经典", Color(0xFF4D8DF7)))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    add(Triple(ThemeStyle.Dynamic, "动态取色", Color(0xFF6750A4)))
                }
                add(Triple(ThemeStyle.Oled, "纯黑 OLED", Color(0xFF000000)))
                add(Triple(ThemeStyle.WarmPaper, "暖白纸感", Color(0xFFC85A32)))
                add(Triple(ThemeStyle.Borderless, "极简无框", Color(0xFF64748B)))
                add(Triple(ThemeStyle.Gray, "质感灰", Color(0xFF8E8E93)))
            }
        }
        Spacer(Modifier.height(14.dp))
        Text("主题风格", color = colors.subtle, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(8.dp))
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            styleOptions.forEach { (style, label, swatch) ->
                val selected = activeStyle == style
                val chipShape = RoundedCornerShape(10.dp)
                Row(
                    Modifier
                        .clip(chipShape)
                        .background(if (selected) colors.accentSoft else colors.field)
                        .border(
                            width = if (selected) 1.dp else 0.7.dp,
                            color = if (selected) colors.accent.copy(alpha = 0.65f) else colors.divider,
                            shape = chipShape,
                        )
                        .clickable {
                            scope.launch { context.settingsStore.edit { it[PrefKeys.themeStyle] = style.name } }
                        }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(swatch)
                            .border(0.6.dp, colors.cardBorder, CircleShape),
                    )
                    Text(
                        label,
                        color = if (selected) colors.accent else colors.text,
                        fontSize = 12.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }

        val heightScale = (current[PrefKeys.height] ?: 1f).coerceIn(0.8f, 1.25f)
        val percent = (heightScale * 100).toInt()
        Spacer(Modifier.height(16.dp))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("键盘高度", color = colors.subtle, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.weight(1f))
            if (percent != 100) {
                Text(
                    "重置",
                    color = colors.subtle,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            scope.launch { context.settingsStore.edit { it[PrefKeys.height] = 1f } }
                        }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            StatusBadge("$percent%", bg = colors.accentSoft, fg = colors.accent)
        }
        Slider(
            value = heightScale,
            onValueChange = { value ->
                scope.launch { context.settingsStore.edit { it[PrefKeys.height] = value } }
            },
            valueRange = 0.8f..1.25f,
            colors = SliderDefaults.colors(
                thumbColor = colors.accent,
                activeTrackColor = colors.accent,
                inactiveTrackColor = colors.field,
            ),
        )

        val bottomLift = (current[PrefKeys.bottomLiftDp] ?: 0f).coerceIn(0f, 28f)
        val liftInt = bottomLift.roundToInt()
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("底部抬高留白", color = colors.subtle, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.weight(1f))
            if (liftInt != 0) {
                Text(
                    "重置",
                    color = colors.subtle,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            scope.launch { context.settingsStore.edit { it[PrefKeys.bottomLiftDp] = 0f } }
                        }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            StatusBadge("${liftInt}dp", bg = colors.accentSoft, fg = colors.accent)
        }
        Slider(
            value = bottomLift,
            onValueChange = { value ->
                scope.launch { context.settingsStore.edit { it[PrefKeys.bottomLiftDp] = value } }
            },
            valueRange = 0f..28f,
            colors = SliderDefaults.colors(
                thumbColor = colors.accent,
                activeTrackColor = colors.accent,
                inactiveTrackColor = colors.field,
            ),
        )

        Spacer(Modifier.height(8.dp))
        Text("单手模式", color = colors.subtle, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(8.dp))
        Segment(
            labels = listOf("关闭", "左手", "右手"),
            selected = OneHandMode.entries.indexOf(current.oneHandMode()).coerceAtLeast(0),
            colors = colors,
        ) { index ->
            val mode = OneHandMode.entries[index]
            scope.launch { context.settingsStore.edit { it[PrefKeys.oneHandMode] = mode.name } }
        }

        CardDivider(colors)
        ToggleRow(
            label = "显示键帽副字符",
            description = "关闭后隐藏字母右上角的数字与符号角标，键面更清爽",
            checked = current[PrefKeys.showHints] != false,
            colors = colors,
        ) { value ->
            scope.launch { context.settingsStore.edit { it[PrefKeys.showHints] = value } }
        }
        CardDivider(colors)
        ToggleRow(
            label = "独立数字行",
            description = "在字母键盘顶部常驻一排数字键",
            checked = current[PrefKeys.showNumberRow] == true,
            colors = colors,
        ) { value ->
            scope.launch { context.settingsStore.edit { it[PrefKeys.showNumberRow] = value } }
        }
        CardDivider(colors)
        ToggleRow(
            label = "按键放大气泡",
            description = "短按字母键时在指尖上方弹出放大字符气泡",
            checked = current[PrefKeys.showTapBubble] != false,
            colors = colors,
        ) { value ->
            scope.launch { context.settingsStore.edit { it[PrefKeys.showTapBubble] = value } }
        }

        CardDivider(colors)
        val hapticEnabled = current[PrefKeys.haptic] != false
        ToggleRow(
            label = "按键振动",
            description = "按下按键、退格、长按选符与滑动光标时提供分级触感反馈",
            checked = hapticEnabled,
            colors = colors,
        ) { value ->
            scope.launch { context.settingsStore.edit { it[PrefKeys.haptic] = value } }
        }
        if (hapticEnabled) {
            val strength = (current[PrefKeys.hapticStrength] ?: 1f).coerceIn(0.2f, 1.5f)
            val strengthPct = (strength * 100).roundToInt()
            var lastPreviewMs by remember { mutableStateOf(0L) }
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("振动强度", color = colors.subtle, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.weight(1f))
                StatusBadge("$strengthPct%", bg = colors.accentSoft, fg = colors.accent)
            }
            Slider(
                value = strength,
                onValueChange = { value ->
                    scope.launch { context.settingsStore.edit { it[PrefKeys.hapticStrength] = value } }
                    val now = System.currentTimeMillis()
                    if (now - lastPreviewMs > 95L) {
                        lastPreviewMs = now
                        previewHaptic(context, value)
                    }
                },
                valueRange = 0.2f..1.5f,
                colors = SliderDefaults.colors(
                    thumbColor = colors.accent,
                    activeTrackColor = colors.accent,
                    inactiveTrackColor = colors.field,
                ),
            )
        }

        val longPressMs = (current[PrefKeys.longPressMs] ?: 350).coerceIn(220, 500)
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("长按触发延时", color = colors.subtle, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.weight(1f))
            if (longPressMs != 350) {
                Text(
                    "重置",
                    color = colors.subtle,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            scope.launch { context.settingsStore.edit { it[PrefKeys.longPressMs] = 350 } }
                        }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            StatusBadge("${longPressMs}ms", bg = colors.accentSoft, fg = colors.accent)
        }
        Slider(
            value = longPressMs.toFloat(),
            onValueChange = { value ->
                scope.launch { context.settingsStore.edit { it[PrefKeys.longPressMs] = value.roundToInt() } }
            },
            valueRange = 220f..500f,
            colors = SliderDefaults.colors(
                thumbColor = colors.accent,
                activeTrackColor = colors.accent,
                inactiveTrackColor = colors.field,
            ),
        )

        CardDivider(colors)
        ToggleRow(
            label = "滑行输入",
            description = "在字母键盘上连续滑动输入英文单词或拼音",
            checked = current[PrefKeys.glideTyping] != false,
            colors = colors,
        ) { value ->
            scope.launch { context.settingsStore.edit { it[PrefKeys.glideTyping] = value } }
        }
        CardDivider(colors)
        ToggleRow(
            label = "英文双击空格补句号",
            description = "英文单词后连续两次按空格自动插入句号与空格",
            checked = current[PrefKeys.doubleSpacePeriod] != false,
            colors = colors,
        ) { value ->
            scope.launch { context.settingsStore.edit { it[PrefKeys.doubleSpacePeriod] = value } }
        }
        CardDivider(colors)
        ToggleRow(
            label = "拼音模糊音",
            description = "开启后可按需勾选具体声母、韵母近似音组合",
            checked = current[PrefKeys.fuzzy] == true,
            colors = colors,
        ) { value ->
            scope.launch { context.settingsStore.edit { it[PrefKeys.fuzzy] = value } }
        }
        if (current[PrefKeys.fuzzy] == true) {
            val fuzzyConfig = FuzzyConfig.decode(current[PrefKeys.fuzzyPairs])
            Spacer(Modifier.height(10.dp))
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FuzzyPair.entries.forEach { pair ->
                    val enabled = pair in fuzzyConfig
                    val chipShape = RoundedCornerShape(9.dp)
                    Box(
                        Modifier
                            .clip(chipShape)
                            .background(if (enabled) colors.accentSoft else colors.field)
                            .border(
                                width = 0.8.dp,
                                color = if (enabled) colors.accent.copy(alpha = 0.5f) else colors.divider,
                                shape = chipShape,
                            )
                            .clickable {
                                val next = fuzzyConfig.toggle(pair)
                                scope.launch {
                                    context.settingsStore.edit { it[PrefKeys.fuzzyPairs] = next.encode() }
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text(
                            pair.label,
                            color = if (enabled) colors.accent else colors.subtle,
                            fontSize = 12.5.sp,
                            fontWeight = if (enabled) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
        CardDivider(colors)
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("触控校准", color = colors.text, fontSize = 15.5.sp, fontWeight = FontWeight.Medium)
                Text(
                    if (calibResetError) {
                        "重置触控校准失败，请稍后重试"
                    } else if (calibResetNotice) {
                        "已恢复默认触控落点偏移基线"
                    } else {
                        "自适应修正双拇指落点偏移，更换握姿后可重置"
                    },
                    color = if (calibResetError) colors.danger else if (calibResetNotice) colors.accent else colors.subtle,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            SmallChipButton("重置触控校准", colors) {
                calibResetNotice = false
                calibResetError = false
                scope.launch {
                    val reset = runCatching {
                        context.settingsStore.edit { prefs ->
                            prefs[PrefKeys.calibLeft] = 0f
                            prefs[PrefKeys.calibRight] = 0f
                            prefs[PrefKeys.calibDy] = 0f
                            prefs[PrefKeys.calibEpoch] = (prefs[PrefKeys.calibEpoch] ?: 0L) + 1L
                        }
                    }.isSuccess
                    calibResetNotice = reset
                    calibResetError = !reset
                }
            }
        }
    }
}

@Composable
private fun AiConfigCard(
    context: Context,
    current: Preferences?,
    scope: CoroutineScope,
    secrets: Secrets,
    key: MutableState<String>,
    colors: SettingsColors,
) {
    if (current == null) return
    var revealKey by remember { mutableStateOf(false) }
    var savedState by remember { mutableStateOf(secrets.readApiKeySafely().isNotEmpty()) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var feedbackError by remember { mutableStateOf(false) }

    SettingsCard(colors) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.accentSoft),
                contentAlignment = Alignment.Center,
            ) {
                PolishIcon(colors.accent, Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text("DeepSeek AI", color = colors.text, fontSize = 16.5.sp, fontWeight = FontWeight.SemiBold)
                Text("密钥仅保存在本机，用于询问、翻译与润色", color = colors.subtle, fontSize = 12.5.sp)
            }
            StatusBadge(
                label = if (savedState) "已配置" else "未配置",
                bg = if (savedState) colors.successSoft else colors.field,
                fg = if (savedState) colors.success else colors.subtle,
            )
        }

        Spacer(Modifier.height(12.dp))
        val inputShape = RoundedCornerShape(12.dp)
        Row(
            Modifier
                .fillMaxWidth()
                .clip(inputShape)
                .background(colors.field)
                .border(0.8.dp, colors.fieldBorder, inputShape)
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            KeyIcon(colors.subtle, Modifier.size(17.dp))
            BasicTextField(
                value = key.value,
                onValueChange = {
                    key.value = it
                    if (it.isEmpty()) revealKey = false
                    feedback = null
                    feedbackError = false
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = if (revealKey) VisualTransformation.None else PasswordVisualTransformation(),
                textStyle = TextStyle(color = colors.text, fontSize = 15.sp),
                cursorBrush = SolidColor(colors.accent),
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    Box(Modifier.fillMaxWidth()) {
                        if (key.value.isEmpty()) {
                            Text("输入 DeepSeek API Key (sk-…)", color = colors.subtle, fontSize = 14.5.sp)
                        }
                        inner()
                    }
                },
            )
            if (key.value.isNotEmpty()) {
                Text(
                    if (revealKey) "隐藏" else "显示",
                    color = colors.accent,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { revealKey = !revealKey }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }

        feedback?.let { msg ->
            Text(
                msg,
                color = if (feedbackError) colors.danger else colors.accent,
                fontSize = 12.5.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ActionButton(
                "保存密钥",
                primary = true,
                colors = colors,
                modifier = Modifier.weight(1f),
            ) {
                val normalized = key.value.trim()
                val saved = runCatching { secrets.set(normalized) }.isSuccess
                if (saved) {
                    key.value = normalized
                    savedState = normalized.isNotEmpty()
                    revealKey = false
                    feedback = if (savedState) "密钥已保存" else "已清除保存的密钥"
                    feedbackError = false
                } else {
                    feedback = "密钥保存失败，请稍后重试"
                    feedbackError = true
                }
            }
            if (key.value.isNotEmpty() || savedState) {
                ActionButton(
                    "清除",
                    primary = false,
                    colors = colors,
                    modifier = Modifier.weight(1f),
                ) {
                    val cleared = runCatching { secrets.set("") }.isSuccess
                    if (cleared) {
                        key.value = ""
                        revealKey = false
                        savedState = false
                        feedback = "密钥已清除"
                        feedbackError = false
                    } else {
                        feedback = "密钥清除失败，请稍后重试"
                        feedbackError = true
                    }
                }
            }
        }

        CardDivider(colors)
        val model = current[PrefKeys.askModel] ?: MODEL_FLASH
        Text("AI 询问模型", color = colors.subtle, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(8.dp))
        Segment(
            labels = listOf("Flash · 极速响应", "Pro · 深度推理"),
            selected = if (model == MODEL_PRO) 1 else 0,
            colors = colors,
        ) { index ->
            val next = if (index == 1) MODEL_PRO else MODEL_FLASH
            scope.launch { context.settingsStore.edit { it[PrefKeys.askModel] = next } }
        }
    }
}

@Composable
private fun LexiconAndUpdateSection(
    context: Context,
    version: String,
    refreshTick: Int,
    colors: SettingsColors,
    scope: CoroutineScope,
) {
    var clearedNotice by remember { mutableStateOf(false) }
    var clearError by remember { mutableStateOf<String?>(null) }
    SettingsCard(colors) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.accentSoft),
                contentAlignment = Alignment.Center,
            ) {
                LockIcon(colors.accent, Modifier.size(17.dp), locked = true)
            }
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text("本机词库", color = colors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    clearError ?: if (clearedNotice) {
                        "已清空本机自学习词频与联想记录"
                    } else {
                        "清除输入过程中自动记忆的中英文个人词频"
                    },
                    color = if (clearError != null) colors.danger else if (clearedNotice) colors.accent else colors.subtle,
                    fontSize = 12.5.sp,
                )
            }
            Row(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.field)
                    .border(0.8.dp, colors.fieldBorder, RoundedCornerShape(10.dp))
                    .clickable {
                        clearError = null
                        scope.launch {
                            val cleared = withContext(Dispatchers.IO) {
                                runCatching { UserStore(context).use { it.clear() } }.isSuccess
                            }
                            if (cleared) {
                                clearedNotice = true
                                val refreshed = runCatching {
                                    context.settingsStore.edit { prefs ->
                                        prefs[PrefKeys.userEpoch] = (prefs[PrefKeys.userEpoch] ?: 0L) + 1L
                                    }
                                }.isSuccess
                                if (!refreshed) {
                                    clearError = "词库已清空，但键盘刷新状态保存失败，请重新打开输入法。"
                                }
                            } else {
                                clearError = "清空用户词失败，请稍后重试。"
                            }
                        }
                    }
                    .padding(horizontal = 11.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                TrashIcon(colors.danger, Modifier.size(14.dp))
                Text("清空用户词", color = colors.danger, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }

        CardDivider(colors)
        UpdateSection(context, version, refreshTick, colors)
    }
}

@Composable
private fun UserWordsCard(
    context: Context,
    colors: SettingsColors,
    scope: CoroutineScope,
) {
    val prefs by context.settingsStore.data.collectAsState(initial = null)
    val epoch = prefs?.get(PrefKeys.userEpoch) ?: 0L
    var words by remember { mutableStateOf<List<UserWordRecord>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(epoch) {
        words = withContext(Dispatchers.IO) {
            runCatching { UserStore(context).use { it.listZh(300) } }.getOrDefault(emptyList())
        }
        loaded = true
    }

    SettingsCard(colors) {
        CardHeader(
            title = "用户词管理",
            subtitle = "只记录你主动纠正或手动组合的词；默认首选与空格上屏只更新上下文统计。",
            colors = colors,
        ) {
            LockIcon(colors.accent, Modifier.size(17.dp), locked = true)
        }
        Spacer(Modifier.height(10.dp))
        when {
            !loaded -> StatusNote("正在读取本机用户词…", colors.subtle)
            words.isEmpty() -> StatusNote("暂无用户词。", colors.subtle)
            else -> {
                val shown = if (expanded) words else words.take(12)
                Text(
                    if (expanded || words.size <= shown.size) "共 ${words.size} 条" else "共 ${words.size} 条，显示前 ${shown.size} 条",
                    color = colors.subtle,
                    fontSize = 12.5.sp,
                )
                Spacer(Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (word in shown) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.field)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(word.text, color = colors.text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                                Text("${word.syllables} · 证据 ${word.evidence}", color = colors.subtle, fontSize = 11.5.sp)
                            }
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colors.dangerSoft)
                                    .clickable {
                                        failure = null
                                        message = null
                                        scope.launch {
                                            val deleted = withContext(Dispatchers.IO) {
                                                runCatching {
                                                    UserStore(context).use { it.deleteZh(word.text) }
                                                    true
                                                }.getOrDefault(false)
                                            }
                                            if (!deleted) {
                                                failure = "删除失败，请稍后重试。"
                                                return@launch
                                            }
                                            words = words.filterNot { it.text == word.text }
                                            message = "已删除「${word.text}」"
                                            val refreshed = runCatching {
                                                context.settingsStore.edit { values ->
                                                    values[PrefKeys.userEpoch] = (values[PrefKeys.userEpoch] ?: 0L) + 1L
                                                }
                                            }.isSuccess
                                            if (!refreshed) {
                                                failure = "词条已删除，但键盘刷新状态保存失败，请重新打开输入法。"
                                            }
                                        }
                                    }
                                    .padding(horizontal = 9.dp, vertical = 6.dp),
                            ) {
                                Text("删除", color = colors.danger, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
                if (words.size > 12) {
                    Spacer(Modifier.height(8.dp))
                    SmallChipButton(if (expanded) "收起" else "查看全部", colors) { expanded = !expanded }
                }
            }
        }
        failure?.let { StatusNote(it, colors.danger) }
        message?.let { StatusNote(it, colors.accent) }
    }
}

private fun readPackText(context: Context, uri: Uri): Pair<String?, String?> {
    return runCatching {
        val stream = context.contentResolver.openInputStream(uri) ?: return Pair(null, "无法读取所选文件")
        stream.use { input ->
            val buffer = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            var total = 0
            while (true) {
                val read = input.read(chunk)
                if (read < 0) break
                total += read
                if (total > DictPackCodec.MAX_FILE_CHARS * 2) {
                    return Pair(null, "词包文件过大（上限 ${DictPackCodec.MAX_FILE_CHARS / 1024} KB）")
                }
                buffer.write(chunk, 0, read)
            }
            if (buffer.size() == 0) return Pair(null, "所选文件为空")
            val text = String(buffer.toByteArray(), Charsets.UTF_8)
            if (text.length > DictPackCodec.MAX_FILE_CHARS) {
                return Pair(null, "词包文件过大（上限 ${DictPackCodec.MAX_FILE_CHARS / 1024} KB）")
            }
            return Pair(text, null)
        }
    }.getOrElse { Pair(null, "读取文件失败，请重试") }
}

@Composable
private fun HighOrderLmCard(
    context: Context,
    colors: SettingsColors,
    scope: CoroutineScope,
) {
    val prefs by context.settingsStore.data.collectAsState(initial = null)
    val enabledPref = prefs?.get(PrefKeys.externalLmEnabled) ?: true
    val client = remember(context) { UpdateClient(context) }
    val main = remember { Handler(Looper.getMainLooper()) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf<ExternalLmStatus?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var progressPct by remember { mutableIntStateOf(0) }
    var progressRoute by remember { mutableStateOf("") }
    var progressBytes by remember { mutableStateOf(0L to 0L) }
    var message by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val ticket = remember { intArrayOf(0) }

    DisposableEffect(client) {
        onDispose {
            client.cancel()
            main.removeCallbacksAndMessages(null)
        }
    }

    LaunchedEffect(enabledPref, refreshKey) {
        status = withContext(Dispatchers.IO) {
            runCatching { LanguageModelStore.status(context, enabledPref) }.getOrNull()
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        failure = null
        message = "正在校验并导入本地 .gram 模型…"
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                LanguageModelStore.importLocalGram(context, uri)
            }
            when (result) {
                is ExternalLmResult.Ok -> {
                    val mb = String.format(Locale.ROOT, "%.1f MB", result.sizeBytes / (1024.0 * 1024.0))
                    message = "已导入并启用「${result.name}」（$mb）"
                    failure = null
                }
                is ExternalLmResult.Failed -> {
                    message = null
                    failure = result.message
                }
            }
            refreshKey++
        }
    }

    SettingsCard(colors) {
        CardHeader(
            title = "高阶语言模型",
            subtitle = "内置紧凑 3-gram（MBLM v2）兜底；可选挂载万象高阶文法模型（~366 MB 磁盘，按需读取，运行内存上限 ~9 MB）。",
            colors = colors,
        ) {
            CycleIcon(colors.accent, Modifier.size(18.dp))
        }
        Spacer(Modifier.height(10.dp))
        val cur = status
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.field)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            cur?.name ?: LanguageModelStore.WANXIANG_DISPLAY_NAME,
                            color = colors.text,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        when {
                            cur?.enabled == true -> StatusBadge("已启用", colors.successSoft, colors.success)
                            cur?.installed == true -> StatusBadge("已停用", colors.field, colors.subtle)
                            else -> StatusBadge("未安装", colors.accentSoft, colors.accent)
                        }
                    }
                    val detail = when {
                        cur?.installed == true -> {
                            val mb = String.format(Locale.ROOT, "%.1f MB", cur.sizeBytes / (1024.0 * 1024.0))
                            "磁盘占用 $mb · 分块按需读取（内存 ≤ ${cur.ramBudgetMb} MB）"
                        }
                        cur != null && cur.partialBytes > 0L -> {
                            val mb = String.format(Locale.ROOT, "%.1f MB", cur.partialBytes / (1024.0 * 1024.0))
                            "已下载 $mb，支持断点续传"
                        }
                        else -> "未安装外置大模型，当前使用内置 MBLM v2（12.6 MB）"
                    }
                    Text(detail, color = colors.subtle, fontSize = 12.sp, lineHeight = 17.sp)
                }
                if (cur?.installed == true && !downloading) {
                    Switch(
                        checked = cur.enabled,
                        onCheckedChange = { next ->
                            failure = null
                            message = null
                            scope.launch {
                                runCatching { LanguageModelStore.setEnabled(context, next) }
                                message = if (next) "已启用高阶文法模型" else "已切回内置 MBLM v2 模型"
                                refreshKey++
                            }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = colors.onAccent,
                            checkedTrackColor = colors.accent,
                            uncheckedThumbColor = colors.subtle,
                            uncheckedTrackColor = colors.card,
                            uncheckedBorderColor = colors.fieldBorder,
                        ),
                    )
                }
            }

            if (downloading) {
                Spacer(Modifier.height(6.dp))
                val (got, total) = progressBytes
                val totalRef = if (total > 0L) total else LanguageModelStore.WANXIANG_APPROX_BYTES
                val sizeInfo = String.format(
                    Locale.ROOT,
                    "%.1f / %.1f MB",
                    got / (1024.0 * 1024.0),
                    totalRef / (1024.0 * 1024.0),
                )
                val routeHint = if (progressRoute.isNotBlank()) "（$progressRoute）" else ""
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("下载中$routeHint · $sizeInfo", color = colors.text, fontSize = 12.5.sp)
                    Spacer(Modifier.weight(1f))
                    Text("$progressPct%", color = colors.accent, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(5.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(CircleShape)
                        .background(colors.card),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth((progressPct.coerceIn(0, 100)) / 100f)
                            .height(6.dp)
                            .clip(CircleShape)
                            .background(colors.accent),
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (downloading) {
                SmallChipButton("取消下载", colors) {
                    ticket[0]++
                    client.cancel()
                    downloading = false
                    message = "已暂停下载，进度已保留（可随时断点续传）"
                    refreshKey++
                }
            } else {
                ActionButton(
                    label = when {
                        cur?.installed == true -> "重新校验/下载"
                        (cur?.partialBytes ?: 0L) > 0L -> "继续下载"
                        else -> "一键下载万象模型"
                    },
                    primary = cur?.installed != true,
                    colors = colors,
                ) {
                    failure = null
                    message = null
                    downloading = true
                    progressPct = 0
                    progressRoute = ""
                    val curTicket = ++ticket[0]
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            LanguageModelStore.downloadWanxiang(context, client) { pct, route, read, total ->
                                main.post {
                                    if (ticket[0] == curTicket) {
                                        progressPct = pct
                                        progressRoute = route
                                        progressBytes = read to total
                                    }
                                }
                            }
                        }
                        if (ticket[0] != curTicket) return@launch
                        downloading = false
                        when (result) {
                            is ExternalLmResult.Ok -> {
                                val mb = String.format(Locale.ROOT, "%.1f MB", result.sizeBytes / (1024.0 * 1024.0))
                                message = "已安装并启用「${result.name}」（$mb）"
                                failure = null
                            }
                            is ExternalLmResult.Failed -> {
                                message = null
                                failure = result.message
                            }
                        }
                        refreshKey++
                    }
                }
                ActionButton("导入 .gram", primary = false, colors = colors) {
                    failure = null
                    message = null
                    importer.launch(arrayOf("*/*"))
                }
                if (cur?.installed == true) {
                    SmallChipButton("删除模型", colors) {
                        failure = null
                        message = null
                        scope.launch {
                            withContext(Dispatchers.IO) { LanguageModelStore.delete(context) }
                            message = "已删除外置高阶模型并切回内置 MBLM v2"
                            refreshKey++
                        }
                    }
                }
            }
        }
        failure?.let { StatusNote(it, colors.danger) }
        message?.let { StatusNote(it, colors.accent) }
    }
}

@Composable
private fun DictPacksCard(
    context: Context,
    colors: SettingsColors,
    scope: CoroutineScope,
) {
    val prefs by context.settingsStore.data.collectAsState(initial = null)
    val disabledRaw = prefs?.get(PrefKeys.disabledPacks).orEmpty()
    val disabled = remember(disabledRaw) { DictPackStore.disabledSet(disabledRaw) }
    val hotEnabled = HotPackUpdater.isPackEnabled(prefs?.get(PrefKeys.hotPackAutoUpdate), disabledRaw)
    val hotWifiOnly = prefs?.get(PrefKeys.hotPackWifiOnly) ?: true
    val hotVersion = prefs?.get(PrefKeys.hotPackVersion) ?: 0
    val hotUpdatedAt = prefs?.get(PrefKeys.hotPackUpdatedAt).orEmpty()
    val hotCustomUrl = prefs?.get(PrefKeys.hotPackCustomUrl).orEmpty()
    var packs by remember { mutableStateOf<List<DictPack>>(emptyList()) }
    val subscribedHotPack = remember(packs) { packs.firstOrNull { it.id == DictPackStore.SUBSCRIBED_HOT_PACK_ID } }
    val listPacks = remember(packs) { packs.filterNot { it.id == DictPackStore.SUBSCRIBED_HOT_PACK_ID } }
    var loaded by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var syncingHot by remember { mutableStateOf(false) }
    var autoSyncTried by remember { mutableStateOf(false) }
    var showCustomUrl by remember { mutableStateOf(false) }
    var customUrlDraft by remember(hotCustomUrl) { mutableStateOf(hotCustomUrl) }
    var message by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }

    fun triggerHotSync(force: Boolean) {
        if (syncingHot) return
        syncingHot = true
        failure = null
        message = if (force) "正在检查并更新在线热词…" else null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                HotPackUpdater.checkAndUpdate(context, force = force)
            }
            syncingHot = false
            when (result) {
                is HotPackSyncResult.Updated -> {
                    message = "在线热词已更新至 v${result.version}（${result.wordCount} 词）"
                    failure = null
                }
                is HotPackSyncResult.UpToDate -> {
                    message = "在线热词已是最新（v${result.version}）"
                    failure = null
                }
                is HotPackSyncResult.Skipped -> Unit
                is HotPackSyncResult.Failed -> {
                    message = null
                    failure = result.message
                }
            }
            refreshKey++
        }
    }

    LaunchedEffect(refreshKey) {
        packs = withContext(Dispatchers.IO) {
            runCatching {
                val syllables = DictPackStore.readSyllables(context)
                DictPackStore.loadAll(context, syllables)
            }.getOrDefault(emptyList())
        }
        loaded = true
    }

    LaunchedEffect(loaded, hotEnabled, subscribedHotPack == null) {
        if (loaded && hotEnabled && subscribedHotPack == null && !syncingHot && !autoSyncTried) {
            autoSyncTried = true
            triggerHotSync(force = false)
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        failure = null
        message = null
        scope.launch {
            val (text, readError) = withContext(Dispatchers.IO) { readPackText(context, uri) }
            if (text == null) {
                failure = readError
                return@launch
            }
            val parsed = withContext(Dispatchers.IO) {
                runCatching {
                    val syllables = DictPackStore.readSyllables(context)
                    DictPackStore.importPack(context, text, syllables)
                }.getOrNull()
            }
            val imported = parsed?.pack
            if (parsed == null || imported == null) {
                failure = parsed?.error ?: "保存词包失败，请检查存储空间"
                return@launch
            }
            val saved = runCatching {
                context.settingsStore.edit { values ->
                    val next = DictPackStore.disabledSet(values[PrefKeys.disabledPacks]) - imported.id
                    values[PrefKeys.disabledPacks] = DictPackStore.encodeDisabled(next)
                    values[PrefKeys.lexiconEpoch] = (values[PrefKeys.lexiconEpoch] ?: 0L) + 1L
                }
            }.isSuccess
            message = "已导入并启用「${imported.name}」（${imported.rows.size} 词）"
            if (!saved) {
                failure = "词包已导入，但启用状态保存失败，请重新打开输入法。"
            }
            refreshKey++
        }
    }

    SettingsCard(colors) {
        CardHeader(
            title = "词库与热词",
            subtitle = "在线热词默认每日自动更新；下方为离线场景词包，可按需开关或导入本地 TSV 词包（单包不超过 ${DictPackCodec.MAX_FILE_CHARS / 1024} KB）。",
            colors = colors,
        ) {
            GridIcon(colors.accent, Modifier.size(18.dp))
        }
        Spacer(Modifier.height(10.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.field)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("在线热词包", color = colors.text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                        if (hotEnabled) {
                            StatusBadge("自动更新", colors.accentSoft, colors.accent)
                        } else {
                            StatusBadge("已停用", colors.field, colors.subtle)
                        }
                    }
                    val sub = when {
                        !hotEnabled -> "已停用 · 开启后自动同步网络热词与流行语"
                        subscribedHotPack != null -> {
                            val datePart = hotUpdatedAt.take(10).takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                            val ver = if (hotVersion > 0) hotVersion else subscribedHotPack.version
                            "已同步 ${subscribedHotPack.rows.size} 词 · v$ver$datePart · 每 24 小时静默更新"
                        }
                        else -> "已开启 · 联网后自动下载最新热词，也可点击下方立即更新"
                    }
                    Text(sub, color = colors.subtle, fontSize = 12.sp, lineHeight = 17.sp)
                }
                Switch(
                    checked = hotEnabled,
                    onCheckedChange = { next ->
                        failure = null
                        message = null
                        scope.launch {
                            val saved = runCatching {
                                context.settingsStore.edit { values ->
                                    values[PrefKeys.hotPackAutoUpdate] = next
                                    val current = DictPackStore.disabledSet(values[PrefKeys.disabledPacks])
                                    val updated = if (next) {
                                        current - DictPackStore.SUBSCRIBED_HOT_PACK_ID
                                    } else {
                                        current + DictPackStore.SUBSCRIBED_HOT_PACK_ID
                                    }
                                    values[PrefKeys.disabledPacks] = DictPackStore.encodeDisabled(updated)
                                    values[PrefKeys.lexiconEpoch] = (values[PrefKeys.lexiconEpoch] ?: 0L) + 1L
                                }
                            }.isSuccess
                            if (saved) {
                                message = if (next) "已启用在线热词包" else "已停用在线热词包"
                            } else {
                                failure = "保存在线热词状态失败，请稍后重试。"
                            }
                            if (next && subscribedHotPack == null) {
                                triggerHotSync(force = true)
                            }
                        }
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.onAccent,
                        checkedTrackColor = colors.accent,
                        uncheckedThumbColor = colors.subtle,
                        uncheckedTrackColor = colors.card,
                        uncheckedBorderColor = colors.fieldBorder,
                    ),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SmallChipButton(if (syncingHot) "更新中…" else "立即更新", colors) {
                    triggerHotSync(force = true)
                }
                SmallChipButton(if (hotWifiOnly) "仅 Wi-Fi ✓" else "不限网络", colors) {
                    scope.launch {
                        runCatching {
                            context.settingsStore.edit { it[PrefKeys.hotPackWifiOnly] = !hotWifiOnly }
                        }
                    }
                }
                SmallChipButton(if (showCustomUrl) "收起订阅源" else "自定义源", colors) {
                    showCustomUrl = !showCustomUrl
                }
            }
            if (showCustomUrl) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = customUrlDraft,
                        onValueChange = { customUrlDraft = it },
                        singleLine = true,
                        placeholder = { Text("留空使用官方源（支持 HTTPS 清单或 TSV）", fontSize = 12.sp) },
                        modifier = Modifier.weight(1f),
                    )
                    SmallChipButton("保存", colors) {
                        val trimmed = customUrlDraft.trim()
                        if (trimmed.isNotEmpty() && !trimmed.startsWith("https://", ignoreCase = true)) {
                            failure = "订阅地址必须使用 HTTPS"
                            return@SmallChipButton
                        }
                        scope.launch {
                            runCatching {
                                context.settingsStore.edit { it[PrefKeys.hotPackCustomUrl] = trimmed }
                            }
                            message = if (trimmed.isEmpty()) "已恢复官方热词订阅源" else "已保存自定义热词订阅源"
                            failure = null
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                "共 ${listPacks.size} 个离线词包 · 已启用 ${listPacks.count { it.id !in disabled }} 个",
                color = colors.subtle,
                fontSize = 12.5.sp,
                modifier = Modifier.weight(1f),
            )
            ActionButton("导入词包", primary = false, colors = colors) {
                failure = null
                message = null
                importer.launch(arrayOf("*/*"))
            }
        }
        Spacer(Modifier.height(8.dp))
        if (!loaded) {
            StatusNote("正在读取词包…", colors.subtle)
        } else if (listPacks.isEmpty()) {
            StatusNote("暂无可用离线词包。", colors.subtle)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (pack in listPacks) {
                    val enabled = pack.id !in disabled
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.field)
                            .padding(horizontal = 11.dp, vertical = 9.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(pack.name, color = colors.text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                                    StatusBadge(
                                        label = when {
                                            pack.builtin -> "内置"
                                            DictPackStore.isSubscribedPack(pack.id) -> "自动更新"
                                            else -> "已导入"
                                        },
                                        bg = colors.accentSoft,
                                        fg = colors.accent,
                                    )
                                    if (!enabled) {
                                        StatusBadge(label = "已停用", bg = colors.field, fg = colors.subtle)
                                    }
                                }
                                Text(
                                    (if (pack.description.isNotBlank()) pack.description + " · " else "") + "${pack.rows.size} 词",
                                    color = colors.subtle,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                            Switch(
                                checked = enabled,
                                onCheckedChange = { nextEnabled ->
                                    failure = null
                                    message = null
                                    scope.launch {
                                        val saved = runCatching {
                                            context.settingsStore.edit { values ->
                                                val current = DictPackStore.disabledSet(values[PrefKeys.disabledPacks])
                                                val next = if (nextEnabled) current - pack.id else current + pack.id
                                                values[PrefKeys.disabledPacks] = DictPackStore.encodeDisabled(next)
                                                values[PrefKeys.lexiconEpoch] = (values[PrefKeys.lexiconEpoch] ?: 0L) + 1L
                                            }
                                        }.isSuccess
                                        if (saved) {
                                            message = if (nextEnabled) "已启用「${pack.name}」" else "已停用「${pack.name}」"
                                        } else {
                                            failure = "保存词包状态失败，请稍后重试。"
                                        }
                                    }
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = colors.onAccent,
                                    checkedTrackColor = colors.accent,
                                    uncheckedThumbColor = colors.subtle,
                                    uncheckedTrackColor = colors.card,
                                    uncheckedBorderColor = colors.fieldBorder,
                                ),
                            )
                        }
                        if (!pack.builtin) {
                            Spacer(Modifier.height(6.dp))
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colors.dangerSoft)
                                    .clickable {
                                        failure = null
                                        message = null
                                        scope.launch {
                                            val removed = withContext(Dispatchers.IO) {
                                                DictPackStore.deleteImported(context, pack.id)
                                            }
                                            if (!removed) {
                                                failure = "移除失败，请稍后重试。"
                                                return@launch
                                            }
                                            val saved = runCatching {
                                                context.settingsStore.edit { values ->
                                                    val next = DictPackStore.disabledSet(values[PrefKeys.disabledPacks]) - pack.id
                                                    values[PrefKeys.disabledPacks] = DictPackStore.encodeDisabled(next)
                                                    values[PrefKeys.lexiconEpoch] = (values[PrefKeys.lexiconEpoch] ?: 0L) + 1L
                                                }
                                            }.isSuccess
                                            message = "已移除「${pack.name}」"
                                            if (!saved) {
                                                failure = "词包已移除，但键盘刷新状态保存失败，请重新打开输入法。"
                                            }
                                            refreshKey++
                                        }
                                    }
                                    .padding(horizontal = 9.dp, vertical = 6.dp),
                            ) {
                                Text("移除", color = colors.danger, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
        }
        failure?.let { StatusNote(it, colors.danger) }
        message?.let { StatusNote(it, colors.accent) }
    }
}

@Composable
private fun UpdateSection(
    context: Context,
    version: String,
    refreshTick: Int,
    colors: SettingsColors,
) {
    val client = remember(context) { UpdateClient(context) }
    val versionCode = remember { installedVersionCode(context) }
    val ticket = remember { intArrayOf(0) }
    val main = remember { Handler(Looper.getMainLooper()) }
    val scope = rememberCoroutineScope()
    var phase by remember { mutableStateOf<UpdatePhase>(UpdatePhase.Idle) }
    DisposableEffect(client) {
        val listener: (UpdatePhase) -> Unit = { next -> phase = next }
        InstallCoordinator.statusListener = listener
        onDispose {
            if (InstallCoordinator.statusListener === listener) {
                InstallCoordinator.statusListener = null
            }
            client.cancel()
            main.removeCallbacksAndMessages(null)
        }
    }

    fun publish(current: Int, next: UpdatePhase) {
        if (ticket[0] == current) phase = next
    }

    fun run(block: suspend (Int) -> Unit) {
        val current = ++ticket[0]
        client.cancel()
        scope.launch {
            try {
                block(current)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                publish(current, UpdatePhase.Failed("更新操作失败，请稍后重试。"))
            }
        }
    }

    fun install(file: File) {
        phase = runCatching { prepareInstall(context, file) }
            .getOrElse { UpdatePhase.Failed("无法启动安装，请稍后重试。") }
    }

    fun check() {
        run { current ->
            publish(current, UpdatePhase.Checking)
            val next = withContext(Dispatchers.IO) {
                val checked = markDownloaded(context, checkForUpdate(client, version, versionCode))
                if (checked is UpdatePhase.Failed) {
                    val cached = findDownloadedNewerApk(context)
                    if (cached != null) {
                        UpdatePhase.Ready(cached.first, "已缓存新版本 v${cached.second} 安装包，可直接安装。")
                    } else {
                        checked
                    }
                } else {
                    checked
                }
            }
            publish(current, next)
        }
    }

    LaunchedEffect(Unit) {
        check()
    }
    LaunchedEffect(refreshTick) {
        val current = phase
        if (current is UpdatePhase.NeedsPermission && context.packageManager.canRequestPackageInstalls()) {
            install(current.file)
        }
    }

    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.accentSoft),
            contentAlignment = Alignment.Center,
        ) {
            CycleIcon(colors.accent, Modifier.size(17.dp))
        }
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text("版本与更新", color = colors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text("当前版本 v$version", color = colors.subtle, fontSize = 12.5.sp)
        }
        if (phase is UpdatePhase.UpToDate) {
            StatusBadge(
                "已是最新",
                bg = colors.successSoft,
                fg = colors.success,
                modifier = Modifier.padding(start = 10.dp),
            )
        } else if (phase is UpdatePhase.Available || phase is UpdatePhase.Ready || phase is UpdatePhase.NeedsPermission) {
            StatusBadge(
                "有新版本",
                bg = colors.accentSoft,
                fg = colors.accent,
                modifier = Modifier.padding(start = 10.dp),
            )
        }
    }

    when (val current = phase) {
        UpdatePhase.Idle -> Unit
        UpdatePhase.Checking -> StatusNote("正在通过官方与加速通道检查新版本…", colors.subtle)
        UpdatePhase.UpToDate -> Unit
        is UpdatePhase.Available -> {
            val noteShape = RoundedCornerShape(12.dp)
            val sizeLabel = if (current.release.size > 0L) {
                String.format(Locale.ROOT, " · %.1f MB", current.release.size / (1024.0 * 1024.0))
            } else {
                ""
            }
            Column(
                Modifier
                    .padding(top = 10.dp)
                    .fillMaxWidth()
                    .clip(noteShape)
                    .background(colors.field)
                    .border(0.8.dp, colors.fieldBorder, noteShape)
                    .padding(12.dp),
            ) {
                Text(
                    "新版本 v${current.release.version} 可供安装$sizeLabel",
                    color = colors.text,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (current.release.notes.isNotBlank()) {
                    Text(
                        current.release.notes.take(280),
                        color = colors.subtle,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
        is UpdatePhase.Downloading -> {
            val routeHint = if (current.routeLabel.isNotBlank()) "（${current.routeLabel}）" else ""
            Column(Modifier.padding(top = 10.dp).fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("正在下载更新包$routeHint…", color = colors.text, fontSize = 13.5.sp)
                    Spacer(Modifier.weight(1f))
                    Text("${current.percent}%", color = colors.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(6.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(CircleShape)
                        .background(colors.field),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth((current.percent.coerceIn(0, 100)) / 100f)
                            .height(6.dp)
                            .clip(CircleShape)
                            .background(colors.accent),
                    )
                }
            }
        }
        is UpdatePhase.NeedsPermission -> StatusNote("请允许 N1ghtKey 安装未知应用权限，返回后将自动继续安装。", colors.text)
        is UpdatePhase.Ready -> StatusNote(current.message, colors.subtle)
        is UpdatePhase.Failed -> StatusNote(current.message, colors.danger)
    }

    Spacer(Modifier.height(10.dp))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        when (val current = phase) {
            UpdatePhase.Checking -> Unit
            is UpdatePhase.Downloading -> {
                SmallChipButton("取消下载", colors) {
                    ticket[0]++
                    client.cancel()
                    phase = UpdatePhase.Idle
                }
            }
            is UpdatePhase.Available -> {
                ActionButton(
                    label = if (current.downloaded) "立即安装" else "下载并安装",
                    primary = true,
                    colors = colors,
                ) {
                    if (current.downloaded) {
                        install(updateApk(context, current.release.version))
                    } else {
                        val release = current.release
                        run { ticketId ->
                            publish(ticketId, UpdatePhase.Downloading(0))
                            val file = updateApk(context, release.version)
                            val result = withContext(Dispatchers.IO) {
                                client.download(release, file) { percent, routeLabel ->
                                    main.post { publish(ticketId, UpdatePhase.Downloading(percent, routeLabel)) }
                                }
                            }
                            if (ticket[0] != ticketId) return@run
                            val next = when (result) {
                                is UpdateDownload.Ok -> prepareInstall(context, result.file)
                                is UpdateDownload.Failed -> UpdatePhase.Failed(result.message)
                            }
                            publish(ticketId, next)
                        }
                    }
                }
                SmallChipButton("重新检查", colors) { check() }
            }
            is UpdatePhase.NeedsPermission -> {
                ActionButton("去允许权限", primary = true, colors = colors) { openInstallPermission(context) }
                ActionButton("继续安装", primary = false, colors = colors) {
                    install(current.file)
                }
            }
            is UpdatePhase.Ready -> {
                ActionButton("立即安装", primary = true, colors = colors) {
                    install(current.file)
                }
                SmallChipButton("重新检查", colors) { check() }
            }
            else -> {
                ActionButton(
                    label = "检查更新",
                    primary = phase is UpdatePhase.Failed,
                    colors = colors,
                ) {
                    check()
                }
            }
        }
    }
}

@Composable
private fun FooterNotice(colors: SettingsColors) {
    Text(
        "按键、词库与个人词频仅保存在本机设备。使用 AI 询问、翻译与润色时，仅会将当前待处理文本发送至 DeepSeek 接口。应用与中文词库遵循 GPL-3.0 开源许可。",
        color = colors.subtle,
        fontSize = 12.5.sp,
        lineHeight = 19.sp,
        modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
    )
}

@Composable
private fun SettingsCard(
    colors: SettingsColors,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.card)
            .border(0.8.dp, colors.cardBorder, shape)
            .padding(18.dp),
        content = content,
    )
}

@Composable
private fun CardHeader(
    title: String,
    subtitle: String,
    colors: SettingsColors,
    icon: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.accentSoft),
            contentAlignment = Alignment.Center,
        ) {
            icon()
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = colors.text, fontSize = 16.5.sp, fontWeight = FontWeight.SemiBold)
            Text(
                subtitle,
                color = colors.subtle,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun CardDivider(colors: SettingsColors) {
    Box(
        Modifier
            .padding(vertical = 14.dp)
            .fillMaxWidth()
            .height(0.8.dp)
            .background(colors.divider),
    )
}

@Composable
private fun StatusBadge(label: String, bg: Color, fg: Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .padding(horizontal = 9.dp, vertical = 3.dp),
    ) {
        Text(label, color = fg, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun StatusNote(text: String, color: Color) {
    Text(
        text,
        color = color,
        fontSize = 13.5.sp,
        lineHeight = 20.sp,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
private fun ActionButton(
    label: String,
    primary: Boolean,
    colors: SettingsColors,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(11.dp)
    Box(
        modifier
            .clip(shape)
            .background(if (primary) colors.accent else colors.field)
            .then(if (primary) Modifier else Modifier.border(0.8.dp, colors.fieldBorder, shape))
            .clickable(onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (primary) colors.onAccent else colors.text,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SmallChipButton(label: String, colors: SettingsColors, onClick: () -> Unit) {
    val shape = RoundedCornerShape(9.dp)
    Box(
        Modifier
            .clip(shape)
            .background(colors.field)
            .border(0.8.dp, colors.fieldBorder, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = colors.subtle, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ToggleRow(
    label: String,
    description: String,
    checked: Boolean,
    colors: SettingsColors,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = colors.text, fontSize = 15.5.sp, fontWeight = FontWeight.Medium)
            Text(
                description,
                color = colors.subtle,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.onAccent,
                checkedTrackColor = colors.accent,
                uncheckedThumbColor = colors.subtle,
                uncheckedTrackColor = colors.field,
                uncheckedBorderColor = colors.fieldBorder,
            ),
        )
    }
}

@Composable
private fun Segment(
    labels: List<String>,
    selected: Int,
    colors: SettingsColors,
    onPick: (Int) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.field)
            .border(0.8.dp, colors.fieldBorder, RoundedCornerShape(12.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        labels.forEachIndexed { index, label ->
            val on = index == selected
            val itemShape = RoundedCornerShape(9.dp)
            Text(
                label,
                color = if (on) colors.accent else colors.subtle,
                fontSize = 13.5.sp,
                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .weight(1f)
                    .clip(itemShape)
                    .background(if (on) colors.card else Color.Transparent)
                    .then(
                        if (on) Modifier.border(0.6.dp, colors.cardBorder, itemShape)
                        else Modifier,
                    )
                    .clickable { onPick(index) }
                    .padding(vertical = 8.dp),
            )
        }
    }
}
