package com.qoder.tangping.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qoder.tangping.data.*
import com.qoder.tangping.domain.FlowDuration
import com.qoder.tangping.domain.FlowStart
import com.qoder.tangping.domain.FlowWindowEdit
import com.qoder.tangping.domain.EMERGENCY_PAGE_SIZE
import com.qoder.tangping.domain.EmergencyQuery
import com.qoder.tangping.domain.addEmergencyTxn
import com.qoder.tangping.domain.canBeExpensePool
import com.qoder.tangping.domain.emergencyFilter
import com.qoder.tangping.domain.emergencyPageCount
import com.qoder.tangping.domain.emergencyPageItems
import com.qoder.tangping.domain.emergencyStats
import com.qoder.tangping.domain.emergencyTxnProblem
import com.qoder.tangping.domain.removeEmergencyTxn
import com.qoder.tangping.domain.cashAccount
import com.qoder.tangping.domain.computePlan
import com.qoder.tangping.domain.currentValueCnyDeducted
import com.qoder.tangping.domain.occurrenceDates
import com.qoder.tangping.domain.parseStartDate
import com.qoder.tangping.domain.flowDurationModeOf
import com.qoder.tangping.domain.flowStartModeOf
import com.qoder.tangping.domain.resolveFlowWindow
import java.time.LocalDate

