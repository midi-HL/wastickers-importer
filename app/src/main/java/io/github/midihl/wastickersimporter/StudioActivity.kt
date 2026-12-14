package io.github.midihl.wastickersimporter

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import androidx.activity.result.PickVisualMediaRequest
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.color.MaterialColors
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.midihl.wastickersimporter.model.StickerNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** A private, autosaved workspace. Library files are never mutated before Save. */
class StudioActivity : BaseActivity() {
    companion object {
        private val openDrafts = mutableSetOf<String>()
    }
    private val draftPreferences by lazy { getSharedPreferences("studio_sessions", MODE_PRIVATE) }
    private val activeDraftPreference get() = "active_${existing ?: "new"}"
    private data class Item(var path: String, var emojis: List<String>, val animated: Boolean, val draftId: String = UUID.randomUUID().toString())
    private val items = mutableListOf<Item>()
    private lateinit var root: LinearLayout
    private lateinit var grid: GridLayout
    private lateinit var name: TextInputEditText
    private lateinit var author: TextInputEditText
    private lateinit var count: TextView
    private lateinit var progress: ProgressBar
    private lateinit var empty: LinearLayout
    private lateinit var addButton: MaterialButton
    private lateinit var footer: LinearLayout
    private lateinit var work: File
    private val editQueue = mutableListOf<Int>()
    private var importMessage: String? = null
    private var existing: String? = null
    private var targetId = "studio-${UUID.randomUUID()}"
    private var tray = 0
    private var editIndex = -1
    private var busy = false
    private var closed = false
    private val pick = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) importUris(uris)
    }
    private val edit = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val path = result.data?.getStringExtra("output_path")
        if (result.resultCode == RESULT_OK && path != null && editIndex in items.indices) {
            runCatching {
                val output = File(path).canonicalFile
                require(output.isFile && output.parentFile == File(filesDir, "editor_outputs").canonicalFile)
                val owned = File(work, "${UUID.randomUUID()}.png")
                if (!output.renameTo(owned)) { output.copyTo(owned); check(output.delete()) }
                items[editIndex].path = owned.absolutePath
            }.onFailure { editQueue.clear(); importMessage = getString(R.string.editor_save_failed) }
        } else editQueue.clear()
        editIndex = -1
        persist(); refresh()
        root.post { openNextEditor() }
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        existing = state?.getString("existing") ?: intent.getStringExtra("identifier")
        existing?.let { targetId = it }
        val supplied = if (state == null) intent.getParcelableArrayListExtra<Uri>("media_uris") else null
        val legacyKey = (existing?.let { "edit_$it" } ?: "new").replace(Regex("[^A-Za-z0-9_-]"), "_")
        val resumableKey = if (supplied.isNullOrEmpty()) {
            draftPreferences.getString(activeDraftPreference, null)
                ?: legacyKey.takeIf { File(filesDir, "studio_drafts/$it/draft.json").isFile }
        } else null
        val key = state?.getString("work") ?: intent.getStringExtra("draft_key") ?: resumableKey
        startWorkspace(key)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(tone(com.google.android.material.R.attr.colorSurface))
        }
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            if (::footer.isInitialized) footer.visibility = if (insets.isVisible(WindowInsetsCompat.Type.ime())) View.GONE else View.VISIBLE
            insets
        }
        val toolbar = MaterialToolbar(this).apply {
            setTitle(R.string.studio_title); setNavigationIcon(R.drawable.ic_back)
            setNavigationContentDescription(R.string.navigate_back)
            setNavigationOnClickListener { leave() }
        }
        root.addView(toolbar)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { visibility = View.GONE; isIndeterminate = true }
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        root.addView(progress, LinearLayout.LayoutParams(-1, dp(4)))
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(20)) }
        scroll.addView(body); root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val metadata = section(body)
        metadata.addView(TextView(this).apply {
            setText(R.string.studio_details); textSize = 18f; setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(12))
        })
        fun field(hintResource: Int, next: Boolean): TextInputEditText {
            val layout = TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle).apply { setHint(hintResource) }
            val input = TextInputEditText(layout.context).apply {
                maxLines = 1; setSingleLine(true); minHeight = dp(56); textSize = 16f
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                imeOptions = if (next) android.view.inputmethod.EditorInfo.IME_ACTION_NEXT else android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                filters = arrayOf(android.text.InputFilter.LengthFilter(128))
            }
            layout.addView(input)
            metadata.addView(layout, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
            return input
        }
        name = field(R.string.pack_name_hint, true); author = field(R.string.pack_author_hint, false)
        metadata.addView(TextView(this).apply {
            setText(R.string.studio_autosave_note); textSize = 12f
            setTextColor(tone(com.google.android.material.R.attr.colorOnSurfaceVariant))
        })
        val stickerArea = section(body)
        val heading = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        heading.addView(TextView(this).apply { setText(R.string.studio_stickers); textSize = 18f; setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
        count = TextView(this).apply { textSize = 13f; setTextColor(tone(com.google.android.material.R.attr.colorPrimary)) }
        heading.addView(count); stickerArea.addView(heading)
        stickerArea.addView(TextView(this).apply {
            setText(R.string.studio_stickers_note); textSize = 12f
            setTextColor(tone(com.google.android.material.R.attr.colorOnSurfaceVariant)); setPadding(0, dp(4), 0, dp(12))
        })
        addButton = MaterialButton(this).apply {
            setText(R.string.studio_add_sticker); setIconResource(R.drawable.ic_add)
            minHeight = dp(52); setOnClickListener { if (!busy) chooseSource() }
        }
        stickerArea.addView(addButton, LinearLayout.LayoutParams(-1, dp(56)))
        empty = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(8), dp(24), dp(8), dp(20)) }
        empty.addView(ImageView(this).apply { setImageResource(R.drawable.ic_empty_sticker); imageTintList = ColorStateList.valueOf(tone(com.google.android.material.R.attr.colorPrimary)) }, LinearLayout.LayoutParams(dp(56), dp(56)))
        empty.addView(TextView(this).apply { setText(R.string.studio_empty_title); textSize = 16f; gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(6)) })
        empty.addView(TextView(this).apply { setText(R.string.studio_empty_note); textSize = 13f; gravity = Gravity.CENTER; setTextColor(tone(com.google.android.material.R.attr.colorOnSurfaceVariant)) })
        stickerArea.addView(empty)
        grid = GridLayout(this).apply { columnCount = 3; alignmentMode = GridLayout.ALIGN_BOUNDS }
        stickerArea.addView(grid, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        grid.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left > 0 && right - left != oldRight - oldLeft) sizeGridCells()
        }
        footer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(4), dp(16), dp(6)) }
        button(footer, R.string.studio_save) { save() }
        val discard = MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            setText(R.string.studio_discard)
            setOnClickListener {
                if (!busy) MaterialAlertDialogBuilder(this@StudioActivity).setMessage(R.string.studio_discard_question)
                    .setNegativeButton(android.R.string.cancel, null).setPositiveButton(R.string.delete_confirm) { _, _ -> closeWorkspace(); finish() }.show()
            }
        }
        footer.addView(discard, LinearLayout.LayoutParams(-1, dp(44))); root.addView(footer)
        val restored = runCatching { restore() }
        if (restored.isFailure) {
            openDrafts.remove(work.name)
            startWorkspace(null)
            root.post { error(getString(R.string.studio_draft_recovery_failed)) }
        }
        if (restored.getOrDefault(false).not()) loadLibrary()
        if (state == null && editIndex in items.indices) {
            if (!items[editIndex].animated) editQueue.add(0, editIndex)
            editIndex = -1; persist()
        }
        refresh()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) { override fun handleOnBackPressed() = leave() })
        if (!supplied.isNullOrEmpty()) importUris(supplied)
        else if (editIndex < 0 && editQueue.isNotEmpty()) root.post { openNextEditor() }
    }
    private fun tone(attr: Int) = MaterialColors.getColor(this, attr, Color.GRAY)
    private fun section(parent: LinearLayout): LinearLayout {
        val card = MaterialCardView(this).apply {
            radius = dp(24).toFloat(); cardElevation = 0f; strokeWidth = 0
            setCardBackgroundColor(tone(com.google.android.material.R.attr.colorSurfaceContainer))
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16)) }
        card.addView(content)
        parent.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })
        return content
    }
    private fun chooseSource() {
        val sheet = BottomSheetDialog(this)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(24)) }
        body.addView(TextView(this).apply { setText(R.string.studio_add_sticker); textSize = 24f; setPadding(dp(4), dp(4), 0, dp(16)) })
        fun option(title: Int, subtitle: Int, icon: DrawableChoice, action: () -> Unit) {
            val card = MaterialCardView(this).apply {
                radius = dp(20).toFloat(); cardElevation = 0f; strokeWidth = 0
                setCardBackgroundColor(tone(com.google.android.material.R.attr.colorSurfaceContainerHigh))
                isClickable = true; isFocusable = true
                contentDescription = getString(title) + ". " + getString(subtitle)
                setOnClickListener { sheet.dismiss(); action() }
            }
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16)) }
            row.addView(ImageView(this).apply {
                if (icon == DrawableChoice.MEDIA) setImageResource(R.drawable.ic_open_file) else setImageDrawable(EditorGlyph("text"))
                imageTintList = ColorStateList.valueOf(tone(com.google.android.material.R.attr.colorPrimary))
            }, LinearLayout.LayoutParams(dp(28), dp(28)))
            val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, 0, 0) }
            labels.addView(TextView(this).apply { setText(title); textSize = 17f })
            labels.addView(TextView(this).apply { setText(subtitle); textSize = 13f; setPadding(0, dp(4), 0, 0); setTextColor(tone(com.google.android.material.R.attr.colorOnSurfaceVariant)) })
            row.addView(labels, LinearLayout.LayoutParams(0, -2, 1f)); card.addView(row)
            body.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        }
        option(R.string.studio_choose_media, R.string.studio_choose_media_note, DrawableChoice.MEDIA) {
            try {
                pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            } catch (_: android.content.ActivityNotFoundException) {
                error(getString(R.string.studio_no_picker))
            }
        }
        option(R.string.studio_text_sticker, R.string.studio_choose_text_note, DrawableChoice.TEXT) { createBlank() }
        sheet.setContentView(ScrollView(this).apply { addView(body) }); sheet.show()
    }
    private enum class DrawableChoice { MEDIA, TEXT }
    private fun startWorkspace(requestedKey: String?) {
        val key = requestedKey?.takeIf { it.matches(Regex("[A-Za-z0-9_-]+")) && it !in openDrafts }
            ?: UUID.randomUUID().toString()
        work = File(filesDir, "studio_drafts/$key").apply { mkdirs() }
        openDrafts += key
        draftPreferences.edit().putString(activeDraftPreference, key).apply()
    }
    private fun closeWorkspace() {
        closed = true
        if (draftPreferences.getString(activeDraftPreference, null) == work.name) {
            draftPreferences.edit().remove(activeDraftPreference).apply()
        }
        openDrafts.remove(work.name)
        work.deleteRecursively()
    }
    override fun onDestroy() {
        if (::work.isInitialized) openDrafts.remove(work.name)
        super.onDestroy()
    }
    private fun button(parent: LinearLayout, resource: Int, action: () -> Unit) {
        parent.addView(MaterialButton(this).apply {
            setText(resource); minHeight = dp(48); setOnClickListener { action() }
        }, LinearLayout.LayoutParams(if (parent.orientation == LinearLayout.HORIZONTAL) 0 else -1, -2,
            if (parent.orientation == LinearLayout.HORIZONTAL) 1f else 0f).apply { setMargins(dp(2),dp(4),dp(2),dp(4)) })
    }
    private fun loadLibrary() {
        val pack = existing?.let { PackRepository.get(this,it) }
        name.setText(intent.getStringExtra("draft_name") ?: pack?.name ?: getString(R.string.studio_default_name))
        author.setText(intent.getStringExtra("draft_author") ?: pack?.publisher ?: "")
        tray = pack?.trayIndex ?: 0
        pack?.stickers?.forEach { sticker ->
            val file = File(PackRepository.packDir(this, pack.identifier), sticker.imageFileName)
            items += Item(file.absolutePath, sticker.emojis, sticker.animated)
        }
        persist()
    }
    private fun restore(): Boolean {
        val file = File(work,"draft.json")
        if (!file.exists() && !File(work,"draft.json.bak").exists()) return false
        val json = JSONObject(android.util.AtomicFile(file).openRead().bufferedReader().use { it.readText() })
        val restoredName = json.getString("name")
        val restoredAuthor = json.getString("author")
        val restoredTarget = json.optString("target_id", targetId)
        require(restoredTarget == existing || restoredTarget.matches(Regex("studio-[A-Za-z0-9-]{1,80}")))
        val array = json.getJSONArray("items")
        val restoredItems = (0 until array.length()).map { index ->
            val entry = array.getJSONObject(index)
            val path = entry.getString("path")
            require(File(path).isFile)
            val emojis = entry.getJSONArray("emojis")
            Item(path, (0 until emojis.length()).map { emojis.getString(it) }, entry.getBoolean("animated"),
                entry.optString("editor_draft_id", path))
        }
        val restoredTray = json.optInt("tray", 0)
        val restoredEditing = json.optInt("editing", -1)
        require(restoredTray == -1 || restoredTray == 0 || restoredTray in restoredItems.indices)
        require(restoredEditing == -1 || restoredEditing in restoredItems.indices)
        name.setText(restoredName)
        author.setText(restoredAuthor)
        targetId = restoredTarget
        tray = restoredTray
        editIndex = restoredEditing
        items.clear()
        items.addAll(restoredItems)
        editQueue.clear()
        val queue = json.optJSONArray("edit_queue")
        if (queue != null) for (i in 0 until queue.length()) {
            val index = queue.optInt(i, -1)
            if (index in items.indices && !items[index].animated) editQueue += index
        }
        importMessage = json.optString("import_message").takeIf { it.isNotEmpty() }
        return true
    }
    private fun persist() {
        if (closed || !::work.isInitialized || !::name.isInitialized) return
        work.mkdirs()
        val json = JSONObject().put("target_id",targetId).put("name",name.text.toString()).put("author",author.text.toString()).put("tray",tray).put("editing",editIndex)
        val array = JSONArray(); items.forEach { array.put(JSONObject().put("path",it.path).put("emojis",JSONArray(it.emojis))
            .put("animated",it.animated).put("editor_draft_id",it.draftId)) }
        json.put("items",array).put("edit_queue", JSONArray(editQueue)).put("import_message", importMessage ?: "")
        val file = android.util.AtomicFile(File(work,"draft.json"))
        val output = file.startWrite()
        try {
            output.write(json.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Throwable) {
            file.failWrite(output)
            throw error
        }
    }
    override fun onResume() {
        super.onResume()
        if (::root.isInitialized) root.post { openNextEditor() }
    }
    override fun onPause() { persist(); super.onPause() }
    override fun onSaveInstanceState(out: Bundle) {
        persist(); out.putString("work",work.name); out.putString("existing",existing); super.onSaveInstanceState(out)
    }
    private fun setBusy(value: Boolean) {
        busy = value
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        addButton.isEnabled = !busy
        name.isEnabled = !busy
        author.isEnabled = !busy
        for (index in 0 until footer.childCount) footer.getChildAt(index).isEnabled = !busy
    }
    private fun refresh() {
        grid.removeAllViews(); count.text = getString(R.string.studio_short_count, items.size)
        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        addButton.isEnabled = !busy
        val cellWidth = ((grid.width.takeIf { it > 0 } ?: (resources.displayMetrics.widthPixels - dp(64))) / 3 - dp(6)).coerceAtLeast(1)
        items.forEachIndexed { index, item ->
            val card = MaterialCardView(this).apply {
                radius = dp(18).toFloat(); cardElevation = 0f
                setCardBackgroundColor(tone(com.google.android.material.R.attr.colorSurfaceContainerLowest))
                strokeWidth = if (index == tray) dp(2) else 0
                strokeColor = tone(com.google.android.material.R.attr.colorPrimary)
                contentDescription = getString(R.string.cd_sticker, index + 1, item.emojis.joinToString("")); isClickable = true; isFocusable = true
            }
            val content = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(6),dp(6),dp(6),dp(6)) }
            val image = ImageView(this).apply { scaleType=ImageView.ScaleType.FIT_CENTER }
            ImageLoaders.loadFile(image, File(item.path), sampleSize = 4)
            content.addView(image,LinearLayout.LayoutParams(-1,dp(86)))
            content.addView(TextView(this).apply { text="${index+1}  ${item.emojis.joinToString("")} ${if(index==tray) "★" else ""} ${if(item.animated) "▶" else ""}"; gravity=android.view.Gravity.CENTER; textSize=13f })
            card.addView(content); card.setOnClickListener { if(!busy) actions(index) }
            grid.addView(card,GridLayout.LayoutParams(GridLayout.spec(index/3),GridLayout.spec(index%3)).apply { width=cellWidth; height=dp(130); setMargins(dp(3),dp(3),dp(3),dp(3)) })
        }
    }
    private fun sizeGridCells() {
        val width = (grid.width / 3 - dp(6)).coerceAtLeast(1)
        for (i in 0 until grid.childCount) {
            val child = grid.getChildAt(i)
            if (child.layoutParams.width != width) child.layoutParams = (child.layoutParams as GridLayout.LayoutParams).apply { this.width = width }
        }
    }
    private fun actions(index: Int) {
        val actions = buildList {
            if (!items[index].animated) add(R.string.studio_edit)
            add(R.string.studio_emojis)
            add(R.string.studio_duplicate)
            if (index > 0) add(R.string.studio_move_left)
            if (index < items.lastIndex) add(R.string.studio_move_right)
            if (index != tray) add(R.string.studio_cover)
            add(R.string.delete_confirm)
        }
        MaterialAlertDialogBuilder(this).setTitle(getString(R.string.studio_item_title, index + 1))
            .setItems(actions.map { getString(it) }.toTypedArray()) { _, which ->
            when (actions[which]) {
                R.string.studio_edit -> return@setItems openEditor(index)
                R.string.studio_emojis -> return@setItems editEmojis(index)
                R.string.studio_duplicate -> {
                    items.add(index + 1, items[index].copy(draftId = UUID.randomUUID().toString()))
                    if (tray > index) tray++
                }
                R.string.studio_move_left -> move(index, index - 1)
                R.string.studio_move_right -> move(index, index + 1)
                R.string.studio_cover -> tray = index
                R.string.delete_confirm -> {
                    MaterialAlertDialogBuilder(this).setMessage(getString(R.string.studio_delete_question, index + 1))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.delete_confirm) { _, _ ->
                            items.removeAt(index)
                            if (tray > index) tray--
                            if (tray >= items.size || items.isEmpty()) tray = 0
                            persist(); refresh()
                        }.show()
                    return@setItems
                }
            }
            persist(); refresh()
        }.show()
    }
    private fun editEmojis(index: Int) {
        val input = TextInputEditText(this).apply {
            setText(items[index].emojis.joinToString("")); selectAll(); setSingleLine(true)
        }
        val dialog = MaterialAlertDialogBuilder(this).setTitle(R.string.studio_emojis).setView(input)
            .setPositiveButton(android.R.string.ok, null).setNegativeButton(android.R.string.cancel, null).show()
        dialog.getButton(-1).setOnClickListener {
            val emojis = StickerNames.emojisFromFileName(input.text.toString(), "").filter { it.isNotEmpty() }
            if (emojis.isEmpty()) input.error = getString(R.string.studio_emoji_required)
            else {
                items[index].emojis = emojis
                persist(); refresh(); dialog.dismiss()
            }
        }
    }
    private fun move(from:Int,to:Int) {
        java.util.Collections.swap(items,from,to)
        tray=when(tray) { from -> to; to -> from; else -> tray }
    }
    private fun openEditor(index: Int, startText: Boolean = false) {
        editIndex = index; persist()
        edit.launch(Intent(this, StickerEditorActivity::class.java).putExtra("input_path", items[index].path)
            .putExtra("editor_draft_id", items[index].draftId).putExtra("start_text", startText))
    }
    private fun openNextEditor() {
        if (isFinishing || isDestroyed || busy || editIndex >= 0 || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        while (editQueue.isNotEmpty()) {
            val index = editQueue.removeAt(0)
            if (index in items.indices && !items[index].animated) { openEditor(index); return }
        }
        val message = importMessage
        importMessage = null; persist()
        if (!message.isNullOrBlank()) error(message)
    }
    private fun createBlank() {
        if(busy) return
        val file = File(work, "${UUID.randomUUID()}.png")
        val bitmap = StickerImageTools.empty()
        try {
            StickerImageTools.writePng(bitmap, file)
        } catch (_: Exception) {
            error(getString(R.string.editor_save_failed)); return
        } finally { bitmap.recycle() }
        items += Item(file.absolutePath, listOf("😀"), false)
        refresh(); openEditor(items.lastIndex, startText = true)
    }
    private fun importUris(uris: List<Uri>) {
        if (busy) return
        setBusy(true)
        lifecycleScope.launch {
            val hasVideo = withContext(Dispatchers.IO) { uris.any { StudioMediaImporter.needsTrim(this@StudioActivity, it) } }
            setBusy(false)
            if (hasVideo) chooseTrim(uris) else performImport(uris, 0f, 3f)
        }
    }
    private fun chooseTrim(uris: List<Uri>) {
            val body=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(24),0,dp(24),0) }
            val start=TextInputEditText(this).apply { hint=getString(R.string.studio_video_start); inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL; setText("0") }
            val duration=TextInputEditText(this).apply { hint=getString(R.string.studio_video_duration); inputType=start.inputType; setText("3") }
            body.addView(TextView(this).apply { setText(R.string.studio_video_note) })
            for (field in listOf(start, duration)) {
                body.addView(TextInputLayout(this).apply { hint = field.hint; field.hint = null; addView(field) })
            }
            val dialog=MaterialAlertDialogBuilder(this).setTitle(R.string.studio_add_media).setView(ScrollView(this).apply { addView(body) }).setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok,null).create()
            dialog.setOnShowListener { dialog.getButton(-1).setOnClickListener {
                val from = start.text.toString().replace(',', '.').toFloatOrNull()
                val length = duration.text.toString().replace(',', '.').toFloatOrNull()
                when {
                    from == null || !from.isFinite() || from < 0 -> start.error = getString(R.string.studio_video_range)
                    length == null || !length.isFinite() || length <= 0 || length > 3 -> duration.error = getString(R.string.studio_video_range)
                    else -> { dialog.dismiss(); performImport(uris, from, length) }
                }
            } }; dialog.show()
    }
    private fun performImport(uris:List<Uri>,start:Float,duration:Float) {
        setBusy(true)
        lifecycleScope.launch {
            val failures=mutableListOf<String>()
            for ((index, uri) in uris.withIndex()) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val result=withContext(Dispatchers.IO) { runCatching { StudioMediaImporter.import(this@StudioActivity,uri,work,start,duration) } }
                result.onSuccess { imported ->
                    items += Item(imported.path, listOf("😀"), imported.animated)
                    if (!imported.animated) editQueue += items.lastIndex
                    count.text = getString(R.string.studio_short_count, items.size)
                    if (index % 5 == 0) persist()
                }.onFailure {
                    if (it is CancellationException) throw it
                    failures += getString(R.string.studio_import_failed, index + 1, it.message ?: getString(R.string.studio_bad_image))
                }
            }
            setBusy(false)
            importMessage = failures.distinct().joinToString("\n").takeIf { it.isNotEmpty() }
            persist(); refresh(); openNextEditor()
        }
    }
    private fun save() {
        if(busy) return
        if(items.isEmpty()) { error(getString(R.string.studio_empty)); return }
        if(name.text.isNullOrBlank()) { name.error=getString(R.string.pack_name_hint); return }
        persist(); setBusy(true)
        val snapshot=items.map { File(it.path) to it.emojis }; val title=name.text.toString(); val publisher=author.text.toString()
        lifecycleScope.launch {
            val result=withContext(Dispatchers.IO) { runCatching { PackRepository.saveStudio(this@StudioActivity,targetId,title,publisher,snapshot,tray) } }
            setBusy(false)
            result.onSuccess { pack ->
                closeWorkspace(); ImageLoaders.clear()
                startActivity(Intent(this@StudioActivity,PreviewActivity::class.java).putExtra(PreviewActivity.EXTRA_IDENTIFIER,pack.identifier)); finish()
            }.onFailure { error(it.message ?: getString(R.string.error_unknown)) }
        }
    }
    private fun leave() {
        if(busy) { Toast.makeText(this,R.string.studio_busy,Toast.LENGTH_SHORT).show(); return }
        persist(); finish()
    }
    private fun error(message:String) { MaterialAlertDialogBuilder(this).setTitle(R.string.error_title).setMessage(message).setPositiveButton(android.R.string.ok,null).show() }
}
