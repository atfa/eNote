# 交接（STT 换 SenseVoice + 下载进度 UI）

日期：2026-12-03 · 设备：vivo V2545A（Android 17，bootloader 锁死）· 环境：Termux + Shizuku/rish

---

## 1. 本轮完成了什么

### a) 语音引擎：vivo 私有 ASR → SenseVoice-Small（int8 ONNX）
已提交 `9aebb4d`。要点（细节见 commit message）：

- 模型 **不打包进 APK**，首启下载到 `filesDir/stt-sensevoice/`；也可预置到
  `Android/data/dev.xduo.enote/files/stt-sensevoice/` 直接搬入（1.9 s 就绪，不走网络）。
- `new OfflineRecognizer(null, cfg)` —— assetManager 必须传 null，传了 sherpa-onnx 会把绝对
  路径当 asset 查，失败后 **abort() 整个进程**（症状：有蒙版、无波形、无报错）。
- 移除 vivo ASR：删 `src/com/vivo/speechsdk/`、`assets/stt/`（84 MB）、20 个 vivo 专用 .so。
  OCR 保留（`libvcap_core.so` / `libvcap_opencl.so` / `libocr_general.so` + `assets/mdl_ocr/*`）。
- APK 从 98.5 MB 降到 **24.9 MB**。
- 遗留风险（未解决，见 §4）：许可证非 MIT、非真流式、常驻 568 MB RSS。

### b) 下载进度 UI（本轮新增，未提交）
之前首启下载 239 MB 时**界面上什么都看不见**：进度只写进 Go 的日志和录音面板那行小字，
设置页不重绘就看不到；也没有手动重试。现在设置页「离线语音」卡里有完整状态机。

**数据通路**（新增的部分加粗）：

```
SttEngine.Dl  ──►  SttHelper.publish()  ──►  Bridge.nativeSetStt  +  **nativeSetSttProgress**
                                                    │
                                          Go appInfo()  **sttProgress**
                                                    │
                             /api/state  ──►  pollflow.refresh  ──►  S.info
                                                    │
                                     **components/blocks.js: SettingsSttCard**
```

**状态机**：`idle`（未下载 + 「下载」按钮）→ `downloading`（进度条 + % + 已下/总量 + 速率 + 文件名）
→ `verifying`（sha256 那几秒不再静默）→ `ready`；任一环节失败 → `failed`（错误原因 + 「重试」）。

**幂等**：`SttHelper.retry()` 在已就绪或正在下载时直接返回，按钮可以连点。

---

## 2. 改动文件

| 文件 | 改动 |
|---|---|
| `src/dev/xduo/enote/SttEngine.java` | 新增 `Dl` 值对象（state/pct/got/total/bytesPerSec/error/text）+ `toJson()`；`Progress.onProgress` 签名从 `String` 改为 `Dl`；下载/校验/失败各阶段上报 |
| `src/dev/xduo/enote/SttHelper.java` | `publish()` 统一发 info + JSON；新增 `progressJson()`、`retry()`、`busy` 闩 |
| `src/dev/xduo/enote/Bridge.java` | 新增 `nativeSetSttProgress(String)` 与 `@JavascriptInterface sttDownload()` |
| `go/app.go` | `sttProgress` / `sttProgressState` + `setSTTProgress()`（日志只在 state 变化时写，否则一次下载刷满 log） |
| `go/main.go` | `Java_dev_xduo_enote_Bridge_nativeSetSttProgress` 桥 |
| `go/pipeline.go` | `appInfo()` 增 `sttProgress`（**不能进 SIG_SKIP**，否则进度条不动） |
| `go/web.go` | `/api/log` 同步带上 |
| `go/ui/js/settingsflow.js` | `sttDownload()`：调 `window.Android.sttDownload()` + 刷一次状态 |
| `go/ui/js/app.js` | import + HOST 对象 + `HOST_KEYS['sheet:settings']` 三处登记 |
| `go/ui/js/components/blocks.js` | `SettingsSttCard` 重写：`dl` computed 解析 JSON，模板不出现函数调用（闸门⑮） |
| `go/ui/css/views/settings.css` | `.stt-dl*` 一组样式（全用 `--s*/--r*/--acc/--bad`，裸 px 会被闸门拦） |

