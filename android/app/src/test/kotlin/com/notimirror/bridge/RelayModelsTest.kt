package com.notimirror.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayModelsTest {

    @Test
    fun parseCsvHandlesCommasSemicolonsNewlinesAndWhitespace() {
        val parsed = DefaultBridgePresets.parseCsv(
            " com.tencent.mm , com.tencent.mobileqq;\ncom.whatsapp , "
        )
        assertEquals(
            setOf("com.tencent.mm", "com.tencent.mobileqq", "com.whatsapp"),
            parsed
        )
    }

    @Test
    fun defaultPresetsCoverWeChatAndQqWithoutDuplicatingNativeSms() {
        assertTrue("com.tencent.xin" in DefaultBridgePresets.DEFAULT_IOS_WHITELIST)
        assertTrue("com.tencent.mqq" in DefaultBridgePresets.DEFAULT_IOS_WHITELIST)
        assertTrue("com.apple.MobileSMS" in DefaultBridgePresets.DEFAULT_IOS_WHITELIST)

        assertTrue("com.tencent.mm" in DefaultBridgePresets.DEFAULT_ANDROID_FORWARD_ALLOWLIST)
        assertTrue("com.tencent.mobileqq" in DefaultBridgePresets.DEFAULT_ANDROID_FORWARD_ALLOWLIST)
        assertTrue("com.samsung.android.messaging" in DefaultBridgePresets.DEFAULT_ANDROID_FORWARD_ALLOWLIST)
        assertTrue("com.google.android.apps.messaging" in DefaultBridgePresets.DEFAULT_ANDROID_FORWARD_ALLOWLIST)
        assertTrue("com.samsung.android.incallui" in DefaultBridgePresets.DEFAULT_ANDROID_FORWARD_ALLOWLIST)
    }
}
