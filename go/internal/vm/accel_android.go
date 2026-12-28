package vm

import "os"

// Android ends an app that makes a system call it does not know. Roomette makes
// one to look for an accelerator, which no phone has.
func init() { os.Setenv("ROOMETTE_ACCEL", "off") }
