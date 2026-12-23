package com.qoder.tangping.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qoder.tangping.LocalLockGate
import com.qoder.tangping.data.*
import com.qoder.tangping.domain.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import kotlin.math.abs

@Composable
fun AssetsScreen(repo: Repo) {
    val data = repo.data
    val s = data.settings
    var selected by remember { mutableStateOf(data.categories.first().id) }
    val catId = if (data.categories.any { it.id == selected }) selected else data.categories.first().id
    val cat = data.categories.first { it.id == catId }
    var editing by remember { mutableStateOf<AssetEntry?>(null) }
    var showDialog by remember { mutableStateOf(false) }
    var newCategory by remember { mutableStateOf(false) }
    var categoryDraft by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<AssetEntry?>(null) }
    var liquidating by remember { mutableStateOf<AssetEntry?>(null) }
    // 加仓弹窗（v4.2）：非空 = 正在给这笔持仓加仓
    var toppingUp by remember { mutableStateOf<AssetEntry?>(null) }
    var deletingCat by remember { mutableStateOf<Category?>(null) }
    // 走势页（v3.1）：非空 = 正在看这笔持仓的股价走势
    var trendFor by remember { mutableStateOf<AssetEntry?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var refreshMsg by remember { mutableStateOf<String?>(null) }
    var actionMsg by remember { mutableStateOf<String?>(null) }
    var authMsg by remember { mutableStateOf<String?>(null) }
    val gate = LocalLockGate.current

    val c = appColors
    // v4.1：按月累加要一个「今天」作参照。remember 不带 key = 本次组合内固定一天，不会因日期翻页自触发重算
    val today = remember { java.time.LocalDate.now() }
    val list = data.entries.filter { it.categoryId == catId }
    val catTotal = list.sumOf { it.currentValueCnyDeducted(data, today, today) }
    val stockWithCode = if (cat.isStock) list.filter { it.code.isNotBlank() } else emptyList()
    val scope = rememberCoroutineScope()

    // 停在股票类目时每 60 秒自动刷一次现价 + 按需补基准，收益就是实时的；离开类目协程自动取消
    val codes = stockWithCode.map { it.code }
    LaunchedEffect(catId, codes) {
        if (!cat.isStock || codes.isEmpty()) return@LaunchedEffect
        while (true) {
            refreshing = true
            refreshMsg = refreshPricesAndBaselines(repo, repo.data.entries.filter {
                it.categoryId == Builtins.STOCK && it.code.isNotBlank()
            })
            refreshing = false
            delay(60_000)
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            data.categories.forEach { c ->
                Chip(c.label, c.id == catId) { selected = c.id }
            }
            Chip("＋ 自定义类目", false) { newCategory = true }
        }

        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 16.dp)
        ) {
            SectionCard(
                title = cat.label,
                subtitle = if (cat.builtin) "系统类目" else "自定义类目 · 删除类目会同时删除其中条目",
                icon = "🧾"
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        wan(catTotal), Modifier.weight(1f), fontSize = 27.sp, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary, style = moneyStyle
                    )
                    val allTotal = data.totalCnyDeducted(today)
                    Text(
                        // 全部资产都是 0 时不能算 0/0，那会显示成 NaN%
                        "占全部资产 ${pct(if (allTotal > 0.0) catTotal / allTotal else 0.0)}",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (cat.id == Builtins.BANK) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "「$CASH_ACCOUNT_NAME」现在有 ${wan(data.cashBalanceCny(s))}（折人民币）—— " +
                                "股票 / 理财清仓后的钱进这里，买股票 / 理财选「0 利息活期」也从这里扣。",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (cat.isStock) {
                    // 类目总账：本金 / 市值 / 盈亏三个口径分开写，大字和市值对不上时能一眼看出差在哪
                    val st = stockSummary(list, s)
                    if (st.count > 0) {
                        if (st.unpricedCount > 0) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "上面的大字里有 ${st.unpricedCount} 笔还没取到现价，按买入成本 ${wan(st.unpricedCostCny)} 计入；" +
                                        "取到现价的那 ${st.pricedCount} 笔按市值计入。",
                                fontSize = 11.sp, lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        // v3.7：原来那三行 KeyRow 换成一块有主次的 hero —— 市值当主角，
                        // 成本和盈亏退到它旁边，「大字为什么和盈亏对不上」那几句原样留在下面，一条没删。
                        StockHero(st)
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = {
                                if (stockWithCode.isEmpty()) {
                                    refreshMsg = "还没有填股票代码，先在每条记录里填代码"
                                } else {
                                    refreshing = true
                                    refreshMsg = null
                                    scope.launch {
                                        refreshMsg = refreshPricesAndBaselines(repo, stockWithCode)
                                        refreshing = false
                                    }
                                }
                            },
                            enabled = !refreshing,
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text(if (refreshing) "查询中…" else "⟳ 刷新现价与收益基准（${stockWithCode.size}）", fontSize = 13.sp)
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "支持 A股 / 科创板 / 创业板 / ETF·LOF / 可转债 / 港股 / 美股",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    refreshMsg?.let {
                        Spacer(Modifier.height(6.dp))
                        Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
                actionMsg?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, fontSize = 12.sp, color = c.positive)
                }
                authMsg?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.error)
                }
                if (cat.isStock || cat.id == Builtins.ALIPAY || cat.id == Builtins.BANK) {
                    GainsPanel(list, data, byMarket = cat.isStock)
                }
                // v3.6：股票按 A股 / 港股 / 美股分块，各市场之和 == 上面那份类目合计
                if (cat.isStock && list.isNotEmpty()) {
                    StockMarketPanel(list, data)
                }
            }

            if (list.isEmpty()) {
                EmptyState("🪙", "这个类目下还没有记录", "点下面的「添加到「${cat.label}」」开始记账")
            }

            list.forEach { e ->
                EntryCard(
                    e, data,
                    onEdit = { editing = e; showDialog = true },
                    onDelete = { deleting = e },
                    onLiquidate = { liquidating = e; actionMsg = null },
                    onTopUp = { toppingUp = e; actionMsg = null },
                    onTrend = { trendFor = e }
                )
            }

            if (!cat.builtin) {
                LinkText(
                    "删除「${cat.label}」类目",
                    onClick = { deletingCat = cat; authMsg = null },
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
                Text(
                    "删除类目要再按一次指纹（二次验证），验不过就一条记录都不会动。",
                    fontSize = 11.sp, lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
            }
        }

        PrimaryButton("＋ 添加到「${cat.label}」", onClick = { editing = null; showDialog = true })
        Spacer(Modifier.height(8.dp))
    }

    if (showDialog) {
        EntryDialog(
            category = cat,
            data = data,
            initial = editing,
            settings = s,
            cashBalanceCny = data.cashBalanceCny(s),
            onDismiss = { showDialog = false },
            onSave = { entry ->
                if (editing == null) {
                    // 新增股票 / 理财要按资金来源搬钱：选活期就从活期扣掉买入成本
                    if (repo.purchaseEntry(entry, s)) {
                        actionMsg = if (entry.fundSource == FundSource.CASH)
                            "已从「$CASH_ACCOUNT_NAME」划出 ${wan(entry.purchaseCostCny(s))} 买入「${entry.name}」。"
                        else null
                    } else {
                        actionMsg = "「$CASH_ACCOUNT_NAME」里的钱不够付这笔买入，没有保存。"
                        return@EntryDialog
                    }
                } else repo.setEntry(entry.id) { entry }
                showDialog = false
            }
        )
    }

    trendFor?.let { e -> TrendDialog(e, onDismiss = { trendFor = null }) }

    liquidating?.let { e ->
        LiquidateDialog(
            repo = repo,
            e = e,
            data = data,
            onDismiss = { liquidating = null },
            onDone = { msg ->
                actionMsg = msg ?: "减仓 / 清仓没成功：检查数量、成交价和持仓金额。"
                liquidating = null
            }
        )
    }

    toppingUp?.let { e ->
        TopUpDialog(
            repo = repo,
            e = e,
            data = data,
            onDismiss = { toppingUp = null },
            onDone = { msg ->
                actionMsg = msg
                toppingUp = null
            }
        )
    }

    if (newCategory) {
        AlertDialog(
            onDismissRequest = { newCategory = false },
            title = { Text("新建资产类目") },
            text = {
                Column {
                    Text("例如：黄金、基金、保险、房产首付…", fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    TextFieldRow(categoryDraft, { categoryDraft = it }, "类目名称")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (categoryDraft.isNotBlank()) {
                        repo.addCategory(categoryDraft.trim())
                        categoryDraft = ""
                        newCategory = false
                    }
                }) { Text("创建") }
            },
            dismissButton = { TextButton(onClick = { newCategory = false }) { Text("取消") } }
        )
    }

    deleting?.let { d ->
        DeleteConfirm(
            what = "这笔资产记录",
            detail = "「${d.name}」 · ${wan(d.currentValueCnyDeducted(data, today, today))}",
            warning = if (d.monthlyAdd > 0)
                "它还带着每月自动新增 ${amountNum(d.monthlyAdd)}，删除后首页的达标时间会一起变化。"
            else "删除后首页的总资产、走势和每月可支取都会立即重算。",
            onConfirm = { repo.removeEntry(d.id); deleting = null },
            onDismiss = { deleting = null }
        )
    }

    deletingCat?.let { c ->
        val n = data.entries.count { it.categoryId == c.id }
        ConfirmDialog(
            title = "确认删除自定义类目？",
            message = categoryDeleteMessage(c.label, n) +
                    (gate.message?.let { "\n\n$it" } ?: ""),
            confirmLabel = if (gate.busy) "等待指纹…" else "指纹验证并删除",
            danger = true,
            onConfirm = {
                actionMsg = null
                authMsg = null
                // 第二次指纹：验过了才真删，取消 / 失败都保持原样
                gate.verify(
                    title = "再次验证指纹",
                    subtitle = "删除类目「${c.label}」及其 $n 笔记录"
                ) { ok ->
                    if (ok) {
                        repo.removeCategory(c.id)
                        deletingCat = null
                        selected = repo.data.categories.first().id
                        actionMsg = "已通过二次指纹验证，类目「${c.label}」已删除"
                    } else {
                        authMsg = gate.message ?: "未通过验证，类目没有删除"
                    }
                }
            },
            onDismiss = { deletingCat = null }
        )
    }
}

/**
 * 减仓 / 清仓确认弹窗（v3.4 自定义单价，v4.2 理财按当前本息，v4.3 支持自定义数量部分减仓）。
 *
 * 数量栏留空 = 全部清仓（股票卖光、理财全额赎回），和 v4.2 及以前逐字同口径；
 * 填了数量 = 部分减仓：股票按「卖出股数 × 成交价」，理财按「赎回金额（原币，含收益口径）」，
 * 剩余持仓等比缩减（每笔加仓保留自己的起息日），钱进 0 利息活期，持仓记录不删。
 * 股票「清仓单价」照旧可改（默认预填快照现价），回款、盈亏、偏离、剩余持仓全部跟着输入实时重算。
 */
