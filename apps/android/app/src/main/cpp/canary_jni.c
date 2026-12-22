/* CANary's engine inside the Glovebox Android app.
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * The engine is the same C code that runs on the WiCAN Pro (canary_core, copied in by
 * tools/sync-canary.sh). Here its platform is the phone: the engine's own ELM327 driver talks to the
 * dongle through a pipe of bytes that Kotlin holds (CanaryTransport), HTTP to the Glovebox server goes
 * through Kotlin too, and everything the engine keeps lives in the app's files. The read-only check in
 * the engine runs before any request reaches the dongle.
 */
#include <jni.h>

#include <errno.h>
#include <pthread.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/statvfs.h>
#include <time.h>
#include <unistd.h>
#include <dirent.h>

#include <android/log.h>

#include "canary/core.h"

#define TAG "CANary"

typedef struct {
    JavaVM *vm;
    jobject transport; /* global ref to a com.au12.glovebox.canary.CanaryTransport */
    jmethodID m_write, m_read, m_http;
    jclass c_http;
    jfieldID f_status, f_body, f_date, f_location;
    pthread_mutex_t lock;
    char data_dir[400];
    char kv_dir[420];
    char profiles_dir[420];
    cn_engine *engine;
    cn_elm elm;
    volatile bool linked; /* the dongle is connected */
} host_t;

static JNIEnv *env_of(host_t *h, int *attached)
{
    JNIEnv *env = NULL;
    *attached = 0;
    if ((*h->vm)->GetEnv(h->vm, (void **)&env, JNI_VERSION_1_6) == JNI_EDETACHED) {
        if ((*h->vm)->AttachCurrentThread(h->vm, &env, NULL) != 0) return NULL;
        *attached = 1;
    }
    return env;
}

static void env_done(host_t *h, int attached)
{
    if (attached) (*h->vm)->DetachCurrentThread(h->vm);
}

static int64_t p_mono(void *ctx)
{
    (void)ctx;
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

static int64_t p_wall(void *ctx)
{
    (void)ctx;
    return (int64_t)time(NULL); /* a phone's clock is always set */
}

static void p_set_wall(void *ctx, int64_t s) { (void)ctx; (void)s; }

static void p_delay(void *ctx, int ms)
{
    (void)ctx;
    if (ms > 0) usleep((useconds_t)ms * 1000);
}

/* The dongle's driver does the CAN side; there is nothing to open. */
static int p_can_open(void *ctx, int bitrate) { (void)ctx; (void)bitrate; return 0; }
static void p_can_close(void *ctx) { (void)ctx; }
static int p_can_send(void *ctx, const cn_can_frame *f) { (void)ctx; (void)f; return -1; }
static int p_can_recv(void *ctx, cn_can_frame *f, int t) { (void)ctx; (void)f; (void)t; return 0; }

/* The pipe to the dongle. The same two methods serve the engine and the dongle test. */
static int pipe_write(host_t *h, jobject to, jmethodID m, const char *data, int n)
{
    int att;
    JNIEnv *env = env_of(h, &att);
    if (!env) return -1;
    jbyteArray a = (*env)->NewByteArray(env, n);
    int rc = -1;
    if (a) {
        (*env)->SetByteArrayRegion(env, a, 0, n, (const jbyte *)data);
        rc = (*env)->CallIntMethod(env, to, m, a);
        if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); rc = -1; }
        (*env)->DeleteLocalRef(env, a);
    }
    env_done(h, att);
    return rc;
}

/* Kotlin gives what came, an empty array for nothing in time, null once the connection is gone. */
static int pipe_read(host_t *h, jobject from, jmethodID m, char *buf, int cap, int timeout_ms)
{
    int att;
    JNIEnv *env = env_of(h, &att);
    if (!env) return -1;
    jbyteArray a = (*env)->CallObjectMethod(env, from, m, (jint)cap, (jint)timeout_ms);
    int n = -1;
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
    } else if (a) {
        n = (*env)->GetArrayLength(env, a);
        if (n > cap) n = cap;
        if (n > 0) (*env)->GetByteArrayRegion(env, a, 0, n, (jbyte *)buf);
    }
    if (a) (*env)->DeleteLocalRef(env, a);
    env_done(h, att);
    return n;
}

