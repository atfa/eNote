package main

// 邮件正文与附件的抽取。
//
// 分工：IMAP 侧只按 BODYSTRUCTURE 定位 part 并取回原始字节，解码与结构化在这里做。
// 这样正文与附件共用一条路径，也便于用构造好的 MIME 字节直接做集成测试（不需要服务器）。
//
// 正文策略（第一阶段）：text/plain 优先；只有 text/html 时按块级元素转成可读文本，
// 保留段落、列表、引用与链接地址。不渲染 HTML，避免把邮件里的样式与脚本带进 WebView。
// 第三阶段的待办提取直接复用这条纯文本产物。

import (
	"bytes"
	"encoding/base64"
	"errors"
	"fmt"
	"html"
	"io"
	"mime"
	"mime/quotedprintable"
	"net/mail"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"github.com/emersion/go-imap/v2"
	"github.com/emersion/go-message/charset"
)

const (
	mailMaxPartBytes  = 8 << 20  // 单个 part 解码后的上限，防止超大邮件撑爆内存
	mailMaxBodyRunes  = 200000   // 正文转成纯文本后的上限
	mailAttachmentCap = 25 << 20 // 单个附件的上限，与前端提示一致
)

// mailPart 是一个待取回的 MIME part。Path 是 IMAP 的 part 编号路径（如 [1 2]）。
// Encoding 是 Content-Transfer-Encoding（base64 / quoted-printable / 7bit…），
// Params 是 Content-Type 的参数（charset / name 等）。
// 这两个都只能从 BODYSTRUCTURE 拿：MediaType() 返回的是 "text/plain" 这种裸类型，
// 里面没有 charset —— 早期版本拿它去推 charset，GB2312 邮件因此整封乱码。
type mailPart struct {
	Path        []int
	MediaType   string
	Params      map[string]string
	Filename    string
	Disposition string
	Encoding    string
	Size        uint32
}

// mailMessage 是解析后的正文与附件清单。
type mailMessage struct {
	BodyText string
	BodyKind string // plain | html-text
	Parts    []mailPart
}

// partsFromStructure 按 BODYSTRUCTURE 的 DFS 顺序列出所有 part，标出正文与附件。
// 附件判定：有 filename 或 disposition=attachment。正文取第一个 text/plain，
// 没有则取第一个 text/html（multipart/alternative 的推荐顺序正是 plain 在前）。
func partsFromStructure(bs imap.BodyStructure) []mailPart {
	var out []mailPart
	bs.Walk(func(path []int, part imap.BodyStructure) bool {
		single, ok := part.(*imap.BodyStructureSinglePart)
		if !ok {
			return true
		}
		mt := single.MediaType()
		name := single.Filename()
		disposition := ""
		if d := single.Disposition(); d != nil {
			disposition = d.Value
		}
		out = append(out, mailPart{Path: append([]int(nil), path...), MediaType: mt,
			Params: single.Params, Filename: safeAttachmentName(name, ""),
			Disposition: disposition, Encoding: single.Encoding, Size: single.Size})
		return true
	})
	return out
}

// parseMailBody 从已取回的 part 字节里抽出正文与附件清单。
// partBytes 的键是 part 路径的字符串形式（见 partKey），只包含调用方真的取回来的那些。
func parseMailBody(partBytes map[string][]byte, parts []mailPart) mailMessage {
	out := mailMessage{Parts: parts}
	var plain, htmlBody string
	for _, p := range parts {
		if p.isAttachment() {
			continue
		}
		raw, ok := partBytes[partKey(p.Path)]
		if !ok {
			continue
		}
		text := decodePartText(raw, p)
		switch {
		case strings.HasPrefix(p.MediaType, "text/plain") && plain == "":
			plain = text
		case strings.HasPrefix(p.MediaType, "text/html") && htmlBody == "":
			htmlBody = text
		}
	}
	if strings.TrimSpace(plain) != "" {
		out.BodyText = clipRunes(strings.TrimSpace(plain), mailMaxBodyRunes)
		out.BodyKind = "plain"
		return out
	}
	if strings.TrimSpace(htmlBody) != "" {
		out.BodyText = clipRunes(htmlToText(htmlBody), mailMaxBodyRunes)
		out.BodyKind = "html-text"
	}
	return out
}

func (p mailPart) isAttachment() bool {
	if p.Filename != "" {
		return true
	}
	return strings.EqualFold(p.Disposition, "attachment")
}

// partKey 把 part 路径转成 map 键。空路径表示整封邮件（单部分邮件）。
func partKey(path []int) string {
	if len(path) == 0 {
		return "0"
	}
	parts := make([]string, len(path))
	for i, n := range path {
		parts[i] = fmt.Sprint(n)
	}
	return strings.Join(parts, ".")
}

