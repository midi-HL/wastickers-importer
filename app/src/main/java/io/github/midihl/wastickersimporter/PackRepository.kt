package io.github.midihl.wastickersimporter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import io.github.midihl.wastickersimporter.convert.AnimatedWebpEncoder
import io.github.midihl.wastickersimporter.model.PackManifest
import io.github.midihl.wastickersimporter.model.ParsedPack
import io.github.midihl.wastickersimporter.model.RawSticker
import io.github.midihl.wastickersimporter.model.StickerEntry
import io.github.midihl.wastickersimporter.model.StickerNames
import io.github.midihl.wastickersimporter.model.WastickersFormat
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * Materializes packs into internal storage. Every pack directory owns a `manifest.json`;
 * there is no database and the source `.wastickers` URI is never needed after import.
 */
object PackRepository {
    private const val MANIFEST = "manifest.json"
    private const val STATIC_LIMIT = 100 * 1024
    private const val ANIMATED_LIMIT = 500 * 1024
    private const val TRAY_LIMIT = 50 * 1024

    class ImportException(message: String, cause: Throwable? = null) : Exception(message, cause)

    data class ImportResult(val manifests: List<PackManifest>, val warnings: List<String>)

    fun packsRoot(context: Context): File = File(context.filesDir, "packs").apply { mkdirs() }

    fun packDir(context: Context, identifier: String): File = File(packsRoot(context), identifier)

    @Synchronized
    fun manifests(context: Context): List<PackManifest> = packsRoot(context)
        .listFiles().orEmpty()
        .filter { it.isDirectory && (File(it, MANIFEST).isFile || File(it, "$MANIFEST.bak").isFile) }
        .mapNotNull { runCatching { readManifest(it) }.getOrNull() }
        .sortedBy { it.name }

    fun get(context: Context, identifier: String): PackManifest? {
        if (!identifier.matches(Regex("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}"))) return null
        return runCatching { readManifest(packDir(context, identifier)) }.getOrNull()
            ?.takeIf { it.identifier == identifier }
    }

    @Synchronized
    fun updateMetadata(context: Context, identifier: String, name: String, publisher: String): PackManifest? {
        val dir = packDir(context, identifier)
        val manifest = runCatching { readManifest(dir) }.getOrNull() ?: return null
        manifest.name = StickerNames.truncateField(name, manifest.name)
        manifest.publisher = StickerNames.truncateField(publisher, "Unknown")
        writeManifest(dir, manifest)
        return manifest
    }

    @Synchronized
    fun delete(context: Context, identifier: String): Boolean {
        val dir = packDir(context, identifier)
        return dir.exists() && dir.deleteRecursively()
    }

    /** Copy source URI to internal storage first, then parse and convert from the stable copy. */
    fun importFromUri(context: Context, uri: android.net.Uri, suggestedName: String): ImportResult {
        val cache = File.createTempFile("incoming-", ".wastickers", context.cacheDir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            context.contentResolver.openInputStream(uri)?.use { input ->
                cache.outputStream().use { output ->
                    val buffer = ByteArray(16384)
                    var size = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        size += count
                        if (size > WastickersFormat.MAX_BYTES) throw ImportException(context.getString(R.string.archive_too_large))
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                }
            } ?: throw ImportException(context.getString(R.string.archive_invalid))
            val parsed = try {
                WastickersFormat.parse(cache.inputStream(), suggestedName)
            } catch (error: WastickersFormat.ParseException) {
                throw ImportException(context.getString(R.string.archive_invalid), error)
            }
            return importPack(context, parsed, StickerNames.digestPrefix(digest.digest()))
        } finally {
            cache.delete()
        }
    }

    @Synchronized
    fun materialize(
        context: Context,
        parsed: ParsedPack,
        sourceBytes: ByteArray
    ): ImportResult = importPack(context, parsed, StickerNames.shortHash(sourceBytes))

