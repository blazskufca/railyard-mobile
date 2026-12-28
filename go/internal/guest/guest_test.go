package guest

import "testing"

// TestScripts has a version of its own for each script in turn, and looks for it
// in the files of both guests.
func TestScripts(t *testing.T) {
	list := Scripts()
	if files, _ := scripts.ReadDir("scripts"); len(files) != len(list) {
		t.Errorf("%d scripts in the list, %d files", len(list), len(files))
	}
	for _, s := range list {
		uses := func(files map[string][]byte) bool {
			for _, content := range files {
				if string(content) == "its own" {
					return true
				}
			}
			return false
		}
		own := Own{s.Name: "its own"}
		if !uses(Debian("", "", nil, own)) || uses(BusyBox("", nil, own)) == s.Debian {
			t.Errorf("%s is not used by the guests that the list says", s.Name)
		}
	}
}
