package com.qoder.tangping.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v2.5 指纹锁的判定分支：全部纯函数，不依赖 Android 运行时 */
class LockTest {

    private fun env(sdk: Int, status: Int, secure: Boolean) = LockEnv(sdk, status, secure)

    @Test
    fun modernPhoneWithFingerprintUsesBiometric() {
        val e = env(34, AuthCodes.CAN_AUTHENTICATE, true)
        assertEquals(AuthMethod.BIOMETRIC, authMethodFor(e))
        assertTrue(credentialFallbackInPrompt(e))
        assertFalse(usesCredentialScreen(e))
        assertFalse(bypassAllowed(e))
        assertEquals("指纹验证并进入", unlockButtonLabel(e))
    }

    @Test
    fun android9CanPromptButHasNoCredentialFallbackInsideDialog() {
        val e = env(28, AuthCodes.CAN_AUTHENTICATE, true)
        assertEquals(AuthMethod.BIOMETRIC, authMethodFor(e))
        assertFalse(credentialFallbackInPrompt(e))
    }

    @Test
    fun android10AllowsCredentialFallbackInsideDialog() {
        assertTrue(credentialFallbackInPrompt(env(29, AuthCodes.CAN_AUTHENTICATE, true)))
        assertFalse(credentialFallbackInPrompt(env(29, AuthCodes.CAN_AUTHENTICATE, false)))
    }

    @Test
    fun noEnrolledFingerprintFallsBackToScreenLock() {
        val e = env(34, AuthCodes.ERROR_NO_BIOMETRICS, true)
        assertEquals(AuthMethod.DEVICE_CREDENTIAL, authMethodFor(e))
        assertFalse(usesCredentialScreen(e))
        assertFalse(bypassAllowed(e))
        assertEquals("用锁屏密码进入", unlockButtonLabel(e))
        assertTrue(lockStatusLine(e).contains("未录入指纹"))
    }

    @Test
    fun android8UsesTheSystemCredentialScreen() {
        val e = env(27, AuthCodes.ERROR_HW_NOT_PRESENT, true)
        assertEquals(AuthMethod.DEVICE_CREDENTIAL, authMethodFor(e))
        assertTrue(usesCredentialScreen(e))
        assertFalse(credentialFallbackInPrompt(e))
        assertTrue(lockStatusLine(e).contains("Android 8"))
        assertTrue(lockNotice(e).contains("锁屏密码"))
    }

    @Test
    fun hardwareMissingButScreenLockSetStillRequiresVerification() {
        val e = env(33, AuthCodes.ERROR_HW_NOT_PRESENT, true)
        assertEquals(AuthMethod.DEVICE_CREDENTIAL, authMethodFor(e))
        assertFalse(bypassAllowed(e))
    }

    @Test
    fun onlyNothingEnrolledAnywhereAllowsAcknowledgedEntry() {
        val e = env(34, AuthCodes.ERROR_NO_BIOMETRICS, false)
        assertEquals(AuthMethod.NONE, authMethodFor(e))
        assertTrue(bypassAllowed(e))
        assertTrue(lockNotice(e).contains("无法做任何验证"))
        // 老系统同样没锁时才允许
        assertTrue(bypassAllowed(env(26, AuthCodes.ERROR_HW_NOT_PRESENT, false)))
        assertFalse(bypassAllowed(env(26, AuthCodes.ERROR_HW_NOT_PRESENT, true)))
    }

    @Test
    fun biometricUnavailableHardwareIsNotTreatedAsReady() {
        // 硬件临时不可用（1）不能当成「可以指纹」，但设了锁屏就退密码，绝不放行
        val e = env(34, AuthCodes.ERROR_HW_UNAVAILABLE, true)
        assertEquals(AuthMethod.DEVICE_CREDENTIAL, authMethodFor(e))
        val bare = env(34, AuthCodes.ERROR_HW_UNAVAILABLE, false)
        assertEquals(AuthMethod.NONE, authMethodFor(bare))
    }

