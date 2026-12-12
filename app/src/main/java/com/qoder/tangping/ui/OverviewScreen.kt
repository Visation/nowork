package com.qoder.tangping.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.Repo
import com.qoder.tangping.domain.categoryTotals
import com.qoder.tangping.domain.computePlan
import com.qoder.tangping.domain.DrawFrom
import com.qoder.tangping.domain.lieFlatStrategy
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.pow

@Composable
fun OverviewScreen(repo: Repo, onGoAssets: () -> Unit, onGoSettings: () -> Unit) {
    val data = repo.data
    // v3.5：到期总账要有一个「今天」作参照。remember 不带 key = 本次组合内固定一天，
    // 不会因日期翻页自触发重算（plan 只在 data 变化时重算），也不会在纯函数里偷偷读时钟
    val today = remember { java.time.LocalDate.now() }
    val plan = remember(data, today) { computePlan(data, today) }
    val s = data.settings
    val c = appColors

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp)
    ) {
        GradientHero {
            Text(
                "存款总额（折算人民币）",
                fontSize = 12.sp,
                color = c.heroInk.copy(alpha = 0.88f)
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    wan(plan.totalNow),
                    fontSize = 38.sp, fontWeight = FontWeight.Bold,
                    color = c.heroInk,
                    style = moneyStyle
                )
                Text(
                    "  ${data.entries.size} 笔",
                    fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp),
                    color = c.heroInk.copy(alpha = 0.82f)
                )
            }
            Text(
                "含到期本息预估 ${wan(plan.maturityTotal)}（每笔只滚「今天 → 自己的到期日」剩下的那截）" +
                        if (plan.monthlyAddTotal > 0) " · 每月自动新增 ${wan(plan.monthlyAddTotal)}" else "",
                fontSize = 12.sp, lineHeight = 17.sp, color = c.heroInk.copy(alpha = 0.82f)
            )

            Spacer(Modifier.height(18.dp))
            if (plan.targetSet) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "躺平进度",
                        fontSize = 13.sp, color = c.heroInk.copy(alpha = 0.9f)
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        "${pct(plan.progress)} · 目标 ${wan(plan.target)}",
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        color = c.heroInk, style = moneyStyle
                    )
                }
                Spacer(Modifier.height(8.dp))
                ProgressBar(
                    fraction = plan.progress.toFloat(),
                    height = 14.dp,
                    color = if (plan.progress >= 1) Color(0xFF7BE0B6) else null,
                    track = c.heroInk.copy(alpha = 0.22f)
                )
            } else {
                // 没有目标线就没有「完成度」这个量：v2.8 之前这里照画一条 0% 的条、
                // 写「0% · 目标 0元」「还差 0元」，读起来像一分都没攒，其实只是这条线不存在
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "躺平进度",
                        fontSize = 13.sp, color = c.heroInk.copy(alpha = 0.9f)
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        "未设目标线",
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.heroInk
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "没有目标金额就不算完成度，下面只看「够不够花、会不会提前见底」。" +
                            "到「设置」选个有预设金额的城市，或填一个自定义躺平金额。",
                    fontSize = 11.sp, lineHeight = 16.sp, color = c.heroInk.copy(alpha = 0.86f)
                )
            }
            Spacer(Modifier.height(9.dp))
            // 表情小人：离躺平越远越惨，达标了戴墨镜（没设目标线时不看进度，只看现金流过没过）
            val mood = when {
                plan.targetSet -> mascotMoodOf(plan.progress.toFloat())
                plan.canLieFlat -> MascotMood.DONE
                else -> MascotMood.STUCK
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                LieFlatMascot(mood, Modifier.size(58.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        mascotHeadline(mood),
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        color = c.heroInk
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        when {
                            !plan.targetSet ->
                                if (plan.canLieFlat) "现金流判据已过：每月花 ${wan(plan.safeMonthly)} 也不会提前见底"
                                else "现金流判据还没过：" + when {
                                    plan.atToday.depleteAge != null -> "${plan.atToday.depleteAge} 岁本金就见底"
                                    plan.atToday.minSurplus < 0 -> "有些年月每月开销盖不住（最紧差 ${wan(-plan.atToday.minSurplus)}）"
                                    else -> "现在没有可动用的本金"
                                }
                            plan.progress >= 1 -> "已超过 ${plan.targetSource} 的躺平线 ${wan(plan.totalNow - plan.target)}"
                            else -> "距 ${plan.targetSource} 的躺平线还差 ${wan(plan.gapToTarget)}"
                        },
                        fontSize = 11.sp, color = c.heroInk.copy(alpha = 0.86f)
                    )
                }
            }
            if (plan.monthlyAddTotal > 0 || (plan.target > 0 && plan.totalNow < plan.target)) {
                Spacer(Modifier.height(4.dp))
                // v3.3：达标时间已经含额外收支（按每笔的起止月份折算），这行把两笔钱分开报，别看成一个数
                val flowNet = plan.extraIncome - plan.extraExpense
                Text(
                    "按此速度年增 ${wan(plan.yearlyAddTotal)}" +
                            (if (flowNet != 0.0) " + 额外收支 ${if (flowNet > 0) "＋" else "－"}${wan(kotlin.math.abs(flowNet))}/月" else "") +
                            (when {
                                // 只有本月真在走账的笔才摊成 /月；一次性那种「本月没有运行率」的钱
                                // 也进了达标时间，但说「两笔都已算进」会让人以为上面漏了一行，所以分开讲
                                plan.monthsToTarget != null ->
                                    if (flowNet != 0.0) " · 预计 ${plan.yearsToTargetText} 后够上目标线（两笔都已算进）"
                                    else " · 预计 ${plan.yearsToTargetText} 后够上目标线（已含额外收支）"
                                plan.target > 0 && plan.totalNow < plan.target -> " · 到 ${s.planUntilAge} 岁也追不上目标线（已含额外收支）"
                                else -> ""
                            }),
                    fontSize = 12.sp, fontWeight = FontWeight.Medium,
                    color = c.heroInk
                )
            }
            Spacer(Modifier.height(12.dp))
            Row {
                HeroStat("每月可花", wan(plan.safeMonthly), Modifier.weight(1f))
                HeroStat("可支配本金", wan(plan.drawable), Modifier.weight(1f))
                HeroStat(
                    "推荐躺平",
                    plan.recommendedAge?.let { "$it 岁" }
                        ?: (if (plan.cashOnlyAge != null) "差目标线" else "暂无"),
                    Modifier.weight(1f)
                )
            }
        }

        Spacer(Modifier.height(4.dp))

        SectionCard(
            title = "推荐躺平岁数",
            subtitle = "逐年往后试，最早「手上的钱够上躺平目标线、又够花不提前见底」的那一年",
            icon = "🛋"
        ) {
            val rec = plan.recommended
            if (rec == null) {
                val cash = plan.cashOnly
                Text(
                    when {
                        cash != null ->
                            "只看「够不够花」，${cash.startAge} 岁起就不缺钱；但一直到 ${s.planUntilAge} 岁，" +
                                    "手上的钱都够不上 ${wan(plan.target)} 这条躺平目标线 —— " +
                                    "这条线是固定金额，${cash.startAge} 岁那年同样要 ${wan(cash.targetLine)}，" +
                                    "手上只有 ${wan(cash.assets)}，还差 ${wan(cash.shortToTarget)}。所以不给「推荐岁数」。"
                        else ->
                            "按现在的资产、每月自动新增和家庭开销，一直到 ${s.planUntilAge} 岁都没有试出" +
                                    "「够花又不会提前见底、且够上目标线」的年龄。"
                    },
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (cash != null)
                        "可以：把躺平目标金额调低 / 多攒本金 / 提高每月自动新增 / 把「躺平到几岁」往后挪。"
                    else
                        "可以：多攒本金 / 提高每月自动新增 / 调低人均开销 / 调高年化收益 / 把「躺平到几岁」往前挪。",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        "${rec.startAge}", fontSize = 40.sp, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary, style = moneyStyle
                    )
                    Text(
                        " 岁就能开始躺", Modifier.padding(bottom = 8.dp),
                        fontSize = 14.sp, fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.weight(1f))
                    Pill(
                        text = if (rec.yearsFromNow == 0) "现在就能躺" else "还有 ${rec.yearsFromNow} 年",
                        background = MaterialTheme.colorScheme.primaryContainer,
                        foreground = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
                Spacer(Modifier.height(6.dp))
                KeyRow("到那年资产滚到", wan(rec.assets))
                KeyRow("－ 应急基金 + 教育池余额", "－" + wan(rec.emergency + rec.kidReserve))
                KeyRow("＝ 那年可自由支配本金", wan(rec.drawable), bold = true, color = c.positive)
                KeyRow("首月从本金可取", wan(rec.monthlyFirst))
                if (rec.netExtraFirst != 0.0) {
                    KeyRow(
                        (if (rec.netExtraFirst > 0) "　其中：本金每年净收进" else "　其中：本金每年净垫付") +
                                "（摊到每月，已在上面这笔里算过）",
                        (if (rec.netExtraFirst > 0) "+" else "－") + wan(abs(rec.netExtraFirst))
                    )
                }
                KeyRow("那年家庭月开销", wan(rec.costAt))
                KeyRow("那年要够上的目标线", wan(rec.targetLine))
                HorizontalDivider(Modifier.padding(vertical = 6.dp), color = c.grid)
                Text(
                    "也就是说${if (rec.yearsFromNow == 0) "现在（${rec.startAge} 岁）" else "${rec.yearsFromNow} 年后（${rec.startAge} 岁）"}起不上班，" +
                            "手上 ${wan(rec.assets)} 已经够上 ${wan(rec.targetLine)} 这条目标线，" +
                            "首月能花 ${wan(rec.monthlyUsable)}，" +
                            "比那时家庭月开销${if (rec.monthlySurplus >= 0) "多 ${wan(rec.monthlySurplus)}" else "少 ${wan(-rec.monthlySurplus)}"}，" +
                            "本金够撑到 ${s.planUntilAge} 岁。",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                plan.cashOnlyAge?.let { cash ->
                    if (cash < rec.startAge) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "对照：只看「够不够花」不看目标线的话，$cash 岁就够花了 —— " +
                                    "真正把你拖到 ${rec.startAge} 岁的是 ${wan(plan.target)} 这条躺平目标金额。",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            CardShell(
                container = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                border = c.grid, radius = 16.dp, padding = 14.dp
            ) {
                val ck = plan.atPlanAge
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "你计划 ${plan.lieFlatAge} 岁躺（配置里改）",
                        Modifier.weight(1f), fontSize = 13.sp, fontWeight = FontWeight.Medium
                    )
                    Pill(
                        text = when {
                            ck.ok -> "撑得住"
                            !ck.costOk && !ck.targetMet -> "两头都不够"
                            !ck.costOk -> "钱不够花"
                            else -> "没到目标线"
                        },
                        background = if (ck.ok) c.positive.copy(alpha = 0.16f) else c.negative.copy(alpha = 0.14f),
                        foreground = if (ck.ok) c.positive else c.negative
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "那年资产 ${wan(ck.assets)}，刨掉应急和孩子预留后可花 ${wan(ck.drawable)}，" +
                            "按这笔本金取到 ${s.planUntilAge} 岁不会取穿，首月能花 ${wan(ck.monthlyUsable)} / 开销 ${wan(ck.costAt)} / 目标线 ${wan(ck.targetLine)}" +
                            (ck.depleteAge?.let { "；⚠ ${it} 岁前后本金会先见底" } ?: "") +
                            (if (ck.targetMet) "" else "；⚠ 离目标线还差 ${wan(ck.shortToTarget)}") + "。",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!ck.ok && plan.requiredExtraMonthlyAdd != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "想在 ${plan.lieFlatAge} 岁就躺，从现在起每月还要在现有「自动新增」之上再多存约 " +
                                "${yuan(ceil(plan.requiredExtraMonthlyAdd / 100.0) * 100)} 元，一直存到 ${plan.lieFlatAge} 岁" +
                                (if (ck.costOk) "（够花这一关已经过了，差的只是 ${wan(ck.targetLine)} 那条目标线）"
                                 else "（把「够花」和「够上目标线」两关一起补上）") + "。",
                        fontSize = 12.sp, fontWeight = FontWeight.Medium, color = c.heroTop
                    )
                } else if (!ck.ok) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "光靠多存已经不划算了，${plan.lieFlatAge} 岁离现在太近 —— 建议把计划岁数往后挪、" +
                                "把躺平目标金额调低，或先调低家庭开销。",
                        fontSize = 12.sp, color = c.negative
                    )
                }
                rec?.let { r ->
                    Spacer(Modifier.height(4.dp))
                    Text(
                        when {
                            plan.lieFlatAge < r.startAge ->
                                "比推算的最早年龄早了 ${r.startAge - plan.lieFlatAge} 年，属于提前躺。"
                            plan.lieFlatAge == r.startAge -> "正好是推算的最早年龄。"
                            else ->
                                "比推算的最早年龄晚了 ${plan.lieFlatAge - r.startAge} 年，属于留了余量。"
                        },
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(6.dp))
                LinkText("去「配置」改计划躺平岁数 ›", onClick = onGoSettings)
            }
        }

        StrategyCard(data, onGoAssets)

        SectionCard(
            title = "每月可支取",
            subtitle = "按 ${plan.drawFromAge} 岁开始不上班、撑到 ${s.planUntilAge} 岁推算 · " + (when (plan.drawFrom) {
                DrawFrom.BOTH_OK -> "够上躺平目标线最早的那一年"
                DrawFrom.TODAY -> "过不了关，先按今天算"
            }) + " · 家庭 ${s.householdSize} 人 · ${s.children.size} 个孩子",
            icon = "🧮"
        ) {
            val b = plan.drawBase
            val later = plan.drawFromAge > s.currentAge
            KeyRow("总资产" + (if (later) "（${plan.drawFromAge} 岁滚到）" else "（今天）"), wan(b.assets))
            KeyRow("－ 家庭应急基金（${s.emergencyMonths} 个月开销，同样生息）", "－" + wan(b.emergency))
            if (later) {
                KeyRow("－ 孩子教育 / 压岁钱 / 零花钱预留", "－" + wan(b.kidReserve))
            } else {
                KeyRow("－ 孩子教育基金", "－" + wan(plan.kidReserves.sumOf { it.education }))
                KeyRow("－ 孩子压岁钱", "－" + wan(plan.kidReserves.sumOf { it.luckyMoney }))
                KeyRow("－ 孩子零花钱", "－" + wan(plan.kidReserves.sumOf { it.pocketMoney }))
            }
            HorizontalDivider(Modifier.padding(vertical = 6.dp), color = c.grid)
            KeyRow("＝ 可自由支配本金", wan(b.drawable), bold = true, color = c.positive)
            KeyRow("÷ ${plan.drawMonths} 个月（年化 ${s.annualReturn}% / 通胀 ${s.inflation}%）", wan(b.monthlyFirst))
            if (b.netExtraFirst != 0.0) KeyRow(
                if (b.netExtraFirst > 0) "　其中：本金每年还净收进（摊到每月）" else "　其中：本金每年还要垫付（摊到每月）",
                (if (b.netExtraFirst > 0) "+" else "－") + wan(abs(b.netExtraFirst)),
                color = if (b.netExtraFirst > 0) c.positive else c.negative
            )
            if (plan.monthlyAddTotal > 0) {
                Text(
                    "（资产里的「每月自动新增」只算到 ${plan.drawFromAge} 岁为止，躺平后不再计入每月可花；想留到躺平后用，请记在「收支」里。）",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(8.dp))
            CardShell(
                container = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                border = c.grid, radius = 16.dp, padding = 14.dp
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("首年每月可花", Modifier.weight(1f), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text(wan(b.monthlyUsable), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = c.heroTop, style = moneyStyle)
                    Text(" /月", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    if (b.monthlySurplus >= 0)
                        "高于 ${plan.drawFromAge} 岁的家庭月开销 ${wan(b.costAt)}，每月富余 ${wan(b.monthlySurplus)}"
                    else
                        "低于 ${plan.drawFromAge} 岁的家庭月开销 ${wan(b.costAt)}，每月缺口 ${wan(-b.monthlySurplus)}，可调低开销或延长计划年限",
                    fontSize = 12.sp,
                    color = if (b.monthlySurplus >= 0) c.positive else c.negative
                )
                if (b.depleteAge != null) {
                    Spacer(Modifier.height(3.dp))
                    Text("⚠ 按预测，可支取部分将在 ${b.depleteAge} 岁前后耗尽", fontSize = 12.sp, color = c.negative)
                }
                Spacer(Modifier.height(3.dp))
                when {
                    plan.drawFrom == DrawFrom.BOTH_OK -> Text(
                        if (later)
                            "为什么要等到 ${plan.drawFromAge} 岁：手上的钱要那一年才够上 ${wan(b.targetLine)} 这条目标线" +
                                    "（目标 ${wan(plan.target)} 是固定金额，不随通胀上浮）。" +
                                    "今天硬要躺，可花的是 ${wan(plan.atToday.monthlyUsable)}/月，但离目标线还差 ${wan(plan.atToday.shortToTarget)}。"
                        else
                            "目标线 ${wan(b.targetLine)} 已经越过了，所以按今天（${s.currentAge} 岁）的资产直接支取。",
                        fontSize = 12.sp,
                        color = if (later) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    plan.target <= 0 -> Text(
                        "没设躺平目标金额（城市预设和自定义金额都是空的），只按够不够花推算，从今天的资产直接支取。",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    else -> Text(
                        "⚠ 按现在的资产和每月新增，一直到 ${s.planUntilAge} 岁都过不了关" +
                                (plan.cashOnlyAge?.let {
                                    "：${it} 岁起钱就够花，可那时候要够上 ${wan(plan.cashOnly!!.targetLine)} 这条目标线，" +
                                            "手上只有 ${wan(plan.cashOnly!!.assets)}，还差 ${wan(plan.cashOnly!!.shortToTarget)}"
                                } ?: "：连「够花又不提前见底」的年龄都没试出来") +
                                "。下面这笔是「今天硬要躺」的结果，只能当参考。",
                        fontSize = 12.sp, color = c.negative
                    )
                }
            }

            if (plan.reserveShortfall > 0) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "⚠ 应急金 + 孩子预留按标准要 ${wan(plan.totalNow + plan.reserveShortfall)}，" +
                            "比全部资产还多 ${wan(plan.reserveShortfall)}。预留已按「先应急金、再教育金」压缩到手上真有的钱，" +
                            "不会凭空多算资产；可支取本金因此是 0，先把本金攒起来再谈躺平。",
                    fontSize = 12.sp, color = c.negative
                )
            }

            plan.stress?.let { st ->
                Spacer(Modifier.height(8.dp))
                CardShell(
                    container = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    border = c.grid, radius = 16.dp, padding = 14.dp
                ) {
                    Text(
                        "保守情景：年化收益 ${s.annualReturn}% → ${st.annualReturn}%",
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(4.dp))
                    KeyRow("今天躺，每月可花", wan(st.atToday.monthlyUsable))
                    KeyRow(
                        "推荐躺平岁数",
                        st.recommendedAge?.let { "$it 岁" } ?: "到 ${s.planUntilAge} 岁都推不出来",
                        color = if (st.recommendedAge == null) c.negative else MaterialTheme.colorScheme.onSurface
                    )
                    if (st.depleteAge != null) {
                        Text("⚠ 本金会在 ${st.depleteAge} 岁前后见底", fontSize = 12.sp, color = c.negative)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "现实里收益不会年年都是 ${s.annualReturn}%，躺平后几十年总会遇上几次熊市。" +
                                "这一行是「收益少 1 个百分点」的对照，不是预测；两条判据用的还是同一套模型。",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (s.planUntilAge < 85) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "长寿风险：现在只规划到 ${s.planUntilAge} 岁。人均预期寿命已经接近 80，" +
                            "活过规划年龄是最常见的「钱不够」原因 —— 建议把「躺平到几岁」调到 85~90 再看一遍结果。",
                    fontSize = 12.sp, color = c.free
                )
            }
        }

        // v3.3：只有「每月自动新增」也能画这条线；现在额外收支净额同样能撑起它（光靠房租收入攒钱的人）
        val accFlowNet = plan.extraIncome - plan.extraExpense
        if ((plan.monthlyAddTotal > 0 || accFlowNet > 0) && plan.accumulation.size >= 2) {
            SectionCard(
                title = "躺平前的积累",
                subtitle = "每月自动新增 ${wan(plan.monthlyAddTotal)}" +
                        (if (accFlowNet != 0.0) " ＋ 额外收支净额 ${if (accFlowNet > 0) "＋" else "－"}${wan(kotlin.math.abs(accFlowNet))}" else "") +
                        "，按年化 ${s.annualReturn}% 逐月滚动；额外收支按每笔的起始 / 持续月份计入、金额随通胀逐年上浮" +
                        "；目标线是固定金额 ${wan(plan.target)}，不随通胀上浮",
                icon = "📈"
            ) {
                val acc = plan.accumulation
                TrendChart(
                    lines = listOf(
                        ChartLine("资产 + 每月净进账", c.heroTop, acc.map { it.value }),
                        ChartLine("躺平目标线", c.free, acc.map { plan.target })
                    ),
                    ages = acc.map { it.age }
                )
                Spacer(Modifier.height(8.dp))
                val shown = acc.filterIndexed { i, _ -> i % 5 == 0 || i == acc.lastIndex }
                Column {
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text("年份", Modifier.weight(1.2f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("预计资产", Modifier.weight(1f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End)
                        Text("够上目标线", Modifier.weight(0.8f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End)
                    }
                    shown.forEach { p ->
                        val line = plan.target
                        HorizontalDivider(color = c.grid, thickness = 0.7.dp)
                        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                            Text("${p.years} 年后（${p.age}岁）", Modifier.weight(1.2f), fontSize = 12.sp)
                            Text(wan(p.value), Modifier.weight(1f), fontSize = 12.sp, style = moneyStyle, textAlign = TextAlign.End)
                            Text(
                                if (plan.target > 0) pct(p.value / line) else "—",
                                Modifier.weight(0.8f), fontSize = 12.sp,
                                textAlign = TextAlign.End,
                                color = if (p.value >= line) c.positive else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
                if (plan.monthsToTarget == null && plan.totalNow < plan.target) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "按这个攒法，到 ${s.planUntilAge} 岁也追不上那条固定的目标线 —— " +
                                "要么提高每月自动新增、要么多记几笔额外收入，要么把躺平目标金额调低。" +
                                "（这条曲线已经把额外收支按每笔的起止月份算进来了）",
                        fontSize = 12.sp, color = c.negative
                    )
                }
            }
        }

        SectionCard(
            title = "躺平后资产走势",
            subtitle = if (plan.drawFrom == DrawFrom.TODAY)
                "按每月可支取金额与 ${s.annualReturn}% 收益逐年推算（今天硬要躺的结果，只能参考），单位：人民币"
            else
                "${s.currentAge}→${plan.drawFromAge} 岁还在攒，${plan.drawFromAge}→${s.planUntilAge} 岁按每月 ${wan(plan.monthlyDraw)} 支取" +
                        (if (plan.drawFromAge > s.currentAge) "（够上目标线那年才开始取）" else "（目标线已经越过了）") +
                        " · 单位：人民币",
            icon = "📉"
        ) {
            val lines = buildList {
                add(ChartLine("家庭总资产", c.heroTop, plan.series.map { it.total }))
                add(ChartLine("可自由支取", c.free, plan.series.map { it.free }))
                add(ChartLine("孩子教育等预留", c.kid, plan.series.map { it.kid }))
                if (plan.target > 0) {
                    // 目标线是固定金额，和判据里用的是同一条线；曲线什么时候穿过去，就是推荐岁数
                    add(ChartLine("躺平目标线", c.negative, plan.series.map { plan.target }))
                }
            }
            TrendChart(
                lines = lines,
                ages = plan.series.map { it.age },
                // 竖虚线标出「从这岁开始取钱」，攒钱段和支取段的分界一眼能看到
                markerAge = plan.drawFromAge.takeIf { it > s.currentAge }
            )
            Spacer(Modifier.height(10.dp))
            YearTable(plan.series, every = 5)
        }

        SectionCard(
            title = "资产构成",
            subtitle = "各类目折算人民币占比",
            icon = "🧩",
            action = { LinkText("管理 ›", onClick = onGoAssets) }
        ) {
            val totals = remember(data, today) { categoryTotals(data, today) }
            StackedBar(totals, height = 14.dp)
            Spacer(Modifier.height(10.dp))
            totals.forEach { (label, v) ->
                KeyRow(
                    label,
                    if (v == 0.0) "未录入" else wan(v),
                    color = if (v == 0.0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(Modifier.height(8.dp))
            LinkText("去「配置」修改城市 / 自定义躺平金额、年龄与家庭人口 ›", onClick = onGoSettings)
        }
    }
}

@Composable
private fun HeroStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, fontSize = 11.sp, color = appColors.heroInk.copy(alpha = 0.8f))
        Spacer(Modifier.height(1.dp))
        Text(
            value, fontSize = 15.sp, fontWeight = FontWeight.Bold,
            color = appColors.heroInk, style = moneyStyle
        )
    }
}

/** 把反解出来的增量取整到好看的档位，别显示「2,317.42 元」 */
private fun roundUp(v: Double, step: Double): Double = ceil(v / step) * step

/**
 * 攒钱策略卡：把「想几岁躺」和「每月 / 每年还要多攒多少」互相反解。
 * 数字来自 lieFlatStrategy()，用的就是首页那条递减曲线的同一套三池模型。
 */
@Composable
private fun StrategyCard(data: AppData, onGoAssets: () -> Unit) {
    val c = appColors
    val today = remember { java.time.LocalDate.now() }
    val st = remember(data, today) { lieFlatStrategy(data, today) }
    val s = data.settings

    SectionCard(
        title = "攒钱策略 · 还要多攒多少",
        subtitle = "同一个模型反解：每月多攒（定投式）或每年多攒（年终奖式），一直攒到目标岁那年",
        icon = "🎯"
    ) {
        Text(
            when {
                st.baseAge == null ->
                    "一分不加，一直到 ${s.planUntilAge} 岁都过不了「够上躺平目标线 + 够花不提前见底」这一关，" +
                            "下面按硬要躺的岁数给你要补的量。"
                st.baseAge <= s.currentAge ->
                    "现在（${s.currentAge} 岁）的资产已经够上目标线、开销也够，下面的数字是给「想更稳 / 多留几年」要补的量。"
                else -> "一分不加，最早 ${st.baseAge} 岁能躺（还有 ${st.baseAge - s.currentAge} 年）。" +
                        if (st.planAge < st.baseAge) "想按计划 ${st.planAge} 岁躺，就得补下面的差额。"
                        else "你计划的 ${st.planAge} 岁比推算的晚，已经留了余量。"
            },
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))

        if (st.rows.isEmpty()) {
            Text(
                "计划躺平岁数和当前年龄贴在一起，反解不出增量 —— 去配置把「计划躺平岁数」往后挪几年再看。",
                fontSize = 12.sp, color = c.negative
            )
        } else {
            StrategyHeadRow()
            st.rows.forEach { r ->
                StrategyLine(
                    label = "${r.targetAge} 岁躺 · 还有 ${r.yearsToGo} 年" +
                            when {
                                r.targetAge == st.planAge && r.alreadyEnough -> "（计划·已够）"
                                r.targetAge == st.planAge -> "（计划）"
                                r.alreadyEnough -> "（已够）"
                                !r.feasible -> "（够不着）"
                                else -> ""
                            },
                    monthly = r.monthlyExtra?.let { "+${yuan(roundUp(it, 100.0))}" } ?: "—",
                    yearly = r.yearlyExtra?.let { "+${yuan(roundUp(it, 1000.0))}" } ?: "—",
                    highlight = r.targetAge == st.planAge
                )
            }
            st.rows.firstOrNull { it.targetAge == st.planAge && it.monthlyExtra != null }?.let { r ->
                val cost = s.perCapitaMonthlyCost * s.householdSize
                Spacer(Modifier.height(6.dp))
                Text(
                    // 家庭月开销可以是 0（把人均开销填 0），那时除法得出 ∞%，得绕过去
                    "按计划岁那年：相当于每天省下 ${yuan(ceil(r.monthlyExtra!! / 30.0))} 元" +
                            (if (cost > 0.0) "，是现在家庭月开销（${wan(cost)}）的 ${pct(r.monthlyExtra / cost)}。"
                            else "。（家庭月开销填的是 0，没法算成开销的百分之几）"),
                    fontSize = 12.sp, fontWeight = FontWeight.Medium, color = c.heroTop
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Text("反过来看：每月固定多攒一点，最早几岁能躺", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(2.dp))
        st.speeds.forEach { sp ->
            val base = st.baseAge
            val target = sp.age
            val ahead = if (base != null && target != null && base > target) " · 提前 ${base - target} 年" else ""
            KeyRow(
                "每月再多攒 ${yuan(sp.monthlyExtra)}",
                if (sp.age == null) "还是不够" else "${sp.age} 岁$ahead",
                color = if (sp.age == null) MaterialTheme.colorScheme.onSurfaceVariant else c.positive
            )
        }

        Spacer(Modifier.height(8.dp))
        Text(
            "增量都按配置里的年化收益滚存，孩子教育金、压岁钱和应急基金照常预留（应急金同样生息，收益跑不过通胀时每年补足），" +
                    "「收支」里的额外收支按各自周期（每月 / 每季度 / 每年 / 一次性）在上班那几年也一并计入本金，家庭开销按通胀逐年上浮。" +
                    "「够躺」的判据里有两条：手上的钱够上躺平目标金额（固定金额，不随通胀上浮），" +
                    "以及按「取到规划年龄都不会把本金取穿」的那笔支取额，仍然盖得住每年的家庭开销。" +
                    "改配置里的躺平金额，这张表和推荐岁数、每月可支取、资产走势会一起重算。" +
                    "两列数字都是二分反解的近似值，每月取整到 100 元、每年取整到 1000 元。" +
                    "标「—」时看后缀：（已够）= 按现在这个节奏不用补，（够不着）= 多攒也追不上，得改目标或开销。",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(6.dp))
        LinkText("去「资产」把每月自动新增提上去 ›", onClick = onGoAssets)
    }
}

@Composable
private fun StrategyHeadRow() {
    Row(Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
        Text(
            "目标岁数", Modifier.weight(1.6f), fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            "每月多攒", Modifier.weight(1f), fontSize = 11.sp, textAlign = TextAlign.End,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            "每年多攒", Modifier.weight(1f), fontSize = 11.sp, textAlign = TextAlign.End,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun StrategyLine(label: String, monthly: String, yearly: String, highlight: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label, Modifier.weight(1.6f), fontSize = 13.sp,
            fontWeight = if (highlight) FontWeight.Bold else FontWeight.Normal,
            color = if (highlight) scheme.primary else scheme.onSurface
        )
        val ink = if (highlight) scheme.primary else scheme.onSurface
        Text(monthly, Modifier.weight(1f), fontSize = 13.sp, fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End, style = moneyStyle,
            color = if (monthly == "—") scheme.onSurfaceVariant else ink)
        Text(yearly, Modifier.weight(1f), fontSize = 13.sp, fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End, style = moneyStyle,
            color = if (yearly == "—") scheme.onSurfaceVariant else ink)
    }
}
