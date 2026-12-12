// go/ui/js/imesetflow.js — 输入法状态的两个现读查询（原 lazytype 子模块）。
//
// 2026-12-12 二级重排第二版：设置首页的「输入法」一行直接打开键盘自己的设置页
// （原生 SettingsActivity，键位 / 词典 / 外观 / 回切 / 语音 / 润色都在那里，开关与
// 设默认的三态引导也在那里）。原来中间那层 WebView 的「输入法」弹层只有一个按钮，
// 点进去还是这一页，等于白点一次，已删除；随之删掉的是这一层的开关/设默认/指路函数。
//
// 留在本模块的只有两个纯查询：设置首页那一行要显示「未开启 / 已开启未设默认 /
// 系统默认键盘」，状态源是系统 secure settings 的现读接口，不另存一份（存了就会漂）。
// 桥是「拉」式接口，调用方在 computed 里显式读 V.tick 纪元号才重算。
function imeOn(){
  try { return !!(window.Android && Android.imeOn && Android.imeOn()) } catch(_){ return false }
}
function imeSelected(){
  try { return !!(window.Android && Android.imeSelected && Android.imeSelected()) } catch(_){ return false }
}

export { imeOn, imeSelected }
