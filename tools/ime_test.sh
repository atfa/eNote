#!/usr/bin/env bash
# 输入法子模块的 27 个桌面 JVM 测试（原 lazytype/tests）。在整包 classes 上跑，
# 与 build.sh 的打包用同一份编译产物——测试验证的是真正进 APK 的类。
set -u
cd "$(dirname "$0")/.."
AJ=${ANDROID_JAR:-$HOME/android-sdk/platforms/android-33/android.jar}
OUT=out/ime-test
rm -rf "$OUT"; mkdir -p "$OUT"
LIBS=$(ls libs/*.jar | tr '\n' ':')
JSON=build/deps/json-20240303.jar
[ -f "$JSON" ] || { python3 ../lazytype/tools/json-deps.py build/deps build/deps >/dev/null 2>&1 || true; }
javac -nowarn -Xlint:-options --release 8 \
  -classpath "out/classes:$JSON:$AJ:$LIBS" -d "$OUT" ime-tests/*Test.java || exit 1
pass=0 fail=0
for f in ime-tests/*Test.java; do
  t=${f##*/}; t=${t%.java}
  if java -cp "$OUT:out/classes:$JSON:$AJ:$LIBS" "io.github.atfa.lazytype.$t" >/dev/null 2>&1; then
    pass=$((pass+1))
  else
    fail=$((fail+1)); echo "FAIL: $t"
  fi
done
echo "ime tests: pass=${pass} fail=$fail"
[ "$fail" -eq 0 ]
