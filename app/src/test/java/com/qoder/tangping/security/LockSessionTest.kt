package com.qoder.tangping.security

import com.qoder.tangping.domain.AuthCodes
import com.qoder.tangping.domain.LockEnv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 直接跑指纹锁状态机：这些正是「不给指纹就看不到数据」「删类目要二次指纹」的核心行为。
 * 状态机不依赖 Android，所以这里量到的就是 App 里真实走的那套逻辑。
 */
class LockSessionTest {

    private val phone = LockEnv(34, AuthCodes.CAN_AUTHENTICATE, true)
    private val noLock = LockEnv(34, AuthCodes.ERROR_NO_BIOMETRICS, false)

    @Test
    fun freshSessionIsLockedAndShowsNothing() {
        val s = LockSession()
        assertFalse(s.unlocked)
        assertFalse(s.busy)
        assertNull(s.message)
    }

    @Test
    fun openLockOnlyClearsAfterSuccessfulVerification() {
        val s = LockSession()
        var result: Boolean? = null
        assertTrue(s.request(phone) { result = it })
        assertTrue(s.busy)
        assertFalse("弹窗期间不能露数据", s.unlocked)

        s.succeed()
        assertEquals(true, result)
        assertFalse(s.busy)
        // request 本身不解锁，解锁由「打开应用」那条回调显式触发
        assertFalse(s.unlocked)
        s.markUnlocked()
        assertTrue(s.unlocked)
    }

    @Test
    fun cancellingKeepsEverythingLockedAndExplainsWhy() {
        val s = LockSession()
        var result: Boolean? = null
        s.request(phone) { result = it }
        s.fail(AuthCodes.ERROR_USER_CANCELED)
        assertEquals(false, result)
        assertFalse(s.unlocked)
        assertFalse(s.busy)
        assertNotNull(s.message)
        assertTrue(s.message!!.contains("锁定"))
    }

    @Test
    fun secondVerificationForCategoryDeleteNeverUnlocksTheApp() {
        val s = LockSession()
        // 先正常解锁进入
        s.request(phone) { if (it) s.markUnlocked() }
        s.succeed()
        assertTrue(s.unlocked)

        // 删除类目：第二次验证，通过与否都不该改变解锁状态，只回调结果
        var deleted = false
        assertTrue(s.request(phone) { ok -> deleted = ok })
        s.succeed()
        assertTrue(deleted)
        assertTrue(s.unlocked)

        var deleted2 = false
        s.request(phone) { ok -> deleted2 = ok }
        s.fail(AuthCodes.ERROR_USER_CANCELED)
        assertFalse("取消二次验证不能删掉类目", deleted2)
        assertTrue(s.unlocked)
    }

    @Test
    fun repeatedTapsDoNotStackVerifications() {
        val s = LockSession()
        var calls = 0
        assertTrue(s.request(phone) { calls++ })
        repeat(5) { assertFalse(s.request(phone) { calls++ }) }
        s.succeed()
        assertEquals(1, calls)
        // 结束后可以再发起
        assertTrue(s.request(phone) { calls++ })
        s.succeed()
        assertEquals(2, calls)
    }

    @Test
    fun failedFingerKeepsThePromptOpenForRetry() {
        val s = LockSession()
        var calls = 0
        s.request(phone) { calls++ }
        s.hint()
        assertTrue("单次比对失败不算结束", s.busy)
        assertEquals(0, calls)
        assertNotNull(s.message)
        s.hint()
        s.succeed()
        assertEquals(1, calls)
        assertNull(s.message)
    }

    @Test
    fun goingToBackgroundRelocksAndDropsThePendingCallback() {
        val s = LockSession()
        var unlocked = false
        s.request(phone) { if (it) { unlocked = true; s.markUnlocked() } }
        s.succeed()
        assertTrue(unlocked)

        assertTrue(s.onHostStopped())
        assertFalse(s.unlocked)
        assertNull("上锁要清掉提示，回前台才会自动再弹一次", s.message)

        // 迟到的成功回调不能再把 App 解锁
        s.succeed()
        assertFalse(s.unlocked)
    }

    @Test
    fun lockWhilePromptIsOpenCancelsItSilently() {
        val s = LockSession()
        var calls = 0
        s.request(phone) { calls++ }
        s.lock()
        assertFalse(s.busy)
        assertFalse(s.unlocked)
        s.fail(AuthCodes.ERROR_CANCELED)   // 系统弹窗被取消后迟到的回调
        assertEquals(0, calls)
        assertNull(s.message)
    }

    @Test
    fun credentialScreenOnTopDoesNotRelockTheHost() {
        val s = LockSession()
        var ok = false
        assertTrue(s.request(LockEnv(27, AuthCodes.ERROR_HW_NOT_PRESENT, true)) { ok = it })
        s.markCredentialScreen(true)
        assertFalse("系统密码页盖在上面时不能上锁", s.onHostStopped())
        s.markCredentialScreen(false)
        s.succeed()
        assertTrue(ok)
    }

    @Test
    fun noLockEnrolledReportsHonestlyAndRequiresExplicitAcknowledgement() {
        val s = LockSession()
        var result: Boolean? = null
        assertFalse("没有可用验证方式时不该弹系统界面", s.request(noLock) { result = it })
        assertEquals(false, result)
        assertFalse(s.unlocked)
        assertTrue(s.message!!.contains("无法做任何验证"))

        assertFalse("有指纹的机器不允许绕过", s.enterWithoutVerification(phone))
        assertTrue(s.enterWithoutVerification(noLock))
        assertTrue(s.unlocked)
    }

    @Test
    fun lockoutStillLeavesTheAppLockedWithNextStep() {
        val s = LockSession()
        s.request(phone) { }
        s.fail(AuthCodes.ERROR_LOCKOUT)
        assertFalse(s.unlocked)
        assertTrue(s.message!!.contains("30 秒"))
        // 重试一次仍能正常走通
        assertTrue(s.request(phone) { if (it) s.markUnlocked() })
        s.succeed()
        assertTrue(s.unlocked)
        assertNull(s.message)
    }

    @Test
    fun manyLockUnlockCyclesStayStable() {
        val s = LockSession()
        var successes = 0
        repeat(30) { i ->
            assertTrue(s.request(phone) { if (it) successes++ })
            if (i % 3 == 0) {
                s.fail(AuthCodes.ERROR_USER_CANCELED)
                assertFalse(s.unlocked)
            } else {
                s.succeed()
                s.markUnlocked()
                assertTrue(s.unlocked)
                s.onHostStopped()
                assertFalse(s.unlocked)
            }
        }
        assertEquals(20, successes)
        assertFalse(s.busy)
        assertFalse(s.unlocked)
    }
}