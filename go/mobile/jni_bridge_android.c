#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <pthread.h>
#include <android/log.h>

#include "bridge.h"

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "RailyardJNI", __VA_ARGS__)

// Go exported functions (from bridge.go). The char * that they return are the caller's to free.
extern char *railyard_init(const char *data_dir);
extern char *railyard_list(void);
extern char *railyard_create(const char *spec_json);
extern char *railyard_update(const char *spec_json);
extern char *railyard_clone(const char *id, const char *name);
extern char *railyard_clone_name(const char *name);
extern char *railyard_start(const char *id);
extern char *railyard_stop(const char *id);
extern char *railyard_kill(const char *id);
extern char *railyard_delete(const char *id);
extern void railyard_resize(const char *id, int cols, int rows);
extern void railyard_type(const char *id, const void *data, int len);
extern void railyard_subscribe_console(const char *id);
extern void railyard_unsubscribe_console(const char *id);
extern void railyard_open_display(const char *id);
extern void railyard_close_display(const char *id);
extern void railyard_send_display(const char *id, const void *data, int len);
extern char *railyard_export(const char *id, int fd);
extern char *railyard_import(int fd);
extern void railyard_cancel_transfer(void);
extern void railyard_fetch_image(void);
extern void railyard_cancel_fetch(void);

static JavaVM *g_vm = NULL;
static jclass g_bridge_cls = NULL;
static jmethodID g_on_state_changed = NULL;
static jmethodID g_on_console_data = NULL;
static jmethodID g_on_display_event = NULL;
static jmethodID g_on_request = NULL;
static jmethodID g_on_download_progress = NULL;
static jmethodID g_on_transfer_progress = NULL;
static jmethodID g_saf_call = NULL;
static jmethodID g_saf_open_fd = NULL;

static pthread_key_t g_attached;

static void detach_thread(void *vm) {
    (*(JavaVM *)vm)->DetachCurrentThread(vm);
}

// Go's threads stay attached until they end. To attach one for each call would make a Java thread
// each time, thousands per second when a guest prints a lot.
static JNIEnv *thread_env(void) {
    if (!g_vm) return NULL;
    JNIEnv *env = NULL;
    if ((*g_vm)->GetEnv(g_vm, (void **)&env, JNI_VERSION_1_6) == JNI_OK) {
        return env;
    }
    JavaVMAttachArgs args = {JNI_VERSION_1_6, "railyard-go", NULL};
    if ((*g_vm)->AttachCurrentThreadAsDaemon(g_vm, &env, &args) != JNI_OK) {
        return NULL;
    }
    pthread_setspecific(g_attached, g_vm);
    return env;
}

// An exception from Kotlin must not stay on the thread: the next JNI call would abort the app.
static void clear_exception(JNIEnv *env) {
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
    }
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)reserved;
    if (pthread_key_create(&g_attached, detach_thread) != 0) {
        return JNI_ERR;
    }
    g_vm = vm;
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }
    jclass local = (*env)->FindClass(env, "dev/blazskufca/railyard/bridge/NativeBridge");
    if (!local) {
        LOGE("FindClass NativeBridge failed");
        return JNI_ERR;
    }
    g_bridge_cls = (*env)->NewGlobalRef(env, local);
    (*env)->DeleteLocalRef(env, local);

    g_on_state_changed = (*env)->GetStaticMethodID(env, g_bridge_cls, "onStateChanged", "()V");
    g_on_console_data = (*env)->GetStaticMethodID(env, g_bridge_cls, "onConsoleData", "(Ljava/lang/String;[B)V");
    g_on_display_event = (*env)->GetStaticMethodID(env, g_bridge_cls, "onDisplayEvent", "(Ljava/lang/String;I[B)V");
    g_on_request = (*env)->GetStaticMethodID(env, g_bridge_cls, "onRequest", "(Ljava/lang/String;Z[B)V");
    g_on_download_progress = (*env)->GetStaticMethodID(env, g_bridge_cls, "onDownloadProgress", "(DZZLjava/lang/String;)V");
    g_on_transfer_progress = (*env)->GetStaticMethodID(env, g_bridge_cls, "onTransferProgress", "(D)V");
    g_saf_call = (*env)->GetStaticMethodID(env, g_bridge_cls, "safCall",
        "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)Ljava/lang/String;");
    g_saf_open_fd = (*env)->GetStaticMethodID(env, g_bridge_cls, "safOpenFd",
        "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Z)I");

    if (!g_on_state_changed || !g_on_console_data || !g_on_display_event || !g_on_request ||
        !g_on_download_progress || !g_on_transfer_progress || !g_saf_call || !g_saf_open_fd) {
        LOGE("GetStaticMethodID failed on NativeBridge");
        return JNI_ERR;
    }
    return JNI_VERSION_1_6;
}

// --- Go -> Kotlin callbacks ---

