package gay.ian.bookworms.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.tv.material3.LocalTextStyle
import gay.ian.bookworms.domain.Book
import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The lightest ground behind book text in the dark appearance, or the darkest in the light one,
 * where the text is not on a known surface. [HouseOfLeaves] fits its blue to this ground.
 */
internal val LocalBookTextGround = staticCompositionLocalOf { HouseOfLeaves.DARK_GROUND }

/**
 * A book's own text, such as its title, description, or a review of it. For House of Leaves alone
 * ([HouseOfLeaves.isNovel]), each "house" is in the novel's blue, fitted to [LocalBookTextGround];
 * any other book's text, including a title with "house" in it, is plain [Text]. TalkBack reads the
 * text unchanged. The lettered text is remembered, so recomposition does not rebuild it.
 */
@Composable
internal fun BookText(
    text: String,
    book: Book?,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    textAlign: TextAlign? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    minLines: Int = 1,
    onTextLayout: (TextLayoutResult) -> Unit = {},
    style: TextStyle = LocalTextStyle.current,
) {
    if (book == null || !HouseOfLeaves.isNovel(book)) {
        Text(text, modifier, color, fontSize, fontWeight = fontWeight, textAlign = textAlign, lineHeight = lineHeight, overflow = overflow,
            softWrap = softWrap, maxLines = maxLines, minLines = minLines, onTextLayout = onTextLayout, style = style)
        return
    }
    val ground = LocalBookTextGround.current
    val size = fontSize.takeIf { it.isSp } ?: style.fontSize.takeIf { it.isSp } ?: 16.sp
    // As on iOS, the glow's radius is a share of the line's height, about 1.2 times the font size.
    val radius = with(LocalDensity.current) { size.toPx() } * 1.2f * HouseOfLeaves.GLOW_RADIUS
    val lettered = remember(text, ground, radius) { HouseOfLeaves.annotate(text, HouseOfLeaves.lettering(ground), radius) }
    Text(lettered, modifier, color, fontSize, fontWeight = fontWeight, textAlign = textAlign, lineHeight = lineHeight, overflow = overflow,
        softWrap = softWrap, maxLines = maxLines, minLines = minLines, onTextLayout = onTextLayout, style = style)
}

/** Recognizes Mark Z. Danielewski's House of Leaves and letters its "house" as the novel does. */
internal object HouseOfLeaves {
    /** The blue the novel prints "house" in. */
    val NOVEL_BLUE = Color(0xFF6570AE)
    /** The surface variant of the dark appearance, lighter than its wall, background, and surfaces. */
    val DARK_GROUND = Color(0xFF36332E)
    /** The glow's opacity where it is strongest, under the word's strokes. */
    const val GLOW_OPACITY = .35f
    /** The glow's radius as a share of the line's height. */
    const val GLOW_RADIUS = .15f

    private val HOUSE = Regex("""\bhouse(?:s|['’]s)?\b""", RegexOption.IGNORE_CASE)

    /**
     * Whether `book` is House of Leaves by Mark Z. Danielewski, in any edition. The author must
     * name Danielewski, and the title must be "House of Leaves" in any case, ignoring a subtitle
     * after a colon or dash and an edition note in parentheses or brackets. Editions carry
     * different IDs, so the ID plays no part.
     */
    fun isNovel(book: Book): Boolean {
        // The author check fails first for nearly every book, so it comes first.
        if (!book.author.contains("danielewski", ignoreCase = true)) return false
        return book.title.takeWhile { it !in ":—–-([" }.trim().equals("house of leaves", ignoreCase = true)
    }

    /**
     * The ranges of the word "house" in `text`, in any case, with a plural or possessive ending:
     * "House", "HOUSE", "houses", or "house's". A word that only contains it, such as "household"
     * or "lighthouse", has none.
     */
    fun houseRanges(text: String): List<IntRange> = HOUSE.findAll(text).map { it.range }.toList()

    /** The blue for "house" on a ground, and whether a faint white glow sits behind it. */
    data class Lettering(val blue: Color, val glows: Boolean)

    /**
     * How "house" is lettered on `ground`: the novel's blue, moved as little as legibility needs.
     * The blue keeps #6570AE's hue and moves in OKLab lightness, in steps of 0.01, toward black or
     * white, whichever contrasts more with `ground`, until it reaches WCAG 4.5:1 and APCA Lc 60.
     * It stays the novel's blue on white, darkens on cream, and lightens on dark grounds.
     *
     * The glow lightens the ground beside the strokes, which adds contrast only behind a blue
     * darker than its ground, so only that blue glows. On a ground no lightness of the blue
     * reaches, the word takes the plain ink.
     */
    fun lettering(ground: Color): Lettering {
        val ink = if (contrast(ground, Color.Black) >= contrast(ground, Color.White)) Color.Black else Color.White
        val lightens = oklab(ink).first > oklab(ground).first
        val (l, a, b) = oklab(NOVEL_BLUE)
        var lightness = l
        while (lightness in 0.0..1.0) {
            val blue = fromOklab(lightness, a, b)
            if (passes(blue, ground)) return Lettering(blue, !lightens)
            lightness += if (lightens) .01 else -.01
        }
        return Lettering(ink, !lightens)
    }

