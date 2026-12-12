package com.qoder.tangping.security

import android.app.Activity
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.qoder.tangping.domain.AUTHENTICATORS_MIN_SDK
import com.qoder.tangping.domain.AUTHENTICATOR_BIOMETRIC_WEAK
import com.qoder.tangping.domain.AUTHENTICATOR_DEVICE_CREDENTIAL
import com.qoder.tangping.domain.AuthCodes
import com.qoder.tangping.domain.AuthMethod
import com.qoder.tangping.domain.LockEnv
import com.qoder.tangping.domain.authMethodFor
import com.qoder.tangping.domain.credentialFallbackInPrompt
import com.qoder.tangping.domain.shouldRelockOnStop

/**
 * 应用级指纹锁（v2.5）。
 *
 * - 打开应用、切回前台都要先过系统验证，[unlocked] 为 false 时界面一律不渲染数据；
 * - 删除类目这种破坏性操作再调一次 [verify]，走同一套验证但不动 [unlocked]；
 * - 状态全在 [LockSession] 里，本类只负责探测本机能力、拉起系统界面、把结果喂回去；
 * - 只用系统框架 API（Android 9+ 的 BiometricPrompt，8.x 退回系统「确认锁屏密码」页），
 *   不引入任何新依赖，也不保存指纹相关的任何数据。
 */
class LockGate(private val activity: ComponentActivity) {

    private val session = LockSession()

    val unlocked: Boolean get() = session.unlocked
    val busy: Boolean get() = session.busy
    val message: String? get() = session.message

    /** 本机能力快照，回前台会重新探测（用户可能刚去系统里录了指纹） */
    var env by mutableStateOf(probe())
        private set

    private var cancelSignal: CancellationSignal? = null

    /** 每次上锁 / 新验证都自增，用来丢掉旧弹窗迟到的回调 */
    private var authGen = 0
    private var credentialGen = 0