// decodePartText 把 part 字节解成 UTF-8 文本：先去传输编码（base64 / quoted-printable），
// 再按 charset 转码。charset 包导入时给 go-message 设了 CharsetReader，覆盖 GBK / GB18030。
//
// 两个信息都来自 part 本身（BODYSTRUCTURE 的 Encoding 与 Params）：
// 早期版本拿 MediaType() 去推 charset，而它只有 "text/plain" 这种裸类型，
// 参数里根本没有 charset，于是一律当成 UTF-8 —— GB2312 的邮件整封显示成乱码。
func decodePartText(raw []byte, p mailPart) string {
	encoding := p.Encoding
	if encoding == "" {
		encoding = transferEncodingOf(p.MediaType)
	}
	return toUTF8(decodeTransfer(raw, encoding), partCharset(p))
}

// partCharset 从 BODYSTRUCTURE 的 Content-Type 参数里取 charset。
// 没给就按 utf-8：这是现代邮件的绝对多数，也是历史上一直用的默认值。
func partCharset(p mailPart) string {
	if cs := strings.TrimSpace(p.Params["charset"]); cs != "" {
		return cs
	}
	return "utf-8"
}

// transferEncodingOf 从 Content-Type 头里取传输编码，只当 BODYSTRUCTURE 没给 Encoding 时的回退。
func transferEncodingOf(contentType string) string {
	_, params, err := mime.ParseMediaType(contentType)
	if err != nil {
		return ""
	}
	return params["transfer-encoding"]
}

func decodeTransfer(raw []byte, encoding string) []byte {
	switch strings.ToLower(strings.TrimSpace(encoding)) {
	case "base64":
		clean := bytes.Map(func(r rune) rune {
			if r == '\r' || r == '\n' || r == ' ' || r == '\t' {
				return -1
			}
			return r
		}, raw)
		out := make([]byte, base64.StdEncoding.DecodedLen(len(clean)))
		n, err := base64.StdEncoding.Decode(out, clean)
		if err != nil {
			return raw
		}
		return out[:n]
	case "quoted-printable":
		out, err := io.ReadAll(quotedprintable.NewReader(bytes.NewReader(raw)))
		if err != nil {
			return raw
		}
		return out
	default:
		return raw
	}
}

// toUTF8 用 go-message 的 charset 读取器转码。读不出来就按原样返回：
// 乱码好过整封邮件打不开。
func toUTF8(raw []byte, charsetName string) string {
	if strings.EqualFold(charsetName, "utf-8") || strings.EqualFold(charsetName, "utf8") ||
		charsetName == "" {
		return string(raw)
	}
	r, err := charset.Reader(charsetName, bytes.NewReader(raw))
	if err != nil {
		return string(raw)
	}
	out, err := io.ReadAll(io.LimitReader(r, mailMaxPartBytes))
	if err != nil {
		return string(raw)
	}
	return string(out)
}

var (
	// Go 的 regexp 是 RE2，不支持反向引用（\1），所以逐标签各写一条。
	htmlDropBlocks = regexp.MustCompile(`(?is)<(script|style|head|title)\b[^>]*>.*?</(script|style|head|title)\s*>`)
	htmlComment    = regexp.MustCompile(`(?s)<!--.*?-->`)
	htmlBr         = regexp.MustCompile(`(?i)<br\s*/?>`)
	htmlBlockEnd   = regexp.MustCompile(`(?i)</(p|div|tr|li|h[1-6]|blockquote|table|section|article)>`)
	htmlListItem   = regexp.MustCompile(`(?i)<li[^>]*>`)
	htmlLink       = regexp.MustCompile(`(?is)<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>(.*?)</a>`)
	htmlAnyTag     = regexp.MustCompile(`(?s)<[^>]*>`)
	blankLines     = regexp.MustCompile(`\n{3,}`)
	trailingSpace  = regexp.MustCompile(`[ \t]+\n`)
)

// htmlToText 把 HTML 正文转成可读纯文本：块级元素转换行、列表项加前缀、
// 链接展开成「文字（地址）」、其余标签剥掉。实体按 HTML 规则解码。
//
// 顺序有讲究：先删脚本与注释（它们的「内容」不是正文），再处理链接（要在剥标签前
// 拿到 href），最后才统一剥标签。
func htmlToText(src string) string {
	s := htmlDropBlocks.ReplaceAllString(src, "")
	s = htmlComment.ReplaceAllString(s, "")
	s = htmlLink.ReplaceAllStringFunc(s, func(m string) string {
		sub := htmlLink.FindStringSubmatch(m)
		if sub == nil {
			return m
		}
		text := strings.TrimSpace(htmlAnyTag.ReplaceAllString(sub[2], ""))
		text = html.UnescapeString(text)
		href := strings.TrimSpace(html.UnescapeString(sub[1]))
		if text == "" {
			return href
		}
		if href == "" || strings.Contains(text, href) {
			return text
		}
		return text + "（" + href + "）"
	})
	s = htmlBr.ReplaceAllString(s, "\n")
	s = htmlBlockEnd.ReplaceAllString(s, "\n")
	s = htmlListItem.ReplaceAllString(s, "\n· ")
	s = htmlAnyTag.ReplaceAllString(s, "")
	s = html.UnescapeString(s)
	s = strings.ReplaceAll(s, "\r\n", "\n")
	s = trailingSpace.ReplaceAllString(s, "\n")
	s = blankLines.ReplaceAllString(s, "\n\n")
	return strings.TrimSpace(s)
}