void host_on_state_changed(void) {
    JNIEnv *env = thread_env();
    if (!env || !g_bridge_cls || !g_on_state_changed) return;
    (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_on_state_changed);
    clear_exception(env);
}

void host_on_console_data(const char *id, const void *data, int len) {
    JNIEnv *env = thread_env();
    if (!env || !g_bridge_cls || !g_on_console_data) return;
    if ((*env)->PushLocalFrame(env, 8) == 0) {
        jstring jid = (*env)->NewStringUTF(env, id ? id : "");
        jbyteArray arr = (*env)->NewByteArray(env, len);
        if (jid && arr) {
            if (len > 0) {
                (*env)->SetByteArrayRegion(env, arr, 0, len, (const jbyte *)data);
            }
            (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_on_console_data, jid, arr);
        }
        (*env)->PopLocalFrame(env, NULL);
    }
    clear_exception(env);
}

// For a method that takes a kernel's ID, an int or boolean, and bytes. data may be NULL.
static void call_with_bytes(jmethodID method, const char *id, int value, const void *data, int len) {
    JNIEnv *env = thread_env();
    if (!env || !g_bridge_cls || !method) return;
    if ((*env)->PushLocalFrame(env, 8) == 0) {
        jstring jid = (*env)->NewStringUTF(env, id ? id : "");
        jbyteArray arr = data ? (*env)->NewByteArray(env, len) : NULL;
        if (jid && (arr || !data)) {
            if (arr) (*env)->SetByteArrayRegion(env, arr, 0, len, (const jbyte *)data);
            (*env)->CallStaticVoidMethod(env, g_bridge_cls, method, jid, value, arr);
        }
        (*env)->PopLocalFrame(env, NULL);
    }
    clear_exception(env);
}

void host_on_display_event(const char *id, int event, const void *data, int len) {
    call_with_bytes(g_on_display_event, id, event, data, len);
}

void host_on_request(const char *id, int is_link, const void *text, int len) {
    call_with_bytes(g_on_request, id, is_link, text, len);
}

void host_on_download_progress(double progress, int done, int cancelled, const char *err_msg) {
    JNIEnv *env = thread_env();
    if (!env || !g_bridge_cls || !g_on_download_progress) return;
    if ((*env)->PushLocalFrame(env, 8) == 0) {
        jstring jerr = err_msg ? (*env)->NewStringUTF(env, err_msg) : NULL;
        (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_on_download_progress,
            (jdouble)progress, (jboolean)(done != 0), (jboolean)(cancelled != 0), jerr);
        (*env)->PopLocalFrame(env, NULL);
    }
    clear_exception(env);
}

void host_on_transfer_progress(double progress) {
    JNIEnv *env = thread_env();
    if (!env || !g_bridge_cls || !g_on_transfer_progress) return;
    (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_on_transfer_progress, (jdouble)progress);
    clear_exception(env);
}

char *host_saf_call(const char *op, const char *tree_uri, const char *path1, const char *path2, int flags) {
    JNIEnv *env = thread_env();
    if (!env || !g_bridge_cls || !g_saf_call) return NULL;
    char *result = NULL;
    if ((*env)->PushLocalFrame(env, 16) == 0) {
        jstring jop = (*env)->NewStringUTF(env, op ? op : "");
        jstring jtree = (*env)->NewStringUTF(env, tree_uri ? tree_uri : "");
        jstring jp1 = (*env)->NewStringUTF(env, path1 ? path1 : "");
        jstring jp2 = (*env)->NewStringUTF(env, path2 ? path2 : "");
        jstring jres = (jstring)(*env)->CallStaticObjectMethod(env, g_bridge_cls, g_saf_call,
            jop, jtree, jp1, jp2, (jint)flags);
        if (!(*env)->ExceptionCheck(env) && jres) {
            const char *utf = (*env)->GetStringUTFChars(env, jres, NULL);
            if (utf) {
                result = strdup(utf);
                (*env)->ReleaseStringUTFChars(env, jres, utf);
            }
        }
        (*env)->PopLocalFrame(env, NULL);
    }
    clear_exception(env);
    return result;
}

int host_saf_open_fd(const char *tree_uri, const char *rel_path, const char *mode, int create) {
    JNIEnv *env = thread_env();
    if (!env || !g_bridge_cls || !g_saf_open_fd) return -EIO;
    int fd = -EIO;
    if ((*env)->PushLocalFrame(env, 16) == 0) {
        jstring jtree = (*env)->NewStringUTF(env, tree_uri ? tree_uri : "");
        jstring jpath = (*env)->NewStringUTF(env, rel_path ? rel_path : "");
        jstring jmode = (*env)->NewStringUTF(env, mode ? mode : "r");
        jint res = (*env)->CallStaticIntMethod(env, g_bridge_cls, g_saf_open_fd,
            jtree, jpath, jmode, (jboolean)(create != 0));
        if (!(*env)->ExceptionCheck(env)) {
            fd = (int)res;
        }
        (*env)->PopLocalFrame(env, NULL);
    }
    clear_exception(env);
    return fd;
}

