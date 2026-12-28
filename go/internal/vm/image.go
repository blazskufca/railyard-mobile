package vm

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"sync"

	"github.com/adrianliechti/roomette"
	"github.com/adrianliechti/roomette/zdisk"
)

// The Debian image that roomette's author builds for the kernel, for arm64,
// at one commit of the mola repository. It is downloaded and not shipped with
// railyard, because that repository states no license.
const (
	imageCommit = "5cc8f9e619ce0c346f8873975820d569a0c3d166"
	imageURL    = "https://raw.githubusercontent.com/adrianliechti/mola/" + imageCommit + "/shell/assets/debian.erofs.zst"
	imageSum    = "df2b9ed827fd2eda87cddec4ff0dcf6bca0c17535e16952f45762471d7f9e168"
	// ImageBytes is about what the download takes.
	ImageBytes = 40542477
)

type images struct {
	dir string
	url string
	sum string
	mu  sync.Mutex // one download at a time
}

func newImages(root string) *images {
	return &images{dir: filepath.Join(root, "images"), url: imageURL, sum: imageSum}
}

func (i *images) path() string { return filepath.Join(i.dir, "debian-"+i.sum[:12]+".erofs.zst") }

func (i *images) have() bool {
	_, err := os.Stat(i.path())
	return err == nil
}

// FetchImage downloads the Debian image, unless it is there. progress gets
// how much of it is, from 0 to 1.
func (m *Manager) FetchImage(ctx context.Context, progress func(float64)) error {
	return m.images.fetch(ctx, progress)
}

func (i *images) fetch(ctx context.Context, progress func(float64)) error {
	i.mu.Lock()
	defer i.mu.Unlock()
	if i.have() {
		return nil
	}
	if err := os.MkdirAll(i.dir, 0o700); err != nil {
		return err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, i.url, nil)
	if err != nil {
		return err
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		return fmt.Errorf("download Debian: %w", err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("download Debian: the server answered %s", resp.Status)
	}
	f, err := os.CreateTemp(i.dir, ".partial-*")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	total := resp.ContentLength
	if total <= 0 {
		total = ImageBytes
	}
	sum := sha256.New()
	counted := &counter{total: total, report: progress}
	_, err = io.Copy(io.MultiWriter(f, sum, counted), resp.Body)
	if err = errors.Join(err, f.Sync(), f.Close()); err != nil {
		return fmt.Errorf("download Debian: %w", err)
	}
	if got := hex.EncodeToString(sum.Sum(nil)); got != i.sum {
		return fmt.Errorf("download Debian: the image has the checksum %s and not %s, so it was thrown away", got, i.sum)
	}
	if err := os.Rename(f.Name(), i.path()); err != nil {
		return err
	}
	if progress != nil {
		progress(1) // the server may not have said how much it sends
	}
	return nil
}

type counter struct {
	n, total int64
	report   func(float64)
}

func (c *counter) Write(p []byte) (int, error) {
	c.n += int64(len(p))
	if c.report != nil {
		c.report(min(1, float64(c.n)/float64(c.total)))
	}
	return len(p), nil
}

// image is the open Debian image, one for each guest.
type image struct {
	file *os.File
	z    *zdisk.Image
}

func (i *images) open() (*image, error) {
	f, err := os.Open(i.path())
	if errors.Is(err, os.ErrNotExist) {
		return nil, ErrNeedsImage
	}
	if err != nil {
		return nil, err
	}
	st, err := f.Stat()
	if err == nil {
		var z *zdisk.Image
		if z, err = zdisk.Open(f, st.Size()); err == nil {
			return &image{file: f, z: z}, nil
		}
	}
	f.Close()
	return nil, fmt.Errorf("open the Debian image: %w", err)
}

func (i *image) disk() roomette.Disk { return roomette.Disk{Image: i.z, Size: i.z.Size()} }
func (i *image) Close() error        { return i.file.Close() }
