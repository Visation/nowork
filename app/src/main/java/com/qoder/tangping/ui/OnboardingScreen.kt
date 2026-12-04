package com.qoder.tangping.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.Child
import com.qoder.tangping.data.CityTarget
import com.qoder.tangping.data.Repo
import com.qoder.tangping.data.setSettings
import com.qoder.tangping.domain.OnboardStep
import com.qoder.tangping.domain.OnboardingAnswers
import com.qoder.tangping.domain.Plan
import com.qoder.tangping.domain.applyOnboarding
import com.qoder.tangping.domain.answersFrom
import com.qoder.tangping.domain.computePlan
import com.qoder.tangping.domain.monthlyAddCny
import com.qoder.tangping.domain.valueCny
import com.qoder.tangping.domain.onboardingIssues
import com.qoder.tangping.domain.onboardingVerdict
import com.qoder.tangping.domain.previewOnboarding
import com.qoder.tangping.domain.stepIssues

/**
 * 首次启动（或「清空数据」之后）的配置向导：五个问题 + 一页预览，把测算必填项收齐，
 * 判断逻辑全在 domain/Onboarding.kt，这里只管收集答案和展示预览。
 */
@Composable
fun OnboardingScreen(repo: Repo, onDone: () -> Unit) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    val base = repo.data
    val targets = base.settings.cityTargets
    val steps = OnboardStep.values()

    var step by remember { mutableStateOf(OnboardStep.WELCOME) }
    var a by remember { mutableStateOf(answersFrom(base)) }
    val idx = steps.indexOf(step)
    val problems = stepIssues(step, a, targets)

    // 跳过 / 完成都算「引导结束」，不会再弹
    val skip = {
        repo.setSettings { it.copy(onboarded = true) }
        onDone()
    }
    val finish = {
        repo.data = applyOnboarding(base, a)
        onDone()
    }

    Column(
        Modifier.fillMaxSize().background(scheme.background).systemBarsPadding()
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, end = 12.dp, top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("新手引导", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (step == OnboardStep.WELCOME) "5 个问题 + 1 页预览，大约 1 分钟"
                    else "第 ${idx + 1} / ${steps.size} 步 · ${stepTitle(step)}",
                    fontSize = 11.sp, color = scheme.onSurfaceVariant
                )
            }
            LinkText("暂不设置 ›", onClick = skip)
        }
        ProgressBar(((idx + 1) / steps.size.toFloat()), height = 5.dp)

        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp)
        ) {
            // 缺项放在最前面：按钮这时是灰的，写在页面底下用户会以为是卡住了
            problems.forEach {
                Text(
                    "⚠ $it", fontSize = 12.sp, color = c.negative,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 3.dp)
                )
            }
            when (step) {
                OnboardStep.WELCOME -> WelcomeStep()
                OnboardStep.AGE -> AgeStep(a) { a = it }
                OnboardStep.GOAL -> GoalStep(base, a, targets) { a = it }
                OnboardStep.MONEY -> MoneyStep(base, a) { a = it }
                OnboardStep.KID -> KidStep(base, a) { a = it }
                OnboardStep.SUMMARY -> SummaryStep(base, a, targets)
            }
            Spacer(Modifier.height(8.dp))
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (idx > 0) {
                OutlinedButton(
                    onClick = { step = steps[idx - 1] },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.height(48.dp)
                ) { Text("上一步", fontSize = 14.sp) }
                Spacer(Modifier.width(10.dp))
            }
            PrimaryButton(
                text = when (step) {
                    OnboardStep.WELCOME -> "开始设置"
                    OnboardStep.SUMMARY -> "存好，开始用"
                    OnboardStep.KID -> if (a.children.isEmpty()) "没有孩子，下一步" else "下一步"
                    else -> "下一步"
                },
                enabled = problems.isEmpty(),
                onClick = {
                    if (step == OnboardStep.SUMMARY) finish()
                    else step = steps[(idx + 1).coerceAtMost(steps.lastIndex)]
                },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

private fun stepTitle(step: OnboardStep): String = when (step) {
    OnboardStep.WELCOME -> "开始"
    OnboardStep.AGE -> "年龄与计划"
    OnboardStep.GOAL -> "躺平目标与家庭"
    OnboardStep.MONEY -> "钱袋子"
    OnboardStep.KID -> "孩子"
    OnboardStep.SUMMARY -> "看一眼结果"
}

@Composable
private fun WelcomeStep() {
    Column(
        Modifier.fillMaxWidth().padding(top = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        LieFlatMascot(MascotMood.CLOSE, Modifier.size(84.dp))
        Spacer(Modifier.height(10.dp))
        Text("先把「离躺平还有多远」说清楚", fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            "只需要五个问题：几岁想停、目标多少钱、家里几口人、现在有多少、每月能攒多少。" +
                    "算完直接给你进度、每月能花多少、最早几岁敢躺。",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp)
        )
    }
    Spacer(Modifier.height(12.dp))
    SectionCard(title = "先说清楚三件事", icon = "📌") {
        BulletRow("💾", "数据只存在这台手机的本地文件里，不联网、不上传；唯一的联网动作是查股票现价。")
        BulletRow("✏️", "每一步都是估算参数，随时能在「配置」页改；引导里填的数以后可以拆成真实账户。")
        BulletRow("🧭", "不想现在填？点右上角「暂不设置」直接进 App，配置页随时能重走一遍引导。")
    }
    Spacer(Modifier.height(10.dp))
    SectionCard(title = "待会儿会用到这些数", subtitle = "记不清就填个大概，差 10% 不影响结论方向", icon = "🧮") {
        KeyRow("目标金额怎么来", "城市预设 或 自己填一个数")
        KeyRow("进度怎么算", "总资产 ÷ 目标金额")
        KeyRow("每月能花多少", "可支取本金 × 增长型年金 − 已有预留")
        KeyRow("孩子的钱", "教育金 + 压岁钱 + 零花钱，单独预留不拿来花")
    }
}

@Composable
private fun BulletRow(emoji: String, text: String) {
    Row(Modifier.padding(vertical = 4.dp)) {
        Text(emoji, fontSize = 14.sp)
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f))
    }
}

