#ifndef RAILYARD_BRIDGE_H
#define RAILYARD_BRIDGE_H

#include <stdint.h>

// Host (Android Kotlin) callbacks invoked from Go.
void host_on_state_changed(void);
void host_on_console_data(const char *id, const void *data, int len);
void host_on_display_event(const char *id, int event, const void *data, int len); // data may be NULL
void host_on_request(const char *id, int is_link, const void *text, int len);
void host_on_download_progress(double progress, int done, int cancelled, const char *err_msg);
void host_on_transfer_progress(double progress);

// SAF (Storage Access Framework) calls from Go virtiofs into Android Kotlin.
// host_saf_call returns a newly malloc'd UTF-8 string (caller must free) or NULL on failure.
char *host_saf_call(const char *op, const char *tree_uri, const char *path1, const char *path2, int flags);

// host_saf_open_fd opens (or creates if create!=0) a document under tree_uri and returns a
// detached Linux file descriptor (>= 0), or a negative Linux errno (-ENOENT, -EACCES, -EIO, etc.).
int host_saf_open_fd(const char *tree_uri, const char *rel_path, const char *mode, int create);

#endif
