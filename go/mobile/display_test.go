package main

import (
	"bytes"
	"encoding/binary"
	"io"
	"net"
	"testing"
	"testing/synctest"
	"time"
)

func TestDisplayRecords(t *testing.T) {
	near, far := net.Pipe()
	d := &display{conn: near}
	want := [][]byte{[]byte("one"), bytes.Repeat([]byte("abc"), 100<<10)}
	go func() {
		d.send(bytes.Clone(want[0]))
		d.send(nil) // not a record
		d.send(bytes.Clone(want[1]))
		near.Close()
	}()
	n := 0
	err := readRecords(far, func(record []byte) {
		if n >= len(want) || !bytes.Equal(record, want[n]) {
			t.Errorf("unexpected data in record %d (%d bytes)", n, len(record))
		}
		n++
	})
	if err != io.EOF || n != len(want) {
		t.Errorf("read %d records, %v", n, err)
	}

	header := binary.LittleEndian.AppendUint32(nil, maxRecord+1)
	err = readRecords(bytes.NewReader(header), func([]byte) { t.Error("took a record that is too long") })
	if err == nil || err == io.EOF || err == io.ErrUnexpectedEOF {
		t.Errorf("did not reject an oversized header before reading its payload: %v", err)
	}
}

// A guest that reads nothing, as one whose relay hangs, must not hold the app.
func TestDisplayOfAGuestThatHangs(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		near, far := net.Pipe()
		d := &display{conn: near}
		begin := time.Now()
		d.send([]byte("record"))
		if waited := time.Since(begin); waited != sendTimeout {
			t.Errorf("waited for %v", waited)
		}
		d.send([]byte("the next one"))
		if waited := time.Since(begin); waited != sendTimeout {
			t.Errorf("the next record waited too, until %v", waited)
		}
		if _, err := far.Read(make([]byte, 1)); err != io.EOF {
			t.Errorf("the stream goes on after a part of a record: %v", err)
		}
	})
}
