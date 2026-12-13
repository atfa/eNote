// go/ui/js/permissionsflow.js — 「权限」页的读取与三个跳转动作。
//
// 循环依赖安全（契约同 js/keyboardflow.js）：顶层只声明函数，toast / V 只在函数体里读。
//
// 状态一律现读（Bridge.permissionsState 一次取全），不在前端缓存：权限随时可能在系统
// 设置里被撤销，缓存就会说谎。桥是「拉」式接口，调用方在 computed 里显式读 V.tick 才重算。
import { toast } from './netflow.js'
import { V, Vue } from './vue.js'
/* 顶栏状态点读的就是「自家键盘是不是系统默认键盘」，所以这两个动作之后要立刻重画一次，
   不然要等下一轮安静轮询（约 2s）绿点才变色。renderflow 不引用本模块，不成环。 */
import { paintStatus } from './renderflow.js'

function permissionsState() {
  try {
    const raw = window.Android && Android.permissionsState ? Android.permissionsState() : '{}';
    return JSON.parse(raw || '{}') || {};
  } catch { return {}; }
}

/* 输入法三项是系统层面的授权，app 只能跳转或写 secure settings：
   启用 = 写 enabled_input_methods（需要 WRITE_SECURE_SETTINGS，装机即授）
   默认 = 写 default_input_method
   无障碍 = 只能跳到系统无障碍页由用户勾选，另给「重新拉起」尝试本地恢复 */
function permEnableIme() {
  if (!window.Android || !Android.setIme) { toast('只在 app 内可用'); return; }
  Android.setIme(true);
  V.tick++;
  paintStatus();
  toast('已加入系统输入法列表');
}

function permDefaultIme() {
  if (!window.Android || !Android.imeSetDefault) { toast('只在 app 内可用'); return; }
  Android.imeSetDefault();
  V.tick++;
  paintStatus();
  toast('已设为默认键盘');
}

/* 无障碍：先尝试本地重新拉起（不用等退避），失败再让用户去系统页勾选。
   两步都要：服务被系统回收时本地能救；用户手动关掉时只能去系统页。 */
function permA11y() {
  if (!window.Android) { toast('只在 app 内可用'); return; }
  if (Android.reviveReturn) Android.reviveReturn();
  V.tick++;
  if (Android.openA11ySettings) Android.openA11ySettings();
}

/* 「所有文件访问」：API 30+ 是 MANAGE_EXTERNAL_STORAGE，跳系统页由用户打开；
   低版本是普通运行时权限，直接弹框。两种情况都由 Java 侧判断。 */
function askFiles() {
  if (!window.Android || !Android.askFiles) { toast('只在 app 内可用'); return; }
  Android.askFiles();
}

/* 从权限页返回前台时重读一次（用户可能刚在系统页里改过授权）。 */
const permissionTick = Vue.reactive({ n: 0 });
function permissionsRefresh() {
  permissionTick.n++;
  V.tick++;
}

export { permissionsState, permEnableIme, permDefaultIme, permA11y, askFiles,
         permissionTick, permissionsRefresh };
