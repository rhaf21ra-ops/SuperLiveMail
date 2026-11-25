package com.alimqotri.superlivemail

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class OtpAccessibilityService : AccessibilityService() {

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        val store = try { MailStore(this) } catch (_: Exception) { return }
        val target = store.setting("target_package").trim()
        val otp = store.setting("pending_otp").trim()

        if (target.isBlank() || otp.isBlank() || event.packageName?.toString() != target) return
        if (!otp.all { it.isDigit() } || otp.length !in 4..8) return

        val root = rootInActiveWindow ?: return
        val fields = mutableListOf<AccessibilityNodeInfo>()
        collectEditable(root, fields)
        val focused = fields.firstOrNull { it.isFocused && it.isEnabled && it.isVisibleToUser }
            ?: fields.firstOrNull { it.isFocused && it.isEnabled }
            ?: return

        // SuperLive displays six boxes. When these are exposed as editable siblings,
        // fill each box; require every action to succeed (the old code always returned true).
        val siblings = mutableListOf<AccessibilityNodeInfo>()
        val parent = focused.parent
        if (parent != null) {
            for (i in 0 until parent.childCount) {
                parent.getChild(i)?.let { node ->
                    if (node.isEditable && node.isEnabled && node.isVisibleToUser) siblings.add(node)
                }
            }
        }

        val filledBoxes = siblings.size == otp.length && siblings.isNotEmpty() &&
            siblings.indices.all { i ->
                siblings[i].performAction(
                    AccessibilityNodeInfo.ACTION_SET_TEXT,
                    Bundle().apply {
                        putCharSequence(
                            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                            otp[i].toString()
                        )
                    }
                )
            }

        if (filledBoxes) {
            store.setSetting("pending_otp", "")
            return
        }

        // Some OTP controls are one EditText rendered as several visual boxes.
        // First try to set the complete code in the focused input.
        val setWholeCode = focused.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    otp
                )
            }
        )
        if (setWholeCode) {
            store.setSetting("pending_otp", "")
            return
        }

        // Last fallback: paste the complete code into the focused OTP input.
        // This is initiated by the enabled Accessibility service; no manual paste is needed.
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("SuperLive OTP", otp))
            focused.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val pasted = focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            if (pasted) store.setSetting("pending_otp", "")
        } catch (_: Exception) {
            // Keep pending_otp so the next accessibility event can retry.
        }
    }

    private fun collectEditable(node: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>) {
        if (node.isEditable && node.isEnabled && node.isVisibleToUser) out.add(node)
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { collectEditable(it, out) }
        }
    }

    override fun onInterrupt() {}
}
