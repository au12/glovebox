/* CANary's engine (phone_engine.h) for the Android app's Kotlin (CanaryNative.kt).
 * SPDX-License-Identifier: GPL-3.0-or-later */
#include <jni.h>

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <android/log.h>

#include "phone_engine.h"

#define TAG "CANary"

typedef struct {
    JavaVM *vm;
    jobject transport; /* global ref to a com.au12.glovebox.canary.CanaryTransport, or a DonglePipe for a test */
    jmethodID m_write, m_read, m_http;
    jfieldID f_status, f_body, f_date, f_location;
    phone_engine *engine;
    pe_test *test;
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

/* The pipe to the dongle. The same two methods serve the engine and the dongle test. */
static int pipe_write(void *ctx, const char *data, int n)
{
    host_t *h = ctx;
    int att;
    JNIEnv *env = env_of(h, &att);
    if (!env) return -1;
    jbyteArray a = (*env)->NewByteArray(env, n);
    int rc = -1;
    if (a) {
        (*env)->SetByteArrayRegion(env, a, 0, n, (const jbyte *)data);
        rc = (*env)->CallIntMethod(env, h->transport, h->m_write, a);
        if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); rc = -1; }
        (*env)->DeleteLocalRef(env, a);
    }
    env_done(h, att);
    return rc;
}

/* Kotlin gives what came, an empty array for nothing in time, null once the connection is gone. */
static int pipe_read(void *ctx, char *buf, int cap, int timeout_ms)
{
    host_t *h = ctx;
    int att;
    JNIEnv *env = env_of(h, &att);
    if (!env) return -1;
    jbyteArray a = (*env)->CallObjectMethod(env, h->transport, h->m_read, (jint)cap, (jint)timeout_ms);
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

static void ask_server(void *ctx, const pe_request *req, pe_reply *resp)
{
    host_t *h = ctx;
    int att;
    JNIEnv *env = env_of(h, &att);
    if (!env) return;
    jstring method = (*env)->NewStringUTF(env, req->method);
    jstring url = (*env)->NewStringUTF(env, req->url);
    jstring key = req->key && req->key[0] ? (*env)->NewStringUTF(env, req->key) : NULL;
    jstring ctype = req->type ? (*env)->NewStringUTF(env, req->type) : NULL;
    jbyteArray body = NULL;
    if (req->body && req->body_len) {
        body = (*env)->NewByteArray(env, (jsize)req->body_len);
        (*env)->SetByteArrayRegion(env, body, 0, (jsize)req->body_len, (const jbyte *)req->body);
    }
    jobject r = (*env)->CallObjectMethod(env, h->transport, h->m_http, method, url, key, ctype, body, (jint)req->timeout_ms);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
    } else if (r) {
        resp->status = (*env)->GetIntField(env, r, h->f_status);
        resp->server_time = (*env)->GetLongField(env, r, h->f_date);
        jstring loc = (*env)->GetObjectField(env, r, h->f_location);
        if (loc) {
            const char *s = (*env)->GetStringUTFChars(env, loc, NULL);
            snprintf(resp->location, sizeof(resp->location), "%s", s);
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
        (*env)->DeleteLocalRef(env, r);
    }
    (*env)->DeleteLocalRef(env, method);
    (*env)->DeleteLocalRef(env, url);
    if (key) (*env)->DeleteLocalRef(env, key);
    if (ctype) (*env)->DeleteLocalRef(env, ctype);
    if (body) (*env)->DeleteLocalRef(env, body);
    env_done(h, att);
}

#define HOST(h) ((host_t *)(intptr_t)(h))
/* What Kotlin hands over as null stays NULL. */
#define CHARS(j) ((j) ? (*env)->GetStringUTFChars(env, (j), NULL) : NULL)
#define DONE(j, c) do { if (c) (*env)->ReleaseStringUTFChars(env, (j), (c)); } while (0)

static jbyteArray bytes_of(JNIEnv *env, const char *text, size_t n)
{
    jbyteArray a = (*env)->NewByteArray(env, (jsize)n);
    if (a && n) (*env)->SetByteArrayRegion(env, a, 0, (jsize)n, (const jbyte *)text);
    return a;
}
static jbyteArray text_of(JNIEnv *env, const char *text) { return bytes_of(env, text ? text : "", text ? strlen(text) : 0); }

static host_t *host_new(JNIEnv *env, jobject transport)
{
    host_t *h = calloc(1, sizeof(*h));
    if (!h) return NULL;
    (*env)->GetJavaVM(env, &h->vm);
    jclass tc = (*env)->GetObjectClass(env, transport);
    h->m_write = (*env)->GetMethodID(env, tc, "write", "([B)I");
    h->m_read = (*env)->GetMethodID(env, tc, "read", "(II)[B");
    if (!h->m_write || !h->m_read) {
        free(h);
        return NULL;
    }
    h->transport = (*env)->NewGlobalRef(env, transport);
    return h;
}

static void host_free(JNIEnv *env, host_t *h)
{
    (*env)->DeleteGlobalRef(env, h->transport);
    free(h);
}

JNIEXPORT jlong JNICALL Java_com_au12_glovebox_canary_CanaryNative_create(JNIEnv *env, jclass cls, jstring jdir, jstring jprofiles,
                                                                          jstring jdevice, jobject transport)
{
    (void)cls;
    host_t *h = host_new(env, transport);
    if (!h) return 0;
    h->m_http = (*env)->GetMethodID(env, (*env)->GetObjectClass(env, transport), "http",
                                    "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[BI)Lcom/au12/glovebox/canary/HttpResult;");
    jclass hc = (*env)->FindClass(env, "com/au12/glovebox/canary/HttpResult");
    if (!h->m_http || !hc) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "transport class does not match the native side");
        host_free(env, h);
        return 0;
    }
    h->f_status = (*env)->GetFieldID(env, hc, "status", "I");
    h->f_body = (*env)->GetFieldID(env, hc, "body", "[B");
    h->f_date = (*env)->GetFieldID(env, hc, "serverTime", "J");
    h->f_location = (*env)->GetFieldID(env, hc, "location", "Ljava/lang/String;");

    const pe_phone phone = {{h, pipe_write, pipe_read}, ask_server};
    const char *dir = CHARS(jdir), *profiles = CHARS(jprofiles), *device = CHARS(jdevice);
    h->engine = pe_create(dir, profiles, device, "Glovebox app (OBD dongle)", &phone);
    DONE(jdir, dir); DONE(jprofiles, profiles); DONE(jdevice, device);
    if (!h->engine) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "engine did not start");
        host_free(env, h);
        return 0;
    }
    return (jlong)(intptr_t)h;
}

