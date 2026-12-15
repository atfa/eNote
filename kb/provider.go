package kb

import (
	"context"
	"errors"
	"fmt"
	"strings"

	"github.com/xoai/sage-wiki/pkg/provider"
)

// ErrEmbeddingUnavailable reports that eNote has no embedding backend in
// phase 1. BM25 search and tier-0/1 indexing do not need it.
var ErrEmbeddingUnavailable = errors.New("kb: eNote has no embedding model")

// EnoteModelCall is the eNote model-call shape used by go/llm.go's callLLM:
// one system prompt and one user prompt return the raw model text.
type EnoteModelCall func(ctx context.Context, system, user string) (string, error)

// EnoteProvider adapts eNote's existing model call to sage-wiki's
// completion provider. It intentionally leaves embeddings unsupported
// instead of fabricating vectors.
type EnoteProvider struct {
	Model string
	Call  EnoteModelCall
}

// NewEnoteProvider builds a completion provider around an eNote model call.
func NewEnoteProvider(model string, call EnoteModelCall) *EnoteProvider {
	return &EnoteProvider{Model: model, Call: call}
}

// Complete maps a sage-wiki message list onto eNote's (system, user) call.
func (p *EnoteProvider) Complete(ctx context.Context, req provider.CompleteRequest) (*provider.CompleteResponse, error) {
	if p == nil || p.Call == nil {
		return nil, fmt.Errorf("kb: eNote model call is nil")
	}
	var system, user strings.Builder
	for _, msg := range req.Messages {
		switch msg.Role {
		case "system":
			writePromptPart(&system, msg.Content)
		default:
			if user.Len() > 0 {
				user.WriteString("\n\n")
			}
			if msg.Role != "" && msg.Role != "user" {
				user.WriteString(msg.Role)
				user.WriteString(": ")
			}
			user.WriteString(msg.Content)
		}
	}
	text, err := p.Call(ctx, system.String(), user.String())
	if err != nil {
		return nil, fmt.Errorf("kb: eNote completion: %w", err)
	}
	return &provider.CompleteResponse{
		Content: text,
		Model:   p.Model,
	}, nil
}

func writePromptPart(b *strings.Builder, text string) {
	if b.Len() > 0 {
		b.WriteString("\n\n")
	}
	b.WriteString(text)
}

// Embed reports the deliberate phase-1 gap.
func (p *EnoteProvider) Embed(context.Context, []string) ([][]float32, error) {
	return nil, ErrEmbeddingUnavailable
}

// Models returns the single eNote model identity without inventing prices.
func (p *EnoteProvider) Models(context.Context) ([]provider.ModelInfo, error) {
	model := ""
	if p != nil {
		model = p.Model
	}
	if model == "" {
		return nil, nil
	}
	return []provider.ModelInfo{{ID: model, Family: "enote"}}, nil
}
