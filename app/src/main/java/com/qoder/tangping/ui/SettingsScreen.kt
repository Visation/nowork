package com.qoder.tangping.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qoder.tangping.LocalLockGate
import com.qoder.tangping.data.*
import com.qoder.tangping.domain.clampAges
import com.qoder.tangping.domain.computePlan
import com.qoder.tangping.domain.lockNotice
import com.qoder.tangping.domain.lockSummary

@Composable
fun SettingsScreen(repo: Repo, onStartOnboarding: () -> Unit = {}) {
    val data = repo.data
    val s = data.settings
    val c = appColors
    val plan = remember(data) { computePlan(data) }
    var addCity by remember { mutableStateOf(false) }
    var showAllCities by remember { mutableStateOf(false) }
    var cityName by remember { mutableStateOf("") }
    var cityAmountWan by remember { mutableStateOf(500.0) }
    var addChild by remember { mutableStateOf(false) }
    var deletingCity by remember { mutableStateOf<CityTarget?>(null) }
    var deletingChild by remember { mutableStateOf<Child?>(null) }
    var pending by remember { mutableStateOf<AppData?>(null) }
    var reset by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var securityMsg by remember { mutableStateOf<String?>(null) }
    val gate = LocalLockGate.current

    val context = LocalContext.current
    val jsonTypes = arrayOf("application/json", "text/plain", "application/octet-stream")
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        gate.markPickerInFlight(false)   // v4.1.2：选择器已回，恢复回前台重锁口径
        status = when {
            uri == null -> "已取消备份"
            Backup.export(context, uri, repo.data) -> "已备份到：${uri.lastPathSegment ?: uri}"
            else -> "备份失败（该位置不可写）"
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        gate.markPickerInFlight(false)
        val loaded = uri?.let { Backup.import(context, it) }
        when {
            uri == null -> status = "已取消恢复"
            loaded == null -> status = "这个文件不是本 App 的备份，未做任何改动"
            else -> pending = loaded      // 先确认，再覆盖
        }
    }

    // 输入框是自由文本，负数/离谱值会直接把推演算歪（负开销、-3% 通胀…），落库前先夹住上限与非负
    fun patch(f: (Settings) -> Settings) = repo.setSettings { saneSettings(f(it)) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)
    ) {
        repo.loadWarning?.let { w ->
            CardShell(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                container = MaterialTheme.colorScheme.errorContainer,
                border = MaterialTheme.colorScheme.error,
                radius = 16.dp, padding = 14.dp
            ) {
                Text("数据读取有异常", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(3.dp))
                Text(w, fontSize = 12.sp, color = MaterialTheme.colorScheme.onErrorContainer)
                repo.prevFilePath()?.let {
                    Spacer(Modifier.height(3.dp))
                    Text("上次写盘前的快照：${it.substringAfterLast('/')}", fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }

        SectionCard(
            title = "当前推算结果",
            subtitle = "改下面任何一项，这里会实时变化",
            icon = "🎯"
        ) {
            KeyRow("躺平目标", (if (plan.targetSet) wan(plan.target) else "未设置") + "（${plan.targetSource}）")
            if (!plan.targetSet) {
                Text(
                    "⚠ 现在没有目标金额，目标线这条硬判据不生效 —— 结论只看了「够不够花」。选一个有预设的城市或填自定义金额。",
                    fontSize = 11.sp, color = c.negative
                )
            }
            KeyRow("可自由支配本金", wan(plan.drawable))
            KeyRow("每月可支取（${plan.drawFromAge} 岁起）", wan(plan.monthlyDraw))
            KeyRow("每月自动新增合计", wan(plan.monthlyAddTotal) + " /月")
            plan.yearsToTargetText?.let { KeyRow("按此速度够上目标线", it) }
            if (plan.monthsToTarget == null && plan.target > 0 && plan.totalNow < plan.target) {
                KeyRow("按此速度够上目标线", "到 ${s.planUntilAge} 岁也追不上", color = c.negative)
            }
            KeyRow("家庭月开销（${s.householdSize} 人）", wan(plan.householdMonthlyCost))
            KeyRow("计划躺平岁数", "${plan.lieFlatAge} 岁（${plan.lieFlatAge - s.currentAge} 年后）")
            KeyRow(
                "按现状最早可躺",
                when {
                    plan.recommendedAge != null -> "${plan.recommendedAge} 岁"
                    plan.cashOnlyAge != null -> "${s.planUntilAge} 岁前都够不上目标线"
                    else -> "${s.planUntilAge} 岁前都不够"
                },
                color = if (plan.recommendedAge != null) c.positive else MaterialTheme.colorScheme.onSurface
            )
            HorizontalDivider(Modifier.padding(vertical = 6.dp), color = c.grid)
            val ok = plan.canLieFlat
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(9.dp).clip(CircleShape)
                        .background(if (ok) c.positive else c.negative)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (ok) "结论：${s.currentAge} 岁（今天）就躺也撑得住 ✅"
                    else "结论：今天躺还不行 —— " + (when {
                        !plan.atToday.targetMet -> "手上的钱没够上 ${wan(plan.target)} 这条躺平目标线"
                        else -> "每月可支取不足或会提前见底" +
                                (plan.recommendedAge?.let { "（最早 $it 岁）" } ?: "") + "，详见首页「推荐躺平岁数」"
                    }),
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    color = if (ok) c.positive else c.negative
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "躺平目标金额是硬判据：手上的钱没够上这条固定的目标线之前，" +
                        "首页的推荐岁数、攒钱策略、每月可支取和资产走势都不会说「你能躺」。",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        SectionCard(
            "躺平金额 · 城市预设",
            subtitle = "上面的下拉框选躺平城市；下面默认只显示当前城市的金额，展开可改全部",
            icon = "🏙"
        ) {
            CityPicker(
                current = s.city,
                targets = s.cityTargets,
                onPick = { name -> patch { it.copy(city = name) } }
            )
            Spacer(Modifier.height(8.dp))
            // 选城市已经交给下拉框了，列表默认只留当前城市那一行，免得十几行金额铺在下面
            (if (showAllCities) s.cityTargets else s.cityTargets.filter { it.name == s.city })
                .forEach { ct ->
                val chosen = ct.name == s.city
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        Modifier.weight(1.1f).clip(RoundedCornerShape(10.dp))
                            .background(if (chosen) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else Color.Transparent)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (chosen) {
                            Box(
                                Modifier.size(6.dp).clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            ct.name,
                            fontSize = 14.sp,
                            fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal,
                            color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                        if (chosen) {
                            Spacer(Modifier.width(6.dp))
                            Text("当前", fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    NumField(
                        value = ct.amount / 10000.0,
                        onValueChange = { v ->
                            patch {
                                it.copy(cityTargets = it.cityTargets.map { c2 ->
                                    if (c2.name == ct.name) c2.copy(amount = v * 10000.0) else c2
                                }
                                )
                            }
                        },
                        label = "万",
                        modifier = Modifier.weight(1f)
                    )
                    LinkText(
                        "删",
                        onClick = { deletingCity = ct },
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.width(32.dp)
                    )
                }
            }
            if (!showAllCities && s.cityTargets.none { it.name == s.city }) {
                Text(
                    "当前城市「${s.city}」不在预设里，展开后可以直接改它的金额。",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (s.cityTargets.size > 1) {
                LinkText(
                    if (showAllCities) "▴ 收起，只看「${s.city}」"
                    else "▾ 展开全部 ${s.cityTargets.size} 个城市的金额",
                    onClick = { showAllCities = !showAllCities },
                    modifier = Modifier.padding(vertical = 6.dp)
                )
            }
            LinkText("＋ 添加城市", onClick = { addCity = true }, modifier = Modifier.padding(bottom = 6.dp))
            Spacer(Modifier.height(4.dp))
            NumField(
                s.customTarget / 10000.0,
                { v -> patch { it.copy(customTarget = v * 10000.0) } },
                "自定义躺平金额", "万",
                supporting = "自定义金额 > 0 时优先使用它；填 0 则用上面选中城市的预设（当前：${s.city}）"
            )
        }

        SectionCard(
            "年龄与家庭",
            subtitle = "每月可支取金额由这几项推算",
            icon = "👪"
        ) {
            Stepper(
                "当前年龄", s.currentAge,
                { v -> patch { d -> val (a, l, p) = clampAges(v, d.lieFlatAge, d.planUntilAge); d.copy(currentAge = a, lieFlatAge = l, planUntilAge = p) } },
                18, 75, "岁"
            )
            Stepper(
                "计划躺平岁数（几岁起不上班）", plan.lieFlatAge,
                { v -> patch { d -> val (a, l, p) = clampAges(d.currentAge, v, d.planUntilAge); d.copy(currentAge = a, lieFlatAge = l, planUntilAge = p) } },
                s.currentAge, (s.planUntilAge - 1).coerceAtLeast(s.currentAge), "岁"
            )
            Stepper(
                "计划躺平到（岁）", s.planUntilAge,
                { v -> patch { d -> val (a, l, p) = clampAges(d.currentAge, d.lieFlatAge, v); d.copy(currentAge = a, lieFlatAge = l, planUntilAge = p) } },
                30, 100, "岁"
            )
            val ck = plan.atPlanAge
            Text(
                "按 ${plan.lieFlatAge} 岁开始躺、${s.planUntilAge} 岁花完推算：那年可支取本金 ${wan(ck.drawable)}，" +
                        "首月能花 ${wan(ck.monthlyUsable)}，家庭月开销 ${wan(ck.costAt)}，" +
                        "目标线 ${wan(ck.targetLine)} —— " +
                        (when {
                            ck.ok -> "撑得住 ✅"
                            !ck.costOk && !ck.targetMet -> "既不够花也没到目标线 ⚠"
                            !ck.costOk -> "钱不够花 ⚠"
                            else -> "钱够花但还差 ${wan(ck.shortToTarget)} 才到目标线 ⚠"
                        }) +
                        plan.recommendedAge?.let { "；按现状最早 $it 岁就能躺" }.orEmpty() + "。",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            Stepper("家庭人口总数", s.householdSize, { v -> patch { it.copy(householdSize = v) } }, 1, 12, "人")
            NumField(
                s.perCapitaMonthlyCost, { v -> patch { it.copy(perCapitaMonthlyCost = v) } },
                "人均月开销", "元/人/月",
                supporting = "家庭月开销 = 人均 × 人口数 = ${wan(plan.householdMonthlyCost)}/月"
            )
            if (s.perCapitaMonthlyCost <= 0.0) {
                Text(
                    "⚠ 人均月开销是 0，「够不够花」就永远成立，结论没有意义。按真实生活水平填一个数。",
                    fontSize = 11.sp, color = c.negative
                )
            }
            if (s.householdSize < s.children.size + 1) {
                Text(
                    "家庭人口 ${s.householdSize} 人比「孩子 ${s.children.size} 人 + 你自己」还少，开销会算少，核对一下。",
                    fontSize = 11.sp, color = c.negative
                )
            }
        }

        SectionCard(
            "孩子的教育基金 / 压岁钱 / 零花钱",
            subtitle = "这三笔钱在推算每月可支取金额时会被刨除",
            icon = "🎒",
            action = { LinkText("＋ 添加", onClick = { addChild = true }) }
        ) {
            if (s.children.isEmpty()) {
                EmptyState("🧒", "还没有添加孩子", "孩子越多，被刨除的教育金、压岁钱、零花钱越多")
            }
            s.children.forEachIndexed { idx, ch ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        Stepper(ch.name, ch.age, { v ->
                            repo.setChildren(s.children.map { if (it.id == ch.id) it.copy(age = v) else it })
                        }, 0, 30, "岁")
                    }
                    LinkText(
                        "删",
                        onClick = { deletingChild = ch },
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.width(32.dp)
                    )
                }
                val r = plan.kidReserves.getOrNull(idx)
                if (r != null) {
                    Text(
                        "还会计提 ${r.years} 年：教育 ${wan(r.education)} · 压岁钱 ${wan(r.luckyMoney)} · 零花钱 ${wan(r.pocketMoney)}",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Stepper("计提至（孩子年龄）", s.kidFundUntilAge, { v -> patch { it.copy(kidFundUntilAge = v) } }, 3, 25, "岁")
            NumField(s.educationAnnual, { v -> patch { it.copy(educationAnnual = v) } }, "教育金", "元/年/孩")
            NumField(s.luckyMoneyAnnual, { v -> patch { it.copy(luckyMoneyAnnual = v) } }, "压岁钱", "元/年/孩")
            NumField(s.pocketMoneyMonthly, { v -> patch { it.copy(pocketMoneyMonthly = v) } }, "零花钱", "元/月/孩")
            Spacer(Modifier.height(4.dp))
            KeyRow("三个池合计被刨除", wan(plan.kidTotal), color = c.kid, bold = true)
        }

        SectionCard("家庭应急基金", subtitle = "同样从可支取金额中刨除", icon = "🛡") {
            Stepper("留几个月的开销", s.emergencyMonths, { v -> patch { it.copy(emergencyMonths = v) } }, 0, 36, "个月")
            NumField(
                s.emergencyFund, { v -> patch { it.copy(emergencyFund = v) } },
                "固定金额（0 = 按月数自动算）", "元"
            )
            Text("当前应急基金 = ${wan(plan.emergency)}", fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = moneyStyle)
            Spacer(Modifier.height(2.dp))
            Text(
                "这笔钱同样放在生息资产里按年化收益滚；「N 个月开销」的标准随通胀变高，" +
                        "收益跑不过通胀时每年从可支取池补足差额，所以它的购买力不会越放越薄。",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (plan.reserveShortfall > 0) {
                Spacer(Modifier.height(2.dp))
                Text(
                    "⚠ 应急金 + 孩子预留比全部资产还多 ${wan(plan.reserveShortfall)}，已压缩到手上真有的钱（先应急金、再教育金）。",
                    fontSize = 11.sp, color = c.negative
                )
            }
        }

        SectionCard("收益、通胀与汇率", subtitle = "外币资产按这里的汇率折算人民币", icon = "💱") {
            NumField(s.annualReturn, { v -> patch { it.copy(annualReturn = v) } }, "综合年化收益", "％")
            NumField(s.inflation, { v -> patch { it.copy(inflation = v) } }, "通胀率（开销、支取额上浮）", "％")
            Text(
                "通胀只作用在家庭开销、每月支取额和现金流上；躺平目标金额是固定数字，不随通胀变大。",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumField(
                    s.usdToCny, { v -> patch { it.copy(usdToCny = v) } },
                    "美元 → 人民币", "汇率", modifier = Modifier.weight(1f)
                )
                NumField(
                    s.hkdToCny, { v -> patch { it.copy(hkdToCny = v) } },
                    "港元 → 人民币", "汇率", modifier = Modifier.weight(1f)
                )
            }
            Text(
                "港股持仓的市值 = 股数 × 港元现价 × 港元汇率；查到的现价是行情源的报价，汇率请手动填近似值。",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (s.usdToCny <= 0.0 || s.hkdToCny <= 0.0) {
                Text(
                    "⚠ 有汇率填成了 0，对应币种的资产会被折算成 0 元，总资产和结论都会偏。",
                    fontSize = 11.sp, color = c.negative
                )
            }
            Text(
                "每月可支取按增长型年金计算：${plan.drawFromAge} 岁那年的可支配本金 ÷ Σ[(1+月通胀)^k ÷ (1+月收益)^k]，k = 0…${plan.drawMonths - 1}",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        SectionCard("安全", subtitle = "指纹锁：验证通过前不显示也不能编辑任何数据", icon = "🔐") {
            KeyRow("打开应用", "必须通过系统验证")
            KeyRow("本机验证方式", lockSummary(gate.env))
            KeyRow("切到后台再回来", "自动重新上锁")
            KeyRow("删除自定义类目", "需要第二次指纹验证")
            Text(
                lockNotice(gate.env),
                fontSize = 11.sp, lineHeight = 17.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { gate.lock() },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) { Text("立即锁定", fontSize = 13.sp) }
                OutlinedButton(
                    onClick = {
                        securityMsg = null
                        gate.verify("试一次指纹验证", "这次验证不会改动任何数据") { ok ->
                            securityMsg = if (ok) "验证通过，指纹锁工作正常"
                            else gate.message ?: "未通过验证"
                        }
                    },
                    enabled = !gate.busy,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) { Text(if (gate.busy) "验证中…" else "试一次验证", fontSize = 13.sp) }
            }
            securityMsg?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.primary)
            }
            Text(
                "指纹由 Android 系统保管，本 App 只收到「通过 / 不通过」，不会读取、保存或上传指纹信息。",
                fontSize = 11.sp, lineHeight = 17.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )
        }

        SectionCard("隐私", subtitle = "隐藏金额：给别人看屏幕时只留百分比", icon = "🙈") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("隐藏所有金额", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "顶栏 👁 按钮也能随时切换",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = s.hideAmounts, onCheckedChange = { toggleHideAmounts(repo) })
            }
            Text(
                "打开后总资产、各类目金额、图表刻度、逐年表和分享出去的报表图片都显示为 ••••；" +
                        "盈亏比例、完成度、涨跌幅照常显示。编辑弹窗里仍是你自己填的真实数字，方便改数。",
                fontSize = 11.sp, lineHeight = 17.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        SectionCard("数据", subtitle = "所有改动实时写入本机文件，不上传服务器", icon = "📦") {
            KeyRow("记录条数", "${data.entries.size} 笔资产 · ${data.cashFlows.size} 笔收支")
            KeyRow("每月自动新增合计", wan(plan.monthlyAddTotal) + " /月")
            KeyRow("主数据文件", repo.dataFilePath().substringAfterLast('/'))
            repo.prevFilePath()?.let {
                KeyRow("上次写盘前的快照", it.substringAfterLast('/'))
            }
            Text(
                "完整路径：${repo.dataFilePath()}",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "每次保存还会镜像一份到：${repo.backupDirHint()}",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "覆盖安装（同一个签名）不会动这个文件；本次打开应用后的第一次改动之前，旧内容会先存成 data.prev.json，" +
                        "万一改坏了可以拿它或镜像文件恢复。",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        gate.markPickerInFlight(true)   // v4.1.2：选择器在途豁免回前台重锁，保住 SAF 回调
                        exportLauncher.launch(Backup.suggestedFileName())
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) { Text("备份到文件", fontSize = 13.sp) }
                OutlinedButton(
                    onClick = {
                        gate.markPickerInFlight(true)
                        importLauncher.launch(jsonTypes)
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) { Text("从文件恢复", fontSize = 13.sp) }
            }
            status?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(8.dp))
            LinkText("🧭 重走一遍新手引导", onClick = onStartOnboarding)
            Text(
                "向导只重新收年龄、躺平目标、家庭开销、年化收益和孩子这几项；已经记好的资产和收支条目不会被改动。",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 6.dp)
            )
            LinkText(
                "清空所有数据",
                onClick = { reset = true },
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 2.dp)
            )
            Text(
                "「从文件恢复」会覆盖当前全部数据（包括配置）。备份文件是纯文本 JSON，可以用文件管理器查看或拷走。",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Text(
            "我要躺平 v4.0 · 行情由公开接口提供，仅供参考，不构成投资建议",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
            textAlign = TextAlign.Center
        )
    }

    if (addCity) {
        AlertDialog(
            onDismissRequest = { addCity = false },
            title = { Text("添加城市预设") },
            text = {
                Column {
                    TextFieldRow(cityName, { cityName = it }, "城市 / 地区名称")
                    Spacer(Modifier.height(8.dp))
                    NumField(cityAmountWan, { cityAmountWan = it }, "躺平金额", "万")
                }
            },
            shape = RoundedCornerShape(24.dp),
            confirmButton = {
                TextButton(onClick = {
                    val nm = cityName.trim()
                    if (nm.isNotEmpty()) {
                        patch {
                            // 同名城市不能加两条：目标金额取的是第一条，第二条改了也不生效
                            val exists = it.cityTargets.any { c2 -> c2.name == nm }
                            it.copy(
                                cityTargets = if (exists) it.cityTargets.map { c2 ->
                                    if (c2.name == nm) c2.copy(amount = cityAmountWan.coerceAtLeast(0.0) * 10000.0) else c2
                                } else it.cityTargets + CityTarget(nm, cityAmountWan.coerceAtLeast(0.0) * 10000.0)
                            )
                        }
                        showAllCities = true
                        cityName = ""
                        addCity = false
                    }
                }) { Text("添加", fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { addCity = false }) { Text("取消") } }
        )
    }

    if (addChild) {
        ChildDialog(onDismiss = { addChild = false }, onSave = { ch ->
            repo.setChildren(s.children + ch)
            addChild = false
        })
    }

    deletingCity?.let { ct ->
        DeleteConfirm(
            what = "城市预设",
            detail = "「${ct.name}」 · 躺平金额 ${wan(ct.amount)}",
            warning = if (ct.name == s.city && s.customTarget <= 0.0)
                "它正是当前选中的城市。删掉后会自动改用另一个还有金额的城市预设；一个都不剩时目标线会失效，只剩「够不够花」这一条判据。"
            else if (ct.name == s.city)
                "它正是当前选中的城市，但你填了自定义金额，目标仍按自定义金额算。"
            else "只是删掉一个预设，不影响已经录入的资产。",
            onConfirm = {
                patch { d ->
                    val left = d.cityTargets.filterNot { c2 -> c2.name == ct.name }
                    // 别让「选中的城市」指向一个已经不存在的预设，那等于悄悄关掉硬判据
                    val next = if (ct.name == d.city && d.customTarget <= 0.0)
                        left.firstOrNull { it.amount > 0.0 }?.name ?: d.city
                    else d.city
                    d.copy(cityTargets = left, city = next)
                }
                deletingCity = null
            },
            onDismiss = { deletingCity = null }
        )
    }

    deletingChild?.let { ch ->
        DeleteConfirm(
            what = "孩子",
            detail = "「${ch.name}」 · ${ch.age}岁",
            warning = "删除后这个孩子的教育金、压岁钱、零花钱不再被刨除，每月可支取金额会变大。",
            onConfirm = {
                repo.setChildren(s.children.filterNot { it.id == ch.id })
                deletingChild = null
            },
            onDismiss = { deletingChild = null }
        )
    }

    pending?.let { loaded ->
        ConfirmDialog(
            title = "用备份覆盖当前数据？",
            message = "备份文件里：${loaded.entries.size} 笔资产 · ${loaded.cashFlows.size} 笔收支 · ${loaded.categories.size} 个类目\n" +
                    "这台设备上现在是：${data.entries.size} 笔资产 · ${data.cashFlows.size} 笔收支\n\n" +
                    "恢复会整体覆盖当前数据（包括配置项），不是追加。\n确认前先想想要不要把当前数据也「备份到文件」存一份。",
            confirmLabel = "确认覆盖并恢复",
            danger = true,
            onConfirm = {
                val kept = repo.importData(loaded)
                pending = null
                status = "已恢复：${loaded.entries.size} 笔资产 · ${loaded.cashFlows.size} 笔收支" +
                        (kept?.let { "（覆盖前的数据已留档为 $it）" } ?: "（原来没有数据文件，无需留档）")
            },
            onDismiss = {
                pending = null
                status = "已取消恢复，当前数据未改动"
            }
        )
    }

    if (reset) {
        val risky = data.entries.isNotEmpty()
        if (risky) {
            ConfirmDialog(
                title = "清空所有数据",
                message = "现在有 ${data.entries.size} 笔资产、${data.cashFlows.size} 笔收支，还有 ${s.cityTargets.size} 个城市预设和 ${s.children.size} 个孩子的配置。\n\n" +
                        "全部会恢复成出厂默认。清空前的内容会留档成 data.cleared-<时间>.json，可用「从文件恢复」找回；" +
                        "也建议先点「备份到文件」存一份 JSON。\n\n确认要清空吗？",
                confirmLabel = "我已备份，确认清空",
                danger = true,
                onConfirm = {
                    repo.reset()
                    reset = false
                    status = null
                    onStartOnboarding()   // 清空之后正好重走一遍引导
                },
                onDismiss = { reset = false }
            )
        } else {
            ConfirmDialog(
                title = "清空所有数据",
                message = "当前只有配置项，没有资产和收支记录。清空后配置恢复默认。",
                confirmLabel = "确认清空",
                danger = true,
                onConfirm = {
                    repo.reset()
                    reset = false
                    status = null
                    onStartOnboarding()   // 清空之后正好重走一遍引导
                },
                onDismiss = { reset = false }
            )
        }
    }
}

/** 配置项的取值范围：只夹住「会让模型失真」的方向，不去改用户正在输入的正常数字 */
private fun saneSettings(d: Settings): Settings = d.copy(
    perCapitaMonthlyCost = d.perCapitaMonthlyCost.coerceIn(0.0, 1_000_000.0),
    annualReturn = d.annualReturn.coerceIn(0.0, 20.0),
    inflation = d.inflation.coerceIn(0.0, 15.0),
    usdToCny = d.usdToCny.coerceIn(0.0, 1000.0),
    hkdToCny = d.hkdToCny.coerceIn(0.0, 1000.0),
    educationAnnual = d.educationAnnual.coerceIn(0.0, 10_000_000.0),
    luckyMoneyAnnual = d.luckyMoneyAnnual.coerceIn(0.0, 10_000_000.0),
    pocketMoneyMonthly = d.pocketMoneyMonthly.coerceIn(0.0, 1_000_000.0),
    emergencyFund = d.emergencyFund.coerceIn(0.0, 1.0e11),
    customTarget = d.customTarget.coerceIn(0.0, 1.0e11),
    cityTargets = d.cityTargets.map { it.copy(amount = it.amount.coerceIn(0.0, 1.0e11)) }
)

@Composable
private fun ChildDialog(onDismiss: () -> Unit, onSave: (Child) -> Unit) {    var name by remember { mutableStateOf("大宝") }
    var age by remember { mutableStateOf(6) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加孩子") },
        text = {
            Column {
                TextFieldRow(name, { name = it }, "称呼")
                Spacer(Modifier.height(8.dp))
                Stepper("当前岁数", age, { age = it }, 0, 30, "岁")
            }
        },
        shape = RoundedCornerShape(24.dp),
        confirmButton = {
            TextButton(onClick = { onSave(Child(name = name.ifBlank { "孩子" }, age = age)) }) {
                Text("添加", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
