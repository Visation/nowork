package com.qoder.tangping.security

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.qoder.tangping.domain.AUTH_RETRY_HINT
import com.qoder.tangping.domain.AuthMethod
import com.qoder.tangping.domain.LockEnv
import com.qoder.tangping.domain.authErrorText
import com.qoder.tangping.domain.authMethodFor
import com.qoder.tangping.domain.bypassAllowed
import com.qoder.tangping.domain.lockNotice
import com.qoder.tangping.domain.shouldRelockOnStop

/**
 * 指纹锁的状态机（v2.5）：唯一的状态来源，[LockGate] 只负责调系统界面并把结果喂回来。
 * 这里不碰任何 Android API，所以「二次验证不会解锁」「取消后仍锁着」「后台回来重新上锁」
 * 这些关键行为都能被单测直接跑一遍。
 */
class LockSession {

    /** 只有打开应用时的那次验证成功（或本机确实无锁、用户知情进入）才为 true */
    var unlocked by mutableStateOf(false)
        private set

    /** 系统验证界面正在等用户操作 */
    var busy by mutableStateOf(false)
        private set

    var message by mutableStateOf<String?>(null)
        private set

    /** 系统「确认锁屏密码」页面是否正盖在宿主上面 */
    var credentialScreenInFlight by mutableStateOf(false)
        private set

    private var pending: ((Boolean) -> Unit)? = null

    /**
     * 申请一次验证。返回 true 表示调用方该去弹系统界面；
     * false 表示要么已经有一次在跑（重复点击），要么本机根本没有可用验证方式。
     */
    fun request(env: LockEnv, onResult: (Boolean) -> Unit): Boolean {
        if (busy) return false
        message = null
        if (authMethodFor(env) == AuthMethod.NONE) {
            message = lockNotice(env)
            onResult(false)
            return false
        }
        busy = true
        pending = onResult
        return true
    }

    /** 打开应用那次验证成功：解锁 */
    fun markUnlocked() {
        unlocked = true
    }

    fun succeed() = finish(true, null)

    fun fail(code: Int, raw: String? = null) = finish(false, authErrorText(code, raw))

    fun failWith(text: String) = finish(false, text)

    /** 单次比对没过，系统弹窗还开着，只更新提示，不算一次结束 */
    fun hint(text: String = AUTH_RETRY_HINT) {
        if (busy) message = text
    }

    fun markCredentialScreen(inFlight: Boolean) {
        credentialScreenInFlight = inFlight
    }

    /** 本机既没指纹也没锁屏密码时，用户明确知情后进入 */
    fun enterWithoutVerification(env: LockEnv): Boolean {
        if (!bypassAllowed(env)) return false
        unlocked = true
        message = null
        return true
    }

    /** 立即上锁：丢掉在跑的验证回调，隐藏全部数据 */
    fun lock() {
        pending = null
        busy = false
        credentialScreenInFlight = false
        unlocked = false
        message = null
    }

    /** 宿主 onStop；返回是否真的重新上锁了 */
    fun onHostStopped(): Boolean {
        val relock = shouldRelockOnStop(credentialScreenInFlight)
        if (relock) lock()
        return relock
    }

    private fun finish(ok: Boolean, msg: String?) {
        // 没有待回调的请求 = 已经被 lock() 丢弃的旧弹窗迟到结果，整条丢掉，
        // 否则会把提示写回刚上锁的会话，回前台就不自动弹验证了
        val cb = pending ?: return
        busy = false
        message = msg
        pending = null
        cb(ok)
    }
}