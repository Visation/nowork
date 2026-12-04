package com.qoder.tangping.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.StockMarket
import com.qoder.tangping.domain.Board
import com.qoder.tangping.domain.Candle
import com.qoder.tangping.domain.MinuteAxis
import com.qoder.tangping.domain.MinuteCache
import com.qoder.tangping.domain.MinutePoint
import com.qoder.tangping.domain.MinuteSeries
import com.qoder.tangping.domain.NoMinuteDataException
import com.qoder.tangping.domain.Quotes
import com.qoder.tangping.domain.Quote
import com.qoder.tangping.domain.Ticker
import com.qoder.tangping.domain.TrendCache
import com.qoder.tangping.domain.TrendMode
import com.qoder.tangping.domain.TrendRange
import com.qoder.tangping.domain.actualRangeText
import com.qoder.tangping.domain.axisDates
import com.qoder.tangping.domain.barChange
import com.qoder.tangping.domain.candleIsRising
import com.qoder.tangping.domain.extremes
import com.qoder.tangping.domain.indexForX
import com.qoder.tangping.domain.isRising
import com.qoder.tangping.domain.maAligned
import com.qoder.tangping.domain.minuteAxis
import com.qoder.tangping.domain.minuteAxisLabels
import com.qoder.tangping.domain.minuteAxisPcts
import com.qoder.tangping.domain.minuteAverage
import com.qoder.tangping.domain.minuteBaseline
import com.qoder.tangping.domain.minuteBarIsRising
import com.qoder.tangping.domain.minuteBreaks
import com.qoder.tangping.domain.minuteCells
import com.qoder.tangping.domain.minuteChange
import com.qoder.tangping.domain.minuteCountText
import com.qoder.tangping.domain.minuteSessionNote
import com.qoder.tangping.domain.minuteVolumeUnit
import com.qoder.tangping.domain.minuteVolumeUnitNote
import com.qoder.tangping.domain.minuteVolumes
import com.qoder.tangping.domain.ohlcCells
import com.qoder.tangping.domain.parseTicker
import com.qoder.tangping.domain.peakIndices
import com.qoder.tangping.domain.priceBounds
import com.qoder.tangping.domain.publicPrice
import com.qoder.tangping.domain.rangeChangePct
import com.qoder.tangping.domain.sessionZoneNote
import com.qoder.tangping.domain.sliceCandles
import com.qoder.tangping.domain.slotCenterX
import com.qoder.tangping.domain.slotWidth
import com.qoder.tangping.domain.volumeFraction
import com.qoder.tangping.domain.volumeText
import com.qoder.tangping.domain.volumeUnit
import com.qoder.tangping.domain.yFor
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 股价走势页（v3.1 起有日曲线 / K 线，v3.2 起默认落在**当日分时**）：
 * 股票持仓卡片上的「📈 走势」打开这里，三种画法都是真数据真绘制。
 *
 * 三条规矩写在代码里而不是注释里：
 * 1. **没取到数据就一句中文说明 + 「↻ 重新取」**，绝不画一条占位曲线，也绝不用假数据凑图；
 * 2. 这一页只出现**公开行情**（价格、涨跌幅、成交量），完全不读这条持仓的成本 / 市值，
 *    所以「隐藏金额」开没开都不会在这里泄露个人账户金额（见 [Privacy]）；
 * 3. 坐标换算全部走 `domain/Trend.kt` 里的纯函数，那些函数有 JVM 单测 —— 沙箱没有模拟器也没有
 *    /dev/kvm，真机上没人眼看过这张图，所以除零、越界、单根、一字板这些边界只能靠单测和逐行核对锁住。
 */

/** 价格刻度的列宽：按「1489.09」这种最长的刻度给，不折行也不压到图上 */
private val TrendAxisWidth = 56.dp

/**
 * 分时图右边的涨跌幅刻度列宽。
 * v4.0 从 46dp 放宽到 58dp：刻度跟着 [signedPct] 改成固定三位（「+20.000%」在 10sp 下约 45dp），
 * 再扣掉左边那 6dp 内边距，46dp 会把刻度压成「+20.00…」；360dp 窄屏上主图还剩约 190dp，够用。
 */
private val TrendPctAxisWidth = 58.dp

/** 画布上下留白，和刻度文字的偏移共用同一个值，网格线才和数字对得齐 */
private val TrendPlotPad = 6.dp
private val TrendPriceHeight = 232.dp
private val TrendVolumeHeight = 62.dp

/** 价格折线用蓝灰：红 / 绿在本 App 里是涨跌语义，曲线本身不该被读成涨跌；暗色下换亮一档 */
private val LineInkLight = Color(0xFF3C6FA8)
private val LineInkDark = Color(0xFF8FBEDC)

/** 分时均价线：和 K 线的 MA5 同一条橙，一眼就知道那是「另一条参考线」而不是价格本身 */
private val AvgInkLight = Color(0xFFE07B39)
private val AvgInkDark = Color(0xFFF0A668)

/** 走势页状态：行情快照 + 日 K 线，两步都能独立失败并给出中文原因 */
private data class TrendUi(
    val loading: Boolean = false,
    val quote: Quote? = null,
    val bars: List<Candle> = emptyList(),
    val error: String? = null
)

/**
 * 当日分时的状态（v3.2）：和日线那条链路**各自独立**，谁失败都不挡着另一个 ——
 * 分时接口挂了不能让用户看不了历史，800 根日线取不到也不该挡住「今天到底涨没涨」。
 * [noData] 把「这个标的就是没有分时」（美股走了错端点、退市、非交易日）和「网络不通」分开，
 * 界面上是两句完全不同的话。
 */
private data class MinuteUi(
    val loading: Boolean = false,
    val series: MinuteSeries? = null,
    val error: String? = null,
    val noData: Boolean = false
)

/**
 * 股票卡片上的走势入口。
 * 放在卡片底部那一行操作里 —— 那一段本来就在 `Column.clickable(onEdit)` 外面，
 * 所以点它只会打开走势页，不会顺手把编辑弹窗一起弹出来。
 */
@Composable
fun TrendEntryButton(hasCode: Boolean, onClick: () -> Unit) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.95f else 1f, tween(130), label = "trendBtn")
    val shape = RoundedCornerShape(50)
    Box(
        Modifier.graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(Brush.verticalGradient(listOf(c.badgeBg, scheme.surface)))
            .border(1.dp, if (hasCode) c.heroTop.copy(alpha = 0.55f) else c.divider, shape)
            .clickable(
                interactionSource = source, indication = LocalIndication.current,
                onClick = onClick
            )
            .semantics { contentDescription = if (hasCode) "查看这只股票的走势" else "查看走势（还没填代码）" }
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            if (hasCode) "📈 走势" else "📈 看走势",
            fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold,
            color = if (hasCode) scheme.primary else scheme.onSurfaceVariant
        )
    }
}

