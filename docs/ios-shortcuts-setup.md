# 选配：iPhone 快捷指令自动化（蓝牙断开时的远端短信兜底）

当两台手机都在身边时，iPhone 的短信已经通过 **BLE ANCS** 直接毫秒级弹出到三星，无需配置本步骤。

如果你希望**万一哪天蓝牙断开或只带了三星出门**，三星依然能通过 Cloudflare Workers WebSocket 中继收到 iPhone 上的重要验证码短信，可以按以下步骤在 iPhone 上配一条 1 分钟的「快捷指令自动化」（需 iOS 17+）：

## 配置步骤

1. 打开 iPhone 自带的 **「快捷指令（Shortcuts）」** → 底部切到 **「自动化」** → 点右上角 **`+`**。
2. 选择触发条件：**「信息（Message）」**。
3. 填写匹配关键词：例如 `验证码`（如有需要可再复制一条匹配 `取件` 或 `动态码`），发送人保持默认（任意人）。
4. 勾选 **「立即运行」**，关闭「运行时通知」 → 点击下一步 → **「新建空白自动化」**。
5. 搜索并添加动作：**「获取 URL 内容（Get Contents of URL）」**：
   - **URL**：`https://你的中继域名/api/ios-sms`
   - **方法**：`POST`
   - **请求头（Headers）**：
     - `Authorization`：`Bearer 你的BRIDGE_TOKEN`
     - `Content-Type`：`application/json`
   - **请求体（Request Body）**：选择 `JSON`，添加两个文本字段：
     - `sender`：点击变量选择 **`快捷指令输入` → `发件人`**
     - `content`：点击变量选择 **`快捷指令输入` → `内容`**
6. 点击「完成」。

## 效果

只要 iPhone 收到包含 `验证码` 的短信，快捷指令会在锁屏后台静默 POST 到 Cloudflare Workers Durable Object：
- 如果三星在线，Cloudflare 会立刻通过 **WebSocket** 推送并在三星通知栏弹出；
- 如果三星恰好在地铁里断网，Durable Object 会暂存到 **SQLite 离线队列**，三星一连上网立刻补发。
