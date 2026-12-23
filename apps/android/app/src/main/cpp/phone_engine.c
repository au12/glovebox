/* See phone_engine.h.
 * SPDX-License-Identifier: GPL-3.0-or-later */
#include "phone_engine.h"

#include <math.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/statvfs.h>
#include <time.h>
#include <unistd.h>

#include "canary/core.h"

struct phone_engine {
    pe_phone phone;
    pthread_mutex_t lock;
    char data_dir[400];
    char kv_dir[420];
    char profiles_dir[420];
    cn_engine *engine;
    cn_elm elm;
    volatile bool linked; /* the dongle is connected */
    int64_t gone_ms;      /* when its last connection ended; 0: there was none yet */
};
typedef phone_engine host_t;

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

static int s_write(void *ctx, const char *data, int n)
{
    host_t *h = ctx;
    return h->linked ? h->phone.pipe.write(h->phone.pipe.ctx, data, n) : -1;
}
static int s_read(void *ctx, char *buf, int cap, int timeout_ms)
{
    host_t *h = ctx;
    return h->linked ? h->phone.pipe.read(h->phone.pipe.ctx, buf, cap, timeout_ms) : -1;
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
    pe_request q = {req->method, req->url, req->api_key, req->content_type, req->body, req->body_len, req->timeout_ms};
    pe_reply r = {0};
    h->phone.http(h->phone.pipe.ctx, &q, &r);
    resp->status = r.status;
    resp->server_time = r.server_time;
    cn_strlcpy(resp->location, r.location, sizeof(resp->location));
    resp->body = r.body;
    resp->body_len = r.body_len;
    return r.status > 0 ? 0 : -1;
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

phone_engine *pe_create(const char *dir, const char *profiles, const char *device_id, const char *board, const pe_phone *phone)
{
    host_t *h = calloc(1, sizeof(*h));
    if (!h) return NULL;
    h->phone = *phone;
    pthread_mutexattr_t at;
    pthread_mutexattr_init(&at);
    pthread_mutexattr_settype(&at, PTHREAD_MUTEX_RECURSIVE);
    pthread_mutex_init(&h->lock, &at);
    pthread_mutexattr_destroy(&at);
    cn_strlcpy(h->data_dir, dir, sizeof(h->data_dir));
    cn_strlcpy(h->profiles_dir, profiles, sizeof(h->profiles_dir));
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
    h->engine = cn_engine_create(&pf, profile_loader, h, device_id, board);
    if (!h->engine) {
        pthread_mutex_destroy(&h->lock);
        free(h);
        return NULL;
    }
    /* no Bluetooth link on the phone: no pairing code, so none goes to Glovebox in check-ins */
    h->engine->link_code[0] = 0;
    /* The engine only sends when it is told it is online. Whether the phone is, a request finds out. */
    h->engine->net.connected = true;
    cn_strlcpy(h->engine->net.ssid, "this phone", sizeof(h->engine->net.ssid));
    return h;
}

void pe_destroy(phone_engine *h)
{
    if (!h) return;
    cn_engine_destroy(h->engine);
    pthread_mutex_destroy(&h->lock);
    free(h);
}

void pe_step(phone_engine *h) { cn_vehicle_step(h->engine); }
void pe_sync(phone_engine *h) { cn_sync_step(h->engine); }

void pe_end_drive(phone_engine *h, const char *reason)
{
    p_lock(h);
    if (h->engine->trip.active) cn_trip_end(h->engine, reason);
    p_unlock(h);
}

void pe_dongle(phone_engine *h, int what)
{
    switch (what) {
    case PE_GONE:
        if (h->linked) h->gone_ms = p_mono(h);
        h->linked = false;
        break;
    case PE_CONNECTED:
        /* A dongle goes from car to car. After more than a short drop its car says its VIN again before anything is that car's. */
        if (!h->linked && (!h->gone_ms || p_mono(h) - h->gone_ms > 60000)) cn_engine_unplugged(h->engine);
        cn_elm_connected(&h->elm);
        h->linked = true;
        break;
    case PE_SHARED: cn_elm_forget_setup(&h->elm); break;
    case PE_RELEASE: if (h->linked) cn_elm_release(&h->elm); break;
    case PE_WAKE: cn_engine_wake(h->engine); break;
    case PE_ODOMETER: cn_engine_want_odometer(h->engine); break;
    default: break;
    }
}

void pe_phone_name(phone_engine *h, const char *name) { cn_seat_local(h->engine, name); }

bool pe_vin(phone_engine *h, char *vin, size_t cap)
{
    p_lock(h);
    cn_strlcpy(vin, cn_car_vin(h->engine), cap);
    bool unsure = cn_car_unsure(h->engine);
    p_unlock(h);
    return !unsure;
}

bool pe_dongle_start(phone_engine *h, char *id, size_t cap)
{
    bool ok = h->linked && cn_elm_start(&h->elm) == 0;
    cn_strlcpy(id, ok ? h->elm.id : "", cap);
    return ok;
}

void pe_get_now(phone_engine *h, pe_now *out)
{
    cn_now n;
    cn_engine_now(h->engine, &n);
    *out = (pe_now){n.state, n.driving, n.rpm, n.odo_km, n.odo_wall, n.has_odo, n.vbat, n.distance_km, h->elm.paced ? h->elm.ms : NAN};
}

double pe_voltage(phone_engine *h) { return h->linked ? (double)cn_elm_voltage(&h->elm, 0) : NAN; }

char *pe_api(phone_engine *h, const char *method, const char *path, const char *query, const char *body, size_t body_len, int *status, size_t *len)
{
    cn_api_req req = {.method = method, .path = path, .query = query, .body = body, .body_len = body ? body_len : 0, .phone_app = true};
    cn_api_resp resp;
    memset(&resp, 0, sizeof(resp));
    cn_buf_init(&resp.body);
    bool handled = cn_api_handle(h->engine, &req, &resp);
    *status = handled ? resp.status : 404;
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
        if (buf) cn_buf_put(&resp.body, at, got);
        free(buf);
    }
    *len = resp.body.len;
    char *text = cn_buf_take(&resp.body);
    cn_buf_free(&resp.body);
    if (!text) *len = 0;
    return text;
}

