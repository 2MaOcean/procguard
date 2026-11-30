# ProcGuard 进程管家

基于 **Shizuku（ADB shell 权限）** 的安卓进程管理工具：查看前后台进程、分析 CPU/内存占用、结束进程、调整后台策略、应用保活与死亡自动拉起，并保护自身进程不被杀死。

- 纯 Java + XML Views，浅色清新界面，无 AndroidX，仅依赖 [Shizuku API](https://shizuku.rikka.dev/)
- minSdk 23（Android 6.0+），targetSdk 33
- 签名固定（`procguard.keystore`），可覆盖安装

## 功能

**进程页**
- 自动扫描 `/proc`：前台 / 可见 / 服务 / 缓存 / 系统 / 内核 六组，徽标区分
- CPU 占用（差分采样）、内存 RSS、pid/uid/oom_score_adj 一目了然
- 排序：CPU / 内存 / 前后台；支持只看应用进程
- 操作（点任意进程）：
  - 结束进程（kill pid）
  - 强制停止（am force-stop）
  - 温和清理（am kill，仅后台）
  - 降为空闲（cmd activity make-uid-idle）
  - 限制后台（待机桶 restricted）/ 恢复活跃（active）
  - 内存修剪（am send-trim-memory）
  - 加入保活 / 打开应用

**保活页**
- 受保护应用列表：加入即自动执行 Doze 白名单 + 允许后台 + 活跃待机桶
- 存活探测（每 15/30/60 秒）：进程死亡立即经 shell 权限用 monkey 拉起
- 每 10 个周期自动"修复"重放白名单/后台策略，防止系统重置

**自保护（守护本应用）**
- 前台保活服务（常驻通知）
- **Shizuku 守护**：在 shell 侧常驻脚本，检测到本应用被杀后 15 秒内自动拉起 —— 即使 App 进程没了，守护仍在 Shizuku 服务里活着
- 开机自启（启动前台保活服务）

**日志页**：全部操作与守护行为留痕，可复制分享。

## 安装与使用

1. 安装 [Shizuku](https://github.com/RikkaApps/Shizuku/releases) 并启动服务（本机已用 Shizuku/无线调试授权 ADB 的可跳过）
2. 安装本 APK（Releases → `ci` 预发布 → `procguard.apk`）
3. 打开「进程管家」，点击顶部状态条完成 Shizuku 授权
4. 授权后进程列表立即可用；到「保活」页添加需要保护的应用

直链下载：`https://github.com/2MaOcean/procguard/releases/download/ci/procguard.apk`

## 权限边界（如实说明）

- shell 权限可以：结束/停止应用进程、设置待机桶、修改 Doze 白名单与 appops、拉起应用
- shell 权限**不能**：修改其他应用进程的调度优先级（renice 需要 root，App 会如实记录失败）
- Shizuku 服务停止时，shell 侧守护随之失效，此时由前台服务兜底

## 构建

推送到 main 即触发 GitHub Actions 自动构建（`build.sh`：aapt2 → javac → d8 → zipalign → apksigner），产物发布到 `ci` 预发布 Release。本地构建：

```bash
bash build.sh "$ANDROID_HOME/platforms/android-34/android.jar" "$ANDROID_HOME/build-tools/34.0.0" out
```
