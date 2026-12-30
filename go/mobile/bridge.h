#ifndef RAILYARD_BRIDGE_H
#define RAILYARD_BRIDGE_H

#include <stdint.h>

// Go calls these, and they call NativeBridge.kt.
void host_on_state_changed(void);
void host_on_console_data(const char *id, const void *data, int len);
void host_on_display_event(const char *id, int event, const void *data, int len); // data may be NULL
void host_on_request(const char *id, int is_link, const void *text, int len);
void host_on_download_progress(double progress, int done, int cancelled, const char *err_msg);
void host_on_transfer_progress(double progress);

// Returns a UTF-8 string that the caller frees, or NULL on failure.
char *host_saf_call(const char *op, const char *tree_uri, const char *path1, const char *path2, int flags);

// Returns a file descriptor that the caller closes, or -errno.
int host_saf_open_fd(const char *tree_uri, const char *rel_path, const char *mode, int create);

#endif
