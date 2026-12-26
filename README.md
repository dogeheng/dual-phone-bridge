# DualPhone Bridge（iPhone + Android 双持互联中控）

一套面向 **iPhone + Samsung（Android）双持党** 的轻量级双向通知、短信、来电提示流转方案：
- **近场（随身双持）**：通过 **BLE ANCS**（iPhone ➡️ Android）与 **Pairline**（Android SIM 电话/短信 ⇄ iPhone）实现低延迟直连；
- **云端中继（零运维永久免费）**：通过 **Cloudflare Workers + Durable Objects（WebSocket Hibernation API + SQLite）** 补齐 **Android 第三方 App（微信、QQ、银行等）➡️ iPhone（Bark APNs 推送）**，以及蓝牙断开时的远端 iPhone 短信兜底。

---

## 引用与致谢（Upstream Projects & References）

本项目复用或协同工作于以下优秀开源项目，在此明确致谢与注明出处：

| 项目 | 仓库地址 | 协议 | 在本方案中的角色 |
| :--- | :--- | :--- | :--- |
| **NotiMirror** | [`nikhilpatil12/notimirror`](https://github.com/nikhilpatil12/notimirror) | GPL-3.0 | **直接代码基础**：`android/` 目录基于 NotiMirror 的 BLE ANCS 引擎二次开发，新增了中文应用识别、ANCS 白名单模式、Android `NotificationListenerService` 与 Cloudflare WebSocket 中控客户端。遵循原项目 GPL-3.0 协议开源。 |
| **Pairline** | [`mirzaaghazadeh/pairline`](https://github.com/mirzaaghazadeh/pairline) | Source-available | **并行协同软件（未复制源码）**：独立安装于两台手机，负责将 Android 端 SIM 卡的**运营商通话（CallKit 原生接听）与短信双向收发**加密流转到 iPhone。 |
| **Bark** | [`Finb/Bark`](https://github.com/Finb/Bark) | MIT | **iPhone 推送接收端（未复制源码）**：在 iPhone App Store 直接安装，由本项目的 Cloudflare Workers 中继调用其 HTTP Push API，通过苹果官方 APNs 实现锁屏秒达弹窗（免自写 iOS App、免 \$99 苹果开发者账号）。 |

---

## 总体架构

```text
                      ┌──────────────────────────────────────────────────┐
                      │         通道 1：BLE ANCS (iPhone ──► 三星)         │
                      │   iPhone 来电提示、短信、微信、QQ 原文直出（白名单）  │
                      └──────────────────────────────────────────────────┘
                                               │
┌────────────────────────────┐                 ▼                 ┌──────────────────────────────┐
│          iPhone            │                                   │      Samsung (Android)       │
│  [国内卡 / 主力微信 QQ]     │                                   │    [美国卡 / 中控核心节点]     │
│                            │                                   │                              │
│  1. Pairline iOS App       │ ◄══ 通道 2：Pairline (BLE/Wi-Fi) ═► 1. Pairline Bridge (SIM/通话) │
│     (接打美卡电话、收发短信) │                                   │                              │
│                            │                                   │ 2. DualPhone Bridge (本仓库) │
│  2. Bark iOS App           │                                   │   ├─ BLE ANCS (收 iOS 通知)  │
│     (APNs 锁屏秒弹)         │                                   │   ├─ ANCS 白名单过滤         │
│                            │                                   │   ├─ NotiListener (抓三星App)│
│  3. (选配) 快捷指令自动化   │                                   │   └─ OkHttp WebSocket Client │
└─────────────┬──────────────┘                                   └──────────────┬───────────────┘
              │                                                                 │
              │  Bark APNs 推送 / 快捷指令 /api/ios-sms                          │ WSS 长连 (Hibernation)
              ▼                                                                 ▼
        ┌────────────────────────────────────────────────────────────────────────────┐
        │          Cloudflare Workers + Durable Objects (relay-worker/)              │
        │  • WebSocket Hibernation API（挂机 0 算力消耗，符合免费版额度）               │
        │  • 内置 5GB SQLite（15s 通知去重 + 离线补发队列 + 最近 500 条历史）           │
        │  • 绑定自定义域名后，中国大陆直连无需挂梯子                                   │
        └────────────────────────────────────────────────────────────────────────────┘
```

### 双向能力对照

| 方向 | 能力 | 实现通道 | 说明 |
| :--- | :--- | :--- | :--- |
| **iPhone ➡️ 三星** | 来电弹窗 + 震动 + 拒接 | BLE ANCS（本仓库 Android App） | 三星收到来电提示后去 iPhone 接听，或在三星直接点拒接 |
| **iPhone ➡️ 三星** | 短信、微信、QQ 弹窗（可含正文） | BLE ANCS（本仓库 Android App） | 默认开启重要应用白名单，屏蔽营销广告；正文可见性由 iPhone「显示预览」控制 |
| **iPhone ➡️ 三星** | 蓝牙断开时的验证码短信兜底 | iOS 快捷指令 ➡️ Worker ➡️ WS | 选配，见 [`docs/ios-shortcuts-setup.md`](docs/ios-shortcuts-setup.md) |
| **三星 ➡️ iPhone** | 美国卡电话（原生界面语音接听） | Pairline | 独立安装 Pairline，支持免 Root 无线调试接听 |
| **三星 ➡️ iPhone** | 美国卡短信（收发 + 一键复制验证码） | Pairline | 独立安装 Pairline |
| **三星 ➡️ iPhone** | 微信、QQ、美国银行等第三方 App 通知 | 本仓库 Android App ➡️ Worker ➡️ Bark | 走 Cloudflare 中继去重后通过 APNs 推给 Bark，锁屏秒达 |

---

## 目录结构

```text
dual-phone-bridge/
├── relay-worker/          # Cloudflare Workers + Durable Objects (TypeScript)
│   ├── src/index.ts       # HTTP 路由 (/health, /ws, /api/ios-sms, /api/android-notify, /api/history)
│   ├── src/bridgeHub.ts   # Durable Object (WebSocket Hibernation + SQLite 去重/队列 + Bark 推送)
│   ├── src/types.ts       # 统一消息协议与工具函数
│   └── wrangler.toml      # Durable Objects SQLite Free Tier 配置
├── android/               # 基于 NotiMirror (GPL-3.0) 二开的 DualPhone Bridge Android App
│   └── app/src/main/kotlin/com/notimirror/bridge/
│       ├── RelayModels.kt                    # 协议模型 + 中美常用 App 默认白名单
│       ├── RelayWebSocketClient.kt           # OkHttp 持久 WebSocket + 指数退避重连 + HTTP 兜底
│       └── AndroidNotificationBridgeService.kt # NotificationListenerService 抓取三星 App 通知
├── docs/
│   └── ios-shortcuts-setup.md # 选配：iPhone 快捷指令远端短信兜底教程
└── .github/workflows/
    ├── build-android.yml  # GitHub Actions 自动编译 Debug APK（无需本地装 Android Studio）
    └── test-relay.yml     # 自动跑 Worker 类型检查与单元测试
```

---

## 从零落地操作步骤（Step-by-Step）

### 第 1 步：准备 iPhone 端 Bark（1 分钟）

1. 在 iPhone 的 App Store 搜索并安装 **Bark**。
2. 打开 Bark，允许推送通知，复制首页显示的 **Device Key**（URL 中 `https://api.day.app/<这一段>/...`）。

---

### 第 2 步：部署 Cloudflare Workers 中继（3 分钟，永久免费）

> 免费版 Cloudflare 账号即可运行（已使用 SQLite 后端的 Durable Objects 与 WebSocket Hibernation API）。

```bash
cd relay-worker
npm install

# 1. 登录 Cloudflare 账号
npx wrangler login

# 2. 设置自定义鉴权密钥（随便生成一串复杂随机字符，Android 端也会填同一个）
npx wrangler secret put BRIDGE_TOKEN

# 3. 填入第 1 步复制的 iPhone Bark Device Key
npx wrangler secret put BARK_DEVICE_KEY

# 4. 部署上线
npm run deploy
```

**回国必做（解决国内直连）**：
- 默认的 `*.workers.dev` 域名在中国大陆会被拦截；
- 在 Cloudflare Dashboard → **Workers & Pages → `dual-phone-bridge-relay` → Settings → Domains & Routes → Add → Custom Domain**，绑定一个你自己的域名（例如 `relay.yourdomain.com`，任意几美元/年的域名托管到 Cloudflare DNS 即可）。
- 浏览器访问 `https://relay.yourdomain.com/health`，返回 `{"ok":true,"barkConfigured":true}` 即表示部署成功。

---

### 第 3 步：安装 Pairline（负责三星美国卡电话与短信 ⇄ iPhone）

1. **iPhone**：在 App Store 搜索安装 **Pairline**。
2. **三星**：前往 [`mirzaaghazadeh/pairline/releases`](https://github.com/mirzaaghazadeh/pairline/releases) 下载安装 Android APK。
3. 两端打开扫码配对，选择 **Nearby Mode**；按 App 引导开启三星「开发者选项 → 无线调试」以启用 **Talk on iPhone**（免 Root 语音接听）。

---

### 第 4 步：安装本仓库编译的 `DualPhone Bridge` Android APK（三星端）

无需在本地安装 Android Studio，直接在本 GitHub 仓库的 **Actions → Build Android Hub APK** 最新一次成功构建底部下载 `dual-phone-bridge-debug-apk` 并解压安装到三星手机。

#### 4.1 配对 iPhone BLE ANCS（顺序很重要！）
1. 打开两台手机蓝牙，**从三星的系统蓝牙设置主动发起配对**连接 iPhone，并在 iPhone 上同意配对。
2. 在 **iPhone** 上打开 `设置 → 蓝牙`，点你三星设备右侧的 **`ⓘ`**，打开 **「共享系统通知」**（开关变绿）。
3. **控制微信/QQ 在三星上是否显示正文**：
   - iPhone 微信/QQ 内开启「通知显示消息详情」；
   - iPhone `设置 → 通知 → 微信/QQ → 显示预览`：设为 **「始终」** 则锁屏也会透传完整正文；设为 **「解锁时」** 则锁屏只弹“你收到了一条消息”。
4. 打开三星的 **DualPhone Bridge**，授予蓝牙/通知/位置权限，连接你的 iPhone。

#### 4.2 配置 Cloudflare Relay 中控（转发三星微信/QQ/银行到 iPhone）
1. 在 DualPhone Bridge 右上角进入 **Settings**，找到 **Cloudflare Workers Relay (WebSocket 中控)**：
   - 打开 **「启用 Cloudflare WebSocket 中继」**；
   - 填入你的 **Relay 域名**（如 `https://relay.yourdomain.com`）与 **`BRIDGE_TOKEN`**；
   - 点 **「保存并重连」**，状态变为 **「已连接 (WebSocket 在线)」**；
   - 点 **「测试推到 Bark」** —— 如果 iPhone 立刻弹出「中继连通测试成功」，说明云端通道已完全打通！
2. 点击 **「开启三星『通知使用权』」**，在系统列表中勾选 **DualPhone Bridge**。
3. 按需编辑下方两个白名单（均已预设好微信、QQ、企业微信、飞书、钉钉、常见美国银行等）：
   - **三星转发白名单包名**：控制三星哪些 App 通知推到 iPhone Bark（已避开原生短信/电话和 Pairline，不会重复弹窗）；
   - **iOS Bundle ID 白名单**：控制只把 iPhone 哪些重要 App 镜像到三星，过滤垃圾推送。

#### 4.3 三星 One UI 防杀后台必做设置
- 三星 `设置 → 应用程序 → DualPhone Bridge`（以及 `Pairline`）→ **电池 → 不受限制**；
- 在最近任务界面把两个 App **锁定在后台**。

---

## 本地开发与验证

```bash
# 运行 Cloudflare Worker 类型检查与单元测试
cd relay-worker
npm install
npm run typecheck
npm test
```

## License

本项目遵循 **GNU General Public License v3.0 (GPL-3.0)** 开源协议，详见 [LICENSE](LICENSE)。
