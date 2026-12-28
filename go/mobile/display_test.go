package main

import (
	"encoding/binary"
	"io"
	"net"
	"slices"
	"testing"
)

func TestDisplayRecords(t *testing.T) {
	near, far := net.Pipe()
	d := &display{conn: near}
	go func() {
		d.send([]byte("one"))
		d.send(nil) // not a record
		d.send(make([]byte, 300<<10))
		near.Close()
	}()
	var sizes []int
	err := readRecords(far, func(record []byte) { sizes = append(sizes, len(record)) })
	if err != io.EOF || !slices.Equal(sizes, []int{3, 300 << 10}) {
		t.Errorf("%v, %v", sizes, err)
	}

	near, far = net.Pipe()
	go near.Write(binary.LittleEndian.AppendUint32(nil, maxRecord+1))
	if err := readRecords(far, func([]byte) { t.Error("took a record that is too long") }); err == nil {
		t.Error("no error for a record that is too long")
	}
}
