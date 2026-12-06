package com.example.speechnotes.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

enum class SpeechNotesThemeMode(val preferenceValue: String) {
    System("system"),
    Light("light"),
    Dark("dark");

    companion object {
        fun fromPreference(value: String?): SpeechNotesThemeMode =
            entries.firstOrNull { it.preferenceValue == value } ?: System
    }
}

data class SpeechNotesPaletteColors(
    val background: Color,
    val text: Color,
    val accent: Color,
)

enum class SpeechNotesPalette(
    val id: String,
    val light: SpeechNotesPaletteColors,
    val dark: SpeechNotesPaletteColors,
) {
    Vice("vice", SpeechNotesPaletteColors(Color(0xFFFFF6FB), Color(0xFF311426), Color(0xFFB32370)), SpeechNotesPaletteColors(Color(0xFF1A1023), Color(0xFFFFF0F8), Color(0xFFFF4FA3))),
    Obsidium("obsidium", SpeechNotesPaletteColors(Color(0xFFFFFFFF), Color(0xFF181A20), Color(0xFF1471EB)), SpeechNotesPaletteColors(Color(0xFF090B11), Color(0xFFF5F7FA), Color(0xFF5690DC))),
    Obsidian("obsidian", SpeechNotesPaletteColors(Color(0xFFFFFFFF), Color(0xFF202020), Color(0xFF7C3AED)), SpeechNotesPaletteColors(Color(0xFF202020), Color(0xFFDCDDDE), Color(0xFFA78BFA))),
    Dracula("dracula", SpeechNotesPaletteColors(Color(0xFFF8F8F2), Color(0xFF282A36), Color(0xFF6441A5)), SpeechNotesPaletteColors(Color(0xFF282A36), Color(0xFFF8F8F2), Color(0xFFBD93F9))),
    Vscode("vscode", SpeechNotesPaletteColors(Color(0xFFFFFFFF), Color(0xFF1F1F1F), Color(0xFF005FB8)), SpeechNotesPaletteColors(Color(0xFF1E1E1E), Color(0xFFCCCCCC), Color(0xFF3794FF))),
    Cursor("cursor", SpeechNotesPaletteColors(Color(0xFFFFFFFF), Color(0xFF1A1A1A), Color(0xFF6750A4)), SpeechNotesPaletteColors(Color(0xFF181818), Color(0xFFE6E6E6), Color(0xFFC4A7E7))),
    Catppuccin("catppuccin", SpeechNotesPaletteColors(Color(0xFFEFF1F5), Color(0xFF4C4F69), Color(0xFF8839EF)), SpeechNotesPaletteColors(Color(0xFF1E1E2E), Color(0xFFCDD6F4), Color(0xFFCBA6F7))),
    Nord("nord", SpeechNotesPaletteColors(Color(0xFFECEFF4), Color(0xFF2E3440), Color(0xFF5E81AC)), SpeechNotesPaletteColors(Color(0xFF2E3440), Color(0xFFECEFF4), Color(0xFF88C0D0))),
    TokyoNight("tokyo-night", SpeechNotesPaletteColors(Color(0xFFD5D6DB), Color(0xFF343B58), Color(0xFF34548A)), SpeechNotesPaletteColors(Color(0xFF1A1B26), Color(0xFFC0CAF5), Color(0xFF7AA2F7))),
    Gruvbox("gruvbox", SpeechNotesPaletteColors(Color(0xFFFBF1C7), Color(0xFF3C3836), Color(0xFFB57614)), SpeechNotesPaletteColors(Color(0xFF282828), Color(0xFFEBDBB2), Color(0xFFFABD2F))),
    RosePine("rose-pine", SpeechNotesPaletteColors(Color(0xFFFAF4ED), Color(0xFF575279), Color(0xFF907AA9)), SpeechNotesPaletteColors(Color(0xFF191724), Color(0xFFE0DEF4), Color(0xFFC4A7E7))),
    OneDark("one-dark", SpeechNotesPaletteColors(Color(0xFFFAFAFA), Color(0xFF383A42), Color(0xFF4078F2)), SpeechNotesPaletteColors(Color(0xFF282C34), Color(0xFFABB2BF), Color(0xFF61AFEF))),
    Everforest("everforest", SpeechNotesPaletteColors(Color(0xFFFDF6E3), Color(0xFF5C6A72), Color(0xFF8DA101)), SpeechNotesPaletteColors(Color(0xFF2D353B), Color(0xFFD3C6AA), Color(0xFFA7C080))),
    Kanagawa("kanagawa", SpeechNotesPaletteColors(Color(0xFFF2ECBC), Color(0xFF54546D), Color(0xFF4D699B)), SpeechNotesPaletteColors(Color(0xFF1F1F28), Color(0xFFDCD7BA), Color(0xFF7E9CD8))),
    Flexoki("flexoki", SpeechNotesPaletteColors(Color(0xFFFFFCF0), Color(0xFF282726), Color(0xFFBC5215)), SpeechNotesPaletteColors(Color(0xFF100F0F), Color(0xFFCECDC3), Color(0xFFD0A215))),
    Ayu("ayu", SpeechNotesPaletteColors(Color(0xFFFAFAFA), Color(0xFF5C6166), Color(0xFFFF9940)), SpeechNotesPaletteColors(Color(0xFF0B0E14), Color(0xFFBFBDB6), Color(0xFFE6B450))),
    Solarized("solarized", SpeechNotesPaletteColors(Color(0xFFFDF6E3), Color(0xFF586E75), Color(0xFF268BD2)), SpeechNotesPaletteColors(Color(0xFF002B36), Color(0xFF839496), Color(0xFF2AA198))),
    Material("material", SpeechNotesPaletteColors(Color(0xFFFAFAFA), Color(0xFF212121), Color(0xFF009688)), SpeechNotesPaletteColors(Color(0xFF212121), Color(0xFFEEFFFF), Color(0xFF80CBC4))),
    Github("github", SpeechNotesPaletteColors(Color(0xFFFFFFFF), Color(0xFF1F2328), Color(0xFF0969DA)), SpeechNotesPaletteColors(Color(0xFF0D1117), Color(0xFFE6EDF3), Color(0xFF2F81F7))),
    Nightfox("nightfox", SpeechNotesPaletteColors(Color(0xFFF4F2F1), Color(0xFF575279), Color(0xFF2848A9)), SpeechNotesPaletteColors(Color(0xFF192330), Color(0xFFCDCECF), Color(0xFF719CD6))),
    Graphite("graphite", SpeechNotesPaletteColors(Color(0xFFF8F8F7), Color(0xFF202020), Color(0xFF333333)), SpeechNotesPaletteColors(Color(0xFF151515), Color(0xFFECECEC), Color(0xFFDEDEDE))),
    Carbon("carbon", SpeechNotesPaletteColors(Color(0xFFF6F6F6), Color(0xFF262626), Color(0xFFC2410C)), SpeechNotesPaletteColors(Color(0xFF161616), Color(0xFFF5F5F5), Color(0xFFFF6B35))),
    Metal("metal", SpeechNotesPaletteColors(Color(0xFFEEF1F4), Color(0xFF303942), Color(0xFF526D82)), SpeechNotesPaletteColors(Color(0xFF14181C), Color(0xFFE0E5EA), Color(0xFFB0CDDF))),
    Iceberg("iceberg", SpeechNotesPaletteColors(Color(0xFFE8E9EC), Color(0xFF33374C), Color(0xFF4C66A6)), SpeechNotesPaletteColors(Color(0xFF161821), Color(0xFFC6C8D1), Color(0xFF84A0C6))),
    Notion("notion", SpeechNotesPaletteColors(Color(0xFFFBFAF8), Color(0xFF37352F), Color(0xFF77756F)), SpeechNotesPaletteColors(Color(0xFF191919), Color(0xFFD8D7D4), Color(0xFFB7B5B0))),
    Craft("craft", SpeechNotesPaletteColors(Color(0xFFF8F8F6), Color(0xFF292A2D), Color(0xFF537D74)), SpeechNotesPaletteColors(Color(0xFF202124), Color(0xFFE8E8E5), Color(0xFF92B4A9))),
    Bear("bear", SpeechNotesPaletteColors(Color(0xFFFFFEFA), Color(0xFF272521), Color(0xFFC4473A)), SpeechNotesPaletteColors(Color(0xFF1B1B1B), Color(0xFFE8E5DF), Color(0xFFE66B5F))),
    Capacities("capacities", SpeechNotesPaletteColors(Color(0xFFF7F7FA), Color(0xFF30313C), Color(0xFF6258B6)), SpeechNotesPaletteColors(Color(0xFF20212A), Color(0xFFD9D9E2), Color(0xFFAAA2F5))),
    Anytype("anytype", SpeechNotesPaletteColors(Color(0xFFFFFFFF), Color(0xFF262626), Color(0xFF555555)), SpeechNotesPaletteColors(Color(0xFF161616), Color(0xFFEDEDED), Color(0xFFB7B7B7))),
    Ardoise("ardoise", SpeechNotesPaletteColors(Color(0xFFEEF0F2), Color(0xFF2F3740), Color(0xFF8C5F1F)), SpeechNotesPaletteColors(Color(0xFF2D343D), Color(0xFFE2DED6), Color(0xFFDBB57C))),
    Notesnook("notesnook", SpeechNotesPaletteColors(Color(0xFFF8FAFC), Color(0xFF1E293B), Color(0xFF4F46E5)), SpeechNotesPaletteColors(Color(0xFF121A2B), Color(0xFFDBE4F0), Color(0xFF818CF8))),
    Heptabase("heptabase", SpeechNotesPaletteColors(Color(0xFFF6F7F9), Color(0xFF30343B), Color(0xFFC66A32)), SpeechNotesPaletteColors(Color(0xFF171A21), Color(0xFFE5E8EF), Color(0xFFF0A357))),
    Logseq("logseq", SpeechNotesPaletteColors(Color(0xFFF4F7F8), Color(0xFF27363B), Color(0xFF128C91)), SpeechNotesPaletteColors(Color(0xFF1B2428), Color(0xFFDBE8E8), Color(0xFF54C8CB))),
    RehamAmber("reham-amber", SpeechNotesPaletteColors(Color(0xFFEBEBEB), Color(0xFF3A3830), Color(0xFF8B612C)), SpeechNotesPaletteColors(Color(0xFF000000), Color(0xFFF2E8C8), Color(0xFFE8A24A))),
    RehamAubergine("reham-aubergine", SpeechNotesPaletteColors(Color(0xFFEBEBEB), Color(0xFF37353A), Color(0xFF645386)), SpeechNotesPaletteColors(Color(0xFF000000), Color(0xFFE6DEF0), Color(0xFFA78BE0))),
    RehamDawn("reham-dawn", SpeechNotesPaletteColors(Color(0xFFECECEC), Color(0xFF383632), Color(0xFF826540)), SpeechNotesPaletteColors(Color(0xFF12100C), Color(0xFFE9E0D0), Color(0xFFD9A96B))),
    RehamDracula("reham-dracula", SpeechNotesPaletteColors(Color(0xFFEBEBEB), Color(0xFF373739), Color(0xFF715895)), SpeechNotesPaletteColors(Color(0xFF000000), Color(0xFFE6E6EE), Color(0xFFBD93F9))),
    RehamEmber("reham-ember", SpeechNotesPaletteColors(Color(0xFFECECEC), Color(0xFF383536), Color(0xFF825656)), SpeechNotesPaletteColors(Color(0xFF120F11), Color(0xFFE9DDDF), Color(0xFFD9908F))),
    RehamForest("reham-forest", SpeechNotesPaletteColors(Color(0xFFECECEC), Color(0xFF353836), Color(0xFF56735F)), SpeechNotesPaletteColors(Color(0xFF0E1311), Color(0xFFDCE8E1), Color(0xFF90BF9E))),
    RehamGraphite("reham-graphite", SpeechNotesPaletteColors(Color(0xFFEBEBEB), Color(0xFF363637), Color(0xFF4C7777)), SpeechNotesPaletteColors(Color(0xFF000000), Color(0xFFE0E3E7), Color(0xFF7FC7C7))),
    RehamInk("reham-ink", SpeechNotesPaletteColors(Color(0xFFEBEBEB), Color(0xFF3A3A3A), Color(0xFF86734B)), SpeechNotesPaletteColors(Color(0xFF000000), Color(0xFFF0F0F2), Color(0xFFE0C07D))),
    RehamMatcha("reham-matcha", SpeechNotesPaletteColors(Color(0xFFEBEBEB), Color(0xFF363833), Color(0xFF5A6E37)), SpeechNotesPaletteColors(Color(0xFF000000), Color(0xFFDFE8D3), Color(0xFF96B75C))),
    RehamMint("reham-mint", SpeechNotesPaletteColors(Color(0xFFEBEBEB), Color(0xFF363839), Color(0xFF4B7F76)), SpeechNotesPaletteColors(Color(0xFF000000), Color(0xFFDFE8EC), Color(0xFF7DD3C5))),
    RehamMist("reham-mist", SpeechNotesPaletteColors(Color(0xFFECECEC), Color(0xFF383838), Color(0xFF7F6E54)), SpeechNotesPaletteColors(Color(0xFF0F0F0F), Color(0xFFE9E9E9), Color(0xFFD4B88C))),
    RehamNord("reham-nord", SpeechNotesPaletteColors(Color(0xFFEBEBEB), Color(0xFF343538), Color(0xFF52737D)), SpeechNotesPaletteColors(Color(0xFF000000), Color(0xFFD8DEE9), Color(0xFF88C0D0))),
    RehamObsidian("reham-obsidian", SpeechNotesPaletteColors(Color(0xFFEBEBEB), Color(0xFF383634), Color(0xFF826A41)), SpeechNotesPaletteColors(Color(0xFF000000), Color(0xFFE8E3D9), Color(0xFFD9B06C))),
    RehamOcean("reham-ocean", SpeechNotesPaletteColors(Color(0xFFEBECED), Color(0xFF35373A), Color(0xFF406B82)), SpeechNotesPaletteColors(Color(0xFF0A1018), Color(0xFFDDE7F0), Color(0xFF6BB3D9))),
    RehamPeach("reham-peach", SpeechNotesPaletteColors(Color(0xFFEBEBEB), Color(0xFF393630), Color(0xFF90653E)), SpeechNotesPaletteColors(Color(0xFF000000), Color(0xFFEFDFC8), Color(0xFFF0A868))),
    RehamQuantum("reham-quantum", SpeechNotesPaletteColors(Color(0xFFEBEBEB), Color(0xFF363637), Color(0xFF3A698F)), SpeechNotesPaletteColors(Color(0xFF000000), Color(0xFFE2E2E6), Color(0xFF61AFEF))),
    RehamRuby("reham-ruby", SpeechNotesPaletteColors(Color(0xFFEBEBEB), Color(0xFF383535), Color(0xFF863341)), SpeechNotesPaletteColors(Color(0xFF000000), Color(0xFFE9DCDE), Color(0xFFE0556D))),
    RehamSakura("reham-sakura", SpeechNotesPaletteColors(Color(0xFFEBEBEB), Color(0xFF3A3637), Color(0xFF895C6A)), SpeechNotesPaletteColors(Color(0xFF000000), Color(0xFFF0DFE4), Color(0xFFE59AB0))),
    RehamSolarized("reham-solarized", SpeechNotesPaletteColors(Color(0xFFEBEBEB), Color(0xFF232727), Color(0xFF19615B)), SpeechNotesPaletteColors(Color(0xFF000000), Color(0xFF93A1A1), Color(0xFF2AA198))),
    RehamSynth("reham-synth", SpeechNotesPaletteColors(Color(0xFFEBEBEB), Color(0xFF38353A), Color(0xFF994277)), SpeechNotesPaletteColors(Color(0xFF000000), Color(0xFFE8DEF2), Color(0xFFFF6EC7))),
    RehamTeal("reham-teal", SpeechNotesPaletteColors(Color(0xFFEBEBEB), Color(0xFF313534), Color(0xFF1C7A6D)), SpeechNotesPaletteColors(Color(0xFF000000), Color(0xFFCBDED9), Color(0xFF2ECCB5))),
    RehamViolet("reham-violet", SpeechNotesPaletteColors(Color(0xFFECECEC), Color(0xFF36363A), Color(0xFF675E91)), SpeechNotesPaletteColors(Color(0xFF0F0E16), Color(0xFFE3DFF0), Color(0xFFAB9DF2))),
    RehamVoid("reham-void", SpeechNotesPaletteColors(Color(0xFFEBEBEB), Color(0xFF333436), Color(0xFF496194)), SpeechNotesPaletteColors(Color(0xFF000000), Color(0xFFD4D8E3), Color(0xFF7AA2F7))),
    BlushOsyx("blush-osyx", SpeechNotesPaletteColors(Color(0xFFECEBEB), Color(0xFF302324), Color(0xFF6F4346)), SpeechNotesPaletteColors(Color(0xFF12080A), Color(0xFFCA9395), Color(0xFFB97074))),
    MalachiteOsyx("malachite-osyx", SpeechNotesPaletteColors(Color(0xFFEBECEC), Color(0xFF223432), Color(0xFF014541)), SpeechNotesPaletteColors(Color(0xFF00140E), Color(0xFF8ED7CF), Color(0xFF01736C))),
    SakuraOsyx("sakura-osyx", SpeechNotesPaletteColors(Color(0xFFEBECED), Color(0xFF3C3437), Color(0xFF864D5B)), SpeechNotesPaletteColors(Color(0xFF080E18), Color(0xFFFCD8E4), Color(0xFFE08098))),
    Cendre("cendre", SpeechNotesPaletteColors(Color(0xFFF2EDE7), Color(0xFF332820), Color(0xFFA94F2F)), SpeechNotesPaletteColors(Color(0xFF171311), Color(0xFFE6D5C2), Color(0xFFEA9875))),
    PaperWhite("paper-white", SpeechNotesPaletteColors(Color(0xFFFFFFFF), Color(0xFF202124), Color(0xFF245D90)), SpeechNotesPaletteColors(Color(0xFF1C1E20), Color(0xFFEAE7E2), Color(0xFF9CBEEA))),
    Ivory("ivory", SpeechNotesPaletteColors(Color(0xFFFFFCF2), Color(0xFF393329), Color(0xFF815B31)), SpeechNotesPaletteColors(Color(0xFF24211C), Color(0xFFEFE6D3), Color(0xFFD5AD70))),
    Parchment("parchment", SpeechNotesPaletteColors(Color(0xFFF2E7D1), Color(0xFF42382B), Color(0xFF74512F)), SpeechNotesPaletteColors(Color(0xFF29241C), Color(0xFFE7D5B6), Color(0xFFD6AA6C))),
    Sepia("sepia", SpeechNotesPaletteColors(Color(0xFFE9DBC0), Color(0xFF493727), Color(0xFF80532E)), SpeechNotesPaletteColors(Color(0xFF2C241D), Color(0xFFE0CAAC), Color(0xFFD0A16F))),
    DarkPaper("dark-paper", SpeechNotesPaletteColors(Color(0xFFE5E2DC), Color(0xFF333531), Color(0xFF496454)), SpeechNotesPaletteColors(Color(0xFF171A19), Color(0xFFDCDED7), Color(0xFFA1C2A4)));

    companion object {
        fun fromId(value: String?): SpeechNotesPalette =
            entries.firstOrNull { it.id == value } ?: Graphite
    }
}