// --- Kotlin -> Go ---

#define NATIVE(ret, name, ...) \
    JNIEXPORT ret JNICALL Java_dev_blazskufca_railyard_bridge_NativeBridge_##name(JNIEnv *env, jclass cls, ##__VA_ARGS__)

static jstring take_cstr(JNIEnv *env, char *s) {
    if (!s) return NULL;
    jstring js = (*env)->NewStringUTF(env, s);
    free(s);
    return js;
}

// Most calls take one string and answer with JSON.
#define NATIVE_STRING_TO_JSON(name, go_func) \
    NATIVE(jstring, name, jstring jarg) { \
        (void)cls; \
        const char *arg = (*env)->GetStringUTFChars(env, jarg, NULL); \
        if (!arg) return NULL; \
        char *res = go_func(arg); \
        (*env)->ReleaseStringUTFChars(env, jarg, arg); \
        return take_cstr(env, res); \
    }

NATIVE_STRING_TO_JSON(nativeInit, railyard_init)
NATIVE_STRING_TO_JSON(nativeCreate, railyard_create)
NATIVE_STRING_TO_JSON(nativeUpdate, railyard_update)
NATIVE_STRING_TO_JSON(nativeCloneName, railyard_clone_name)
NATIVE_STRING_TO_JSON(nativeStart, railyard_start)
NATIVE_STRING_TO_JSON(nativeStop, railyard_stop)
NATIVE_STRING_TO_JSON(nativeKill, railyard_kill)
NATIVE_STRING_TO_JSON(nativeDelete, railyard_delete)

NATIVE(jstring, nativeList) {
    (void)cls;
    return take_cstr(env, railyard_list());
}

NATIVE(jstring, nativeClone, jstring jid, jstring jname) {
    (void)cls;
    const char *id = (*env)->GetStringUTFChars(env, jid, NULL);
    const char *name = (*env)->GetStringUTFChars(env, jname, NULL);
    char *res = id && name ? railyard_clone(id, name) : NULL;
    if (id) (*env)->ReleaseStringUTFChars(env, jid, id);
    if (name) (*env)->ReleaseStringUTFChars(env, jname, name);
    return take_cstr(env, res);
}

NATIVE(void, nativeResize, jstring jid, jint cols, jint rows) {
    (void)cls;
    const char *id = (*env)->GetStringUTFChars(env, jid, NULL);
    if (!id) return;
    railyard_resize(id, cols, rows);
    (*env)->ReleaseStringUTFChars(env, jid, id);
}

// These take a kernel's ID and bytes for it.
#define NATIVE_ID_AND_BYTES(name, go_func) \
    NATIVE(void, name, jstring jid, jbyteArray jdata) { \
        (void)cls; \
        const char *id = (*env)->GetStringUTFChars(env, jid, NULL); \
        jbyte *bytes = (*env)->GetByteArrayElements(env, jdata, NULL); \
        if (id && bytes) go_func(id, bytes, (*env)->GetArrayLength(env, jdata)); \
        if (bytes) (*env)->ReleaseByteArrayElements(env, jdata, bytes, JNI_ABORT); \
        if (id) (*env)->ReleaseStringUTFChars(env, jid, id); \
    }

NATIVE_ID_AND_BYTES(nativeType, railyard_type)
NATIVE_ID_AND_BYTES(nativeSendDisplay, railyard_send_display)

// These take a kernel's ID and answer nothing.
#define NATIVE_ID(name, go_func) \
    NATIVE(void, name, jstring jid) { \
        (void)cls; \
        const char *id = (*env)->GetStringUTFChars(env, jid, NULL); \
        if (!id) return; \
        go_func(id); \
        (*env)->ReleaseStringUTFChars(env, jid, id); \
    }

NATIVE_ID(nativeSubscribeConsole, railyard_subscribe_console)
NATIVE_ID(nativeUnsubscribeConsole, railyard_unsubscribe_console)
NATIVE_ID(nativeOpenDisplay, railyard_open_display)
NATIVE_ID(nativeCloseDisplay, railyard_close_display)

NATIVE(jstring, nativeExport, jstring jid, jint fd) {
    (void)cls;
    const char *id = (*env)->GetStringUTFChars(env, jid, NULL);
    if (!id) return NULL;
    char *res = railyard_export(id, fd);
    (*env)->ReleaseStringUTFChars(env, jid, id);
    return take_cstr(env, res);
}

NATIVE(jstring, nativeImport, jint fd) {
    (void)cls;
    return take_cstr(env, railyard_import(fd));
}

NATIVE(void, nativeCancelTransfer) {
    (void)env; (void)cls;
    railyard_cancel_transfer();
}

NATIVE(void, nativeFetchImage) {
    (void)env; (void)cls;
    railyard_fetch_image();
}

NATIVE(void, nativeCancelFetch) {
    (void)env; (void)cls;
    railyard_cancel_fetch();
}
