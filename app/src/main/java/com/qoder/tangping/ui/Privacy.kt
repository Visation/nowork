package com.qoder.tangping.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.qoder.tangping.data.Repo
import com.qoder.tangping.data.setSettings

/**
 * 金额隐藏开关（v2.7）。
 *
 * 运行期只有这一个状态来源：所有金额格式化函数都读它，所以四个页面、图表、逐年表、
 * 分享出去的报表图片会同时生效；[com.qoder.tangping.data.Settings.hideAmounts] 只是它的落盘镜像。
 * **百分比不受影响**——盈亏比例、完成度、涨跌幅照常显示。
 */
object Privacy {
    const val MASK = "••••"

    var hideAmounts by mutableStateOf(false)

    /** 隐藏时把金额替换成掩码；百分比不走这里 */
    fun amount(text: String): String = if (hideAmounts) MASK else text
}

/** 顶栏眼睛按钮 / 配置页开关共用：翻转并落盘 */
fun toggleHideAmounts(repo: Repo) {
    Privacy.hideAmounts = !Privacy.hideAmounts
    val hidden = Privacy.hideAmounts
    repo.setSettings { it.copy(hideAmounts = hidden) }
}