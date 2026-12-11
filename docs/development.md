# 开发、架构与验收指南

> 对应版本：`0.1.11`（`versionCode 12`）。本文档说明固定工具链、目录与模块职责、数据持久化、扫描与汇率策略以及构建验收步骤。

## 1. 工具链与依赖

- **语言与构建**：Kotlin 2.1.20、Android Gradle Plugin 8.9.2、Gradle 8.11.1。
- **JDK 与 SDK**：JDK 21、`compileSdk` / `targetSdk` 35、Build Tools 35.0.0、`minSdk` 26（Android 8.0）。
- **运行时零第三方依赖**：`app` 仅使用原生 Android Activity / View、SQLiteOpenHelper 与 `org.json` / `HttpURLConnection`；`core` 为纯 Kotlin JVM 模块。
- **测试依赖**：`core` 仅在测试期依赖 JUnit 4.13.2 与 Gson 2.12.1（用于读取仓库合成 JSON 样例）；`app` 设备测试使用系统内置 `android.test.InstrumentationTestRunner`。

## 2. 构建与测试

配置好 JDK 21 与 Android SDK（Platform 35 / Build Tools 35.0.0）后执行：

```bash
export ANDROID_HOME=/path/to/android-sdk
./gradlew :core:test :app:assembleDebug :app:lintDebug :app:assembleDebugAndroidTest
```

- **APK 输出**：`app/build/outputs/apk/debug/app-debug.apk`。
- **签名说明**：构建任务 `prepareDebugKeystore` 会在 Git 忽略的 `private/debug.keystore` 自动生成本地 debug 签名密钥。不同环境重新生成的签名不同；设备覆盖安装保留本地账本需复用同一签名，切勿先卸载。
- **校验和**：已发布的验证包位于 [`downloads/`](../downloads/)，校验值记录在 [`downloads/SHA256SUMS`](../downloads/SHA256SUMS)。

## 3. 仓库结构与模块分层

```text
.
├── core/                      # 纯 Kotlin 领域逻辑与 JVM 单元测试
│   └── src/main/kotlin/local/boc/ledger/
│       ├── Models.kt          # 领域模型（Kind, AccountKind, Category, Money, BodyDate, Event, Entry, Link）
│       ├── BocParser.kt       # 解析器 v4：7 类中行短信严格整条匹配、金额与币种校验
│       ├── CurrencySupport.kt # 基于 java.util.Currency 的 ISO 币种单位位数查询
│       ├── SmsDate.kt         # 借记卡缺年日期的北京时间最近已发生日期推断
│       ├── Accounting.kt      # 分币种汇总与手动/自动关联校验（防止超额冲销）
│       ├── AutoAssociation.kt # 同商户同金额最早可冲销消费自动匹配
│       ├── Billing.kt         # 账单日、还款日、账期归属与外币折 USD / 最新折 CNY 估算
│       ├── CreditReference.kt # 单笔信用卡外币交易的历史美元参考换算
│       ├── Dashboard.kt       # 首页借记卡资金流汇总与各卡最新短信余额快照
│       └── Spending.kt        # 支出净额与收入分类统计口径计算
├── app/                       # 原生 Android 应用与设备测试
│   └── src/main/kotlin/local/boc/ledger/
│       ├── MainActivity.kt    # Activity 生命周期、核心状态、导航栈、扫描/汇率异步调度
│       ├── LedgerUi.kt        # 配色、基础原生控件构建器、交易行与参考估算文案格式化
│       ├── LedgerScreens.kt   # 概览、流水、统计、信用卡、核对关联、设置与规则六屏渲染
│       ├── LedgerDialogs.kt   # 详情、人工修正、分类、搜索、日期、账单/还款、规则与工具弹层
│       ├── LedgerSheet.kt     # 统一底部圆角弹层（LedgerSheet）与自定义选择器（LedgerSpinner）
│       ├── LedgerIcon.kt      # 自绘线性图标
│       ├── LedgerArrow.kt     # 自绘方向箭头
│       ├── SpendingChart.kt   # 自绘分类环图与分段趋势图
│       ├── LedgerDb.kt        # SQLite v4 持久化（sms, links, audit, 分类与商户规则）
│       ├── EventJson.kt       # Event / Money / BodyDate 的轻量原生 JSON 序列化
│       ├── SmsImport.kt       # 收件箱历史/增量扫描、广播唤醒（SmsWakeReceiver）与 JobScheduler（SmsScanJob）
│       └── FxRates.kt         # Frankfurter v2 公开汇率客户端、ECB 优先选源与 fx-cache.db v2 缓存
├── fixtures/                  # 脱敏合成短信与币种样例（synthetic/ 打包进 app assets）
├── docs/                      # 需求、模板、开发指南、路线图与当前版本预览截图
├── downloads/                 # 已校验的 debug 安装包与 SHA256SUMS
└── CHANGELOG.md               # 0.1.0–0.1.11 版本变更记录
```

