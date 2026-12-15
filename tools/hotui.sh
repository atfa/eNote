#!/usr/bin/env bash
# tools/hotui.sh — 开发态热重载：把 go/ui 全量同步进应用私有覆盖层并让 WebView 刷新页面。
#
# 原理：web.go 的 uiOverlayFile 优先读 <filesDir>/enote/ui-dev/，未命中回落内嵌 uiFS。
# 同步 + 刷新约数秒，替代「重编 libenote.so → 打包 → 签名 → pm install → 代点弹框」整条链。
# 只覆盖 HTML/JS/CSS 与静态资源；Go 与 Java 侧改动仍须走 build.sh 完整安装。
#
# 用法：tools/hotui.sh             同步 go/ui 全部文件并刷新
#       tools/hotui.sh --no-reload 只同步不刷新（攒一批改动后再一次刷新）
#       tools/hotui.sh --clear     删除覆盖层（回到纯内嵌资源），不刷新
set -euo pipefail
cd "$(dirname "$0")/.."

PKG=dev.xduo.enote
DEVDIR=files/enote/ui-dev
STAGE=/storage/emulated/0/Download/enote-ui.tgz
TMP=/data/local/tmp/enote-ui.tgz

if [ "${1:-}" = "--clear" ]; then
  rish -c "run-as $PKG rm -rf $DEVDIR $DEVDIR.new"
  echo "hotui: 覆盖层已清除"
  exit 0
fi

RELOAD=1
[ "${1:-}" = "--no-reload" ] && RELOAD=0

# jseval 钩子要求 .devmode 存在（AGENTS 工程约束 §4）
rish -c "run-as $PKG touch files/enote/.devmode"

# Termux 写不了 /data/local/tmp，经共享存储中转：Termux → Download → shell → 应用私有目录
tar -czf "$STAGE" -C go/ui .
rish -c "cp $STAGE $TMP && chmod 644 $TMP && rm -f $STAGE"

# 先解到 ui-dev.new 并校验，成功后原子换名：解压失败不破坏现有覆盖层
rish -c "run-as $PKG sh -c '
  rm -rf $DEVDIR.new && mkdir -p $DEVDIR.new &&
  tar -xzf $TMP -C $DEVDIR.new &&
  test -s $DEVDIR.new/index.html &&
  rm -rf $DEVDIR.old &&
  rm -rf $DEVDIR && mv $DEVDIR.new $DEVDIR
'"
rish -c "run-as $PKG rm -rf $DEVDIR.new $DEVDIR.old" 2>/dev/null || true
rish -c "rm -f $TMP"

if [ "$RELOAD" = "1" ]; then
  TAG="HOTUI$(date +%s)"
  rish -c "am start -n $PKG/.MainActivity --es hook jseval --es arg '{\"js\":\"console.log(\\\"$TAG reload\\\");location.reload();\"}'" >/dev/null
  sleep 2
  # reload 后页面重新执行脚本；再发一条回执确认新页面已加载完成
  rish -c "am start -n $PKG/.MainActivity --es hook jseval --es arg '{\"js\":\"console.log(\\\"$TAG ack readyState=\\\" + document.readyState);\"}'" >/dev/null
  sleep 3
  LAST=$(rish -c "run-as $PKG sh -c 'grep $TAG files/testlog.txt | tail -1'" 2>/dev/null || true)
  case "$LAST" in
    *"$TAG ack"*) echo "hotui: 已刷新（$LAST）" ;;
    *)
      echo "hotui: 同步完成，但刷新未确认：$LAST" >&2
      exit 1
      ;;
  esac
else
  echo "hotui: 已同步，未刷新"
fi