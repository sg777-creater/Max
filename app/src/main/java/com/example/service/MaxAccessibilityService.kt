package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.model.ScreenSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executors
import kotlin.coroutines.resume

class MaxAccessibilityService : AccessibilityService() {

    private val screenshotExecutor = Executors.newSingleThreadExecutor()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
        Log.d(TAG, "MaxAccessibilityService connected")
        captureSnapshot()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isNotBlank() && pkg != packageName) {
            _activePackage.value = pkg
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            captureSnapshot()
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "MaxAccessibilityService interrupted")
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) {
            instance = null
        }
        _isConnected.value = false
        screenshotExecutor.shutdownNow()
    }

    fun captureSnapshot(): ScreenSnapshot {
        val root = rootInActiveWindow ?: return ScreenSnapshot(
            packageName = _activePackage.value,
            elementsSummary = "No active window readable right now.",
            capturedAtMs = System.currentTimeMillis()
        )
        val pkg = root.packageName?.toString().orEmpty()
        val clickableLabels = mutableListOf<String>()
        val editableLabels = mutableListOf<String>()
        val textSnippets = mutableListOf<String>()
        var nodeCount = 0

        fun traverse(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || nodeCount >= MAX_NODES || depth > MAX_DEPTH) return
            nodeCount++

            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val label = when {
                text.isNotEmpty() -> text
                desc.isNotEmpty() -> desc
                else -> ""
            }

            if (node.isEditable) {
                val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    node.hintText?.toString()?.trim().orEmpty()
                } else {
                    ""
                }
                val entry = when {
                    hint.isNotEmpty() -> "Input($hint)"
                    label.isNotEmpty() -> "Input($label)"
                    else -> "EditableTextField"
                }
                if (editableLabels.size < 8 && entry !in editableLabels) {
                    editableLabels.add(entry)
                }
            } else if (node.isClickable && label.isNotEmpty()) {
                val compact = label.take(48)
                if (clickableLabels.size < 18 && compact !in clickableLabels) {
                    clickableLabels.add(compact)
                }
            } else if (label.isNotEmpty()) {
                val compact = label.take(64)
                if (textSnippets.size < 20 && compact !in textSnippets) {
                    textSnippets.add(compact)
                }
            }

            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                traverse(child, depth + 1)
            }
        }

        traverse(root, 0)

        val summary = buildString {
            appendLine("Foreground package: ${pkg.ifBlank { "unknown" }}")
            if (editableLabels.isNotEmpty()) {
                appendLine("Editable fields: ${editableLabels.joinToString(", ")}")
            }
            if (clickableLabels.isNotEmpty()) {
                appendLine("Clickable items: ${clickableLabels.joinToString(" | ")}")
            }
            if (textSnippets.isNotEmpty()) {
                appendLine("Visible text: ${textSnippets.joinToString(" | ")}")
            }
        }.trim()

        val snapshot = ScreenSnapshot(
            packageName = pkg,
            elementsSummary = summary,
            clickableLabels = clickableLabels,
            editableFields = editableLabels,
            capturedAtMs = System.currentTimeMillis()
        )
        _latestSnapshot.value = snapshot
        return snapshot
    }

    fun performScrollDown(): Boolean {
        val root = rootInActiveWindow
        if (root != null) {
            val scrollable = findScrollableNode(root)
            if (scrollable != null && scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                return true
            }
        }
        return performSwipe(downwardContent = true)
    }

    fun performScrollUp(): Boolean {
        val root = rootInActiveWindow
        if (root != null) {
            val scrollable = findScrollableNode(root)
            if (scrollable != null && scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
                return true
            }
        }
        return performSwipe(downwardContent = false)
    }

    private fun performSwipe(downwardContent: Boolean): Boolean {
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels.toFloat()
        val height = metrics.heightPixels.toFloat()
        val startX = width * 0.5f
        val startY = if (downwardContent) height * 0.74f else height * 0.28f
        val endY = if (downwardContent) height * 0.24f else height * 0.76f

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(startX, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 320L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun findScrollableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (root.isScrollable) return root
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val current = queue.removeFirst()
            visited++
            if (current.isScrollable) return current
            for (i in 0 until current.childCount) {
                current.getChild(i)?.let(queue::addLast)
            }
        }
        return null
    }

    fun clickByText(query: String): Boolean {
        val target = query.trim()
        if (target.isEmpty()) return false
        val root = rootInActiveWindow ?: return false

        // 1. Try exact/partial matching via framework first
        val matches = root.findAccessibilityNodeInfosByText(target)
        for (node in matches) {
            if (clickSelfOrAncestor(node)) return true
        }

        // 2. Fallback traversal matching contentDescription or case-insensitive text
        val lower = target.lowercase()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        var partialCandidate: AccessibilityNodeInfo? = null

        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val node = queue.removeFirst()
            visited++
            val t = node.text?.toString()?.trim()?.lowercase().orEmpty()
            val d = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            if (t == lower || d == lower) {
                if (clickSelfOrAncestor(node)) return true
            } else if (partialCandidate == null && (t.contains(lower) || d.contains(lower))) {
                partialCandidate = node
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let(queue::addLast)
            }
        }

        return partialCandidate?.let { clickSelfOrAncestor(it) } ?: false
    }

    fun clickFirstYouTubeVideo(): Boolean {
        val root = rootInActiveWindow ?: return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        val screenHeight = resources.displayMetrics.heightPixels

        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val node = queue.removeFirst()
            visited++
            val desc = node.contentDescription?.toString().orEmpty()
            val id = node.viewIdResourceName.orEmpty()
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val isInVideoArea = rect.top > (screenHeight * 0.14f) &&
                rect.height() > 120 &&
                rect.width() > (resources.displayMetrics.widthPixels * 0.6f)

            val looksLikeVideoCard = node.isClickable && isInVideoArea && (
                desc.contains("minutes", ignoreCase = true) ||
                    desc.contains("views", ignoreCase = true) ||
                    desc.contains("ago", ignoreCase = true) ||
                    desc.contains("second", ignoreCase = true) ||
                    id.contains("results", ignoreCase = true) ||
                    desc.length > 24
                )

            if (looksLikeVideoCard) {
                return clickSelfOrAncestor(node)
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let(queue::addLast)
            }
        }

        // Gentle fallback tap near the top video thumbnail slot
        val tapX = resources.displayMetrics.widthPixels * 0.5f
        val tapY = resources.displayMetrics.heightPixels * 0.28f
        return clickAt(tapX, tapY)
    }

    fun clickAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun clickSelfOrAncestor(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 6) {
            if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            current = current.parent
            depth++
        }
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (!bounds.isEmpty) {
            return clickAt(bounds.exactCenterX(), bounds.exactCenterY())
        }
        return false
    }

    fun typeText(text: String, targetHint: String = "", submit: Boolean = false): Boolean {
        val root = rootInActiveWindow ?: return false
        val targetNode = findEditableNode(root, targetHint) ?: return false

        targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val setOk = targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        val applied = if (setOk) {
            true
        } else {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("MaxType", text))
            targetNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }

        if (applied && submit && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            targetNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return applied
    }

    fun pressEnterKey(): Boolean {
        val root = rootInActiveWindow ?: return false
        val targetNode = findEditableNode(root, "") ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            targetNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        } else {
            false
        }
    }

    private fun findEditableNode(root: AccessibilityNodeInfo, targetHint: String): AccessibilityNodeInfo? {
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable && targetHint.isBlank()) {
            return focused
        }
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var firstEditable: AccessibilityNodeInfo? = null
        val lowerHint = targetHint.trim().lowercase()
        var visited = 0

        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val node = queue.removeFirst()
            visited++
            if (node.isEditable) {
                if (firstEditable == null) firstEditable = node
                if (lowerHint.isNotEmpty()) {
                    val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        node.hintText?.toString()?.lowercase().orEmpty()
                    } else {
                        ""
                    }
                    val t = node.text?.toString()?.lowercase().orEmpty()
                    val d = node.contentDescription?.toString()?.lowercase().orEmpty()
                    if (hint.contains(lowerHint) || t.contains(lowerHint) || d.contains(lowerHint)) {
                        return node
                    }
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let(queue::addLast)
            }
        }
        return focused?.takeIf { it.isEditable } ?: firstEditable
    }

    fun performGlobal(action: Int): Boolean {
        return performGlobalAction(action)
    }

    suspend fun captureScreenBitmap(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return null
        }
        return suspendCancellableCoroutine { continuation ->
            try {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    screenshotExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            try {
                                val hwBitmap = Bitmap.wrapHardwareBuffer(
                                    screenshot.hardwareBuffer,
                                    screenshot.colorSpace
                                )
                                val softwareBitmap = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                                hwBitmap?.recycle()
                                screenshot.hardwareBuffer.close()
                                val scaled = softwareBitmap?.let { scaleDown(it, 1024) }
                                if (scaled != null && scaled !== softwareBitmap) {
                                    softwareBitmap.recycle()
                                }
                                if (continuation.isActive) {
                                    continuation.resume(scaled)
                                } else {
                                    scaled?.recycle()
                                }
                            } catch (e: Exception) {
                                Log.e(TAG, "Screenshot conversion failed", e)
                                if (continuation.isActive) continuation.resume(null)
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            Log.w(TAG, "takeScreenshot failed with error code $errorCode")
                            if (continuation.isActive) continuation.resume(null)
                        }
                    }
                )
            } catch (e: Exception) {
                Log.e(TAG, "takeScreenshot invocation failed", e)
                if (continuation.isActive) continuation.resume(null)
            }
        }
    }

    private fun scaleDown(bitmap: Bitmap, maxDim: Int): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        val longest = maxOf(width, height)
        if (longest <= maxDim) return bitmap
        val ratio = maxDim.toFloat() / longest.toFloat()
        return Bitmap.createScaledBitmap(
            bitmap,
            (width * ratio).toInt().coerceAtLeast(1),
            (height * ratio).toInt().coerceAtLeast(1),
            true
        )
    }

    companion object {
        private const val TAG = "MaxAccessibilitySvc"
        private const val MAX_NODES = 180
        private const val MAX_DEPTH = 14

        @Volatile
        var instance: MaxAccessibilityService? = null
            private set

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _activePackage = MutableStateFlow("")
        val activePackage: StateFlow<String> = _activePackage.asStateFlow()

        private val _latestSnapshot = MutableStateFlow(ScreenSnapshot())
        val latestSnapshot: StateFlow<ScreenSnapshot> = _latestSnapshot.asStateFlow()
    }
}