## 4. 存储、迁移与隔离

- **主账本与演示账本隔离**：个人账本存于 `ledger.db`，合成演示存于独立 `demo.db`（对应的账单日与规则配置也分别保存在 `billing` / `billing-demo` 与 `rules` / `rules-demo`）。重复加载演示样例保持幂等。
- **账本数据库版本（`LedgerDb` v4）**：
  - `v1`：`sms`、`links`、`audit` 表。
  - `v2`：支出分类、人工分类标签、商户规则及防自动重绑标记。
  - `v3`：首次打开旧账本时自动重识别旧版未识别、未人工修正、未排除且无关联的借记卡收入记录（解析器升至 `v4`）。
  - `v4`：新增 `income_categories` 表与默认收入分类（工资、奖金、公积金、利息、其他收入）。
- **汇率缓存数据库（`FxCache` v2，`fx-cache.db`）**：独立于账本保存公开参考报价、有效日、来源、到期时间与失败冷却；`v2` 迁移自动失效旧的非 ECB 单一来源缓存与失败记录。
- **备份策略**：应用在 Manifest 中禁用系统自动备份；卸载会删除本地账本（当前尚无导出与备份恢复功能）。

## 5. 短信读取、幂等与后台策略

- **来源唯一键**：带长度前缀的 `provider ID / sender / body / received / sub_id`（加正式/演示命名空间）的 SHA-256 唯一索引；同一提供方记录重复扫描幂等，不同提供方 ID 的同正文短信不会强行合并。
- **自动扫描闭环**：
  - 首次授予 `READ_SMS` 后自动全量扫描现存中行候选短信（`sender == "95566"` 或正文含 `【中国银行】`）；已有起始范围、水位及主动暂停状态会保留。
  - 前台注册系统短信库 `ContentObserver`，变动合并约 2 秒后触发补扫；回到应用自动增量补扫（从成功水位回溯 24 小时，完整成功后才推进水位）。
  - `SMS_RECEIVED` 广播**仅唤醒 `JobScheduler` 任务，不直接写入广播正文**；按约 2 秒、10 秒、30 秒三次有界重扫，统一以系统收件箱（含多段拼接）为唯一输入。
  - 厂商后台限制、权限撤销或强行停止可能导致后台延迟，下次打开应用自动补扫恢复；工具菜单支持暂停/恢复与可选历史范围补读。

## 6. 权限与隐私边界

| 权限 | 用途与边界 |
| --- | --- |
| `READ_SMS` | 读取系统收件箱中的中行候选短信；不修改或删除系统短信；拒绝或撤销后仍可只读查看已有本地账目与合成演示 |
| `RECEIVE_SMS` | 接收新短信到达广播以唤醒延迟补扫；未授予时仍可通过前台监听和启动补扫正常工作 |
| `INTERNET` | 仅向固定 HTTPS 域名 `api.frankfurter.dev` 查询公开币对与日期（优先近 14 天内不晚于目标日的 ECB 报价，未覆盖币种用综合参考价）；**不发送短信正文、账户、商户、交易金额或用户标识**；演示模式不联网；历史报价缓存 30 天、最新报价缓存 1 小时、失败冷却 15 分钟，单次刷新上限 120 次请求 |

## 7. 真机验收清单

自动化测试仅使用仓库合成样例与模拟器；以下场景仍需在用户授权的真实 Android 8.0+ 设备上核对：

1. **空账本与合成演示**：不授短信权限打开空账本与合成演示，确认重复加载不重复记账、JPY 金额与信用卡退货展示正常、借记卡缺年推断符合短信时间。
2. **分类、规则与统计**：测试支出/收入单笔与批量分类、自定义分类、商户规则、人工修正与重解析保留，核对收入/支出环图与趋势切换。
3. **关联与冲销**：核对同商户同金额最早消费自动关联、无商户退货手动核对双侧原文、部分退款「其他金额」、超额拒绝与解除防重绑。
4. **外币与汇率**：核对信用卡人民币单列、外币交易日美元参考额、节假日参考日期标注、详情来源展示及离线缓存降级。
5. **实机短信与权限**：授短信权限导入真实小范围历史，核对重复导入幂等、强退重启保留、撤权只读与重授权补扫；验证多段长短信、双 SIM、后台限制及实际短信模板变体（切勿将真实短信或数据库提交至 Git）。