JNIEXPORT void JNICALL Java_com_au12_glovebox_canary_CanaryNative_destroy(JNIEnv *env, jclass cls, jlong hh)
{
    (void)cls;
    if (!hh) return;
    pe_destroy(HOST(hh)->engine);
    host_free(env, HOST(hh));
}

JNIEXPORT void JNICALL Java_com_au12_glovebox_canary_CanaryNative_vehicleStep(JNIEnv *env, jclass cls, jlong hh)
{
    (void)env; (void)cls;
    pe_step(HOST(hh)->engine);
}

/* One of phone_engine.h's PE_ values. */
JNIEXPORT void JNICALL Java_com_au12_glovebox_canary_CanaryNative_dongle(JNIEnv *env, jclass cls, jlong hh, jint what)
{
    (void)env; (void)cls;
    pe_dongle(HOST(hh)->engine, what);
}

/* {state, driving, rpm, odometer km, when (unix), it can be read, voltage, km driven, ms per request}; NaN = not known */
JNIEXPORT jdoubleArray JNICALL Java_com_au12_glovebox_canary_CanaryNative_now(JNIEnv *env, jclass cls, jlong hh)
{
    (void)cls;
    pe_now n;
    pe_get_now(HOST(hh)->engine, &n);
    const jdouble v[9] = {n.state, n.driving, n.rpm, n.odometer_km, (double)n.odometer_at, n.reads_odometer, n.voltage, n.distance_km, n.ms};
    jdoubleArray a = (*env)->NewDoubleArray(env, 9);
    if (a) (*env)->SetDoubleArrayRegion(env, a, 0, 9, v);
    return a;
}

JNIEXPORT void JNICALL Java_com_au12_glovebox_canary_CanaryNative_phoneName(JNIEnv *env, jclass cls, jlong hh, jstring jname)
{
    (void)cls;
    const char *name = CHARS(jname);
    pe_phone_name(HOST(hh)->engine, name);
    DONE(jname, name);
}

/* The VIN, "?" while it may be another car than before, "" when the car says none. */
JNIEXPORT jbyteArray JNICALL Java_com_au12_glovebox_canary_CanaryNative_vin(JNIEnv *env, jclass cls, jlong hh)
{
    (void)cls;
    char vin[24];
    bool sure = pe_vin(HOST(hh)->engine, vin, sizeof(vin));
    return text_of(env, sure ? vin : "?");
}

JNIEXPORT void JNICALL Java_com_au12_glovebox_canary_CanaryNative_syncStep(JNIEnv *env, jclass cls, jlong hh)
{
    (void)env; (void)cls;
    pe_sync(HOST(hh)->engine);
}

