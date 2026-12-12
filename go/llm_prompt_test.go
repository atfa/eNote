package main

import (
	"strings"
	"testing"
	"time"
)

func TestAnchorLineWeekdayRollover(t *testing.T) {
	// 2026-12-12 是星期六：本周五已经过去，锚点表必须给下一个周五（12-18），
	// 而不是已经过去的 12-11——实测模型照着表抄 due，表错它就错。
	sat := time.Date(2026, 12, 12, 10, 0, 0, 0, time.Local)
	line := anchorLine(sat)
	for _, want := range []string{
		"明天=2026-12-13", "后天=2026-12-14", "下周一=2026-12-14",
		"本周五=2026-12-18", "下周三=2026-12-16", "下周五=2026-12-18", "下周末=2026-12-19",
		"三个月后≈2027-03-12",
	} {
		if !strings.Contains(line, want) {
			t.Fatalf("锚点表缺少 %q：\n%s", want, line)
		}
	}
}

func TestAnchorLineFridayIsToday(t *testing.T) {
	// 当天就是周五时，「周五前」指的是今天，不能跳到下周。
	fri := time.Date(2026, 12, 18, 9, 30, 0, 0, time.Local)
	if line := anchorLine(fri); !strings.Contains(line, "本周五=2026-12-18") {
		t.Fatalf("周五当天应当取当天：\n%s", line)
	}
}

func TestSystemPromptFillsEveryPlaceholder(t *testing.T) {
	text := systemPrompt()
	for _, marker := range []string{"{{NOW}}", "{{WEEK}}", "{{ANCHOR}}"} {
		if strings.Contains(text, marker) {
			t.Fatalf("提示词里还留着 %s", marker)
		}
	}
	if !strings.Contains(text, "第一个字就是结果本身") && !strings.Contains(text, "只输出一个 JSON 对象") {
		t.Fatal("提示词结构不对")
	}
	if strings.Contains(text, "写在一行") {
		t.Fatal("「JSON 写在一行」是实测的负结果（合法率 7/7 → 5/7），不该出现在提示词里")
	}
}