/** 走势页：整屏面板。左上角「← 关闭」、系统返回键、点外部区域都能关掉 */
@Composable
fun TrendDialog(entry: AssetEntry, onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val code = entry.code.trim()
    val market = entry.market
    val ticker = remember(code, market) { parseTicker(code, market) }
    val today = remember { LocalDate.now() }

    var ui by remember(code, market) { mutableStateOf(TrendUi()) }
    var minute by remember(code, market) { mutableStateOf(MinuteUi()) }
    var nonce by remember { mutableStateOf(0) }
    // v3.2：打开走势页默认落在「分时」——用户要看的当日走势，不该要点一下才出来
    var mode by remember { mutableStateOf(TrendMode.MINUTE) }
    var range by remember { mutableStateOf(TrendRange.THREE_MONTH) }
    var showMa5 by remember { mutableStateOf(true) }
    var showMa20 by remember { mutableStateOf(true) }
    var showVolume by remember { mutableStateOf(true) }
    var showAvg by remember { mutableStateOf(true) }
    // -1 = 手指没按在图上：这时读数和末点标记都指向最新一根
    var hover by remember(code, market) { mutableStateOf(-1) }
    var minuteHover by remember(code, market) { mutableStateOf(-1) }

    LaunchedEffect(code, market, nonce) {
        val tk = ticker
        if (code.isEmpty() || tk == null) {
            ui = TrendUi(
                error = "这笔记录还没有能识别的股票代码（示例：600519 沪A、688111 科创板、" +
                        "00700 港股、AAPL 美股）。先进「编辑」把代码填上，再看走势"
            )
            return@LaunchedEffect
        }
        ui = TrendUi(loading = true)
        val q = Quotes.fetch(code, market)
        val quote = q.getOrNull()
        if (quote == null) {
            ui = TrendUi(
                loading = false,
                error = q.exceptionOrNull()?.message
                    ?: "查不到 ${tk.display} 的行情快照，可能是网络不通或代码不对，点「↻ 重新取」再试"
            )
            return@LaunchedEffect
        }
        // 快照到手先让头部有内容，历史行情慢一点也不至于整页空白
        ui = TrendUi(loading = true, quote = quote)
        val k = Quotes.fetchCandles(quote)
        ui = if (k.isSuccess) TrendUi(quote = quote, loading = false, bars = k.getOrThrow())
        else TrendUi(
            quote = quote, loading = false,
            error = k.exceptionOrNull()?.message ?: "取日 K 线失败，点「↻ 重新取」再试一次"
        )
    }

    // 分时另起一条链路：快照一到就去取当日逐分钟成交，日线取没取到都不影响这一屏
    LaunchedEffect(ui.quote, nonce) {
        val q = ui.quote ?: return@LaunchedEffect
        minute = MinuteUi(loading = true)
        val r = Quotes.fetchMinutes(q)
        val s = r.getOrNull()
        if (s != null) {
            minute = MinuteUi(series = s)
        } else {
            val e = r.exceptionOrNull()
            minute = MinuteUi(
                error = e?.message ?: "取分时数据失败，点「↻ 重新取」再试一次",
                noData = e is NoMinuteDataException
            )
        }
    }

    val retry = {
        TrendCache.clear()
        MinuteCache.clear()
        hover = -1
        minuteHover = -1
        nonce++
    }

    val board = ui.quote?.board ?: ticker?.board ?: Board.SH_A
    val series = minute.series
    val minutePoints = series?.points ?: emptyList()
    // 分时档位那一行要说的是「这是哪一天、收到多少笔」，周期档位在分时模式下根本不出现
    val minuteHeadline = when {
        minute.loading -> "正在取当日逐分钟成交…"
        series == null -> "还没取到分时数据"
        else -> {
            val d = series.date
            val day = when {
                d == null -> "交易日未知"
                d == today.toString() -> "$d（今天）"
                else -> "$d（不是今天）"
            }
            "$day · ${minuteCountText(minutePoints)}"
        }
    }
    val minuteNote = if (mode != TrendMode.MINUTE || minutePoints.isEmpty()) null else {
        val note = minuteSessionNote(
            board, minutePoints, series?.date, today,
            LocalTime.now().let { it.hour * 60 + it.minute }
        )
        sessionZoneNote(board)?.let { "$note · $it" } ?: note
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            Modifier.fillMaxSize().background(scheme.background)
                .semantics { contentDescription = "股价走势页" }
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RoundIconButton("←", "关闭走势页", onDismiss)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            ui.quote?.name ?: ticker?.display ?: entry.name.ifBlank { "股价走势" },
                            fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            ui.quote?.let { "${it.board.label} · ${it.code}" }
                                ?: "${ticker?.board?.label ?: market.labelZh()} · ${code.ifBlank { "没填代码" }}",
                            fontSize = 11.sp, lineHeight = 15.sp,
                            color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    LinkText("↻ 重新取", onClick = { retry() })
                }

                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)
                ) {
                    PriceHead(ui, ticker)

                    Spacer(Modifier.height(10.dp))
                    TrendControls(
                        range = range, mode = mode,
                        showMa5 = showMa5, showMa20 = showMa20, showVolume = showVolume, showAvg = showAvg,
                        minuteHeadline = minuteHeadline, minuteNote = minuteNote,
                        onRange = { range = it; hover = -1 },
                        onMode = { mode = it; hover = -1; minuteHover = -1 },
                        onMa5 = { showMa5 = !showMa5 },
                        onMa20 = { showMa20 = !showMa20 },
                        onVolume = { showVolume = !showVolume },
                        onAvg = { showAvg = !showAvg }
                    )

                    Spacer(Modifier.height(8.dp))
                    CardShell(radius = 20.dp, padding = 12.dp) {
                        when {
                            // 分时自成一套三态：日线那条链路慢也好、失败也好，都不挡当日走势
                            mode == TrendMode.MINUTE && ui.quote != null -> MinutePane(
                                state = minute, board = board, unit = ui.quote?.moneyUnit ?: board.unit(),
                                today = today, showAvg = showAvg, showVolume = showVolume,
                                hover = minuteHover.coerceIn(-1, (series?.points?.size ?: 1) - 1),
                                onHover = { minuteHover = it },
                                onRetry = { retry() }
                            )
                            ui.loading -> TrendLoading(mode)
                            ui.error != null -> TrendFailure(ui.error!!, onRetry = { retry() })
                            ui.bars.size < 2 -> TrendInsufficient(ui.bars, board) { retry() }
                            else -> {
                                // 按真实日期裁剪；裁剪后不足两根（刚上市 + 长假）也要说清楚
                                val visible = sliceCandles(ui.bars, range, today)
                                if (visible.size < 2) {
                                    TrendNarrowRange(visible, range, ui.bars.size) { range = TrendRange.ALL }
                                } else {
                                    TrendPanes(
                                        all = ui.bars, visible = visible, mode = mode, range = range,
                                        board = board, currencyUnit = ui.quote?.moneyUnit ?: board.unit(),
                                        showMa5 = showMa5, showMa20 = showMa20, showVolume = showVolume,
                                        hover = hover.coerceIn(-1, visible.size - 1),
                                        onHover = { hover = it }
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    TrendFootnotes()
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}

/** 市场中文名（AssetsScreen 里那个是 private，这里另给一份，不去动它） */
private fun StockMarket.labelZh(): String = when (this) {
    StockMarket.A_SHARE -> "A股"
    StockMarket.HK_SHARE -> "港股"
    StockMarket.US_SHARE -> "美股"
}

/** 板块的货币符号，行情快照没取到时也能把价格写成对的币种 */
private fun Board.unit(): String = when (this) {
    Board.US -> "\$"
    Board.HK -> "HK\$"
    else -> "¥"
}

@Composable
private fun RoundIconButton(text: String, hint: String, onClick: () -> Unit) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, tween(140), label = "roundIcon")
    Box(
        Modifier.graphicsLayer { scaleX = scale; scaleY = scale }
            .size(34.dp).clip(CircleShape).background(scheme.surface)
            .border(1.dp, c.badgeEdge, CircleShape)
            .clickable(
                interactionSource = source, indication = LocalIndication.current, onClick = onClick
            )
            .semantics { contentDescription = hint },
        contentAlignment = Alignment.Center
    ) { Text(text, fontSize = 15.sp, color = scheme.onSurface) }
}

/** 头部卡：名称 / 代码 / 板块 / 最新价 / 相对上一根的涨跌幅（红涨绿跌与资产卡片同一个判断） */
@Composable
private fun PriceHead(ui: TrendUi, ticker: Ticker?) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    val q = ui.quote
    val board = q?.board ?: ticker?.board ?: Board.SH_A
    val price = q?.price ?: ui.bars.lastOrNull()?.close ?: 0.0
    // 涨跌幅优先按「图上最后一根 vs 它前一根」算（和曲线的视觉涨跌一致）；只有日线不足两根时才退回快照口径
    val pctFromBars = if (ui.bars.size >= 2) barChange(ui.bars, ui.bars.lastIndex).second else null
    val pct = pctFromBars ?: q?.changePct
    val unit = q?.moneyUnit ?: board.unit()

    CardShell(radius = 20.dp, padding = 14.dp) {
        Box(
            Modifier.fillMaxWidth().height(3.dp).clip(CircleShape)
                .background(Brush.horizontalGradient(listOf(c.heroTop, c.accentTop)))
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Text(
                    q?.name ?: ticker?.display ?: "—",
                    fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    listOfNotNull(
                        board.label,
                        (q?.code ?: ticker?.display)?.takeIf { it.isNotBlank() },
                        "计价 ${board.currencyCode}"
                    ).joinToString(" · "),
                    fontSize = 11.sp, lineHeight = 16.sp, color = scheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    if (price > 0.0) "$unit${publicPrice(price, board)}" else "没取到现价",
                    style = moneyStyle.copy(fontSize = 26.sp, lineHeight = 31.sp, fontWeight = FontWeight.Bold),
                    maxLines = 1
                )
                Spacer(Modifier.height(2.dp))
                if (pct != null) {
                    Text(
                        signedPct(pct),
                        fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold,
                        style = moneyStyle,
                        // 红涨绿跌：和 EntryCard / GainsPanel 用的是同一句 isRising
                        color = if (isRising(pct)) Color(0xFFD0483C) else c.positive
                    )
                    Text(
                        if (pctFromBars != null) "较上一根收盘" else "较昨收（快照）",
                        fontSize = 10.sp, lineHeight = 14.sp, color = scheme.onSurfaceVariant
                    )
                } else {
                    Text("较上一根 —", fontSize = 13.sp, color = scheme.onSurfaceVariant)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pill(
                if (q != null && q.time.isNotBlank()) "现价时间 ${q.time}" else "还没取到行情快照",
                background = c.grid, foreground = scheme.onSurface
            )
            if (q != null) {
                Spacer(Modifier.width(6.dp))
                Text(
                    "上一根 ${unit}${publicPrice(q.prevClose, board)}",
                    fontSize = 11.sp, color = scheme.onSurfaceVariant, style = moneyStyle, maxLines = 1
                )
            }
        }
    }
}

/**
 * 周期切换 + 画法切换 + 均线 / 均价 / 成交量开关（都是真实生效的状态，不是摆设）。
 *
 * 分时模式下**没有周期档位**（一天就一天，切「近3月」毫无意义），那一行换成真实交易日 +
 * 「已收到 N 笔 · 最后更新 HH:mm」；日曲线 / K 线那两档的布局和 v3.1 一个字都没动。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrendControls(
    range: TrendRange,
    mode: TrendMode,
    showMa5: Boolean,
    showMa20: Boolean,
    showVolume: Boolean,
    showAvg: Boolean,
    minuteHeadline: String,
    minuteNote: String?,
    onRange: (TrendRange) -> Unit,
    onMode: (TrendMode) -> Unit,
    onMa5: () -> Unit,
    onMa20: () -> Unit,
    onVolume: () -> Unit,
    onAvg: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        if (mode == TrendMode.MINUTE) {
            Row(verticalAlignment = Alignment.Top) {
                Text("分时", fontSize = 12.sp, color = scheme.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(minuteHeadline, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 2)
                    if (minuteNote != null) {
                        Text(
                            minuteNote, fontSize = 11.sp, lineHeight = 16.sp,
                            color = scheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("周期", fontSize = 12.sp, color = scheme.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                FlowRow(Modifier.weight(1f)) {
                    TrendRange.values().forEach { r -> Chip(r.label, r == range) { onRange(r) } }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("画法", fontSize = 12.sp, color = scheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            TrendMode.values().forEach { m -> Chip(m.label, m == mode) { onMode(m) } }
        }
        if (mode == TrendMode.CANDLE) {
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("叠加", fontSize = 12.sp, color = scheme.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                Chip("MA5", showMa5) { onMa5() }
                Chip("MA20", showMa20) { onMa20() }
                Chip("成交量副图", showVolume) { onVolume() }
            }
        } else if (mode == TrendMode.MINUTE) {
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("叠加", fontSize = 12.sp, color = scheme.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                Chip("均价线", showAvg) { onAvg() }
                Chip("成交量副图", showVolume) { onVolume() }
            }
        } else {
            Text(
                "均线与成交量副图在「K线」画法下可开关",
                fontSize = 11.sp, lineHeight = 15.sp, color = scheme.onSurfaceVariant
            )
        }
    }
}

/** 一张图：价格刻度 + 主图 + 日期轴 +（可选）成交量副图 + 十字光标读数 */
@Composable
private fun TrendPanes(
    all: List<Candle>,
    visible: List<Candle>,
    mode: TrendMode,
    range: TrendRange,
    board: Board,
    currencyUnit: String,
    showMa5: Boolean,
    showMa20: Boolean,
    showVolume: Boolean,
    hover: Int,
    onHover: (Int) -> Unit
) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    val lineInk = if (dark) LineInkDark else LineInkLight
    val up = Color(0xFFD0483C)
    val down = c.positive

    // K 线的纵轴要容下影线，日曲线只看收盘价
    // （MINUTE 走 MinutePane 那一套轴，到不了这里；兜底按收盘价，免得 when 漏分支）
    val values: List<Double> = when (mode) {
        TrendMode.LINE, TrendMode.MINUTE -> visible.map { it.close }
        TrendMode.CANDLE -> visible.flatMap { listOf(it.high, it.low) }
    }
    val bounds = priceBounds(values)
    val lo = bounds.first
    val hi = bounds.second
    // 均线**先用整段历史算完**再对齐到窗口，否则「近1月」的头 19 天会因为窗口内点不够而整段空白
    val from = (all.size - visible.size).coerceAtLeast(0)
    val ma5 = if (mode == TrendMode.CANDLE && showMa5) maAligned(all, from, 5) else emptyList()
    val ma20 = if (mode == TrendMode.CANDLE && showMa20) maAligned(all, from, 20) else emptyList()
    val read = if (hover in visible.indices) hover else visible.lastIndex
    val bar = visible.getOrNull(read)
    val delta = barChange(visible, read)
    val dates = axisDates(visible)
    val ex = extremes(visible)

    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${mode.label} · ${visible.size} 根",
                fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1
            )
            Spacer(Modifier.weight(1f))
            Text(
                actualRangeText(visible, range, all.size),
                fontSize = 10.sp, lineHeight = 14.sp, color = scheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End,
                modifier = Modifier.padding(start = 6.dp)
            )
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "最高 ${publicPrice(ex.first, board)} · 最低 ${publicPrice(ex.second, board)}",
                fontSize = 11.sp, style = moneyStyle, color = scheme.onSurfaceVariant, maxLines = 1
            )
            Spacer(Modifier.weight(1f))
            rangeChangePct(visible)?.let {
                Text(
                    "区间 ${signedPct(it)}",
                    fontSize = 11.sp, style = moneyStyle, fontWeight = FontWeight.SemiBold,
                    color = if (isRising(it)) up else down, maxLines = 1
                )
            } ?: Text(
                "这段不足两根", fontSize = 11.sp, color = scheme.onSurfaceVariant, maxLines = 1
            )
        }
        Spacer(Modifier.height(8.dp))

        Row(Modifier.fillMaxWidth()) {
            PriceAxis(lo, hi, board)
            PriceChart(
                bars = visible, mode = mode, lo = lo, hi = hi,
                ma5 = ma5, ma20 = ma20, hover = hover, onHover = onHover,
                lineInk = lineInk, up = up, down = down,
                ma5Color = c.accentBottom, ma20Color = c.kid
            )
        }
        Spacer(Modifier.height(2.dp))
        Row(Modifier.fillMaxWidth().padding(start = TrendAxisWidth)) {
            dates.forEachIndexed { i, d ->
                Text(
                    d, Modifier.weight(1f), fontSize = 10.sp, lineHeight = 13.sp,
                    textAlign = when {
                        dates.size == 1 -> TextAlign.Start
                        i == 0 -> TextAlign.Start
                        i == dates.lastIndex -> TextAlign.End
                        else -> TextAlign.Center
                    },
                    color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (mode == TrendMode.CANDLE && showVolume) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "成交量 · 单位${volumeUnit(board)}（接口原样数值，未换算）",
                    fontSize = 10.sp, lineHeight = 14.sp, color = scheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "最大 ${volumeText(visible.maxOf { it.volume })}",
                    fontSize = 10.sp, style = moneyStyle, color = scheme.onSurfaceVariant, maxLines = 1
                )
            }
            Spacer(Modifier.height(2.dp))
            if (visible.none { it.volume > 0.0 }) {
                // 接口没给量就写没给，画一排零高度的柱子或一条平线都是编数据
                Text(
                    "接口这次没返回成交量（每根都是 0），所以只说明、不画柱子。",
                    fontSize = 11.sp, lineHeight = 16.sp, color = scheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                )
            } else {
                // 副图必须和上面的价格图共用同一条 x 映射：左边照例让出刻度那一列，
                // 否则同一天的量柱会跟蜡烛错开半根，读数就成了指东说西
                Row(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.width(TrendAxisWidth))
                    VolumeChart(
                        bars = visible, hover = hover, onHover = onHover, up = up, down = down
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = c.divider, thickness = 0.8.dp)
        Spacer(Modifier.height(8.dp))
        Readout(bar, read, visible.size, board, currencyUnit, delta, touched = hover >= 0, onReset = { onHover(-1) })
    }
}