@Composable
fun SpeechNotesTheme(
    mode: SpeechNotesThemeMode = SpeechNotesThemeMode.System,
    palette: SpeechNotesPalette = SpeechNotesPalette.Metal,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val useDarkColors = when (mode) {
        SpeechNotesThemeMode.System -> isSystemInDarkTheme()
        SpeechNotesThemeMode.Light -> false
        SpeechNotesThemeMode.Dark -> true
    }
    val colors = if (useDarkColors) palette.dark else palette.light
    val context = LocalContext.current
    val colorScheme = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (useDarkColors) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else if (palette == SpeechNotesPalette.Graphite) {
        graphiteColorScheme(useDarkColors)
    } else if (palette == SpeechNotesPalette.Metal) {
        metalColorScheme(useDarkColors)
    } else {
        colors.toColorScheme(useDarkColors)
    }
    MaterialTheme(
        colorScheme = colorScheme,
        typography = SpeechNotesTypography,
        shapes = SpeechNotesShapes,
        content = content,
    )
}

private fun metalColorScheme(dark: Boolean) = if (dark) SpeechNotesPalette.Metal.dark.toColorScheme(true).copy(
    surface = Color(0xFF14181C), background = Color(0xFF14181C),
    surfaceContainerLow = Color(0xFF1B2025), surfaceContainer = Color(0xFF22282E),
    surfaceContainerHigh = Color(0xFF303840), surfaceContainerHighest = Color(0xFF39434D),
    surfaceVariant = Color(0xFF39434D), onSurface = Color(0xFFE0E5EA), onBackground = Color(0xFFE0E5EA),
    onSurfaceVariant = Color(0xFFAAB8C3), primary = Color(0xFFB0CDDF), onPrimary = Color(0xFF173344),
    primaryContainer = Color(0xFF354956), onPrimaryContainer = Color(0xFFD4E8F4),
    secondary = Color(0xFFAAB8C3), outline = Color(0xFF76838D), error = Color(0xFFFFB4AB),
) else SpeechNotesPalette.Metal.light.toColorScheme(false).copy(
    primary = Color(0xFF365F75), onPrimary = Color.White,
    primaryContainer = Color(0xFFCEE5F4), onPrimaryContainer = Color(0xFF102F40),
    secondary = Color(0xFF506570), onSecondary = Color.White,
    surface = Color(0xFFF7F9FA), background = Color(0xFFF7F9FA),
    surfaceContainerLow = Color(0xFFF1F4F6), surfaceContainer = Color(0xFFEBEFF1),
    surfaceContainerHigh = Color(0xFFE4EAED), surfaceContainerHighest = Color(0xFFDCE4E8),
    surfaceVariant = Color(0xFFDCE4E8), onSurface = Color(0xFF191D20),
    onSurfaceVariant = Color(0xFF404C53), outline = Color(0xFF707D85),
)

