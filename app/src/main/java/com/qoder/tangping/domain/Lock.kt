package com.qoder.tangping.domain

/**
 * 指纹锁的判定逻辑（v2.5）：纯函数，不碰 Android API，方便单测覆盖每条分支。
 * 真正的弹窗 / 系统密码页在 security/LockGate.kt 里。
 */

/** 本机能用哪种方式验证 */
enum class AuthMethod {
    /** 系统指纹（人脸等生物识别）弹窗，Android 9+ */
    BIOMETRIC,

    /** 只能退回锁屏密码 / 图案：Android 8.x，或没录指纹但设了锁屏 */
    DEVICE_CREDENTIAL,

    /** 既没指纹也没锁屏密码，系统层面无法验证 */
    NONE
}

/**
 * 本机验证环境快照。
 * @param sdkInt Build.VERSION.SDK_INT
 * @param biometricStatus BiometricManager.canAuthenticate(BIOMETRIC_WEAK) 的原始返回码，0 = 可用
 * @param deviceSecure KeyguardManager.isDeviceSecure，是否设了锁屏密码 / 图案
 */
data class LockEnv(
    val sdkInt: Int,
    val biometricStatus: Int,
    val deviceSecure: Boolean
)

/** BiometricManager / BiometricPrompt 的返回码，抄成纯常量供单测使用 */
object AuthCodes {
    const val CAN_AUTHENTICATE = 0
    const val ERROR_HW_UNAVAILABLE = 1
    const val ERROR_UNABLE_TO_PROCESS = 2
    const val ERROR_TIMEOUT = 3
    const val ERROR_NO_SPACE = 4
    const val ERROR_CANCELED = 5
    const val ERROR_LOCKOUT = 7
    const val ERROR_VENDOR = 8
    const val ERROR_LOCKOUT_PERMANENT = 9
    const val ERROR_USER_CANCELED = 10
    const val ERROR_NO_BIOMETRICS = 11
    const val ERROR_HW_NOT_PRESENT = 12
    const val ERROR_NO_DEVICE_CREDENTIAL = 14
    const val ERROR_SECURITY_UPDATE_REQUIRED = 15
}

/** 指纹弹窗最低系统版本：Android 9（API 28）才有框架 BiometricPrompt */
const val BIOMETRIC_MIN_SDK = 28

/** setDeviceCredentialAllowed 从 API 29 才有：Android 9 的弹窗不能带密码兜底 */
const val CREDENTIAL_IN_PROMPT_MIN_SDK = 29

/** setAllowedAuthenticators 从 API 30 起才允许自由组合生物识别与锁屏密码 */
const val AUTHENTICATORS_MIN_SDK = 30

/** Authenticators.BIOMETRIC_WEAK / DEVICE_CREDENTIAL 的取值（常量会被内联，不依赖高版本类） */
const val AUTHENTICATOR_BIOMETRIC_WEAK = 255
const val AUTHENTICATOR_DEVICE_CREDENTIAL = 32768

fun authMethodFor(env: LockEnv): AuthMethod = when {
    env.sdkInt >= BIOMETRIC_MIN_SDK && env.biometricStatus == AuthCodes.CAN_AUTHENTICATE -> AuthMethod.BIOMETRIC
    env.deviceSecure -> AuthMethod.DEVICE_CREDENTIAL
    else -> AuthMethod.NONE
}

/** 系统弹窗里能不能顺带用锁屏密码兜底（指纹连错几次时不至于彻底进不来） */
fun credentialFallbackInPrompt(env: LockEnv): Boolean =
    env.sdkInt >= CREDENTIAL_IN_PROMPT_MIN_SDK && env.deviceSecure

/** 走系统「确认锁屏密码」独立页面（Android 8.x 只有这条路） */
fun usesCredentialScreen(env: LockEnv): Boolean =
    env.sdkInt < BIOMETRIC_MIN_SDK && authMethodFor(env) == AuthMethod.DEVICE_CREDENTIAL

/** 本机压根没法验证时，才允许用户明确知情后进入；否则一律先验证 */
fun bypassAllowed(env: LockEnv): Boolean = authMethodFor(env) == AuthMethod.NONE

/** 锁屏页主按钮文案 */
fun unlockButtonLabel(env: LockEnv): String = when (authMethodFor(env)) {
    AuthMethod.BIOMETRIC -> "指纹验证并进入"
    AuthMethod.DEVICE_CREDENTIAL -> "用锁屏密码进入"
    AuthMethod.NONE -> "本机无法验证"
}

/** 锁屏页顶部那行状态 */
fun lockStatusLine(env: LockEnv): String = when (authMethodFor(env)) {
    AuthMethod.BIOMETRIC -> "指纹锁已开启 · 数据已隐藏"
    AuthMethod.DEVICE_CREDENTIAL ->
        if (env.sdkInt < BIOMETRIC_MIN_SDK) "本机系统为 Android 8.x · 改用锁屏密码"
        else "未录入指纹 · 改用锁屏密码"
    AuthMethod.NONE -> "本机没有指纹，也没有锁屏密码"
}