@Composable
private fun PriceAxis(lo: Double, hi: Double, board: Board) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.width(TrendAxisWidth).height(TrendPriceHeight)) {
        for (g in 0..4) {
            val v = hi - (hi - lo) * g / 4.0
            Text(
                publicPrice(v, board),
                fontSize = 10.sp, lineHeight = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = scheme.onSurfaceVariant, style = moneyStyle, textAlign = TextAlign.End,
                modifier = Modifier.align(Alignment.TopEnd)
                    .offset(y = (TrendPlotPad - 6.dp) + (TrendPriceHeight - TrendPlotPad * 2f) * (g / 4f))
                    .padding(end = 6.dp)
            )
        }
    }
}

@Composable
private fun RowScope.PriceChart(
    bars: List<Candle>,
    mode: TrendMode,
    lo: Double,
    hi: Double,
    ma5: List<Double?>,
    ma20: List<Double?>,
    hover: Int,
    onHover: (Int) -> Unit,
    lineInk: Color,
    up: Color,
    down: Color,
    ma5Color: Color,
    ma20Color: Color
) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    val n = bars.size
    Box(
        Modifier.weight(1f).height(TrendPriceHeight).pointerInput(n) {
            if (n == 0) return@pointerInput
            val w = size.width.toFloat()
            awaitEachGesture {
                val first = awaitFirstDown(requireUnconsumed = false)
                first.consume()
                onHover(indexForX(first.position.x, 0f, w, n))
                // 不用 drag(...)：foundation 1.7 那几个 drag 重载对 cancelPredicate 的支持不一致，
                // 直接自己读事件流，抬手后保留最后一根（读数与光标同索引）
                while (true) {
                    val move = awaitPointerEvent().changes.firstOrNull { it.pressed } ?: break
                    move.consume()
                    onHover(indexForX(move.position.x, 0f, w, n))
                }
            }
        }
    ) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val top = TrendPlotPad.toPx()
            val bottom = size.height - top
            if (n == 0 || w <= 1f || bottom <= top) return@Canvas
            for (g in 0..4) {
                val gy = top + (bottom - top) * g / 4f
                drawLine(c.grid, Offset(0f, gy), Offset(w, gy), 1f)
            }
            val y: (Double) -> Float = { v -> yFor(v, top, bottom, lo, hi) }
            val x: (Int) -> Float = { i -> slotCenterX(i, 0f, w, n) }
            when (mode) {
                // MINUTE 有自己的 MinuteChart，这里只是把 when 补全（画法与日曲线一致，不会走到）
                TrendMode.LINE, TrendMode.MINUTE ->
                    drawPriceLine(bars, x, y, top, bottom, lineInk, scheme.surface, c)
                TrendMode.CANDLE -> drawCandles(bars, x, y, w, n, up, down)
            }
            drawMaLine(ma5, x, y, ma5Color)
            drawMaLine(ma20, x, y, ma20Color)
            if (hover in bars.indices) {
                val ink = scheme.onSurfaceVariant.copy(alpha = 0.85f)
                val cx = x(hover)
                val cy = y(bars[hover].close)
                val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))
                drawLine(ink, Offset(cx, top), Offset(cx, bottom), 1.4f, pathEffect = dash)
                drawLine(ink, Offset(0f, cy), Offset(w, cy), 1.2f, pathEffect = dash)
                drawCircle(scheme.surface, 6.2f, Offset(cx, cy))
                drawCircle(scheme.onSurface, 4.6f, Offset(cx, cy))
            }
        }
    }
}

