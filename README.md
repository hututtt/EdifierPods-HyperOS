# EdifierPods-HyperOS

漫步者 **Lolli Pro 5** 在小米澎湃 OS 上的原生整合 LSPosed 模块（二改 fork）：
融合卡片/弹窗/超级岛电量、降噪控制、空间音效、EQ，不用打开漫步者 App。

📦 **下载**：小米下本仓库 [Releases](https://github.com/hututtt/EdifierPods-HyperOS/releases) 的 `EdifierPods-v*.apk`；
一加/ColorOS 去 [hututtt/edifierpods-coloros](https://github.com/hututtt/edifierpods-coloros/releases) 下 fork 包。

## 二改要点（相对上游 HyperEars）

- Lolli Pro 5 专用适配器 + Edifier SPP 协议：左右耳/充电盒电量、ANC 动态分组（含抗风噪）、
  场景（音乐/游戏/空间音效）、EQ 预设、能力位图解析。
- 融合卡片双开关：左抗风噪、右空间音效；宿主标题防重叠；中文标签修复。
- 一点即达：写后读回确认，不符自动重发，点一次生效播报。
- 双设备租约（核心）：见下。
- 主页被占时仍有可点降噪按钮，接管显示已等待秒数；标题右侧圆形按钮一键重启
  MiLink + 蓝牙/系统耳机服务（覆盖安装后让新版真正生效）；旧进程未重启时主页会警告。
- 设置页无「快捷控制」节，关于页无版权字；模块自有诊断日志导出。
- 独立包名 `io.github.inoue.edifierpods.hyperos`，自有签名可覆盖升级。

## 功能

- 电量（左右耳/充电盒，盒为最近读数标「缓存」）、降噪/通透/关闭/抗风噪
- 空间音效、游戏模式、EQ 预设（主页）
- 连接弹窗、超级岛电量、融合设备中心卡片；耳机外观选色（主页点耳机图标，
  五种预设+自定义、每副单独记）与连接转动动画（弹窗/超级岛/卡片同步配色）
- LDAC：Lolli Pro 5 不支持，不提供

## 双设备租约

耳机双连时 SPP 控制通道只有一个主人。本 fork 与一加侧 fork 同参数：
闲置 180s 让出；播放自动接管；**手动点按最高优先级**——持有方持有 3s 后放开 7s
窗口（10s 周期，播放/覆盖期照常开窗，窗口日志每次必打），点按方单 endpoint 长探针
（socket 保活约 2.5s、每 250ms 重发查询、结束立即下一轮）跨放开瞬间抓窗接管，
直到意图确认或 600s 过期，不再稀疏回落。被占/接管中卡片缓存渲染不闪烁，
点按排队接管，最后点按者赢。

## 适用

- 耳机：Lolli Pro 5（唯一真机验证）
- 手机：小米 MIX Flip 2 / 澎湃 OS 4 实测；澎湃 OS、Android 15+、Root + LSPosed

## 安装

1. 原版 HyperEars 若启用相同作用域，先禁用。
2. 下载 APK 安装，LSPosed 启用并勾选：
   `com.android.bluetooth`、`com.milink.service`、`com.xiaomi.bluetooth`；
   装了漫步者 App 再勾 `com.edifier.edifierconnect`、`com.edifier.edifierconnex`。
3. 重启手机，或 root 终端重启进程：

   ```sh
   su -c 'killall com.milink.service com.milink.service:ui com.milink.service:core com.milink.service:audio'
   su -c 'killall com.xiaomi.bluetooth'; su -c 'killall com.android.bluetooth'
   ```

## 已知限制

- 仅 Lolli Pro 5 验证；其他型号走上游通用路径不保证。
- 接管通常数秒内（窗口周期 10s）；官方 App 打开时模块自动退避。
- 覆盖安装后必须重启手机或点主页圆形按钮重启进程，否则蓝牙进程仍跑旧版。
- 系统更新可能改 MiLink 私有接口，需跟进适配。

## 构建

```sh
./gradlew :system-module:assembleRelease
```

签名环境变量：`HYPEREARS_KEYSTORE_PATH/PASSWORD`、`HYPEREARS_KEY_ALIAS/KEY_PASSWORD`。勿提交 keystore。

## 版本

与 [Releases](https://github.com/hututtt/EdifierPods-HyperOS/releases) 说明同步：

- **v1.2.1**：按需合并上游 HyperEars v5.100.1——耳机外观选色与连接动画、
  启动接口复用与减包、短屏弹窗修复；跳过其他耳机适配与兼容性目录大块；
  含 CI 文档校验修复。双机租约逻辑未动，仍待 v1.2.0 反向接管真机验证。
- **v1.2.0**：双机接管修复——窗口改 3s 持有/7s 放开，长探针减少 socket churn，
  被占/接管中界面不闪；版本号与一加侧统一为 1.2.0。
- **v0.7.5**：双机接管深修；旧进程警告与主页一键重启进程。
- **v0.7.4**：关于页链接与检查更新改指向本仓库，点击跳转。
- **v0.7.3**：修复小米反向点按接管失败；主页被占补降噪按钮；接管状态反馈。
- **v0.7.2**：手动点按最高优先级，哪边点哪边接管，数秒内生效。
- **v0.7.1**：双设备控制通道租约；修复卡片英文标签与抗风噪开关消失。与一加 fork 配合使用。

上游：[silverpoetry/HyperEars](https://github.com/silverpoetry/HyperEars)、协议参考 [Panda35064/edifierpods-coloros](https://github.com/Panda35064/edifierpods-coloros)，均 GPL-3.0，本 fork 同协议发布。
