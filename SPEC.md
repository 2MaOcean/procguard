# ProcGuard（进程管家）实现规格 v3（浅色清新 UI）

目标：一个基于 Shizuku（ADB shell 权限）的安卓进程管理工具。
纯 Java（无 Kotlin、无 AndroidX，仅依赖 Shizuku 官方 aar），中文 UI。
**代码写在本目录 `app/` 下，不要动 build.sh / .github / keystore / README（Lead 负责）。**

## 工程结构

```
app/
  AndroidManifest.xml
  src/com/procguard/app/*.java
  res/values/styles.xml  res/values/colors.xml
  res/layout/activity_main.xml  page_proc.xml  page_keep.xml  page_log.xml
  res/layout/item_proc.xml  item_keep.xml
  res/drawable/*.xml（见「风格约束」）  res/drawable/ic_launcher.xml（vector 盾牌）
```

- 包名 `com.procguard.app`，minSdk 23，targetSdk 33（aapt2 link 由 build.sh 传参）
- **UI 用 XML 布局 + Java findViewById（必须引用 R 类），样式遵循下方「风格约束」：类原生浅色清新风格，基于 DeviceDefault 主题自定义颜色，不引入 Material Components**

## Manifest 要求

```xml
<manifest package="com.procguard.app">
  <uses-sdk 不写，build.sh 传 />
  权限：FOREGROUND_SERVICE、RECEIVE_BOOT_COMPLETED、POST_NOTIFICATIONS、QUERY_ALL_PACKAGES、
        moe.shizuku.manager.permission.API_V23（uses-permission）
  <application android:label="进程管家" android:icon="@drawable/ic_launcher"
      android:theme="@style/AppTheme" android:allowBackup="false">
    <activity MainActivity exported=true launchMode=singleTask，intent-filter MAIN/LAUNCHER/>
    <service KeepAliveService exported=false/>
    <receiver BootReceiver exported=true，intent-filter BOOT_COMPLETED/>
    <provider android:name="rikka.shizuku.ShizukuProvider"
        android:authorities="com.procguard.app.shizuku"
        android:multiprocess="false" android:enabled="true" android:exported="true"
        android:permission="android.permission.INTERACT_ACROSS_USERS_FULL"/>
  </application>
  <queries><package android:name="moe.shizuku.privileged.api"/></queries>
</manifest>
```

## 依赖 API（Shizuku 13.1.5 aar，编译时 classpath 由 build.sh 提供）

```java
rikka.shizuku.Shizuku：
  static boolean pingBinder()
  static int checkSelfPermission()          // PackageManager.PERMISSION_GRANTED / PERMISSION_DENIED
  static void requestPermission(int requestCode)
  static void addRequestPermissionResultListener(Shizuku.OnRequestPermissionResultListener l)
  static void removeRequestPermissionResultListener(...)
  static void addBinderReceivedListener(Shizuku.OnBinderReceivedListener l)   // onBinderReceived()
  static void addBinderDeadListener(Shizuku.OnBinderDeadListener l)           // onBinderDead()
  static void removeBinderReceivedListener / removeBinderDeadListener
  static Shizuku.RemoteProcess newProcess(String[] cmd, String[] env, String dir)
Shizuku.RemoteProcess extends Process（getInputStream/getErrorStream/exitValue/waitFor/destroy）
```
OnRequestPermissionResultListener 回调签名：`void onRequestPermissionResult(int requestCode, int grantResult)`。

## 核心类清单（app/src/com/procguard/app/）

### 1. Ui.java — 工具
- `ExecutorService EXEC`（2 线程）、`void bg(Runnable)`、`void ui(Runnable)`
- `void toast(Context, String)`
- 颜色常量（浅色清新）：BG 0xFFF5F8FD、CARD 0xFFFFFFFF、ACCENT 0xFF0B57D0、GOOD 0xFF188038、WARN 0xFFE8710A、BAD 0xFFD93025、TXT 0xFF1A1C1E、DIM 0xFF5C5F6B、SYS 0xFF7C4DFF、SUBBG 0xFFD9E7FF（选中胶囊/次级容器）
- `void dp(Context, View, int l,int t,int r,int b)` 像素换算辅助（可选）

