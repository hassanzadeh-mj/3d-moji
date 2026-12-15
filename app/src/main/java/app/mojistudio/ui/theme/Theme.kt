package app.mojistudio.ui.theme

import android.content.Context
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF933C22),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDBCC),
    onPrimaryContainer = Color(0xFF582213),
    secondary = Color(0xFF694C67),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF0DDEC),
    onSecondaryContainer = Color(0xFF582213),
    tertiary = Color(0xFF782F48),
    onTertiary = Color.White,
    inversePrimary = Color(0xFFFFB49A),
    surfaceTint = Color(0xFF933C22),
    background = Color(0xFFF8F0E7),
    onBackground = Color(0xFF291D27),
    surface = Color(0xFFFFF8F1),
    onSurface = Color(0xFF291D27),
    surfaceVariant = Color(0xFFF0E1DB),
    onSurfaceVariant = Color(0xFF584752),
    surfaceContainerLowest = Color(0xFFFFF8F1),
    surfaceContainerLow = Color(0xFFFFF4EC),
    surfaceContainer = Color(0xFFF7EADF),
    surfaceContainerHigh = Color(0xFFEFE1DA),
    surfaceContainerHighest = Color(0xFFEADAD5),
    outline = Color(0xFF796671),
    outlineVariant = Color(0xFFD8C5C6),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFFFB49A),
    onPrimary = Color(0xFF542415),
    primaryContainer = Color(0xFF6D3421),
    onPrimaryContainer = Color(0xFFFFDBCC),
    secondary = Color(0xFFE7BCE1),
    onSecondary = Color(0xFF43273F),
    secondaryContainer = Color(0xFF51384F),
    onSecondaryContainer = Color(0xFFF8D9F0),
    tertiary = Color(0xFFFFB49A),
    onTertiary = Color(0xFF542415),
    inversePrimary = Color(0xFF782F48),
    surfaceTint = Color(0xFFFFB49A),
    background = Color(0xFF211921),
    onBackground = Color(0xFFF4E4ED),
    surface = Color(0xFF261C26),
    onSurface = Color(0xFFF4E4ED),
    surfaceVariant = Color(0xFF584752),
    onSurfaceVariant = Color(0xFFD8C5C6),
    surfaceContainerLowest = Color(0xFF1B131B),
    surfaceContainerLow = Color(0xFF291F29),
    surfaceContainer = Color(0xFF302430),
    surfaceContainerHigh = Color(0xFF382A38),
    surfaceContainerHighest = Color(0xFF443344),
    outline = Color(0xFFAE98A7),
    outlineVariant = Color(0xFF584752),
)

val ColorScheme.accentText: Color get() = tertiary

/** Text buttons in the accent text colour. */
@Composable
fun accentTextButtonColors(): ButtonColors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.accentText)

/** Whether the app is currently showing its dark theme (follows the in-app toggle, not just the system). */
val LocalDarkTheme = staticCompositionLocalOf { false }

private val StudioShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val baseType = Typography()
private val StudioTypography = Typography(
    displaySmall = baseType.displaySmall.copy(fontFamily = FontFamily.Serif),
    headlineLarge = baseType.headlineLarge.copy(fontFamily = FontFamily.Serif),
    headlineMedium = baseType.headlineMedium.copy(fontFamily = FontFamily.Serif),
    headlineSmall = baseType.headlineSmall.copy(fontFamily = FontFamily.Serif),
    titleLarge = baseType.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = baseType.titleMedium.copy(fontWeight = FontWeight.SemiBold),
)

@Composable
fun MojiTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalDarkTheme provides darkTheme) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = StudioTypography,
            shapes = StudioShapes,
            content = content,
        )
    }
}

/**
 * Stores the theme the user last picked with the sun/moon toggle. Until they pick one, the app follows
 * the system setting.
 */
class ThemePreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("strata3d_settings", Context.MODE_PRIVATE)

    /** `true` = dark, `false` = light, `null` = never chosen (follow the system). */
    fun savedDarkTheme(): Boolean? = when (prefs.getString(KEY_THEME, null)) {
        THEME_DARK -> true
        THEME_LIGHT -> false
        else -> null
    }

    fun saveDarkTheme(dark: Boolean) {
        prefs.edit().putString(KEY_THEME, if (dark) THEME_DARK else THEME_LIGHT).apply()
    }

    private companion object {
        const val KEY_THEME = "theme"
        const val THEME_DARK = "dark"
        const val THEME_LIGHT = "light"
    }
}
