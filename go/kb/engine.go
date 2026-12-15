// Package kb adapts github.com/xoai/sage-wiki/pkg/engine for eNote.
//
// It exposes only the engine operations eNote uses: open/init a workspace,
// capture one user-approved document, compile pending sources, run BM25
// search, and read a captured source back for the detail page. There is no
// automatic import and no embedding model.
package kb

import (
	"context"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"strings"

	"github.com/xoai/sage-wiki/pkg/engine"
)

// Service owns one open engine workspace.
type Service struct {
	ws  *engine.Workspace
	dir string
}

// Init creates a fresh workspace and opens it.
func Init(ctx context.Context, dir string, opts ...engine.Option) (*Service, error) {
	ws, err := engine.Init(ctx, dir, opts...)
	if err != nil {
		return nil, fmt.Errorf("kb: init workspace: %w", err)
	}
	return &Service{ws: ws, dir: ws.Dir()}, nil
}

// Open opens an existing workspace.
func Open(ctx context.Context, dir string, opts ...engine.Option) (*Service, error) {
	ws, err := engine.Open(ctx, dir, opts...)
	if err != nil {
		return nil, fmt.Errorf("kb: open workspace: %w", err)
	}
	return &Service{ws: ws, dir: ws.Dir()}, nil
}

// Close flushes the workspace and releases its lock.
func (s *Service) Close() error { return s.ws.Close() }

// Dir returns the absolute workspace directory.
func (s *Service) Dir() string { return s.dir }

// CaptureText stores one text document and returns its workspace-relative
// doc id. Reader captures land under raw/captures and become pending for
// the next Compile.
func (s *Service) CaptureText(ctx context.Context, text, origin string) (string, error) {
	if strings.TrimSpace(text) == "" {
		return "", fmt.Errorf("kb: capture text is empty")
	}
	id, err := s.ws.Capture(ctx, engine.Source{
		Reader: strings.NewReader(text),
		Origin: origin,
		Type:   "text",
	})
	if err != nil {
		return "", fmt.Errorf("kb: capture: %w", err)
	}
	return string(id), nil
}

// CompileOptions selects the engine compile run.
type CompileOptions struct {
	Tier    int
	Model   string
	MaxDocs int
	Force   bool
}

// CompileResult is the subset of engine compile counts eNote needs.
type CompileResult struct {
	Added             int
	Modified          int
	Removed           int
	Summarized        int
	ConceptsExtracted int
	ArticlesWritten   int
	TierIndexed       int
	TierEmbedded      int
	TierCompiled      int
	Errors            int
	Skipped           int
}

// Compile runs the real engine compile over the pending diff.
func (s *Service) Compile(ctx context.Context, opts CompileOptions) (CompileResult, error) {
	res, err := s.ws.Compile(ctx, engine.CompileRequest{
		Selector: "pending",
		Tier:     opts.Tier,
		Model:    opts.Model,
		MaxDocs:  opts.MaxDocs,
		Force:    opts.Force,
	})
	if err != nil {
		return CompileResult{}, fmt.Errorf("kb: compile: %w", err)
	}
	return CompileResult{
		Added:             res.Added,
		Modified:          res.Modified,
		Removed:           res.Removed,
		Summarized:        res.Summarized,
		ConceptsExtracted: res.ConceptsExtracted,
		ArticlesWritten:   res.ArticlesWritten,
		TierIndexed:       res.TierIndexed,
		TierEmbedded:      res.TierEmbedded,
		TierCompiled:      res.TierCompiled,
		Errors:            res.Errors,
		Skipped:           len(res.Skipped),
	}, nil
}

// Hit is one BM25 result with the source or article path needed to show
// provenance in the UI.
type Hit struct {
	DocID       string
	Text        string
	SourcePath  string
	ArticlePath string
	Score       float64
	BM25Rank    int
}

// Search runs BM25 only. Vector and graph channels stay off.
func (s *Service) Search(ctx context.Context, query string, limit int) ([]Hit, error) {
	res, err := s.ws.Search(ctx, engine.SearchRequest{
		Query:    query,
		Limit:    limit,
		Channels: []string{"bm25"},
	})
	if err != nil {
		return nil, fmt.Errorf("kb: search: %w", err)
	}
	hits := make([]Hit, 0, len(res.Results))
	for _, r := range res.Results {
		sourcePath := r.ArticlePath
		if id, ok := strings.CutPrefix(r.DocID, "src:"); ok {
			sourcePath = id
		}
		hits = append(hits, Hit{
			DocID:       r.DocID,
			Text:        r.Text,
			SourcePath:  sourcePath,
			ArticlePath: r.ArticlePath,
			Score:       r.Score,
			BM25Rank:    r.BM25Rank,
		})
	}
	return hits, nil
}

// ReadSource returns the captured source text without its YAML frontmatter.
// Only paths inside the workspace are allowed; the UI uses this for the
// knowledge detail page.
func (s *Service) ReadSource(docID string) (string, error) {
	rel := strings.TrimPrefix(docID, "src:")
	rel = strings.TrimPrefix(rel, "/")
	root := filepath.Clean(s.dir)
	path := filepath.Clean(filepath.Join(root, filepath.FromSlash(rel)))
	if path != root && !strings.HasPrefix(path, root+string(os.PathSeparator)) {
		return "", fmt.Errorf("kb: source path escapes workspace")
	}
	b, err := os.ReadFile(path)
	if err != nil {
		return "", fmt.Errorf("kb: read source: %w", err)
	}
	return stripFrontmatter(string(b)), nil
}

func stripFrontmatter(s string) string {
	if !strings.HasPrefix(s, "---\n") {
		return s
	}
	if end := strings.Index(s[4:], "\n---\n"); end >= 0 {
		return strings.TrimPrefix(s[4+end+5:], "\n")
	}
	return s
}

// Stats is the workspace summary surfaced to the overview page.
type Stats struct {
	SourceCount, PendingCount, ConceptCount int
	EntryCount, VectorCount                 int
}

// Stats reads the workspace status counters.
func (s *Service) Stats(ctx context.Context) (Stats, error) {
	st, err := s.ws.Stats(ctx)
	if err != nil {
		return Stats{}, fmt.Errorf("kb: stats: %w", err)
	}
	return Stats{
		SourceCount:  st.SourceCount,
		PendingCount: st.PendingCount,
		ConceptCount: st.ConceptCount,
		EntryCount:   st.EntryCount,
		VectorCount:  st.VectorCount,
	}, nil
}

// DirSize sums regular-file sizes under dir. It is used by the verification
// report to show the on-disk cost of one workspace.
func DirSize(dir string) (int64, int, error) {
	var bytes int64
	files := 0
	err := filepath.WalkDir(dir, func(path string, d fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if d.Type().IsRegular() {
			info, ierr := d.Info()
			if ierr != nil {
				return ierr
			}
			bytes += info.Size()
			files++
		}
		return nil
	})
	return bytes, files, err
}