@Composable
fun CashflowScreen(repo: Repo) {
    val data = repo.data
    val c = appColors
    var showIncome by remember { mutableStateOf(false) }
    var showExpense by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<CashFlowItem?>(null) }
    var deleting by remember { mutableStateOf<CashFlowItem?>(null) }

    val today = remember { LocalDate.now() }
    val incomes = data.cashFlows.filter { it.isIncome }
    val expenses = data.cashFlows.filter { !it.isIncome }
    val nowAge = data.settings.currentAge
    // v3.0：按各自周期折成「摊到每月的运行率」再合计；一次性没有运行率，单独列一行
    // v3.3：合计改按「本月」判定 —— 半年后才开始的房贷、已经还完的车贷都不该算进这个月的进出
    val sumIn = incomes.filter { it.activeAtMonth(0, nowAge) }.sumOf { it.amountAtMonth(0, nowAge) }
    val sumOut = expenses.filter { it.activeAtMonth(0, nowAge) }.sumOf { it.amountAtMonth(0, nowAge) }
    val laterCount = data.cashFlows.count { !it.activeAtMonth(0, nowAge) }
    val onceItems = data.cashFlows.filter { it.cycle == FlowCycle.ONCE && it.onceAge > 0 }
    val monthWindowCount = data.cashFlows.count { it.hasMonthWindow }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 20.dp)
    ) {
        SectionCard(
            title = "对每月可支取的影响",
            subtitle = "这些钱都直接走本金：进账让本金更经得取，支出从本金里扣",
            icon = "🔁"
        ) {
            val plan = remember(data) { computePlan(data) }
            KeyRow("摊到每月的额外收入（本月在发生）", "+" + wan(sumIn), color = c.positive)
            KeyRow("摊到每月的额外支出（本月在发生）", "－" + wan(sumOut), color = c.negative)
            if (onceItems.isNotEmpty()) KeyRow(
                "一次性收付 ${onceItems.size} 笔",
                onceItems.joinToString(" ") {
                    "${it.onceAge}岁" + (if (it.isIncome) "+" else "−") + wan(it.monthlyAmount)
                },
                color = MaterialTheme.colorScheme.onSurface
            )
            HorizontalDivider(Modifier.padding(vertical = 6.dp), color = c.grid)
            KeyRow("理论每月支取（${plan.drawFromAge} 岁起）", wan(plan.monthlyDraw))
            KeyRow("躺平后实际每月可花", wan(plan.safeMonthly), bold = true, color = c.heroTop)
            Text(
                if (data.cashFlows.isEmpty()) "还没有加减项，下面的收入和支出都会立即影响这里的数字。"
                else "和「每月自动新增」不同，这里记的是躺平后仍在发生的现金流。" +
                        "它们不额外加到「每月可花」上 —— 进账和扣款都在本金那一本账里算过一遍了，" +
                        "上面这个「实际每月可花」已经是扣完房贷、加完房租之后的数。",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (laterCount > 0) {
                Text(
                    "另有 $laterCount 项设了起始时间、起止年龄或发生年龄，本月还没生效或已经结束，不计入上面两行；" +
                            "推演会按每一年、每一个月自动加减。",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (monthWindowCount > 0) {
                Text(
                    "「模型按年推演、月边界已折算」：这 $monthWindowCount 笔按「几个月后开始 / 持续几个月」记，" +
                            "推演时先折成每个月走不走账，再把那一年真正走账的月数加成当年的年额 —— " +
                            "持续 6 个月的支出只按 6 个月计费，不会算成整年 12 个月。",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        FlowList(
            title = "额外收入",
            icon = "💵",
            items = incomes,
            currentAge = nowAge,
            data = data,
            today = today,
            onAdd = { showIncome = true; editing = null },
            onEdit = { editing = it; showIncome = true },
            onDelete = { deleting = it }
        )
        FlowList(
            title = "额外支出",
            icon = "🧾",
            items = expenses,
            currentAge = nowAge,
            data = data,
            today = today,
            onAdd = { showExpense = true; editing = null },
            onEdit = { editing = it; showExpense = true },
            onDelete = { deleting = it }
        )

        EmergencyLedgerCard(repo, data, today)

        CardShell(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            container = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            border = c.grid, radius = 16.dp, padding = 14.dp
        ) {
            Text("怎么记比较准", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "房租、房贷、车贷、保险、父母赡养费建议放「额外支出」；稿酬、房租收入、公积金月冲抵放「额外收入」。" +
                        "每笔都可以选发生周期：按月（房贷、房租）、按季度（季付房租、季度分红）、按年（年缴保险、每年给父母的赡养费）、" +
                        "或一次性（买车、装修、一笔大额医疗 —— 这种要填「几岁发生」，只在那一年整笔进出，不会被摊成月供年年扣）。" +
                        "金额栏填「一个周期一次」的数，下面会同步显示摊到每月是多少，不用自己除以 12。" +
                        "v3.3 起每笔还能说清「什么时候开始、走多久」：立即 / N 个月后 / N 年后 / 指定岁数，" +
                        "配上 一直 / N 个月 / N 年 / 到某岁 —— 半年后才开始的房贷、只还 18 个月的车贷都记得下来。" +
                        "这些现金流在上班那几年也照常计入攒钱阶段（v2.1），不是躺平后才开始算；金额按通胀逐年上浮。" +
                        "v3.3 起它们也真的进了首页那句「预计 X 年后够上目标线」和「躺平前的积累」那条曲线 —— " +
                        "以前这两处只按「每月自动新增」滚，记了房贷、退休金都不动，现在按同一个月度账本重算。" +
                        "模型仍按年推演：季度 / 年内哪个月付、付完还生不生利息它不分，只认那一年真正走账的那几个月的合计。" +
                        "v4.4 起支出还能选「资金来源」：挂到活期或某笔理财上，就从扣款起始日起按周期真实滚扣那笔钱 —— " +
                        "扣减当日先把池子连本带息滚到当天，被扣走的部分一并出账，剩下的钱继续按各自的起息日往后滚利息，" +
                        "资产页的数字会跟着真实花掉的钱走；删除这笔支出，它对池子的滚扣也一并回退。",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    if (showIncome || showExpense) {
        FlowDialog(
            isIncome = showIncome,
            initial = editing,
            currentAge = data.settings.currentAge,
            planUntilAge = data.settings.planUntilAge,
            data = data,
            today = today,
            onDismiss = { showIncome = false; showExpense = false; editing = null },
            onSave = { item ->
                if (editing == null) repo.addCashFlow(item) else repo.edit { d ->
                    d.copy(cashFlows = d.cashFlows.map { if (it.id == item.id) item else it })
                }
                showIncome = false; showExpense = false; editing = null
            }
        )
    }

    deleting?.let { d ->
        DeleteConfirm(
            what = if (d.isIncome) "这笔额外收入" else "这笔额外支出",
            detail = "「${d.name}」 · ${yuan(d.monthlyAmount)} ${d.amountUnit()} · ${d.ageRangeText(nowAge)}",
            warning = "删除后首页的「躺平后实际每月可花」会立即重算。" +
                    (if (!d.isIncome && d.sourceEntryId.isNotBlank())
                        "这笔挂着资金池 —— 删除后它对池子的历次滚扣会一并回退。" else ""),
            onConfirm = { repo.removeCashFlow(d.id); deleting = null },
            onDismiss = { deleting = null }
        )
    }
}

@Composable
private fun FlowList(
    title: String,
    icon: String,
    items: List<CashFlowItem>,
    currentAge: Int,
    data: AppData,
    today: LocalDate,
    onAdd: () -> Unit,
    onEdit: (CashFlowItem) -> Unit,
    onDelete: (CashFlowItem) -> Unit
) {
    val c = appColors
    // v3.3：合计只数「本月真在走账」的那些笔 —— 还完的车贷、半年后才开始的房贷
    // 都不该混进这一行，它跟上面「摊到每月的额外收入/支出（本月在发生）」是同一把尺子。
    val live = items.filter { it.activeAtMonth(0, currentAge) }
    SectionCard(
        title = title,
        subtitle = "共 ${items.size} 项 · 本月 ${live.size} 项在走账，摊到每月合计 ${wan(live.sumOf { it.monthlyRunRate })}" +
                if (items.any { it.cycle == FlowCycle.ONCE && it.onceAge > 0 })
                    " · 另有 ${items.count { it.cycle == FlowCycle.ONCE && it.onceAge > 0 }} 笔一次性" else "",
        icon = icon,
        action = { LinkText("＋ 添加", onClick = onAdd) }
    ) {
        if (items.isEmpty()) {
            EmptyState(
                if (title == "额外收入") "🌱" else "📝",
                "还没有「$title」",
                "点右上角「＋ 添加」记一笔"
            )
        }
        items.forEach { item ->
            Row(
                Modifier.fillMaxWidth().clickable { onEdit(item) }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(34.dp).clip(CircleShape)
                        .background(if (item.isIncome) c.positive.copy(alpha = 0.14f) else c.negative.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(if (item.isIncome) "＋" else "－", fontSize = 16.sp, fontWeight = FontWeight.Bold,
                        color = if (item.isIncome) c.positive else c.negative)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.name, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(
                        listOf(
                            item.category,
                            "${yuan(item.monthlyAmount)} ${item.amountUnit()}",
                            item.ageRangeText(currentAge),
                            if (item.cycle != FlowCycle.MONTHLY && item.monthlyRunRate > 0)
                                "摊到每月 ${yuan(item.monthlyRunRate)}" else null,
                            poolTag(item, data, currentAge, today),
                            item.note.ifBlank { null }
                        ).filterNotNull().joinToString(" · "),
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    (if (item.isIncome) "+" else "−") + wan(item.monthlyAmount) +
                            (if (item.cycle == FlowCycle.ONCE) "·一次"
                             else "/" + item.cycleLabel().removePrefix("每")),
                    fontSize = 15.sp, fontWeight = FontWeight.Bold, style = moneyStyle,
                    color = if (item.isIncome) c.positive else c.negative
                )
                Spacer(Modifier.width(4.dp))
                LinkText("删", onClick = { onDelete(item) }, color = MaterialTheme.colorScheme.error)
            }
            HorizontalDivider(color = c.grid, thickness = 0.7.dp)
        }
    }
}

/** v4.4：支出挂资金池时的行内说明（池子名 + 已滚扣的期数 / 还没到扣款日 / 池子被删了） */
private fun poolTag(item: CashFlowItem, data: AppData, currentAge: Int, today: LocalDate): String? {
    if (item.isIncome || item.sourceEntryId.isBlank()) return null
    val pool = data.entries.firstOrNull { it.id == item.sourceEntryId }
        ?: return "资金池已删除（不再滚扣）"
    val dates = item.occurrenceDates(today, today, currentAge)
    return "从「${pool.name}」扣" + when {
        dates.isEmpty() -> " · 未到扣款日"
        else -> " · 已扣 ${dates.size} 笔 −${wan(dates.size * item.monthlyAmount)}"
    }
}

@Composable
private fun FlowDialog(
    isIncome: Boolean,
    initial: CashFlowItem?,
    currentAge: Int,
    planUntilAge: Int,
    data: AppData,
    today: LocalDate,
    onDismiss: () -> Unit,
    onSave: (CashFlowItem) -> Unit
) {
    val c = appColors
    val preset = if (isIncome)
        listOf("房租收入", "理财分红", "兼职/稿酬", "公积金提取", "退休金", "其他")
    else
        listOf("房贷", "房租", "保险费", "赡养父母", "物业水电", "车贷", "其他")
    var name by remember { mutableStateOf(initial?.name ?: preset.first()) }
    var amount by remember { mutableStateOf(initial?.monthlyAmount ?: 0.0) }
    var category by remember { mutableStateOf(initial?.category ?: (if (isIncome) "收入" else "支出")) }
    var note by remember { mutableStateOf(initial?.note ?: "") }
    // v3.0：这笔钱多久发生一次。切换周期只改「这一笔多久来一次」，金额原样保留、不自动换算，
    // 免得用户点一下就把自己填的数改了；摊到每月多少在下面实时显示给他看。
    var cycle by remember { mutableStateOf(initial?.cycle ?: FlowCycle.MONTHLY) }
    var onceAge by remember { mutableStateOf((initial?.onceAge ?: 0).toDouble()) }
    // v3.3：起始时间 / 持续时长两组选择。回填按已有条目落在哪种模式上 ——
    // 老数据只有起止年龄，于是落回「指定岁数 / 到某岁」，打开再保存一次数字不变。
    var startMode by remember { mutableStateOf(if (initial == null) FlowStart.NOW else flowStartModeOf(initial)) }
    var startValue by remember { mutableStateOf(startValueOf(initial)) }
    var durMode by remember { mutableStateOf(if (initial == null) FlowDuration.FOREVER else flowDurationModeOf(initial)) }
    var durValue by remember { mutableStateOf(durationValueOf(initial)) }
    // v4.4：支出可选资金池 —— 挂上就按周期真实滚扣；新增支出默认预扣「活期存款」，编辑老条目保持「不真扣」
    val cashPoolId = data.cashAccount()?.id ?: ""
    var sourceId by remember {
        mutableStateOf(initial?.sourceEntryId ?: if (!isIncome && cashPoolId.isNotBlank()) cashPoolId else "")
    }
    var deductStart by remember { mutableStateOf(initial?.deductStart ?: "") }
    val expensePools = data.entries.filter { it.canBeExpensePool() }
    val dsErr = when {
        sourceId.isBlank() -> null
        deductStart.isBlank() -> null
        parseStartDate(deductStart) == null -> "扣款起始日没认出来，写成 2026-12-17 这样（分隔符可用 - / .）"
        parseStartDate(deductStart)!!.isAfter(today) -> "扣款起始日还在今天之后 —— 这笔钱还没花，改成实际日期或留空（保存当天起扣）"
        else -> null
    }

    // 口径全部走模型本身（CashFlowItem + resolveFlowWindow），界面上不另算一套，省得「显示的」和「算的」不一致
    val oa = onceAge.toInt().coerceIn(0, 120)
    val once = cycle == FlowCycle.ONCE
    // 一次性只看 onceAge，月窗口对它不起作用；这时四个字段原样保留（切回按月/季/年还在）
    val window = if (once) FlowWindowEdit(
        initial?.startAfterMonths ?: 0, initial?.durationMonths ?: 0,
        initial?.startAge ?: 0, initial?.endAge ?: 0
    ) else resolveFlowWindow(startMode, startValue, durMode, durValue, currentAge, planUntilAge)
    val preview = window.applyTo(
        CashFlowItem(
            id = initial?.id ?: "",
            name = name,
            monthlyAmount = amount.coerceAtLeast(0.0),
            isIncome = isIncome,
            category = category,
            note = note,
            cycle = cycle,
            onceAge = oa
        )
    )
    val onceMissing = once && oa <= 0
    val onceOutside = once && oa > 0 && (oa < currentAge || oa > planUntilAge)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) (if (isIncome) "添加额外收入" else "添加额外支出") else "编辑「${initial.name}」") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                if (initial == null) {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    ) {
                        preset.forEach { p ->
                            Chip(p, name == p) { name = p; if (category == "其他") category = p }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
                TextFieldRow(name, { name = it }, "名称")
                Spacer(Modifier.height(8.dp))
                Text("多久发生一次", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    FlowCycle.entries.forEach { fc ->
                        Chip(fc.label, cycle == fc) { cycle = fc }
                    }
                }
                Spacer(Modifier.height(6.dp))
                NumField(
                    amount,
                    { amount = it },
                    preview.amountLabel(),
                    "元",
                    supporting = when (cycle) {
                        FlowCycle.ONCE -> "只在填的那一年整笔进出，不摊成月供、也不年年重复"
                        else -> "一年约 ${wan(preview.monthlyAmount * preview.occurrencesPerYear)}" +
                                " · 摊到每月约 ${yuan(preview.monthlyRunRate)}"
                    }
                )
                if (cycle == FlowCycle.ONCE) {
                    Spacer(Modifier.height(8.dp))
                    NumField(onceAge, { onceAge = it }, "哪一年发生", "岁")
                    Text(
                        when {
                            onceMissing -> "一次性收付必须填「哪一年发生」—— 不填这笔钱哪一年都不进推演，所以先别保存。"
                            onceOutside -> "⚠ $oa 岁在规划区间（$currentAge ~ $planUntilAge 岁）之外，" +
                                    "这笔钱推演里碰不到，等于没记；要让它起作用请把年龄填在这区间里。"
                            else -> "推演走到 $oa 岁那年时，整笔${if (isIncome) "进" else "出"}本金一次，前后年份一分不计。"
                        },
                        fontSize = 11.sp,
                        color = if (onceMissing || onceOutside) c.negative else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                // ===== v4.4：资金来源（真实扣减资金池）=====
                if (!isIncome) {
                    Spacer(Modifier.height(10.dp))
                    Text("资金来源（真实扣减资金池）", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                        Chip("不真扣（只进推演）", sourceId.isBlank()) { sourceId = "" }
                        expensePools.forEach { pool ->
                            Chip(pool.name, sourceId == pool.id) { sourceId = pool.id }
                        }
                    }
                    val poolNow = expensePools.firstOrNull { it.id == sourceId }
                    if (poolNow != null) {
                        Text(
                            "「${poolNow.name}」当前 ${wan(poolNow.currentValueCnyDeducted(data, today, today))} · " +
                                    (if (cycle == FlowCycle.ONCE) "一次性：按下面的扣款日整笔扣一次"
                                     else "循环：从扣款起始日起每${cycle.label.removePrefix("每")}扣 ${yuan(amount)}，已过去的期数一次补扣") +
                                    "；不够扣会扣成负数并亮红。",
                            fontSize = 11.sp, lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(6.dp))
                        TextFieldRow(
                            deductStart, { deductStart = it },
                            "扣款起始日（留空 = 保存当天起扣）",
                            supporting = dsErr?.let { "⚠ $it" } ?:
                                "这笔支出从这天起真实从池子里走账；已扣掉的期数不会在躺平推演里重复再扣，" +
                                        "推演只扣今天之后还要发生的，池子卡片上会显示「已扣 N 笔」"
                        )
                        Row(Modifier.padding(top = 4.dp).horizontalScroll(rememberScrollState())) {
                            Chip("今天", deductStart == today.toString()) { deductStart = today.toString() }
                            Chip("每月 1 号", deductStart == today.withDayOfMonth(1).toString()) {
                                deductStart = today.withDayOfMonth(1).toString()
                            }
                            Chip("清空", deductStart.isBlank()) { deductStart = "" }
                        }
                    } else if (sourceId.isBlank()) {
                        Text(
                            "不挂池 = 这笔只在躺平推演里扣本金，不改资产页的真实余额。",
                            fontSize = 11.sp, lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                TextFieldRow(category, { category = it }, "标签（如：固定 / 阶段性的）")
                Spacer(Modifier.height(8.dp))
                TextFieldRow(note, { note = it }, "备注（可选）")
                if (cycle != FlowCycle.ONCE) {
                    // ===== v3.3：起始时间 / 持续时长 =====
                    Spacer(Modifier.height(10.dp))
                    Text("起始时间", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                        FlowStart.entries.forEach { st -> Chip(st.label, startMode == st) { startMode = st } }
                    }
                    if (startMode != FlowStart.NOW) {
                        Spacer(Modifier.height(6.dp))
                        NumField(startValue, { startValue = it }, startLabelOf(startMode), startUnitOf(startMode))
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("持续时长", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                        FlowDuration.entries.forEach { du -> Chip(du.label, durMode == du) { durMode = du } }
                    }
                    if (durMode != FlowDuration.FOREVER) {
                        Spacer(Modifier.height(6.dp))
                        NumField(durValue, { durValue = it }, durationLabelOf(durMode), durationUnitOf(durMode))
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (window.valid) "实际折算：${preview.ageRangeText(currentAge)}" else "✕ ${window.error}" +
                                "（先改对才能保存）",
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = if (window.valid) MaterialTheme.colorScheme.onSurfaceVariant else c.negative
                    )
                    window.note?.let {
                        Text("⚠ $it", fontSize = 11.sp, lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        "模型按年推演、月边界已折算：起始、结束都按月数，那一年只按真正走账的那几个月计费 —— " +
                                "持续 6 个月的支出只扣 6 个月，不按整年 12 个月。",
                        fontSize = 11.sp, lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (window.valid) {
                        val months = preview.activeMonthsIn(currentAge, currentAge)
                        if (months in 1..11) Text(
                            "今年（$currentAge 岁）走 $months 个月，名义金额 ${wan(preview.annualAmountIn(currentAge, currentAge))}。",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Text("「一次性」只看上面那个发生年龄，起始时间与持续时长对它不起作用（数值保留，切回按月/季/年还在）。",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    (if (isIncome) "＋ " else "－ ") + wan(preview.monthlyAmount) + " " + preview.amountUnit() +
                            " · " + (if (isIncome) "保存后本金每年多出这一笔进账，「每月可支取」和「预计几岁够上目标线」按同一笔账重算"
                                     else "保存后这一笔直接从本金里扣，「每月可支取」和「预计几岁够上目标线」按同一笔账重算"),
                    fontSize = 12.sp, color = if (isIncome) c.positive else c.negative, style = moneyStyle
                )
            }
        },
        shape = RoundedCornerShape(24.dp),
        confirmButton = {
            TextButton(
                // 起始 / 持续填得不合法就拦住保存，理由已经写在弹窗里
                enabled = !onceMissing && window.valid && dsErr == null,
                onClick = {
                    val normStart = if (!isIncome && sourceId.isNotBlank())
                        (parseStartDate(deductStart) ?: today).toString() else deductStart
                    onSave(
                        preview.copy(
                            id = initial?.id ?: newId(),
                            name = name.ifBlank { if (isIncome) "收入" else "支出" },
                            sourceEntryId = if (isIncome) "" else sourceId,
                            deductStart = normStart
                        )
                    )
                }
            ) { Text("保存", fontWeight = FontWeight.Bold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/** 三种起始模式的数字栏标题（「立即」不需要数字） */
private fun startLabelOf(m: FlowStart): String = when (m) {
    FlowStart.AFTER_MONTHS -> "几个月后开始"
    FlowStart.AFTER_YEARS -> "几年后开始"
    FlowStart.AT_AGE -> "从几岁起"
    FlowStart.NOW -> ""
}

private fun startUnitOf(m: FlowStart): String = when (m) {
    FlowStart.AFTER_MONTHS -> "个月"
    FlowStart.AFTER_YEARS -> "年"
    FlowStart.AT_AGE -> "岁"
    FlowStart.NOW -> ""
}

/** 三种持续模式的数字栏标题（「一直」不需要数字） */
private fun durationLabelOf(m: FlowDuration): String = when (m) {
    FlowDuration.FOR_MONTHS -> "持续几个月"
    FlowDuration.FOR_YEARS -> "持续几年"
    FlowDuration.UNTIL_AGE -> "到几岁为止"
    FlowDuration.FOREVER -> ""
}

private fun durationUnitOf(m: FlowDuration): String = when (m) {
    FlowDuration.FOR_MONTHS -> "个月"
    FlowDuration.FOR_YEARS -> "年"
    FlowDuration.UNTIL_AGE -> "岁"
    FlowDuration.FOREVER -> ""
}

/** 编辑已有条目时，把落在月窗口 / 年龄上的数回填到对应的数字栏（换模式不自动换算数字，界面实时显示折算结果） */
private fun startValueOf(item: CashFlowItem?): Double {
    if (item == null) return 0.0
    return when (flowStartModeOf(item)) {
        FlowStart.AFTER_MONTHS -> item.startAfterMonths.toDouble()
        FlowStart.AFTER_YEARS -> (item.startAfterMonths / 12).toDouble()
        FlowStart.AT_AGE -> item.startAge.toDouble()
        FlowStart.NOW -> 0.0
    }
}

private fun durationValueOf(item: CashFlowItem?): Double {
    if (item == null) return 0.0
    return when (flowDurationModeOf(item)) {
        FlowDuration.FOR_MONTHS -> item.durationMonths.toDouble()
        FlowDuration.FOR_YEARS -> (item.durationMonths / 12).toDouble()
        FlowDuration.UNTIL_AGE -> item.endAge.toDouble()
        FlowDuration.FOREVER -> 0.0
    }
}

// ===== v4.5：应急资金台账 =====

/**
 * 应急资金台账卡片：动用记原因、回款有记录，笔笔可查；
 * 关键字搜索（原因 / 备注 / 日期 / 金额）+ 类型筛选 + 每页 10 条的分页。
 * 台账纯记账：不改资产数字、不进躺平推演（要真实减账走「额外支出」挂资金池）。
 */
@Composable
private fun EmergencyLedgerCard(repo: Repo, data: AppData, today: LocalDate) {
    val c = appColors
    val stats = data.emergencyStats()
    var query by remember { mutableStateOf("") }
    var typeF by remember { mutableStateOf(0) }
    var page by remember { mutableStateOf(0) }
    var addFor by remember { mutableStateOf<Boolean?>(null) }
    var deleting by remember { mutableStateOf<EmergencyTxn?>(null) }

    val filtered = emergencyFilter(data.emergencyLedger, EmergencyQuery(query, typeF, page))
    val pages = emergencyPageCount(filtered.size)
    val shown = emergencyPageItems(filtered, page)

    SectionCard(
        title = "应急资金台账",
        subtitle = "动用记原因、回款有记录 · 共 ${data.emergencyLedger.size} 笔",
        icon = "🚨",
        action = {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LinkText("记动用", onClick = { addFor = true }, color = c.negative)
                LinkText("记回款", onClick = { addFor = false })
            }
        }
    ) {
        KeyRow("应急目标（配置里定）", wan(stats.target))
        KeyRow("已动用 ${stats.spendCount} 笔", "−" + wan(stats.spent), color = c.negative)
        KeyRow("已回款 ${stats.repayCount} 笔", "+" + wan(stats.repaid), color = c.positive)
        KeyRow(
            "净占用",
            if (stats.netUsed >= 0) wan(stats.netUsed) else "−" + wan(-stats.netUsed),
            bold = true
        )
        KeyRow("剩余可用", wan(stats.remaining), bold = true, color = c.heroTop)
        if (stats.usedPct != null) {
            Text(
                "已用掉目标的 ${pct(stats.usedPct!!)}" +
                        (if (stats.netUsed < 0) " · 回款比动用多 ${wan(-stats.netUsed)}，等于超额补回" else ""),
                fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            "台账只做记账与查询，不改资产数字、也不进躺平推演（推演里应急金仍按「预留 N 个月开销」算）。" +
                    "要让这笔钱真实地从总资产里减掉，到下面的「额外支出」里再记一笔并挂上资金池，" +
                    "两边各记各的、不会双扣。",
            fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        TextFieldRow(query, { v -> query = v; page = 0 }, "搜索原因 / 备注 / 日期 / 金额")
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Chip("全部（${data.emergencyLedger.size}）", typeF == 0) { typeF = 0; page = 0 }
            Chip("动用 ${stats.spendCount}", typeF == 1) { typeF = 1; page = 0 }
            Chip("回款 ${stats.repayCount}", typeF == 2) { typeF = 2; page = 0 }
        }
        Spacer(Modifier.height(4.dp))
        if (filtered.isEmpty()) {
            Text(
                if (data.emergencyLedger.isEmpty()) "还没有台账记录 —— 点右上角「记动用 / 记回款」开始。"
                else "没有符合「${query.trim()}」的记录（换关键字或切「全部」）。",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        shown.forEach { t ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(30.dp).clip(CircleShape)
                        .background(if (t.isExpense) c.negative.copy(alpha = 0.14f) else c.positive.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(if (t.isExpense) "−" else "＋", fontSize = 15.sp, fontWeight = FontWeight.Bold,
                        color = if (t.isExpense) c.negative else c.positive)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.reason, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(
                        listOfNotNull(
                            t.date,
                            (t.note.ifBlank { null })?.let { "备注：$it" }
                        ).joinToString(" · "),
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    (if (t.isExpense) "−" else "+") + wan(t.amount),
                    fontSize = 15.sp, fontWeight = FontWeight.Bold, style = moneyStyle,
                    color = if (t.isExpense) c.negative else c.positive
                )
                Spacer(Modifier.width(6.dp))
                LinkText("删", onClick = { deleting = t }, color = MaterialTheme.colorScheme.error)
            }
            HorizontalDivider(color = c.grid, thickness = 0.7.dp)
        }
        if (pages > 1 || page > 0) {
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    enabled = page > 0,
                    onClick = { page = (page - 1).coerceAtLeast(0) }
                ) { Text("上一页", fontSize = 13.sp) }
                Spacer(Modifier.weight(1f))
                Text(
                    "第 ${page.coerceAtMost(pages - 1) + 1} / $pages 页 · ${filtered.size} 条（每页 $EMERGENCY_PAGE_SIZE 条）",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.weight(1f))
                TextButton(
                    enabled = page < pages - 1,
                    onClick = { page = (page + 1).coerceAtMost(pages - 1) }
                ) { Text("下一页", fontSize = 13.sp) }
            }
        }
    }

    addFor?.let { isExp ->
        EmergencyTxnDialog(
            isExpense = isExp,
            today = today,
            onDismiss = { addFor = null },
            onSave = { t ->
                repo.addEmergencyTxn(t)
                addFor = null
            }
        )
    }

    deleting?.let { t ->
        DeleteConfirm(
            what = "这条应急台账记录",
            detail = "「${t.reason}」 · ${if (t.isExpense) "动用" else "回款"} ${wan(t.amount)} · ${t.date}",
            warning = "删除后汇总里的已动用 / 已回款会立即重算。这一步不能撤销。",
            onConfirm = { repo.removeEmergencyTxn(t.id); deleting = null },
            onDismiss = { deleting = null }
        )
    }
}

/** 记一笔弹窗：金额 + 原因（必填）+ 日期（默认今天）+ 备注 */
@Composable
private fun EmergencyTxnDialog(
    isExpense: Boolean,
    today: LocalDate,
    onDismiss: () -> Unit,
    onSave: (EmergencyTxn) -> Unit
) {
    val c = appColors
    var amount by remember { mutableStateOf(0.0) }
    var reason by remember { mutableStateOf("") }
    var dateText by remember { mutableStateOf(today.toString()) }
    var note by remember { mutableStateOf("") }
    val problem = emergencyTxnProblem(amount, reason, dateText, today)
    val touched = amount > 0.0 || reason.isNotBlank() || dateText != today.toString()
    val reasonHint = if (isExpense) "如：住院自费段 / 家里漏水维修 / 车损免赔额" else "如：年终奖补回 / 理赔到账 / 结余归位"

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isExpense) "记一笔应急动用" else "记一笔应急回款") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                NumField(amount, { amount = it }, if (isExpense) "动用金额" else "回款金额", "元")
                Spacer(Modifier.height(8.dp))
                TextFieldRow(reason, { reason = it }, "原因（必填）", supporting = reasonHint)
                Spacer(Modifier.height(8.dp))
                TextFieldRow(dateText, { dateText = it }, "发生日期（如 2026-12-24）")
                Row(Modifier.padding(top = 4.dp).horizontalScroll(rememberScrollState())) {
                    Chip("今天", dateText == today.toString()) { dateText = today.toString() }
                    Chip("昨天", dateText == today.minusDays(1).toString()) {
                        dateText = today.minusDays(1).toString()
                    }
                }
                Spacer(Modifier.height(8.dp))
                TextFieldRow(note, { note = it }, "备注（可选，如医院 / 保单号）")
                if (touched && problem != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(problem, fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    if (isExpense) "记下后「剩余可用」会减少这么多；资产页的数字不受影响（真实扣账请另在「额外支出」挂资金池）。"
                    else "记下后「剩余可用」会补回这么多；回款比动用多时按超额显示。",
                    fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = problem == null,
                onClick = {
                    onSave(
                        EmergencyTxn(
                            isExpense = isExpense,
                            amount = amount,
                            reason = reason.trim(),
                            date = parseStartDate(dateText)!!.toString(),
                            note = note.trim()
                        )
                    )
                }
            ) { Text("保存", fontWeight = FontWeight.Bold, color = if (isExpense) c.negative else c.positive) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