static int s_write(void *ctx, const char *data, int n)
{
    host_t *h = ctx;
    return h->linked ? pipe_write(h, h->transport, h->m_write, data, n) : -1;
}
static int s_read(void *ctx, char *buf, int cap, int timeout_ms)
{
    host_t *h = ctx;
    return h->linked ? pipe_read(h, h->transport, h->m_read, buf, cap, timeout_ms) : -1;
}

/* The supply voltage is the dongle's to measure, now and then; it causes no traffic on the car's bus. */
static float p_vbat(void *ctx)
{
    host_t *h = ctx;
    return h->linked ? cn_elm_voltage(&h->elm, 10000) : NAN;
}

static int p_http(void *ctx, const cn_http_req *req, cn_http_resp *resp)
{
    host_t *h = ctx;
    memset(resp, 0, sizeof(*resp));
    int att;
    JNIEnv *env = env_of(h, &att);
    if (!env) return -1;
    jstring method = (*env)->NewStringUTF(env, req->method);
    jstring url = (*env)->NewStringUTF(env, req->url);
    jstring key = req->api_key && req->api_key[0] ? (*env)->NewStringUTF(env, req->api_key) : NULL;
    jstring ctype = req->content_type ? (*env)->NewStringUTF(env, req->content_type) : NULL;
    jbyteArray body = NULL;
    if (req->body && req->body_len) {
        body = (*env)->NewByteArray(env, (jsize)req->body_len);
        (*env)->SetByteArrayRegion(env, body, 0, (jsize)req->body_len, (const jbyte *)req->body);
    }
    jobject r = (*env)->CallObjectMethod(env, h->transport, h->m_http, method, url, key, ctype, body, (jint)req->timeout_ms);
    int rc = -1;
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
    } else if (r) {
        resp->status = (*env)->GetIntField(env, r, h->f_status);
        resp->server_time = (*env)->GetLongField(env, r, h->f_date);
        jstring loc = (*env)->GetObjectField(env, r, h->f_location);
        if (loc) {
            const char *s = (*env)->GetStringUTFChars(env, loc, NULL);
            cn_strlcpy(resp->location, s, sizeof(resp->location));
            (*env)->ReleaseStringUTFChars(env, loc, s);
            (*env)->DeleteLocalRef(env, loc);
        }
        jbyteArray b = (*env)->GetObjectField(env, r, h->f_body);
        if (b) {
            jsize n = (*env)->GetArrayLength(env, b);
            resp->body = malloc((size_t)n + 1);
            if (resp->body) {
                (*env)->GetByteArrayRegion(env, b, 0, n, (jbyte *)resp->body);
                resp->body[n] = 0;
                resp->body_len = (size_t)n;
            }
            (*env)->DeleteLocalRef(env, b);
        }
        rc = resp->status > 0 ? 0 : -1;
        (*env)->DeleteLocalRef(env, r);
    }
    (*env)->DeleteLocalRef(env, method);
    (*env)->DeleteLocalRef(env, url);
    if (key) (*env)->DeleteLocalRef(env, key);
    if (ctype) (*env)->DeleteLocalRef(env, ctype);
    if (body) (*env)->DeleteLocalRef(env, body);
    env_done(h, att);
    return rc;
}

static int safe_key(const char *k)
{
    if (!*k) return 0;
    for (; *k; k++)
        if (!((*k >= 'a' && *k <= 'z') || (*k >= 'A' && *k <= 'Z') || (*k >= '0' && *k <= '9') || *k == '_' || *k == '-')) return 0;
    return 1;
}

static char *p_kv_load(void *ctx, const char *key)
{
    host_t *h = ctx;
    if (!safe_key(key)) return NULL;
    char path[480];
    snprintf(path, sizeof(path), "%s/%s", h->kv_dir, key);
    return cn_read_file(path, NULL);
}

static int p_kv_save(void *ctx, const char *key, const char *val)
{
    host_t *h = ctx;
    if (!safe_key(key)) return -1;
    char path[480], tmp[490];
    snprintf(path, sizeof(path), "%s/%s", h->kv_dir, key);
    snprintf(tmp, sizeof(tmp), "%s.tmp", path);
    FILE *f = fopen(tmp, "wb");
    if (!f) return -1;
    size_t n = strlen(val);
    int ok = fwrite(val, 1, n, f) == n;
    ok = fclose(f) == 0 && ok;
    return ok && rename(tmp, path) == 0 ? 0 : -1;
}