### 2. ShizukuShell.java — 特权执行
- `static boolean ready()`（pingBinder + checkSelfPermission==GRANTED）
- `static Result exec(String cmd)`：`Shizuku.newProcess(new String[]{"sh","-c",cmd}, null, null)`
  - 线程内读 stdout+stderr（各自独立线程读避免阻塞，合并），waitFor，输出上限 2MB 截断
  - Result：`int code; String out;`
  - exec 必须只能在后台线程调用（调用方用 Ui.bg）
- 未 ready 时 Result code=-1 out="Shizuku 未授权"

### 3. ProcScanner.java — 进程快照
- `static Snapshot scan()`（后台线程）：经 ShizukuShell 执行下面的 dump 脚本，解析文本
- `Snapshot`：`List<Proc> list; long takenAt; long clk; long pageSize; long memTotalKb; long memAvailKb;`
- `Proc` 字段：pid, uid, state, name, cmdline, pkg(=cmdline 首个 token 或 name), oomAdj(int, 读不到=9999), rssKb, threads, utime, stime, startTimeTicks, isKernel(name 以'['开头), cpuPct(差分填充)
- uid>=10000 视为应用进程；pkg 由 cmdline 首段取（去掉 ':' 后缀的子进程名保留在 name）
- 差分：Snapshot 内对与上次同 pid 的 utime+stime 求差 / (clk * dtSeconds) * 100 = cpuPct；首帧为 0
- dump 脚本（一条 sh -c 执行，勿改动语义）：
```sh
CLK=$(getconf CLK_TCK 2>/dev/null); : ${CLK:=100}
PG=$(getconf PAGESIZE 2>/dev/null); : ${PG:=4096}
echo "meta|clk|$CLK|pg|$PG"
awk '/^(MemTotal|MemAvailable):/{printf "m|%s|%s\n",$1,$2}' /proc/meminfo
for d in /proc/[0-9]*; do
  p=${d##*/}
  [ -r "$d/stat" ] || continue
  awk -v P="$p" '{match($0,/\((.*)\)/); nm=substr($0,RSTART+1,RLENGTH-2); n=split(substr($0,RSTART+RLENGTH+2),a," "); printf "p|%s|%s|%s|%s|%s|%s|%s|%s\n",P,nm,a[1],a[12],a[13],a[18],a[20],a[22]}' "$d/stat" 2>/dev/null
  awk -v P="$p" '/^Uid/{printf "u|%s|%s\n",P,$2; exit}' "$d/status" 2>/dev/null
  printf 'o|%s|%s\n' "$p" "$(cat $d/oom_score_adj 2>/dev/null || echo 9999)"
  if [ -r "$d/cmdline" ]; then cmd=$(tr '\0\n' '  ' < "$d/cmdline" 2>/dev/null); [ -n "${cmd// /}" ] && printf 'c|%s|%s\n' "$p" "$cmd"; fi
done
echo end
```
  解析规则：`p|pid|name|state|utime|stime|threads|starttime|rssPages`（a[22]=rss 页）；`u|pid|uid`；`o|pid|oomAdj`；`c|pid|cmdline`；`m|MemTotal:|kb`；`meta|clk|..|pg|..`；`end` 结束。rssKb = rssPages * pg / 1024。