    @Synchronized
    fun importPack(
        context: Context,
        parsed: ParsedPack,
        sourceHash: String,
        telegramShortName: String = "",
        emojiResolver: (String) -> List<String> = { name -> StickerNames.emojisFromFileName(name) }
    ): ImportResult {
        val telegram = telegramShortName.isNotEmpty()
        val old = if (telegram) manifests(context).filter {
            it.sourceType == "telegram" && it.telegramShortName.equals(telegramShortName, ignoreCase = true)
        } else emptyList()
        val prior = old.minByOrNull { it.partIndex }
        val id = StickerNames.identifier(telegramShortName.ifEmpty { parsed.name }, sourceHash)
        val title = prior?.name?.removeSuffix(" (1/${prior.partCount})") ?: parsed.name
        val source = PackManifest(
            id, StickerNames.truncateField(title, context.getString(R.string.studio_default_name)),
            StickerNames.truncateField(prior?.publisher ?: parsed.publisher, "Unknown"), "", stickers = emptyList(),
            sourceHash = sourceHash, sourceType = if (telegram) "telegram" else "file",
            telegramShortName = telegramShortName, fetchedAt = if (telegram) System.currentTimeMillis() else 0L,
            groupId = id
        )
        val result = store(context, source, get(context, id) ?: prior, parsed.stickers.size, parsed.trayIconBytes) { index ->
            val raw = parsed.stickers[index]
            raw to emojiResolver(raw.originalName)
        }
        old.filter { it.identifier != id }.forEach { delete(context, it.identifier) }
        return result
    }

    /** Save a creator draft as a new version. Existing assets are retained until manifest commit. */
    @Synchronized
    fun saveStudio(context: Context, existingId: String?, name: String, publisher: String,
                   images: List<Pair<File, List<String>>>, trayIndex: Int = 0): PackManifest {
        require(images.isNotEmpty()) { context.getString(R.string.studio_empty) }
        val previous = existingId?.let { get(context, it) }
        val id = previous?.identifier ?: existingId?.takeIf { it.matches(Regex("studio-[A-Za-z0-9-]{1,80}")) }
            ?: "studio-${UUID.randomUUID()}"
        val keepCover = trayIndex == -1 && previous != null
        val source = PackManifest(id, StickerNames.truncateField(name, context.getString(R.string.studio_default_name)),
            StickerNames.truncateField(publisher, "Unknown"), "", stickers = emptyList(),
            trayIndex = if (keepCover) -1 else trayIndex.coerceIn(images.indices),
            avoidCache = true, sourceType = "studio", groupId = id)
        val cover = if (keepCover) File(packDir(context, id), requireNotNull(previous).trayImageFile).readBytes() else null
        return store(context, source, previous, images.size, cover) { index ->
            val (file, emojis) = images[index]
            require(file.isFile && file.length() <= 8 * 1024 * 1024) { context.getString(R.string.studio_bad_image) }
            val bytes = file.readBytes()
            RawSticker(file.name, bytes, StickerNames.isAnimatedWebp(bytes)) to emojis
        }.manifests.single()
    }

    private fun store(
        context: Context, source: PackManifest, previous: PackManifest?, count: Int, cover: ByteArray?,
        load: (Int) -> Pair<RawSticker, List<String>>
    ): ImportResult {
        val dir = packDir(context, source.identifier)
        val revision = UUID.randomUUID().toString().take(12)
        val created = mutableListOf<File>()
        val entries = mutableListOf<StickerEntry>()
        val warnings = mutableListOf<String>()
        fun write(name: String, bytes: ByteArray) {
            if (!dir.isDirectory && !dir.mkdirs()) throw ImportException(context.getString(R.string.editor_save_failed))
            val file = File(dir, name)
            created += file
            file.writeBytes(bytes)
        }
        val tray = "tray_$revision.png"
        val manifest: PackManifest
        try {
            repeat(count) { index ->
                val (raw, emojis) = load(index)
                val bytes = normalizeSticker(context, raw, index + 1, warnings)
                if (bytes == null) {
                    if (source.sourceType == "studio") throw ImportException(context.getString(R.string.studio_bad_image))
                    return@repeat
                }
                val file = "s_${revision}_$index.webp"
                write(file, bytes)
                entries += StickerEntry(file, emojis.take(3).ifEmpty { listOf("😀") }, sizeBytes = bytes.size.toLong(),
                    animated = raw.isAnimatedWebp)
            }
            if (entries.isEmpty()) throw ImportException(context.getString(R.string.studio_bad_image))
            val selected = entries.getOrNull(source.trayIndex) ?: entries.first()
            val icon = cover?.let { makeTray(it) } ?: makeTray(File(dir, selected.imageFileName).readBytes())
                ?: throw ImportException(context.getString(R.string.studio_bad_image))
            write(tray, icon)
            manifest = source.copy(trayImageFile = tray, stickers = entries, animatedStickerPack = entries.all { it.animated },
                imageDataVersion = ((previous?.imageDataVersion?.toLongOrNull() ?: 0) + 1).toString())
            writeManifest(dir, manifest)
        } catch (error: Throwable) {
            created.forEach { it.delete() }
            if (previous == null) dir.delete()
            throw error
        }
        val retained = (entries.map { it.imageFileName } + tray +
            previous?.stickers.orEmpty().map { it.imageFileName } + listOfNotNull(previous?.trayImageFile)).toSet()
        dir.listFiles().orEmpty().filter {
            it.name.matches(Regex("(s_[A-Za-z0-9-]+_[0-9]+\\.webp|tray(_[A-Za-z0-9-]+)?\\.png|sticker_[0-9]+\\.webp)")) && it.name !in retained
        }.forEach { it.delete() }
        return ImportResult(listOf(manifest), warnings)
    }

