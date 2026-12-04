# WorkBuddy 登录与模型接入调研

## 源码定位

| 参考 | 最值得看的一段 | 作用 |
| --- | --- | --- |
| Magpie 社区插件 [`@magpie-community/opencode-workbuddy-auth@0.2.52`](https://www.npmjs.com/package/@magpie-community/opencode-workbuddy-auth/v/0.2.52)，MIT | 发布包 [`index.mjs`](https://unpkg.com/@magpie-community/opencode-workbuddy-auth@0.2.52/index.mjs) 的 `browserSignIn` / `poll`（2688–2744 行） | 获取登录状态和浏览器地址，用户完成登录后轮询 token，再查询账号。不依赖浏览器回调 eNote。`opencode.mjs` 只是导出入口。 |
| 同一插件 | `refreshed`（510 行）、`liveModels`（4897 行）、`makePlugin`（5447 行） | 刷新凭据、查询账号可用模型、注册 provider 和适配请求；不是登录本身。 |
| [`yreidev/workbuddy2api-panel@v1.15.2`](https://github.com/yreidev/workbuddy2api-panel/tree/v1.15.2)，AGPL-3.0 | [`internal/upstream/login.go`](https://github.com/yreidev/workbuddy2api-panel/blob/v1.15.2/internal/upstream/login.go#L416)：`LoginAuthState` → `LoginPollToken` → `LoginFetchAccount` | 同一套桌面端登录流程的 Go 实现。[`cmd/login/main.go`](https://github.com/yreidev/workbuddy2api-panel/blob/v1.15.2/cmd/login/main.go#L226) 和 [`internal/panel/login.go`](https://github.com/yreidev/workbuddy2api-panel/blob/v1.15.2/internal/panel/login.go#L75) 分别是 CLI 和 Web 入口。 |
| 同一 Go 项目 | [`internal/upstream/client.go`](https://github.com/yreidev/workbuddy2api-panel/blob/v1.15.2/internal/upstream/client.go#L1072)：`RefreshToken` / `RefreshAfter401` | 刷新与重试独立于初次登录。整个网关的账号池、代理和客户端指纹适配不属于 eNote 的需求。 |

## 登录和模型调用是两件事

- 社区插件里的 `workbuddy` 是国内版，`workbuddy-ai` 是国际版。浏览器登录沿用的是 **WorkBuddy 桌面端协议**，不是腾讯开放平台给第三方应用的 OAuth。社区代码存在，并不等于腾讯承诺第三方可用这一协议，也不代表拿到 token 就能调用套餐模型。
- [WorkBuddy 官方 Open API](https://open.workbuddy.cn/docs/openapi) 是注册第三方应用后的授权码流程；该页列出了账号资料、助手、任务等接口，未找到开放给第三方的套餐模型 Chat Completions。仅接这个 OAuth，不能承诺笔记解析会使用 WorkBuddy 套餐额度。
- 社区插件文档注明：直连套餐的 Chat Completions 只接受流式请求，国内版部分模型（例如 Claude）走 Anthropic Messages。eNote 的 [`go/llm.go`](../go/llm.go) 普通 API Key 路径发 `stream:false`、读单个 JSON、仅发送 Bearer，因此不能把社区插件的上游地址和凭据直接填进现有配置当作等价接入。

## 建议在 eNote 里的落点

1. **先验证模型能用。** 如果已有受信任、自管的 OpenAI 兼容网关，可先用 eNote 现有「设置 → AI 模型 → API Key」，填网关 Base URL（含 `/v1`，不含 `/chat/completions`）、网关 Key 和模型。该 Panel 文档称其兼容非流式 Chat Completions；需用合成文本做「测试连接」，不要先发真实笔记。账号登录发生在网关侧，这不是 eNote 内直接登录。
2. **只在确认账号授权和模型通道都适用于 eNote 后做原生登录。** 从 [`go/openai_auth.go`](../go/openai_auth.go)、[`go/ui/js/openaiflow.js`](../go/ui/js/openaiflow.js) 复用登录状态、打开系统浏览器、设置页查询状态和断开连接的结构，不照搬 ChatGPT 的回调粘贴。对轮询式协议，Go 持有短期登录尝试并负责轮询上游；UI 只查询本地状态。登录地址按已确认的 HTTPS 域名校验；本地认证接口要校验会话；凭据不进入 WebView、日志或备份；刷新串行化，断开连接要取消进行中的登录。
3. **推理独立做最小垂直切片。** 如需新增 provider，在 [`go/config.go`](../go/config.go) 的 `Settings.normalize` 和 [`go/llm.go`](../go/llm.go) 的 `callLLM` 增加分支。首版只选一个经验证的文本模型，将流式增量合成完整正文，继续使用现有笔记 JSON 解析；不做多账号、额度面板、导入其他应用凭据或多种模型协议。先用模拟上游覆盖等待、超时、取消、刷新冲突、断流及 401，再验收一个真实账号。

## 实验版进度

[`go/workbuddy.go`](../go/workbuddy.go) 已独立实现上述国内个人账号切片，首版固定 `hy3`。真实上游已确认能返回受信任的浏览器登录地址，未授权时轮询确实返回等待状态；未使用真实账号完成授权、查询账号或发送模型请求。Go 测试用模拟上游覆盖这些阶段。若上游拒绝未批准的服务通道，客户端会报告失败，不模拟官方客户端身份。
