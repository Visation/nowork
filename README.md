# 我要躺平 (TangPing)

一个**纯本地存储**的安卓记账 / 躺平测算 App：算「我攒到多少钱、几岁可以不上班」，顺带把股票持仓的市值和盈亏管起来。

所有账目数据只存在手机本机（应用私有目录里的一个 JSON 文件），**不上传任何服务器**。整个 App 只有两件事会联网：查股票现价、看股价走势（走腾讯的公开行情接口），发出去的只有股票代码。

- 包名 `com.qoder.tangping`（v1.4 由「躺平计划」改名，包名没变，可直接覆盖安装、数据不动）
- 最低 Android 8.0（API 26），目标 API 35
- 当前版本 **v4.0（versionCode 32）**
- 技术栈：Kotlin + Jetpack Compose (Material 3) + kotlinx.serialization
- **零第三方图表 / 数据库 / 网络框架**：所有图表都是 Compose Canvas 手绘

## 它能做什么

**躺平测算**

- 三池模型推演（现金 / 理财 / 股票），给出「最早几岁敢停」「每月最多能花多少」「按现在节奏几岁够上目标线」
- 攒钱策略反解：想提前 N 年躺平，每月 / 每年还得再多攒多少
- 额外收支（房贷、房租、退休金、一次性买车）按 **每月 / 每季度 / 每年 / 一次性** 发生，还能设起始时间与持续时长；这些都会真实改动「几岁够上目标线」
- 城市预设目标线 / 自定义目标；目标线固定名义值，不随通胀漂移
- 新手引导：第一次打开时用几个问题把配置和起步资金填好

**资产与股票**

- 资产按类目记（银行 / 支付宝 / 股票 / 自定义类目），支持每月自动新增、年化、单利 / 复利 / 不计息
- 银行储蓄、理财可填**存入日期**：今日 / 本周 / 本月 / 本年收益按**真实持有天数**计提，到期日按真实日历推算并提示还剩几天
- 股票填代码自动查现价（A股 / 科创板 / 创业板 / 港股 / 美股 / ETF / LOF / 可转债），代码写法容错强（中文输入法全角、`HK:` / `HK.` / `-HK`、粘贴带名字都能认）
- 股票汇总按 **A股 / 港股 / 美股** 分块算收益，每块同时给「折人民币」和「原币」两份数，各市场加起来 == 类目合计
- 汇总页一张**时间轴主图**：成本线（水平直线）+ 每日市值折线 + 每日盈亏柱（从 0 基线起量，红涨绿跌），按住拖动出十字光标读数
- 走势页：**分时 / 日曲线 / K线** 三种画法，MA5 / MA20 / 均价线 / 成交量副图可开关，十字光标读数
- 清仓时成交单价可以自己填，回款 / 盈亏 / ±20% 偏离提示实时重算

**隐私与分享**

- 打开应用要过系统指纹验证；删除自定义类目要第二次验证（指纹由系统保管，App 只拿到通过与否）
- 顶栏 👁 一键隐藏所有金额（百分比照常显示）
- 📤 一键生成报表长图并分享，隐藏金额时图片里只剩百分比
- 备份 / 恢复：导出 JSON 到文件，再导回来；旧版本的数据文件能直接读

**展示口径（v4.0）**

所有展示出来的数字统一 **四舍五入保留三位小数**，元 / 万 / 亿 / 原币 / 百分比同一个口径（末尾 0 保留）。**计算层一位都不提前舍**——舍入只发生在 `ui/Format.kt` 那一层，输入框回填保持你填的原精度。

## 自己构建

需要 JDK 17+ 与 Android SDK（`platforms;android-35`、`build-tools;35.0.0`）。

```bash
echo "sdk.dir=/你的/android-sdk" > local.properties

gradle assembleDebug        # 产物：app/build/outputs/apk/debug/app-debug.apk
gradle testDebugUnitTest    # 441 个用例 / 23 个 suite
gradle lintDebug
```

也可以用 Android Studio 直接打开本目录 Sync + Run。

## 代码结构

```
app/src/main/java/com/qoder/tangping/
├── MainActivity.kt          主题、底部导航、页面切换 + 指纹闸门
├── security/                LockGate（拉起系统验证）/ LockSession（锁状态机，可单测）
├── data/                    AppData（数据模型 + 本地 JSON 原子写 / 镜像 / 旧数据迁移 + Repo）
│                            Backup（导出 / 恢复 JSON，无需存储权限）
├── domain/                  全部测算与口径，纯函数、不 import Compose、不读时钟（today 由调用方注入）
│   ├── Plan.kt              三池推演、推荐躺平岁数、攒钱策略反解、stockSummary
│   ├── Gains.kt             今日 / 本周 / 本月 / 本年收益、真实持有天数计息
│   ├── StockGroups.kt       股票按 A股 / 港股 / 美股分账
│   ├── StockCharts.kt       图表共用的值轴与回溯曲线
│   ├── StockTimeline.kt     时间轴主图的数据层（成本线 / 市值线 / 盈亏柱 / 十字光标）
│   ├── Funding.kt           清仓与买入资金来源、自定义清仓单价
│   ├── FlowWindow.kt        额外收支的起始时间 / 持续时长换算
│   ├── Quote.kt / Trend.kt  代码识别、行情解析、分时 / 日 K / 均线 / 像素↔下标
│   ├── Onboarding.kt        新手引导的判断
│   └── Lock.kt              指纹锁判定
└── ui/                      Compose 页面与组件
    ├── Format.kt            展示专用格式化（三位小数 HALF_UP + 金额掩码），可单测
    ├── Privacy.kt           隐藏金额开关（唯一状态来源）
    ├── Report.kt / ReportImage.kt / ReportShare.kt   报表内容、长图绘制、分享预览
    ├── Common.kt / Theme.kt 通用组件与配色
    └── *Screen.kt           总览 / 资产 / 现金流 / 走势 / 配置 / 引导 / 锁屏
```

测试在 `app/src/test/java/com/qoder/tangping/` 下，与源码目录一一对应，全部是 JVM 单测（不需要真机或模拟器）。

## 数据存在哪

| 路径 | 内容 |
| --- | --- |
| `/data/data/com.qoder.tangping/files/tangping/data.json` | 主数据文件，每次改动实时写入（先写 `.tmp` 再 rename，避免写一半损坏） |
| `Android/data/com.qoder.tangping/files/backup/tangping-latest.json` | 每次保存的镜像副本，文件管理器 / 数据线可直接拷走 |

真出事时的救急顺序：`data.prev.json` → 镜像副本 → 自己导出的备份。

## 权限

| 权限 | 用途 |
| --- | --- |
| `INTERNET` / `ACCESS_NETWORK_STATE` | 只用于查股票现价与走势（腾讯公开行情接口 `qt.gtimg.cn` / `web.ifzq.gtimg.cn`） |
| `USE_BIOMETRIC` | 打开应用与删除类目时的系统指纹验证 |

不申请存储权限：报表图片走 FileProvider 临时授权，备份走 SAF 选文件。

## 已知限度

开发环境没有模拟器也没有 `/dev/kvm`，**所有 UI 结论都来自静态读代码 + 字符宽度估算 + 纯函数单测，没有做过真机或截图验证**。图表排版在系统字体放大时的表现需要真机确认。详见 `docs/详细说明.md` 里各版本小节的「限度」段落。

## 详细说明

历次版本的需求原文、口径推导、测试清单与踩坑记录都在 **[docs/详细说明.md](docs/详细说明.md)**（很长，按版本从新到旧排列，v4.0 在最前面）。
