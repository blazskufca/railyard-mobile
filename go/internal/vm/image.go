package vm

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"hash"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"sync"
	"time"

	"github.com/adrianliechti/roomette"
	"github.com/adrianliechti/roomette/zdisk"
)

// The Debian image that roomette's author builds for the kernel, for arm64,
// at one commit of the mola repository. It is downloaded and not shipped with
// railyard, because that repository states no license.
const (
	imageCommit = "5cc8f9e619ce0c346f8873975820d569a0c3d166"
	imageURL    = "https://raw.githubusercontent.com/adrianliechti/mola/" + imageCommit + "/shell/assets/debian.erofs.zst"
	imageSum    = firstImageSum
	// firstImageSum is the image of every kernel that does not name its own.
	// Another image needs a table of them here, and a download for each: a
	// kernel's disk only fits the image that it was made on (Spec.Image).
	firstImageSum = "df2b9ed827fd2eda87cddec4ff0dcf6bca0c17535e16952f45762471d7f9e168"
	// ImageBytes is about what the download takes.
	ImageBytes = 40542477
)

type images struct {
	dir string
	url string
	sum string
	// patience is how long a download may stand still, as one does whose server
	// is gone without a word.
	patience time.Duration
	mu       sync.Mutex // one download at a time
}

func newImages(root string) *images {
	return &images{dir: filepath.Join(root, "images"), url: imageURL, sum: imageSum, patience: 30 * time.Second}
}

func (i *images) path() string { return filepath.Join(i.dir, "debian-"+i.sum[:12]+".erofs.zst") }

func (i *images) partial() string { return i.path() + ".partial" }

func (i *images) have() bool {
	_, err := os.Stat(i.path())
	return err == nil
}

// FetchImage does nothing if the image is there, and goes on from where an
// earlier download ended. progress gets how much of it is there, from 0 to 1.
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
	f, err := os.OpenFile(i.partial(), os.O_RDWR|os.O_CREATE, 0o600)
	if err != nil {
		return err
	}
	defer f.Close()
	sum := sha256.New()
	have, err := io.Copy(sum, f)
	if err != nil {
		return err
	}
	if hex.EncodeToString(sum.Sum(nil)) != i.sum { // or only the end of this function is missing
		if err := i.download(ctx, f, have, sum, progress); err != nil {
			return fmt.Errorf("download Debian: %w", err)
		}
	}
	if got := hex.EncodeToString(sum.Sum(nil)); got != i.sum {
		os.Remove(f.Name())
		return fmt.Errorf("download Debian: the image has the checksum %s and not %s, so it was thrown away", got, i.sum)
	}
	if err := errors.Join(f.Sync(), os.Rename(f.Name(), i.path())); err != nil {
		return err
	}
	if progress != nil {
		progress(1) // the server may not have said how much it sends
	}
	return nil
}

// download adds to f and sum what comes after the first have bytes, which they
// have already. A server that does not do parts sends all of it again.
func (i *images) download(ctx context.Context, f *os.File, have int64, sum hash.Hash, progress func(float64)) (err error) {
	ctx, cancel := context.WithCancelCause(ctx)
	defer cancel(nil)
	stalled := fmt.Errorf("nothing came for %v, so try again", i.patience)
	watch := time.AfterFunc(i.patience, func() { cancel(stalled) })
	defer watch.Stop()
	defer func() {
		if err != nil && context.Cause(ctx) == stalled {
			err = stalled // and not that somebody cancelled it
		}
	}()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, i.url, nil)
	if err != nil {
		return err
	}
	if have > 0 {
		req.Header.Set("Range", fmt.Sprintf("bytes=%d-", have))
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	switch resp.StatusCode {
	case http.StatusPartialContent:
	case http.StatusOK:
		have = 0
		sum.Reset()
		if _, err := f.Seek(0, io.SeekStart); err != nil {
			return err
		}
		if err := f.Truncate(0); err != nil {
			return err
		}
	case http.StatusRequestedRangeNotSatisfiable:
		os.Remove(f.Name()) // it is as long as the image and still another file
		fallthrough
	default:
		return fmt.Errorf("the server answered %s", resp.Status)
	}
	total := int64(ImageBytes)
	if resp.ContentLength > 0 {
		total = have + resp.ContentLength
	}
	alive := writerFunc(func() { watch.Reset(i.patience) })
	_, err = io.Copy(io.MultiWriter(alive, f, sum, &counter{n: have, total: total, report: progress}), resp.Body)
	return err
}

// writerFunc is called for every Write.
type writerFunc func()

func (f writerFunc) Write(p []byte) (int, error) {
	f()
	return len(p), nil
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
func (i *image) Close()              { i.file.Close() }