private fun graphiteColorScheme(dark: Boolean) = if (dark) SpeechNotesPalette.Graphite.dark.toColorScheme(true).copy(
    primary = Color(0xFFDEDEDE), onPrimary = Color(0xFF202020),
    primaryContainer = Color(0xFF383838), onPrimaryContainer = Color(0xFFEEEEEE),
    secondary = Color(0xFFCCCCCC), onSecondary = Color(0xFF202020),
    secondaryContainer = Color(0xFF383838), onSecondaryContainer = Color(0xFFEEEEEE),
    tertiary = Color(0xFFCCCCCC), onTertiary = Color(0xFF202020),
    tertiaryContainer = Color(0xFF383838), onTertiaryContainer = Color(0xFFEEEEEE),
    background = Color(0xFF151515), onBackground = Color(0xFFECECEC),
    surface = Color(0xFF151515), onSurface = Color(0xFFECECEC),
    surfaceVariant = Color(0xFF353535), onSurfaceVariant = Color(0xFFAAAAAA),
    surfaceContainerLow = Color(0xFF1B1B1B), surfaceContainer = Color(0xFF222222),
    surfaceContainerHigh = Color(0xFF292929), surfaceContainerHighest = Color(0xFF353535),
    outline = Color(0xFF777777), error = Color(0xFFFFB4AB),
    surfaceTint = Color(0xFFDEDEDE),
) else SpeechNotesPalette.Graphite.light.toColorScheme(false).copy(
    primary = Color(0xFF333333), onPrimary = Color.White,
    primaryContainer = Color(0xFFDDDDDB), onPrimaryContainer = Color(0xFF202020),
    secondary = Color(0xFF555555), onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDDDDB), onSecondaryContainer = Color(0xFF202020),
    tertiary = Color(0xFF555555), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFDDDDDB), onTertiaryContainer = Color(0xFF202020),
    background = Color(0xFFF8F8F7), onBackground = Color(0xFF202020),
    surface = Color(0xFFF8F8F7), onSurface = Color(0xFF202020),
    surfaceVariant = Color(0xFFDEDEDC), onSurfaceVariant = Color(0xFF666666).ensureContrastAgainst(Color(0xFFDEDEDC)),
    surfaceContainerLow = Color(0xFFF3F3F2), surfaceContainer = Color(0xFFEEEEEC),
    surfaceContainerHigh = Color(0xFFEAEAE8), surfaceContainerHighest = Color(0xFFDEDEDC),
    outline = Color(0xFF808080), error = Color(0xFFBA1A1A),
    surfaceTint = Color(0xFF333333),
)