    /** Static fallback conversion: exactly 512x512 WebP, <=100 KB; animated WebP passes through. */
    private fun normalizeSticker(
        context: Context,
        raw: RawSticker,
        position: Int,
        warnings: MutableList<String>
    ): ByteArray? {
        if (raw.isAnimatedWebp) {
            if (raw.bytes.size > ANIMATED_LIMIT) {
                throw ImportException(context.getString(R.string.import_animated_too_large, position, raw.bytes.size / 1024))
            }
            if (!AnimatedWebpEncoder.isAnimatedSticker(raw.bytes)) {
                throw ImportException(context.getString(R.string.studio_bad_image))
            }
            return raw.bytes
        }
        if (isCompliantWebp(raw.bytes)) return raw.bytes
        val decodeOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw.bytes, 0, raw.bytes.size, decodeOptions)
        decodeOptions.inSampleSize = 1
        while (maxOf(decodeOptions.outWidth, decodeOptions.outHeight) / decodeOptions.inSampleSize > 1024) {
            decodeOptions.inSampleSize *= 2
        }
        decodeOptions.inJustDecodeBounds = false
        val bitmap = BitmapFactory.decodeByteArray(raw.bytes, 0, raw.bytes.size, decodeOptions)
            ?: run {
                warnings += context.getString(R.string.import_decode_skip, position)
                return null
            }
        val normalized = if (bitmap.width == 512 && bitmap.height == 512) bitmap else letterbox(bitmap)
        val bytes = compressWebp(normalized)
        if (normalized !== bitmap) normalized.recycle()
        bitmap.recycle()
        if (bytes == null || bytes.size > STATIC_LIMIT) {
            warnings += context.getString(R.string.import_static_too_large, position, (bytes?.size ?: 0) / 1024)
            return null
        }
        return bytes
    }

    private fun isCompliantWebp(bytes: ByteArray): Boolean {
        if (bytes.size > STATIC_LIMIT || bytes.size < 20) return false
        if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF") return false
        if (String(bytes, 8, 4, Charsets.US_ASCII) != "WEBP") return false
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        return options.outWidth == 512 && options.outHeight == 512
    }

    private fun letterbox(source: Bitmap): Bitmap {
        val scale = minOf(512f / source.width, 512f / source.height)
        val w = maxOf(1, (source.width * scale).toInt())
        val h = maxOf(1, (source.height * scale).toInt())
        val scaled = Bitmap.createScaledBitmap(source, w, h, true)
        val target = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(target)
        canvas.drawColor(Color.TRANSPARENT)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(scaled, (512 - w) / 2f, (512 - h) / 2f, paint)
        if (scaled !== source) scaled.recycle()
        return target
    }

    private fun compressWebp(bitmap: Bitmap): ByteArray? {
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
        }
        for (quality in listOf(90, 80, 70, 60, 50, 40, 30)) {
            val out = ByteArrayOutputStream()
            if (!bitmap.compress(format, quality, out)) return null
            if (out.size() <= STATIC_LIMIT) return out.toByteArray()
        }
        return null
    }

    private fun makeTray(source: ByteArray): ByteArray? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(source, 0, source.size, options)
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 512) options.inSampleSize *= 2
        options.inJustDecodeBounds = false
        val bitmap = if (StickerNames.isAnimatedWebp(source)) AnimatedWebpEncoder.firstFrame(source) ?: return null
            else BitmapFactory.decodeByteArray(source, 0, source.size, options) ?: return null
        val tray = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        try {
            val scale = minOf(96f / bitmap.width, 96f / bitmap.height)
            val width = bitmap.width * scale
            val height = bitmap.height * scale
            val dest = android.graphics.RectF(48f - width / 2, 48f - height / 2, 48f + width / 2, 48f + height / 2)
            Canvas(tray).drawBitmap(bitmap, null, dest, Paint(Paint.FILTER_BITMAP_FLAG))
            val out = ByteArrayOutputStream()
            if (!tray.compress(Bitmap.CompressFormat.PNG, 100, out) || out.size() > TRAY_LIMIT) return null
            return out.toByteArray()
        } finally {
            bitmap.recycle()
            tray.recycle()
        }
    }

    @Synchronized
    private fun readManifest(dir: File): PackManifest {
        val json = JSONObject(android.util.AtomicFile(File(dir, MANIFEST)).openRead().bufferedReader().use { it.readText() })
        val stickers = json.getJSONArray("stickers")
        val list = (0 until stickers.length()).map { i ->
            val s = stickers.getJSONObject(i)
            val emojis = s.optJSONArray("emojis") ?: JSONArray()
            StickerEntry(
                s.getString("image_file"),
                (0 until emojis.length()).map { emojis.getString(it) }.ifEmpty { listOf("😀") },
                s.optString("accessibility_text", ""),
                s.optLong("size_bytes", 0),
                s.optBoolean("animated", json.optBoolean("animated_sticker_pack", false))
            )
        }
        return PackManifest(
            identifier = json.getString("identifier"),
            name = json.getString("name"),
            publisher = json.getString("publisher"),
            trayImageFile = json.getString("tray_image_file"),
            imageDataVersion = json.optString("image_data_version", "1"),
            avoidCache = json.optBoolean("avoid_cache", false),
            animatedStickerPack = list.isNotEmpty() && list.all { it.animated },
            trayIndex = json.optInt("tray_index", -1).takeIf { it in list.indices } ?: -1,
            stickers = list,
            sourceHash = json.optString("source_hash", ""),
            sourceType = json.optString("source_type", "file"),
            telegramShortName = json.optString("telegram_short_name", ""),
            fetchedAt = json.optLong("fetched_at", 0L),
            groupId = json.optString("group_id", json.optString("identifier")),
            partIndex = json.optInt("part_index", 0),
            partCount = json.optInt("part_count", 1)
        )
    }

    @Synchronized
    private fun writeManifest(dir: File, manifest: PackManifest) {
        val stickers = JSONArray()
        manifest.stickers.forEach {
            stickers.put(
                JSONObject()
                    .put("image_file", it.imageFileName)
                    .put("emojis", JSONArray(it.emojis))
                    .put("accessibility_text", it.accessibilityText)
                    .put("size_bytes", it.sizeBytes)
                    .put("animated", it.animated)
            )
        }
        val json = JSONObject()
            .put("identifier", manifest.identifier)
            .put("name", manifest.name)
            .put("publisher", manifest.publisher)
            .put("tray_image_file", manifest.trayImageFile)
            .put("tray_index", manifest.trayIndex)
            .put("image_data_version", manifest.imageDataVersion)
            .put("avoid_cache", manifest.avoidCache)
            .put("animated_sticker_pack", manifest.animatedStickerPack)
            .put("stickers", stickers)
            .put("source_hash", manifest.sourceHash)
            .put("source_type", manifest.sourceType)
            .put("telegram_short_name", manifest.telegramShortName)
            .put("fetched_at", manifest.fetchedAt)
            .put("group_id", manifest.groupId)
            .put("part_index", manifest.partIndex)
            .put("part_count", manifest.partCount)
        val file = android.util.AtomicFile(File(dir, MANIFEST))
        val output = file.startWrite()
        try {
            output.write(json.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Throwable) {
            file.failWrite(output)
            throw error
        }
    }
}