    /** Android 8.x 的系统密码页；在 onCreate 里构造本类，注册时机合法 */
    private val credentialLauncher = activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        session.markCredentialScreen(false)
        if (credentialGen != authGen) return@registerForActivityResult
        val ok = result.resultCode == Activity.RESULT_OK
        if (ok) session.succeed() else session.fail(AuthCodes.ERROR_USER_CANCELED)
    }

    fun refreshEnv() {
        env = probe()
    }

    private fun probe(): LockEnv {
        val km = activity.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            biometricManager().canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // API 29 只有无参版本（等价于 WEAK）
            @Suppress("DEPRECATION") biometricManager().canAuthenticate()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // API 28 查不到录入状态，只能看有没有指纹硬件；没录指纹时系统弹窗会报 NO_BIOMETRICS
            if (activity.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT))
                AuthCodes.CAN_AUTHENTICATE
            else AuthCodes.ERROR_HW_NOT_PRESENT
        } else {
            // 8.x 没有框架指纹弹窗，这里直接报「没有硬件」，让判定走锁屏密码分支
            AuthCodes.ERROR_HW_NOT_PRESENT
        }
        return LockEnv(Build.VERSION.SDK_INT, status, km.isDeviceSecure)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun biometricManager(): BiometricManager =
        activity.getSystemService(BiometricManager::class.java)

    /** 打开应用时的解锁：成功才把 [unlocked] 置 true */
    fun unlock() {
        verify(
            title = "解锁「我要躺平」",
            subtitle = "验证指纹后才能查看和编辑资产"
        ) { ok -> if (ok) session.markUnlocked() }
    }

    /**
     * 发起一次系统验证。[onResult] 一定在主线程回调，取消 / 失败都会回调 false。
     * 同一时刻只允许一个验证在跑，重复调用直接忽略。
     */
    fun verify(title: String, subtitle: String, onResult: (Boolean) -> Unit) {
        refreshEnv()
        if (!session.request(env, onResult)) return
        val gen = ++authGen
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            promptBiometric(gen, title, subtitle)
        } else {
            confirmCredential(gen, title, subtitle)
        }
    }

    /** 本机确实没有任何锁时，用户明确知情后进入（唯一一条不经系统验证的路） */
    fun enterWithoutLock() {
        refreshEnv()
        session.enterWithoutVerification(env)
    }

    /** 立即上锁：取消在跑的验证，隐藏全部数据 */
    fun lock() {
        authGen++
        cancelSignal?.cancel()
        cancelSignal = null
        session.lock()
    }

    /** 宿主 onStop：除了系统密码页 / 文件选择器盖在上面这两种情况，一律重新上锁 */
    fun onHostStopped() {
        if (!shouldRelockOnStop(session.credentialScreenInFlight, pickerInFlight)) return
        lock()
    }

    /**
     * v4.1.2：外部文件选择器（SAF 备份/恢复）在途标记。
     * 选择器盖在上面时宿主走 onStop，若重锁，回前台先弹指纹、设置页离开 composition，
     * rememberLauncherForActivityResult 的回调被丢弃 → 备份 0 字节。launch 前置位、回调清位。
     */
    var pickerInFlight by mutableStateOf(false)
        private set

    fun markPickerInFlight(inFlight: Boolean) {
        pickerInFlight = inFlight
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun promptBiometric(gen: Int, title: String, subtitle: String) {
        val e = env
        val withCredential = credentialFallbackInPrompt(e)
        val builder = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setDescription("验证由系统完成，本 App 只拿到「通过 / 不通过」，不会读取或保存指纹。")

        if (Build.VERSION.SDK_INT >= AUTHENTICATORS_MIN_SDK) {
            val mask = if (authMethodFor(e) == AuthMethod.BIOMETRIC) {
                AUTHENTICATOR_BIOMETRIC_WEAK or
                        (if (withCredential) AUTHENTICATOR_DEVICE_CREDENTIAL else 0)
            } else {
                AUTHENTICATOR_DEVICE_CREDENTIAL
            }
            builder.setAllowedAuthenticators(mask)
            // 允许密码兜底时系统自带「取消」，再设负按钮会抛异常
            if (mask and AUTHENTICATOR_DEVICE_CREDENTIAL == 0) {
                builder.setNegativeButton("取消", activity.mainExecutor) { _, _ ->
                    if (gen == authGen) session.fail(AuthCodes.ERROR_USER_CANCELED)
                }
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && withCredential) {
            @Suppress("DEPRECATION")
            builder.setDeviceCredentialAllowed(true)
        } else {
            builder.setNegativeButton("取消", activity.mainExecutor) { _, _ ->
                if (gen == authGen) session.fail(AuthCodes.ERROR_USER_CANCELED)
            }
        }

        val signal = CancellationSignal()
        cancelSignal = signal
        builder.build().authenticate(
            signal,
            activity.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (gen != authGen) return
                    cancelSignal = null
                    session.succeed()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    if (gen != authGen) return
                    cancelSignal = null
                    session.fail(errorCode, errString?.toString())
                }

                override fun onAuthenticationFailed() {
                    // 弹窗还开着，可以继续按，只更新提示
                    if (gen == authGen) session.hint()
                }

                override fun onAuthenticationHelp(helpCode: Int, helpString: CharSequence?) {
                    if (gen != authGen) return
                    val text = helpString?.toString()?.takeIf { it.isNotBlank() }
                    if (text != null) session.hint(text) else session.hint()
                }
            }
        )
    }

    private fun confirmCredential(gen: Int, title: String, subtitle: String) {
        val km = activity.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        @Suppress("DEPRECATION")
        val intent = km.createConfirmDeviceCredentialIntent(title, subtitle)
        if (intent == null) {
            session.failWith("系统没有提供密码验证界面，请先在系统设置里设置锁屏密码")
            return
        }
        credentialGen = gen
        session.markCredentialScreen(true)
        try {
            credentialLauncher.launch(intent)
        } catch (e: ActivityNotFoundException) {
            session.markCredentialScreen(false)
            session.failWith("本机打不开系统验证界面：${e.message ?: "未知原因"}")
        }
    }
}