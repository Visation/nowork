package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.EmergencyTxn
import com.qoder.tangping.data.Settings
import com.qoder.tangping.data.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * v4.5：应急资金台账 —— 动用 / 回款逐笔记原因，汇总、搜索、筛选、分页全是纯函数。
 *
 * 锁住：净占用 = 动用 − 回款；剩余可用下限 0；已用比例目标为 0 时给 null（界面显示「—」）；
 * 搜索匹配原因 / 备注 / 日期 / 金额（忽略大小写）；日期倒序且同日新记录在前；
 * 每页 10 条、越界页码自动夹回；校验拦截空原因 / 未来日期 / 非法金额；旧 JSON 缺键读入空表。
 */
class EmergencyLedgerTest {

    private val s = Settings(perCapitaMonthlyCost = 3000.0, householdSize = 2, emergencyMonths = 6)

    private fun txn(expense: Boolean, amount: Double, reason: String, date: String, note: String = "") =
        EmergencyTxn(isExpense = expense, amount = amount, reason = reason, date = date, note = note)

    private fun dataOf(vararg t: EmergencyTxn, st: Settings = s) =
        AppData(settings = st, emergencyLedger = t.toList())

    // ===== 汇总 =====

    @Test
    fun statsSumSpendRepayAndRemaining() {
        val d = dataOf(
            txn(true, 8000.0, "住院自费段", "2026-10-05"),
            txn(true, 2000.0, "水管维修", "2026-11-02"),
            txn(false, 5000.0, "年终奖补回", "2026-12-01")
        )
        val st = d.emergencyStats()
        assertEquals(36_000.0, st.target, 1e-9)          // 3000 × 2 人 × 6 月
        assertEquals(10_000.0, st.spent, 1e-9)
        assertEquals(5000.0, st.repaid, 1e-9)
        assertEquals(5000.0, st.netUsed, 1e-9)
        assertEquals(31_000.0, st.remaining, 1e-9)
        assertEquals(2, st.spendCount)
        assertEquals(1, st.repayCount)
        assertEquals(5000.0 / 36_000.0, st.usedPct!!, 1e-9)
        // 固定应急金优先于「月数 × 开销」
        val fixed = dataOf(st = Settings(emergencyFund = 50_000.0))
        assertEquals(50_000.0, fixed.emergencyStats().target, 1e-9)
    }

    @Test
    fun emptyLedgerStillReportsTarget() {
        val st = dataOf().emergencyStats()
        assertEquals(36_000.0, st.target, 1e-9)
        assertEquals(0.0, st.netUsed, 1e-9)
        assertEquals(st.target, st.remaining, 1e-9)
        assertEquals(0.0, st.usedPct!!, 1e-9)
        // 没设目标（开销为 0 且没填固定金）→ 比例 null，界面不写假百分比
        assertNull(dataOf(st = Settings(perCapitaMonthlyCost = 0.0)).emergencyStats().usedPct)
    }

    @Test
    fun repayCanExceedSpend() {
        val st = dataOf(
            txn(true, 1000.0, "临时垫付", "2026-09-01"),
            txn(false, 3000.0, "理赔到账", "2026-12-10")
        ).emergencyStats()
        assertEquals(-2000.0, st.netUsed, 1e-9)
        assertEquals("剩余夹到目标，不出 38000 的虚高", 36_000.0, st.remaining, 1e-9)
        assertEquals("比例夹在 0 起", 0.0, st.usedPct!!, 1e-9)
    }

    // ===== 搜索 / 筛选 / 排序 =====

    private val many = listOf(
        txn(true, 3000.0, "Hospital 住院", "2026-01-10", note = "骨科"),
        txn(true, 3200.0, " car repair 车损", "2026-02-10"),
        txn(false, 3000.0, "年终奖补回", "2026-02-10"),
        txn(true, 800.0, "门锁更换", "2026-03-01", note = "3003 门牌")
    )

