package com.qoder.tangping

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.qoder.tangping.data.Repo
import com.qoder.tangping.data.Store
import com.qoder.tangping.domain.computePlan
import com.qoder.tangping.domain.needsOnboarding
import com.qoder.tangping.security.LockGate
import com.qoder.tangping.ui.AssetsScreen
import com.qoder.tangping.ui.CashflowScreen
import com.qoder.tangping.ui.LockScreen
import com.qoder.tangping.ui.OnboardingScreen
import com.qoder.tangping.ui.OverviewScreen
import com.qoder.tangping.ui.Privacy
import com.qoder.tangping.ui.ReportPng
import com.qoder.tangping.ui.ReportShareDialog
import com.qoder.tangping.ui.SettingsScreen
import com.qoder.tangping.ui.TangPingTheme
import com.qoder.tangping.ui.appColors
import com.qoder.tangping.ui.buildReport
import com.qoder.tangping.ui.moneyStyle
import com.qoder.tangping.ui.renderReport
import com.qoder.tangping.ui.saveReportPng
import com.qoder.tangping.ui.shareReportImage
import com.qoder.tangping.ui.toggleHideAmounts
import com.qoder.tangping.ui.wan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repo = Repo(Store(applicationContext))
        // 冷启动就把落盘的隐藏状态装上，避免第一帧闪出真实金额
        Privacy.hideAmounts = repo.data.settings.hideAmounts
        val gate = LockGate(this)
        // 切到后台就重新上锁；回前台重新探测本机能力（用户可能刚录了指纹）
        lifecycle.addObserver(object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                when (event) {
                    Lifecycle.Event.ON_STOP -> gate.onHostStopped()
                    Lifecycle.Event.ON_START -> gate.refreshEnv()
                    else -> Unit
                }
            }
        })
        setContent {
            TangPingTheme {
                CompositionLocalProvider(LocalLockGate provides gate) {
                    AppRoot(repo, gate)
                }
            }
        }
    }
}

/** 页面里要发起二次指纹验证时从这里取闸门，不用一层层往下传 */
val LocalLockGate = staticCompositionLocalOf<LockGate> { error("LockGate 未提供") }

private data class Tab(val emoji: String, val label: String, val title: String, val subtitle: String)

private val tabs = listOf(
    Tab("🛋", "总览", "我要躺平", "看看离躺平还有多远"),
    Tab("💰", "资产", "资产明细", "银行 · 理财 · 股票 · 养老金 · 公积金"),
    Tab("🔁", "收支", "额外收入与支出", "按月 / 每季 / 按年 / 一次性，直接走本金"),
    Tab("⚙️", "配置", "躺平配置", "城市目标 · 家庭 · 汇率 · 数据")
)

@Composable
fun AppRoot(repo: Repo, gate: LockGate) {
    // 指纹没过关就只有锁屏页：不读 plan、不渲染任何金额，也没有任何可编辑入口
    if (!gate.unlocked) {
        LockScreen(gate)
        return
    }

    var tab by remember { mutableStateOf(0) }
    var onboard by remember { mutableStateOf(needsOnboarding(repo.data)) }
    val c = appColors
    val plan = remember(repo.data) { computePlan(repo.data) }

    // 落盘状态 → 运行期开关：恢复备份、覆盖安装后也按存下来的偏好走
    LaunchedEffect(repo.data.settings.hideAmounts) {
        Privacy.hideAmounts = repo.data.settings.hideAmounts
    }

    // 分享报表：点按钮才生成，生成好先预览，用户确认后才拉起系统分享
    val ctx = LocalContext.current
    var sharing by remember { mutableStateOf(false) }
    var png by remember { mutableStateOf<ReportPng?>(null) }
    var reportError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(sharing) {
        if (!sharing) return@LaunchedEffect
        png = null
        reportError = null
        val spec = buildReport(
            repo.data, plan, LocalDate.now(),
            LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        )
        withContext(Dispatchers.IO) {
            runCatching {
                val bmp = renderReport(spec)
                ReportPng(bmp, saveReportPng(ctx, bmp))
            }
        }.onSuccess { png = it }
            .onFailure { reportError = "报表图片生成失败：${it.message ?: it.javaClass.simpleName}" }
    }
    if (sharing) {
        ReportShareDialog(
            png = png,
            error = reportError,
            masked = Privacy.hideAmounts,
            onShare = {
                val ready = png
                if (ready != null) {
                    runCatching { shareReportImage(ctx, ready.file) }
                        .onFailure { reportError = "拉起分享失败：${it.message ?: it.javaClass.simpleName}" }
                    if (reportError == null) sharing = false
                }
            },
            onDismiss = { sharing = false }
        )
    }

    // 第一次用（或刚清空过数据）先走引导，把测算要用的几个必填项收齐再进主界面
    if (onboard) {
        OnboardingScreen(repo, onDone = { onboard = false })
        return
    }

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .systemBarsPadding()
    ) {
        // 顶部标题条：当前页面 + 总资产胶囊
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(tabs[tab].title, fontSize = 20.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(1.dp))
                Text(
                    tabs[tab].subtitle,
                    fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            HeaderIcon(
                emoji = if (Privacy.hideAmounts) "🙈" else "👁",
                hint = if (Privacy.hideAmounts) "显示金额" else "隐藏金额",
                active = Privacy.hideAmounts,
                onClick = { toggleHideAmounts(repo) }
            )
            Spacer(Modifier.width(6.dp))
            HeaderIcon(emoji = "📤", hint = "分享报表", active = false, onClick = { sharing = true })
            Spacer(Modifier.width(8.dp))
            TotalChip(
                label = "总资产",
                value = wan(plan.totalNow),
                ok = plan.canLieFlat,
                positive = c.positive,
                warn = c.accentBottom,
                shadow = c.cardShadow,
                edge = c.badgeEdge
            )
        }

        Box(Modifier.weight(1f)) {
            when (tab) {
                0 -> OverviewScreen(
                    repo,
                    onGoAssets = { tab = 1 },
                    onGoSettings = { tab = 3 }
                )
                1 -> AssetsScreen(repo)
                2 -> CashflowScreen(repo)
                else -> SettingsScreen(repo, onStartOnboarding = { onboard = true })
            }
        }

        BottomBar(
            current = tab,
            onSelect = { tab = it }
        )
    }
}