/**
 * 收盘价折线 + 渐变填充 + 末点 + 区间最高 / 最低三角标记。
 * 用**直线段**而不是 TrendChart 那条单调三次插值曲线：价格曲线一旦平滑，
 * 会在两个真实成交价之间造出当天根本没成交过的价，读图的人会当成支撑 / 压力位。
 */
private fun DrawScope.drawPriceLine(
    bars: List<Candle>,
    x: (Int) -> Float,
    y: (Double) -> Float,
    top: Float,
    bottom: Float,
    ink: Color,
    surface: Color,
    c: AppColors
) {
    val n = bars.size
    if (n < 2) return
    val xs = FloatArray(n) { x(it) }
    val ys = FloatArray(n) { y(bars[it].close) }
    drawPath(
        Path().apply {
            moveTo(xs[0], bottom)
            lineTo(xs[0], ys[0])
            for (i in 1 until n) lineTo(xs[i], ys[i])
            lineTo(xs[n - 1], bottom)
            close()
        },
        Brush.verticalGradient(listOf(ink.copy(alpha = 0.28f), ink.copy(alpha = 0.02f)))
    )
    drawPath(
        Path().apply {
            moveTo(xs[0], ys[0])
            for (i in 1 until n) lineTo(xs[i], ys[i])
        },
        ink, style = Stroke(2.6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    )
    // 最高 / 最低：贴边时往里收，标记不会飞出画布被裁掉
    val peaks = peakIndices(bars)
    if (peaks.first >= 0) {
        triangle(xs[peaks.first], max(ys[peaks.first], top + 16f), pointUp = true, color = c.negative)
    }
    if (peaks.second >= 0) {
        triangle(xs[peaks.second], min(ys[peaks.second], bottom - 16f), pointUp = false, color = c.positive)
    }
    drawCircle(ink.copy(alpha = 0.22f), 9f, Offset(xs[n - 1], ys[n - 1]))
    drawCircle(surface, 5.4f, Offset(xs[n - 1], ys[n - 1]))
    drawCircle(ink, 4.6f, Offset(xs[n - 1], ys[n - 1]))
}

private fun DrawScope.triangle(cx: Float, cy: Float, pointUp: Boolean, color: Color) {
    val s = 5f
    drawPath(
        Path().apply {
            if (pointUp) {
                moveTo(cx, cy - s * 1.5f)
                lineTo(cx - s, cy - s * 0.1f)
                lineTo(cx + s, cy - s * 0.1f)
            } else {
                moveTo(cx, cy + s * 1.5f)
                lineTo(cx - s, cy + s * 0.1f)
                lineTo(cx + s, cy + s * 0.1f)
            }
            close()
        },
        color
    )
}

/** 蜡烛：上下影线 + 实体，红涨绿跌。平盘（开 == 收）也给 1.4px 实体高度，否则那根细到看不见 */
private fun DrawScope.drawCandles(
    bars: List<Candle>,
    x: (Int) -> Float,
    y: (Double) -> Float,
    w: Float,
    n: Int,
    up: Color,
    down: Color
) {
    val slot = slotWidth(0f, w, n)
    if (slot <= 0f) return
    // 800 根挤在 360dp 宽屏上 slot 会小于 1px：实体下限给到 0.8px，宁可密也不假装省略数据
    val bodyW = (slot * 0.66f).coerceIn(0.8f, 15f)
    val wickW = (slot * 0.18f).coerceIn(1f, 3f)
    for (i in bars.indices) {
        val b = bars[i]
        val cx = x(i)
        val col = if (candleIsRising(b)) up else down
        drawLine(col, Offset(cx, y(b.high)), Offset(cx, y(b.low)), strokeWidth = wickW, cap = StrokeCap.Butt)
        val yo = y(b.open)
        val yc = y(b.close)
        drawRect(
            col,
            Offset(cx - bodyW / 2f, min(yo, yc)),
            Size(bodyW, max(abs(yc - yo), 1.4f))
        )
    }
}

/** 均线：null 段断开（窗口不足的那些点不画），绝不拿 0 或上一个值补出一条假均线 */
private fun DrawScope.drawMaLine(
    values: List<Double?>,
    x: (Int) -> Float,
    y: (Double) -> Float,
    color: Color
) {
    if (values.size < 2) return
    val p = Path()
    var started = false
    for (i in values.indices) {
        val v = values[i]
        if (v == null) {
            if (started) {
                drawPath(p, color, style = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                p.reset()
                started = false
            }
            continue
        }
        if (!started) {
            p.moveTo(x(i), y(v))
            started = true
        } else {
            p.lineTo(x(i), y(v))
        }
    }
    if (started) drawPath(p, color, style = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
private fun RowScope.VolumeChart(
    bars: List<Candle>,
    hover: Int,
    onHover: (Int) -> Unit,
    up: Color,
    down: Color
) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    val n = bars.size
    val maxVol = bars.maxOfOrNull { it.volume } ?: 0.0
    Box(
        Modifier.weight(1f).height(TrendVolumeHeight).pointerInput(n) {
            if (n == 0) return@pointerInput
            val w = size.width.toFloat()
            awaitEachGesture {
                val first = awaitFirstDown(requireUnconsumed = false)
                first.consume()
                onHover(indexForX(first.position.x, 0f, w, n))
                while (true) {
                    val move = awaitPointerEvent().changes.firstOrNull { it.pressed } ?: break
                    move.consume()
                    onHover(indexForX(move.position.x, 0f, w, n))
                }
            }
        }
    ) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val top = 4.dp.toPx()
            val bottom = size.height - 2.dp.toPx()
            if (n == 0 || w <= 1f || bottom <= top || maxVol <= 0.0) return@Canvas
            drawLine(c.grid, Offset(0f, bottom), Offset(w, bottom), 1f)
            val slot = slotWidth(0f, w, n)
            val barW = (slot * 0.66f).coerceIn(0.8f, 15f)
            for (i in bars.indices) {
                val b = bars[i]
                val f = volumeFraction(b.volume, maxVol)
                if (f <= 0f) continue
                val h = (bottom - top) * f
                drawRect(
                    (if (candleIsRising(b)) up else down)
                        .copy(alpha = if (i == hover) 0.95f else 0.6f),
                    Offset(slotCenterX(i, 0f, w, n) - barW / 2f, bottom - h),
                    Size(barW, h)
                )
            }
            if (hover in bars.indices) {
                val cx = slotCenterX(hover, 0f, w, n)
                drawLine(
                    scheme.onSurfaceVariant.copy(alpha = 0.85f),
                    Offset(cx, top), Offset(cx, bottom), 1.4f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))
                )
            }
        }
    }
}