    @Test
    fun searchBehavesPerField() {
        assertEquals(listOf("Hospital 住院"), emergencyFilter(many, EmergencyQuery(text = "住院")).map { it.reason })
        assertEquals(listOf("Hospital 住院"), emergencyFilter(many, EmergencyQuery(text = "骨科")).map { it.reason })
        // 忽略大小写
        assertEquals(listOf("Hospital 住院"), emergencyFilter(many, EmergencyQuery(text = "hospita")).map { it.reason })
        // 日期子串
        assertEquals(2, emergencyFilter(many, EmergencyQuery(text = "2026-02")).size)
        // 金额（整数串）：3000 命中两条 3000.0（动用与回款各一）
        assertEquals(2, emergencyFilter(many, EmergencyQuery(text = "3000")).size)
        // 备注里的数字串也能命中
        assertEquals(listOf("门锁更换"), emergencyFilter(many, EmergencyQuery(text = "3003")).map { it.reason })
        // 空关键字 = 全量
        assertEquals(4, emergencyFilter(many, EmergencyQuery(text = "  ")).size)
    }

    @Test
    fun typeFilterAndOrder() {
        // 只看动用：3 笔，按日期倒序
        val spend = emergencyFilter(many, EmergencyQuery(type = 1))
        assertEquals(3, spend.size)
        assertEquals("门锁更换", spend.first().reason)
        assertEquals(" car repair 车损", spend[1].reason)
        assertEquals("Hospital 住院", spend.last().reason)
        val repay = emergencyFilter(many, EmergencyQuery(type = 2))
        assertEquals(1, repay.size)
        assertEquals("年终奖补回", repay.single().reason)
        // 搜索 + 筛选叠加
        assertEquals(listOf("门锁更换"), emergencyFilter(many, EmergencyQuery(text = "门锁", type = 1)).map { it.reason })
        assertTrue(emergencyFilter(many, EmergencyQuery(text = "门锁", type = 2)).isEmpty())
    }

    // ===== 分页 =====

    @Test
    fun paginationWindowsAndClamps() {
        val big = (1..25).map { txn(true, it * 100.0, "第${it}笔", "2026-01-%02d".format((it % 28) + 1)) }
        assertEquals(3, emergencyPageCount(big.size))
        val all = emergencyFilter(big, EmergencyQuery())
        assertEquals(10, emergencyPageItems(all, 0).size)
        assertEquals(10, emergencyPageItems(all, 1).size)
        assertEquals(5, emergencyPageItems(all, 2).size)
        assertEquals("越界页夹回末页，不白屏", 5, emergencyPageItems(all, 9).size)
        assertEquals(0, emergencyPageItems(emptyList(), 3).size)
        assertEquals(1, emergencyPageCount(0))
    }

    // ===== 校验与落库 =====

    @Test
    fun validationGuardsEachEntry() {
        val today = LocalDate.of(2026, 12, 24)
        assertNotNull(emergencyTxnProblem(0.0, "住院", today.toString(), today))
        assertNotNull(emergencyTxnProblem(-5.0, "住院", today.toString(), today))
        assertNotNull(emergencyTxnProblem(1000.0, "  ", today.toString(), today))
        assertNotNull(emergencyTxnProblem(1000.0, "住院", "2026-13-40", today))
        assertNotNull("未来日期拦住", emergencyTxnProblem(1000.0, "住院", "2026-12-25", today))
        assertNull(emergencyTxnProblem(1000.0, "住院", "2026/12/20", today))
    }

    @Test
    fun legacyJsonWithoutLedgerLoadsEmptyAndRoundTrips() {
        val legacy = """
            {"settings":{"perCapitaMonthlyCost":3000.0},"entries":[],"cashFlows":[]}
        """.trimIndent()
        val d = Store.decode(legacy)!!
        assertTrue(d.emergencyLedger.isEmpty())
        val withTxns = d.copy(emergencyLedger = many)
        val back = Store.decode(Store.encode(withTxns))!!
        assertEquals(withTxns, back)
        assertEquals(4, back.emergencyLedger.size)
        assertEquals(many.first().reason, back.emergencyLedger.first().reason)
    }
}