static void p_lock(void *ctx) { pthread_mutex_lock(&((host_t *)ctx)->lock); }
static void p_unlock(void *ctx) { pthread_mutex_unlock(&((host_t *)ctx)->lock); }
static const char *p_data_dir(void *ctx) { return ((host_t *)ctx)->data_dir; }

static int p_storage(void *ctx, uint64_t *total, uint64_t *free_bytes)
{
    struct statvfs s;
    if (statvfs(((host_t *)ctx)->data_dir, &s) != 0) return -1;
    *total = (uint64_t)s.f_blocks * s.f_frsize;
    *free_bytes = (uint64_t)s.f_bavail * s.f_frsize;
    return 0;
}

static uint32_t p_random(void *ctx)
{
    (void)ctx;
    return arc4random();
}

/* Profiles are files in the app (copied out of its assets): id.json, and "@index" lists them. */
static char *profile_loader(void *ctx, const char *id)
{
    host_t *h = ctx;
    char path[480];
    if (strcmp(id, CN_PROFILE_INDEX) != 0) {
        for (const char *c = id; *c; c++)
            if (!((*c >= 'a' && *c <= 'z') || (*c >= '0' && *c <= '9') || *c == '-' || *c == '_')) return NULL;
        snprintf(path, sizeof(path), "%s/%s.json", h->profiles_dir, id);
        return cn_read_file(path, NULL);
    }
    snprintf(path, sizeof(path), "%s/index.json", h->profiles_dir);
    return cn_read_file(path, NULL);
}

static void mkdirs(const char *p)
{
    char tmp[480];
    cn_strlcpy(tmp, p, sizeof(tmp));
    for (char *s = tmp + 1; *s; s++)
        if (*s == '/') { *s = 0; mkdir(tmp, 0700); *s = '/'; }
    mkdir(tmp, 0700);
}

#define HOST(h) ((host_t *)(intptr_t)(h))

JNIEXPORT jlong JNICALL Java_com_au12_glovebox_canary_CanaryNative_create(JNIEnv *env, jclass cls, jstring jdir, jstring jprofiles,
                                                                          jstring jdevice, jobject transport)
{
    (void)cls;
    host_t *h = calloc(1, sizeof(*h));
    if (!h) return 0;
    (*env)->GetJavaVM(env, &h->vm);
    h->transport = (*env)->NewGlobalRef(env, transport);
    jclass tc = (*env)->GetObjectClass(env, transport);
    h->m_write = (*env)->GetMethodID(env, tc, "write", "([B)I");
    h->m_read = (*env)->GetMethodID(env, tc, "read", "(II)[B");
    h->m_http = (*env)->GetMethodID(env, tc, "http",
                                    "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[BI)Lcom/au12/glovebox/canary/HttpResult;");
    jclass hc = (*env)->FindClass(env, "com/au12/glovebox/canary/HttpResult");
    if (!h->m_write || !h->m_read || !h->m_http || !hc) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "transport class does not match the native side");
        (*env)->DeleteGlobalRef(env, h->transport);
        free(h);
        return 0;
    }
    h->c_http = (*env)->NewGlobalRef(env, hc);
    h->f_status = (*env)->GetFieldID(env, hc, "status", "I");
    h->f_body = (*env)->GetFieldID(env, hc, "body", "[B");
    h->f_date = (*env)->GetFieldID(env, hc, "serverTime", "J");
    h->f_location = (*env)->GetFieldID(env, hc, "location", "Ljava/lang/String;");

    pthread_mutexattr_t at;
    pthread_mutexattr_init(&at);
    pthread_mutexattr_settype(&at, PTHREAD_MUTEX_RECURSIVE);
    pthread_mutex_init(&h->lock, &at);

    const char *dir = (*env)->GetStringUTFChars(env, jdir, NULL);
    cn_strlcpy(h->data_dir, dir, sizeof(h->data_dir));
    (*env)->ReleaseStringUTFChars(env, jdir, dir);
    const char *pd = (*env)->GetStringUTFChars(env, jprofiles, NULL);
    cn_strlcpy(h->profiles_dir, pd, sizeof(h->profiles_dir));
    (*env)->ReleaseStringUTFChars(env, jprofiles, pd);
    snprintf(h->kv_dir, sizeof(h->kv_dir), "%s/settings", h->data_dir);
    mkdirs(h->kv_dir);

    cn_platform pf = {
        .ctx = h,
        .mono_ms = p_mono,
        .wall_s = p_wall,
        .set_wall_s = p_set_wall,
        .delay_ms = p_delay,
        .can_open = p_can_open,
        .can_close = p_can_close,
        .can_send = p_can_send,
        .can_recv = p_can_recv,
        .vbat = p_vbat,
        .http = p_http,
        .kv_load = p_kv_load,
        .kv_save = p_kv_save,
        .lock = p_lock,
        .unlock = p_unlock,
        .data_dir = p_data_dir,
        .storage_info = p_storage,
        .random32 = p_random,
        .elm = &h->elm,
    };
    cn_serial io = {h, s_write, s_read, p_mono, p_delay};
    cn_elm_init(&h->elm, &io);
    const char *dev = (*env)->GetStringUTFChars(env, jdevice, NULL);
    h->engine = cn_engine_create(&pf, profile_loader, h, dev, "Glovebox app (OBD dongle)");
    (*env)->ReleaseStringUTFChars(env, jdevice, dev);
    if (!h->engine) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "engine did not start");
        (*env)->DeleteGlobalRef(env, h->transport);
        (*env)->DeleteGlobalRef(env, h->c_http);
        free(h);
        return 0;
    }
    /* no Bluetooth link on the phone: no pairing code, so none goes to Glovebox in check-ins */
    h->engine->link_code[0] = 0;
    return (jlong)(intptr_t)h;
}