- 分组方法 `int group(Proc)`：返回常量
  - kernel（name 带括号或以[开头）→ GROUP_KERNEL
  - oomAdj<=0 → GROUP_FORE（前台/常驻；adj==-1000 persistent）
  - 1..199 → GROUP_VISIBLE（可见/前台服务/可感知）
  - 200..899 → GROUP_SERVICE（后台服务）
  - >=900 → GROUP_CACHED（缓存）
  - uid<10000 且非上述 → GROUP_SYSTEM
  常量顺序：FORE, VISIBLE, SERVICE, CACHED, SYSTEM, KERNEL

### 4. Apps.java — 包名信息
- `static Map<String,String> labels(Context)`：PackageManager.getInstalledPackages(GET_ACTIVITIES 为 0 即可) 建 pkg→label 缓存（构建于后台线程，60s 失效）；查不到用包名本身
- 仅用于显示名；无图标（列表紧凑）

### 5. ProcActions.java — 全部操作（都在后台线程执行，返回用户可读结果写 LogBus）
- `killPid(int pid)` → `kill <pid>`
- `forceStop(String pkg)` → `am force-stop <pkg>`
- `gentleKill(String pkg)` → `am kill <pkg>`
- `makeIdle(String pkg)` → `cmd activity make-uid-idle <pkg>`
- `standbyBucket(String pkg, String level)` → `am set-standby-bucket <pkg> <active|working_set|frequent|rare|restricted>`
- `trimMemory(String pkg)` → `am send-trim-memory <pkg> RUNNING_CRITICAL`
- `renice(int pid, int nice)` → `renice -n <nice> -p <pid>`（多会失败，如实记录："shell 权限无法修改他人进程的调度优先级，需要 root"）
- `whitelistAdd(String pkg, boolean add)` → `dumpsys deviceidle whitelist +<pkg>` / `+ 改 -`
- `appopsAllowBg(String pkg)` → `cmd appops set <pkg> RUN_ANY_IN_BACKGROUND allow`
- `openApp(String pkg)` → `monkey -p <pkg> -c android.intent.category.LAUNCHER 1`
- `aliveByUid(...)` 保活探测见 KeepAliveService
- 每个方法：exec → 取退出码；成功（code==0）记 GOOD 行，失败记 BAD 行（附 stderr 尾 200 字符）

### 6. Prefs.java — SharedPreferences 封装（名 "procguard"）
- `keepPkgs`：String（JSON 数组，对象 {"pkg","enabled"}；用 org.json，系统自带 org.json.JSONObject/JSONArray 可用）
- `guardEnabled:boolean`（默认 true）、`serviceEnabled:boolean`(true)、`scanIntervalMs`(2000)、`keepIntervalS`(30)
- `sortMode:String`("cpu")、`onlyApps:boolean`(false)
- get/set 方法，JSON 解析用 try-catch 容错

### 7. LogBus.java — 日志
- 单例 ArrayDeque<String> 上限 600；`void log(String msg, int tone)`（tone: 0 普通灰 1 GOOD 2 WARN 3 BAD）
- 行前缀时间 `MM-dd HH:mm:ss`
- `void addListener(Runnable)` / `removeListener`（日志页刷新）
- `String dump()`（拼接）；文件追加写 `context.getExternalFilesDir(null)/prockit.log`（失败忽略）

### 8. KeepAliveService.java — 前台服务 + 保活轮询
- onStartCommand START_STICKY；onCreate 建 NotificationChannel("keepalive","进程管家"，IMPORTANCE_LOW)，startForeground(1, 通知（内容："保活运行中 · N 个受保护应用"）)
- 工作线程循环（volatile running）：每 keepIntervalS：
  1. 读 Prefs.keepPkgs 中 enabled 的包
  2. ShizukuShell ready 时执行探测脚本：
```sh
for pkg in <pkg1> <pkg2>...; do
  f=0
  for d in /proc/[0-9]*; do [ -r "$d/cmdline" ] || continue
    c=$(head -c 120 "$d/cmdline" | tr '\0' ' '); [ "${c%% *}" = "$pkg" ] && f=1 && break
  done
  echo "$pkg|$f"
done
```
     （无包时跳过）输出 `pkg|1 存活 / pkg|0 死亡`
  3. 死亡 → `monkey -p <pkg> -c android.intent.category.LAUNCHER 1` 拉起 + LogBus WARN "保活：<pkg> 不在运行，已拉起" + 更新通知
  4. 每 10 个周期顺带把 whitelist/appops/bucket=active 重放（"修复"），仅对 enabled 包
- 无 Shizuku 时：循环照跑但每轮只记一条 DEBUG（避免刷屏：状态变化才记）
- onDestroy 停线程；静态 `void start(Context)` / `void stop(Context)`（startForegroundService 兼容 26+ 用 ContextCompat 不行（无 androidx）→ 直接 context.startForegroundService(intent)，SDK<26 用 startService，23 起步直接 if 判断 Build.VERSION）

### 9. GuardInstaller.java — Shizuku 侧守护（自保护核心）
- 脚本常量 GUARD_SH（内部所有输出重定向到 /data/local/tmp/procguard-guard.log，stdout 不出数据避免管道阻塞）：
```sh
# procguard-guard-v1
(while true; do
  f=0
  for d in /proc/[0-9]*; do [ -r "$d/cmdline" ] || continue
    c=$(head -c 120 "$d/cmdline" | tr '\0' ' '); [ "${c%% *}" = "com.procguard.app" ] && f=1 && break
  done
  if [ $f = 0 ]; then
    echo "$(date '+%F %T') app dead, restart" >> /data/local/tmp/procguard-guard.log
    monkey -p com.procguard.app -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
  fi
  sleep 15
done) >> /data/local/tmp/procguard-guard.log 2>&1
```
- `void start()`：exec GUARD_SH（经 ShizukuShell，sh -c 启动后台子 shell：脚本末尾加 `&` 使 sh 立即退出、循环留在 Shizuku 服务进程下——即命令写成 `GUARD_SH\nexit 0`？注意：若 newProcess 的 sh 等待子 shell 退出会阻塞。正确做法：`nohup sh -c '<循环体>' >/dev/null 2>&1 &\nexit 0`，或循环体后台化 + 末尾 exit。采用：`sh -c "(while ...; done) >> log 2>&1 &" ` 整体加 & 内嵌。写成 exec("nohup sh -c 'while ...' >/dev/null 2>&1 & echo started")——引号嵌套小心：外层 Java 字符串→ sh -c 参数。实现时把循环体写入临时文件再执行更稳：
  exec: `echo '循环体' > /data/local/tmp/procguard-guard.sh; chmod 700 ...; nohup sh /data/local/tmp/procguard-guard.sh >/dev/null 2>&1 & echo ok`
  循环体含单引号需转义——循环体里避免用单引号（date 格式用双引号即可）。**最终采用临时文件方案**，Java 里循环体字符串不含单引号。
- `void stop()`：exec `pkill -f procguard-guard.sh`（toybox pkill 支持 -f；失败则 pgrep -f + kill 逐个）。同时清理日志文件可保留
- `boolean running()`：exec `pgrep -f procguard-guard.sh` code==0 && 输出非空
- UI 开关触发 start/stop；App 启动时若 Prefs.guardEnabled 且 Shizuku ready 且 !running() → 自动补启

### 10. BootReceiver.java
- BOOT_COMPLETED → LogBus 记录 → 若 Prefs.serviceEnabled → startForegroundService(KeepAliveService)

### 11. MainActivity.java — 主界面
主题 @style/AppTheme（styles.xml：parent Theme.DeviceDefault.Light.NoActionBar，浅色；windowBackground=@color/bg，colorAccent=@color/accent，windowLightStatusBar=true，statusBarColor=@color/bg）
布局用 XML + Java findViewById：
- 根 LinearLayout vertical，BG
- 状态条 TextView（Shizuku 状态：绿"Shizuku 已授权" / 黄"等待 Shizuku…" / 红"未授权，点此授权"，可点击→请求权限或 ping）
- 内容 ViewFlipper（3 页）
- 底部 RadioGroup 水平 3 项：进程 / 保活 / 日志
- 菜单：用顶部一行小按钮（避免 menu xml）：进程页放 [刷新][排序:CPU▾][只看应用☑]
- 进程页：summary TextView（内存 已用/总 · 进程数 · 缓存数）+ ListView
- 保活页：ScrollView：说明 + 3 个 Switch（前台服务 / Shizuku 守护拉起 / 开机自启）+ 间隔选择（Spinner 或按钮循环 15/30/60）+ 受保护列表（每行：包名 + 状态点 + 删除）+ [添加应用]
- 日志页：ScrollView+TextView（等宽 Typeface.MONOSPACE 11sp）+ [清空][复制]
- 数据刷新：Ui.bg 定时（scanIntervalMs）扫描 → ui 更新 adapter；页面不可见时降频 5s
- 点列表项 → AlertDialog.setItems(new String[]{"结束进程","强制停止","温和清理(后台)","降为空闲","限制后台(严格)","恢复活跃","加入保活","打开应用","详情"}) 按进程类型过滤（系统进程只有 详情/结束进程/降为空闲；kernel 只能详情）
  - "加入保活" → Prefs 加入 + ProcActions 三连（whitelistAdd/appopsAllowBg/standbyBucket active）+ toast
  - "详情" → AlertDialog message：pid/uid/包名/进程名/adj/RSS/线程/状态/CPU%/累计CPU时间(utime+stime)/clk
- 排序：cpu（降序，缓存组置底）、mem（rss 降序）、oom（组内 adj 升序）—— "排序:CPU" 点击循环 切换并更新按钮文案
- 添加应用：后台取 getInstalledPackages 过滤 uid>=10000 且非自身 → AlertDialog.setItems 包名列表（label+pkg）→ 选择加入 Prefs + 立即三连保活动作 + 启动服务
- 生命周期：onResume 启动轮询 + Shizuku 监听器注册；onPause 暂停轮询 + 反注册；onDestroy 反注册 Shizuku 监听
- Shizuku 状态条逻辑：pingBinder()==false → "Shizuku 未运行：请打开 Shizuku App 启动服务后回来"；已运行未授权 → 点击 requestPermission(1001)；授权 → 绿
- POST_NOTIFICATIONS（SDK>=33）启动时 requestPermissions 一次
- 首次启动若 Prefs.guardEnabled → 尝试 GuardInstaller（授权后）
- OnRequestPermissionResultListener：GRANTED → 状态条绿 + 启动扫描 + 服务 + guard；否则红

### 12. ProcAdapter.java — BaseAdapter
- 两行 item：第一行 label+" "+徽标胶囊（浅色系：前台 #188038 / 可见 #0B57D0 / 服务 #00838F / 缓存 #9AA0A6 / 系统 #7C4DFF / 内核 #80868B，白字）；第二行 `pid · uid · adj · CPU x.x% · RSS x MB`（副文字色 DIM）
- 只看应用过滤 uid>=10000；数据 set 后 notifyDataSetChanged
- getView 复用 convertView；行高紧凑（文字 13sp/11sp）

## 风格约束
- 所有字符串中文字面量直接写在 Java
- 所有 Shizuku exec 只能在 Ui.bg 线程；UI 更新必须 Ui.ui
- 异常一律 catch 并写 LogBus（BAD），不允许静默
- 单文件不超过 ~400 行，拆类如上
- minSdk 23，可用 Java 8 语法与 lambda；标准库不额外限制
- 浅色清新设计：背景 #F5F8FD、卡片纯白 24dp 圆角、大标题 26sp medium、正文 14-15sp、副文 12sp DIM、主按钮 #0B57D0 胶囊白字、次级按钮 #D9E7FF 胶囊深蓝字、底部切换用胶囊选中块（#D9E7FF 底 + #0B57D0 字），整体留白充足、颜色鲜明不刺眼

## 验收（coder 自查）
- 所有类编译目标 Java 8，只用 android.* / org.json / rikka.shizuku.*
- 无未使用 import 之类低级错误；每个类文件头部一行注释说明职责
- Manifest 与类名一致（MainActivity/KeepAliveService/BootReceiver）
