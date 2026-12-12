package main

import (
	"encoding/json"
	"os"
	"testing"
)

const shippedReply = `
{ "title": "王姐要求会议及财务对账单", "content": "王姐在群内表示：明天下午两点半需在会议室召开商户对接方案会议。", "facts": [
  {     "q": "何时",     "a": "明天下午两点半"   }
], "tags": ["会议", "财务"], "todos": [
  {     "text": "明天下午两点半前往会议室并携带商户对接方案",     "due": "2026-12-13T14:30",     "priority": "high"   },
  {     "text": "向财务发送对账单（截止日期为周五前）",     "due": "2026-12-18T17:00",     "priority": "high"   }
]"
}`

func TestExtractJSONStrayQuoteAfterArray(t *testing.T) {
	note, err := parseNoteJSON(shippedReply)
	if err != nil {
		t.Fatalf("同一批实测里最常见的失败形态（todos 数组闭合处的多余引号）应该能解析：%v", err)
	}
	if len(note.Todos) != 2 {
		t.Fatalf("待办条数 = %d，想要 2", len(note.Todos))
	}
	if note.Todos[0].Due != "2026-12-13T14:30" {
		t.Fatalf("due 被改写成了 %q", note.Todos[0].Due)
	}
}

func TestExtractJSONStrayQuoteAfterObject(t *testing.T) {
	raw := `{"title":"发票","content":"发票明细","facts":[{"q":"金额","a":"8600.00 元"}],"tags":["发票"],"todos":[]}"`
	note, err := parseNoteJSON(raw)
	if err != nil {
		t.Fatalf("对象末尾多一个引号的形态应该能解析：%v", err)
	}
	if note.Title != "发票" {
		t.Fatalf("title = %q", note.Title)
	}
}

func TestExtractJSONKeepsLegitimateBracketQuote(t *testing.T) {
	raw := `{"title":"数组","content":"正文里出现 [1,2]\" 这种情况","facts":[],"tags":[],"todos":[]}`
	note, err := parseNoteJSON(raw)
	if err != nil {
		t.Fatalf("合法 JSON 不该被修复步骤改坏：%v", err)
	}
	if note.Content != "正文里出现 [1,2]\" 这种情况" {
		t.Fatalf("content 被改写：%q", note.Content)
	}
}

func TestExtractJSONStillRejectsGarbage(t *testing.T) {
	if _, err := parseNoteJSON(`{"title":"乱码","content":"abc`); err == nil {
		t.Fatal("截断的 JSON 必须继续报错，不能凭空补全")
	}
	got := extractJSON(`{"title":"数组","content":"a]\"b","todos":[]}`)
	if got == "" {
		t.Fatal("正常路径不该受影响")
	}
	var probe map[string]any
	if err := json.Unmarshal([]byte(got), &probe); err != nil {
		t.Fatalf("正常路径的提取结果不合法：%v", err)
	}
}

// failures.json 是 84 次端侧推理里真实解不出来的 19 条回复（prompt/case 标在 name 上）。
// want=ok 的 11 条全部是同一个瑕疵：闭合括号后面多一个引号，修复后必须能解析；
// 其余 8 条是贪心解码的乱码与截断，必须继续报错，不能靠修复硬凑出一个空笔记。
func TestRealFailuresFromSweep(t *testing.T) {
	raw, err := os.ReadFile("testdata/llm-json/failures.json")
	if err != nil {
		t.Fatalf("读不到实测固件：%v", err)
	}
	var cases []struct {
		Name  string `json:"name"`
		Reply string `json:"reply"`
		Want  string `json:"want"`
	}
	if err := json.Unmarshal(raw, &cases); err != nil {
		t.Fatalf("固件不是合法 JSON：%v", err)
	}
	if len(cases) == 0 {
		t.Fatal("固件为空")
	}
	for _, item := range cases {
		note, err := parseNoteJSON(item.Reply)
		switch item.Want {
		case "ok":
			if err != nil {
				t.Errorf("%s：应该能解析，却报 %v", item.Name, err)
			} else if note.Title == "" && note.Content == "" {
				t.Errorf("%s：解析出空笔记", item.Name)
			}
		case "fail":
			if err == nil {
				t.Errorf("%s：乱码/截断必须继续报错，却解析出了 %q", item.Name, note.Title)
			}
		default:
			t.Fatalf("%s：未知的 want=%q", item.Name, item.Want)
		}
	}
}