JNIEXPORT void JNICALL Java_com_au12_glovebox_canary_CanaryNative_destroy(JNIEnv *env, jclass cls, jlong hh)
{
    (void)cls;
    host_t *h = HOST(hh);
    if (!h) return;
    cn_engine_destroy(h->engine);
    (*env)->DeleteGlobalRef(env, h->transport);
    (*env)->DeleteGlobalRef(env, h->c_http);
    pthread_mutex_destroy(&h->lock);
    free(h);
}

JNIEXPORT void JNICALL Java_com_au12_glovebox_canary_CanaryNative_vehicleStep(JNIEnv *env, jclass cls, jlong hh)
{
    (void)env; (void)cls;
    cn_vehicle_step(HOST(hh)->engine);
}

/* The dongle was connected (a new connection), is gone, or someone else in the app used it meanwhile. */
JNIEXPORT void JNICALL Java_com_au12_glovebox_canary_CanaryNative_dongle(JNIEnv *env, jclass cls, jlong hh, jint what)
{
    (void)env; (void)cls;
    host_t *h = HOST(hh);
    switch (what) {
    case 0: h->linked = false; break;
    case 1: cn_elm_connected(&h->elm); h->linked = true; break;
    case 2: cn_elm_forget_setup(&h->elm); break;
    case 3: if (h->linked) cn_elm_release(&h->elm); break;
    case 4: cn_engine_wake(h->engine); break;
    case 5: cn_engine_want_odometer(h->engine); break;
    default: break;
    }
}

/* {state, driving, rpm, odometer km, when (unix), it can be read, voltage, km driven, ms per request}; NaN = not known */
JNIEXPORT jdoubleArray JNICALL Java_com_au12_glovebox_canary_CanaryNative_now(JNIEnv *env, jclass cls, jlong hh)
{
    (void)cls;
    cn_now n;
    host_t *h = HOST(hh);
    cn_engine_now(h->engine, &n);
    const jdouble v[9] = {n.state, n.driving, n.rpm, n.odo_km, (double)n.odo_wall, n.has_odo, n.vbat, n.distance_km, h->elm.paced ? h->elm.ms : NAN};
    jdoubleArray a = (*env)->NewDoubleArray(env, 9);
    if (a) (*env)->SetDoubleArrayRegion(env, a, 0, 9, v);
    return a;
}

JNIEXPORT void JNICALL Java_com_au12_glovebox_canary_CanaryNative_syncStep(JNIEnv *env, jclass cls, jlong hh)
{
    (void)env; (void)cls;
    cn_sync_step(HOST(hh)->engine);
}

