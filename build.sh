#!/usr/bin/env bash
# Build, package and sign an APK on the phone: aapt2 -> javac -> d8(R8) -> zip -> apksigner.
# Config: ./app.env next to this script (created by new-project.sh).
#   ./build.sh                    (bash - never "sh build.sh")
#   R8_JAR=~/r8-full.jar ./build.sh   use a different dexer
set -euo pipefail
cd "$(dirname "$0")"
# app.env first: it decides PLATFORM_API, which is what $ANDROID_JAR is derived from.
[ -f app.env ] || { echo "ERROR: no app.env here (run new-project.sh)" >&2; exit 1; }
. ./app.env
LIB="$PWD/lib"; [ -f "$LIB/common.sh" ] || LIB="$PWD/../lib"
. "$LIB/common.sh"
load_app_env "$PWD"

OUT=out
rm -rf "$OUT"; mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/apk"

need aapt2 aapt2
[ -f "$ANDROID_JAR" ] || die "missing $ANDROID_JAR - run scripts/setup-toolchain.sh"
# 编译符号表可与 targetSdk 不同（见 app.env 注释）：manifest 属性/常量要新，运行时行为要旧。
: "${COMPILE_JAR:=${ANDROID_HOME:-$HOME/android-sdk}/platforms/android-${COMPILE_API:-$PLATFORM_API}/android.jar}"
[ -f "$COMPILE_JAR" ] || die "missing compile jar $COMPILE_JAR (COMPILE_API=${COMPILE_API:-$PLATFORM_API})"

echo "==> aapt2 compile (resources)"
LINK_RES=
if [ -d res ] && [ -n "$(ls -A res 2>/dev/null)" ]; then
  aapt2 compile --dir res -o "$OUT/res.zip"
  LINK_RES=$OUT/res.zip
fi

echo "==> aapt2 link (binary manifest + R.java, API $PLATFORM_API, min $MIN_API)"
# The manifest carries no <uses-sdk>: the api levels are passed here, so app.env is the
# single source of truth and the two cannot drift apart.
aapt2 link -o "$OUT/apk/base.apk" -I "$COMPILE_JAR" --manifest AndroidManifest.xml \
  --min-sdk-version "$MIN_API" --target-sdk-version "$PLATFORM_API" \
  --extra-packages io.github.atfa.lazytype \
  --auto-add-overlay --java "$OUT/gen" $LINK_RES