/** 锁屏页 / 配置页的解释文案，如实说明本机到底能验什么 */
fun lockNotice(env: LockEnv): String = when (authMethodFor(env)) {
    AuthMethod.BIOMETRIC ->
        "打开应用要先按指纹，验证通过前总资产、资产、收支、配置一律不显示也不能改。" +
                (if (env.deviceSecure) "指纹连续失败时可以在系统弹窗里改用锁屏密码。" else "")
    AuthMethod.DEVICE_CREDENTIAL ->
        if (env.sdkInt < BIOMETRIC_MIN_SDK)
            "Android 8.x 没有系统指纹弹窗，改用锁屏密码 / 图案验证，通过后才能查看和编辑。"
        else "本机还没录入指纹，先用锁屏密码 / 图案验证。去系统设置录入指纹后会自动改回指纹验证。"
    AuthMethod.NONE ->
        "本机既没录指纹也没设锁屏密码，系统无法做任何验证。建议先去「设置 → 安全」录入指纹或设个锁屏密码，" +
                "再回来锁住这个 App。"
}

/** 配置页「安全」卡片里的一行摘要 */
fun lockSummary(env: LockEnv): String = when (authMethodFor(env)) {
    AuthMethod.BIOMETRIC -> "指纹验证（可用锁屏密码兜底：${if (env.deviceSecure) "是" else "否"}）"
    AuthMethod.DEVICE_CREDENTIAL -> "锁屏密码 / 图案验证"
    AuthMethod.NONE -> "无可用验证方式"
}

/** 把系统错误码翻成中文下一步动作；raw 只在没有对应文案时兜底 */
fun authErrorText(code: Int, raw: String? = null): String = when (code) {
    AuthCodes.ERROR_USER_CANCELED, AuthCodes.ERROR_CANCELED -> "已取消验证，数据仍处于锁定状态"
    AuthCodes.ERROR_TIMEOUT -> "验证超时了，再点一次按钮重试"
    AuthCodes.ERROR_LOCKOUT -> "指纹错太多次，等 30 秒后再试，或改用锁屏密码"
    AuthCodes.ERROR_LOCKOUT_PERMANENT -> "指纹已被锁定，请先用锁屏密码解锁手机"
    AuthCodes.ERROR_NO_BIOMETRICS -> "本机没有录入指纹，去系统设置录入后再试"
    AuthCodes.ERROR_NO_DEVICE_CREDENTIAL -> "本机没有设置锁屏密码，去系统设置设一个后再试"
    AuthCodes.ERROR_HW_NOT_PRESENT -> "本机没有指纹硬件，改用锁屏密码验证"
    AuthCodes.ERROR_HW_UNAVAILABLE -> "指纹硬件暂时不可用，稍后再试"
    AuthCodes.ERROR_UNABLE_TO_PROCESS -> "这次没读清楚，把手指擦干净再按一次"
    AuthCodes.ERROR_NO_SPACE -> "系统存储不足，无法完成验证"
    AuthCodes.ERROR_SECURITY_UPDATE_REQUIRED -> "系统需要安全更新后才能验证指纹"
    AuthCodes.ERROR_VENDOR -> raw?.takeIf { it.isNotBlank() } ?: "验证失败，请重试"
    else -> raw?.takeIf { it.isNotBlank() } ?: "验证失败，请重试"
}

/** 单次比对失败（弹窗不关，还能继续按）时的提示 */
const val AUTH_RETRY_HINT = "没认出这枚指纹，换个角度再按一次"

/**
 * 切到后台要不要重新上锁。
 * 例外一：系统「确认锁屏密码」页面正盖在上面（它会让宿主 Activity 走 onStop），
 * 这时候不能上锁，否则密码验对了也进不来。
 * 例外二（v4.1.2）：系统文件选择器（SAF 备份/恢复）在途。选择器盖在上面时宿主同样走 onStop，
 * 若此时重锁，回前台会先弹指纹、设置页离开 composition，SAF 的回调随之被丢弃——
 * 备份文件已被选择器创建却没人写入（0 字节）。在途豁免只覆盖选择器这一段，回调即清位。
 */
fun shouldRelockOnStop(credentialScreenInFlight: Boolean, pickerInFlight: Boolean = false): Boolean =
    !credentialScreenInFlight && !pickerInFlight

/** 删除类目二次验证弹窗的正文 */
fun categoryDeleteMessage(label: String, entryCount: Int): String = buildString {
    append("删除对象：「$label」，下面有 $entryCount 笔资产记录\n\n")
    append(
        if (entryCount > 0) "类目和这 $entryCount 笔记录会一起删掉。"
        else "该类目下没有记录，只会移除类目本身。"
    )
    append("\n这一步不能撤销，点下面按钮后还要再按一次指纹才会真正删除。")
}