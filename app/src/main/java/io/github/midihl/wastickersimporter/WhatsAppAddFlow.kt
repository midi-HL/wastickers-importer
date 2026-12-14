package io.github.midihl.wastickersimporter

import android.app.Activity
import android.content.ActivityNotFoundException
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.github.midihl.wastickersimporter.model.PackManifest
import io.github.midihl.wastickersimporter.model.WhatsAppPlan

class WhatsAppAddFlow(
    private val activity: ComponentActivity,
    private val error: (String) -> Unit,
    private val feedback: (String, Boolean) -> Unit
) {
    private var pending: Bundle? = null
    private val launcher = activity.registerForActivityResult(AddPackContract()) { (code, data) ->
        val state = pending ?: return@registerForActivityResult
        pending = null
        val message = WhatsAppImporter.describeResult(activity, code, data)
        val index = state.getInt("index")
        val total = state.getInt("total")
        if (code != Activity.RESULT_OK) {
            if (total == 1) error(message) else {
                MaterialAlertDialogBuilder(activity).setTitle(R.string.add_to_whatsapp)
                    .setMessage(activity.getString(R.string.wa_stopped, index, total, message))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.wa_retry) { _, _ -> launch(state) }.show()
            }
        } else if (index + 1 < total) {
            state.putInt("index", index + 1)
            launch(state)
        } else {
            val complete = !state.getBoolean("partial")
            feedback(if (complete) message else activity.getString(R.string.wa_partial_done, total), complete)
        }
    }

    init {
        activity.addOnContextAvailableListener {
            val registry = activity.savedStateRegistry
            pending = registry.consumeRestoredStateForKey("whatsapp_add")?.getBundle("pending")
            registry.registerSavedStateProvider("whatsapp_add") { Bundle().apply { putBundle("pending", pending) } }
        }
    }

    fun start(pack: PackManifest) {
        if (pending != null) return
        val plan = WhatsAppImporter.plan(activity, pack)
        val missing = plan.tooSmall.map { (type, count) -> activity.getString(R.string.wa_too_few, type, count) }
        if (plan.parts.isEmpty()) {
            error(missing.joinToString("\n").ifBlank { activity.getString(R.string.studio_empty) })
            return
        }
        val targets = WhatsAppImporter.installedTargets(activity)
        when {
            targets.isEmpty() -> error(activity.getString(R.string.error_no_whatsapp))
            targets.size == 1 -> confirm(pack, plan, targets.first(), missing)
            else -> MaterialAlertDialogBuilder(activity).setTitle(R.string.choose_target_title)
                .setItems(arrayOf(activity.getString(R.string.target_whatsapp), activity.getString(R.string.target_whatsapp_business))) { _, which ->
                    confirm(pack, plan, targets[which], missing)
                }.show()
        }
    }

    private fun confirm(pack: PackManifest, plan: WhatsAppPlan, target: String, missing: List<String>) {
        val state = Bundle().apply {
            putString("id", pack.identifier)
            putString("version", pack.imageDataVersion)
            putString("target", target)
            putInt("total", plan.parts.size)
            putBoolean("partial", missing.isNotEmpty())
        }
        if (plan.parts.size == 1 && missing.isEmpty()) return launch(state)
        val details = plan.parts.map { activity.getString(R.string.wa_part, it.name, it.stickerCount) }
        val message = listOf(activity.getString(R.string.wa_confirm, plan.parts.size)) + details + missing
        MaterialAlertDialogBuilder(activity).setTitle(R.string.add_to_whatsapp).setMessage(message.joinToString("\n"))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.wa_continue) { _, _ -> launch(state) }.show()
    }

    private fun launch(state: Bundle) {
        val source = PackRepository.get(activity, state.getString("id").orEmpty())
        val part = source?.takeIf { it.imageDataVersion == state.getString("version") }
            ?.let { WhatsAppImporter.plan(activity, it).parts.getOrNull(state.getInt("index")) }
        if (part == null) return error(activity.getString(R.string.wa_changed))
        pending = state
        try {
            launcher.launch(WhatsAppImporter.intent(part.identifier, part.name).setPackage(state.getString("target")))
        } catch (failure: RuntimeException) {
            pending = null
            if (failure !is ActivityNotFoundException && failure !is SecurityException) throw failure
            error(activity.getString(R.string.error_no_whatsapp))
        }
    }
}