/* The phone left the car: finish the drive now rather than waiting for the engine to notice. */
JNIEXPORT void JNICALL Java_com_au12_glovebox_canary_CanaryNative_endDrive(JNIEnv *env, jclass cls, jlong hh, jstring jreason)
{
    (void)cls;
    host_t *h = HOST(hh);
    const char *reason = (*env)->GetStringUTFChars(env, jreason, NULL);
    p_lock(h);
    if (h->engine->trip.active) cn_trip_end(h->engine, reason);
    p_unlock(h);
    (*env)->ReleaseStringUTFChars(env, jreason, reason);
}

/* The engine's own HTTP API (the WiCAN Pro's web pages use it): status, readings, codes, settings.
 * Returns "<status>\n<body>" as UTF-8 bytes. */
JNIEXPORT jbyteArray JNICALL Java_com_au12_glovebox_canary_CanaryNative_api(JNIEnv *env, jclass cls, jlong hh, jstring jmethod,
                                                                        jstring jpath, jstring jquery, jstring jbody)
{
    (void)cls;
    host_t *h = HOST(hh);
    const char *method = (*env)->GetStringUTFChars(env, jmethod, NULL);
    const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
    const char *query = jquery ? (*env)->GetStringUTFChars(env, jquery, NULL) : NULL;
    const char *body = jbody ? (*env)->GetStringUTFChars(env, jbody, NULL) : NULL;
    cn_api_req req = {.method = method, .path = path, .query = query, .body = body, .body_len = body ? strlen(body) : 0, .phone_app = true};
    cn_api_resp resp;
    memset(&resp, 0, sizeof(resp));
    cn_buf_init(&resp.body);
    bool handled = cn_api_handle(h->engine, &req, &resp);
    char head[64];
    snprintf(head, sizeof(head), "%d\n", handled ? resp.status : 404);
    cn_buf out;
    cn_buf_init(&out);
    cn_buf_put(&out, head, strlen(head));
    if (resp.body.p) cn_buf_put(&out, resp.body.p, resp.body.len);
    if (handled && resp.send_file[0]) {
        /* a file (a drive's recording, the vehicle report): whole, or the part asked for */
        long size = cn_file_size(resp.send_file);
        long from = resp.file_length ? resp.file_offset : 0;
        long want = resp.file_length < 0 ? 0 : resp.file_length ? resp.file_length : size;
        if (size < 0) size = 0;
        if (from > size) from = size;
        if (want > size - from) want = size - from;
        FILE *f = want > 0 ? fopen(resp.send_file, "rb") : NULL;
        char *buf = f ? malloc((size_t)want + 2 * CN_REDACT_MARGIN) : NULL, *at = buf;
        size_t got = 0;
        if (buf && resp.redact_vin) at = cn_file_window(f, from, (size_t)want, buf, &got, h->engine->vin);
        else if (buf && fseek(f, from, SEEK_SET) == 0) got = fread(buf, 1, (size_t)want, f);
        if (f) fclose(f);
        if (buf) cn_buf_put(&out, at, got);
        free(buf);
    }
    size_t len = out.len;
    char *text = cn_buf_take(&out);
    cn_buf_free(&resp.body);
    jbyteArray result = (*env)->NewByteArray(env, text ? (jsize)len : 0);
    if (text) (*env)->SetByteArrayRegion(env, result, 0, (jsize)len, (const jbyte *)text);
    free(text);
    (*env)->ReleaseStringUTFChars(env, jmethod, method);
    (*env)->ReleaseStringUTFChars(env, jpath, path);
    if (query) (*env)->ReleaseStringUTFChars(env, jquery, query);
    if (body) (*env)->ReleaseStringUTFChars(env, jbody, body);
    return result;
}

/* ───────────── recognising and testing dongles ───────────── */

/* What Kotlin hands over as null stays NULL. */
#define CHARS(j) ((j) ? (*env)->GetStringUTFChars(env, (j), NULL) : NULL)
#define DONE(j, c) do { if (c) (*env)->ReleaseStringUTFChars(env, (j), (c)); } while (0)

static jbyteArray bytes_of(JNIEnv *env, const char *text)
{
    jsize n = text ? (jsize)strlen(text) : 0;
    jbyteArray a = (*env)->NewByteArray(env, n);
    if (a && n) (*env)->SetByteArrayRegion(env, a, 0, n, (const jbyte *)text);
    return a;
}

