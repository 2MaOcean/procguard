#!/usr/bin/env bash
# ProcGuard 构建脚本：本地与 GitHub Actions 通用
# 用法: bash build.sh <android.jar> <build-tools/bin 目录> [输出目录]
#   例: bash build.sh "$ANDROID_HOME/platforms/android-34/android.jar" "$ANDROID_HOME/build-tools/34.0.0" out
set -euo pipefail

AJAR="$1"; BTBIN="$2"; OUT="${3:-out}"
ROOT="$(cd "$(dirname "$0")" && pwd)"
BUILD="$ROOT/build"
LIBS="$ROOT/libs"
M2="${M2:-https://maven.aliyun.com/repository/public}"
M2G="${M2G:-https://maven.aliyun.com/repository/google}"

fetch() { # fetch <dest-file> <url> [备选url...]
  local dest="$1"; shift
  [ -s "$dest" ] && return 0
  mkdir -p "$(dirname "$dest")"
  local u
  for u in "$@"; do
    if curl -fsSL --retry 2 -o "$dest" "$u"; then echo "  ok: $u"; return 0; fi
  done
  echo "  下载失败: $dest"; return 1
}

echo "== 1/5 下载依赖 (Shizuku aar) =="
mkdir -p "$LIBS"
fetch "$LIBS/api.aar" \
  "$M2/dev/rikka/shizuku/api/13.1.5/api-13.1.5.aar" \
  "https://repo1.maven.org/maven2/dev/rikka/shizuku/api/13.1.5/api-13.1.5.aar"
fetch "$LIBS/provider.aar" \
  "$M2/dev/rikka/shizuku/provider/13.1.5/provider-13.1.5.aar" \
  "https://repo1.maven.org/maven2/dev/rikka/shizuku/provider/13.1.5/provider-13.1.5.aar"
fetch "$LIBS/shared.aar" \
  "$M2/dev/rikka/shizuku/shared/13.1.5/shared-13.1.5.aar" \
  "https://repo1.maven.org/maven2/dev/rikka/shizuku/shared/13.1.5/shared-13.1.5.aar" || true
fetch "$LIBS/aidl.aar" \
  "$M2/dev/rikka/shizuku/aidl/13.1.5/aidl-13.1.5.aar" \
  "https://repo1.maven.org/maven2/dev/rikka/shizuku/aidl/13.1.5/aidl-13.1.5.aar"
fetch "$LIBS/annotation.jar" \
  "$M2G/androidx/annotation/annotation/1.3.0/annotation-1.3.0.jar" \
  "https://dl.google.com/android/maven2/androidx/annotation/annotation/1.3.0/annotation-1.3.0.jar"
CLSDIR="$LIBS/classes"
rm -rf "$CLSDIR"; mkdir -p "$CLSDIR"
for a in "$LIBS"/*.aar; do
  [ -e "$a" ] || continue
  unzip -p "$a" classes.jar > "$LIBS/_c.jar"
  (cd "$CLSDIR" && unzip -oq "$ROOT/libs/_c.jar")
done
rm -f "$LIBS/_c.jar"
(cd "$CLSDIR" && unzip -oq "$LIBS/annotation.jar")
(cd "$CLSDIR" && jar cf "$LIBS/classes-all.jar" .)
echo "  依赖合并完成: $(ls -la "$LIBS/classes-all.jar" | awk '{print $5}') bytes"

echo "== 2/5 资源编译 (aapt2) =="
rm -rf "$BUILD"; mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"
"$BTBIN/aapt2" compile --dir "$ROOT/app/res" -o "$BUILD/res.zip"
"$BTBIN/aapt2" link -o "$BUILD/base.apk" -I "$AJAR" \
  --manifest "$ROOT/app/AndroidManifest.xml" \
  --java "$BUILD/gen" \
  --min-sdk-version 23 --target-sdk-version 33 \
  "$BUILD/res.zip"

echo "== 3/5 编译 (javac) =="
find "$ROOT/app/src" "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
echo "  $(wc -l < "$BUILD/sources.txt") 个源文件"
javac -source 8 -target 8 -encoding UTF-8 -nowarn \
  -cp "$AJAR:$LIBS/classes-all.jar" \
  -d "$BUILD/classes" @"$BUILD/sources.txt"

echo "== 4/5 dex (d8) =="
CLASSES=$(find "$BUILD/classes" -name '*.class' | tr '\n' ' ')
# shellcheck disable=SC2086
"$BTBIN/d8" --release --min-api 23 --lib "$AJAR" \
  --output "$BUILD/dex" $CLASSES "$LIBS/classes-all.jar"
(cd "$BUILD" && for d in dex/classes*.dex; do zip -qj base.apk "$d"; done)

echo "== 5/5 对齐与签名 =="
"$BTBIN/zipalign" -f 4 "$BUILD/base.apk" "$BUILD/aligned.apk"
mkdir -p "$ROOT/$OUT"
"$BTBIN/apksigner" sign \
  --ks "$ROOT/procguard.keystore" --ks-pass pass:procguard123 \
  --ks-key-alias procguard --key-pass pass:procguard123 \
  --out "$ROOT/$OUT/procguard.apk" "$BUILD/aligned.apk"
"$BTBIN/apksigner" verify "$ROOT/$OUT/procguard.apk" && echo "签名校验通过"
ls -la "$ROOT/$OUT/procguard.apk"
echo "== 构建完成: $OUT/procguard.apk =="