JNIEXPORT void JNICALL Java_com_au12_glovebox_canary_CanaryNative_endDrive(JNIEnv *env, jclass cls, jlong hh, jstring jreason)
{
    (void)cls;
    const char *reason = CHARS(jreason);
    pe_end_drive(HOST(hh)->engine, reason);
    DONE(jreason, reason);
}

/* Returns "<status>\n<body>" as bytes. */
JNIEXPORT jbyteArray JNICALL Java_com_au12_glovebox_canary_CanaryNative_api(JNIEnv *env, jclass cls, jlong hh, jstring jmethod,
                                                                        jstring jpath, jstring jquery, jstring jbody)
{
    (void)cls;
    const char *method = CHARS(jmethod), *path = CHARS(jpath), *query = CHARS(jquery), *body = CHARS(jbody);
    int status = 500;
    size_t len = 0;
    char *text = pe_api(HOST(hh)->engine, method, path, query, body, body ? strlen(body) : 0, &status, &len);
    char head[24];
    int n = snprintf(head, sizeof(head), "%d\n", status);
    jbyteArray result = (*env)->NewByteArray(env, (jsize)((size_t)n + len));
    if (result) {
        (*env)->SetByteArrayRegion(env, result, 0, n, (const jbyte *)head);
        if (len) (*env)->SetByteArrayRegion(env, result, n, (jsize)len, (const jbyte *)text);
    }
    free(text);
    DONE(jmethod, method); DONE(jpath, path); DONE(jquery, query); DONE(jbody, body);
    return result;
}

/* ───────────── recognising and testing dongles ───────────── */

/* "<score>\n<what to call it>" */
JNIEXPORT jbyteArray JNICALL Java_com_au12_glovebox_canary_CanaryNative_dongleLikely(JNIEnv *env, jclass cls, jstring jknown, jstring jname, jstring jservices)
{
    (void)cls;
    const char *known = CHARS(jknown), *name = CHARS(jname), *services = CHARS(jservices);
    char label[80], out[96];
    int score = pe_dongle_likely(known, name, services, label, sizeof(label));
    snprintf(out, sizeof(out), "%d\n%s", score, label);
    DONE(jknown, known); DONE(jname, name); DONE(jservices, services);
    return text_of(env, out);
}

JNIEXPORT jbyteArray JNICALL Java_com_au12_glovebox_canary_CanaryNative_donglePick(JNIEnv *env, jclass cls, jstring jknown, jstring jname, jstring jservices)
{
    (void)cls;
    const char *known = CHARS(jknown), *name = CHARS(jname), *services = CHARS(jservices);
    char *r = pe_dongle_pick(known, name, services);
    jbyteArray a = text_of(env, r);
    free(r);
    DONE(jknown, known); DONE(jname, name); DONE(jservices, services);
    return a;
}

JNIEXPORT jlong JNICALL Java_com_au12_glovebox_canary_CanaryNative_testNew(JNIEnv *env, jclass cls, jobject pipe, jstring jconn, jstring japp, jboolean car)
{
    (void)cls;
    host_t *h = host_new(env, pipe);
    if (!h) return 0;
    const pe_pipe io = {h, pipe_write, pipe_read};
    const char *conn = CHARS(jconn), *app = CHARS(japp);
    h->test = pe_test_new(&io, conn, app, car);
    DONE(jconn, conn); DONE(japp, app);
    if (!h->test) {
        host_free(env, h);
        return 0;
    }
    return (jlong)(intptr_t)h;
}

JNIEXPORT jboolean JNICALL Java_com_au12_glovebox_canary_CanaryNative_testStep(JNIEnv *env, jclass cls, jlong hh)
{
    (void)env; (void)cls;
    return (jboolean)pe_test_step(HOST(hh)->test);
}

/* "<percent>\n<what it is doing>" */
JNIEXPORT jbyteArray JNICALL Java_com_au12_glovebox_canary_CanaryNative_testStatus(JNIEnv *env, jclass cls, jlong hh)
{
    (void)cls;
    char doing[96], out[112];
    int pc = pe_test_status(HOST(hh)->test, doing, sizeof(doing));
    snprintf(out, sizeof(out), "%d\n%s", pc, doing);
    return text_of(env, out);
}

JNIEXPORT jbyteArray JNICALL Java_com_au12_glovebox_canary_CanaryNative_testReport(JNIEnv *env, jclass cls, jlong hh)
{
    (void)cls;
    char *r = pe_test_report(HOST(hh)->test);
    jbyteArray a = text_of(env, r);
    free(r);
    return a;
}

JNIEXPORT void JNICALL Java_com_au12_glovebox_canary_CanaryNative_testFree(JNIEnv *env, jclass cls, jlong hh)
{
    (void)cls;
    if (!hh) return;
    pe_test_free(HOST(hh)->test);
    host_free(env, HOST(hh));
}
