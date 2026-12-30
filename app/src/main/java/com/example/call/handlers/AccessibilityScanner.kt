package com.example.call.handlers

import android.view.accessibility.AccessibilityNodeInfo

object AccessibilityScanner {

    fun findButtonByTextOrResource(
        node: AccessibilityNodeInfo, 
        texts: List<String>, 
        resources: List<String>
    ): AccessibilityNodeInfo? {
        for (text in texts) {
            val res = findByText(node, text)
            if (res != null) return res
        }
        for (resId in resources) {
            val res = findByResource(node, resId)
            if (res != null) return res
        }
        return null
    }

    private fun findByText(node: AccessibilityNodeInfo, text: String): AccessibilityNodeInfo? {
        val nodeText = node.text?.toString() ?: ""
        val nodeDesc = node.contentDescription?.toString() ?: ""
        if ((nodeText.contains(text, ignoreCase = true) || nodeDesc.contains(text, ignoreCase = true)) && node.isClickable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i)
            if (child != null) {
                val found = findByText(child, text)
                if (found != null) return found
            }
        }
        return null
    }

    private fun findByResource(node: AccessibilityNodeInfo, keyword: String): AccessibilityNodeInfo? {
        val resId = node.viewIdResourceName ?: ""
        if (resId.contains(keyword, ignoreCase = true) && node.isClickable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i)
            if (child != null) {
                val found = findByResource(child, keyword)
                if (found != null) return found
            }
        }
        return null
    }

    fun findPhoneNumberInNode(node: AccessibilityNodeInfo): String? {
        val text = node.text?.toString() ?: ""
        val desc = node.contentDescription?.toString() ?: ""
        
        val regex = Regex("""(\+?\d{9,15})""")
        
        val match = regex.find(text) ?: regex.find(desc)
        if (match != null) {
            val num = match.value.replace(" ", "")
            if (num.length >= 9) return num
        }
        
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findPhoneNumberInNode(child)
            if (found != null) return found
        }
        return null
    }

    fun detectActiveCallTimer(node: AccessibilityNodeInfo): Boolean {
        val text = node.text?.toString() ?: ""
        val timePattern = Regex("""(\d{1,2}:\d{2}(:\d{2})?)""")
        
        if (timePattern.containsMatchIn(text)) {
            if (!text.contains("00:00")) {
                return true
            }
        }
        
        for (i in 0 until node.childCount) {
            val child = node.getChild(i)
            if (child != null && detectActiveCallTimer(child)) {
                return true
            }
        }
        return false
    }
}