private fun SpeechNotesPaletteColors.toColorScheme(isDark: Boolean) = if (isDark) {
    val surface = background
    val surfaceVariant = surface.blendToward(text, 0.08f)
    val surfaceContainerHighest = surface.blendToward(text, 0.17f)
    val primaryContainer = surface.blendToward(accent, 0.28f)
    val secondary = accent.blendToward(text, 0.22f)
    val tertiary = accent.blendToward(text, 0.42f)
    darkColorScheme(
        primary = accent,
        onPrimary = accent.contentColor(),
        primaryContainer = primaryContainer,
        onPrimaryContainer = primaryContainer.contentColor(),
        inversePrimary = accent.blendToward(text, 0.30f),
        secondary = secondary,
        onSecondary = secondary.contentColor(),
        secondaryContainer = surface.blendToward(secondary, 0.24f),
        onSecondaryContainer = surface.blendToward(secondary, 0.24f).contentColor(),
        tertiary = tertiary,
        onTertiary = tertiary.contentColor(),
        tertiaryContainer = surface.blendToward(tertiary, 0.24f),
        onTertiaryContainer = surface.blendToward(tertiary, 0.24f).contentColor(),
        background = background,
        onBackground = text,
        surface = surface,
        onSurface = text,
        surfaceVariant = surfaceVariant,
        onSurfaceVariant = text.ensureContrastAgainst(surfaceContainerHighest),
        surfaceTint = accent,
        inverseSurface = text,
        inverseOnSurface = background,
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        outline = text.blendToward(background, 0.38f),
        outlineVariant = text.blendToward(background, 0.72f),
        scrim = Color.Black,
        surfaceBright = surface.blendToward(text, 0.16f),
        surfaceDim = surface.blendToward(Color.Black, 0.16f),
        surfaceContainer = surface.blendToward(text, 0.06f),
        surfaceContainerHigh = surface.blendToward(text, 0.12f),
        surfaceContainerHighest = surfaceContainerHighest,
        surfaceContainerLow = surface.blendToward(text, 0.03f),
        surfaceContainerLowest = surface.blendToward(Color.Black, 0.08f),
    )
} else {
    val surface = background
    val surfaceVariant = surface.blendToward(text, 0.06f)
    val surfaceContainerHighest = surface.blendToward(text, 0.09f)
    val primaryContainer = surface.blendToward(accent, 0.14f)
    val secondary = accent.blendToward(text, 0.20f)
    val tertiary = accent.blendToward(text, 0.40f)
    lightColorScheme(
        primary = accent,
        onPrimary = accent.contentColor(),
        primaryContainer = primaryContainer,
        onPrimaryContainer = primaryContainer.contentColor(),
        inversePrimary = accent.blendToward(Color.White, 0.28f),
        secondary = secondary,
        onSecondary = secondary.contentColor(),
        secondaryContainer = surface.blendToward(secondary, 0.12f),
        onSecondaryContainer = surface.blendToward(secondary, 0.12f).contentColor(),
        tertiary = tertiary,
        onTertiary = tertiary.contentColor(),
        tertiaryContainer = surface.blendToward(tertiary, 0.12f),
        onTertiaryContainer = surface.blendToward(tertiary, 0.12f).contentColor(),
        background = background,
        onBackground = text,
        surface = surface,
        onSurface = text,
        surfaceVariant = surfaceVariant,
        onSurfaceVariant = text.ensureContrastAgainst(surfaceContainerHighest),
        surfaceTint = accent,
        inverseSurface = text,
        inverseOnSurface = background,
        error = Color(0xFFBA1A1A),
        onError = Color.White,
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
        outline = text.blendToward(background, 0.48f),
        outlineVariant = text.blendToward(background, 0.78f),
        scrim = Color.Black,
        surfaceBright = surface,
        surfaceDim = surface.blendToward(text, 0.10f),
        surfaceContainer = surface.blendToward(text, 0.025f),
        surfaceContainerHigh = surface.blendToward(text, 0.06f),
        surfaceContainerHighest = surfaceContainerHighest,
        surfaceContainerLow = surface.blendToward(text, 0.012f),
        surfaceContainerLowest = Color.White,
    )
}

