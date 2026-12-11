#!/usr/bin/env bash
# Compile the vendored PaddleOCR Android SDK (Kotlin) into libs/ppocr-sdk.jar with kotlinc,
# so the project's aapt2/javac/d8 pipeline can dex it like any other Java library.
#
#   ./tools/paddle/build-sdk.sh            build from .cache/paddle checkout (fetch if missing)
#
# There is no Gradle on this phone: the upstream project ships Gradle modules, so we drive
# kotlinc by hand with the same classpath Gradle would give it (android.jar + OpenCV +
# ONNX Runtime + coroutines). The vendored jars live in libs/ and out/deps/.
set -euo pipefail
cd "$(dirname "$0")/../.."   # tools/paddle/ -> repo root
HERE=$PWD
OUT=out/paddle-sdk
SRC=.cache/paddle-src       # vendored SDK sources; under .cache/ so ./build.sh (which
                             # wipes out/) does not re-clone PaddleOCR every build
REPO=.cache/paddle/PaddleOCR

# --- 1. sources ---------------------------------------------------------------
if [ ! -d "$SRC" ]; then
  echo "==> fetching PaddleOCR (sparse: deploy/ppocr-android only)"
  rm -rf .cache/paddle && mkdir -p .cache/paddle
  git clone --depth 1 --filter=blob:none --sparse \
    https://github.com/PaddlePaddle/PaddleOCR.git "$REPO" >/dev/null
  ( cd "$REPO" && git sparse-checkout set deploy/ppocr-android >/dev/null )
  # Only the SDK module: the demo app is Compose UI we never build here.
  mkdir -p "$SRC"
  cp -r "$REPO/deploy/ppocr-android/ppocr-sdk/src/main/java/com" "$SRC/"
fi
[ -d "$SRC/com" ] || { echo "ERROR: no SDK sources under $SRC" >&2; exit 1; }

# --- 1b. local patches -------------------------------------------------------
# 上游只从 assets 读模型（context.assets.open），于是模型必须打进 APK。我们要让设置页
# 从 Download 导入模型目录，所以这三个路径参数也要认绝对路径：以 / 开头就当文件读，
# 其余照旧按 asset 处理。两处读取点各打一次，重复执行无害（看 marker）。
python3 - "$SRC" <<'PYPATCH' || exit 1
import sys, pathlib
root = pathlib.Path(sys.argv[1])

def sub(rel, old, new, marker):
    f = root / rel
    t = f.read_text(encoding='utf-8')
    if marker in t:
        print('    patch already applied:', rel)
        return
    if old not in t:
        sys.exit('ERROR: %s: patch anchor not found' % rel)
    f.write_text(t.replace(old, new, 1), encoding='utf-8')
    print('    patched', rel)

sub('com/paddle/ocr/engine/ORTSessionManager.kt',
    '''    private fun readModelAsset(assetPath: String): ByteArray {
        return try {
            context.assets.open(assetPath).use { it.readBytes() }''',
    '''    private fun readModelAsset(assetPath: String): ByteArray {
        return try {
            // eNote: 绝对路径 = 设置页导入的模型目录，不是 asset。
            if (assetPath.startsWith("/") && java.io.File(assetPath).isFile) {
                java.io.File(assetPath).inputStream().use { it.readBytes() }
            } else {
                context.assets.open(assetPath).use { it.readBytes() }
            }''',
    'eNote:')

sub('com/paddle/ocr/model/ModelConfig.kt',
    '''            val content = try {
                context.assets.open(assetPath).bufferedReader().use { it.readText() }''',
    '''            val content = try {
                // eNote: 同上，inference.yml 也可能来自导入目录。
                if (assetPath.startsWith("/") && java.io.File(assetPath).isFile) {
                    java.io.File(assetPath).bufferedReader().use { it.readText() }
                } else {
                    context.assets.open(assetPath).bufferedReader().use { it.readText() }
                }''',
    'eNote:')
PYPATCH

