package com.eza.hyperglow.ui

import androidx.compose.ui.graphics.vector.ImageVector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LucideIconsRegistryTest {
    @Test
    fun everyRegistryEntryMaterializesWithSourceGeometryAndName() {
        val entries: Map<String, ImageVector> = mapOf(
            "House" to LucideIcons.House,
            "Settings" to LucideIcons.Settings,
            "Download" to LucideIcons.Download,
            "BadgeCheck" to LucideIcons.BadgeCheck,
            "Info" to LucideIcons.Info,
            "MoonStar" to LucideIcons.MoonStar,
            "Lock" to LucideIcons.Lock,
            "Activity" to LucideIcons.Activity,
            "Bug" to LucideIcons.Bug,
            "RefreshCw" to LucideIcons.RefreshCw,
            "EyeOff" to LucideIcons.EyeOff,
            "SquareStack" to LucideIcons.SquareStack,
            "FileDown" to LucideIcons.FileDown,
            "FileUp" to LucideIcons.FileUp,
            "Music" to LucideIcons.Music,
            "ExternalLink" to LucideIcons.ExternalLink,
            "Globe" to LucideIcons.Globe,
            "Palette" to LucideIcons.Palette,
            "Pause" to LucideIcons.Pause,
            "Power" to LucideIcons.Power,
            "Clock" to LucideIcons.Clock,
            "TimerReset" to LucideIcons.TimerReset,
            "Lightbulb" to LucideIcons.Lightbulb,
            "Move" to LucideIcons.Move,
            "UnfoldHorizontal" to LucideIcons.UnfoldHorizontal,
            "UnfoldVertical" to LucideIcons.UnfoldVertical,
            "Layers" to LucideIcons.Layers,
            "TextAlignCenter" to LucideIcons.TextAlignCenter,
            "WholeWord" to LucideIcons.WholeWord,
            "SunMedium" to LucideIcons.SunMedium,
            "Rows3" to LucideIcons.Rows3,
            "Disc3" to LucideIcons.Disc3,
            "ALargeSmall" to LucideIcons.ALargeSmall,
            "Baseline" to LucideIcons.Baseline,
            "Type" to LucideIcons.Type,
            "WandSparkles" to LucideIcons.WandSparkles,
            "Sparkle" to LucideIcons.Sparkle,
            "RectangleHorizontal" to LucideIcons.RectangleHorizontal,
            "RotateCcw" to LucideIcons.RotateCcw,
            "ChevronLeft" to LucideIcons.ChevronLeft,
            "Minus" to LucideIcons.Minus,
            "Plus" to LucideIcons.Plus
        )
        assertEquals(42, entries.size)
        for ((propertyName, vector) in entries) {
            // Reading any property forces lazy materialization, so a malformed
            // path string surfaces here as a parse failure rather than later.
            assertEquals(24f, vector.viewportWidth, 0f)
            assertEquals(24f, vector.viewportHeight, 0f)
            assertTrue(vector.name.isNotBlank())
            assertEquals(
                "property $propertyName must be the PascalCase form of ${vector.name}",
                "Lucide.$propertyName",
                vector.name
            )
        }
    }

    @Test
    fun glowRowUsesSingularSparkleReservedPluralStaysOut() {
        // Principle 4 of B3: plural "sparkles" is reserved as the Spicy EX AI identity,
        // so the glow row materializes the singular sparkle file.
        assertEquals("Lucide.Sparkle", LucideIcons.Sparkle.name)
        assertEquals("Lucide.WandSparkles", LucideIcons.WandSparkles.name)
    }

    /**
     * `addPathNodes` accepts malformed geometry and draws something else, so materializing an icon
     * proves nothing about its shape. Splitting a literal between two numbers (`4.78` + `4 4`)
     * reads as `4.784 4`; the grammar check catches the result and the single-literal rule the cause.
     */
    @Test
    fun everyPathIsOneLiteralWithValidSvgGrammar() {
        val source = listOf("app/$ICONS_SOURCE", ICONS_SOURCE).map(::File).first(File::isFile).readText()
        val calls = Regex("""addPathNodes\(([^)]*)\)""").findAll(source).map { it.groupValues[1].trim() }.toList()
        assertTrue("expected the icon table, found ${calls.size} paths", calls.size >= 100)
        val problems = calls.mapNotNull { argument ->
            val literal = Regex("^\"([^\"]*)\"$").find(argument)?.groupValues?.get(1)
            val problem = if (literal == null) "not a single literal" else svgPathProblem(literal)
            problem?.let { "$it: ${argument.take(60)}" }
        }
        assertEquals(emptyList<String>(), problems)
    }

    @Test
    fun svgGrammarCheckRejectsTheRecordedSplitDefects() {
        assertEquals(null, svgPathProblem("M3 10a2 2 0 0 1 .709-1.528l7-6a2 2 0 012.582 0z"))
        assertTrue(svgPathProblem("M9 9a4 4 0 0 1-4.77 4.784 4 0 0 1-6.75 0") != null)
        assertTrue(svgPathProblem("M9 9A22 0 0 1 4.49 12") != null)
        assertTrue(svgPathProblem("M9 8.2688.268") != null)
        assertTrue(svgPathProblem("10 10h4") != null)
        // Fused into two numbers of the right count, so only the precision gives it away.
        assertTrue(svgPathProblem("M9 9l-5.5581.051") != null)
    }

    private fun svgPathProblem(path: String): String? {
        if (path.firstOrNull()?.lowercaseChar() != 'm') return "must start with a move"
        for (match in Regex("([a-zA-Z])([^a-zA-Z]*)").findAll(path)) {
            val command = match.groupValues[1]
            val arity = SVG_ARITY[command.lowercase()] ?: return "unknown command $command"
            val body = match.groupValues[2]
            var index = 0
            var count = 0
            while (true) {
                while (index < body.length && body[index] in " ,\n") index++
                if (index >= body.length) break
                if (arity == 7 && count % 7 in 3..4) {
                    if (body[index] !in "01") return "$command has a bad arc flag"
                    index++
                } else {
                    val number = SVG_NUMBER.find(body, index)?.takeIf { it.range.first == index }
                        ?: return "$command has a bad number"
                    if (number.value.substringAfter('.', "").length > MAX_DECIMALS) {
                        return "$command has a fused number ${number.value}"
                    }
                    index = number.range.last + 1
                }
                count++
            }
            val valid = if (arity == 0) count == 0 else count > 0 && count % arity == 0
            if (!valid) return "$command has $count arguments"
        }
        return null
    }

    private companion object {
        const val ICONS_SOURCE = "src/main/java/com/eza/hyperglow/ui/LucideIcons.kt"
        /** Lucide writes at most three decimals; more means two numbers ran together. */
        const val MAX_DECIMALS = 3
        val SVG_NUMBER = Regex("""[+-]?(?:\d+\.?\d*|\.\d+)""")
        val SVG_ARITY = mapOf(
            "m" to 2, "l" to 2, "h" to 1, "v" to 1, "c" to 6,
            "s" to 4, "q" to 4, "t" to 2, "a" to 7, "z" to 0
        )
    }
}
