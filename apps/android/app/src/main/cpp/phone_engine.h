/* CANary's engine on a phone, for the Android app (through canary_jni.c) and the iPhone app (PhoneEngine.swift).
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * The engine is the same C code that runs on the WiCAN Pro (canary_core, copied in by tools/sync-canary.sh). Here its
 * platform is the phone: the engine's own ELM327 driver talks to the dongle through a pipe of bytes the app holds,
 * requests to the Glovebox server go through the app too, and everything it keeps lives in the app's files. The
 * read-only check in the engine runs before any request reaches the dongle.
 */
#ifndef PHONE_ENGINE_H
#define PHONE_ENGINE_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* The bytes to and from a dongle. Called from the thread that steps the engine; both may block. */
typedef struct {
    void *ctx;
    /* 0 when it went out, less when the connection is gone */
    int (*write)(void *ctx, const char *data, int n);
    /* how many came, 0 for none in time, less when the connection is gone */
    int (*read)(void *ctx, char *buf, int cap, int timeout_ms);
} pe_pipe;

typedef struct {
    const char *method, *url;
    const char *key;   /* for x-api-key; NULL or "" for none */
    const char *type;  /* content type; NULL for none */
    const void *body;
    size_t body_len;
    int timeout_ms;
} pe_request;

typedef struct {
    int status;           /* 0: no answer */
    char *body;           /* malloc'd; the engine frees it */
    size_t body_len;
    int64_t server_time;  /* the answer's Date, unix seconds; 0 when it has none */
    char location[256];
} pe_reply;

typedef struct {
    pe_pipe pipe;
    /* asks the server and waits for the answer; called from the thread that runs pe_sync */
    void (*http)(void *ctx, const pe_request *req, pe_reply *out);
} pe_phone;

typedef struct phone_engine phone_engine;

/* dir: where it keeps everything; profiles: a folder with the vehicle profiles and their index.json. NULL when it doesn't start. */
phone_engine *pe_create(const char *dir, const char *profiles, const char *device_id, const char *board, const pe_phone *phone);
void pe_destroy(phone_engine *e);

/* One round with the car; blocks for a few hundred milliseconds, for up to 20 seconds while it looks for a new car's bus. */
void pe_step(phone_engine *e);
/* One round of uploads. */
void pe_sync(phone_engine *e);
/* The phone left the car: finishes the drive now rather than waiting for the engine to notice. */
void pe_end_drive(phone_engine *e, const char *reason);

enum {
    PE_GONE,      /* the dongle's connection ended */
    PE_CONNECTED, /* a new connection */
    PE_SHARED,    /* the app's own requests went through the dongle: its set-up is not what the engine left */
    PE_RELEASE,   /* the app is about to use the dongle itself */
    PE_WAKE,      /* look for the car now */
    PE_ODOMETER,  /* read the odometer now */
};
void pe_dongle(phone_engine *e, int what);

/* What this phone is called: on every drive it records, and in the check-ins. */
void pe_phone_name(phone_engine *e, const char *name);
/* The VIN of the car the dongle is in, "" when it hasn't said one. False while that may be another car than before:
 * the dongle was away and the car hasn't said its VIN yet. */
bool pe_vin(phone_engine *e, char *vin, size_t cap);

/* Asks the dongle who it is, once per connection: true when it answers as an ELM327, `id` is what it says. */
bool pe_dongle_start(phone_engine *e, char *id, size_t cap);

typedef struct {
    int state;          /* 3 running, 4 ignition on, 5 off, others: not known yet */
    bool driving;       /* a drive is being recorded */
    double rpm;         /* NaN when not known, as the others */
    double odometer_km;
    int64_t odometer_at; /* unix seconds */
    bool reads_odometer; /* this car gives one */
    double voltage;
    double distance_km; /* of this drive */
    double ms;          /* what one request takes */
} pe_now;
void pe_get_now(phone_engine *e, pe_now *out);
/* The supply voltage as the dongle measures it: no traffic on the car's bus. NaN when it doesn't. */
double pe_voltage(phone_engine *e);

/* The engine's own HTTP API, the one the WiCAN Pro's pages use. The answer is malloc'd. */
char *pe_api(phone_engine *e, const char *method, const char *path, const char *query, const char *body, size_t body_len, int *status, size_t *len);

/* 0 something else to 3 a known dongle, by the list `known` (dongles/known.json), and what to call it. */
int pe_dongle_likely(const char *known, const char *name, const char *services, char *label, size_t cap);
/* JSON: which characteristics to talk to it through, best first. malloc'd. */
char *pe_dongle_pick(const char *known, const char *name, const char *services);

/* "Test an OBD dongle". */
typedef struct pe_test pe_test;
pe_test *pe_test_new(const pe_pipe *pipe, const char *connection, const char *app, bool car);
bool pe_test_step(pe_test *t); /* false when it is done */
int pe_test_status(pe_test *t, char *doing, size_t cap); /* percent */
char *pe_test_report(pe_test *t); /* JSON, malloc'd */
void pe_test_free(pe_test *t);

#ifdef __cplusplus
}
#endif
#endif