# --- 2. deps ------------------------------------------------------------------
AJ=${ANDROID_JAR:-$HOME/android-sdk/platforms/android-33/android.jar}
D=out/deps
need() { command -v "$1" >/dev/null 2>&1 || { echo "ERROR: $1 missing" >&2; exit 1; }; }
need kotlinc; need curl; need unzip
mkdir -p "$D"
maven() { # maven <path-under-maven2> <dest>
  [ -f "$D/$2" ] && return 0
  echo "==> fetching $1"
  curl -sL --max-time 300 "https://repo1.maven.org/maven2/$1" -o "$D/$2" || exit 1
}
[ -f "$D/opencv-4.5.3.jar" ] || {
  maven com/quickbirdstudios/opencv/4.5.3/opencv-4.5.3.aar opencv-4.5.3.aar
  unzip -o -j "$D/opencv-4.5.3.aar" classes.jar -d "$D/.ocv" >/dev/null
  mv "$D/.ocv/classes.jar" "$D/opencv-4.5.3.jar"; rm -rf "$D/.ocv"
}
[ -f "$D/onnxruntime-android-1.28.0.jar" ] || {
  maven com/microsoft/onnxruntime/onnxruntime-android/1.28.0/onnxruntime-android-1.28.0.aar ort128.aar
  unzip -o -j "$D/ort128.aar" classes.jar -d "$D/.ort" >/dev/null
  mv "$D/.ort/classes.jar" "$D/onnxruntime-android-1.28.0.jar"; rm -rf "$D/.ort"
}
maven org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.9.0/kotlinx-coroutines-core-jvm-1.9.0.jar \
  coroutines-core-jvm.jar   # compile-time only: the facade we delete needs it to compile
[ -f "$D/libonnxruntime4j_jni.so" ] || {
  unzip -o -j "$D/ort128.aar" "jni/arm64-v8a/libonnxruntime4j_jni.so" -d "$D" >/dev/null
  # The aar's JNI lib asks for the version node VERS_1.28.0, but the libonnxruntime.so we
  # already ship (sherpa-onnx's) defines VERS_1.28.2. Same ABI, different version *name*:
  # bionic matches symbols by version name, so dlopen fails with "cannot locate symbol
  # OrtGetApiBase" unless the need is renamed. Renaming the string alone is not enough --
  # the Verneed aux entry carries a hash of the name too, and these libs use ELF hash (top
  # nibble cleared), not GNU hash. Patch both or the lookup still misses.
  python3 - "$D/libonnxruntime4j_jni.so" <<'PY'
import sys, struct
p = sys.argv[1]
d = bytearray(open(p, 'rb').read())
old, new = b'VERS_1.28.0\x00', b'VERS_1.28.2\x00'

def elf_hash(b):
    h = 0
    for c in b:
        h = (h << 4) + c
        g = h & 0xf0000000
        if g: h ^= g >> 24
        h &= 0xffffffff
    return h & 0x0FFFFFFF

if d.count(old):
    d = d.replace(old, new)
    n = 0
    for i in range(len(d) - 4):
        if struct.unpack_from('<I', d, i)[0] == elf_hash(old.rstrip(b'\x00')):
            struct.pack_into('<I', d, i, elf_hash(new.rstrip(b'\x00'))); n += 1
    open(p, 'wb').write(bytes(d))
    print("patched %s: version need -> VERS_1.28.2, %d hash slot(s)" % (p, n))
PY
}

# --- 3. compile ---------------------------------------------------------------
rm -rf "$OUT" && mkdir -p "$OUT"
CP="$AJ:$D/opencv-4.5.3.jar:$D/onnxruntime-android-1.28.0.jar:$D/coroutines-core-jvm.jar"
echo "==> kotlinc -> libs/ppocr-sdk.jar"
kotlinc -jvm-target 1.8 -nowarn -cp "$CP" "$SRC" -d "$OUT/classes" 2>&1 \
  | grep -viE "jansi|UnsatisfiedLinkError|warning:" || true
find "$OUT/classes" -name '*.class' -print -quit | grep -q . || { echo "ERROR: kotlinc produced nothing" >&2; exit 1; }
# PaddleOCR.kt is only a `withContext(Dispatchers.IO)` shell around OCREngine; we call
# OCREngine straight from Java (our own executor, like OcrHelper does), so drop the facade
# and with it the whole kotlinx-coroutines dependency (~1.4 MB jar + its dex).
# Note the exact names: a `PaddleOCR*.class` glob would also eat PaddleOCRConfig.class,
# which is a plain data class the engine really does need.
rm -f "$OUT/classes"/com/paddle/ocr/PaddleOCR.class "$OUT/classes"/com/paddle/ocr/PaddleOCR\$*.class
(cd "$OUT/classes" && jar cf "$HERE/libs/ppocr-sdk.jar" .)
echo "==> ok: libs/ppocr-sdk.jar ($(stat -c%s libs/ppocr-sdk.jar) bytes, $(find "$OUT/classes" -name '*.class' | wc -l) classes)"