/* "<score>\n<what to call it>" */
JNIEXPORT jbyteArray JNICALL Java_com_au12_glovebox_canary_CanaryNative_dongleLikely(JNIEnv *env, jclass cls, jstring jknown, jstring jname, jstring jservices)
{
    (void)cls;
    const char *known = CHARS(jknown), *name = CHARS(jname), *services = CHARS(jservices);
    char label[80], out[96];
    int score = cn_dongle_likely(known, name, services, label, sizeof(label));
    snprintf(out, sizeof(out), "%d\n%s", score, label);
    DONE(jknown, known); DONE(jname, name); DONE(jservices, services);
    return bytes_of(env, out);
}

JNIEXPORT jbyteArray JNICALL Java_com_au12_glovebox_canary_CanaryNative_donglePick(JNIEnv *env, jclass cls, jstring jknown, jstring jname, jstring jservices)
{
    (void)cls;
    const char *known = CHARS(jknown), *name = CHARS(jname), *services = CHARS(jservices);
    char *r = cn_dongle_pick(known, name, services);
    jbyteArray a = bytes_of(env, r);
    free(r);
    DONE(jknown, known); DONE(jname, name); DONE(jservices, services);
    return a;
}

typedef struct {
    host_t h; /* only its virtual machine, transport and the two pipe methods */
    cn_dongle_test *t;
} test_t;
#define TEST(h) ((test_t *)(intptr_t)(h))

static int t_write(void *ctx, const char *data, int n) { test_t *t = ctx; return pipe_write(&t->h, t->h.transport, t->h.m_write, data, n); }
static int t_read(void *ctx, char *buf, int cap, int ms) { test_t *t = ctx; return pipe_read(&t->h, t->h.transport, t->h.m_read, buf, cap, ms); }

JNIEXPORT jlong JNICALL Java_com_au12_glovebox_canary_CanaryNative_testNew(JNIEnv *env, jclass cls, jobject pipe, jstring jconn, jstring japp, jboolean car)
{
    (void)cls;
    test_t *t = calloc(1, sizeof(*t));
    if (!t) return 0;
    (*env)->GetJavaVM(env, &t->h.vm);
    jclass pc = (*env)->GetObjectClass(env, pipe);
    t->h.m_write = (*env)->GetMethodID(env, pc, "write", "([B)I");
    t->h.m_read = (*env)->GetMethodID(env, pc, "read", "(II)[B");
    if (!t->h.m_write || !t->h.m_read) {
        free(t);
        return 0;
    }
    t->h.transport = (*env)->NewGlobalRef(env, pipe);
    const char *conn = CHARS(jconn), *app = CHARS(japp);
    cn_serial io = {t, t_write, t_read, p_mono, p_delay};
    t->t = cn_dongle_test_new(&io, conn, app, car);
    DONE(jconn, conn); DONE(japp, app);
    return (jlong)(intptr_t)t;
}

JNIEXPORT jboolean JNICALL Java_com_au12_glovebox_canary_CanaryNative_testStep(JNIEnv *env, jclass cls, jlong hh)
{
    (void)env; (void)cls;
    return (jboolean)cn_dongle_test_step(TEST(hh)->t);
}

/* "<percent>\n<what it is doing>" */
JNIEXPORT jbyteArray JNICALL Java_com_au12_glovebox_canary_CanaryNative_testStatus(JNIEnv *env, jclass cls, jlong hh)
{
    (void)cls;
    char doing[96], out[112];
    int pc = 0;
    cn_dongle_test_status(TEST(hh)->t, doing, sizeof(doing), &pc);
    snprintf(out, sizeof(out), "%d\n%s", pc, doing);
    return bytes_of(env, out);
}

JNIEXPORT jbyteArray JNICALL Java_com_au12_glovebox_canary_CanaryNative_testReport(JNIEnv *env, jclass cls, jlong hh)
{
    (void)cls;
    char *r = cn_dongle_test_report(TEST(hh)->t);
    jbyteArray a = bytes_of(env, r);
    free(r);
    return a;
}

JNIEXPORT void JNICALL Java_com_au12_glovebox_canary_CanaryNative_testFree(JNIEnv *env, jclass cls, jlong hh)
{
    (void)cls;
    test_t *t = TEST(hh);
    if (!t) return;
    cn_dongle_test_free(t->t);
    (*env)->DeleteGlobalRef(env, t->h.transport);
    free(t);
}