# libs/*.jar are vendored Java/Kotlin libraries compiled into the app (e.g. sherpa-onnx's
# STT API + kotlin-stdlib). They go on javac's classpath AND straight into d8, because the
# project has no Gradle to merge them.
CP="$COMPILE_JAR"
LIB_JARS=
if [ -d libs ]; then
  for j in libs/*.jar; do
    [ -f "$j" ] || continue
    CP="$CP:$j"
    LIB_JARS="$LIB_JARS $j"
  done
fi

echo "==> javac"
find src "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
[ -s "$OUT/sources.txt" ] || die "no .java files under src/"
# --release 8 + 平台 jar 在 classpath（而非 bootclasspath）：android.jar 里没有
# java.lang.invoke.LambdaMetafactory，当 bootclasspath 用时 lambda 编不过（lazytype 同此）。
javac -nowarn -Xlint:-options --release 8 \
  -classpath "$CP" \
  -d "$OUT/classes" "@$OUT/sources.txt"
find "$OUT/classes" -name '*.class' -print -quit | grep -q . || die "javac produced no classes"

echo "==> d8 (.class -> classes.dex)"
# Termux's own `d8` is R8 3.3 and dies on JDK-11+ NestMembers (anonymous classes).
if [ -f "$R8_JAR" ]; then
  DEXER=(java -cp "$R8_JAR" com.android.tools.r8.D8)
elif command -v d8 >/dev/null 2>&1; then
  DEXER=(d8); warn "using Termux d8 - it crashes on anonymous classes; set R8_JAR"
else
  die "no dexer: $R8_JAR missing and d8 not installed"
fi
"${DEXER[@]}" --release --lib "$COMPILE_JAR" --min-api "$MIN_API" --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class') $LIB_JARS

# --- Go native layer (optional) -----------------------------------------------------
# If go/ holds a cgo module, it is built with -buildmode=c-shared into
# lib/<abi>/lib$GO_LIB.so inside the apk; Java loads it with System.loadLibrary("$GO_LIB").
# Termux's go is preconfigured for GOOS=android GOARCH=arm64 CGO_ENABLED=1, so no NDK and no
# cross-toolchain is needed for this phone's own ABI. See references/go-native.md.
GO_DIR=${GO_DIR:-go}
if [ "${GO_LIB+set}" != set ]; then GO_LIB=app; fi   # set-but-empty GO_LIB = no JNI library
GO_BIN=${GO_BIN:-bin}
GO_BIN_DIR=${GO_BIN_DIR:-bin}
GO_LDFLAGS=${GO_LDFLAGS:--s -w}
GO_FLAGS=${GO_FLAGS:-}
GO_BIN_FLAGS=${GO_BIN_FLAGS:-}
# D17：build.json 是「WebView 里跑的就是刚装的这版」的凭据。设备是共享的（两个 worktree
# 轮流装），光看日志对不上号；测试拿这里的 sha 和页面里 __enote.build.sha 逐项比。
# sha 带 -dirty 后缀：本轮多次全量跑在未提交的树上，不标出来就是谎话。
# 必须在 go build / go test 之前写：ui/build.json 是 //go:embed all:ui 打进二进制的。
# 每次构建都变 → 进 .gitignore，不然每次构建都把工作区弄脏。
if [ -d "$GO_DIR/ui" ]; then
  BUILD_SHA=$(git rev-parse --short=12 HEAD 2>/dev/null || echo unknown)
  # 注意别写成 `git diff --quiet || git diff --cached --quiet || ...`：第二个 --quiet 返回 0
  # 会把链短路，未提交的工作区改动就标不出来（实测过）。
  if ! git diff --quiet 2>/dev/null || ! git diff --cached --quiet 2>/dev/null; then
    BUILD_SHA="$BUILD_SHA-dirty"
  fi
  # 版本号也抄进 build.json：设置 → 关于优先读 Android 桥的 PackageInfo，
  # 浏览器 / 测试环境没有桥时退回这里，两边都来自 AndroidManifest.xml（唯一来源）。
  BUILD_VERSION=$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' AndroidManifest.xml | head -n 1)
  BUILD_VERSION_CODE=$(sed -n 's/.*android:versionCode="\([^"]*\)".*/\1/p' AndroidManifest.xml | head -n 1)
  printf '{"sha":"%s","builtAt":"%s","app":"%s","version":"%s","versionCode":"%s"}\n' \
    "$BUILD_SHA" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$APP_PACKAGE" \
    "${BUILD_VERSION:-}" "${BUILD_VERSION_CODE:-}" > "$GO_DIR/ui/build.json"
  echo "==> build.json: $(cat "$GO_DIR/ui/build.json")"
fi
ABI=
if [ -f "$GO_DIR/go.mod" ]; then
  need go golang
  GO_ARCH=${GOARCH:-$(go env GOARCH 2>/dev/null || echo arm64)}
  case "$GO_ARCH" in
    arm64) ABI=arm64-v8a ;; arm) ABI=armeabi-v7a ;; 386) ABI=x86 ;; amd64) ABI=x86_64 ;;
    *) die "unsupported GOARCH: $GO_ARCH" ;;
  esac
  grep -q 'extractNativeLibs="true"' AndroidManifest.xml \
    || warn "manifest lacks android:extractNativeLibs=\"true\": there is no zipalign on device, so the .so may fail to load"
  mkdir -p "$OUT/native"
  PROJ=$PWD
  if [ "${GO_TEST:-0}" = 1 ]; then
    echo "==> go test"
    ( cd "$GO_DIR" && go test ./... )
  fi
  if [ -n "$GO_LIB" ]; then
    echo "==> go build -buildmode=c-shared (GOOS=android GOARCH=$GO_ARCH -> lib/$ABI/lib$GO_LIB.so)"
  ( cd "$GO_DIR" && env GOOS=android GOARCH="$GO_ARCH" CGO_ENABLED=1 \
      go build -buildmode=c-shared -trimpath -ldflags="$GO_LDFLAGS" $GO_FLAGS \
      -o "$PROJ/$OUT/native/lib$GO_LIB.so" . ) || die "go build failed"
  [ -f "$OUT/native/lib$GO_LIB.so" ] || die "go build produced no lib$GO_LIB.so"
  fi
  # Optional: go/bin/ is a pure-Go (cgo-free) static binary, shipped as lib<name>.so so that
  # pm install extracts it into nativeLibraryDir, where Java can Runtime.exec() it.
  # GO_BIN_FLAGS carries extra build args, e.g. '-tags server' for a Wails v3 server build.
  if [ -d "$GO_DIR/$GO_BIN_DIR" ]; then
    echo "==> go build (pure Go binary -> lib/$ABI/lib$GO_BIN.so, exec'able)"
    ( cd "$GO_DIR" && env GOOS=android GOARCH="$GO_ARCH" CGO_ENABLED=0 \
        go build -trimpath -ldflags="$GO_LDFLAGS" $GO_BIN_FLAGS \
        -o "$PROJ/$OUT/native/lib$GO_BIN.so" ./$GO_BIN_DIR ) \
      || die "go build ./$GO_BIN_DIR failed"
  fi
