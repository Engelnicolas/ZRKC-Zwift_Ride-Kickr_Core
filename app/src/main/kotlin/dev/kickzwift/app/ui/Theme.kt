package dev.kickzwift.app.ui

import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import java.time.YearMonth

// Boutons et accents : rouge dans l'esprit COROS en sombre, bleu électrique en clair, assorti aux
// aplats bleu clair. Aucune teinte violette héritée du thème Material par défaut.
private val Red = Color(0xFFE4002B)
private val ElectricBlue = Color(0xFF0057FF)

/** Pastille « prêt » : vert, pour ne pas confondre avec le rouge des boutons et des pertes. */
val ReadyGreen = Color(0xFF43A047)

// Une couleur par mois, de janvier à décembre : visible sur les cartes des deux thèmes, deux mois
// voisins bien distincts.
private val MonthAccents =
    listOf(
        Color(0xFF2E86DE),
        Color(0xFFE0457B),
        Color(0xFF2E9E5B),
        Color(0xFFE67E22),
        Color(0xFF0E9FB8),
        Color(0xFFC4960C),
        Color(0xFFE4002B),
        Color(0xFF1BA38F),
        Color(0xFF5B6EE1),
        Color(0xFFC2571A),
        Color(0xFF7AA81E),
        Color(0xFFC23FB0),
    )

/** Couleur d'accent d'un mois, la même chaque année. */
fun monthAccent(month: YearMonth): Color = MonthAccents[month.monthValue - 1]

private val Dark =
    darkColorScheme(
        primary = Red,
        onPrimary = Color.White,
        primaryContainer = Color(0xFF5C0011),
        onPrimaryContainer = Color(0xFFFFDAD6),
        secondary = Color(0xFFBDBDBD),
        onSecondary = Color(0xFF1A1A1A),
        secondaryContainer = Color(0xFF2E2E2E),
        onSecondaryContainer = Color(0xFFEAEAEA),
        tertiary = Color(0xFFFFB74D),
        onTertiary = Color(0xFF2B1700),
        tertiaryContainer = Color(0xFF4A3300),
        onTertiaryContainer = Color(0xFFFFDDB3),
        background = Color.Black,
        onBackground = Color(0xFFE6E6E6),
        surface = Color.Black,
        onSurface = Color(0xFFE6E6E6),
        surfaceVariant = Color(0xFF1E1E1E),
        onSurfaceVariant = Color(0xFFC4C4C4),
        surfaceContainerLowest = Color.Black,
        surfaceContainerLow = Color(0xFF0E0E0E),
        surfaceContainer = Color(0xFF141414),
        surfaceContainerHigh = Color(0xFF1C1C1C),
        surfaceContainerHighest = Color(0xFF242424),
        outline = Color(0xFF8C8C8C),
        outlineVariant = Color(0xFF3A3A3A),
    )

// Thème clair : un seul bleu pour tous les aplats (cartes, tuiles, encart des totaux, notifications,
// bandeaux, barre de navigation) sur fond blanc. Ce qui est posé sur un aplat est blanc : [onAplat].
private val Aplat = Color(0xFFDAE9FA)

private val Light =
    lightColorScheme(
        primary = ElectricBlue,
        onPrimary = Color.White,
        primaryContainer = Aplat,
        onPrimaryContainer = Color(0xFF001A57),
        secondary = Color(0xFF5E5E5E),
        onSecondary = Color.White,
        secondaryContainer = Aplat,
        onSecondaryContainer = Color(0xFF1A1A1A),
        tertiary = Color(0xFF8A5100),
        onTertiary = Color.White,
        tertiaryContainer = Color(0xFFFFDDB3),
        onTertiaryContainer = Color(0xFF2B1700),
        background = Color.White,
        onBackground = Color(0xFF1A1A1A),
        surface = Color.White,
        onSurface = Color(0xFF1A1A1A),
        surfaceVariant = Aplat,
        onSurfaceVariant = Color(0xFF3D4651),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Aplat,
        surfaceContainer = Aplat,
        surfaceContainerHigh = Aplat,
        surfaceContainerHighest = Aplat,
        outline = Color(0xFF767676),
        outlineVariant = Color(0xFFB9CDE3),
    )

private val LocalDark = staticCompositionLocalOf { true }

/**
 * Fond d'un élément posé sur un aplat : onglet choisi, bouton du lecteur, étiquette du mode.
 * En clair, blanc, puisque tous les aplats ont le même bleu ; en sombre, [dark], inchangé.
 */
@Composable
@ReadOnlyComposable
fun onAplat(dark: Color): Color = byTheme(dark = dark, light = MaterialTheme.colorScheme.surface)

/** [dark] en thème sombre, [light] en thème clair. */
@Composable
@ReadOnlyComposable
fun byTheme(
    dark: Color,
    light: Color,
): Color = if (LocalDark.current) dark else light

/**
 * Bouton principal (« Prepare the ride », « Start an activity »). En clair, grisé, il garde les
 * bleus de l'app : l'aplat, et un texte bleu nuit atténué. En sombre, le grisé de Material.
 */
@Composable
fun mainButtonColors(): ButtonColors {
    val c = MaterialTheme.colorScheme
    return ButtonDefaults.buttonColors(
        disabledContainerColor = byTheme(dark = c.onSurface.copy(alpha = DISABLED_FILL), light = c.primaryContainer),
        disabledContentColor =
            byTheme(dark = c.onSurface.copy(alpha = DISABLED_TEXT), light = c.onPrimaryContainer.copy(alpha = DISABLED_TEXT_LIGHT)),
    )
}

/** Interrupteur des réglages. En clair, coupé, pastille et bord bleu électrique sur l'aplat. */
@Composable
fun settingSwitchColors(): SwitchColors {
    val c = MaterialTheme.colorScheme
    val off = byTheme(dark = c.outline, light = c.primary)
    return SwitchDefaults.colors(uncheckedThumbColor = off, uncheckedBorderColor = off)
}

// Opacités du grisé de Material 3, reprises en sombre ; texte un peu plus lisible en clair.
private const val DISABLED_FILL = 0.12f
private const val DISABLED_TEXT = 0.38f
private const val DISABLED_TEXT_LIGHT = 0.55f

/** Thème Material 3, sombre par défaut ; clair ou système dans les réglages. */
@Composable
fun KickZwiftTheme(
    dark: Boolean = true,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalDark provides dark) {
        MaterialTheme(
            colorScheme = if (dark) Dark else Light,
            content = content,
        )
    }
}