    @Test
    fun everyStatusLineAndNoticeIsNonEmptyChinese() {
        val cases = listOf(
            env(34, AuthCodes.CAN_AUTHENTICATE, true),
            env(34, AuthCodes.CAN_AUTHENTICATE, false),
            env(30, AuthCodes.ERROR_NO_BIOMETRICS, true),
            env(28, AuthCodes.CAN_AUTHENTICATE, false),
            env(27, AuthCodes.ERROR_HW_NOT_PRESENT, true),
            env(26, AuthCodes.ERROR_HW_NOT_PRESENT, false)
        )
        cases.forEach { e ->
            assertTrue(lockStatusLine(e).isNotBlank())
            assertTrue(lockNotice(e).isNotBlank())
            assertTrue(lockSummary(e).isNotBlank())
            assertTrue(unlockButtonLabel(e).isNotBlank())
        }
        // 没有锁屏密码时不能承诺「改用锁屏密码兜底」
        assertFalse(lockNotice(env(34, AuthCodes.CAN_AUTHENTICATE, false)).contains("改用锁屏密码"))
    }

    @Test
    fun cancelAndTimeoutTellTheUserTheyAreStillLocked() {
        assertTrue(authErrorText(AuthCodes.ERROR_USER_CANCELED).contains("锁定"))
        assertTrue(authErrorText(AuthCodes.ERROR_CANCELED).contains("锁定"))
        assertTrue(authErrorText(AuthCodes.ERROR_TIMEOUT).contains("重试"))
    }

    @Test
    fun everyKnownErrorCodeHasActionableChineseText() {
        // 8 = VENDOR，本来就该用系统原话兜底，单独在下一个用例里测
        val codes = listOf(1, 2, 3, 4, 5, 7, 9, 10, 11, 12, 14, 15)
        codes.forEach { code ->
            val text = authErrorText(code)
            assertTrue("code $code 没有文案", text.isNotBlank())
            assertNotEquals("code $code 文案重复兜底", "验证失败，请重试", text)
        }
        assertTrue(authErrorText(AuthCodes.ERROR_LOCKOUT).contains("30 秒"))
        assertTrue(authErrorText(AuthCodes.ERROR_NO_BIOMETRICS).contains("录入"))
        assertTrue(authErrorText(AuthCodes.ERROR_LOCKOUT_PERMANENT).contains("锁屏密码"))
    }

    @Test
    fun unknownCodeFallsBackToVendorStringThenGenericText() {
        assertEquals("厂商说没读到", authErrorText(AuthCodes.ERROR_VENDOR, "厂商说没读到"))
        assertEquals("验证失败，请重试", authErrorText(AuthCodes.ERROR_VENDOR, "  "))
        assertEquals("验证失败，请重试", authErrorText(999, null))
        assertEquals("系统原话", authErrorText(999, "系统原话"))
        assertTrue(AUTH_RETRY_HINT.contains("再按一次"))
    }

    @Test
    fun backgroundRelocksExceptWhileTheCredentialScreenIsOnTop() {
        assertTrue(shouldRelockOnStop(false))
        assertFalse(shouldRelockOnStop(true))
    }

    @Test
    fun backgroundRelocksExceptWhileTheFilePickerIsInFlight() {
        // v4.1.2：SAF 备份/恢复在途豁免重锁，否则回前台重锁会丢 SAF 回调（0 字节备份）
        assertFalse(shouldRelockOnStop(false, true))
        assertFalse(shouldRelockOnStop(true, true))
        assertTrue(shouldRelockOnStop(false, false))
        assertFalse(shouldRelockOnStop(true, false))
    }

    @Test
    fun categoryDeleteMessageMentionsCountAndSecondVerification() {
        val withEntries = categoryDeleteMessage("基金", 3)
        assertTrue(withEntries.contains("「基金」"))
        assertTrue(withEntries.contains("3 笔"))
        assertTrue(withEntries.contains("一起删掉"))
        assertTrue(withEntries.contains("再按一次指纹"))
        val empty = categoryDeleteMessage("空类目", 0)
        assertTrue(empty.contains("只会移除类目本身"))
        assertTrue(empty.contains("再按一次指纹"))
    }

    @Test
    fun authenticatorMasksMatchThePlatformConstants() {
        // 组合掩码：弱生物识别 + 锁屏密码；纯密码分支不能带生物识别位
        val both = AUTHENTICATOR_BIOMETRIC_WEAK or AUTHENTICATOR_DEVICE_CREDENTIAL
        assertEquals(33023, both)
        assertTrue(both and AUTHENTICATOR_DEVICE_CREDENTIAL != 0)
        assertTrue(AUTHENTICATOR_DEVICE_CREDENTIAL and AUTHENTICATOR_BIOMETRIC_WEAK == 0)
        assertEquals(28, BIOMETRIC_MIN_SDK)
        assertEquals(29, CREDENTIAL_IN_PROMPT_MIN_SDK)
        assertEquals(30, AUTHENTICATORS_MIN_SDK)
    }
}