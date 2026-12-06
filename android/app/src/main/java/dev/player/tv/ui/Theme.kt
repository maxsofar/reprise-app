package dev.player.tv.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.LocalContentColor
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.ProvideTextStyle
import androidx.tv.material3.Typography
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme

object AppColors {
    /** The library's slate, like the TV app's pages once the artwork has scrolled away. */
    val background = Color(0xFF2B2F38)
    val accent = Color(0xFF0A84FF)
    val secondaryText = Color(0xFFA0A7B4)
    val danger = Color(0xFFFF6B5E)
    val ok = Color(0xFF4CD97B)
    val field = Color(0xFF3A3F4B)
    /** Frosted controls over artwork. */
    val glass = Color(0x3DFFFFFF)
    /** The menu panel. */
    val panel = Color(0xF2363B47)
}

/** Manrope (SIL OFL), one variable font file cut into the weights the app uses. */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
val AppFont = FontFamily(
    listOf(400, 500, 600, 700, 800).map { w ->
        Font(
            dev.player.tv.R.font.manrope, FontWeight(w),
            variationSettings = FontVariation.Settings(FontVariation.weight(w)),
        )
    }
)

private fun typography(base: Typography) = Typography(
    displayLarge = base.displayLarge.copy(fontFamily = AppFont), displayMedium = base.displayMedium.copy(fontFamily = AppFont),
    displaySmall = base.displaySmall.copy(fontFamily = AppFont), headlineLarge = base.headlineLarge.copy(fontFamily = AppFont),
    headlineMedium = base.headlineMedium.copy(fontFamily = AppFont), headlineSmall = base.headlineSmall.copy(fontFamily = AppFont),
    titleLarge = base.titleLarge.copy(fontFamily = AppFont), titleMedium = base.titleMedium.copy(fontFamily = AppFont),
    titleSmall = base.titleSmall.copy(fontFamily = AppFont), bodyLarge = base.bodyLarge.copy(fontFamily = AppFont),
    bodyMedium = base.bodyMedium.copy(fontFamily = AppFont), bodySmall = base.bodySmall.copy(fontFamily = AppFont),
    labelLarge = base.labelLarge.copy(fontFamily = AppFont), labelMedium = base.labelMedium.copy(fontFamily = AppFont),
    labelSmall = base.labelSmall.copy(fontFamily = AppFont),
)

@Composable
fun PlayerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(primary = AppColors.accent, background = AppColors.background),
        typography = typography(Typography()),
    ) {
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            // Plain Text() without a style takes this one, so the font reaches everything.
            ProvideTextStyle(TextStyle(fontFamily = AppFont), content)
        }
    }
}

/** Thin progress bar for partly watched items; white, so it reads on top of artwork. */
@Composable
fun ProgressBar(fraction: Double, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x40FFFFFF))) {
        Box(
            Modifier.fillMaxWidth(fraction.toFloat().coerceIn(0f, 1f)).height(4.dp)
                .background(Color.White)
        )
    }
}

/**
 * Text field for the TV remote. The D-pad moves between fields without opening the keyboard;
 * OK starts editing and the keyboard's Done key closes it and moves to the next control.
 * tv-material has no text field, so this wraps a BasicTextField in a focusable box.
 * [modifier] goes on that box, so a FocusRequester passed in focuses the field.
 */
@Composable
fun TvTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    modifier: Modifier = Modifier,
    password: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    var editing by remember { mutableStateOf(false) }
    var highlighted by remember { mutableStateOf(false) }
    var armed by remember { mutableStateOf(false) }
    val box = remember { FocusRequester() }
    val field = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current

    LaunchedEffect(editing) { if (editing) runCatching { field.requestFocus() } }

    Column {
        Text(label, fontSize = 16.sp, color = AppColors.secondaryText)
        Box(
            modifier
                .padding(top = 6.dp)
                .fillMaxWidth()
                .focusRequester(box)
                .onFocusChanged { highlighted = it.hasFocus }
                .clip(RoundedCornerShape(10.dp))
                .background(AppColors.field)
                .border(BorderStroke(2.dp, if (highlighted) Color.White else Color.Transparent), RoundedCornerShape(10.dp))
                // Start editing on OK, but only when the press began here: the release of the OK
                // that opened this screen must not open the keyboard.
                .onKeyEvent { e ->
                    if (editing || e.key !in okKeys) return@onKeyEvent false
                    when (e.type) {
                        KeyEventType.KeyDown -> armed = true
                        KeyEventType.KeyUp -> if (armed) { armed = false; editing = true }
                    }
                    true
                }
                .focusable()
                .padding(horizontal = 18.dp, vertical = 15.dp)
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 20.sp, color = Color.White),
                cursorBrush = SolidColor(AppColors.accent),
                visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (password) KeyboardType.Password else keyboardType,
                    imeAction = ImeAction.Done,
                    autoCorrectEnabled = false,
                ),
                keyboardActions = KeyboardActions(onDone = {
                    editing = false
                    runCatching { box.requestFocus() }
                    focusManager.moveFocus(FocusDirection.Down)
                }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(field)
                    .focusProperties { canFocus = editing }
                    .onFocusChanged { if (!it.isFocused && editing) editing = false },
                decorationBox = { inner ->
                    Box {
                        if (value.isEmpty()) Text(placeholder, fontSize = 20.sp, color = Color(0x66FFFFFF))
                        inner()
                    }
                },
            )
        }
    }
}

private val okKeys = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)