func clipRunes(s string, max int) string {
	r := []rune(s)
	if len(r) <= max {
		return s
	}
	return string(r[:max]) + "\n…（内容过长，已截断）"
}

// mailAddressText 把 IMAP 的地址列表拼成显示串：「名字 <地址>」，没有名字就只留地址。
func mailAddressText(list []addressView) string {
	if len(list) == 0 {
		return ""
	}
	out := make([]string, 0, len(list))
	for _, a := range list {
		if a.Name != "" && a.Mailbox != "" {
			out = append(out, a.Name+" <"+a.Mailbox+"@"+a.Host+">")
			continue
		}
		if a.Mailbox != "" {
			out = append(out, a.Mailbox+"@"+a.Host)
		}
	}
	return strings.Join(out, "、")
}

// addressView 是 ENVELOPE 里的一个地址，独立于 go-imap 的类型：
// 后续阶段（待办提取）只关心「谁发的」，不需要带着库的类型走。
type addressView struct {
	Name    string `json:"name,omitempty"`
	Mailbox string `json:"mailbox,omitempty"`
	Host    string `json:"host,omitempty"`
}

// safeAttachmentName 清洗附件文件名：去掉路径分隔符与控制字符，空名给兜底。
// 下载时它会被写进 Download/eNote-mail/，不能让 ../ 这类名字逃出目录。
func safeAttachmentName(name, fallback string) string {
	name = filepath.Base(strings.TrimSpace(name))
	name = strings.Map(func(r rune) rune {
		if r < 0x20 || r == 0x7f {
			return -1
		}
		switch r {
		case '/', '\\', ':', '*', '?', '"', '<', '>', '|':
			return '_'
		}
		return r
	}, name)
	name = strings.Trim(name, ". ")
	if name == "" {
		name = fallback
	}
	if len([]rune(name)) > 120 {
		r := []rune(name)
		ext := filepath.Ext(name)
		keep := 120 - len([]rune(ext))
		if keep < 1 {
			keep = 120
			ext = ""
		}
		name = string(r[:keep]) + ext
	}
	return name
}

// guessMIMEByExt 在 BODYSTRUCTURE 没给类型时按扩展名兜底。
func guessMIMEByExt(name string) string {
	if t := mime.TypeByExtension(strings.ToLower(filepath.Ext(name))); t != "" {
		return t
	}
	return "application/octet-stream"
}

// formatMailDate 把邮件日期按本地时区格式化成列表用的短串。
func formatMailDate(t time.Time) string {
	if t.IsZero() {
		return ""
	}
	local := t.In(time.Local)
	if local.Year() == time.Now().In(time.Local).Year() {
		return local.Format("01-02 15:04")
	}
	return local.Format("2006-01-02")
}

// parseAddressHeader 解析单个地址头（From / To）。ENVELOPE 通常已经解析好了，
// 这个函数用于兜底：个别服务器把 From 塞成原始字符串。
func parseAddressHeader(s string) []addressView {
	if strings.TrimSpace(s) == "" {
		return nil
	}
	list, err := mail.ParseAddressList(s)
	if err != nil {
		return []addressView{{Mailbox: strings.TrimSpace(s)}}
	}
	out := make([]addressView, 0, len(list))
	for _, a := range list {
		mb, host := splitMailbox(a.Address)
		out = append(out, addressView{Name: a.Name, Mailbox: mb, Host: host})
	}
	return out
}

func splitMailbox(addr string) (string, string) {
	i := strings.LastIndex(addr, "@")
	if i < 0 {
		return addr, ""
	}
	return addr[:i], addr[i+1:]
}

// decodeHeaderText 处理 RFC 2047 编码字（=?UTF-8?B?...?= / =?GBK?B?...?=）。
// imapclient 已经用 WordDecoder 解过一遍，但解不开时会原样透传，这里再试一次：
// 直接喂给同一个解码器，能解开就用结果，否则保留原文。主题显示成乱码是用户可感知的缺陷。
func decodeHeaderText(s string) string {
	if s == "" || !strings.Contains(s, "=?") {
		return s
	}
	decoded, err := mailHeaderDecoder.DecodeHeader(s)
	if err != nil {
		return s
	}
	return decoded
}

var mailHeaderDecoder = &mime.WordDecoder{CharsetReader: charset.Reader}

var errMailNotConfigured = errors.New("尚未配置邮箱账号")
