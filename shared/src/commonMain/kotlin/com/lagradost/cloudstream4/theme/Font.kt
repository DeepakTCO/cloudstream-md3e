package com.lagradost.cloudstream4.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import com.lagradost.cloudstream4.generated.resources.Res
import com.lagradost.cloudstream4.generated.resources.nunito_black
import com.lagradost.cloudstream4.generated.resources.nunito_blackitalic
import com.lagradost.cloudstream4.generated.resources.nunito_bold
import com.lagradost.cloudstream4.generated.resources.nunito_bolditalic
import com.lagradost.cloudstream4.generated.resources.nunito_extrabold
import com.lagradost.cloudstream4.generated.resources.nunito_extrabolditalic
import com.lagradost.cloudstream4.generated.resources.nunito_extralight
import com.lagradost.cloudstream4.generated.resources.nunito_extralightitalic
import com.lagradost.cloudstream4.generated.resources.nunito_italic
import com.lagradost.cloudstream4.generated.resources.nunito_light
import com.lagradost.cloudstream4.generated.resources.nunito_lightitalic
import com.lagradost.cloudstream4.generated.resources.nunito_medium
import com.lagradost.cloudstream4.generated.resources.nunito_mediumitalic
import com.lagradost.cloudstream4.generated.resources.nunito_regular
import com.lagradost.cloudstream4.generated.resources.nunito_semibold
import com.lagradost.cloudstream4.generated.resources.nunito_semibolditalic
import org.jetbrains.compose.resources.Font

object AppFont {
    val nunito @Composable get() = FontFamily(
        Font(Res.font.nunito_extralight, weight = FontWeight.W100, style = FontStyle.Normal),
        Font(Res.font.nunito_extralightitalic, weight = FontWeight.W100, style = FontStyle.Italic),

        Font(Res.font.nunito_extralight, weight = FontWeight.W200, style = FontStyle.Normal),
        Font(Res.font.nunito_extralightitalic, weight = FontWeight.W200, style = FontStyle.Italic),

        Font(Res.font.nunito_light, weight = FontWeight.W300, style = FontStyle.Normal),
        Font(Res.font.nunito_lightitalic, weight = FontWeight.W300, style = FontStyle.Italic),

        Font(Res.font.nunito_regular, weight = FontWeight.W400, style = FontStyle.Normal),
        Font(Res.font.nunito_italic, weight = FontWeight.W400, style = FontStyle.Italic),

        Font(Res.font.nunito_medium, weight = FontWeight.W500, style = FontStyle.Normal),
        Font(Res.font.nunito_mediumitalic, weight = FontWeight.W500, style = FontStyle.Italic),

        Font(Res.font.nunito_semibold, weight = FontWeight.W600, style = FontStyle.Normal),
        Font(Res.font.nunito_semibolditalic, weight = FontWeight.W600, style = FontStyle.Italic),

        Font(Res.font.nunito_bold, weight = FontWeight.W700, style = FontStyle.Normal),
        Font(Res.font.nunito_bolditalic, weight = FontWeight.W700, style = FontStyle.Italic),

        Font(Res.font.nunito_extrabold, weight = FontWeight.W800, style = FontStyle.Normal),
        Font(Res.font.nunito_extrabolditalic, weight = FontWeight.W800, style = FontStyle.Italic),

        Font(Res.font.nunito_black, weight = FontWeight.W900, style = FontStyle.Normal),
        Font(Res.font.nunito_blackitalic, weight = FontWeight.W900, style = FontStyle.Italic),
    )

    // Keep alias so any existing callers also resolve to Nunito.
    val googleSans @Composable get() = nunito

    private val defaultTypography = Typography()
    val typography @Composable get() =
        nunito.let { fontFamily ->
            val lineHeight = 1.3.em
            Typography(
                displayLarge = defaultTypography.displayLarge.copy(
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.Bold,
                    lineHeight = lineHeight,
                ),
                displayMedium = defaultTypography.displayMedium.copy(
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.Bold,
                    lineHeight = lineHeight,
                ),
                displaySmall = defaultTypography.displaySmall.copy(
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.Bold,
                    lineHeight = lineHeight,
                ),

                headlineLarge = defaultTypography.headlineLarge.copy(
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.Bold,
                    lineHeight = lineHeight,
                ),
                headlineMedium = defaultTypography.headlineMedium.copy(
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.Bold,
                    lineHeight = lineHeight,
                ),
                headlineSmall = defaultTypography.headlineSmall.copy(
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.Bold,
                    lineHeight = lineHeight,
                ),

                titleLarge = defaultTypography.titleLarge.copy(
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.Bold,
                    lineHeight = lineHeight,
                ),
                titleMedium = defaultTypography.titleMedium.copy(
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = lineHeight,
                ),
                titleSmall = defaultTypography.titleSmall.copy(
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.Medium,
                    lineHeight = lineHeight,
                ),

                bodyLarge = defaultTypography.bodyLarge.copy(
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.Normal,
                    lineHeight = lineHeight,
                ),
                bodyMedium = defaultTypography.bodyMedium.copy(
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.Normal,
                    lineHeight = lineHeight,
                ),
                bodySmall = defaultTypography.bodySmall.copy(
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.Normal,
                    lineHeight = lineHeight,
                ),

                labelLarge = defaultTypography.labelLarge.copy(
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.Medium,
                    lineHeight = lineHeight,
                ),
                labelMedium = defaultTypography.labelMedium.copy(
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.Medium,
                    lineHeight = lineHeight,
                ),
                labelSmall = defaultTypography.labelSmall.copy(
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.Medium,
                    lineHeight = lineHeight,
                ),
            )
        }
}