/** 读数：日期、开 / 高 / 低 / 收、较上一根、成交量 —— 全取同一根，索引和光标严格一致 */
@Composable
private fun Readout(
    bar: Candle?,
    index: Int,
    total: Int,
    board: Board,
    unit: String,
    delta: Pair<Double?, Double?>,
    touched: Boolean,
    onReset: () -> Unit
) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    if (bar == null) {
        Text(
            "按住图表左右拖动，可以看每一天的开 / 高 / 低 / 收。",
            fontSize = 12.sp, lineHeight = 17.sp, color = scheme.onSurfaceVariant
        )
        return
    }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (touched) "光标 ${bar.date}" else "最新 ${bar.date}",
                fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold,
                style = moneyStyle, maxLines = 1
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "第 ${index + 1}/$total 根",
                fontSize = 10.sp, color = scheme.onSurfaceVariant, style = moneyStyle, maxLines = 1
            )
            Spacer(Modifier.weight(1f))
            if (touched) LinkText("回到最新", onClick = onReset)
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth()) {
            ohlcCells(bar, board).forEach { (k, v) ->
                Column(Modifier.weight(1f)) {
                    Text(k, fontSize = 10.sp, lineHeight = 13.sp, color = scheme.onSurfaceVariant)
                    Text(v, fontSize = 13.sp, lineHeight = 17.sp, style = moneyStyle, maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("较上一根 ", fontSize = 11.sp, color = scheme.onSurfaceVariant)
            val d = delta.first
            val p = delta.second
            Text(
                if (p == null || d == null) "—"
                else "${if (isRising(d)) "+" else "−"}$unit${publicPrice(abs(d), board)}（${signedPct(p)}）",
                fontSize = 13.sp, style = moneyStyle, fontWeight = FontWeight.SemiBold, maxLines = 1,
                color = if (p == null) scheme.onSurfaceVariant
                else if (isRising(p)) Color(0xFFD0483C) else c.positive
            )
            Spacer(Modifier.weight(1f))
            Text(
                "量 ${volumeText(bar.volume)} ${volumeUnit(board)}",
                fontSize = 11.sp, style = moneyStyle, color = scheme.onSurfaceVariant, maxLines = 1
            )
        }
    }
}

// ==================== 当日分时（v3.2）====================

/**
 * 分时那一屏：加载中 / 失败可重试 / 确实没有分时数据，三态分开写，都不画占位曲线。
 * 和日线那三态是两套文案 —— 「网络不通」和「这个标的就没有分时」用户要做的事不一样。
 */
@Composable
private fun MinutePane(
    state: MinuteUi,
    board: Board,
    unit: String,
    today: LocalDate,
    showAvg: Boolean,
    showVolume: Boolean,
    hover: Int,
    onHover: (Int) -> Unit,
    onRetry: () -> Unit
) {
    when {
        state.loading -> MinuteLoading()
        state.noData -> MinuteNoData(state.error ?: "接口这次没有返回逐分钟成交", onRetry)
        state.error != null -> MinuteFailure(state.error!!, onRetry = { onRetry() })
        else -> {
            val series = state.series
            val points = series?.points ?: emptyList()
            val base = series?.let { minuteBaseline(it.points, it.prevClose) }
            val axis = base?.let { minuteAxis(points, it.first) }
            if (series == null || base == null || axis == null || points.isEmpty()) {
                MinuteNoData(
                    "分时接口这次一笔逐分钟成交都没给" +
                            (series?.date?.let { "（$it）" } ?: "") + "，画不出当日走势",
                    onRetry
                )
            } else {
                MinuteReal(
                    series, points, base.first, base.second, axis, board, unit, today,
                    showAvg, showVolume, hover, onHover
                )
            }
        }
    }
}

/**
 * 真实分时图。四样东西全画在同一个索引空间上：现价折线（相对昨收的上下渐变填充）、昨收虚线、
 * 均价线（可关）、每分钟成交量副图 —— 副图和主图共用 [slotCenterX] / [indexForX]，同一分钟绝不左右错开。
 */
@Composable
private fun MinuteReal(
    series: MinuteSeries,
    points: List<MinutePoint>,
    baseline: Double,
    baselineIsFallback: Boolean,
    axis: MinuteAxis,
    board: Board,
    unit: String,
    today: LocalDate,
    showAvg: Boolean,
    showVolume: Boolean,
    hover: Int,
    onHover: (Int) -> Unit
) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    val lineInk = if (dark) LineInkDark else LineInkLight
    val avgInk = if (dark) AvgInkDark else AvgInkLight
    val up = Color(0xFFD0483C)
    val down = c.positive

    val avg = minuteAverage(points, board)
    val vols = minuteVolumes(points)
    val breaks = minuteBreaks(points)
    val labels = minuteAxisLabels(board, points)
    val maxVol = vols.maxOrNull() ?: 0.0
    val read = if (hover in points.indices) hover else points.lastIndex
    val shown = points.getOrNull(read)
    val delta = minuteChange(shown, baseline)
    val lastPct = minuteChange(points.last(), baseline).second
    val isToday = series.date != null && series.date == today.toString()
    val baselineLabel = if (baselineIsFallback) "首笔" else "昨收"

    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("当日分时 · ${points.size} 笔", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Spacer(Modifier.weight(1f))
            Text(
                if (isToday) "${series.date} · 今天" else "这是 ${series.date ?: "未知日期"} 的分时",
                fontSize = 10.sp, lineHeight = 14.sp, color = scheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End
            )
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "最高 ${publicPrice(points.maxOf { it.price }, board)} · 最低 ${publicPrice(points.minOf { it.price }, board)}",
                fontSize = 11.sp, style = moneyStyle, color = scheme.onSurfaceVariant, maxLines = 1
            )
            Spacer(Modifier.weight(1f))
            Text(
                lastPct?.let { "较$baselineLabel ${signedPct(it)}" } ?: "较$baselineLabel —",
                fontSize = 11.sp, style = moneyStyle, fontWeight = FontWeight.SemiBold, maxLines = 1,
                color = if (lastPct == null) scheme.onSurfaceVariant else if (isRising(lastPct)) up else down,
                textAlign = TextAlign.End
            )
        }
        Spacer(Modifier.height(8.dp))

        Row(Modifier.fillMaxWidth()) {
            MinutePriceAxis(axis, board)
            MinuteChart(
                points = points, axis = axis, baseline = baseline,
                avg = if (showAvg) avg.values else emptyList(), avgInk = avgInk, lineInk = lineInk,
                breaks = breaks, hover = hover, onHover = onHover, up = up, down = down
            )
            MinutePctAxis(axis)
        }
        Spacer(Modifier.height(2.dp))
        MinuteTimeAxis(labels, points.size)

        if (avg.unavailable != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                "· " + avg.unavailable,
                fontSize = 11.sp, lineHeight = 17.sp, color = scheme.onSurfaceVariant
            )
        }
        if (breaks.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                "${breaks.size} 处时段缺口（午休 / 停牌）已按分钟序号压缩、用竖虚线隔开——" +
                        "那两段之间不是连续成交，别读成一段暴跌。",
                fontSize = 10.sp, lineHeight = 15.sp, color = scheme.onSurfaceVariant
            )
        }

        if (showVolume) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "每分钟成交量 · 累计值相减 · 单位${minuteVolumeUnit(board)}",
                    fontSize = 10.sp, lineHeight = 14.sp, color = scheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "最大 ${volumeText(maxVol)}",
                    fontSize = 10.sp, style = moneyStyle, color = scheme.onSurfaceVariant, maxLines = 1
                )
            }
            Spacer(Modifier.height(2.dp))
            if (maxVol <= 0.0) {
                // 实测 sh113050 那天只有 `0930 144.967 0 0` 一行：没量就写没量，不画一排零高柱子冒充
                Text(
                    "接口这次没返回任何成交量（每笔累计都是 0），所以只说明、不画柱子。",
                    fontSize = 11.sp, lineHeight = 16.sp, color = scheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                )
            } else {
                // 左右都让出和主图一样的两列刻度，同一分钟的两根线才真在一个 x 上
                Row(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.width(TrendAxisWidth))
                    MinuteVolume(
                        points = points, vols = vols, breaks = breaks, maxVol = maxVol, baseline = baseline,
                        hover = hover, onHover = onHover, up = up, down = down
                    )
                    Spacer(Modifier.width(TrendPctAxisWidth))
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = c.divider, thickness = 0.8.dp)
        Spacer(Modifier.height(8.dp))
        MinuteReadout(
            point = shown, index = read, total = points.size, board = board, unit = unit,
            baselineLabel = baselineLabel,
            delta = delta, avg = avg.values.getOrNull(read), avgEstimated = avg.estimated,
            volume = vols.getOrElse(read) { 0.0 }, touched = hover >= 0, onReset = { onHover(-1) }
        )

        // 三条口径说明只在真的适用时才出现，凑不齐就整块不留空白
        val notes = listOfNotNull(
            if (baselineIsFallback)
                "· 没取到昨收，这条线的涨跌、渐变和右轴都按今天第一笔（${points.first().time} " +
                        "${publicPrice(baseline, board)}）算，不是昨收口径。"
            else null,
            if (avg.estimated)
                "· 这条均价线是**估算**的：usMinute 接口不返回成交额，只能用每分钟成交量加权，" +
                        "和交易所口径的真实均价会有几分钱偏差。A股 / 港股有成交额，那条才是真均价。"
            else null,
            minuteVolumeUnitNote(board)?.let { "· 成交量那一列：$it。" }
        )
        if (notes.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            notes.forEach {
                Text(it, fontSize = 11.sp, lineHeight = 17.sp, color = scheme.onSurfaceVariant)
            }
        }
    }
}

