# EdifierPods-HyperOS

漫步者 Edifier **Lolli Pro 5** 在小米澎湃 OS（HyperOS）上的原生整合 LSPosed 模块：
融合设备中心卡片、连接弹窗与超级岛电量，左右耳/充电盒电量，降噪/通透/抗风噪/关闭，
空间音效（场景模式）、EQ 预设与游戏模式，全部在系统卡片和模块主页里控制，
不用打开漫步者 App。

📦 下载：[Releases](https://github.com/hututtt/EdifierPods-HyperOS/releases)
（最新版 v0.7.3）

> **本仓库是二改 fork。** 基于 [silverpoetry/HyperEars](https://github.com/silverpoetry/HyperEars)
> v5.0.0（GPL-3.0，许可证与署名保留），独立包名
> `io.github.inoue.edifierpods.hyperos`，可与上游 HyperEars 共存（但不要同时启用相同作用域）。
> 协议参考 HyperEars `docs/edifier-bes-protocol.md`，以及
> [Panda35064/edifierpods-coloros](https://github.com/Panda35064/edifierpods-coloros)
> （GPL-3.0）的漫步者官方机型目录与 ANC/EQ 分组表。下方 `---` 之后为上游 HyperEars 原 README。

## 为什么二改

上游 HyperEars 是多品牌通用整合，漫步者走通用家族探测，Lolli Pro 5 的
抗风噪、空间音效、EQ 等能力用不全；且耳机双连两台手机时，漫步者 SPP
控制通道同一时间只认一个主人，另一台的卡片会退化到只剩音量、点按无反应。
本 fork 专为 Lolli Pro 5 + 小米澎湃 OS 深挖，并与一加侧 fork
[hututtt/edifierpods-coloros](https://github.com/hututtt/edifierpods-coloros)
配合实现双设备共存（见下文「双设备控制通道租约」）。

## 二改内容（相对上游 HyperEars）

### 1. Lolli Pro 5 专用适配与协议层

- 新增 Lolli Pro 5 专用适配器：按精确型号名匹配，优先于通用漫步者家族探测。
- Edifier SPP 私有协议（明文帧）：左右耳 + 充电盒电量、ANC 动态分组
  （按耳机上报的分组展开模式，含**抗风噪**）、场景模式
  （音乐 / 游戏 / **空间音效**）、EQ 预设（纯正 / 动感 / 人声 / 重低音 / 发烧友等，
  按能力位图分组展开）、能力位图解析（`0xD8`）。
- 能力判定以真机为准：耳机位图里空间音效/抗风噪标志位为假但实际可用时，
  走型号身份路径放行，不被位图误杀。

### 2. 融合卡片与主页体验

- 融合卡片双开关：左**抗风噪**、右**空间音效**（替代上游的游戏模式开关位），
  加通透/降噪/关闭分段切换与电量显示。
- 宿主标题防重叠：MiLink 卡片宿主自绘的「噪声控制」标题会在切换后重绘压住
  左开关标签，本 fork 持续守护隐藏该标题（渲染/布局/延迟重断言），
  切换模式不再出现字体重叠。
- 中文标签修复：覆盖安装后旧进程读不到语言资源导致标签变英文
  （"Wind noise reduction"）且左开关被挤消失的问题已修复
  （语言判定回退系统 locale、标签限宽省略、开关保位）。
- 高级控制并入模块主页设备卡（EQ、场景等），不另起重复控制页。
- 被另一台设备占用时，主页仍提供可点的关闭/降噪/通透按钮（chips），
  点按即触发接管（见租约），不再只剩一行「另一台设备控制中」文案。

### 3. 一点即达（写后确认）

- 耳机偶尔会吞掉设置帧。所有控制（ANC 含抗风噪、场景空间/游戏、EQ）
  采用待确认机制：写后读回校验，不符则保留目标状态并按退避节奏**重发写入**，
  直到耳机确认；新点按可 supersede 旧意图。效果是点一次就生效并播报，
  不再要点两次、不再按钮回弹跳变。

### 4. 双设备控制通道租约（核心二改）

漫步者 SPP 控制通道单主人：双连时先占的一台能控，另一台写帧被耳机沉默忽略。
本 fork 与一加侧 fork 遵守同一套租约规则，实现「哪边操作、主动权给哪边」：

- **闲置让出**：无本机播放满 180 秒且 300 秒内无手动操作，主动释放通道。
- **播放接管**：本机开始播放自动接管（次级优先级）。
- **手动点按最高优先级**：哪边点哪边赢，哪怕对方正在播放。持有方每持有
  12 秒主动释放约 3 秒「让出窗口」（周期 15 秒），无人接管立即收回；
  点按方每 1 秒重试握手抓住窗口，接管成功立即执行排队操作并播报。
  典型数秒、最长约 15 秒生效。手动接管后 300 秒覆盖期内对方播放不抢回，
  **最后点按者赢**。
- **被占排队 + 缓存渲染**：通道被占时卡片用持久缓存完整渲染电量与开关
  （不再只剩音量），点按排队（意图保留到耳机确认才清除，TTL 600 秒），
  接管后自动执行；反馈「接管中…」→「已接管控制」/失败提示。
- 防乒乓：窗口内丢通道判定为对方手动接管，抑制本机播放接管 300 秒；
  本机新点按随时打破抑制。抑制且无意图时停车，不偷对方窗口。

> 注：v0.7.3 的反向接管修复（小米被一加夺走后再点按夺回）已发布，
> 尚待双机真机复测确认；一加夺小米已真机验证可播报生效。

### 5. 诊断与工程

- 模块自有诊断日志：关键事件经广播汇入模块 App 导出，不依赖 LSPosed
  日志开关设置，反馈问题时导出一份即可定位（租约事件限频记录）。
- 独立包名与应用名 EdifierPods；自有 release 签名，版本间可覆盖安装。

## 支持功能

| 功能 | 融合卡片 | 模块主页 | 说明 |
| --- | --- | --- | --- |
| 左右耳/充电盒电量 | ✅ | ✅ | 充电盒为本次连接最近读数，标「（缓存）」 |
| 降噪/通透/关闭 | ✅ | ✅ | 一点即达，耳机播报 |
| 抗风噪 | ✅（左开关） | ✅ | 降噪开启时可用 |
| 空间音效 | ✅（右开关） | ✅ | 场景模式实现 |
| 游戏模式 | — | ✅ | 场景模式 |
| EQ 预设 | — | ✅ | 按耳机能力分组展开 |
| 连接弹窗/超级岛电量 | ✅ | — | 需勾 `com.xiaomi.bluetooth` |
| 双设备租约共存 | ✅ | ✅ | 需另一台装配套 fork（见下） |
| LDAC 开关 | — | — | Lolli Pro 5 位图不支持，不提供 |

## 适用设备与系统

- 耳机：**漫步者 Lolli Pro 5**（唯一真机验证型号；上游其他品牌/型号代码保留但不在维护范围）。
- 手机：小米 MIX Flip 2 / 澎湃 OS 4（Android 17）真机实测；要求澎湃 OS / Android 15+、
  Root + LSPosed（API 101+）。其他小米机型未验证。

## 安装

1. 若原版 HyperEars 已启用相同作用域，先禁用它（两边会抢同一张卡片）。
2. 从 [Releases](https://github.com/hututtt/EdifierPods-HyperOS/releases) 下载 APK 安装
   （同签名版本可直接覆盖升级）。
3. 在 LSPosed 启用本模块，勾选作用域：
   - `com.android.bluetooth`（系统蓝牙）
   - `com.milink.service`（融合设备中心）
   - `com.xiaomi.bluetooth`（连接弹窗/超级岛）
   - 装了漫步者 App 再勾 `com.edifier.edifierconnect`（及 `com.edifier.edifierconnex`），
     并开启运行时退避，避免与官方 App 抢通道。
4. 重启手机，或只重启相关进程（root 终端，蓝牙会断开几秒）：
   ```sh
   su -c 'killall com.milink.service com.milink.service:ui com.milink.service:core com.milink.service:audio'
   su -c 'killall com.xiaomi.bluetooth'
   su -c 'killall com.android.bluetooth'
   ```
5. 连接 Lolli Pro 5，打开融合设备中心核对卡片。

## 与一加 fork 配合双连

耳机双连小米 + 一加（ColorOS）时，一加侧装配套 fork：
[hututtt/edifierpods-coloros](https://github.com/hututtt/edifierpods-coloros)
（其 Release 与本仓库版本对应发布）。两边租约参数一致：
哪边播放/点按哪边控制，闲置自动让出，被占点按排队接管。
只装一边时，另一台的原版模块/官方 App 仍可能长期占着通道不让出。

## 已知限制

- 仅 Lolli Pro 5 真机验证；其他漫步者型号走上游通用路径，不保证抗风噪/空间音效/EQ。
- LDAC：Lolli Pro 5 能力位图不支持，不提供开关。
- 充电盒电量：耳机不在盒内时无实时读数，显示本次连接最近一次读数并标「（缓存）」。
- 双设备接管延迟：点按后典型数秒、最长约 15 秒（等对方让出窗口），非瞬时。
- 官方漫步者 App 打开时会占用控制通道，模块自动退避，关闭后恢复。
- 系统大版本更新可能改变 MiLink 私有接口，卡片行为可能需要跟进适配。

## 构建

```sh
./gradlew :system-module:assembleRelease
```

Release 签名从环境变量读取（不设则为未签名构建）：
`HYPEREARS_KEYSTORE_PATH` / `HYPEREARS_KEYSTORE_PASSWORD` /
`HYPEREARS_KEY_ALIAS` / `HYPEREARS_KEY_PASSWORD`；
`local.properties` 见 `local.properties.example`，
签名示例见 `signing.properties.example`。请勿提交 keystore 与密码。

## 版本历史（fork）

| 版本 | 内容 |
| --- | --- |
| v0.1 | Lolli Pro 5 专用适配：电量、ANC、场景、融合卡片 |
| v0.2 | 空间音效开关、EQ 预设、能力位图 |
| v0.3 | 控制并入主页、抗风噪/空间音效不再被位图门控、盒电量缓存语义 |
| v0.4 | 覆盖安装资源回退、ANC 待确认防回弹、模块自有日志导出 |
| v0.5 | 写后确认+重发推广到全部控制，一点即达 |
| v0.6 / v0.6.1 | 宿主标题防重叠；改名 EdifierPods |
| v0.7 | 双设备租约：闲置让出、播放/点按接管、被占排队+缓存渲染 |
| v0.7.1 | 修复卡片英文标签与抗风噪开关消失 |
| v0.7.2 | 手动点按最高优先级（yield-window + force-takeover） |
| v0.7.3 | 反向接管修复：被占点按必排队、意图确认才清除、主页降噪 chips、接管反馈 |

## 致谢与许可

- 上游：[silverpoetry/HyperEars](https://github.com/silverpoetry/HyperEars)（GPL-3.0）
- 协议/目录参考：[Panda35064/edifierpods-coloros](https://github.com/Panda35064/edifierpods-coloros)（GPL-3.0）
- 本 fork 以 GPL-3.0 发布；与漫步者、Edifier 商标无关，协议为逆向/公开资料整理。

---


# HyperEars

![HyperEars 标题图](docs/assets/coolapk-title.png)

[English](README_EN.md) · [安装指南](docs/installation.md) · [兼容性](docs/compatibility.md) · [控制 App 作用域](docs/control-apps.md) · [问题排查](docs/troubleshooting.md)

[![CI](https://github.com/silverpoetry/HyperEars/actions/workflows/ci.yml/badge.svg)](https://github.com/silverpoetry/HyperEars/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/silverpoetry/HyperEars?display_name=tag)](https://github.com/silverpoetry/HyperEars/releases)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0--only-blue.svg)](LICENSE)

HyperEars 是一款独立开发的 LSPosed 模块，让第三方蓝牙耳机接入小米澎湃 OS 的融合设备中心。连接耳机后，可以在卡片里查看电量、调节音量，并在支持的型号上切换降噪和通透。点击“更多设置”可打开厂商 App，继续调整均衡器、手势等功能。

[下载正式版](https://github.com/silverpoetry/HyperEars/releases/latest) · [按型号查功能](docs/models.md) · [查看更新](CHANGELOG.md) · [品牌声明](#品牌与商标声明)

## 支持的耳机

HyperEars 支持以下品牌的部分型号。点击品牌，查看对应耳机的电量显示、可用模式和适配依据。

- [华为](docs/models.md#华为) · [荣耀](docs/models.md#荣耀) · [vivo / iQOO](docs/models.md#vivo--iqoo) · [OPPO Enco](docs/models.md#oppo-enco) · [一加 OnePlus](docs/models.md#oneplus--一加) · [三星 Galaxy Buds](docs/models.md#samsung)
- [索尼 Sony](docs/models.md#sony) · [Bose](docs/models.md#bose) · [森海塞尔 Sennheiser](docs/models.md#sennheiser--森海塞尔) · [Technics](docs/models.md#technics) · [漫步者 Edifier](docs/models.md#edifier--漫步者)
- [水月雨 MOONDROP](docs/models.md#moondrop--水月雨) · [弱水时砂 ROSESELSA](docs/models.md#roseselsa--弱水时砂) · [NiceHCK / YuanDao](docs/models.md#nicehck--yuandao) · [籁特易耳 StarRing](docs/models.md#starring--籁特易耳)
- [QCY](docs/models.md#qcy) · [戴灵 DAILING](docs/models.md#戴灵--dailing) · [贝壳王子 SWARMOO](docs/models.md#swarmoo--贝壳王子) · [Dreame / TheAstro](docs/models.md#dreame--theastro)

连接华为 FreeClip 后，可分别查看左右耳和充电盒电量。使用索尼 WH-1000XM4 时，可查看整机电量，切换降噪和环境声。更多机型见[分项实测记录](docs/models.md#分项复核记录)。

## 开始使用

准备一台运行 Android 15 或更高版本澎湃 OS 的设备，确认 Root 和 LSPosed API 101 或更高版本可用。先让耳机通过系统蓝牙完成配对。系统更新可能改变私有接口，请提前熟悉[停用与恢复方法](docs/installation.md)。

1. 安装 APK，在 LSPosed 启用 HyperEars，勾选下表中需要的作用域。
2. 重启设备，连接耳机。打开 HyperEars，点击耳机名称旁的 ⓘ 查看识别结果。
3. 打开融合设备中心，核对耳机卡片。也可以在 HyperEars「关于 → 兼容性」里搜索耳机名称、别名或型号代码。

| 要使用的功能 | 在 LSPosed 勾选 |
| --- | --- |
| 设备卡片、电量与控制 | 系统蓝牙 `com.android.bluetooth` 和设备互联 `com.milink.service` |
| 连接弹窗、超级岛、耳机电量通知 | 另选系统蓝牙扩展 `com.xiaomi.bluetooth` |
| 厂商 App 运行时自动让出控制 | 另选[实际使用的厂商 App](docs/control-apps.md)，并在设置中打开“运行时退避” |

## 常用设置

- **连接时显示**默认使用“智能”。在桌面显示弹窗，在应用内显示超级岛。可以单独选择其中一种或关闭。通知栏里的“耳机电量通知”单独设置。
- **保留充电盒电量**会在耳机暂时读不到充电盒时显示本次连接的上一次读数，标为“（缓存）”。耳机与充电盒的低电量提醒可分别设置，只看有效的新读数。
- **更多设置**可选择系统设置、厂商 App 或 HyperEars。仅打开厂商 App 时，安装并确保它能启动即可。
- **语言**支持简体中文、繁体中文、英语、韩语和日语。系统提供「应用语言」时，可单独设置 HyperEars 的语言。融合设备中心的卡片跟随 MiLink 的语言。没有匹配语言时使用英语。

## 遇到问题

查看[卡片和连接提示排查](docs/troubleshooting.md)。提交反馈时请写明系统版本、耳机型号、Adapter ID 和复现时间，附上已脱敏的相关日志片段。

应用打开时每天最多自动检查一次 GitHub 新版本，可在设置中关闭。详见[隐私说明](PRIVACY.md)和[安全策略](SECURITY.md)。

## 参与开发

[贡献指南](CONTRIBUTING.md) · [项目范围](docs/project-scope.md) · [系统架构](docs/system-module-architecture.md) · [看板](docs/dashboard-ui-architecture.md) · [界面动效](docs/interface-motion.md) · [原生提示](docs/native-headset-integration-design.md) · [签名和发布](docs/release-signing.md)

协议和实测记录按型号列在[兼容性文档](docs/compatibility.md)。

## 品牌与商标声明

HyperEars 是独立开源项目，与小米（Xiaomi）、松下（Panasonic）、华为、荣耀、vivo、iQOO、OPPO、一加（OnePlus）、三星（Samsung）、索尼（Sony）、Bose、森海塞尔（Sennheiser）、Technics、漫步者（Edifier）、水月雨（MOONDROP）、弱水时砂（ROSESELSA）、NiceHCK、YuanDao、籁特易耳（StarRing）、QCY、戴灵（DAILING）、贝壳王子（SWARMOO）、Dreame、TheAstro 及其他相关品牌的权利人无隶属关系。

文中商标、品牌名和产品名均归各自权利人所有。列出这些名称仅为说明兼容性，不代表相关厂商授权、赞助或认可本项目。

## 许可与致谢

HyperEars 以 [GNU GPL-3.0-only](LICENSE) 发布。协议研究参考了
[1812z/OppoPods](https://github.com/1812z/OppoPods)、
[DOHEX/HyperRose](https://github.com/DOHEX/HyperRose)、
[Art-Chen/HyperPods](https://github.com/Art-Chen/HyperPods)、
[ZaeXT/NiceHCK_Controller](https://github.com/ZaeXT/NiceHCK_Controller)、
[Plutoberth/SonyHeadphonesClient](https://github.com/Plutoberth/SonyHeadphonesClient)、
[SouthautumnYa/QCYpods](https://github.com/SouthautumnYa/QCYpods)、
[Star-ZER0/Pods-Protocol-Reverse-Engineering](https://github.com/Star-ZER0/Pods-Protocol-Reverse-Engineering)
、[MelianMiko/OpenFreebuds](https://github.com/MelianMiko/OpenFreebuds)
 和 [moculll/ScrewVivoTWS](https://github.com/moculll/ScrewVivoTWS)，并包含本项目的实机
抓包与验证结果。具体来源及许可说明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

QCY 协议资料入口与 `QYCC50S` 设备标识由
[@998-998](https://github.com/998-998) 在
[PR #21](https://github.com/silverpoetry/HyperEars/pull/21) 中提供。
