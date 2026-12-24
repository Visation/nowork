package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.EmergencyTxn
import com.qoder.tangping.data.Repo
import com.qoder.tangping.data.Settings
import com.qoder.tangping.data.setSettings
import java.time.LocalDate
import kotlin.math.ceil

/**
 * v4.5：应急资金台账 —— 动用记原因、回款有记录，笔笔可查，支持搜索与分页。
 *
 * 台账是纯记账层：统计口径全部在这里算（目标额、已动用、已回款、净占用、剩余可用），
 * 界面上「显示什么」和「算出什么」共用同一批纯函数，方便 JVM 单测钉死。
 * 台账**不自动改动资产条目，也不进躺平推演** —— 应急金在推演里仍是「预留 N 个月开销」的口径；
 * 要让资产数字跟着真实减少，用「收支」页的挂池支出另记一笔（两边各自记，不会双算，
 * 因为台账这边根本不碰账本数字）。
 */

/** 台账汇总（全部单位：元） */
data class EmergencyStats(
    /** 应急金目标额（配置里的固定金额，或 N 个月家庭开销） */
    val target: Double,
    val spent: Double,
    val repaid: Double,
    val spendCount: Int,
    val repayCount: Int
) {
    /** 净占用 = 已动用 − 已回款（可为负：回款补得比动用的还多） */
    val netUsed get() = spent - repaid
    /** 剩余可用 = 目标 − 净占用，夹在 [0, 目标]：超额回款只是多补的钱，不让「可用」虚超目标 */
    val remaining get() = (target - netUsed).coerceIn(0.0, target)
    /** 已用比例（目标为 0 时 null，界面显示「—」） */
    val usedPct get() = if (target > 0.0) (netUsed / target).coerceIn(0.0, 99.99) else null
}

fun AppData.emergencyStats(): EmergencyStats {
    val s = settings
    var spent = 0.0
    var repaid = 0.0
    var sc = 0
    var rc = 0
    emergencyLedger.forEach { t ->
        if (t.isExpense) { spent += t.amount; sc++ } else { repaid += t.amount; rc++ }
    }
    return EmergencyStats(emergencyOf(s), spent, repaid, sc, rc)
}

/** 记一笔（动用 / 回款）的输入校验；行内即时提示，非法时界面拦住保存 */
fun emergencyTxnProblem(
    amount: Double,
    reason: String,
    date: String,
    today: LocalDate
): String? = when {
    amount <= 0.0 || !amount.isFinite() -> "金额要大于 0 —— 动用 / 回款都填正数"
    reason.isBlank() -> "原因必填 —— 至少写清「为什么动 / 谁补回来的」"
    parseStartDate(date) == null -> "日期没认出来，写成 2026-12-24（分隔符可用 - / .）"
    parseStartDate(date)!!.isAfter(today) -> "发生日期还在今天之后，改成实际日期"
    else -> null
}

/** 台账筛选条件（v4.5） */
data class EmergencyQuery(
    /** 关键字：匹配原因 / 备注 / 日期 / 金额数字 */
    val text: String = "",
    /** 0 = 全部，1 = 只看动用，2 = 只看回款 */
    val type: Int = 0,
    /** 页码从 0 起 */
    val page: Int = 0
)

const val EMERGENCY_PAGE_SIZE = 10

/**
 * 按关键字 + 类型过滤并按日期倒序（同日期新记录在前）。
 * 关键字匹配：原因 / 备注包含（忽略大小写），日期串包含，金额取整串包含（「3000」命中 3000.0）。
 */
fun emergencyFilter(ledger: List<EmergencyTxn>, q: EmergencyQuery): List<EmergencyTxn> {
    val kw = q.text.trim()
    // 先整体倒序：原表是追加序，倒过来后「同日期新记录在前」由稳定排序保留
    val base = ledger.filter { t ->
        when (q.type) {
            1 -> t.isExpense
            2 -> !t.isExpense
            else -> true
        }
    }.reversed().sortedByDescending { it.date }
    if (kw.isEmpty()) return base
    return base.filter { t ->
        t.reason.contains(kw, ignoreCase = true) ||
                t.note.contains(kw, ignoreCase = true) ||
                t.date.contains(kw) ||
                t.amount.toLong().toString().contains(kw) ||
                t.amount.toString().contains(kw)
    }
}

/** 过滤后的总页数（至少 1 页，空表也是 1 页空列表，界面好写） */
fun emergencyPageCount(items: Int): Int =
    ceil(items / EMERGENCY_PAGE_SIZE.toDouble()).toInt().coerceAtLeast(1)

/** 取某一页；页码越界自动夹到合法范围（筛选后条数变少时不会白屏） */
fun emergencyPageItems(items: List<EmergencyTxn>, page: Int): List<EmergencyTxn> {
    if (items.isEmpty()) return emptyList()
    val p = page.coerceIn(0, emergencyPageCount(items.size) - 1)
    val from = p * EMERGENCY_PAGE_SIZE
    return items.subList(from, minOf(from + EMERGENCY_PAGE_SIZE, items.size))
}

/** 落库：记一笔 */
fun Repo.addEmergencyTxn(t: EmergencyTxn) = edit { it.copy(emergencyLedger = it.emergencyLedger + t) }

/** 落库：删一笔（记错了撤销用） */
fun Repo.removeEmergencyTxn(id: String) =
    edit { d -> d.copy(emergencyLedger = d.emergencyLedger.filterNot { it.id == id }) }

/** 顺手把应急目标改了（台账卡片「改目标」入口走配置，这里只留给测试与后续入口复用） */
fun Repo.setEmergencyFund(amount: Double) = setSettings { it.copy(emergencyFund = amount) }