/** 顶栏小圆钮：隐藏金额 / 分享报表。hint 走无障碍朗读，图标本身只是表情 */
@Composable
private fun HeaderIcon(emoji: String, hint: String, active: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val c = appColors
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, tween(150), label = "headIcon")
    val shape = CircleShape
    Box(
        Modifier.size(34.dp).graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(if (active) scheme.primaryContainer else scheme.surface)
            .border(1.dp, if (active) scheme.primary else c.badgeEdge, shape)
            .clickable(
                interactionSource = source, indication = LocalIndication.current,
                onClick = onClick
            )
            .semantics { contentDescription = hint },
        contentAlignment = Alignment.Center
    ) { Text(emoji, fontSize = 15.sp) }
}

/** 顶栏右侧的总资产胶囊：淡边 + 柔投影 + 状态点带一圈光晕，和下面的主卡呼应 */
@Composable
private fun TotalChip(
    label: String,
    value: String,
    ok: Boolean,
    positive: Color,
    warn: Color,
    shadow: Color,
    edge: Color
) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(50)
    val dot = if (ok) positive else warn
    Box(
        Modifier.shadow(3.dp, shape, ambientColor = shadow, spotColor = shadow)
            .clip(shape).background(scheme.surface).border(1.dp, edge, shape)
            .padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).clip(CircleShape).background(dot.copy(alpha = 0.20f)), contentAlignment = Alignment.Center) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(dot))
            }
            Spacer(Modifier.width(7.dp))
            Text(label, fontSize = 11.sp, color = scheme.onSurfaceVariant)
            Spacer(Modifier.width(5.dp))
            Text(
                value, fontSize = 14.sp, fontWeight = FontWeight.Bold, style = moneyStyle,
                color = scheme.onSurface
            )
        }
    }
}

@Composable
private fun BottomBar(current: Int, onSelect: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val c = appColors
    val shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
    Column(
        Modifier.fillMaxWidth()
            .shadow(12.dp, shape, clip = false, ambientColor = c.cardShadow, spotColor = c.cardShadow)
            .clip(shape).background(scheme.surface)
    ) {
        // 一条跟主卡同色系的发丝线，底部栏和上面的内容不再硬切
        Box(
            Modifier.fillMaxWidth().height(1.dp).background(
                Brush.horizontalGradient(
                    listOf(
                        Color.Transparent, c.heroTop.copy(alpha = 0.32f),
                        c.accentTop.copy(alpha = 0.32f), Color.Transparent
                    )
                )
            )
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp)) {
            tabs.forEachIndexed { i, t ->
                val active = i == current
                val source = remember { MutableInteractionSource() }
                val pressed by source.collectIsPressedAsState()
                val fg by animateColorAsState(
                    targetValue = if (active) scheme.primary else scheme.onSurfaceVariant,
                    animationSpec = tween(220), label = "tabFg"
                )
                val pill by animateColorAsState(
                    targetValue = if (active) scheme.primaryContainer.copy(alpha = 0.9f) else Color.Transparent,
                    animationSpec = tween(220), label = "tabPill"
                )
                val iconScale by animateFloatAsState(
                    targetValue = if (pressed) 0.9f else if (active) 1.08f else 1f,
                    animationSpec = tween(160), label = "tabScale"
                )
                val iconAlpha by animateFloatAsState(
                    targetValue = if (active) 1f else 0.68f,
                    animationSpec = tween(220), label = "tabAlpha"
                )
                Column(
                    Modifier.weight(1f)
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(
                            interactionSource = source, indication = LocalIndication.current,
                            onClick = { onSelect(i) }
                        )
                        .padding(top = 4.dp, bottom = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(Modifier.height(23.dp), contentAlignment = Alignment.Center) {
                        Text(
                            t.emoji, fontSize = 17.sp,
                            modifier = Modifier.graphicsLayer {
                                scaleX = iconScale; scaleY = iconScale; alpha = iconAlpha
                            }
                        )
                    }
                    Spacer(Modifier.height(3.dp))
                    Box(
                        Modifier.clip(CircleShape).background(pill)
                            .padding(horizontal = 10.dp, vertical = 2.dp)
                    ) {
                        Text(
                            t.label, fontSize = 11.sp, lineHeight = 13.sp, maxLines = 1,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = fg
                        )
                    }
                }
            }
        }
    }
}
