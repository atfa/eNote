/* 默认键盘自愈：自家键盘被系统 / 重装切走之后，启动时问一次「设回默认」。

   为什么需要：所谓的「重装把默认输入法弄丢了」，其实多半是安装流程里的
   `am force-stop` —— 输入法服务在 app 自己的进程里，进程被强杀之后系统的
   InputMethodManagerService 找不到当前默认输入法的服务，就回退到另一个已启用的输入法，
   并把 default_input_method 改写成它。换台机器、换条安装路径都可能再遇到，
   所以 app 启动时自己检查一次，把选择权交回用户，而不是让他在设置里翻三层。

   三条边界：
   1) 只在「自家键盘仍在启用列表里」（imeOn 为真）时才问：键盘根本没启用时不是「被切走」，
      而是用户没开，那种情况首页的权限页才是正确去处，不该弹这个框。
   2) 已经是默认（imeSelected 为真）就什么都不做。
   3) 一次页面加载只问一次。点「以后再说」之后不再纠缠；状态点变红、点 logo 仍能进
      设置 → 权限，那条路始终在。
   不擅自改系统设置：只有用户点了「设回默认」才调 Android.imeSetDefault()。 */
import { V } from './vue.js'
import { shell } from './shell.js'
import { dialog } from './dlgflow.js'
import { toast } from './netflow.js'
import { imeOn, imeSelected } from './imesetflow.js'
import { paintStatus } from './renderflow.js'

var asked = false;

/* delay 是为了避开别的启动提示（截图引导用同一个对话框槽位，后弹的会把先弹的盖掉）。
   槽位被占着就延后重试，不当场取消：这个提示只在真丢了默认键盘时出现一次。 */
function imeRestoreOnce(delay){
  if(asked) return;
  if(!imeOn() || imeSelected()){ asked = true; return }
  setTimeout(function(){
    if(asked) return;
    if(shell.dlg.on){ imeRestoreOnce(2000); return }
    asked = true;
    dialog({
      title: '默认键盘被切走了',
      body: '系统现在的默认键盘不是「懒得记」。系统更新、或重装 app 时进程被强杀，都会把默认键盘换成别的。点「设回默认」继续用懒得记打字；也可以自己到系统设置里选。',
      ok: '设回默认', cancel: '以后再说',
      onOk: function(){
        try { if(window.Android && Android.imeSetDefault) Android.imeSetDefault() } catch{}
        V.tick++;
        paintStatus();
        toast('已设回默认键盘');
      }
    });
  }, delay || 1200);
}

export { imeRestoreOnce }
