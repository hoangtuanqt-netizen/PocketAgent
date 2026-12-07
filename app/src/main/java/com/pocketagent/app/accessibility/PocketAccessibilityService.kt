package com.pocketagent.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs

class PocketAccessibilityService : AccessibilityService() {

    @Volatile
    private var lastSnapshots: List<UiElementSnapshot> = emptyList()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // On-demand tree inspection is triggered by Agent tools to save battery and CPU.
    }

    override fun onInterrupt() {
        // No continuous feedback to interrupt.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) {
            instance = null
        }
        _isConnected.value = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        _isConnected.value = false
        super.onDestroy()
    }

    suspend fun readCurrentScreen(): Result<String> = withContext(Dispatchers.Main) {
        val root = activeRootNode()
            ?: return@withContext Result.failure(
                IllegalStateException("Không thể đọc nội dung cửa sổ hiện tại. Màn hình có thể đang khóa hoặc trống.")
            )
        val parsed = ScreenTreeParser.parse(root)
        lastSnapshots = parsed.elements
        Result.success(parsed.formattedTree)
    }

    suspend fun tapByIndex(index: Int): Result<String> {
        val snapshot = lastSnapshots.firstOrNull { it.index == index }
            ?: return Result.failure(
                IllegalArgumentException("Không tìm thấy phần tử [$index]. Hãy gọi read_screen trước để cập nhật danh sách.")
            )

        val clickedByNode = withContext(Dispatchers.Main) {
            val root = activeRootNode() ?: return@withContext false
            val targetNode = findMatchingNode(root, snapshot) ?: return@withContext false
            val clickableNode = findNearestClickable(targetNode)
            clickableNode?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }

        if (clickedByNode) {
            return Result.success("Đã bấm phần tử [$index] (${snapshot.text.ifBlank { snapshot.contentDesc.ifBlank { snapshot.viewId } }}) bằng ACTION_CLICK.")
        }

        val gestureResult = tapCoordinate(snapshot.centerX.toFloat(), snapshot.centerY.toFloat())
        return gestureResult.map {
            "Đã chạm vào phần tử [$index] tại (${snapshot.centerX}, ${snapshot.centerY}) bằng cử chỉ."
        }
    }

    suspend fun tapCoordinate(x: Float, y: Float): Result<String> {
        val clampedX = x.coerceAtLeast(1f)
        val clampedY = y.coerceAtLeast(1f)
        val path = Path().apply {
            moveTo(clampedX, clampedY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGestureSuspend(gesture)
        return if (ok) {
            Result.success("Đã chạm tọa độ (${clampedX.toInt()}, ${clampedY.toInt()}).")
        } else {
            Result.failure(IllegalStateException("Không thể thực hiện cử chỉ chạm tại (${clampedX.toInt()}, ${clampedY.toInt()})."))
        }
    }

    suspend fun inputText(index: Int?, text: String): Result<String> {
        if (index != null) {
            val tapResult = tapByIndex(index)
            if (tapResult.isFailure) return tapResult
            delay(250)
        }

        val snapshot = index?.let { idx -> lastSnapshots.firstOrNull { it.index == idx } }

        return withContext(Dispatchers.Main) {
            val root = activeRootNode()
                ?: return@withContext Result.failure(
                    IllegalStateException("Không thể truy cập màn hình hiện tại để nhập văn bản.")
                )

            val targetNode = when {
                snapshot != null -> {
                    val matched = findMatchingNode(root, snapshot)
                    when {
                        matched != null && matched.isEditable -> matched
                        else -> findFocusedEditable(root) ?: matched
                    }
                }
                else -> findFocusedEditable(root)
            } ?: return@withContext Result.failure(
                IllegalStateException("Không tìm thấy ô nhập liệu đang focus. Hãy truyền index của ô nhập liệu từ read_screen.")
            )

            targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val success = targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (success) {
                Result.success("Đã nhập văn bản vào ô nhập liệu.")
            } else {
                Result.failure(IllegalStateException("Ô nhập liệu không hỗ trợ ACTION_SET_TEXT trực tiếp."))
            }
        }
    }

    suspend fun swipe(
        direction: String? = null,
        x1: Float? = null,
        y1: Float? = null,
        x2: Float? = null,
        y2: Float? = null,
        durationMs: Long = 350L
    ): Result<String> {
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels.toFloat().coerceAtLeast(100f)
        val height = metrics.heightPixels.toFloat().coerceAtLeast(100f)

        val startX: Float
        val startY: Float
        val endX: Float
        val endY: Float
        val label: String

        if (x1 != null && y1 != null && x2 != null && y2 != null) {
            startX = x1.coerceIn(1f, width - 1f)
            startY = y1.coerceIn(1f, height - 1f)
            endX = x2.coerceIn(1f, width - 1f)
            endY = y2.coerceIn(1f, height - 1f)
            label = "(${startX.toInt()},${startY.toInt()}) -> (${endX.toInt()},${endY.toInt()})"
        } else {
            val dir = direction?.trim()?.lowercase(Locale.US).orEmpty()
            when (dir) {
                "up" -> {
                    startX = width * 0.5f
                    startY = height * 0.78f
                    endX = width * 0.5f
                    endY = height * 0.22f
                    label = "up"
                }
                "down" -> {
                    startX = width * 0.5f
                    startY = height * 0.22f
                    endX = width * 0.5f
                    endY = height * 0.78f
                    label = "down"
                }
                "left" -> {
                    startX = width * 0.82f
                    startY = height * 0.5f
                    endX = width * 0.18f
                    endY = height * 0.5f
                    label = "left"
                }
                "right" -> {
                    startX = width * 0.18f
                    startY = height * 0.5f
                    endX = width * 0.82f
                    endY = height * 0.5f
                    label = "right"
                }
                else -> {
                    return Result.failure(
                        IllegalArgumentException("Hướng vuốt không hợp lệ '$direction'. Chỉ hỗ trợ: up, down, left, right hoặc tọa độ x1,y1,x2,y2.")
                    )
                }
            }
        }

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val safeDuration = durationMs.coerceIn(100L, 1500L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, safeDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchGestureSuspend(gesture)
        return if (ok) {
            Result.success("Đã vuốt màn hình ($label).")
        } else {
            Result.failure(IllegalStateException("Không thể thực hiện cử chỉ vuốt ($label)."))
        }
    }

    suspend fun performGlobal(action: String): Result<String> = withContext(Dispatchers.Main) {
        val normalized = action.trim().lowercase(Locale.US)
        val globalActionId = when (normalized) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            else -> return@withContext Result.failure(
                IllegalArgumentException("Hành động không hợp lệ '$action'. Hỗ trợ: back, home, recents, notifications.")
            )
        }
        val ok = performGlobalAction(globalActionId)
        if (ok) {
            Result.success("Đã thực hiện hành động hệ thống: $normalized.")
        } else {
            Result.failure(IllegalStateException("Không thể thực hiện hành động hệ thống: $normalized."))
        }
    }

    private suspend fun dispatchGestureSuspend(gesture: GestureDescription): Boolean =
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val dispatched = dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(false)
                        }
                    },
                    null
                )
                if (!dispatched && cont.isActive) {
                    cont.resume(false)
                }
            }
        }

    private fun activeRootNode(): AccessibilityNodeInfo? {
        rootInActiveWindow?.let { return it }
        return windows?.firstOrNull { it.isActive && it.root != null }?.root
    }

    private fun findMatchingNode(
        root: AccessibilityNodeInfo,
        snapshot: UiElementSnapshot
    ): AccessibilityNodeInfo? {
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE
        val rect = Rect()

        fun visit(node: AccessibilityNodeInfo) {
            if (!node.isVisibleToUser) return
            node.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) return

            val dist = abs(rect.centerX() - snapshot.centerX) + abs(rect.centerY() - snapshot.centerY)
            if (dist <= 80 || rect.contains(snapshot.centerX, snapshot.centerY)) {
                var score = 100 - dist
                val shortId = node.viewIdResourceName?.substringAfterLast('/')?.trim().orEmpty()
                if (snapshot.viewId.isNotEmpty() && shortId == snapshot.viewId) score += 60
                val nodeText = node.text?.toString()?.trim().orEmpty()
                if (snapshot.text.isNotEmpty() && nodeText.startsWith(snapshot.text.removeSuffix("…"))) score += 40
                val nodeDesc = node.contentDescription?.toString()?.trim().orEmpty()
                if (snapshot.contentDesc.isNotEmpty() && nodeDesc.startsWith(snapshot.contentDesc.removeSuffix("…"))) score += 40
                if (snapshot.isEditable && node.isEditable) score += 30
                if (snapshot.isClickable && node.isClickable) score += 20

                if (score > bestScore) {
                    bestScore = score
                    bestNode = node
                }
            }

            val count = node.childCount
            for (i in 0 until count) {
                val child = node.getChild(i) ?: continue
                visit(child)
            }
        }

        visit(root)
        return bestNode
    }

    private fun findNearestClickable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 6) {
            if (current.isClickable) return current
            current = current.parent
            depth++
        }
        return null
    }

    private fun findFocusedEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { focused ->
            if (focused.isEditable) return focused
        }

        var fallbackEditable: AccessibilityNodeInfo? = null
        fun visit(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (!node.isVisibleToUser) return null
            if (node.isEditable) {
                if (node.isFocused) return node
                if (fallbackEditable == null) fallbackEditable = node
            }
            val count = node.childCount
            for (i in 0 until count) {
                val child = node.getChild(i) ?: continue
                val found = visit(child)
                if (found != null) return found
            }
            return null
        }

        return visit(root) ?: fallbackEditable
    }

    companion object {
        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        @Volatile
        var instance: PocketAccessibilityService? = null
            private set
    }
}