    /** `text` with each "house" in `lettering`'s blue and, when it glows, a white glow of `glowRadius` pixels. */
    fun annotate(text: String, lettering: Lettering, glowRadius: Float): AnnotatedString = buildAnnotatedString {
        append(text)
        val word = SpanStyle(color = lettering.blue, shadow = if (lettering.glows) Shadow(Color.White.copy(alpha = GLOW_OPACITY), Offset.Zero, glowRadius) else null)
        houseRanges(text).forEach { addStyle(word, it.first, it.last + 1) }
    }

    /** Whether `color` reaches WCAG 4.5:1 and APCA Lc 60 as text on `ground`. */
    fun passes(color: Color, ground: Color) = contrast(color, ground) >= 4.5 && abs(apca(color, ground)) >= 60

    /** The WCAG 2 contrast ratio of two colors. */
    fun contrast(first: Color, second: Color): Double {
        fun luminance(color: Color): Double {
            fun linear(channel: Int) = (channel / 255.0).let { if (it <= .04045) it / 12.92 else ((it + .055) / 1.055).pow(2.4) }
            val (r, g, b) = channels(color)
            return .2126 * linear(r) + .7152 * linear(g) + .0722 * linear(b)
        }
        val upper = maxOf(luminance(first), luminance(second))
        val lower = minOf(luminance(first), luminance(second))
        return (upper + .05) / (lower + .05)
    }

    /** APCA (SAPC-4, 0.1.9 constants) lightness contrast: positive for dark text on light, negative for light text on dark. */
    fun apca(text: Color, background: Color): Double {
        fun y(color: Color): Double {
            val (r, g, b) = channels(color)
            fun linear(channel: Int) = (channel / 255.0).pow(2.4)
            val value = .2126729 * linear(r) + .7151522 * linear(g) + .0721750 * linear(b)
            return if (value < .022) value + (.022 - value).pow(1.414) else value
        }
        val yt = y(text)
        val yb = y(background)
        return if (yb > yt) {
            val s = (yb.pow(.56) - yt.pow(.57)) * 1.14
            if (s < .1) 0.0 else (s - .027) * 100
        } else {
            val s = (yb.pow(.65) - yt.pow(.62)) * 1.14
            if (s > -.1) 0.0 else (s + .027) * 100
        }
    }

    /** OKLab (Björn Ottosson) lightness, a, and b of an sRGB color. */
    private fun oklab(color: Color): Triple<Double, Double, Double> {
        fun linear(channel: Int) = (channel / 255.0).let { if (it <= .04045) it / 12.92 else ((it + .055) / 1.055).pow(2.4) }
        val (red, green, blue) = channels(color)
        val r = linear(red); val g = linear(green); val b = linear(blue)
        val l = cbrt(.4122214708 * r + .5363325363 * g + .0514459929 * b)
        val m = cbrt(.2119034982 * r + .6806995451 * g + .1073969566 * b)
        val s = cbrt(.0883024619 * r + .2817188376 * g + .6299787005 * b)
        return Triple(.2104542553 * l + .7936177850 * m - .0040720468 * s, 1.9779984951 * l - 2.4285922050 * m + .4505937099 * s,
            .0259040371 * l + .7827717662 * m - .8086757660 * s)
    }

    /** The sRGB color of an OKLab value, with each channel clamped into gamut. */
    private fun fromOklab(lightness: Double, a: Double, b: Double): Color {
        val l = (lightness + .3963377774 * a + .2158037573 * b).pow(3)
        val m = (lightness - .1055613458 * a - .0638541728 * b).pow(3)
        val s = (lightness - .0894841775 * a - 1.2914855480 * b).pow(3)
        fun srgb(x: Double): Int {
            val c = x.coerceIn(0.0, 1.0)
            return ((if (c <= .0031308) c * 12.92 else 1.055 * c.pow(1 / 2.4) - .055) * 255).roundToInt()
        }
        return Color(srgb(4.0767416621 * l - 3.3077115913 * m + .2309699292 * s), srgb(-1.2684380046 * l + 2.6097574011 * m - .3413193965 * s),
            srgb(-.0041960863 * l - .7034186147 * m + 1.7076147010 * s))
    }

    private fun channels(color: Color) = Triple((color.red * 255).roundToInt(), (color.green * 255).roundToInt(), (color.blue * 255).roundToInt())
}
