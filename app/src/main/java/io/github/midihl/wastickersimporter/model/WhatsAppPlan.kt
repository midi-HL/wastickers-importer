package io.github.midihl.wastickersimporter.model

data class WhatsAppPlan(val parts: List<PackManifest>, val tooSmall: Map<String, Int>) {
    companion object {
        private const val MIN = 3
        private const val MAX = 30

        fun create(source: PackManifest, staticLabel: String, animatedLabel: String): WhatsAppPlan {
            val groups = source.stickers.groupBy { it.animated || source.animatedStickerPack }
            val hash by lazy { StickerNames.shortHash(source.identifier.toByteArray()) }
            val parts = mutableListOf<PackManifest>()
            val tooSmall = mutableMapOf<String, Int>()
            for ((animated, stickers) in groups) {
                val label = if (animated) animatedLabel else staticLabel
                if (stickers.size < MIN) {
                    tooSmall[label] = stickers.size
                    continue
                }
                val type = if (animated) "a" else "s"
                val mixed = groups.size > 1
                val count = (stickers.size + MAX - 1) / MAX
                var offset = 0
                repeat(count) { index ->
                    val remaining = stickers.size - offset
                    val size = minOf(MAX, remaining - (count - index - 1) * MIN)
                    val suffix = (if (mixed) " · $label" else "") + (if (index > 0) " (${index + 1})" else "")
                    val identifier = if (!mixed && index == 0) source.identifier else {
                        "wa-$hash-$type-${index + 1}"
                    }
                    parts += source.copy(
                        identifier = identifier,
                        name = StickerNames.withSuffix(source.name, suffix),
                        groupId = source.identifier,
                        animatedStickerPack = animated,
                        stickers = stickers.subList(offset, offset + size),
                        trayIndex = -1,
                        partIndex = index,
                        partCount = count
                    )
                    offset += size
                }
            }
            return WhatsAppPlan(parts, tooSmall)
        }
    }
}