int pe_dongle_likely(const char *known, const char *name, const char *services, char *label, size_t cap) { return cn_dongle_likely(known, name, services, label, cap); }
char *pe_dongle_pick(const char *known, const char *name, const char *services) { return cn_dongle_pick(known, name, services); }

struct pe_test {
    pe_pipe pipe;
    cn_dongle_test *t;
};
static int t_write(void *ctx, const char *data, int n) { pe_test *t = ctx; return t->pipe.write(t->pipe.ctx, data, n); }
static int t_read(void *ctx, char *buf, int cap, int ms) { pe_test *t = ctx; return t->pipe.read(t->pipe.ctx, buf, cap, ms); }

pe_test *pe_test_new(const pe_pipe *pipe, const char *connection, const char *app, bool car)
{
    pe_test *t = calloc(1, sizeof(*t));
    if (!t) return NULL;
    t->pipe = *pipe;
    cn_serial io = {t, t_write, t_read, p_mono, p_delay};
    t->t = cn_dongle_test_new(&io, connection, app, car);
    if (!t->t) {
        free(t);
        return NULL;
    }
    return t;
}
bool pe_test_step(pe_test *t) { return cn_dongle_test_step(t->t); }
int pe_test_status(pe_test *t, char *doing, size_t cap)
{
    int pc = 0;
    cn_dongle_test_status(t->t, doing, cap, &pc);
    return pc;
}
char *pe_test_report(pe_test *t) { return cn_dongle_test_report(t->t); }
void pe_test_free(pe_test *t)
{
    if (!t) return;
    cn_dongle_test_free(t->t);
    free(t);
}