@Composable
private fun LiquidateDialog(
    repo: Repo,
    e: AssetEntry,
    data: AppData,
    onDismiss: () -> Unit,
    /** 回话文案：null = 没成交 */
    onDone: (String?) -> Unit
) {
    val c = appColors
    val s = data.settings
    val today = remember { java.time.LocalDate.now() }
    val live = data.entries.firstOrNull { it.id == e.id } ?: e
    val isStock = live.hasCustomLiquidationPrice()
    val tag = live.currency.tag()
    // 现价要跟行情卡一个写法，所以单价走 G 档；代码认不出来时按市场兜底位数
    val board = parseTicker(live.code, live.market)?.board
    // 取到现价就先按现价填着；没现价留空，逼用户先填成交价（老口径在这种持仓上本来就清不了）
    var priceText by remember(live.id) {
        mutableStateOf(if (live.pricePerShare > 0.0 && live.pricePerShare.isFinite()) numText(live.pricePerShare) else "")
    }
    // 数量栏（v4.3）：股票 = 卖出股数，理财 = 赎回金额（原币）；留空 = 全部清仓
    var qtyText by remember(live.id) { mutableStateOf("") }
    val input = if (isStock) live.parseLiquidationPrice(priceText, s) else null
    val price = if (isStock) input?.price else null
    val valueRaw = data.redeemableRawFor(live, s, today)
    val fullQty = if (isStock) live.shares else valueRaw
    val qty = if (qtyText.isBlank()) fullQty else qtyText.toDoubleOrNull() ?: -1.0
    val isFull = qty >= fullQty - fullQty * 1e-6 && qty > 0.0
    val preview = data.salePreviewFor(live, qty, price, s, today)
    // 单价的中文原因走清仓那套（没填 / 非法 / 超上限 / 折不出人民币），数量与余额的归 saleQtyProblem
    val reason = (if (isStock) input?.reason else null) ?: data.saleQtyProblemFor(live, qty, price, s, today)
    val ref = live.pricePerShare.takeIf { it > 0.0 && it.isFinite() }
    val devPct = liquidationDeviationPct(price, ref)
    val devWarn = liquidationDeviationWarn(price, ref)
    val balance = data.cashBalanceCny(s)
    val canGo = reason == null && preview != null && preview.proceedsCny > 0.0

    val head = when {
        !isStock && isFull ->
            if (live.annualRate > 0.0 && live.interestMode != InterestMode.NONE)
                "按当前本息全部赎回（本金 + 已计提收益，与卡片上的金额同口径）。"
            else "按当前余额全部赎回（与卡片上的金额同口径）。"
        !isStock -> "填这次要赎回的金额（$tag，含收益口径）；剩余持仓按本金 + 收益等比缩减，各笔继续按自己的起息日计息。"
        live.shares <= 0.0 -> "这笔股票还没填股数，算不出能卖多少股 —— 补上股数再减仓 / 清仓。"
        ref != null ->
            (if (isFull) "把 ${sharesText(live.shares)} 股全部卖出"
            else "卖出 ${sharesText(qty)} 股（持仓 ${sharesText(live.shares)} 股）") +
                    "，成交价自己填（$tag / 股）。现价 ${tag}${unitPriceText(ref, board, live.market)}" +
                    (if (live.priceTime.isNotBlank()) "（${live.priceTime}）" else "（还没刷新过）") +
                    "，非交易时段拿回来的是昨收，可以改成你实际成交的那个价。"
        else ->
            "${sharesText(live.shares)} 股，但这只股票还没取到现价 —— 必须先手填实际成交价，" +
                    "不会拿买入成本当成卖出价。"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isFull) "清仓「${live.name}」？" else "减仓「${live.name}」") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Text(head, fontSize = 12.sp, lineHeight = 17.sp)
                Spacer(Modifier.height(10.dp))
                // ===== v4.3：数量栏 =====
                PriceField(
                    value = qtyText,
                    onValueChange = { qtyText = it },
                    label = if (isStock) "卖出股数（留空 = 全部清仓）"
                    else "赎回金额（$tag，留空 = 全部清仓）",
                    supporting = if (isStock) "当前持仓 ${sharesText(live.shares)} 股"
                    else "当前可赎回本息 ${amountNum(valueRaw)} $tag"
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("全部清仓", qtyText.isBlank()) { qtyText = "" }
                    if (!isStock && valueRaw > 0.0) {
                        Chip("赎一半", qtyText == numText(valueRaw / 2.0)) { qtyText = numText(valueRaw / 2.0) }
                    }
                    if (isStock && live.shares > 0.0) {
                        Chip("卖一半", qtyText == numText(live.shares / 2.0)) { qtyText = numText(live.shares / 2.0) }
                    }
                }
                if (isStock) {
                    Spacer(Modifier.height(10.dp))
                    PriceField(
                        value = priceText,
                        onValueChange = { priceText = it },
                        label = "成交单价（$tag / 股）",
                        supporting = "填每股实际成交价，币种跟这条记录一致（${currencyLabel(live.currency)}）"
                    )
                    Spacer(Modifier.height(4.dp))
                    // 偏离提示：只是问一句「填错了吗」，不拦着确认
                    if (devWarn && devPct != null) {
                        Text(
                            "⚠ 比现价 ${signedPct(devPct)}，偏离超过 ${fmtPctInt(LIQUIDATION_DEVIATION_WARN_PCT)}%，" +
                                    "确认一下有没有填错（改成现价也可以）。没填错就照样能成交。",
                            fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.error
                        )
                    } else if (devPct != null) {
                        Text(
                            "比现价 ${signedPct(devPct)}（偏离没超过 ${fmtPctInt(LIQUIDATION_DEVIATION_WARN_PCT)}%，不提示）",
                            fontSize = 11.sp, lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (ref != null && price != null && price != ref) {
                        // 这句写的是「点一下之后输入框里会出现什么」，所以跟回填同用 numText 保持原精度，
                        // 不能换成三位小数的展示口径 —— 否则标签说 12.346、框里却是 12.3456，等于骗人
                        LinkText("按现价 ${tag}${numText(ref)} 填", onClick = { priceText = numText(ref) })
                    }
                }
                Spacer(Modifier.height(8.dp))
                preview?.let { pv ->
                    if (pv.partial) {
                        val rem = pv.remaining!!
                        KeyRow(if (isStock) "卖出股数" else "赎回金额", "${qtyFmtOwn(qty)} $tag")
                        KeyRow(
                            if (isStock) "减仓后剩余" else "减仓后剩余本息",
                            if (isStock) "${sharesText(rem.shares)} 股 · 成本 ${amountNum(rem.amount)} $tag"
                            else "${amountNum(rem.valueAfterDeductionsRaw(data, today, today))} $tag（本金 ${amountNum(rem.amount)}）"
                        )
                    }
                    if (isStock && price != null) {
                        KeyRow("股数 × 单价", "${amountNum(if (pv.partial) qty * price else live.shares * price)} $tag")
                    }
                    if (!isStock) {
                        if (live.currency != Currency.CNY) {
                            KeyRow("本金（原币，含历次加仓）", "${amountNum(live.amount)} $tag")
                        }
                        val interest = pv.proceedsCny - pv.costCny
                        if (interest > 0.0) KeyRow(if (pv.partial) "其中收益部分" else "已计提收益", "+${wan(interest)}", color = c.positive)
                    }
                    KeyRow(if (pv.partial) "本次回款（折人民币）" else "清仓拿回（折人民币）", wan(pv.proceedsCny), bold = true)
                    KeyRow(if (isStock) "对应买入成本" else "对应本金（折人民币）", wan(pv.costCny))
                    KeyRow(
                        "这笔已实现盈亏",
                        "${if (pv.pnlCny >= 0) "+" else "−"}${wan(abs(pv.pnlCny))}" +
                                (if (pv.costCny > 0.0) "（${signedPct(pv.pnlCny / pv.costCny * 100.0)}）" else ""),
                        // 红涨绿跌，和行情软件、类目总账一个口径
                        color = if (pv.pnlCny >= 0) Color(0xFFD0483C) else c.positive
                    )
                    KeyRow(if (pv.partial) "成交后活期余额（折人民币）" else "清仓后活期余额（折人民币）", wan(balance + pv.proceedsCny))
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    if (isFull) "这笔持仓会被删掉，钱全额转入「$CASH_ACCOUNT_NAME」（0 利息，不计息）。"
                    else "只卖这一部分：持仓保留，按剩余比例缩减，钱转入「$CASH_ACCOUNT_NAME」（0 利息，不计息）。",
                    fontSize = 12.sp, lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    (if (isStock) "成交价只用来算这次回款，不会改现价，也不留在记录里。" else "") +
                            (if (live.currency != Currency.CNY) "外币按配置里的汇率折成人民币。" else "") +
                            (if (live.monthlyAdd > 0)
                                if (isFull) "它还带着每月自动新增 ${amountNum(live.monthlyAdd)}，清仓后一起停掉。"
                                else "每月自动新增 ${amountNum(live.monthlyAdd)} 会按剩余比例一并缩减，继续定投剩下的仓位。"
                            else ""),
                    fontSize = 12.sp, lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                reason?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canGo,
                onClick = {
                    val sale = repo.sellEntry(live.id, qty, price, s, today)
                    onDone(
                        if (sale != null) {
                            val at = if (sale.priceUsed != null) "按每股 ${numText(sale.priceUsed)} $tag 成交，" else ""
                            if (sale.partial) {
                                val what = if (isStock) "${sharesText(qty)} 股" else "${amountNum(qty)} $tag"
                                "已给「${live.name}」减仓 $what，${at}${wan(sale.proceedsCny)} 已转入「$CASH_ACCOUNT_NAME」，剩余持仓继续计息。"
                            } else {
                                "已清仓「${live.name}」，${at}${wan(sale.proceedsCny)} 已转入「$CASH_ACCOUNT_NAME」（0 利息）。"
                            }
                        } else null
                    )
                }
            ) { Text(if (isFull) "确认清仓" else "确认减仓", fontWeight = FontWeight.Bold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/** 弹窗回显用户自己填的数：整数不带小数点，跟输入框一个写法 */
private fun qtyFmtOwn(v: Double): String = numText(v)

/**
 * 加仓弹窗（v4.2）。
 *
 * 理财 / 储蓄填「金额 + 起息时间」，股票填「股数 + 每股购入价 + 买入日期」。
 * 这笔钱并进总本金 / 总股数的同时留一条 [AssetLot] 凭据：之后每笔加仓从**自己的起息日**起计息 / 计收益，
 * 复利在加仓时点把「本金 + 过往收益」一起滚成新基数（10010 + 10000 = 20010 再复利），
 * 绝不把后存入的钱按最初本金的存入日倒算。资金来源与新增买入同口径：选活期就扣活期，不够付拦住。
 */
@Composable
private fun TopUpDialog(
    repo: Repo,
    e: AssetEntry,
    data: AppData,
    onDismiss: () -> Unit,
    onDone: (String) -> Unit
) {
    val c = appColors
    val s = data.settings
    val today = remember { java.time.LocalDate.now() }
    // 用库里最新的那条（弹窗开着时现价可能刚刷过）
    val live = data.entries.firstOrNull { it.id == e.id } ?: e
    val isStock = live.gainsByMarketValue()
    val tag = live.currency.tag()
    val board = parseTicker(live.code, live.market)?.board
    var addAmount by remember(e.id) { mutableStateOf(0.0) }
    var addShares by remember(e.id) { mutableStateOf(0.0) }
    var addPrice by remember(e.id) {
        mutableStateOf(if (live.pricePerShare > 0.0 && live.pricePerShare.isFinite()) live.pricePerShare else 0.0)
    }
    var dateText by remember(e.id) { mutableStateOf(today.toString()) }
    var source by remember(e.id) { mutableStateOf(FundSource.NEW_MONEY) }

    val lotAmount = if (isStock) addShares * addPrice else addAmount
    val problem = live.topUpProblem(addAmount, addShares, addPrice, dateText, today)
    val costCny = lotAmount * fxOf(live.currency, s)
    val shortfall = if (source == FundSource.CASH) costCny - data.cashBalanceCny(s) else 0.0
    val canGo = problem == null && shortfall <= 0.0 && lotAmount > 0.0 && lotAmount.isFinite()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("加仓「${live.name}」") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                if (isStock) {
                    Text(
                        "填这次实际买入的股数和每股成交价。新买的股份从买入日起算收益，" +
                                "每股成本按买入金额加权摊薄，不影响原来那笔的买入记录。",
                        fontSize = 12.sp, lineHeight = 17.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NumField(addShares, { addShares = it }, "加仓股数", modifier = Modifier.weight(1f))
                        NumField(addPrice, { addPrice = it }, "每股购入价", tag, modifier = Modifier.weight(1f))
                    }
                    if (live.pricePerShare > 0.0 && live.pricePerShare.isFinite() && addPrice != live.pricePerShare) {
                        LinkText(
                            "按现价 ${tag}${unitPriceText(live.pricePerShare, board, live.market)} 填",
                            onClick = { addPrice = live.pricePerShare }
                        )
                    }
                } else {
                    Text(
                        "填这次实际存入的金额和起息时间。这笔钱从起息日起单独计息，" +
                                "原来那笔的本金和过往收益不受影响。",
                        fontSize = 12.sp, lineHeight = 17.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    NumField(addAmount, { addAmount = it }, "加仓金额", tag)
                }
                Spacer(Modifier.height(8.dp))
                TextFieldRow(
                    dateText, { dateText = it },
                    if (isStock) "买入日期（如 2026-12-16，写 2026/12/16 也认）"
                    else "起息时间（如 2026-12-16，写 2026/12/16 也认）",
                    supporting = "可以补录过去的买入 / 存入，但不能晚于今天"
                )
                Row(Modifier.padding(top = 4.dp).horizontalScroll(rememberScrollState())) {
                    Chip("今天", dateText == today.toString()) { dateText = today.toString() }
                    Chip("昨天", dateText == today.minusDays(1).toString()) {
                        dateText = today.minusDays(1).toString()
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("这笔钱从哪里来", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.padding(top = 4.dp).horizontalScroll(rememberScrollState())) {
                    FundSource.values().forEach { f ->
                        Chip(f.label(), source == f) { source = f }
                    }
                }
                Text(source.hint(), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (source == FundSource.CASH) {
                    Text(
                        "活期可用 ${wan(data.cashBalanceCny(s))}（折人民币）· 这笔要花 ${wan(costCny)}" +
                                (if (shortfall > 0.0) "，还差 ${wan(shortfall)}，先把钱记进活期或换个来源"
                                else "，加仓后活期还剩 ${wan(data.cashBalanceCny(s) - costCny)}"),
                        fontSize = 11.sp, style = moneyStyle,
                        color = if (shortfall > 0.0) MaterialTheme.colorScheme.error else c.positive
                    )
                }
                Spacer(Modifier.height(8.dp))
                if (isStock) {
                    if (addShares > 0.0 && addPrice > 0.0) {
                        val totalShares = live.shares + addShares
                        val totalCost = live.amount + lotAmount
                        KeyRow("加仓后总股数", "${sharesText(totalShares)} 股")
                        KeyRow("加仓后总成本", wan(totalCost * fxOf(live.currency, s)))
                        KeyRow(
                            "摊薄后每股成本",
                            "${unitPriceText(totalCost / totalShares, board, live.market)} $tag"
                        )
                        if (live.pricePerShare > 0.0) {
                            KeyRow("按现价的市值", wan(totalShares * live.pricePerShare * fxOf(live.currency, s)))
                        }
                    }
                } else {
                    val nowLabel = if (live.annualRate > 0.0 && live.interestMode != InterestMode.NONE)
                        "当前本息（折人民币）" else "当前余额（折人民币）"
                    KeyRow(nowLabel, wan(live.currentValueCnyDeducted(data, today, today)), bold = true)
                    if (lotAmount > 0.0) {
                        KeyRow("加仓后总本金", wan((live.amount + lotAmount) * fxOf(live.currency, s)))
                    }
                    Text(
                        when (live.interestMode) {
                            InterestMode.COMPOUND ->
                                "复利：加仓时点的「本金 + 过往收益」一起作为新基数继续滚利；" +
                                        "这笔加仓从起息日起算，不倒算到最初存入日。"
                            InterestMode.SIMPLE ->
                                "单利：这笔加仓从起息日起按自己的持有天数计提，利息不滚入本金；" +
                                        "原来那笔照旧按自己的存入日计息。"
                            else -> "不计息：这笔加仓只加进总本金，不长利息。"
                        },
                        fontSize = 11.sp, lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                problem?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "加仓会并进这条记录的总本金 / 总股数，并留一笔加仓凭据（进「编辑」可查看或撤销）。",
                    fontSize = 11.sp, lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = canGo,
                onClick = {
                    val d = parseStartDate(dateText) ?: return@TextButton
                    val lot = AssetLot(
                        date = d.toString(),
                        amount = lotAmount,
                        shares = if (isStock) addShares else 0.0,
                        price = if (isStock) addPrice else 0.0
                    )
                    val res = repo.topUpEntry(live.id, lot, source, s)
                    onDone(
                        if (res != null) {
                            val what = if (isStock) "${sharesText(addShares)} 股 × ${numText(addPrice)} $tag"
                            else "${amountNum(lotAmount)} $tag"
                            val from = if (source == FundSource.CASH)
                                "，已从「$CASH_ACCOUNT_NAME」划出 ${wan(res.paidFromCashCny)}" else ""
                            "已给「${live.name}」加仓 $what（$d 起息）$from。"
                        } else "加仓没成功：检查金额、日期和活期余额。"
                    )
                }
            ) { Text("确认加仓", fontWeight = FontWeight.Bold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/** 弹窗里那一栏单价：和 NumField 同一套外观，但留原始文本，好区分「没填」和「填了 0」 */
@Composable
private fun PriceField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    supporting: String?
) {
    Column(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value,
            onValueChange = { raw ->
                val cleaned = raw.filter { it.isDigit() || it == '.' || it == '-' }
                if (cleaned != raw) return@OutlinedTextField
                onValueChange(cleaned)
            },
            label = { Text(label, fontSize = 13.sp) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            textStyle = moneyStyle.copy(fontSize = 15.sp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
            ),
            modifier = Modifier.fillMaxWidth()
        )
        if (supporting != null) {
            Text(
                supporting, fontSize = 11.sp, lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, top = 3.dp)
            )
        }
    }
}

/**
 * 阈值这种整数百分数写成「20」而不是「20.0」。
 * v4.0 的三位小数只管**算出来的数**；这里是配置里的固定阈值（`LIQUIDATION_DEVIATION_WARN_PCT`），
 * 不存在舍入，写成「20.000%」只会把一句提示撑长，所以保持整数档（走 `pct(v, digits = 0)` 同一语义）。
 */
private fun fmtPctInt(v: Double): String = v.toLong().toString()

@Composable
private fun EntryCard(
    e: AssetEntry,
    data: AppData,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onLiquidate: () -> Unit,
    onTopUp: () -> Unit,
    onTrend: () -> Unit
) {
    val s = data.settings
    val c = appColors
    val isStock = e.categoryId == Builtins.STOCK
    // 存入 / 买入日期一旦填了，区间收益和到期推算都要按它重算，所以这张卡片先拿到「今天」
    val today = java.time.LocalDate.now()
    val value = e.currentValueCnyDeducted(data, today, today)
    // v3.5：填了存入日期就按「距到期剩余期限」滚每月新增；没填时这个值和 maturityCny(s) 一模一样
    val maturity = data.maturityCnyDeducted(e, today)
    // 代码能不能认，直接决定「📈 走势」是真打开还是给一句中文提示
    val ticker = if (isStock) parseTicker(e.code, e.market) else null
    val board = ticker?.board
    // 走势入口的提示只在当前这张卡片上出现，改完代码就消失
    var trendHint by remember(e.id, e.code, e.market) { mutableStateOf<String?>(null) }
    val mv = e.shares * e.pricePerShare
    val hasMarket = isStock && e.shares > 0 && e.pricePerShare > 0
    // v4.1.4：外币辅行与主值同口径 —— 参与累加的条目显示累加后原币余额（含按日利息与已发生新增），
    // 不再显示本金，避免「主值含息、辅行本金」两张皮
    val raw = if (hasMarket) mv
        else if (e.hasDeductionsOn(data, today, today)) e.valueAfterDeductionsRaw(data, today, today)
        else if (e.accruesMonthly()) e.accruedValueRaw(today) else e.amount
    val sub = if (isStock)
        listOfNotNull(board?.label ?: e.market.label(), e.code.takeIf { it.isNotBlank() })
            .joinToString(" · ")
    else e.bankName

    CardShell(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        radius = 18.dp
    ) {
        Column(Modifier.clickable(onClick = onEdit)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(e.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    if (sub.isNotBlank()) {
                        Text(sub, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(wan(value), fontSize = 17.sp, fontWeight = FontWeight.Bold, style = moneyStyle)
                    if (e.currency != Currency.CNY) {
                        Text(
                            "${amountNum(raw)} ${e.currency.tag()}",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, style = moneyStyle
                        )
                    } else if (!isStock && e.accruesMonthly()) {
                        // v4.2（工单：人民币理财金额不是最新的）：大字按「万」展示时分辨率只有 10 元，
                        // 每天几块钱的利息看不出来。和美元辅行同口径，补一行精确到分的「当前本金 + 收益」，
                        // 数字与主值同一条累加链（accruedValueRaw），天天都在动。
                        val label = if (e.annualRate > 0.0 && e.interestMode != InterestMode.NONE) "当前本息" else "当前余额"
                        Text(
                            "$label ${amountNum(raw)} 元",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, style = moneyStyle
                        )
                    }
                }
            }

            if (hasMarket) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Pill(
                        "${e.currency.tag()} ${unitPriceText(e.pricePerShare, board, e.market)} 现价",
                        background = c.grid,
                        foreground = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "${sharesText(e.shares)} 股 = ${amountNum(mv)} ${e.currency.tag()}",
                        fontSize = 12.sp, style = moneyStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.weight(1f))
                    e.pnlPct()?.let { pnl ->
                        // 红涨绿跌，和行情软件一致
                        Text(
                            signedPct(pnl),
                            fontSize = 13.sp, fontWeight = FontWeight.SemiBold, style = moneyStyle,
                            color = if (pnl >= 0) Color(0xFFD0483C) else c.positive
                        )
                    }
                }
                val cps = e.costPerShare()
                val delta = e.pnlAmount()
                if (cps != null && delta != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "每股成本 ${e.currency.tag()}${unitPriceText(cps, board, e.market)} · 买入总成本 ${amountNum(e.amount)} ${e.currency.tag()}" +
                                " · 盈亏 ${if (delta >= 0) "+" else "−"}${yuan(abs(delta))} ${e.currency.tag()}" +
                                (if (e.currency != Currency.CNY) "（≈ ${wan(e.amount * fxOf(e.currency, s))} 成本）" else ""),
                        fontSize = 11.sp, style = moneyStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (e.amount <= 0.0) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "没填买入成本：上面的金额就是市值，类目「当前市值」也算它，但盈亏比例要补上成本才能算。",
                        fontSize = 11.sp, lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (e.costLooksLikePerShare()) {
                    Spacer(Modifier.height(2.dp))
                    val perShare = e.amount / e.shares
                    val gap = if (perShare < e.pricePerShare) e.pricePerShare / perShare else perShare / e.pricePerShare
                    Text(
                        "⚠ 成本栏除以 ${sharesText(e.shares)} 股得到每股 ${e.currency.tag()}${unitPriceText(perShare, board, e.market)}，" +
                                "和现价 ${e.currency.tag()}${unitPriceText(e.pricePerShare, board, e.market)} 差了 ${multipleText(gap)} 倍 —— " +
                                "很可能是把「每股买入价」填进了总成本栏（不然盈亏会算成一个虚高的正数），进「编辑」可一键换算。",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.error
                    )
                }
                if (e.priceTime.isNotBlank()) {
                    Text(
                        "现价时间 ${e.priceTime}" +
                                (if (e.market == StockMarket.HK_SHARE || e.market == StockMarket.US_SHARE)
                                    "（交易所当地时间）" else ""),
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(6.dp))
            val tags = mutableListOf<String>()
            // 存入 / 买入日期（v3.5）：储蓄理财写「存入 …已持有 N 天」，股票只当买入记录备查，不参与市值收益
            val start = e.startDateOrNull()
            if (start != null) {
                val held = e.heldDays(today) ?: 0
                tags.add(
                    (if (isStock) "买入 " else "存入 ") + "%04d-%02d-%02d".format(
                        start.year, start.monthValue, start.dayOfMonth
                    ) + " · 已持有 $held 天"
                )
            }
            if (e.annualRate > 0) tags.add("年化 ${e.annualRate}%")
            if (e.years > 0) tags.add("${yearsText(e.years)} 年")
            if (e.monthlyAdd > 0) tags.add("每月 +${amountNum(e.monthlyAdd)}")
            if (e.lots.isNotEmpty()) tags.add("加仓 ${e.lots.size} 笔")
            // v4.4：挂了资金池的支出会从这里真实滚扣（连本带息按扣减日出账）
            val ded = data.deductedSoFar(e.id, today)
            if (ded.first > 0) tags.add("已扣支出 ${ded.first} 笔 −${wan(ded.second)}")
            if (e.canLiquidate() && e.fundSource != FundSource.NEW_MONEY) {
                tags.add("资金来源：${e.fundSource.label()}")
            }
            if (e.currency == Currency.USD) tags.add("汇率 ${s.usdToCny}")
            if (e.currency == Currency.HKD) tags.add("汇率 ${s.hkdToCny}")
            if (tags.isNotEmpty()) {
                Text(tags.joinToString(" · "), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!isStock && value < 0.0) {
                Text(
                    "⚠ 支出扣穿了 —— 已比本金多出 −${wan(-value)}，请核对挂在这笔上的支出金额 / 起始日。",
                    fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.error
                )
            }
            if (!isStock && data.hasSkippedPoolDeductions(e.id)) {
                Text(
                    "这笔挂了支出但汇率没填（${currencyLabel(e.currency)}），这些扣款暂时折不出、没进账 —— 去「配置」补汇率。",
                    fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.error
                )
            }

            // 今日 / 本周 / 本月 / 本年收益（v2.4）：股票按基准价，储蓄理财按年利率计提
            if (isStock || e.categoryId == Builtins.ALIPAY || e.categoryId == Builtins.BANK) {
                val day = e.periodGain(GainPeriod.TODAY, data, today)
                if (day != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        // 现价不是今天取的（周末 / 休市 / 没刷新）就别再写「今日」（v2.9）
                        "${e.todayGainLabel(today)} ${gainText(day)}",
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold, style = moneyStyle,
                        color = if (day.amountCny >= 0) Color(0xFFD0483C) else c.positive
                    )
                }
                val rest = listOf(GainPeriod.WEEK, GainPeriod.MONTH, GainPeriod.YEAR).mapNotNull { p ->
                    e.periodGain(p, data, today)?.let { "${p.label} ${gainText(it)}" }
                }
                if (rest.isNotEmpty()) {
                    Text(
                        rest.joinToString(" · "),
                        fontSize = 11.sp, style = moneyStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else if (isStock && e.shares > 0 && e.pricePerShare > 0) {
                    Text(
                        "周 / 月 / 年基准还没取到，点上面的「刷新现价与收益基准」",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                // 存入日期改变了计提天数 → 把实际天数写在数字下面，别让人把「整月」读成「这笔钱真赚了一个月」
                if (!isStock) {
                    val notes = listOf(GainPeriod.WEEK, GainPeriod.MONTH, GainPeriod.YEAR)
                        .mapNotNull { e.accrualNote(it, today) }
                    if (notes.isNotEmpty()) {
                        Text(
                            notes.joinToString("；") + "，利息按真实持有天数计提",
                            fontSize = 11.sp, lineHeight = 15.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    // 自存入以来累计计提：与上面同一套公式、同一套天数，只是区间换成「存入日 → 今天」
                    // v4.2：有加仓时改用「余额 − 总本金 − 已发生新增」的收益部分，各笔按自己的起息日计提，
                    // 与主值同一条链，不会把后存入的钱按最初存入日倒算
                    if (e.lots.isNotEmpty() || e.hasDeductionsOn(data, today, today)) {
                        val ip = e.interestPortionDeducted(data, today)
                        if (ip > 0.0) {
                            Text(
                                "含收益 +${wan(ip)}（各笔按自己的起息日计提）",
                                fontSize = 11.sp, style = moneyStyle, color = c.positive
                            )
                        }
                    } else {
                        e.accruedSinceDeposit(data, today)?.takeIf { it.amountCny > 0.0 }?.let { g ->
                            Text(
                                "自存入已计提 ${gainText(g)}",
                                fontSize = 11.sp, style = moneyStyle, color = c.positive
                            )
                        }
                    }
                }
            }

            // v3.5：到期那半截改看「存入日 + 期限」推出来的到期日，只滚从今天到到期日的那几个月
            val due = e.maturityDate()
            val left = e.daysToMaturity(today)
            val matured = due != null && left != null && left <= 0L
            if (maturity > value || matured) {
                Spacer(Modifier.height(4.dp))
                val head = when {
                    matured -> "已于 $due 到期"
                    due != null -> "$due 到期（还剩 $left 天）"
                    else -> "${yearsText(e.years)} 年后"
                }
                val growPart = if (matured) "" else "（增值 ${wan(maturity - value)}）"
                val addPart = if (e.monthlyAdd > 0 && e.years > 0) {
                    if (matured) "（每月新增已随到期停投）"
                    else {
                        val periods = Math.round(e.monthsToMaturity(today)).toInt()
                        "（含每月新增 ${amountNum(e.monthlyAdd)} × $periods 期" +
                                (if (e.startDateOrNull() != null) "，从今天到到期日" else "") + "）"
                    }
                } else ""
                // v4.1.1：零利率 / 不计息时明说「没有利息可复利」，避免误以为预览漏算复利
                val rateNote = if (!matured && e.monthlyAdd > 0 &&
                    (e.annualRate <= 0.0 || e.interestMode == InterestMode.NONE)
                ) "（未设利率，仅累加每月新增）" else ""
                Text(
                    "$head 本息合计 ${wan(maturity)}$growPart$addPart$rateNote",
                    fontSize = 12.sp, lineHeight = 17.sp, color = c.positive, style = moneyStyle
                )
            } else if (e.annualRate > 0 && e.categoryId != Builtins.STOCK) {
                Spacer(Modifier.height(4.dp))
                Text("预计月息 ${yuan(monthlyInterestCny(e, s, today))} 元", fontSize = 12.sp, color = c.positive)
            }

            if (e.note.isNotBlank()) {
                Text(e.note, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (isStock) {
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 走势入口单独一行，且落在 Column(clickable(onEdit)) 之外：
                // 点它只会打开走势页，不会顺手把编辑弹窗一起弹出来
                TrendEntryButton(hasCode = ticker != null, onClick = {
                    trendHint = if (ticker != null) {
                        onTrend()
                        null
                    } else "这笔股票还没填能识别的代码（示例：600519 沪A、00700 港股、AAPL 美股），" +
                            "先点「编辑」补上代码就能看走势。"
                })
                trendHint?.let {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        it,
                        fontSize = 11.sp, lineHeight = 16.sp, color = c.positive,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            LinkText("编辑", onClick = onEdit)
            Spacer(Modifier.width(6.dp))
            // v4.2：每条持仓都能加仓（理财填金额 + 起息日，股票填股数 + 购入价）
            LinkText("加仓", onClick = onTopUp)
            Spacer(Modifier.width(6.dp))
            if (e.canLiquidate()) {
                // v4.3：弹窗同时支持自定义数量的部分减仓与全部清仓
                LinkText("减仓/清仓", onClick = onLiquidate)
                Spacer(Modifier.width(6.dp))
            }
            LinkText("删除", onClick = onDelete, color = MaterialTheme.colorScheme.error)
        }
    }
}

/** 收益文案：+1.200万（+3.400%），数字部分统一走 Format.kt 的三位小数（v4.0） */
private fun gainText(g: Gain): String =
    (if (g.amountCny >= 0) "+" else "−") + wan(abs(g.amountCny)) +
            (g.pct?.let { "（${signedPct(it)}）" } ?: "")

/**
 * 股票按市场分账（分账口径是 v3.6 那份，v3.7 图形化，v3.8 改过一次画法，**v3.9 按用户手绘图重画**）：
 * **一张以时间为横轴的主图**（横轴 = 交易日，纵轴 = 金额折人民币，同一幅画布上画「成本线（水平直线）
 * + 每日市值线（折线）+ 每日盈亏柱（从 0 基线起量、正上负下）」，按住还能拖动出十字光标读某一天的数）
 * → 每个市场一张小卡。
 *
 * 为什么从分槽改成时间轴：v3.8 那张图把每个市场压成一个槽位、槽里画两条短横线加一根柱，
 * **横轴根本不是时间**，用户手绘的「贯穿全图的成本线 + 逐日起伏的市值线 + 逐日的盈亏柱」画不出来。
 * 数字全部来自 domain 的纯函数（[stockMarketGroups] / [comboMarketCurve] / `StockTimeline.kt`），
 * 界面一个数都没重算：那份「¥」用的就是类目总账同一个 [stockSummary]，那份「原币」只是把汇率换成
 * 1.0 再跑一遍同一个函数 —— 所以「各市场之和 == 全类目合计」这条自检照旧成立。
 * 原来散在中间的口径说明一句没删，仍在主图上方与末尾那个「口径与归属说明」折叠区里。
 */
@Composable
private fun StockMarketPanel(entries: List<AssetEntry>, data: AppData) {
    val c = appColors
    val today = java.time.LocalDate.now()
    val groups = stockMarketGroups(entries, data.settings)
    if (groups.isEmpty()) return
    // null = 全部（默认，三个市场各自一块，一眼看完）；点某个市场就只看那一块
    var filter by remember { mutableStateOf<StockMarket?>(null) }
    Spacer(Modifier.height(12.dp))
    HorizontalDivider(color = c.grid, thickness = 0.7.dp)
    Spacer(Modifier.height(8.dp))
    Text("分市场 · 一张时间轴主图", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(5.dp))
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Chip("全部（${groups.size}）", filter == null) { filter = null }
        marketFilterOrder().forEach { m ->
            val n = groups.firstOrNull { it.market == m }?.count ?: 0
            Chip(m.marketLabel() + if (n > 0) " $n" else "", filter == m) { filter = m }
        }
    }
    val shown = if (filter == null) groups else groups.filter { it.market == filter }
    if (shown.isEmpty()) {
        Text(
            "这个市场还没有持仓记录 —— 在下面的条目里填上对应的代码（港股如 00700，美股如 AAPL）就会出现。",
            fontSize = 11.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    Spacer(Modifier.height(10.dp))
    // 取数按整个类目的代码（换市场筛选时不重新发请求），主图只算筛出来那几笔的钱；
    // 「类目总账的本金」也按筛出来这几组算，图下面那句「这条成本线和上面的总账差在哪」才有可比的两个数
    StockTimelineCard(entries, shown.flatMap { it.entries }, stockMarketSumTotal(shown).costCny, data, today)
    Spacer(Modifier.height(2.dp))
    shown.forEach { g -> MarketBook(g, data, today) }
    if (filter == null && groups.size > 1) {
        // 这一行是给上面那份类目总账做自检的：各市场加起来必须一模一样
        val sum = stockMarketSumTotal(groups)
        Spacer(Modifier.height(8.dp))
        MarketRow(
            "${groups.size} 个市场合计",
            "本金 ${wan(sum.costCny)} · 市值 ${wan(sum.marketCny)}",
            "盈亏 " + if (sum.hasPnl) "${signedPct(sum.pnlPct!!)}（${signOf(sum.pnlCny)}${wan(abs(sum.pnlCny))}）" else "—",
            color = gainColor(sum.pnlCny >= 0, sum.hasPnl)
        )
    }
    StockCalcNotes(groups, filter)
}

/**
 * 类目总账的 hero（v3.7）：原来那三行 KeyRow 变成一块有主次的数 —— 当前市值当主角，
 * 总盈亏按红涨绿跌摆在右边，「原始总本金（买入成本合计）」退成下面一行次要文字。
 * 数一个都没重算（就是传进来的那份 [stockSummary]），「为什么大字和盈亏对不上」那几句也一句没删。
 */
@Composable
private fun StockHero(st: StockSummary) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(scheme.primaryContainer.copy(alpha = 0.35f))
            .border(1.dp, scheme.outlineVariant.copy(alpha = 0.7f), RoundedCornerShape(16.dp))
            .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 11.dp)
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Text("当前市值", fontSize = 11.sp, color = scheme.onSurfaceVariant)
                Text(
                    if (st.pricedCount > 0) wan(st.marketCny) else "还没有查到现价",
                    fontSize = if (st.pricedCount > 0) 26.sp else 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = scheme.primary, style = moneyStyle,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Text(
                    "已取到现价 ${st.pricedCount}/${st.count} 笔" +
                            (if (st.pricedCount < st.count) " · 其余按买入成本计入大字" else ""),
                    fontSize = 10.sp, lineHeight = 13.sp, color = scheme.onSurfaceVariant
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("总盈亏比例", fontSize = 11.sp, color = scheme.onSurfaceVariant)
                Text(
                    if (st.hasPnl) signedPct(st.pnlPct!!) else "—",
                    fontSize = 22.sp, fontWeight = FontWeight.Bold, style = moneyStyle,
                    // 红涨绿跌只有 gainColor 这一个出口，和行情软件、走势页同一个判据
                    color = gainColor(st.pnlCny >= 0, st.hasPnl)
                )
                Text(
                    if (st.hasPnl) signOf(st.pnlCny) + wan(abs(st.pnlCny)) else "补上成本才能算比例",
                    fontSize = 11.sp, lineHeight = 15.sp, style = moneyStyle,
                    color = if (st.hasPnl) gainColor(st.pnlCny >= 0, st.hasPnl) else scheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "原始总本金（买入成本合计）", Modifier.weight(1f),
                fontSize = 11.sp, lineHeight = 15.sp, color = scheme.onSurfaceVariant
            )
            Text(
                "${wan(st.costCny)} · ${st.costCount} 笔",
                fontSize = 13.sp, fontWeight = FontWeight.Medium, style = moneyStyle
            )
        }
        if (st.pricedWithoutCostCount > 0) {
            Spacer(Modifier.height(4.dp))
            Text(
                "有 ${st.pricedWithoutCostCount} 笔没填买入成本：市值已经算进「当前市值」，但盈亏比例算不了它们，" +
                        "补上成本就会一起计入。",
                fontSize = 11.sp, lineHeight = 16.sp, color = scheme.onSurfaceVariant
            )
        }
        if (st.unpricedCount > 0) {
            // v3.8 补上「有 N 笔没取到现价」这句：unpricedCostCny 一直有这个字段，以前只在别处提过，
            // 类目的大字与上面那张主图读到这里就会差一块，不写出来用户会以为图算错了（掩码仍只经 wan 出口）
            Spacer(Modifier.height(4.dp))
            Text(
                "有 ${st.unpricedCount} 笔没取到现价：它们的买入成本 ${wan(st.unpricedCostCny)} 只进了下面的" +
                        "「原始总本金」，没算进上面的「当前市值」；对外总账那笔大字是按成本兜底的，会比这里多出这个数。",
                fontSize = 11.sp, lineHeight = 16.sp, color = scheme.onSurfaceVariant
            )
        }
        if (st.hasPnl && st.valuedCount < st.count) {
            Spacer(Modifier.height(4.dp))
            Text(
                "比例只按已填成本且取到现价的 ${st.valuedCount} 笔算（本金 ${wan(st.valuedCostCny)}），" +
                        "其余 ${st.count - st.valuedCount} 笔不参与比例。",
                fontSize = 11.sp, lineHeight = 16.sp, color = scheme.onSurfaceVariant
            )
        }
    }
}

/** 画布上下各留这一点空地之后，柱子再矮也至少留这条描边，好让「这天有根柱」这件事看得见 */
private const val BarMinVisiblePx = 2f

/** 绘图区里某个画布比例对应的像素 y（inline 是为了不在绘制回调里造 lambda 对象） */
private inline fun plotY(ratio: Float, top: Float, band: Float): Float = top + band * ratio

/**
 * 股票汇总那张**主图**（v3.9 按用户手绘图重画，Compose Canvas 手绘，没有第三方图表库）：
 * **横轴 = 交易日，纵轴 = 金额（折人民币）**，同一幅画布上只有三样东西 ——
 * 1. **成本线**：[ComboCurve.baseline] 那条**贯穿全图的水平直线**（暖橙实线，买入成本不随时间变）；
 * 2. **每日市值线**：[ComboCurve.values] 逐日连出的**折线**（直线段，不做平滑 —— 平滑会在两个真实
 *    成交价之间造出当天根本没成交过的价，沿用 v3.7 那个理由）；
 * 3. **每日盈亏柱**：每天一根，值 = 当日市值 − 那条成本线，**从 0 基线（就是那条时间轴）起量**，
 *    正的上、负的下，红涨绿跌只经 [roleColor] → [gainColor] 这一个判据出口（0 算红）。
 *
 * 金额轴**含 0**（[timelineAxis]）：柱子要有往下长的地方，0 那条线就是手绘里的时间轴。
 * 代价写在图下面而不是偷偷改掉：市值是百万级时柱子会很矮、成本线会挤在画布上缘 —— 这正是手绘那种
 * 「成本线与市值线在上方、盈亏柱在 0 附近」的样子，**不给柱子放大比例**（高矮就是 [timelineBarGeom]
 * 在同一根轴上的真实比例）。想细看某一天：手指按住图拖动就是十字光标读数。
 *
 * 几何一个都不在这儿算：`domain/StockTimeline.kt` 里那几个纯函数（[timelinePlot] / [timelineBarPx] /
 * [timelineIndexForX] / [timelineAxisLabels]）算好、由 JVM 单测钉死；这里把结果压成**一个归一化
 * FloatArray** 用 `remember(plot)` 算一次，绘制回调只读数组、乘上画布宽高，不 filter、不 map、
 * 不新建对象；柱色是「`remember` 出来的角色下标 + 三个预先算好的色值」，250 个交易日也不会每帧重算。
 */
@Composable
private fun StockTimelineChart(plot: TimelinePlot, hover: Int, onHover: (Int) -> Unit) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    val n = plot.n
    val axis = plot.axis
    // 每个交易日六个归一化数（全在 0..1，乘上画布宽高即像素）：
    // 槽位中心 x / 市值线 y / 柱左 / 柱宽 / 柱上沿 / 柱高（平盘那天柱宽与柱高都写 0 = 整根不画）
    val geom = remember(plot, n) {
        FloatArray(n * 6).also { a ->
            for (k in 0 until n) {
                val d = plot.days[k]
                val b = timelineBarPx(k, n, 0f, 1f, d.pnl, axis, 0f, 1f)
                a[k * 6] = slotCenterX(k, 0f, 1f, n)
                a[k * 6 + 1] = axisRatio(d.value, axis).toFloat()
                a[k * 6 + 2] = b.left
                a[k * 6 + 3] = if (b.visible) b.width else 0f
                a[k * 6 + 4] = b.top
                a[k * 6 + 5] = if (b.visible) b.height else 0f
            }
        }
    }
    // 柱色只认 timelineBarRole（= pnlRole = isRising，0 算红）这一条判据，界面不再定第二套红绿
    val roles = remember(plot, n) { IntArray(n) { timelineBarRole(plot.days[it]).ordinal } }
    val upInk = roleColor(PnlRole.UP, scheme.primary)
    val downInk = roleColor(PnlRole.DOWN, scheme.primary)
    val noneInk = scheme.onSurfaceVariant
    val barInks = remember(upInk, downInk, noneInk) { arrayOf(upInk, downInk, noneInk) }
    val lineInk = c.heroTop
    val costInk = c.free
    val dateLabels = remember(plot, n) { timelineAxisLabels(plot.days.map { it.date }) }

    Row(Modifier.fillMaxWidth()) {
        // 刻度文字排在画布外那一列（和走势页同一个做法），画布里只有线、柱与网格，窄屏不裁数字
        Box(Modifier.width(ChartAxisWidth).height(TimelinePlotHeight)) {
            for (t in axis.ticks.indices) {
                val tv = axis.ticks[t]
                Text(
                    wan(tv), fontSize = 8.5.sp, lineHeight = 10.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = scheme.onSurfaceVariant, style = moneyStyle, textAlign = TextAlign.End,
                    modifier = Modifier.align(Alignment.TopEnd)
                        .offset(y = PlotPad + (TimelinePlotHeight - PlotPad * 2 - 11.dp) * axisRatio(tv, axis).toFloat())
                        .padding(end = 4.dp)
                )
            }
        }
        Box(
            Modifier.weight(1f).height(TimelinePlotHeight)
                .pointerInput(n) {
                    if (n == 0) return@pointerInput
                    val pw = size.width.toFloat()
                    awaitEachGesture {
                        // 沿用走势页那套手写事件流：foundation 1.7 的 drag(...) 重载对 cancelPredicate
                        // 支持不一致，而这里必须能在外层 verticalScroll 里抢下手势 —— 按下即 consume。
                        // 松手后**保留最后按住的那一天**（不回到末点）：读数与光标同索引，不会一闪而没。
                        val first = awaitFirstDown(requireUnconsumed = false)
                        first.consume()
                        onHover(timelineIndexForX(first.position.x, 0f, pw, n))
                        while (true) {
                            val move = awaitPointerEvent().changes.firstOrNull { it.pressed } ?: break
                            move.consume()
                            onHover(timelineIndexForX(move.position.x, 0f, pw, n))
                        }
                    }
                }
        ) {
            Canvas(Modifier.matchParentSize()) {
                val w = size.width
                val h = size.height
                if (w <= 1f || h <= 1f || n == 0) return@Canvas
                val pt = PlotPad.toPx()
                val band = h - pt * 2f
                if (band <= 1f) return@Canvas
                // ① 网格。这张图的轴含 0，所以 0 那条一定在画布里（它就是下面那条时间轴）
                for (t in axis.ticks.indices) {
                    val gy = plotY(axisRatio(axis.ticks[t], axis).toFloat(), pt, band)
                    drawLine(c.grid, Offset(0f, gy), Offset(w, gy), 1f)
                }
                // ② 0 基线 = 手绘里那条时间轴，每根柱子都从这条线起量
                val zy = plotY(plot.zeroRatio.toFloat(), pt, band)
                drawLine(scheme.outline, Offset(0f, zy), Offset(w, zy), 1.6f)
                // ③ 每日盈亏柱：先画柱，两条线压在它上面 —— 柱子是不是真从 0 起量，一眼要能看出来
                for (k in 0 until n) {
                    val bw = geom[k * 6 + 3]
                    val bh = geom[k * 6 + 5]
                    if (bw <= 0f || bh <= 0f) continue          // 平盘 / 算不了的那天：不画假柱
                    var top = plotY(geom[k * 6 + 4], pt, band)
                    var hh = band * bh
                    // 真不足两像素时把描边撑到两像素兜住「这里有一根柱」，数值照样写实际数（不谎报量级）
                    if (hh < BarMinVisiblePx) {
                        top -= (BarMinVisiblePx - hh) / 2f
                        hh = BarMinVisiblePx
                    }
                    if (top < pt) hh -= pt - top else if (top + hh > pt + band) hh = (pt + band - top).coerceAtLeast(0f)
                    if (hh > 0f) drawRect(
                        barInks[roles[k]].copy(alpha = 0.78f),
                        Offset(geom[k * 6 + 2] * w, top),
                        Size(bw * w, hh)
                    )
                }
                // ④ 成本线：一条贯穿全图的水平直线（暖橙），买入成本不随时间变
                val cy = plotY(axisRatio(plot.curve.baseline, axis).toFloat(), pt, band)
                drawLine(costInk, Offset(0f, cy), Offset(w, cy), 2.4f)
                // ⑤ 每日市值线：**直线段**连接，不做平滑插值
                for (k in 1 until n) {
                    drawLine(
                        lineInk,
                        Offset(w * geom[(k - 1) * 6], plotY(geom[(k - 1) * 6 + 1], pt, band)),
                        Offset(w * geom[k * 6], plotY(geom[k * 6 + 1], pt, band)),
                        2.2f, cap = StrokeCap.Round
                    )
                }
                // ⑥ 末点（只回溯到一天时就是那唯一的一个点）——卡片上「末点市值」那个数就是它
                val lk = if (n == 0) 0 else (n - 1) * 6
                drawCircle(scheme.surface, 4.6f, Offset(w * geom[lk], plotY(geom[lk + 1], pt, band)))
                drawCircle(lineInk, 3.2f, Offset(w * geom[lk], plotY(geom[lk + 1], pt, band)))
                // ⑦ 十字光标：竖线 + 当天市值线上的高亮点 + 当天那根柱子的描边
                if (hover in 0 until n) {
                    val hx = w * geom[hover * 6]
                    drawLine(scheme.primary.copy(alpha = 0.55f), Offset(hx, pt), Offset(hx, pt + band), 1.2f)
                    val hy = plotY(geom[hover * 6 + 1], pt, band)
                    drawCircle(scheme.surface, 5.4f, Offset(hx, hy))
                    drawCircle(lineInk, 4.0f, Offset(hx, hy))
                    if (geom[hover * 6 + 3] > 0f && geom[hover * 6 + 5] > 0f) drawRect(
                        barInks[roles[hover]],
                        Offset(geom[hover * 6 + 2] * w, plotY(geom[hover * 6 + 4], pt, band)),
                        Size(geom[hover * 6 + 3] * w, band * geom[hover * 6 + 5]),
                        style = Stroke(width = 1.6f)
                    )
                }
            }
        }
    }
    Spacer(Modifier.height(3.dp))
    // 底部时间刻度：首 / 中 / 末（[timelineAxisLabels] 按下标去重，只有 1、2 天时不会印重复日期）。
    // 排法沿用 v3.7 那一行：首贴左、末贴右、中间居中，各自占等宽一格，窄屏上不重叠也不裁字
    Row(Modifier.fillMaxWidth().padding(start = ChartAxisWidth)) {
        dateLabels.forEachIndexed { i, (_, text) ->
            Text(
                text, Modifier.weight(1f), fontSize = 8.5.sp, lineHeight = 11.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, style = moneyStyle, color = scheme.onSurfaceVariant,
                textAlign = when {
                    i == 0 -> TextAlign.Start
                    i == dateLabels.size - 1 -> TextAlign.End
                    else -> TextAlign.Center
                }
            )
        }
    }
}

/**
 * 十字光标的四个读数格子：日期 / 当日市值 / 成本 / 当日盈亏（金额 + 百分比）。
 * 抽成纯函数好让 JVM 单测钉住（沙箱没有模拟器，画出来的图没人眼看过）。
 * 金额一律走 [wan] / [signedWan]（= 掩码那一个出口），百分比走 [signedPct] **不受掩码影响**（v2.7 口径）；
 * 成本填成 0 时给「没填成本」而不是一个假的 +0.0万，盈亏算不了时给「算不了」。
 */
internal fun timelineReadoutCells(day: TimelineDay?): List<Pair<String, String>> {
    if (day == null) return listOf("日期" to "—", "当日市值" to "—", "成本" to "—", "当日盈亏" to "—")
    return listOf(
        "日期" to day.date,
        "当日市值" to if (day.value.isFinite()) wan(day.value) else "查不到",
        "成本" to if (day.cost > 0.0) wan(day.cost) else "没填成本",
        "当日盈亏" to if (day.hasPnl)
            signedWan(day.pnl) + " " + signedPct(day.pnlPct ?: 0.0)
        else "算不了"
    )
}

/**
 * 图下面那句「这条成本线和上面那份类目总账差在哪」—— 差额数值来自纯函数 [timelineCostGap] /
 * [timelineExcludedCount]，界面不现算。三个数都在：**这条线的成本合计**、**类目总账那个本金**、
 * **两者差多少**，再加上进不了这条线的笔数。差额为 0 时换个说法，不硬凑一句假话；
 * baseline 反而更大（用户把同一笔钱记了两处）也照实说。金额只经 [wan]，跟着掩码走。
 */
internal fun costLineGapNote(curve: ComboCurve, categoryCostCny: Double, shownCount: Int): String {
    val gap = timelineCostGap(categoryCostCny, curve)
    val excluded = timelineExcludedCount(shownCount, curve)
    val head = "这条水平成本线是参与这条线的 ${curve.usedCount} 支的买入成本合计 " + wan(curve.baseline) +
            "，上面类目总账那个「原始总本金」是 " + wan(categoryCostCny)
    return when {
        abs(gap) <= 0.005 -> head + " —— 一分不差，这些持仓全都进了这条线。"
        gap > 0.0 -> head + " —— 差 " + wan(gap) + "，就是没进这条线的那 $excluded 笔的本金" +
                "（没填买入成本、没取到日 K 线，或所属币种汇率填成了 0；名单在图下面逐条写着）。"
        else -> head + " —— 这条线反而比总账多 " + wan(abs(gap)) + "，" +
                "说明有记录的本金没算进上面那份类目总账，请把持仓列表核对一下。"
    }
}

/** 回溯曲线那一块的状态：加载中 / 失败 / 没有可画的数，一次只停在一个上 */
private data class CurveUi(
    val loading: Boolean = false,
    val error: String? = null,
    val empty: String? = null,
    /** 代码（trim 过）→ 日 K 线 */
    val bars: Map<String, List<Candle>> = emptyMap(),
    /** 有些标的没取到 K 线：曲线照画，但这句话必须写在图旁边（这条线只算剩下那几支的钱） */
    val partial: String? = null
)

/**
 * 股票汇总那张主图（v3.9 合并成**一张卡**，取代 v3.8 那两块：分槽的「两条横线 + 一根盈亏柱」
 * 与只有曲线的「组合市值回溯」）：横轴 = 交易日，纵轴 = 金额（折人民币），
 * 画布上是手绘那三样 —— **成本线（水平直线）+ 每日市值线（折线）+ 每日盈亏柱（从 0 起量）**，
 * 再配一套十字光标读数；原来那块「组合市值回溯」卡片与它合并成这一块。
 *
 * 取数链路一个字没改：[Quotes.fetchAll] 拿快照（美股的 K 线 key 必须带交易所后缀，后缀就在快照里）、
 * 再逐支 [Quotes.fetchCandles]（60 秒内命中 [TrendCache]，一个字节都不落盘）；
 * 效果只按「代码列表变了吗 / 用户按了重新取吗」重启（`LaunchedEffect(codes, nonce)`），
 * **60 秒一次的现价刷新不会把 N 支 K 线重拉一遍**，周期 chips 也只重算曲线不重发请求。
 * 三种没有数据的情况都给中文说明，**绝不画零填出来的假线、绝不给平盘那天画一根假柱**。
 */
@Composable
private fun StockTimelineCard(
    all: List<AssetEntry>,
    shown: List<AssetEntry>,
    categoryCostCny: Double,
    data: AppData,
    today: LocalDate
) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    val s = data.settings
    val codes = remember(all) { all.filter { it.code.isNotBlank() }.map { it.code.trim() }.distinct() }
    val markets = remember(all) {
        all.filter { it.code.isNotBlank() }.associate { it.code.trim() to it.market }
    }
    var range by remember { mutableStateOf(TrendRange.THREE_MONTH) }
    var nonce by remember { mutableStateOf(0) }
    var ui by remember { mutableStateOf(CurveUi()) }

    LaunchedEffect(codes, nonce) {
        if (codes.isEmpty()) {
            ui = CurveUi(
                empty = "还没有填股票代码 —— 每条记录补上代码（600519 / 00700 / AAPL），这条线就能回溯"
            )
            return@LaunchedEffect
        }
        ui = CurveUi(loading = true)
        val res = Quotes.fetchAll(codes, markets)
        val bars = LinkedHashMap<String, List<Candle>>()
        val miss = ArrayList<String>()
        var why: String? = null
        codes.forEach { code ->
            val q = res[code]?.getOrNull()
            if (q == null) {
                miss.add(code)
                why = why ?: res[code]?.exceptionOrNull()?.message ?: "查不到 $code 的行情快照"
                return@forEach
            }
            val r = Quotes.fetchCandles(q)
            val b = r.getOrNull()
            if (b == null) {
                miss.add(code)
                why = why ?: r.exceptionOrNull()?.message ?: "取不到 $code 的日 K 线"
            } else {
                bars[code] = b
            }
        }
        ui = when {
            bars.isEmpty() ->
                CurveUi(error = why ?: "一支股票的日 K 线都没取到，可能是网络不通；点「↻ 重新取」再试")
            miss.isEmpty() -> CurveUi(bars = bars)
            else -> CurveUi(
                bars = bars,
                partial = "有 ${miss.size} 支没取到历史行情（${miss.joinToString("、")}）—— " +
                        "这条市值线、这条成本线和那些柱子都只算剩下 ${bars.size} 支的钱"
            )
        }
    }

    val retry: () -> Unit = {
        // 先清内存缓存，保证「重新取」真的发一次请求，而不是拿 60 秒内的旧 K 线交差
        TrendCache.clear()
        nonce++
    }
    val items = remember(shown, s, ui.bars) {
        shown.filter { it.code.trim() in ui.bars }.map { e ->
            val fx = fxToCny(e.currency, s)
            CurveItem(
                label = e.name.ifBlank { e.code.trim() },
                bars = ui.bars[e.code.trim()] ?: emptyList(),
                shares = e.shares,
                // 折人民币的成本：和 stockSummary 同一个式子（汇率 × 原币成本），所以成本线等于那一栏「购入市值」
                costCny = if (e.amount > 0.0) fx * e.amount else 0.0,
                fx = fx
            )
        }
    }
    val curve = remember(items, today, range) { comboMarketCurve(items, today, range.months) }
    val plot = remember(curve) { curve?.let { timelinePlot(it) } }

    CardShell(
        modifier = Modifier.padding(top = 10.dp),
        radius = 16.dp,
        padding = 12.dp,
        border = c.grid
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("股票汇总图", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (!ui.loading) LinkText("↻ 重新取", onClick = retry)
        }
        Spacer(Modifier.height(4.dp))
        // 口径写在图上面而不是脚注里：这条线不是账户的真实市值历史，是拿「现在的持仓」回溯出来的
        Text(
            "口径：按当前持仓回溯、不含期间加减仓、汇率按当前配置",
            fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium, color = scheme.onSurface
        )
        Spacer(Modifier.height(2.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            listOf(
                TrendRange.ONE_MONTH, TrendRange.THREE_MONTH,
                TrendRange.SIX_MONTH, TrendRange.ONE_YEAR
            ).forEach { r -> Chip(r.label, r == range) { range = r } }
        }
        Spacer(Modifier.height(6.dp))
        when {
            ui.loading -> ChartWaiting("正在取 ${codes.size} 支的日 K 线（约 800 根前复权日线 / 支）…")
            ui.error != null -> ChartFailed(ui.error!!, retry)
            ui.empty != null -> ChartEmpty(ui.empty!!)
            ui.bars.isEmpty() -> ChartEmpty("还没有取到任何一支的日 K 线，点「↻ 重新取」")
            curve == null || plot == null -> ChartEmpty(
                if (items.isEmpty()) "筛出来的这些持仓都没有可用的历史行情，画不出这张图"
                else "这些持仓都进不了这张图：每条都要有股数、填了买入成本、所属币种汇率不为 0，" +
                        "并且这段时间取得到日 K 线 —— 缺哪一项，补上就会出现"
            )
            else -> {
                // 十字光标：**松手后保留最后按住的那一天**（不回到末点），初值取末点，
                // 于是刚出图时读的就是「末点市值 / 成本线 / 末点浮动盈亏」那三个数。
                // remember(plot) 换周期 / 换持仓时把光标放回新的末点，不会指着一条已经不存在的日子。
                var hover by remember(plot) { mutableStateOf(timelineDefaultIndex(plot)) }
                val day = timelineDayAt(curve, plot.sourceIndex(hover))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LegendMark(c.heroTop, "每日市值线")
                    LegendMark(c.free, "成本线")
                    LegendMark(gainColor(true, true), "盈（柱）", bar = true)
                    LegendMark(gainColor(false, true), "亏（柱）", bar = true)
                }
                Spacer(Modifier.height(6.dp))
                StockTimelineChart(plot, hover) { hover = it }
                Spacer(Modifier.height(5.dp))
                // 读数四格：日期 / 当日市值 / 成本 / 当日盈亏（金额 + 百分比），文案由纯函数出，掩码只经 wan
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(scheme.surfaceVariant.copy(alpha = 0.45f))
                    .padding(horizontal = 8.dp, vertical = 7.dp)) {
                    timelineReadoutCells(day).forEach { (label, value) ->
                        Column(Modifier.weight(1f)) {
                            Text(label, fontSize = 9.sp, lineHeight = 12.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, color = scheme.onSurfaceVariant)
                            Text(
                                value, fontSize = 11.5.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold,
                                style = moneyStyle, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                color = if (label == "当日盈亏")
                                    roleColor(timelineRole(day), scheme.onSurface) else scheme.onSurface
                            )
                        }
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    "按住图面左右拖动 = 换一天读（读数停在最后按住的那一天）。" +
                            "成本线那格天天都是同一个数，因为「买入成本合计」不随时间变。",
                    fontSize = 10.5.sp, lineHeight = 14.sp, color = scheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "柱子量的「当日盈亏」= 当天市值 − 这条成本线，是浮动盈亏，" +
                            "不是这一天相对上一天的涨跌（相邻两天市值之差才是），别当成日涨跌幅读。",
                    fontSize = 10.5.sp, lineHeight = 14.sp, color = scheme.onSurface
                )
                if (!curve.drawable) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "只回溯到 ${curve.dates.size} 个交易日（${curve.alignedFrom}），市值线连不出来 —— " +
                                "图上那一个点就是它，成本线与那根柱照画；把周期放大（点上面「近3月 / 近6月」）" +
                                "或等行情多取几天就能连成线。",
                        fontSize = 10.5.sp, lineHeight = 14.sp, color = scheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    costLineGapNote(curve, categoryCostCny, shown.size),
                    fontSize = 10.5.sp, lineHeight = 14.sp, color = scheme.onSurfaceVariant
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    "钱轴含 0（0 那条线就是底部的时间轴，柱子从它起量），所以市值是百万级、盈亏只有几万时，" +
                            "柱子看着很短、成本线挤在画布上缘 —— 这是同一个比例尺下的真实高低，" +
                            "没有给柱子单独放大。要精确数就按住图看上面那四格。",
                    fontSize = 10.5.sp, lineHeight = 14.sp, color = scheme.onSurfaceVariant
                )
                if (plot.trimmedDays > 0) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "交易日太多（${curve.dates.size} 个）会把柱子挤成一条缝，图上只画最近 " +
                                "${plot.n} 个，前面 ${plot.trimmedDays} 天没画（读数与刻度都按画出来的这些天算）。",
                        fontSize = 10.5.sp, lineHeight = 14.sp, color = scheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(4.dp))
                ui.partial?.let {
                    Text(it, fontSize = 11.sp, lineHeight = 15.sp, color = c.negative)
                    Spacer(Modifier.height(3.dp))
                }
                curve.skipped.forEach { (name, why) ->
                    Text(
                        "「$name」没进这张图：$why",
                        fontSize = 11.sp, lineHeight = 15.sp, color = c.negative
                    )
                }
                Text(
                    "参与这张图的持仓 ${curve.usedCount} 支、${curve.dates.size} 个交易日" +
                            "（${curve.alignedFrom} ~ ${curve.lastDate}）。" +
                            "不同市场休市日不一样，日期按并集对齐、缺价的那天沿用上一根收盘价（这样的「天 × 标的」共 ${curve.carriedDays} 个）；" +
                            "若有标的那天还没有自己的第一根 K 线，整张图的起点就后移到 ${curve.alignedFrom}，" +
                            if (curve.droppedDays > 0) "前面切掉了 ${curve.droppedDays} 天，绝不拿没上市的日子凑成一个点。"
                            else "没有被切掉的日子。",
                    fontSize = 11.sp, lineHeight = 15.sp, color = scheme.onSurfaceVariant
                )
            }
        }
    }
}

/** 一个市场一张小卡（v3.7）：市场色标 + 成本 ↔ 市值的图形化对比 + 关键数字（¥ 与原币两列一个没少） */
@Composable
private fun MarketBook(g: StockMarketGroup, data: AppData, today: LocalDate) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    val s = data.settings
    val st = g.cny
    // 原币那一列用哪个币种：优先市场惯用的那个（港股 → HKD）；一笔都没按惯用币种记时退回实际用的那个
    val book = g.nativeBook ?: g.native.firstOrNull() ?: return
    val tag = book.currency.tag()
    val mixed = g.native.size > 1
    val ink = marketInk(g.market)
    CardShell(
        modifier = Modifier.padding(top = 8.dp),
        radius = 16.dp,
        padding = 12.dp,
        border = ink.copy(alpha = 0.4f)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).clip(CircleShape).background(ink))
            Spacer(Modifier.width(7.dp))
            Text(g.label, Modifier.weight(1f), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
            Text("$tag 记账", fontSize = 10.5.sp, textAlign = TextAlign.End, color = scheme.onSurfaceVariant)
            Spacer(Modifier.width(10.dp))
            Text("¥ 折人民币", fontSize = 10.5.sp, textAlign = TextAlign.End, color = scheme.onSurfaceVariant)
        }
        Text(
            "${st.count} 笔" + if (mixed) "（${g.mismatchCount} 笔币种与所属市场对不上，见下）" else "" +
                    if (st.unpricedCount > 0) " · 已取到现价 ${st.pricedCount}/${st.count} 笔" else "" +
                    if (g.fieldFallbackCount > 0) " · ${g.fieldFallbackCount} 笔按记录里选的市场归类" else "",
            fontSize = 11.sp, lineHeight = 15.sp, color = scheme.onSurfaceVariant
        )
        Spacer(Modifier.height(7.dp))
        MarketCompareBar(st.costCny, st.marketCny, st.pricedCount > 0, ink)
        Spacer(Modifier.height(5.dp))
        MarketRow("原始本金", "${wan(st.costCny)} · ${st.costCount} 笔", tag + amountNum(book.summary.costCny))
        MarketRow(
            "当前市值",
            if (st.pricedCount > 0) wan(st.marketCny) else "无现价",
            if (st.pricedCount > 0) "$tag${amountNum(book.summary.marketCny)} · ${st.pricedCount}/${st.count} 笔" else "—"
        )
        MarketRow(
            "总盈亏",
            if (st.hasPnl) "${signedPct(st.pnlPct!!)}（${signOf(st.pnlCny)}${wan(abs(st.pnlCny))}）" else "—",
            if (book.summary.hasPnl) "$tag${signOf(book.summary.pnlCny)}${amountNum(abs(book.summary.pnlCny))}" else "—",
            bold = true,
            color = gainColor(st.hasPnl && st.pnlCny >= 0, st.hasPnl)
        )
        MarketPeriodRow(g, data, today, book, tag)
        if (st.pricedWithoutCostCount > 0) {
            Spacer(Modifier.height(3.dp))
            Text(
                "有 ${st.pricedWithoutCostCount} 笔没填买入成本：市值算进上面那一行了，但盈亏比例算不了它们，补上成本就会一起计入。",
                fontSize = 11.sp, lineHeight = 15.sp, color = scheme.onSurfaceVariant
            )
        }
        if (st.hasPnl && st.valuedCount < st.count) {
            Spacer(Modifier.height(3.dp))
            Text(
                "比例只按已填成本又取到现价的 ${st.valuedCount} 笔算（本金 ${wan(st.valuedCostCny)}），其余 ${st.count - st.valuedCount} 笔不参与比例。",
                fontSize = 11.sp, lineHeight = 15.sp, color = scheme.onSurfaceVariant
            )
        }
        if (mixed) {
            // 原币那一列只加总同一币种；另一种币种的笔单独说出来，绝不悄悄按市场硬套汇率
            g.native.filter { it != book }.forEach { nb ->
                Spacer(Modifier.height(3.dp))
                Text(
                    "另有 ${nb.count} 笔按 ${nb.currency.tag()} 记账（这个市场通常用 $tag）：" +
                            "本金 ${nb.currency.tag()}${amountNum(nb.summary.costCny)}、" +
                            "市值 ${nb.currency.tag()}${amountNum(nb.summary.marketCny)}。" +
                            "折人民币按每笔自己填的币种走，没按市场硬套；请把币种核对一下。",
                    fontSize = 11.sp, lineHeight = 15.sp, color = c.negative
                )
            }
        }
        if (g.fxBroken(s)) {
            Spacer(Modifier.height(3.dp))
            Text(
                "⚠ 这个市场用到的汇率填成了 0，「¥」那一列会被折算成 0（原币那一列不受影响），" +
                        "去「配置」里把美元 / 港元汇率补上。",
                fontSize = 11.sp, lineHeight = 15.sp, color = c.negative
            )
        }
    }
}

/** 四个区间收益从「四行三列」压成一行：¥ 那一行当主角，原币退成下面 9.sp 的次要小字 */
@Composable
private fun MarketPeriodRow(g: StockMarketGroup, data: AppData, today: LocalDate, book: NativeBook, tag: String) {
    val scheme = MaterialTheme.colorScheme
    Spacer(Modifier.height(4.dp))
    Row(Modifier.fillMaxWidth()) {
        g.gains(data, today).forEach { mg ->
            val nt = mg.native.firstOrNull { it.currency == book.currency }?.total
            val l = mg.cny
            val label = if (mg.period == GainPeriod.TODAY) todayGainLabelFor(g.entries, today) else mg.period.label
            Column(Modifier.weight(1f)) {
                Text(
                    label, fontSize = 9.5.sp, lineHeight = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = scheme.onSurfaceVariant
                )
                Text(
                    if (l.counted == 0) "—" else gainText(Gain(l.amountCny, l.pct)),
                    fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold, style = moneyStyle,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (l.counted == 0) scheme.onSurfaceVariant else gainColor(l.amountCny >= 0, true)
                )
                Text(
                    (if (nt != null && nt.counted > 0) "$tag${signOf(nt.amountCny)}${amountNum(abs(nt.amountCny))}" else "原币 —") +
                            if (l.missing > 0) "\n${l.counted}/${l.counted + l.missing} 笔" else "",
                    fontSize = 9.sp, lineHeight = 11.sp, color = scheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * 卡上的图形化对比：同一条轴上摆「购入市值」和「当前市值」两条横条，
 * 第二条比第一条长 / 短的那一截就是盈亏。长度走 domain 的 [axisRatio]（和分市场那张图同一个
 * 「值 → 画布比例」映射，但这条对比条的轴**含 0**、那张图的轴不含 0，两边的长短别对着读），
 * 所以 0 元就是零宽 —— 不垫假条，也不另立一套算法。
 */
@Composable
private fun MarketCompareBar(cost: Double, market: Double, hasMarket: Boolean, ink: Color) {
    val scheme = MaterialTheme.colorScheme
    val axis = remember(cost, market) { valueAxis(listOf(cost, market)) }
    Column(Modifier.fillMaxWidth()) {
        CompareBarLine("购入", (1f - axisRatio(cost, axis).toFloat()).coerceIn(0f, 1f), ink.copy(alpha = 0.32f))
        CompareBarLine(
            "市值",
            if (hasMarket) (1f - axisRatio(market, axis).toFloat()).coerceIn(0f, 1f) else 0f,
            ink
        )
    }
}

@Composable
private fun CompareBarLine(label: String, fraction: Float, ink: Color) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(30.dp), fontSize = 10.sp, color = scheme.onSurfaceVariant)
        Box(
            Modifier.weight(1f).height(9.dp).clip(RoundedCornerShape(5.dp))
                .background(scheme.surfaceVariant.copy(alpha = 0.6f))
        ) {
            Box(
                Modifier.fillMaxWidth(fraction.coerceIn(0.001f, 1f)).fillMaxHeight()
                    .clip(RoundedCornerShape(5.dp)).background(ink)
            )
        }
    }
}

/**
 * 那些「为什么数字长这样」的说明（v3.7 收进折叠区，一条没删）：¥ / 原币两份账的来处、
 * 市场归属按什么定、各市场之和等于类目总账这条自检。默认收起时也要写出里面有什么，不做黑洞。
 */
@Composable
private fun StockCalcNotes(groups: List<StockMarketGroup>, filter: StockMarket?) {
    val scheme = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    Spacer(Modifier.height(8.dp))
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(scheme.surfaceVariant.copy(alpha = 0.5f))
            .clickable { open = !open }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(if (open) "▾" else "▸", fontSize = 11.sp, color = scheme.primary)
        Spacer(Modifier.width(6.dp))
        Text(
            if (open) "口径与归属说明" else "口径与归属说明（两份账的来处 / 市场怎么归 / 之和自检）",
            fontSize = 11.5.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium,
            color = scheme.onSurface, modifier = Modifier.weight(1f)
        )
    }
    if (!open) return
    Spacer(Modifier.height(7.dp))
    Text(
        "人民币、港币、美元不再混在一个数里。「¥」那一列折人民币（口径同上面对外总账），" +
                "「原币」那一列按这几笔自己填的币种记，两个数同出一处，各市场加起来就是上面那份合计。",
        fontSize = 11.sp, lineHeight = 15.sp, color = scheme.onSurfaceVariant
    )
    Spacer(Modifier.height(4.dp))
    Text(
        "上面那张主图全部折人民币（原币那两份账只在各市场小卡上）：横轴是交易日，" +
                "一条水平成本线 + 一条逐日的市值线 + 每天一根从 0 起量的盈亏柱，钱轴含 0（左列刻度）。" +
                "它吃的是「按当前持仓回溯」那份 K 线账，只算进得了这条线的几支；" +
                "下面每个市场小卡上的「总盈亏」走的是 `stockSummary` 那份「既填了成本又取到现价」的实时账，" +
                "两份口径各说各的，末点数值对不上是应该的（图下面写了差在哪）。",
        fontSize = 11.sp, lineHeight = 15.sp, color = scheme.onSurfaceVariant
    )
    Spacer(Modifier.height(4.dp))
    Text(
        "归属看代码：代码解析得出来（600519 / 00700 / AAPL）就按代码算，" +
                "写成 000700 这种 6 位补零的港股按记录里选的市场消歧义；代码空着或认不出来才退回记录里选的「市场」。" +
                "盈亏比例仍然只按已填成本又取到现价的那几笔算，没填成本的持仓计入市值但不参与比例（v2.8 口径）。",
        fontSize = 11.sp, lineHeight = 15.sp, color = scheme.onSurfaceVariant
    )
    if (filter == null && groups.size > 1) {
        Spacer(Modifier.height(4.dp))
        Text(
            "「${groups.size} 个市场合计」那一行应当与上面的类目总账逐项相等" +
                    "（各市场是同一条记录划分出来的，不会多数也不会少算）；上面主图里那条成本线用的本金，" +
                            "筛到「全部」时就是这一行的那个数。",
            fontSize = 11.sp, lineHeight = 15.sp, color = scheme.onSurfaceVariant
        )
    }
}

/**
 * 图例的一格：**形状和图里真正画的东西一致** —— 市值线与成本线各画一条横线（颜色不同：青 / 暖橙），
 * 盈亏画成一小块柱。上一版全用圆点，图例和图对不上号（横线图例配圆点 = 用户不知道哪条是线）。
 * v3.9 那张分槽图删掉之后 `dashed` 那个选项没人用了（成本线改成实线），一并删掉。
 */
@Composable
private fun LegendMark(ink: Color, text: String, bar: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 5.dp)) {
        Canvas(Modifier.width(if (bar) 9.dp else 13.dp).height(if (bar) 9.dp else 5.dp)) {
            if (bar) drawRoundRect(ink, Offset(0f, 1.2f), Size(size.width, size.height - 2.4f), CornerRadius(2f))
            else drawLine(ink, Offset(0f, size.height / 2f), Offset(size.width, size.height / 2f), 2.6f)
        }
        Spacer(Modifier.width(3.dp))
        Text(text, fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ChartWaiting(text: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(9.dp))
        Text(text, fontSize = 11.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ChartFailed(text: String, onRetry: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text("取历史行情失败", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = scheme.error)
        Spacer(Modifier.height(3.dp))
        Text(text, fontSize = 11.sp, lineHeight = 15.sp, color = scheme.onSurfaceVariant)
        Spacer(Modifier.height(2.dp))
        LinkText("↻ 重新取", onClick = onRetry)
    }
}

@Composable
private fun ChartEmpty(text: String) {
    Text(
        text, fontSize = 11.sp, lineHeight = 15.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)
    )
}

/** 三个市场的固定色标：只影响观感，不参与任何计算（A股青、港股橙、美股紫，都取自 AppColors） */
@Composable
private fun marketInk(m: StockMarket): Color = when (m) {
    StockMarket.A_SHARE -> appColors.heroTop
    StockMarket.HK_SHARE -> appColors.accentBottom
    StockMarket.US_SHARE -> appColors.kid
}

/**
 * [PnlRole] → 颜色。判据仍然只有 [gainColor] 那一个出口（0 算红），
 * 图表不许自己再定一套红涨绿跌，否则同一天会出现两个颜色。
 */
@Composable
private fun roleColor(role: PnlRole, fallback: Color): Color = when (role) {
    PnlRole.UP -> gainColor(true, true)
    PnlRole.DOWN -> gainColor(false, true)
    PnlRole.NONE -> fallback
}

/**
 * 图左边那一列刻度的宽度：刻度排在画布外，画布里只放图形（和走势页同一个做法）。
 * v4.0 从 34dp 放宽到 46dp —— 刻度改成固定三位小数后，「999.999万」在 8.5sp 下要 39dp 左右，
 * 再算上右边那 4dp 内边距，34dp 会把刻度挤成「999.99…」，等于把数藏起来。
 */
private val ChartAxisWidth = 46.dp
/** 画布上下各留这一点空地：最靠边的横线 / 柱子 / 曲线不会贴边，刻度文字也永远落在同一个带内 */
private val PlotPad = 7.dp
// v3.9 只剩一张图：横轴是时间的那张（成本线 + 每日市值线 + 每日盈亏柱），旧的 BarPlotHeight /
// CurvePlotHeight 随那两张图一起删了。比 v3.7 的曲线高一些，因为 0 以下还要留给负的盈亏柱
private val TimelinePlotHeight = 148.dp

/** 分市场那一块的三列行：说明 / ¥ / 原币。三列都靠折行不截断，360dp 窄屏也不会裁掉数字 */
@Composable
private fun MarketRow(label: String, cny: String, native: String, bold: Boolean = false, color: Color = Color.Unspecified) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
        Text(
            label, Modifier.weight(1.05f), fontSize = 12.sp, lineHeight = 16.sp,
            fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
            color = scheme.onSurfaceVariant
        )
        Text(
            cny, Modifier.weight(1.15f), fontSize = if (bold) 13.sp else 12.sp, lineHeight = 16.sp,
            fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Medium,
            textAlign = TextAlign.End,
            color = if (color == Color.Unspecified) scheme.onSurface else color,
            style = moneyStyle
        )
        Text(
            native, Modifier.weight(1.15f), fontSize = 12.sp, lineHeight = 16.sp, textAlign = TextAlign.End,
            color = if (color == Color.Unspecified) scheme.onSurfaceVariant else color,
            style = moneyStyle
        )
    }
}

/** 红涨绿跌（沿用类目总账与 GainsPanel 那两个色值）；算不出来时用正文色 */
@Composable
private fun gainColor(up: Boolean, has: Boolean): Color {
    val c = appColors
    return when {
        !has -> MaterialTheme.colorScheme.onSurfaceVariant
        up -> Color(0xFFD0483C)
        else -> c.positive
    }
}

private fun signOf(v: Double): String = if (v >= 0) "+" else "-"

/** 类目级「今日 / 本周 / 本月 / 本年收益」，按最新现价与基准实时算 */
@Composable
private fun GainsPanel(entries: List<AssetEntry>, data: AppData, byMarket: Boolean) {
    val c = appColors
    val today = java.time.LocalDate.now()
    Spacer(Modifier.height(10.dp))
    HorizontalDivider(color = c.grid, thickness = 0.7.dp)
    Spacer(Modifier.height(6.dp))
    Text("收益 · 实时计算", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    GainPeriod.values().forEach { p ->
        val t = periodTotal(entries, p, data, today)
        val label = (if (p == GainPeriod.TODAY) todayGainLabelFor(entries, today) else p.label) +
                if (t.missing > 0) "（${t.counted}/${t.counted + t.missing} 笔可算）" else ""
        KeyRow(
            label,
            if (t.counted == 0) "—" else gainText(Gain(t.amountCny, t.pct)),
            bold = p == GainPeriod.TODAY,
            color = when {
                t.counted == 0 -> MaterialTheme.colorScheme.onSurfaceVariant
                t.amountCny >= 0 -> Color(0xFFD0483C)
                else -> c.positive
            }
        )
    }
    Spacer(Modifier.height(4.dp))
    if (byMarket) {
        val stamp = entries.mapNotNull { data.baselineOf(it)?.updatedAt }.maxOrNull()
        Text(
            "今日比昨收，本周比上周最后一个交易日收盘，本月比上月末，本年比去年年末（行情软件的 YTD 口径）；" +
                    "外币按配置汇率折人民币。停在股票类目时每 60 秒自动刷新一次。" +
                    (if (stamp != null) "基准取自 $stamp。" else "还没取到周 / 月 / 年基准，点上面的刷新按钮。"),
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    } else {
        // v3.5：填了存入日期的那些笔，计提天数已经换成真实持有天数，这里要说明白
        val dated = entries.count { !it.gainsByMarketValue() && it.startDateOrNull() != null }
        Text(
            "按每笔钱自己的年利率和「本期真正持有的天数」计提（单利 / 复利跟着计息方式），" +
                    "「不计息」的活期恒为 0；这是利息口径，不是净值涨跌。" +
                    if (dated > 0) "已填存入日期的 $dated 笔按存入日之后的天数计提，区间里存入之前那几天不算利息。"
                    else "还没填存入日期，按「这个区间已经过了几天」整段计提（v3.4 口径）；点「编辑」补上存入日期，刚买的那几天就不会被算成一整个月的收益。",
            fontSize = 11.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * 刷新现价（含昨收）并按需补周 / 月 / 年基准价。
 * 基准只在「还没有」或「跨了周 / 月 / 年」时才去取历史行情，盘中不重复拉 K 线。
 */
private suspend fun refreshPricesAndBaselines(repo: Repo, holdings: List<AssetEntry>): String {
    if (holdings.isEmpty()) return "还没有填股票代码，先在每条记录里填代码"
    // 带上每条持仓标的的市场：港股写成 000700 时才不会被当成深A 的另一只股票
    val res = Quotes.fetchAll(
        holdings.map { it.code },
        holdings.associate { it.code.trim() to it.market }
    )
    var ok = 0
    var fxSwitch = 0
    var fail: String? = null
    val good = mutableListOf<Quote>()
    holdings.forEach { e ->
        val fetched = res[e.code.trim()]?.getOrNull()
        val conflict = fetched?.let { marketConflictNote(e.market, e.name, it) }
        val q = if (conflict != null) null else fetched
        if (conflict != null) {
            fail = fail ?: conflict
        } else if (q != null) {
            ok++
            good += q
            if (q.board.currency() != e.currency && e.amount > 0) fxSwitch++
            repo.setEntry(e.id) {
                // 只更新现价 / 昨收：币种是「买入成本用什么钱记的」，
                // 批量刷新时替用户改掉它，等于把成本按另一个汇率重算一遍。
                if (it.pricePerShare == q.price && it.prevClose == q.prevClose && it.priceTime == q.time) it
                else it.copy(
                    pricePerShare = q.price,
                    prevClose = q.prevClose,
                    priceTime = q.time,
                    market = q.board.market
                )
            }
        } else {
            fail = fail ?: res[e.code.trim()]?.exceptionOrNull()?.message
        }
    }

    val today = java.time.LocalDate.now()
    val stale = good.filter { q ->
        val key = klineKey(q)
        val b = repo.data.baselines.firstOrNull { it.key == key }
        b == null || b.weekKey != weekKeyOf(today) || b.monthKey != monthKeyOf(today) || b.yearKey != yearKeyOf(today)
    }
    var baseOk = 0
    var baseFail: String? = null
    if (stale.isNotEmpty()) {
        val stamp = java.time.LocalDateTime.now().toString().replace('T', ' ').take(16)
        val bars = Quotes.fetchDailyBars(stale)
        val made = mutableListOf<PriceBaseline>()
        stale.forEach { q ->
            val key = klineKey(q)
            val list = bars[key]?.getOrNull()
            if (list != null) {
                baseOk++
                made += baselineFrom(key, list, today, stamp)
            } else {
                baseFail = baseFail ?: bars[key]?.exceptionOrNull()?.message
            }
        }
        repo.putBaselines(made)
    }

    val head = when {
        ok == holdings.size -> "已更新 $ok 笔现价 ✅"
        ok > 0 -> "已更新 $ok 笔，${holdings.size - ok} 笔失败：$fail"
        else -> "一笔都没更新：$fail"
    }
    val basePart = when {
        stale.isEmpty() -> ""
        baseOk == stale.size -> "　收益基准已更新 $baseOk 只"
        baseOk > 0 -> "　收益基准更新 $baseOk 只，${stale.size - baseOk} 只失败：$baseFail"
        else -> "　收益基准没取到：$baseFail"
    }
    val fxPart = if (fxSwitch > 0)
        "　⚠ $fxSwitch 笔的记录币种和行情计价币种不一致，已保留你原来的币种，请进「编辑」自行核对" else ""
    return head + basePart + fxPart
}

private fun StockMarket.label(): String = when (this) {
    StockMarket.A_SHARE -> "A股"
    StockMarket.HK_SHARE -> "港股"
    StockMarket.US_SHARE -> "美股"
}

private fun Currency.tag(): String = when (this) {
    Currency.CNY -> "¥"
    Currency.USD -> "\$"
    Currency.HKD -> "HK\$"
}

private fun Board.currency(): Currency = when (currencyCode) {
    "USD" -> Currency.USD
    "HKD" -> Currency.HKD
    else -> Currency.CNY
}

/** 行情币种和记录原来的币种不一样、又已经填过买入成本时，提醒用户核对成本币种 */
private fun fxSwitchHint(q: Quote, e: AssetEntry): String? =
    if (q.board.currency() != e.currency && e.amount > 0)
        "⚠ 计价币种从 ${e.currency.tag()} 改为 ${q.board.currency().tag()}（行情源的报价币种），" +
                "你填的买入成本 ${amountNum(e.amount)} 如果是人民币请换算后再保存，否则盈亏百分比会算错。"
    else null

@Composable
private fun EntryDialog(
    category: Category,
    data: AppData,
    initial: AssetEntry?,
    settings: Settings,
    cashBalanceCny: Double,
    onDismiss: () -> Unit,
    onSave: (AssetEntry) -> Unit
) {
    val c = appColors
    val isNew = initial == null
    var d by remember {
        mutableStateOf(
            initial ?: AssetEntry(
                categoryId = category.id,
                name = "",
                interestMode = if (category.isBank) InterestMode.SIMPLE else InterestMode.COMPOUND,
                years = if (category.isBank) 3.0 else 1.0
            )
        )
    }
    var quote by remember { mutableStateOf<Quote?>(null) }
    var queryMsg by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var querying by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val ticker = parseTicker(d.code, d.market)
    val mv = d.shares * d.pricePerShare
    // 资金来源只在新增股票 / 理财时选；选活期就要够付买入成本
    val canPickSource = category.isStock || category.id == Builtins.ALIPAY
    val buyCostCny = d.costCny(settings)
    val shortfall = if (isNew && canPickSource && d.fundSource == FundSource.CASH)
        buyCostCny - cashBalanceCny else 0.0
    // v3.5：存入 / 买入日期。非法写法或填了个未来的日子，直接拦下来不给保存 ——
    // 那种日期要么解析不出（退回 v3.4 整段计提），要么会让持有天数为负，都不该落进库里
    val today = remember { java.time.LocalDate.now() }
    val dateErr = startDateProblem(d.startDate, today)

    // 输入代码后停一下自动查价；改现价不会重新触发
    LaunchedEffect(d.code, d.market) {
        quote = null
        queryMsg = null
        notice = null
        val raw = d.code.trim()
        if (raw.isEmpty()) return@LaunchedEffect
        if (ticker == null) {
            queryMsg = "代码格式没认出来（示例：600519、688111、00700、AAPL）"
            return@LaunchedEffect
        }
        querying = true
        delay(450)
        val res = Quotes.fetch(raw, d.market)
        querying = false
        res.onSuccess { q ->
            quote = q
            queryMsg = "已取 ${q.name} · ${q.time}"
            notice = fxSwitchHint(q, d)
            d = d.copy(
                pricePerShare = q.price,
                prevClose = q.prevClose,
                priceTime = q.time,
                currency = q.board.currency(),
                market = q.board.market,
                name = d.name.ifBlank { q.name }
            )
        }
        res.onFailure { e -> queryMsg = e.message ?: "查询失败" }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (isNew) "添加到「${category.label}」" else "编辑「${category.label}」")
        },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            ) {
                TextFieldRow(d.name, { d = d.copy(name = it) }, "名称（如：招行定期存单 / 贵州茅台）")
                Spacer(Modifier.height(8.dp))

                if (category.isBank) {
                    TextFieldRow(d.bankName, { d = d.copy(bankName = it) }, "银行")
                    Spacer(Modifier.height(8.dp))
                }

                if (category.isStock) {
                    Row {
                        StockMarket.values().forEach { m ->
                            Chip(m.label(), d.market == m) {
                                d = d.copy(
                                    market = m,
                                    currency = when (m) {
                                        StockMarket.US_SHARE -> Currency.USD
                                        StockMarket.HK_SHARE -> Currency.HKD
                                        else -> Currency.CNY
                                    }
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    TextFieldRow(
                        d.code,
                        { d = d.copy(code = it) },
                        "股票代码（自动查最新价）",
                        supporting = when {
                            d.code.isBlank() -> "600519 沪A · 688111 科创板 · 300750 创业板 · 00700 港股 · AAPL 美股，也可写 sh600519 / 00700.HK / HK:00700 / AAPL.US"
                            ticker != null -> "识别为 ${ticker.board.label} · ${ticker.key} · 计价 ${ticker.board.currencyCode}"
                            else -> queryMsg
                        }
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (querying) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("正在查询最新价…", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else quote?.let { q ->
                            val chgColor = if (q.up) Color(0xFFD0483C) else c.positive
                            Pill(q.name, c.grid, MaterialTheme.colorScheme.onSurface)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "${q.moneyUnit}${q.priceText}",
                                fontSize = 15.sp, fontWeight = FontWeight.Bold, style = moneyStyle
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                signedPct(q.changePct),
                                fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = chgColor, style = moneyStyle
                            )
                        } ?: Text(
                            queryMsg ?: "填代码后自动联网查询；查不到可手动填现价",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.weight(1f))
                        if (!querying && d.code.isNotBlank()) {
                            LinkText("重查", onClick = {
                                scope.launch {
                                    querying = true
                                    val res = Quotes.fetch(d.code, d.market)
                                    querying = false
                                    res.onSuccess { q ->
                                        quote = q
                                        queryMsg = "已取 ${q.name} · ${q.time}"
                                        notice = fxSwitchHint(q, d)
                                        d = d.copy(
                                            pricePerShare = q.price, prevClose = q.prevClose, priceTime = q.time,
                                            currency = q.board.currency(), market = q.board.market
                                        )
                                    }
                                    res.onFailure { e -> queryMsg = e.message ?: "查询失败" }
                                }
                            })
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NumField(d.shares, { d = d.copy(shares = it) }, "股数", modifier = Modifier.weight(1f))
                        NumField(
                            d.pricePerShare, { d = d.copy(pricePerShare = it) }, "现价（可手动改）",
                            d.currency.tag(), modifier = Modifier.weight(1f)
                        )
                    }
                    // 每股成本 ↔ 买入总成本：两栏联动，避免把每股价填成总成本
                    val costPerShare = if (d.shares > 0) d.amount / d.shares else 0.0
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NumField(
                            costPerShare,
                            { v -> if (d.shares > 0) d = d.copy(amount = v * d.shares) },
                            if (d.shares > 0) "每股买入成本" else "每股成本（先填股数）",
                            d.currency.tag(), modifier = Modifier.weight(1f)
                        )
                        NumField(
                            d.amount, { v -> d = d.copy(amount = v) }, "买入总成本",
                            d.currency.tag(), modifier = Modifier.weight(1f),
                            supporting = "总成本 = 股数 × 每股成本，手续费算在总成本里"
                        )
                    }
                    if (mv > 0) {
                        val pnl = d.pnlPct()
                        val delta = d.pnlAmount()
                        Text(
                            "市值 = 股数 × 现价 = ${amountNum(mv)} ${d.currency.tag()} ≈ ${wan(mv * fxOf(d.currency, settings))}" +
                                    (if (pnl != null && delta != null)
                                        " · 盈亏 ${signedPct(pnl)}（${if (delta >= 0) "+" else "−"}${yuan(abs(delta))} ${d.currency.tag()}）"
                                    else ""),
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, style = moneyStyle
                        )
                    }
                    if (d.costLooksLikePerShare()) {
                        Text(
                            "⚠ 现在的总成本 ${displayNum(d.amount)} 除以 ${sharesText(d.shares)} 股 = 每股 ${unitPriceText(d.amount / d.shares, ticker?.board, d.market)}，" +
                                    "和现价 ${unitPriceText(d.pricePerShare, ticker?.board, d.market)} 完全不是一个量级，多半是填串了。",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.error
                        )
                        LinkText(
                            "把 ${displayNum(d.amount)} 当成每股成本 → 总成本换算为 ${displayNum(d.amount * d.shares)} ${d.currency.tag()}",
                            onClick = { d = d.copy(amount = d.amount * d.shares) }
                        )
                    }
                    notice?.let {
                        Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                    }
                    if (d.priceTime.isNotBlank()) {
                        Text("现价时间 ${d.priceTime}", fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    Row {
                        Currency.values().forEach { cur ->
                            Chip(cur.name2(), d.currency == cur) { d = d.copy(currency = cur) }
                        }
                    }
                    NumField(
                        d.amount, { d = d.copy(amount = it) },
                        "金额 / 本金",
                        suffix = "${d.currency.tag()} × ${fxOf(d.currency, settings)}"
                    )
                    if (d.currency != Currency.CNY) {
                        Text(
                            "折合人民币 ${wan(d.amount * fxOf(d.currency, settings))}",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, style = moneyStyle
                        )
                    }
                    // v4.2：编辑里也能看到「最新的本金 + 收益」，不再只有原始本金一个数
                    if (!isNew && (d.accruesMonthly() || d.hasDeductionsOn(data, today, today))) {
                        val label = if (d.annualRate > 0.0 && d.interestMode != InterestMode.NONE) "当前本息" else "当前余额"
                        Text(
                            "$label ≈ ${wan(d.currentValueCnyDeducted(data, today, today))}" +
                                    "（本金 ${wan(d.costCny(settings))} + 收益 / 已发生新增）",
                            fontSize = 12.sp, lineHeight = 17.sp,
                            color = MaterialTheme.colorScheme.primary, style = moneyStyle
                        )
                    }
                    if (d.lots.isNotEmpty()) {
                        Text(
                            "总本金含 ${d.lots.size} 笔加仓，每笔按自己的起息日计息；改这里的总数不会改各笔的起息日。",
                            fontSize = 11.sp, lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))

                if (canPickSource) {
                    Text("这笔钱从哪里来", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (isNew) {
                        Row(Modifier.padding(top = 4.dp).horizontalScroll(rememberScrollState())) {
                            FundSource.values().forEach { f ->
                                Chip(f.label(), d.fundSource == f) { d = d.copy(fundSource = f) }
                            }
                        }
                        Text(d.fundSource.hint(), fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (d.fundSource == FundSource.CASH) {
                            Text(
                                "活期可用 ${wan(cashBalanceCny)}（折人民币）· 这笔要花 ${wan(buyCostCny)}" +
                                        (if (shortfall > 0.0) "，还差 ${wan(shortfall)}，先把钱记进活期或换个来源"
                                        else "，买完活期还剩 ${wan(cashBalanceCny - buyCostCny)}"),
                                fontSize = 11.sp, style = moneyStyle,
                                color = if (shortfall > 0.0) MaterialTheme.colorScheme.error else c.positive
                            )
                        }
                    } else {
                        Text(
                            "资金来源：${d.fundSource.label()}（新增时选定，编辑不再搬钱）",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumField(d.annualRate, { d = d.copy(annualRate = it) }, "年利率/预期年化", "％", modifier = Modifier.weight(1f))
                    NumField(d.years, { d = d.copy(years = it) }, "期限", "年", modifier = Modifier.weight(1f))
                }
                Text(
                    "年利率和期限只用来估这笔钱到期时的本息，不参与躺平推演 —— 推演统一用配置里的年化收益。",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))

                // ===== v3.5 存入 / 买入日期 =====
                TextFieldRow(
                    d.startDate,
                    { v -> d = d.copy(startDate = v) },
                    if (category.isStock) "买入日期（可选，如 2026-11-20，写 2026/11/20 也认）" else "存入 / 买入日期（可选，如 2026-11-20，写 2026/11/20 也认）",
                    supporting = when {
                        dateErr != null -> "⚠ $dateErr"
                        d.startDate.isBlank() && category.isStock ->
                            "股票的收益一直按「现价 vs 行情基准」算，这里填了只作买入记录备查"
                        d.startDate.isBlank() -> "不填就按「区间已经过了几天」整段计提（旧版口径）"
                        else -> null
                    }
                )
                Row(Modifier.padding(top = 4.dp).horizontalScroll(rememberScrollState())) {
                    Chip("今天", d.startDate == today.toString()) {
                        d = d.copy(startDate = today.toString())
                    }
                    Chip("昨天", d.startDate == today.minusDays(1).toString()) {
                        d = d.copy(startDate = today.minusDays(1).toString())
                    }
                    Chip("清空", d.startDate.isBlank()) { d = d.copy(startDate = "") }
                }
                d.startDateOrNull()?.let { st ->
                    val held = heldDaysSince(st, today)
                    if (category.isStock) {
                        Text(
                            "买入 $st · 已持有 $held 天（只作记录，不影响市值收益）",
                            fontSize = 11.sp, lineHeight = 15.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        val monthDays = accruedDaysIn(GainPeriod.MONTH, today, st)
                        val yearDays = accruedDaysIn(GainPeriod.YEAR, today, st)
                        val due = d.maturityDate()
                        val left = d.daysToMaturity(today)
                        val dueText = when {
                            due == null -> " · 填上「期限」才能推算到期日"
                            left != null && left <= 0L -> " · 已于 $due 到期"
                            else -> " · $due 到期（还剩 $left 天）"
                        }
                        Text(
                            "本月按实际持有 $monthDays 天计提、本年 $yearDays 天$dueText",
                            fontSize = 12.sp, lineHeight = 17.sp,
                            color = MaterialTheme.colorScheme.primary, style = moneyStyle
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                NumField(
                    d.monthlyAdd, { d = d.copy(monthlyAdd = it) }, "每月自动新增",
                    "${d.currency.tag()}/月"
                )
                Text(
                    "每月新增会按月复利滚进本息，并计入首页的「每月新增合计」与躺平达标时间。",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!category.isStock) {
                    Text("计息方式", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.padding(top = 4.dp)) {
                        Chip("单利（定期存款）", d.interestMode == InterestMode.SIMPLE) {
                            d = d.copy(interestMode = InterestMode.SIMPLE)
                        }
                        Chip("复利（滚动理财）", d.interestMode == InterestMode.COMPOUND) {
                            d = d.copy(interestMode = InterestMode.COMPOUND)
                        }
                        Chip("不计息", d.interestMode == InterestMode.NONE) {
                            d = d.copy(interestMode = InterestMode.NONE)
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }

                // ===== v4.2：加仓记录（可查看 / 撤销）=====
                if (d.lots.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text("加仓记录（${d.lots.size} 笔）", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    d.lots.forEach { lot ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                if (category.isStock)
                                    "${lot.date} · ${sharesText(lot.shares)} 股 × ${unitPriceText(lot.price, ticker?.board, d.market)} ${d.currency.tag()}"
                                else "${lot.date} 起息 · +${amountNum(lot.amount)} ${d.currency.tag()}",
                                Modifier.weight(1f), fontSize = 12.sp, style = moneyStyle
                            )
                            LinkText("撤销", onClick = { d = d.withoutLot(lot.id) }, color = MaterialTheme.colorScheme.error)
                        }
                    }
                    Text(
                        "撤销一笔会把它从总本金 / 总股数里减掉，点「更新」保存后生效。",
                        fontSize = 11.sp, lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (d.years > 0 && (d.annualRate > 0 || d.monthlyAdd > 0)) {
                    // v3.5：填了存入日期，标题给真实到期日，本金与每月新增都只滚「今天 → 到期日」剩下的那截
                    val due = d.maturityDate()
                    val left = d.daysToMaturity(today)
                    val matured = due != null && left != null && left <= 0L
                    val body = "≈ ${wan(data.maturityCnyDeducted(d, today))}"
                    val head = when {
                        due == null -> "${yearsText(d.years)} 年后，本息合计"
                        matured -> "已于 $due 到期，本息合计"
                        else -> "$due 到期（还剩 $left 天），本息合计"
                    }
                    val periods = Math.round(d.monthsToMaturity(today)).toInt()
                    Text(
                        if (matured) head + body +
                                (if (d.monthlyAdd > 0) "（每月新增已随到期停投）" else "")
                        else head + body + "（现在 ${wan(d.currentValueCnyDeducted(data, today, today))}" +
                                (if (d.monthlyAdd > 0) "，含每月新增 ${amountNum(d.monthlyAdd)} × $periods 期" else "") + "）",
                        fontSize = 12.sp, lineHeight = 17.sp, color = c.positive, style = moneyStyle
                    )
                }

                Spacer(Modifier.height(6.dp))
                TextFieldRow(d.note, { d = d.copy(note = it) }, "备注（可选）")
            }
        },
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 24.dp, bottomEnd = 24.dp),
        confirmButton = {
            TextButton(
                enabled = shortfall <= 0.0 && dateErr == null,
                onClick = {
                    val name = if (d.name.isBlank()) (quote?.name ?: d.bankName.ifBlank { category.label }) else d.name
                    // 存进去统一成 yyyy-MM-dd，免得同一条记录里一会儿 2026/1/5 一会儿 2026-01-05
                    onSave(d.copy(name = name, startDate = d.startDateOrNull()?.toString() ?: ""))
                }
            ) { Text(if (isNew) "保存" else "更新", fontWeight = FontWeight.Bold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

private fun fxOf(cur: Currency, s: Settings): Double = when (cur) {
    Currency.CNY -> 1.0
    Currency.USD -> s.usdToCny
    Currency.HKD -> s.hkdToCny
}

private fun Currency.name2(): String = when (this) {
    Currency.CNY -> "人民币 CNY"
    Currency.USD -> "美元 USD"
    Currency.HKD -> "港元 HKD"
}
