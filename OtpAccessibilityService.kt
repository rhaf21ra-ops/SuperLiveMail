package com.alimqotri.superlivemail

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class OtpAccessibilityService:AccessibilityService() {
    override fun onAccessibilityEvent(event:AccessibilityEvent?) {
        if(event==null) return
        val store=try{MailStore(this)}catch(_:Exception){return}
        val target=store.setting("target_package").trim()
        val otp=store.setting("pending_otp").trim()
        if(target.isBlank()||otp.isBlank()||event.packageName?.toString()!=target) return
        val root=rootInActiveWindow ?: return
        val fields=mutableListOf<AccessibilityNodeInfo>()
        collectEditable(root,fields)
        if(fields.isEmpty()) return
        val focused=fields.firstOrNull{it.isFocused} ?: return
        // For segmented OTP widgets, only fill editable siblings of the focused box
        // when their count exactly matches the OTP length. Otherwise fill the focused field.
        val siblings=mutableListOf<AccessibilityNodeInfo>()
        val parent=focused.parent
        if(parent!=null) for(i in 0 until parent.childCount) parent.getChild(i)?.let{if(it.isEditable && it.isEnabled && it.isVisibleToUser) siblings.add(it)}
        val ok=if(siblings.size==otp.length) {
            siblings.forEachIndexed { i,node -> node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply{putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,otp[i].toString())}) }
            true
        } else {
            focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply{putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,otp)})
        }
        if(ok) store.setSetting("pending_otp","")
    }
    private fun collectEditable(node:AccessibilityNodeInfo,out:MutableList<AccessibilityNodeInfo>) {
        if(node.isEditable && node.isEnabled) out.add(node)
        for(i in 0 until node.childCount) node.getChild(i)?.let{collectEditable(it,out)}
    }
    override fun onInterrupt() {}
}