private fun Color.blendToward(other: Color, fraction: Float): Color = Color(
    red = red + (other.red - red) * fraction,
    green = green + (other.green - green) * fraction,
    blue = blue + (other.blue - blue) * fraction,
    alpha = alpha + (other.alpha - alpha) * fraction,
)

private fun Color.contentColor(): Color {
    val blackContrast = (luminance() + 0.05f) / 0.05f
    val whiteContrast = 1.05f / (luminance() + 0.05f)
    return if (blackContrast >= whiteContrast) Color.Black else Color.White
}

private fun Color.ensureContrastAgainst(background: Color, minimumRatio: Float = 4.5f): Color {
    if (contrastRatioWith(background) >= minimumRatio) return this

    val blackContrast = Color.Black.contrastRatioWith(background)
    val whiteContrast = Color.White.contrastRatioWith(background)
    val target = if (blackContrast >= whiteContrast) Color.Black else Color.White
    var low = 0f
    var high = 1f
    repeat(16) {
        val middle = (low + high) / 2f
        if (blendToward(target, middle).contrastRatioWith(background) >= minimumRatio) {
            high = middle
        } else {
            low = middle
        }
    }
    return blendToward(target, high)
}

private fun Color.contrastRatioWith(other: Color): Float {
    val lighter = maxOf(luminance(), other.luminance())
    val darker = minOf(luminance(), other.luminance())
    return (lighter + 0.05f) / (darker + 0.05f)
}

private val SpeechNotesTypography = Typography(
    headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.Normal),
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Normal),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
)

private val SpeechNotesShapes = Shapes(
    extraSmall = SpeechNotesDesignTokens.shapes.extraSmall,
    small = SpeechNotesDesignTokens.shapes.small,
    medium = SpeechNotesDesignTokens.shapes.medium,
    large = SpeechNotesDesignTokens.shapes.large,
    extraLarge = SpeechNotesDesignTokens.shapes.extraLarge,
)