/** 左轴：价格，用原币种与 [com.qoder.tangping.domain.priceDigitsFor] 的有效位，和卡片上的写法一致 */
@Composable
private fun MinutePriceAxis(axis: MinuteAxis, board: Board) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.width(TrendAxisWidth).height(TrendPriceHeight)) {
        for (g in 0..4) {
            val v = axis.hi - (axis.hi - axis.lo) * g / 4.0
            Text(
                publicPrice(v, board),
                fontSize = 10.sp, lineHeight = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = scheme.onSurfaceVariant, style = moneyStyle, textAlign = TextAlign.End,
                modifier = Modifier.align(Alignment.TopEnd)
                    .offset(y = (TrendPlotPad - 6.dp) + (TrendPriceHeight - TrendPlotPad * 2f) * (g / 4f))
                    .padding(end = 6.dp)
            )
        }
    }
}

/** 右轴：涨跌幅，取的就是左轴那五个高度，所以两条轴永远对得齐；红涨绿跌与卡片同一个 isRising */
@Composable
private fun MinutePctAxis(axis: MinuteAxis) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.width(TrendPctAxisWidth).height(TrendPriceHeight)) {
        minuteAxisPcts(axis, 5).forEachIndexed { g, v ->
            Text(
                pctAxisText(v),
                fontSize = 10.sp, lineHeight = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = moneyStyle, textAlign = TextAlign.Start,
                color = if (abs(v) < 0.005) scheme.onSurfaceVariant
                else if (isRising(v)) Color(0xFFD0483C) else c.positive,
                modifier = Modifier.align(Alignment.TopStart)
                    .offset(y = (TrendPlotPad - 6.dp) + (TrendPriceHeight - TrendPlotPad * 2f) * (g / 4f))
                    .padding(start = 6.dp)
            )
        }
    }
}

/** 轴上那一格 0 就写「0.000%」——signedPct 会给 +0.000%，摆在基线旁边读着像涨了似的（v4.0 跟着三位小数对齐） */
private fun pctAxisText(v: Double): String = if (abs(v) < 0.005) "0.000%" else signedPct(v)

/** x 轴时刻：标签摆到那一笔真正的中心位置上（比例用同一个 [slotCenterX] 算），左右两头贴边不裁字 */
@Composable
private fun MinuteTimeAxis(labels: List<Pair<Int, String>>, n: Int) {
    if (labels.isEmpty() || n <= 0) return
    val scheme = MaterialTheme.colorScheme
    val box = 46.dp
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(15.dp)
            .padding(start = TrendAxisWidth, end = TrendPctAxisWidth)
    ) {
        val span = maxWidth
        val room = (span - box).coerceAtLeast(0.dp)
        labels.forEachIndexed { k, pair ->
            val frac = slotCenterX(pair.first, 0f, 1f, n)
            val last = k == labels.lastIndex
            val x = when {
                k == 0 -> 0.dp
                last -> room
                else -> (span * frac - box / 2f).coerceAtLeast(0.dp).coerceAtMost(room)
            }
            Text(
                pair.second,
                fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1,
                textAlign = when {
                    k == 0 -> TextAlign.Start
                    last -> TextAlign.End
                    else -> TextAlign.Center
                },
                color = scheme.onSurfaceVariant, style = moneyStyle,
                modifier = Modifier.offset(x = x).width(box)
            )
        }
    }
}

