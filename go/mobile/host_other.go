//go:build !android

package main

func notifyStateChanged()                                                          {}
func sendConsoleData(id string, data []byte)                                       {}
func sendDisplayEvent(id string, event int, data []byte)                           {}
func sendRequest(id string, isLink bool, text string)                              {}
func notifyDownloadProgress(progress float64, done, cancelled bool, errMsg string) {}
func notifyTransferProgress(progress float64)                                      {}
func defaultSafBackend() safBackend                                                { return nil }
