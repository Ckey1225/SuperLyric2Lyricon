# SuperLyric2Lyricon

把 **SuperLyric 5.0** 发布的歌词桥接给 **词幕（Lyricon）** 的 Android 小工具。
普通 App + 前台服务，不需要 Xposed / LSPosed 作用域。

## 版本与依赖

- SuperLyricApi **5.0**（`com.hchen.superlyricapi`，v4 帧接口 + 兼容层，源码构建后发布到 mavenLocal）
- Lyricon Provider **0.1.70**（`io.github.proify.lyricon:provider:0.1.70` + `lyric:model:0.1.70`）
- 包名 `com.superlyric2lyricon`，minSdk 27，compileSdk 37，targetSdk 36
- 构建：JDK 21 + AGP 8.10.1 + Kotlin 2.3.20 + Gradle 8.14（本机已有发行版）

## 功能

- 后台单线程串行处理 SuperLyric binder 回调与 Lyricon provider 调用
- 启动时创建 Lyricon Provider 并 `register()`，同时 `SuperLyric.receiver().register(listener)`
- 启动后调用 `latest()` 同步当前会话（Active / Ended / Idle / Unavailable）
- 每 3 秒健康检查：`SuperLyric.status()`、`isRegistered(listener)`、Lyricon 连接状态；掉订阅 / 断开自动重注册，Lyricon 重连后重发当前歌曲、位置和播放状态
- 歌曲内容签名变化时才 `setSong`，否则只更新位置与播放状态，避免每句闪烁
- `onLyric` 立即 `setPosition(view.positionAt())`；另有 750ms 定时器用 `positionAt(SystemClock.elapsedRealtime())` 推进进度（暂停时用快照 position）
- 播放状态：`PLAYING` → true；`PAUSED`/`STOPPED`/`ERROR`/`BUFFERING`/null → false
- `onStop`：`setPlaybackState(false)` + `setSong(null)`，清理缓存，不残留上一首
- 歌词转换：修复 `end <= begin` 的行与逐字（`nextLine.start` / `start + 1000` / `+1` 兜底），过滤空文本行，`translation == "//"` 或空白丢弃，`phonetic` 映射到 `roma`，`duration` 缺失时用最后一行 `end`
- UI：显示桥接服务 / SuperLyric 状态（UNAVAILABLE / DENIED / LEGACY / V4 / V5）/ 词幕连接状态 / 当前歌曲与歌词行 / 播放进度，开始停止按钮，使用说明，日志面板（可开关、清空、导出）

## 构建

### 1. 构建 SuperLyricApi 5.0 到本地 Maven

```powershell
cd C:\Users\Administrator\project\SuperLyricApi
# 使用本机已有的 Gradle 9.8.2（wrapper 的 9.7.1 下载较慢时）
& 'C:\Users\Administrator\.gradle\wrapper\dists\gradle-9.8.2-bin\8wepis63pzuhrlfaiy04bagwu\gradle-9.8.2\bin\gradle.bat' `
  :legacy:publishToMavenLocal :api:publishToMavenLocal --console=plain -x test
```

发布产物：`~/.m2/repository/com/github/HChenX/SuperLyricApi/5.0/` 与 `SuperLyricApiLegacy/5.0/`。

### 2. 构建桥接 App

```powershell
cd C:\Users\Administrator\project\superlyric2lyricon
& 'C:\Users\Administrator\.gradle\wrapper\dists\gradle-8.14-bin\2yc9rdobpnrnzfbln4rtd27yw\gradle-8.14\bin\gradle.bat' `
  :app:assembleDebug --console=plain
```

产物：`app/build/outputs/apk/debug/app-debug.apk`（debug 签名，可直接安装）。

## 安装与配置

1. **SuperLyric 5.0**：确认模块已安装启用，作用域勾选受支持的音乐 App；重启手机或重启音乐 App。
2. **授权本 App**：打开 SuperLyric 管理器，在授权列表允许 `SuperLyric2Lyricon`。若本 App 显示 `DENIED` 即表示未授权。
3. **词幕（Lyricon）**：确认词幕已安装、其模块作用域包含「系统界面（System UI）」并已重启生效。
4. **桥接 App**：安装并打开，点击「启动桥接服务」，允许通知权限，保持前台通知常驻。
5. **词幕侧确认**：打开词幕「歌词提供服务」页面，应出现 **SuperLyric2Lyricon**（带逐字 / 翻译标签）。
6. 在受支持的音乐 App 播放歌曲，词幕状态栏歌词、逐字高亮、翻译与进度应同步；暂停/继续/拖动/切歌/退出播放器都会自动同步。

## 排错

- 词幕列表看不到 Provider：确认 Manifest 中 `lyricon_module` 元数据与 `$syllable` / `$translation` 标签数组存在；重启 System UI 或词幕后重开本 App。
- `SuperLyric` 显示 `UNAVAILABLE`：确认 SuperLyric 5.0 模块已启用并重启过。
- `SuperLyric` 显示 `DENIED`：在 SuperLyric 模块里授权本 App。
- 收不到歌词：确认音乐 App 在 SuperLyric 支持列表且作用域已勾选、桥接服务前台运行；查看日志面板。
- 歌词不滚动/进度不对：确认日志里出现 `setPosition` / `setPlaybackState(true)`，且 SuperLyric 状态为 V5（V4 也兼容，LEGACY 3.x 请升级）。

## 已知限制 / 未验证项

- 本机仅完成编译与 JVM 单元测试，尚未在真机上验证 SuperLyric 5.0 模块与词幕的实际联调效果（需要手机上已安装 SuperLyric 5.0 与词幕）。
- SuperLyric 4.0 服务端（V4）未单独真机验证；3.x（LEGACY）仅保持兼容，不推荐。
- 词幕会过滤 `begin >= end`、`duration <= 0`、空文本的行；转换时已尽量修复，但若上游 SuperLyric 发布的原始行数据本身有误，仍可能被词幕丢弃。
- 前台服务使用 `specialUse` 类型，部分国产 ROM 的省电策略可能仍需手动允许自启动/后台运行。
- 未使用 GitHub Actions 构建，未改动旧仓库远端；本地构建产物为 debug 签名。