@Composable
private fun RowScope.MinuteChart(
    points: List<MinutePoint>,
    axis: MinuteAxis,
    baseline: Double,
    avg: List<Double?>,
    avgInk: Color,
    lineInk: Color,
    breaks: List<Int>,
    hover: Int,
    onHover: (Int) -> Unit,
    up: Color,
    down: Color
) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    val n = points.size
    Box(
        Modifier.weight(1f).height(TrendPriceHeight).pointerInput(n) {
            if (n == 0) return@pointerInput
            val w = size.width.toFloat()
            awaitEachGesture {
                val first = awaitFirstDown(requireUnconsumed = false)
                first.consume()
                onHover(indexForX(first.position.x, 0f, w, n))
                // 沿用 v3.1 那套手写事件流：foundation 1.7 的 drag(...) 重载对 cancelPredicate 支持不一致，
                // 而这里必须能在外层 verticalScroll 里抢下手势；抬手后保留最后一笔（读数与光标同索引）
                while (true) {
                    val move = awaitPointerEvent().changes.firstOrNull { it.pressed } ?: break
                    move.consume()
                    onHover(indexForX(move.position.x, 0f, w, n))
                }
            }
        }
    ) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val top = TrendPlotPad.toPx()
            val bottom = size.height - top
            if (n == 0 || w <= 1f || bottom <= top) return@Canvas
            val lo = axis.lo
            val hi = axis.hi
            if (!(hi > lo) || !hi.isFinite() || !lo.isFinite()) return@Canvas
            for (g in 0..4) {
                val gy = top + (bottom - top) * g / 4f
                drawLine(c.grid, Offset(0f, gy), Offset(w, gy), 1f)
            }
            val x: (Int) -> Float = { i -> slotCenterX(i, 0f, w, n) }
            val y: (Double) -> Float = { v -> yFor(v, top, bottom, lo, hi) }
            val yBase = y(baseline)
            val xs = FloatArray(n) { x(it) }
            val ys = FloatArray(n) { y(points[it].price) }
            val cuts = breaks.toHashSet()

            // 填充：现价与昨收基线之间，基线以上偏红、以下偏绿，到基线处收成几乎透明
            if (n >= 2) {
                val mid = (1f - axis.zeroRatio.toFloat()).coerceIn(0.12f, 0.88f)
                val a = (mid - 0.06f).coerceAtLeast(0.02f)
                val b = (mid + 0.06f).coerceAtMost(0.98f)
                val fill = Path()
                var segFrom = 0
                for (i in 1..n) {
                    if (i == n || cuts.contains(i)) {
                        appendFill(fill, xs, ys, segFrom, i - 1, yBase)
                        if (i < n) segFrom = i
                    }
                }
                drawPath(
                    fill,
                    Brush.verticalGradient(
                        0f to up.copy(alpha = 0.24f),
                        a to up.copy(alpha = 0.03f),
                        b to down.copy(alpha = 0.03f),
                        1f to down.copy(alpha = 0.20f)
                    )
                )
            }
            // 昨收基线（虚线）：右轴 0.00% 那一格就在这条线上
            val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))
            drawLine(
                scheme.onSurfaceVariant.copy(alpha = 0.75f),
                Offset(0f, yBase), Offset(w, yBase), 1.4f, pathEffect = dash
            )
            // 时段缺口的竖分隔线（午休 / 停牌）
            breaks.forEach { i ->
                if (i in 1 until n) {
                    val bx = (xs[i - 1] + xs[i]) / 2f
                    drawLine(
                        c.divider, Offset(bx, top), Offset(bx, bottom), 1.2f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 5f))
                    )
                }
            }
            // 现价折线：缺口处 moveTo 断开，绝不把 11:30 连到 13:00
            if (n == 1) {
                drawCircle(lineInk.copy(alpha = 0.22f), 9f, Offset(xs[0], ys[0]))
                drawCircle(scheme.surface, 5.4f, Offset(xs[0], ys[0]))
                drawCircle(lineInk, 4.6f, Offset(xs[0], ys[0]))
            } else {
                drawPath(
                    Path().apply {
                        moveTo(xs[0], ys[0])
                        for (i in 1 until n) {
                            if (cuts.contains(i)) moveTo(xs[i], ys[i]) else lineTo(xs[i], ys[i])
                        }
                    },
                    lineInk, style = Stroke(2.4f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }
            drawMaLine(avg, x, y, avgInk)
            // 末笔柔光 + 十字光标（都取同一个 xs / ys，读数与光标不可能指到别处）
            drawCircle(lineInk.copy(alpha = 0.20f), 9f, Offset(xs[n - 1], ys[n - 1]))
            drawCircle(scheme.surface, 5.4f, Offset(xs[n - 1], ys[n - 1]))
            drawCircle(lineInk, 4.6f, Offset(xs[n - 1], ys[n - 1]))
            if (hover in points.indices) {
                val ink = scheme.onSurfaceVariant.copy(alpha = 0.85f)
                val cx = xs[hover]
                val hy = ys[hover]
                drawLine(ink, Offset(cx, top), Offset(cx, bottom), 1.4f, pathEffect = dash)
                drawLine(ink, Offset(0f, hy), Offset(w, hy), 1.2f, pathEffect = dash)
                drawCircle(scheme.surface, 6.2f, Offset(cx, hy))
                drawCircle(scheme.onSurface, 4.6f, Offset(cx, hy))
            }
        }
    }
}

/** 一段填充：从基线起来、沿现价走过去、回落到基线，再闭合（缺口两端各自成段，中间不连） */
private fun DrawScope.appendFill(
    path: Path,
    xs: FloatArray,
    ys: FloatArray,
    from: Int,
    to: Int,
    yBase: Float
) {
    if (to <= from) return
    path.moveTo(xs[from], yBase)
    path.lineTo(xs[from], ys[from])
    for (i in from + 1..to) path.lineTo(xs[i], ys[i])
    path.lineTo(xs[to], yBase)
    path.close()
}

@Composable
private fun RowScope.MinuteVolume(
    points: List<MinutePoint>,
    vols: List<Double>,
    breaks: List<Int>,
    maxVol: Double,
    baseline: Double,
    hover: Int,
    onHover: (Int) -> Unit,
    up: Color,
    down: Color
) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    val n = points.size
    Box(
        Modifier.weight(1f).height(TrendVolumeHeight).pointerInput(n) {
            if (n == 0) return@pointerInput
            val w = size.width.toFloat()
            awaitEachGesture {
                val first = awaitFirstDown(requireUnconsumed = false)
                first.consume()
                onHover(indexForX(first.position.x, 0f, w, n))
                while (true) {
                    val move = awaitPointerEvent().changes.firstOrNull { it.pressed } ?: break
                    move.consume()
                    onHover(indexForX(move.position.x, 0f, w, n))
                }
            }
        }
    ) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val top = 4.dp.toPx()
            val bottom = size.height - 2.dp.toPx()
            if (n == 0 || w <= 1f || bottom <= top || maxVol <= 0.0) return@Canvas
            drawLine(c.grid, Offset(0f, bottom), Offset(w, bottom), 1f)
            val slot = slotWidth(0f, w, n)
            if (slot <= 0f) return@Canvas
            val barW = (slot * 0.66f).coerceIn(0.8f, 15f)
            for (i in points.indices) {
                val f = volumeFraction(vols.getOrElse(i) { 0.0 }, maxVol)
                if (f <= 0f) continue
                val h = (bottom - top) * f
                drawRect(
                    (if (minuteBarIsRising(points, i, baseline)) up else down)
                        .copy(alpha = if (i == hover) 0.95f else 0.6f),
                    Offset(slotCenterX(i, 0f, w, n) - barW / 2f, bottom - h),
                    Size(barW, h)
                )
            }
            // 分隔线和主图同一个 x，缺口两侧的量柱不会互相错开
            breaks.forEach { i ->
                if (i in 1 until n) {
                    val bx = (slotCenterX(i - 1, 0f, w, n) + slotCenterX(i, 0f, w, n)) / 2f
                    drawLine(
                        c.divider, Offset(bx, top), Offset(bx, bottom), 1.2f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 5f))
                    )
                }
            }
            if (hover in points.indices) {
                val cx = slotCenterX(hover, 0f, w, n)
                drawLine(
                    scheme.onSurfaceVariant.copy(alpha = 0.85f),
                    Offset(cx, top), Offset(cx, bottom), 1.4f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))
                )
            }
        }
    }
}

