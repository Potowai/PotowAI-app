package com.assistant.potowai.system

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add

/** One interactive UI node from the active window tree. */
data class UiNodeSnapshot(
    val id: Int,
    val text: String?,
    val contentDescription: String?,
    val viewIdResourceName: String?,
    val className: String?,
    val bounds: String,
    val clickable: Boolean,
    val editable: Boolean,
    val enabled: Boolean,
)

/**
 * Accessibility bridge for the ui_automate tool.
 *
 * `rootInActiveWindow` is serialised into a compact node list; node ids are
 * positional indices into the *most recent* snapshot, which the service
 * keeps so a follow-up click/set_text by id hits the same node. Snapshots
 * are capped at [MAX_NODES] interactive nodes to stay within small-model
 * context limits.
 */
class AssistantAccessibilityService : AccessibilityService() {

    @Volatile private var lastNodes: List<AccessibilityNodeInfo> = emptyList()
    @Volatile private var lastSnapshots: List<UiNodeSnapshot> = emptyList()

    override fun onServiceConnected() {
        instance = this
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally passive: we snapshot on demand, not on every event.
    }

    override fun onInterrupt() {}

    /** Dump interactive nodes of the active window. Returns compact JSON. */
    fun dumpUiTree(): JsonObject {
        val root = rootInActiveWindow
            ?: return buildJsonObject { put("error", "No active window (accessibility not ready)"); putJsonArrayNodes() }
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val snapshots = mutableListOf<UiNodeSnapshot>()
        val counts = intArrayOf(0)
        collect(root, nodes, snapshots, counts)
        lastNodes = nodes
        lastSnapshots = snapshots
        return buildJsonObject {
            put("window", root.packageName?.toString() ?: "")
            putJsonArrayNodes()
            put("nodes", kotlinx.serialization.json.buildJsonArray {
                snapshots.forEach { n ->
                    add(buildJsonObject {
                        put("id", n.id)
                        n.text?.let { put("text", it) }
                        n.contentDescription?.let { put("desc", it) }
                        n.viewIdResourceName?.let { put("res", it) }
                        put("bounds", n.bounds)
                        put("clickable", n.clickable)
                        if (n.editable) put("editable", true)
                    })
                }
            })
        }
    }

    fun clickById(id: Int): Boolean {
        val node = lastNodes.getOrNull(id) ?: return false
        // Walk up to the nearest clickable ancestor if needed.
        var target: AccessibilityNodeInfo? = node
        var hops = 0
        while (target != null && !target.isClickable && hops < 6) {
            target = target.parent
            hops++
        }
        return target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    fun setTextById(id: Int, text: String): Boolean {
        val node = lastNodes.getOrNull(id) ?: return false
        var target: AccessibilityNodeInfo? = node
        var hops = 0
        while (target != null && !target.isEditable && hops < 6) {
            target = target.parent
            hops++
        }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) == true
    }

    /** Find a node in the last snapshot by visible text / description contains-match. */
    fun findIdByText(needle: String): Int? {
        val n = needle.lowercase()
        val idx = lastSnapshots.indexOfFirst {
            (it.text?.lowercase()?.contains(n) == true) ||
                (it.contentDescription?.lowercase()?.contains(n) == true)
        }
        return if (idx >= 0) idx else null
    }

    private fun collect(
        node: AccessibilityNodeInfo?,
        nodes: MutableList<AccessibilityNodeInfo>,
        snapshots: MutableList<UiNodeSnapshot>,
        counter: IntArray,
    ) {
        if (node == null || counter[0] >= MAX_NODES) return
        val interactive = node.isClickable || node.isEditable ||
            !node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank()
        if (interactive && node.isVisibleToUser) {
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            val snap = UiNodeSnapshot(
                id = counter[0],
                text = node.text?.toString()?.take(120),
                contentDescription = node.contentDescription?.toString()?.take(120),
                viewIdResourceName = node.viewIdResourceName,
                className = node.className?.toString(),
                bounds = "[${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}]",
                clickable = node.isClickable,
                editable = node.isEditable,
                enabled = node.isEnabled,
            )
            nodes += node
            snapshots += snap
            counter[0]++
            if (counter[0] >= MAX_NODES) return
        }
        for (i in 0 until node.childCount) {
            collect(node.getChild(i), nodes, snapshots, counter)
            if (counter[0] >= MAX_NODES) return
        }
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.putJsonArrayNodes() {
        // Marker so empty-tree JSON still parses consistently for the LLM.
        put("node_count", lastSnapshots.size)
    }

    companion object {
        const val MAX_NODES = 80

        @Volatile var instance: AssistantAccessibilityService? = null
            private set
    }
}