fi

echo "==> local LLM shim (localllm/ -> libenote_llm.so)"
# 本机模型引擎：我们自己写的 C shim（约 70 KB）编到 localllm/out/，MNN 3.6.2 预编译库随
# jniLibs/ 一起打进 APK。没有 NDK / 没有依赖时只跳过这一层：app 照常构建，设置里的
# 「本机模型」会报「本地引擎不可用」，云端提供商不受影响。
if [ -x localllm/build-shim.sh ]; then
  ./localllm/build-shim.sh || warn "localllm: shim 没编出来，本机模型会显示不可用"
  if [ -d "localllm/out/$ABI" ]; then
    mkdir -p "$OUT/native"
    cp localllm/out/$ABI/*.so "$OUT/native/"
  fi
fi

echo "==> package"
cp "$OUT/apk/base.apk" "$OUT/apk/unaligned.apk"
(cd "$OUT/dex" && zip -q -X -j "$OLDPWD/$OUT/apk/unaligned.apk" classes.dex)
if [ -d "$OUT/native" ] && ls "$OUT/native"/*.so >/dev/null 2>&1; then
  mkdir -p "$OUT/apk/lib/$ABI"
  cp "$OUT/native"/*.so "$OUT/apk/lib/$ABI/"
  (cd "$OUT/apk" && zip -q -X -r "$OLDPWD/$OUT/apk/unaligned.apk" "lib/$ABI")
fi
# Prebuilt native libraries shipped with the project (jniLibs/<abi>/*.so), e.g. the OCR engine.
if [ -d "jniLibs/$ABI" ] && [ -n "$(ls -A jniLibs/$ABI 2>/dev/null)" ]; then
  mkdir -p "$OUT/apk/lib/$ABI"
  cp "jniLibs/$ABI"/*.so "$OUT/apk/lib/$ABI/"
  # 两份 libc++：MNN 3.6.2 的预编译库要 sstream/filebuf/verbose_abort 一族实现（只有
  # MNN 时代那份 libc++ 有），quickbird opencv 4.5.3 要 __sfp_handle_exceptions（只有较新的
  # 那份有）。平台里 n1..n10 没有一份两边都齐，所以 MNN 全家指向 libcxx_shared.so，
  # opencv 继续用 libc++_shared.so。shim 每次重编，改指要在拷贝之后做。
  # 输入法两个 JNI 壳（NDK r29 编，默认链 libc++_shared）也在名单里：sime.so 引用
  # 的 ofstream VTT 符号只有 MNN 时代那份 libc++ 导出，不改指就 dlopen 失败、
  # 拼音候选栏整体消失（融合后中文打不出来的真因）。
  if [ ! -f "jniLibs/$ABI/libcxx_shared.so" ] && \
     [ -f "localllm/deps/lib/$ABI/libc++_shared.ndk26.so.bak" ]; then
    cp "localllm/deps/lib/$ABI/libc++_shared.ndk26.so.bak" "jniLibs/$ABI/libcxx_shared.so"
    echo "==> libcxx_shared.so: 从 localllm/deps 补上（MNN 时代那份 libc++）"
  fi
  python3 tools/elf_libcxx_alias.py "$OUT"/native/libenote_llm.so \
    jniLibs/$ABI/libllm.so jniLibs/$ABI/libMNN.so jniLibs/$ABI/libMNN_Express.so \
    jniLibs/$ABI/libMNN_CL.so jniLibs/$ABI/libMNN_Vulkan.so \
    jniLibs/$ABI/libMNNOpenCV.so jniLibs/$ABI/libMNNAudio.so \
    jniLibs/$ABI/libcxx_shared.so \
    jniLibs/$ABI/liblazytype_sime.so jniLibs/$ABI/liblazytype_polish.so \
    "$OUT"/apk/lib/$ABI/liblazytype_sime.so "$OUT"/apk/lib/$ABI/liblazytype_polish.so \
    2>/dev/null || true
  # 16 KB 页兼容：预编译的第三方 .so 里有 NDK r22 时代的（quickbird opencv 4.5.3 就是），
  # PT_LOAD 的 p_align 还是 0x1000，系统每次启动都弹「不符合 16 KB 对齐要求」。
  # 重排段偏移把这件事一次性做掉，幂等——已经合规的库原样不动。
  python3 tools/elf_pad_16k.py "$OUT"/apk/lib/$ABI/*.so || warn "elf_pad_16k failed; the 16 KB dialog may come back"
  (cd "$OUT/apk" && zip -q -X -r "$OLDPWD/$OUT/apk/unaligned.apk" "lib/$ABI")
fi
if [ -d assets ] && [ -n "$(ls -A assets 2>/dev/null)" ]; then
  # AssetManager needs the literal "assets/" prefix inside the apk, so zip the directory
  # itself, not its contents.
  zip -q -X -r "$OUT/apk/unaligned.apk" assets
fi

echo "==> sign (v1+v2+v3)"
if [ ! -f "$ANDROID_KEYSTORE" ]; then
  mkdir -p "$(dirname "$ANDROID_KEYSTORE")"
  need keytool openjdk-21
  keytool -genkeypair -keystore "$ANDROID_KEYSTORE" -alias "$ANDROID_KS_ALIAS" \
    -storepass "$ANDROID_KS_PASS" -keypass "$ANDROID_KS_PASS" -keyalg RSA -keysize 2048 \
    -validity 10000 -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
apksigner sign --ks "$ANDROID_KEYSTORE" --ks-pass "pass:$ANDROID_KS_PASS" \
  --key-pass "pass:$ANDROID_KS_PASS" --out "$APK_NAME" "$OUT/apk/unaligned.apk"
# 签完当场核对证书摘要：app.env 的 ANDROID_KS_CERT_SHA256 是「已装用户认的那个 key」。
# 用错 keystore 打出来的包在安装阶段才报 INSTALL_FAILED_UPDATE_INCOMPATIBLE，那时已经浪费
# 一轮构建 + 一次安装，所以把检查放在这里。没配摘要的项目照旧跳过，配了就必须一致。
SIGNED_CERT=$(apksigner verify --print-certs "$APK_NAME" 2>/dev/null \
  | sed -n 's/.*certificate SHA-256 digest: //p' | head -n 1)
if [ -n "${ANDROID_KS_CERT_SHA256:-}" ]; then
  [ -n "$SIGNED_CERT" ] || die "cannot read the signer certificate from $APK_NAME"
  [ "$SIGNED_CERT" = "$ANDROID_KS_CERT_SHA256" ] \
    || die "signer mismatch: $APK_NAME is signed by $SIGNED_CERT, app.env pins $ANDROID_KS_CERT_SHA256 (wrong keystore? see references/build.md)"
  echo "==> signer ok: $SIGNED_CERT"
fi

echo "==> ok: $PWD/$APK_NAME ($(stat -c%s "$APK_NAME") bytes)"
aapt dump badging "$APK_NAME" 2>/dev/null \
  | grep -E "^package|application-label:|launchable-activity" | sed 's/^/    /' || true