@Composable
private fun AgeStep(a: OnboardingAnswers, onChange: (OnboardingAnswers) -> Unit) {
    // 三个年龄互相顶着走：往上抬当前年龄，后面两个跟着推，不会出现「45 岁躺平、46 岁才有钱」
    val push: (Int, Int, Int) -> Unit = { current, lie, until ->
        val u = until.coerceIn(current + 2, 100)
        val l = lie.coerceIn(current + 1, u - 1)
        onChange(a.copy(currentAge = current, lieFlatAge = l, planUntilAge = u))
    }
    SectionCard("年龄与计划", subtitle = "现在几岁、打算几岁停、这笔钱要撑到几岁", icon = "🎂") {
        Stepper("我的当前年龄", a.currentAge, { push(it, a.lieFlatAge, a.planUntilAge) }, 16, 90, "岁")
        Stepper("打算几岁开始躺平", a.lieFlatAge, { push(a.currentAge, it, a.planUntilAge) }, a.currentAge + 1, 95, "岁")
        Stepper("钱要撑到几岁", a.planUntilAge, { push(a.currentAge, a.lieFlatAge, it) }, a.lieFlatAge + 1, 100, "岁")
        Spacer(Modifier.height(4.dp))
        Text(
            "还有 ${a.lieFlatAge - a.currentAge} 年可以攒钱，之后按 ${a.planUntilAge - a.lieFlatAge} 年只出不进算。" +
                    "三个数会自动夹紧，不会出现负数年限。",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    val s = a.planUntilAge - a.currentAge
    SectionCard("为什么要「撑到几岁」", icon = "⏳") {
        Text(
            "躺平不是花完就结束，得保证从 ${a.lieFlatAge} 岁到 ${a.planUntilAge} 岁这 $s 年里" +
                    "每个月的开销都能从本金里出，而且不会中途见底。规划期填得越长，同样的人生越费钱。",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun GoalStep(
    base: AppData,
    a: OnboardingAnswers,
    targets: List<CityTarget>,
    onChange: (OnboardingAnswers) -> Unit
) {
    val cityPreset = targets.firstOrNull { it.name == a.city }?.amount ?: 0.0
    val effective = if (a.customTarget > 0) a.customTarget else cityPreset
    val cost = a.perCapitaMonthlyCost * a.householdSize
    SectionCard("躺平目标", subtitle = "选个城市的预设，或者自己拍一个数", icon = "🎯") {
        CityPicker(
            current = a.city,
            targets = targets,
            onPick = { onChange(a.copy(city = it, customTarget = 0.0)) }
        )
        Spacer(Modifier.height(6.dp))
        NumField(
            value = if (a.customTarget > 0) a.customTarget / 10000.0 else 0.0,
            onValueChange = { onChange(a.copy(customTarget = it * 10000.0)) },
            label = "自定义目标（万元）",
            suffix = "万",
            supporting = "填 0 就用上面城市的预设；填了就以这个数为准。"
        )
        Spacer(Modifier.height(6.dp))
        KeyRow("生效中的躺平目标", wan(effective), bold = true,
            color = if (effective > 0) appColors.heroTop else appColors.negative)
        Text(
            if (a.customTarget > 0) "来源：自定义金额（城市预设是 ${wan(cityPreset)}，仅作参照）"
            else if (cityPreset > 0) "来源：城市预设 · ${a.city}"
            else "这个城市还没有预设金额，先在配置页加一个，或者上面填自定义。",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    SectionCard("家庭开销", subtitle = "人均月开销 × 人口数 = 躺平后每月要花的钱", icon = "👪") {
        Stepper("家庭人口数", a.householdSize, { onChange(a.copy(householdSize = it)) }, 1, 12, "人")
        NumField(
            value = a.perCapitaMonthlyCost,
            onValueChange = { onChange(a.copy(perCapitaMonthlyCost = it)) },
            label = "人均每月开销",
            suffix = "元",
            supporting = "含吃穿住行、水电网、保险，不含房贷车贷（那类大额建议去「收支」按实际记）。"
        )
        Spacer(Modifier.height(4.dp))
        KeyRow("家庭每月开销", wan(cost))
        KeyRow("家庭每年开销", wan(cost * 12))
        Text(
            "开销会按配置里的通胀率（默认 ${displayNum(base.settings.inflation)}%）逐年上浮，" +
                    "所以后面年份要花的钱比今天多。",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun MoneyStep(base: AppData, a: OnboardingAnswers, onChange: (OnboardingAnswers) -> Unit) {
    val firstRun = base.entries.isEmpty()
    if (firstRun) {
        SectionCard("钱袋子", subtitle = "先记一大笔，之后再按账户拆开", icon = "💰") {
            NumField(
                value = a.totalNow,
                onValueChange = { onChange(a.copy(totalNow = it)) },
                label = "现在能用于躺平的钱",
                suffix = "元",
                supporting = "存款 + 理财 + 股票市值 + 公积金里能动的部分，按折人民币的总数填。"
            )
            Spacer(Modifier.height(6.dp))
            NumField(
                value = a.monthlyAdd,
                onValueChange = { onChange(a.copy(monthlyAdd = it)) },
                label = "每月能稳定多攒",
                suffix = "元",
                supporting = "工资划到储蓄里的那部分。已有资产会按下面的年化收益滚存，每月新增按月复利滚进来。"
            )
            Spacer(Modifier.height(6.dp))
            NumField(
                value = a.annualReturn,
                onValueChange = { onChange(a.copy(annualReturn = it)) },
                label = "预期年化收益",
                suffix = "%",
                supporting = "不知道填多少就 3%，比余额宝略高、比股票波动假设保守。"
            )
            Spacer(Modifier.height(6.dp))
            KeyRow("一年多攒", wan(a.monthlyAdd * 12))
            KeyRow("一年开销", wan(a.perCapitaMonthlyCost * a.householdSize * 12))
        }
        SectionCard("记完之后", icon = "🧩") {
            Text(
                "这一笔会写成「资产 · 银行储蓄」里的一条「起步资金」，之后请到「资产」页按真实账户拆开记：" +
                        "定期、余额宝、股票各一条，股票还能填代码自动查现价。每月自动新增也要分摊到具体账户上。",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    } else {
        val s = base.settings
        val total = base.entries.sumOf { it.valueCny(s) }
        val add = base.entries.sumOf { it.monthlyAddCny(s) }
        SectionCard("钱袋子", subtitle = "你已经记过账了，这里不改动那些条目", icon = "💰") {
            KeyRow("已记录资产", "${base.entries.size} 笔 · ${wan(total)}")
            KeyRow("每月自动新增合计", "${wan(add)} / 月")
            Spacer(Modifier.height(6.dp))
            NumField(
                value = a.annualReturn,
                onValueChange = { onChange(a.copy(annualReturn = it)) },
                label = "预期年化收益",
                suffix = "%",
                supporting = "只改这一个全局参数；要改每笔的收益或每月新增，请到「资产」页逐条编辑。"
            )
        }
    }
}

@Composable
private fun KidStep(base: AppData, a: OnboardingAnswers, onChange: (OnboardingAnswers) -> Unit) {
    val s = base.settings
    SectionCard(
        "孩子（没有就跳过）",
        subtitle = "孩子的钱单独预留，不算进可支取本金",
        icon = "🧒"
    ) {
        if (a.children.isEmpty()) {
            Text(
                "现在还没有添加孩子。要添加就点下面的按钮，孩子岁数只影响要预留多少年。",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
        }
        a.children.forEachIndexed { i, kid ->
            val rename = { n: String ->
                onChange(a.copy(children = a.children.mapIndexed { j, k -> if (j == i) k.copy(name = n) else k }))
            }
            val reAge = { n: Int ->
                onChange(a.copy(children = a.children.mapIndexed { j, k -> if (j == i) k.copy(age = n) else k }))
            }
            Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                TextFieldRow(value = kid.name, onValueChange = rename, label = "称呼")
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Stepper("孩子岁数", kid.age, reAge, 0, 30, "岁")
                    }
                    LinkText(
                        "删除",
                        color = appColors.negative,
                        onClick = { onChange(a.copy(children = a.children.filterIndexed { j, _ -> j != i })) }
                    )
                }
            }
        }
        OutlinedButton(
            onClick = {
                onChange(a.copy(children = a.children + Child(name = "孩子${a.children.size + 1}", age = 6)))
            },
            shape = RoundedCornerShape(14.dp)
        ) { Text("＋ 添加一个孩子", fontSize = 13.sp) }
        Spacer(Modifier.height(8.dp))
        val per = s.educationAnnual + s.luckyMoneyAnnual + s.pocketMoneyMonthly * 12
        Text(
            "每个孩子按 ${wan(per)} / 年计提，算到 ${s.kidFundUntilAge} 岁：" +
                    "教育金 ${wan(s.educationAnnual)}、压岁钱 ${wan(s.luckyMoneyAnnual)}、" +
                    "零花钱 ${wan(s.pocketMoneyMonthly)} / 月。这些钱会从可支取本金里刨出去，" +
                    "标准可以在配置页改。",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SummaryStep(base: AppData, a: OnboardingAnswers, targets: List<CityTarget>) {
    val problems = onboardingIssues(a, targets)
    val plan = remember(a, base) { computePlan(previewOnboarding(base, a)) }
    val c = appColors

    SectionCard("这是你现在的起点", subtitle = "存好之后首页就会显示这些", icon = "🛋") {
        GradientHeroBlock(plan)
        Spacer(Modifier.height(10.dp))
        KeyRow("躺平目标（${plan.targetSource}）", if (plan.targetSet) wan(plan.target) else "未设置")
        KeyRow("总资产", wan(plan.totalNow))
        KeyRow("进度", if (plan.targetSet) pct(plan.progress) else "—（没设目标线）")
        KeyRow("每月可花（今天就躺）", wan(plan.atToday.monthlyUsable))
        KeyRow("家庭月开销", wan(plan.householdMonthlyCost))
        KeyRow(
            "最早几岁敢停",
            plan.recommendedAge?.let { "$it 岁" } ?: "暂时推不出来",
            color = if (plan.recommendedAge != null) c.positive else c.negative
        )
        if (plan.recommendedAge == null && plan.cashOnlyAge != null) {
            KeyRow(
                "够花但够不上目标线",
                "${plan.cashOnlyAge} 岁起钱就够花，卡住的是 ${wan(plan.target)} 这条线",
                color = c.negative
            )
        }
        plan.requiredExtraMonthlyAdd?.let {
            KeyRow("按计划岁数还要每月多攒", "+${yuan(it)}")
        }
        Spacer(Modifier.height(8.dp))
        Text(
            onboardingVerdict(plan),
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 19.sp
        )
    }
    if (problems.isEmpty()) {
        SectionCard("接下来可以做的两件事", icon = "🚪") {
            BulletRow("📄", "去「资产」页把起步资金拆成真实账户，股票填代码就能自动查现价。")
            BulletRow("🎯", "回首页看「攒钱策略」卡片：想提前几年躺，每月还得再多攒多少。")
        }
    } else {
        SectionCard("还差这几项", icon = "⚠️") {
            Text(
                "回上一步补齐才能存：", fontSize = 12.sp, color = appColors.negative
            )
            problems.forEach {
                Text("· $it", fontSize = 12.sp, color = appColors.negative)
            }
        }
    }
}

/** 总结页顶部那块渐变，用首页同款配色，让用户先认得「这就是首页」 */
@Composable
private fun GradientHeroBlock(plan: Plan) {
    val c = appColors
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(Brush.verticalGradient(listOf(c.heroTop, c.heroBottom)))
            .padding(16.dp)
    ) {
        Text(if (plan.targetSet) "离躺平还有" else "躺平目标线", fontSize = 12.sp, color = c.heroInk)
        Spacer(Modifier.height(4.dp))
        Text(
            when {
                !plan.targetSet -> "未设置"
                plan.progress >= 1.0 -> "已经越过目标线"
                else -> "${(plan.progress * 100).toInt()}%"
            },
            fontSize = 28.sp, fontWeight = FontWeight.Bold, color = c.heroInk, style = moneyStyle
        )
        Spacer(Modifier.height(8.dp))
        // 没设目标线时没有「完成度」，画一条空进度条会让人以为一分都没攒（v2.9）
        if (plan.targetSet) {
            ProgressBar(plan.progress.toFloat(), height = 8.dp, color = c.heroInk, track = c.heroInk.copy(alpha = 0.25f))
            Spacer(Modifier.height(6.dp))
        }
        Text(
            (if (plan.targetSet) "目标 ${wan(plan.target)} · " else "不选城市预设 / 不填自定义金额，就只按够不够花判断 · ") +
                    "手上 ${wan(plan.totalNow)}",
            fontSize = 12.sp, color = c.heroInk.copy(alpha = 0.9f)
        )
    }
}