---

## 3. 验证状态

- ✅ `./build.sh` 通过，APK 26 094 301 B，versionCode 6
- ✅ `./install.sh` 装上并启动
- ✅ `GET /api/state` 返回
  `{"state":"ready","file":"","pct":0,"got":0,"total":0,"bytesPerSec":0,"error":"","text":"sensevoice-small-int8 / sherpa-onnx 2.0.3 就绪"}`
- ✅ 日志出现 `stt progress: ready 0%`
- ⚠️ `node tools/ui_test.js`：**3 项 FAIL，但都是 HEAD 上就有的**（`setProvider` / `setChatGPTModel`
  / `pasteOpenAI` 不在导出表，来自 `go/ui/js/views/settings.js`，本轮没碰这个文件）。
  已用 `git stash` 对比确认：改动前后 FAIL 数都是 3，本轮无回归。
- ❏ **未做**：真机上看设置页截图（下载中/失败两态没截图核对过，只验证了 `ready` 态的数据）。
  要补的话：`rish -c "input tap ..."` 开设置页 + `screencap`。

---

## 4. 下一步（按优先级）

1. **提交本轮改动**（11 个文件，工作区干净后再切环境）。
2. **修 HEAD 上那 3 项 ui_test FAIL** —— 不是我改坏的，但闸门红着不该长期留着。
3. **确认 SenseVoice/FunASR 许可证**：FunASR Model License v1.1「研究/学习用途」，商用分发前必须问清
   （上游 issue #3715 至今未关）。
4. **低内存设备释放引擎**：SenseVoice 常驻 568 MB RSS，建议空闲一段时间后 unload。
5. **非流式的体验取舍**：现在每 600 ms 整段重解码（RTF 0.029，约 15 ms CPU）。要不要保留 vivo 引擎做
   真流式 partial，由你定；两个引擎都在 APK 里会涨回 ~100 MB。
6. **`debuggable` 决策**：现在靠 `android:debuggable="true"` 才能 `run-as` 读日志。发正式版要么去掉
   debuggable（则失去 rish 读私有目录），要么把测试日志写到 `getExternalFilesDir()`。

---

## 5. 环境要点（换环境时注意）

- **安装/驱动全靠 Shizuku rish**：`/data/data/com.termux/files/usr/bin/rish` → `rish_shizuku.dex`，
  跑在 **uid 2000（shell）**，不是 root。
- **`rish -c` 无论成败都返回 0** —— 所以 `install.sh` 用「外部存储中转 + 校验字节数」而不是信退出码。
- **虚拟屏不可用**：SELinux 拒 shell 读 `special_zygote`，且 vivo 的 UltraFramework 在 shell 上下文里
  加载不到 `android.os.ufw.UltraFrameworkComponentFactoryImpl` → `app_process` 起不来。
  结论：无 root 的 vivo 上 `vd.sh` 用不了；物理屏驱动（am start / input / screencap / dumpsys）全部可用，
  代价只是测试时应用占住前台。
- **KernelSU 装不了**：bootloader 锁死（`ro.boot.flash.locked=1`、verifiedbootstate=green），
  vivo 官方不给解锁。管理器显示「未安装」不是故障，是「官方支持但你需要刷 boot 镜像」。
  已装的 KernelSU APK 无害也无用，可卸。
- **GitHub API 被拦**：fake-IP 代理把 `198.18.0.0/15` 当内网地址拒了。要在 `web-search.json` 里配
  `ssrf.allowRanges: ["198.18.0.0/15"]`。
- **模型校验值**（改模型时别写错，之前把 SHA-1 当 SHA-256 用导致 http 416 死循环）：
  - `model.int8.onnx` 239 233 841 B，sha256 `c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51`
  - `tokens.txt` 315 894 B，sha256 `f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc`
