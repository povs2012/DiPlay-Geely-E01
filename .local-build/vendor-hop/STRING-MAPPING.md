# VendorCarHop 资源 ID → 语义 → 我们侧字符串 对照表

来源：官方 APK 反编译产物 `jadx-out\sources\com\shilapi\xcertplay\`
（`cmp_official-v050.apk.dex`，r8-map-id-1b0668…）。

## 0. 结论摘要（先读这一段）

1. **只有 `carhop\VendorCarHop.java` 含资源 ID 字面量。** 任务点名的其余文件
   （`carhop\` 下其它 6 个、`system\E01Goc*.java` / `Goc*.java`、`network\Car*.java`）
   经全量扫描 **一个 `21316xxxxx` 都没有**（`getString(` 与 `R.string.` 也无）。
   全部 41 处出现、37 个唯一 ID 都在 `VendorCarHop.java` 内，且是连续的
   2131624585–2131624622 一段（官方 strings.xml 里的一整块 hop 文案）。
2. **我们仓库（`D:\github\diplay\DiPlay-Geely-E01`）里没有任何一条与这 37 个 ID
   一一对应的 `R.string`。** 现有 `strings.xml` 只有 12 条固件页相关条目，且全部是
   **页面自己的话**（标题/按钮/状态标签），不是 hop 交给页面的卡片内容
   （title / state / detail / action.label / action.confirmation / steps）。
3. 任务里说的两个提交实际只加了 **6 条页面级字符串**，没有一条是 hop 卡片内容：
   - `d54f86f`：`close_app`、`maintenance_continue`、`maintenance_session_active`、`maintenance_working`
   - `f4dc5ea`：`permanent_takeover_title`、`permanent_takeover_description`
   - （另有 `36b60a0` 加了 `firmware_in_progress` / `_hint` / `firmware_finished` /
     `firmware_not_done` / `firmware_interrupted` / `_hint`；`70c4166` 加了
     `maintenance_busy_no_session`。这些同样是页面级。）
4. 因此：**37 个 ID 全部「无对应」**，重建时必须新增字符串。下表的「建议新增名」
   只是命名建议，不是现有资源；**不要**把它们当成已存在的 `R.string`。
5. 语义证据强度很高：`common\src\test\java\com\shilapi\xcertplay\FirmwarePageUiTest.kt`
   的 `FirmwareHop` 假实现里写死了官方文案的英文原文（title / state / 9 个 steps /
   3 个 action 的 label+confirmation），与反编译代码的 ID 选择逻辑逐条吻合。

> 说明：官方 APK 的 `resources.arsc` / `strings.xml` 不在本机（`jadx-out\resources`
> 为空，无 apk），所以**无法拿到官方英文原文**。下表「证据」列用的是
> `FirmwarePageUiTest.kt` 里重建作者按官方文案写定的字面量 + 反编译代码上下文。

---

## 1. 有可信对应的 ID

**无。0 条。** 现有 12 条固件页字符串与这 37 个 ID 无一可等价替换（见 §3 的近似项）。

---

## 2. 完整映射表（37 个 ID，全部「无对应」）

列说明：
- **我们侧候选 R.string**：`无对应`；`建议新增：xxx` 是命名建议，非现有资源。
- **置信度**：指「推断语义」的置信度（资源对应一律为「无」）。

| 官方ID | 出现位置(文件:行) | 推断语义 | 我们侧候选 R.string 名 | 置信度 | 证据 |
|---|---|---|---|---|---|
| 2131624585 | VendorCarHop.java:521 | `status()` 状态行：**无 SPP、但有 root**（`probeG.b==false && probeG.c==true`） | 无对应；建议新增 `firmware_status_root` | 高 | `j()`：`i = probeG.c ? 2131624585 : 2131624587`；`probeG.c` 来自 `E01RootProbe.RootAvailable` |
| 2131624586 | VendorCarHop.java:519 | `status()` 状态行：**SPP 已在监听**（`probeG.b==true`，`GocSppPresence.a()`） | 无对应；建议新增 `firmware_status_spp` | 高 | `if (probeG.b) i = 2131624586;`；测试 state 含「· SPP listening」 |
| 2131624587 | VendorCarHop.java:521 | `status()` 状态行：**既无 SPP 也无 root**（三元 else 分支） | 无对应；建议新增 `firmware_status_none` | 高 | 同上三元 `: 2131624587` |
| 2131624589 | VendorCarHop.java:295 | **install 动作的按钮 label**（`Action("install", label, …)`） | 无对应；建议新增 `firmware_action_install_label` | 高 | 测试 `ACTIONS[1].label = "Install the patched firmware"`；`Action("install", string6, string7, !z5, true)` |
| 2131624590 | VendorCarHop.java:297 | **install 动作的确认文案**（confirmation） | 无对应；建议新增 `firmware_action_install_confirm` | 高 | 测试 `ACTIONS[1].confirmation = "This replaces /system/bin/gocsdk on the head unit."` |
| 2131624591 | VendorCarHop.java:288 | **payload 动作的按钮 label**（主按钮，`primary=true`） | 无对应；建议新增 `firmware_action_payload_label` | 高 | 测试 `ACTIONS[0].label = "Use the new payload"`；`Action("payload", string4, string5, true, false)` |
| 2131624592 | VendorCarHop.java:290 | **payload 动作的确认文案** | 无对应；建议新增 `firmware_action_payload_confirm` | 高 | 测试 `ACTIONS[0].confirmation = "This restarts only the process this app put in place."` |
| 2131624593 | VendorCarHop.java:302 | **restore 动作的按钮 label** | 无对应；建议新增 `firmware_action_restore_label` | 高 | 测试 `ACTIONS[2].label = "Put the head unit's own firmware back"` |
| 2131624594 | VendorCarHop.java:304 | **restore 动作的确认文案** | 无对应；建议新增 `firmware_action_restore_confirm` | 高 | 测试 `ACTIONS[2].confirmation = "This puts the copy taken before the first install back."` |
| 2131624595 | VendorCarHop.java:259 | `Blocked` 原因：**ALREADY_CANDIDATE**（ordinal 3，已是 GEEKPLAY 候选固件） | 无对应；建议新增 `firmware_blocked_already_candidate` | 高 | `switch(blockedA.ordinal()) case 3: num = 2131624595`；`GocMaintenance.a()` 中 `GEEKPLAY → Blocked.ALREADY_CANDIDATE` |
| 2131624596 | VendorCarHop.java:256 | `Blocked` 原因：**NO_ROOT**（ordinal 2） | 无对应；建议新增 `firmware_blocked_no_root` | 高 | `case 2: num = 2131624596`；`!snapshot.a → Blocked.NO_ROOT` |
| 2131624597 | VendorCarHop.java:253 | `Blocked` 原因：**OPERATION_RUNNING**（ordinal 1，另一操作在跑） | 无对应；建议新增 `firmware_blocked_operation_running` | 高 | `case 1: num = 2131624597`；`if (z) return Blocked.OPERATION_RUNNING` |
| 2131624598 | VendorCarHop.java:265 | `Blocked` 原因：**REPLACED_WITHOUT_BACKUP**（ordinal 5） | 无对应；建议新增 `firmware_blocked_replaced_without_backup` | 高 | `case 5: num = 2131624598`；`REPLACED && backup!=ORIGINAL → Blocked.REPLACED_WITHOUT_BACKUP` |
| 2131624599 | VendorCarHop.java:268 | `Blocked` 原因：**TEMPORARY_RUNNING**（ordinal 6，临时态在跑） | 无对应；建议新增 `firmware_blocked_temporary_running` | 高 | `case 6: num = 2131624599`；`snapshot.k → Blocked.TEMPORARY_RUNNING` |
| 2131624600 | VendorCarHop.java:262 | `Blocked` 原因：**UNREADABLE**（ordinal 4，固件读不出/未知） | 无对应；建议新增 `firmware_blocked_unreadable` | 高 | `case 4: num = 2131624600`；`UNREADABLE/UNKNOWN → Blocked.UNREADABLE` |
| 2131624601 | VendorCarHop.java:282 | **detail 组合格式**：`getString(4601, blockedReason, detail)`，把「阻塞原因」与「细节」拼成一行 | 无对应；建议新增 `firmware_detail_format`（含 `%1$s`/`%2$s`） | 高 | `string3 = context.getString(2131624601, string3, str6)`；仅当两者都非空时拼接 |
| 2131624602 | VendorCarHop.java:232 | **卡片标题**（`CarBluetoothMaintenance.title`） | 无对应；建议新增 `firmware_card_title` | 高 | `String string = context.getString(2131624602)` → 构造函数第 1 参 `title`；测试 `title = "Head unit firmware"` |
| 2131624603 | VendorCarHop.java:435 | **payload 动作成功回执**（带 detail 参数） | 无对应；建议新增 `firmware_result_payload_ok` | 高 | `getString(2131624603, ((Success)result).a)`，仅 payload 分支 |
| 2131624604 | VendorCarHop.java:71,440,445,454,463 | **失败回执格式**（带 reason 参数）；5 处统一含义：install/restore 失败、payload 的 service-unavailable / transaction-failed / malformed-reply / command-failed | 无对应；建议新增 `firmware_result_failed`（含 `%1$s`） | 高 | 5 处均为 `getString(2131624604, <reason>)`；reason 如 `"root-service-unavailable"`、`"root-transaction:"+kind`、`"root-reply-malformed"` |
| 2131624605 | VendorCarHop.java:63 | **install/restore 成功回执**（带 `"launched"` 参数） | 无对应；建议新增 `firmware_result_ok`（含 `%1$s`） | 高 | `getString(2131624605, "launched")`，`GocFirmwareOutcome.Success` 分支 |
| 2131624606 | VendorCarHop.java:239 | **state 行：GEEKPLAY 候选固件、SPP 未监听**（三元 else 分支） | 无对应；建议新增 `firmware_state_geekplay` | 高 | `kind==GEEKPLAY → i = zBooleanValue ? 2131624607 : 2131624606`；`zBooleanValue = GocSppPresence.a()` |
| 2131624607 | VendorCarHop.java:239 | **state 行：GEEKPLAY 候选固件、SPP 已监听**（三元 then 分支） | 无对应；建议新增 `firmware_state_geekplay_spp` | 高 | 同上三元 then 分支 |
| 2131624608 | VendorCarHop.java:235 | **state 行：本 app 的候选 payload 正在运行（临时接管生效），且已装固件不是 GEEKPLAY 候选**（`z6 = z && kind != GEEKPLAY`） | 无对应；建议新增 `firmware_state_temporary_running` | 高 | `if (z6) i = 2131624608`；`z = snapshot.m`，`m` 由 `E01GocFirmware.c()` 赋值为 `pi.e(map.get("candidate_running"), "yes")` |
| 2131624609 | VendorCarHop.java:237 | **state 行：原厂固件**（`kind == ORIGINAL`） | 无对应；建议新增 `firmware_state_original` | 高 | `else if (kind == ORIGINAL) i = 2131624609` |
| 2131624610 | VendorCarHop.java:241 | **state 行：已被替换**（`kind == REPLACED`） | 无对应；建议新增 `firmware_state_replaced` | 高 | `else if (kind == REPLACED) i = 2131624610` |
| 2131624611 | VendorCarHop.java:243 | **state 行：未知**（`kind == UNKNOWN`，三元 then 分支） | 无对应；建议新增 `firmware_state_unknown` | 高 | `i = kind == UNKNOWN ? 2131624611 : 2131624612` |
| 2131624612 | VendorCarHop.java:243 | **state 行：读不出**（`kind == UNREADABLE`，三元 else 分支） | 无对应；建议新增 `firmware_state_unreadable` | 高 | 同上三元 else 分支 |
| 2131624613 | VendorCarHop.java:327 | 步骤标签：**BACKING_UP**（ordinal 4，备份原厂固件） | 无对应；建议新增 `firmware_step_backing_up` | 高 | `case 4: i2 = 2131624613`；测试 `STEPS[3] = "Backing up the head unit's own firmware"` |
| 2131624614 | VendorCarHop.java:333 | 步骤标签：**COPYING_TARGET**（ordinal 6，写入补丁固件） | 无对应；建议新增 `firmware_step_copying_target` | 高 | `case 6: i2 = 2131624614`；测试 `STEPS[5] = "Writing the patched firmware"` |
| 2131624615 | VendorCarHop.java:321 | 步骤标签：**PREPARING_ROLLBACK**（ordinal 2，准备回滚副本） | 无对应；建议新增 `firmware_step_preparing_rollback` | 高 | `case 2: i2 = 2131624615`；测试 `STEPS[1] = "Preparing a rollback copy"` |
| 2131624616 | VendorCarHop.java:339 | 步骤标签：**REMOUNTING_READ_ONLY**（ordinal 8，重新只读挂载） | 无对应；建议新增 `firmware_step_remount_ro` | 高 | `case 8: i2 = 2131624616`；测试 `STEPS[7] = "Mounting /system read-only again"` |
| 2131624617 | VendorCarHop.java:324 | 步骤标签：**REMOUNTING_READ_WRITE**（ordinal 3，只读→可写挂载） | 无对应；建议新增 `firmware_step_remount_rw` | 高 | `case 3: i2 = 2131624617`；测试 `STEPS[2] = "Mounting /system read-write"` |
| 2131624618 | VendorCarHop.java:342 | 步骤标签：**STARTING_SERVICE**（ordinal 9，拉起 gocsdk） | 无对应；建议新增 `firmware_step_starting_service` | 高 | `case 9: i2 = 2131624618`；测试 `STEPS[8] = "Starting the gocsdk service"` |
| 2131624619 | VendorCarHop.java:330 | 步骤标签：**STOPPING_SERVICE**（ordinal 5，停 gocsdk） | 无对应；建议新增 `firmware_step_stopping_service` | 高 | `case 5: i2 = 2131624619`；测试 `STEPS[4] = "Stopping the gocsdk service"` |
| 2131624620 | VendorCarHop.java:312 | 步骤标签：**VALIDATING**（ordinal 1，校验已装固件）；同时是 IDLE/ROLLING_BACK/COMPLETED/FAILED 的兜底 | 无对应；建议新增 `firmware_step_validating` | 高 | `int i2 = 2131624620;` 默认值；`case 0/1/10/11/12: break`；`list2` 首项即 VALIDATING；测试 `STEPS[0] = "Checking the installed firmware"` |
| 2131624621 | VendorCarHop.java:336 | 步骤标签：**VERIFYING_TARGET**（ordinal 7，校验写入结果） | 无对应；建议新增 `firmware_step_verifying_target` | 高 | `case 7: i2 = 2131624621`；测试 `STEPS[6] = "Checking what was written"` |
| 2131624622 | VendorCarHop.java:467 | **未知动作回执**（带 action id 参数；`performMaintenance` 收到不认识的 id） | 无对应；建议新增 `firmware_result_unknown_action`（含 `%1$s`） | 高 | `getString(2131624622, str)`，`f()` 末尾兜底分支 |

---

## 3. 近似但**不可**直接替换的现有字符串（警示）

以下 12 条是仓库现有的固件页字符串，语义相邻但**层级不同**（页面自己的话 vs hop
交给页面的卡片内容），**不能**拿来顶替上表任何一个 ID：

| 现有 R.string | 原文 | 为什么不能顶替 |
|---|---|---|
| `firmware_in_progress` | Changing the head unit's firmware | 页面标题（写入中整页标题），非卡片 title(4602) |
| `firmware_in_progress_hint` | Stay on this page while /system is being written… | 页面提示，hop 无对应 |
| `firmware_finished` | Done | 页面在 `status==DONE` 时画的标签，非 hop 回执(4605) |
| `firmware_not_done` | It did not finish | 页面在 `detail==null` 时的兜底，非 hop 失败回执(4604) |
| `firmware_interrupted` | This write never reported an outcome… | 页面在 `status==INTERRUPTED` 时画，hop 无对应 |
| `firmware_interrupted_hint` | Restarting the head unit is the only way… | 同上 |
| `maintenance_working` | Working… | 页面按钮/状态占位，非 blocked 原因(4597) |
| `maintenance_continue` | Continue | 确认框按钮 |
| `maintenance_session_active` | CarPlay is running. End the session before… | 页面会话冲突提示 |
| `maintenance_busy_no_session` | The head unit's firmware is being changed… | 连接页提示 |
| `permanent_takeover_title` | Permanent Bluetooth takeover | 页面 pill 标题（永久接管开关），非卡片 title(4602) |
| `permanent_takeover_description` | On writes the patched firmware into the head unit once… | 页面 pill 说明 |

---

## 4. 无对应清单（37 个，全部）

```
2131624585 2131624586 2131624587 2131624589 2131624590 2131624591 2131624592
2131624593 2131624594 2131624595 2131624596 2131624597 2131624598 2131624599
2131624600 2131624601 2131624602 2131624603 2131624604 2131624605 2131624606
2131624607 2131624608 2131624609 2131624610 2131624611 2131624612 2131624613
2131624614 2131624615 2131624616 2131624617 2131624618 2131624619 2131624620
2131624621 2131624622
```

低置信度条目：**无**（37 条的语义均由反编译分支逻辑 + 测试字面量双重钉死）。
「无对应」条目：**全部 37 条**（仓库侧无任何现成 `R.string`）。

---

## 5. 附：关键布尔组合（任务 B 要求）

- **`z5`（VendorCarHop.java:197）**：`payload` 动作是否可提供。要求
  `!z2 && snapshot.a && snapshot.j && !snapshot.k && str3 != null && Blocked==NONE`，
  且 `(!z || kind==GEEKPLAY) ? kind==REPLACED : !str.equals(str3)`。
  为真才加 `Action("payload", 4591, 4592, primary=true, permanent=false)`。
- **`z`（:156）**：`snapshot.m` = `candidate_running`（本 app 的候选 payload 进程正在跑，
  即临时接管生效）。
- **`z6`（:229）**：`z && kind != GEEKPLAY`（候选 payload 在跑、但已装固件不是候选）
  → state 用 **4608**（临时接管态，优先级最高）。
- **state 三元（:239）**：`kind==GEEKPLAY` 时，`zBooleanValue`（SPP 在听）为真取
  **4607**，为假取 **4606**。
- **state 三元（:243）**：`kind==UNKNOWN` 取 **4611**，否则（UNREADABLE）取 **4612**。
- **status 三元（:521）**：`probeG.b`（SPP）→ **4586**；否则 `probeG.c`（root）为真
  → **4585**，为假 → **4587**。
- **detail 拼接（:278-285）**：`blockedReason`（4595–4600 之一）非空且 `detail` 非空时，
  用 **4601** 把两者拼成一行；否则 detail 原样使用。
