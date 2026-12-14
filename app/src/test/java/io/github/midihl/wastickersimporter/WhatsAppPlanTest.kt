package io.github.midihl.wastickersimporter

import io.github.midihl.wastickersimporter.model.PackManifest
import io.github.midihl.wastickersimporter.model.StickerEntry
import io.github.midihl.wastickersimporter.model.WhatsAppPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsAppPlanTest {
    private fun pack(count: Int, animated: (Int) -> Boolean = { false }) = PackManifest(
        "original", "Panda", "Author", "cover.png", imageDataVersion = "17",
        stickers = List(count) { index -> StickerEntry("$index.webp", listOf("🐼"), animated = animated(index)) }
    )

    private fun plan(source: PackManifest) = WhatsAppPlan.create(source, "Static", "Animated")

    @Test fun boundariesAndShortTails() {
        val cases = mapOf(
            0 to emptyList(), 1 to emptyList(), 2 to emptyList(), 3 to listOf(3), 30 to listOf(30),
            31 to listOf(28, 3), 32 to listOf(29, 3), 33 to listOf(30, 3), 60 to listOf(30, 30),
            61 to listOf(30, 28, 3), 62 to listOf(30, 29, 3), 90 to listOf(30, 30, 30),
            91 to listOf(30, 30, 28, 3)
        )
        for ((count, expected) in cases) {
            val result = plan(pack(count))
            assertEquals("count=$count", expected, result.parts.map { it.stickerCount })
            assertEquals(if (count in 1..2) mapOf("Static" to count) else emptyMap(), result.tooSmall)
        }
    }

    @Test fun keepsEveryStickerInOrderAndUsesTheMinimumNumberOfPacks() {
        for (count in 3..500) {
            val source = pack(count) { true }
            val parts = plan(source).parts
            assertEquals((count + 29) / 30, parts.size)
            assertEquals(parts.size, parts.map { it.identifier }.distinct().size)
            assertEquals(source.stickers, parts.flatMap { it.stickers })
            assertEquals(source.identifier, parts.first().identifier)
            assertTrue(parts.all { it.animatedStickerPack && it.stickerCount in 3..30 })
            assertEquals(count, source.stickerCount)
        }
        assertEquals(listOf("Panda", "Panda (2)", "Panda (3)", "Panda (4)"), plan(pack(91)).parts.map { it.name })
    }

    @Test fun mixedTypesKeepRelativeOrderAndNumberIndependently() {
        val source = pack(63) { it % 2 == 0 }
        val parts = plan(source).parts
        assertEquals(listOf(29, 3, 28, 3), parts.map { it.stickerCount })
        assertEquals(listOf("Panda · Animated", "Panda · Animated (2)", "Panda · Static", "Panda · Static (2)"), parts.map { it.name })
        assertEquals(4, parts.map { it.identifier }.distinct().size)
        assertEquals(parts.map { it.identifier }, WhatsAppPlan.create(source.copy(name = "新名称"), "静态", "动态").parts.map { it.identifier })
        assertTrue(parts.all { it.groupId == source.identifier && it.imageDataVersion == "17" && it.trayImageFile == "cover.png" })
        for (animated in listOf(false, true)) {
            assertEquals(source.stickers.filter { it.animated == animated },
                parts.filter { it.animatedStickerPack == animated }.flatMap { it.stickers })
        }
        assertEquals("Panda", source.name)
        assertEquals(63, source.stickerCount)
        assertTrue(source.containsAnimation)
        assertFalse(source.animatedStickerPack)
    }

    @Test fun incompleteGroupsAreReportedWithoutPaddingOrDroppingTheOtherGroup() {
        val partial = plan(pack(32) { it < 2 })
        assertEquals(mapOf("Animated" to 2), partial.tooSmall)
        assertEquals(30, partial.parts.single().stickerCount)
        assertEquals("Panda · Static", partial.parts.single().name)
        val neither = plan(pack(3) { it == 0 })
        assertEquals(mapOf("Animated" to 1, "Static" to 2), neither.tooSmall)
        assertTrue(neither.parts.isEmpty())
    }

    @Test fun preservesLongNameSuffixesAndLegacyAnimationFlags() {
        for (name in listOf("a".repeat(150), "中文".repeat(100), "🎨".repeat(100))) {
            val source = pack(65) { it % 2 == 0 }.copy(name = name)
            val parts = WhatsAppPlan.create(source, "静态", "动态").parts
            assertTrue(parts.all { it.name.length <= 128 && it.name.toByteArray().toString(Charsets.UTF_8) == it.name })
            assertTrue(parts.last().name.endsWith(" · 静态 (2)"))
            assertEquals(parts.size, parts.map { it.name }.distinct().size)
        }
        val splitSurrogate = WhatsAppPlan.create(pack(3).copy(name = "🎨".repeat(63)), "静态", "动态").parts.single().name
        assertFalse(splitSurrogate.last().isHighSurrogate())
        assertFalse(splitSurrogate.contains('\uFFFD'))
        assertTrue(plan(pack(3).copy(animatedStickerPack = true)).parts.single().animatedStickerPack)
    }
}