/** 分时读数：时间 / 现价 / 均价（美股写估算）/ 当分钟量 + 相对**基线**（昨收，取不到时是首笔）的涨跌 */
@Composable
private fun MinuteReadout(
    point: MinutePoint?,
    index: Int,
    total: Int,
    board: Board,
    unit: String,
    baselineLabel: String,
    delta: Pair<Double?, Double?>,
    avg: Double?,
    avgEstimated: Boolean,
    volume: Double,
    touched: Boolean,
    onReset: () -> Unit
) {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    if (point == null) {
        Text(
            "按住图表左右拖动，可以看每一分钟的现价、均价和那一分钟的成交量。",
            fontSize = 12.sp, lineHeight = 17.sp, color = scheme.onSurfaceVariant
        )
        return
    }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                (if (touched) "光标 " else "最新 ") + point.time,
                fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold,
                style = moneyStyle, maxLines = 1
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "第 ${index + 1}/$total 笔",
                fontSize = 10.sp, color = scheme.onSurfaceVariant, style = moneyStyle, maxLines = 1
            )
            Spacer(Modifier.weight(1f))
            if (touched) LinkText("回到最新", onClick = onReset)
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth()) {
            minuteCells(point, avg, avgEstimated, volume, board).forEach { (k, v) ->
                Column(Modifier.weight(1f)) {
                    Text(k, fontSize = 10.sp, lineHeight = 13.sp, color = scheme.onSurfaceVariant, maxLines = 1)
                    Text(v, fontSize = 13.sp, lineHeight = 17.sp, style = moneyStyle, maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("较$baselineLabel ", fontSize = 11.sp, color = scheme.onSurfaceVariant)
            val d = delta.first
            val p = delta.second
            Text(
                if (d == null || p == null) "—"
                else "${if (isRising(d)) "+" else "−"}$unit${publicPrice(abs(d), board)}（${signedPct(p)}）",
                fontSize = 13.sp, style = moneyStyle, fontWeight = FontWeight.SemiBold, maxLines = 1,
                color = if (p == null) scheme.onSurfaceVariant
                else if (isRising(p)) Color(0xFFD0483C) else c.positive
            )
            Spacer(Modifier.weight(1f))
            Text(
                volumeText(volume) + " " + volumeUnit(board),
                fontSize = 11.sp, style = moneyStyle, color = scheme.onSurfaceVariant, maxLines = 1
            )
        }
    }
}

@Composable
private fun MinuteLoading() {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.4.dp)
        Spacer(Modifier.height(10.dp))
        Text("正在取当日分时…", fontSize = 13.sp, color = scheme.onSurfaceVariant)
        Text(
            "逐分钟成交从公开行情接口取（美股走 usMinute，A股 / 港股走 minute）；" +
                    "只把代码发出去，你记的任何数字都不出去",
            fontSize = 11.sp, lineHeight = 16.sp, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center
        )
    }
}

/** 「没有分时数据」和「网络不通」是两件事：这里说前者，照样给一个能点的重试 */
@Composable
private fun MinuteNoData(reason: String, onRetry: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        EmptyState(
            "🕘", "这个标的没有当日分时",
            "非交易日、当天全天停牌、已退市时接口只给一个空壳；空壳画不出线，也不该画一条出来骗人"
        )
        Text(
            reason, fontSize = 12.sp, lineHeight = 18.sp, color = scheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp)
        )
        Spacer(Modifier.height(10.dp))
        PrimaryButton("↻ 再取一次", onClick = onRetry)
        Text(
            "没有分时不影响看历史：上面切到「日曲线」或「K线」是另一条链路。",
            fontSize = 11.sp, lineHeight = 16.sp, color = scheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun MinuteFailure(reason: String, onRetry: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        EmptyState(
            "📡", "分时没取到",
            "这一步要联网，读的是公开行情；取不到就空着说一声，绝不画一条假的分时线冒充今天"
        )
        Text(
            reason, fontSize = 12.sp, lineHeight = 18.sp,
            color = scheme.error, modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp)
        )
        Spacer(Modifier.height(10.dp))
        PrimaryButton("↻ 重新取", onClick = onRetry)
    }
}

@Composable
private fun TrendLoading(mode: TrendMode) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.4.dp)
        Spacer(Modifier.height(10.dp))
        Text("正在取${mode.label}数据…", fontSize = 13.sp, color = scheme.onSurfaceVariant)
        Text(
            "先查行情快照，再取日 K 线；只把代码发给公开行情接口，你记的任何数字都不出去",
            fontSize = 11.sp, lineHeight = 16.sp, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun TrendFailure(reason: String, onRetry: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        EmptyState("📡", "走势没取到", "这一步需要联网，读的是公开行情；取不到就空着，不会画一条假曲线")
        Text(
            reason, fontSize = 12.sp, lineHeight = 18.sp,
            color = scheme.error, modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp)
        )
        Spacer(Modifier.height(10.dp))
        PrimaryButton("↻ 重新取", onClick = onRetry)
    }
}

@Composable
private fun TrendInsufficient(bars: List<Candle>, board: Board, onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        EmptyState(
            "📉", "日线不足，画不出走势",
            "接口只返回了 ${bars.size} 根日线（少于 2 根，涨跌没法比）。" +
                    "刚上市、长期停牌，或这只标的的历史行情不在接口里时会这样。"
        )
        bars.firstOrNull()?.let { b ->
            Text(
                "唯一能确认的一根：${b.date} 收 ${publicPrice(b.close, board)}",
                fontSize = 12.sp, lineHeight = 17.sp, style = moneyStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp)
            )
        }
        Spacer(Modifier.height(10.dp))
        // 只回了一根也可能是接口那次就给了一根，清空缓存重新取一次也许就有整段历史
        PrimaryButton("↻ 重新取", onClick = onRetry)
    }
}

/** 周期切完只剩 0 / 1 根：说明原因并给一个能点的「改成全部」，不是把空白图丢给用户 */
@Composable
private fun TrendNarrowRange(visible: List<Candle>, range: TrendRange, total: Int, onWiden: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        val span = when {
            visible.isEmpty() -> "${range.label}里一根日线都没有（这段时间休市 / 停牌，或历史起点比它还晚）"
            else -> "${range.label}里只有 ${visible.size} 根日线（${visible.first().date}）"
        }
        Text(
            "$span，凑不齐两根就没法画涨跌。这只标的一共取到 $total 根。",
            fontSize = 12.sp, lineHeight = 18.sp, color = scheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        PrimaryButton("改成「全部」看看", onClick = onWiden)
    }
}

/** 口径说明：不写这几句，「K 线」会被当成用户当年的真实成交价，「分时」会被当成全天收盘 */
@Composable
private fun TrendFootnotes() {
    val c = appColors
    val scheme = MaterialTheme.colorScheme
    CardShell(radius = 20.dp, padding = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.width(4.dp).height(22.dp).clip(CircleShape)
                    .background(Brush.verticalGradient(listOf(c.heroTop, c.accentTop)))
            )
            Spacer(Modifier.width(8.dp))
            Text("口径说明", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "· 价格是查询时刻的快照：交易时段内是盘中价，非交易时段是上一个交易日的收盘价，" +
                    "和券商账户里的实时价可能差几分。\n" +
                    "· 「分时」是当日逐分钟成交（一分钟一笔），默认就落在这里。A股 / 港股按 minute 端点取，" +
                    "美股按 usMinute 端点取；接口给的成交量、成交额都是**累计**值，" +
                    "副图那根柱子是相邻两笔相减出来的每分钟增量。\n" +
                    "· 分时的均价线：A股 / 港股用 累计成交额 ÷（累计成交量 × 每手股数）真实计算——" +
                    "实测沪深主板 1 手 = 100 股、科创板接口直接给股、可转债 1 手 = 10 张，不换算这条线会整条飘高 10~100 倍；" +
                    "算出来落不到当日价格区间里时直接写明算不出，不画一条错的线。" +
                    "美股 usMinute 接口没有成交额，那条线是按每分钟成交量加权的**估算值**，" +
                    "界面上写明「均价(估算)」，不冒充真实均价。\n" +
                    "· 分时图的横轴按分钟序号均分，午休和停牌造成的缺口压缩掉并画竖虚线隔开；" +
                    "纵轴以昨收为中心上下对称，所以涨 3% 和跌 3% 一样高。没取到昨收时基线退回首笔价，页面会写明。\n" +
                    "· 非交易日、全天停牌、已退市的标的没有分时数据，页面直接说明而不是画一条平线；" +
                    "上午收盘后打开，写的也是「这条线还不是完整一天」。\n" +
                    "· A股 / 场内基金的历史行情是**前复权**（qfqday）口径，除权除息会往前调整，" +
                    "所以曲线上的价不等于当年的真实成交价；港股 / 美股 / 可转债返回的是 day 字段。\n" +
                    "· 成交量单位：A股、基金、可转债按「手」，港股、美股按「股」，接口原样展示，不做换算。\n" +
                    "· 「全部」是接口能给的最近 800 根日线（约三年多），不是这只标的上市至今的整条历史。\n" +
                    "· 这一页只有公开行情，不显示你的买入成本、市值与盈亏；顶栏「🙈 隐藏金额」管不到这里，" +
                    "因为它本来就没有账户金额。\n" +
                    "· 行情由公开接口提供，仅供参考，不构成投资建议。",
            fontSize = 11.sp, lineHeight = 17.sp, color = scheme.onSurfaceVariant
        )
    }
}
