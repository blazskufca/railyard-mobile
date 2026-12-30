//go:build android

package main

/*
#cgo LDFLAGS: -llog
#include <stdlib.h>
#include "bridge.h"
*/
import "C"

import (
	"strings"
	"unsafe"
)

func notifyStateChanged() {
	C.host_on_state_changed()
}

func sendConsoleData(id string, data []byte) {
	if len(data) == 0 {
		return
	}
	cid := C.CString(id)
	defer C.free(unsafe.Pointer(cid))
	C.host_on_console_data(cid, unsafe.Pointer(&data[0]), C.int(len(data)))
}

func sendDisplayEvent(id string, event int, data []byte) {
	cid := C.CString(id)
	defer C.free(unsafe.Pointer(cid))
	C.host_on_display_event(cid, C.int(event), unsafe.Pointer(unsafe.SliceData(data)), C.int(len(data)))
}

func sendRequest(id string, isLink bool, text string) {
	cid := C.CString(id)
	defer C.free(unsafe.Pointer(cid))
	link := C.int(0)
	if isLink {
		link = 1
	}
	C.host_on_request(cid, link, unsafe.Pointer(unsafe.StringData(text)), C.int(len(text)))
}

func notifyDownloadProgress(progress float64, done, cancelled bool, errMsg string) {
	var cerr *C.char
	if errMsg != "" {
		cerr = C.CString(strings.ToValidUTF8(errMsg, "\uFFFD")) // it may quote a server, and JNI takes only text
		defer C.free(unsafe.Pointer(cerr))
	}
	d, c := C.int(0), C.int(0)
	if done {
		d = 1
	}
	if cancelled {
		c = 1
	}
	C.host_on_download_progress(C.double(progress), d, c, cerr)
}

func notifyTransferProgress(progress float64) {
	C.host_on_transfer_progress(C.double(progress))
}

type jniSafBackend struct{}

func (jniSafBackend) Call(op, treeURI, path1, path2 string, flags int) string {
	cop := C.CString(op)
	ctree := C.CString(treeURI)
	cp1 := C.CString(path1)
	cp2 := C.CString(path2)
	defer func() {
		C.free(unsafe.Pointer(cop))
		C.free(unsafe.Pointer(ctree))
		C.free(unsafe.Pointer(cp1))
		C.free(unsafe.Pointer(cp2))
	}()
	res := C.host_saf_call(cop, ctree, cp1, cp2, C.int(flags))
	if res == nil {
		return ""
	}
	defer C.free(unsafe.Pointer(res))
	return C.GoString(res)
}

func (jniSafBackend) OpenFd(treeURI, relPath, mode string, create bool) int {
	ctree := C.CString(treeURI)
	cpath := C.CString(relPath)
	cmode := C.CString(mode)
	defer func() {
		C.free(unsafe.Pointer(ctree))
		C.free(unsafe.Pointer(cpath))
		C.free(unsafe.Pointer(cmode))
	}()
	cr := C.int(0)
	if create {
		cr = 1
	}
	return int(C.host_saf_open_fd(ctree, cpath, cmode, cr))
}

func defaultSafBackend() safBackend { return jniSafBackend{} }
