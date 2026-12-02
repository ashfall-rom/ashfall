/*
 * AshFall RP5 input: native M:N screen button & stick touch mapper.
 *
 * Maps any physical button, combo, D-pad direction, analog trigger (L2/R2) or
 * analog stick from the internal MCU pad and/or connected external gamepads
 * onto an MT-B virtual touchscreen ("AshFall Touch Mapper", INPUT_PROP_DIRECT,
 * 0..10000 normalized X/Y, up to 10 simultaneous ABS_MT_SLOT touches).
 *
 * Kept free of file descriptors so host unit tests can drive every binding,
 * combo, turbo, swipe, stick-pad, camera-swipe, consumption and capture path
 * with a fake sink.
 *
 * SPDX-License-Identifier: Apache-2.0
 */
#ifndef ASHFALL_TOUCHMAP_H
#define ASHFALL_TOUCHMAP_H

#include "fusion.h"
#include "session.h"
#include "uinput_dev.h"

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define TOUCHMAP_NAME "AshFall Touch Mapper"
#define TOUCHMAP_VID 0x2020
#define TOUCHMAP_PID 0x3004

#define TOUCHMAP_COORD_MAX 10000
#define TOUCHMAP_MAX_SLOTS 10
#define TOUCHMAP_MAX_BINDINGS 128
#define TOUCHMAP_MAX_STICKS 4
#define TOUCHMAP_MAX_COMBO 4
#define TOUCHMAP_MAX_SOURCES (1 + FUSION_MAX_PADS)

#define TOUCHMAP_TICK_MS 8 /* 125 Hz for camera swipe, macro swipe & turbo */
#define TOUCHMAP_DEFAULT_THRESH 128
#define TOUCHMAP_DEFAULT_TURBO_MS 100
#define TOUCHMAP_DEFAULT_SWIPE_MS 150
#define TOUCHMAP_CAM_MAX_PX_S 7500.0 /* normalized coords/s at sensitivity 100 */

enum touchmap_btn_mode {
    TMAP_MODE_HOLD = 0,
    TMAP_MODE_TURBO,
    TMAP_MODE_SWIPE,
};

enum touchmap_stick_mode {
    TMAP_STICK_PAD = 0,
    TMAP_STICK_CAMERA,
};

struct touchmap_binding {
    int widget_id;
    enum touchmap_btn_mode mode;
    int x, y;
    int x2, y2;
    int radius;
    int param_ms;
    bool passthrough;
    int trigger_thresh;
    uint16_t keys[TOUCHMAP_MAX_COMBO];
    int key_count;
};

struct touchmap_stick {
    int stick_id; /* 0 = left stick, 1 = right stick */
    enum touchmap_stick_mode mode;
    int cx, cy;
    int radius;
    int deadzone_pct;
    int sensitivity;
    bool passthrough;
};

struct touchmap_profile {
    struct touchmap_binding bindings[TOUCHMAP_MAX_BINDINGS];
    int binding_count;
    struct touchmap_stick sticks[TOUCHMAP_MAX_STICKS];
    int stick_count;
};

enum touchmap_owner_kind {
    TMAP_OWNER_NONE = 0,
    TMAP_OWNER_WIDGET,
    TMAP_OWNER_BINDING,
    TMAP_OWNER_STICK,
};

struct touchmap_slot {
    bool active;
    int tracking_id;
    int x, y;
    enum touchmap_owner_kind owner_kind;
    int owner_id;
};

struct touchmap_binding_rt {
    bool triggered;
    bool turbo_down;
    int64_t next_ms;
    bool swipe_active;
    int64_t swipe_start_ms;
    int swipe_slot;
};

struct touchmap_stick_rt {
    int slot;
    bool anchored; /* true once initial (cx, cy) touchdown SYN has fired */
    double cam_x, cam_y;
    int64_t last_tick_ms;
    bool recenter_pending;
};

struct touchmap_source {
    uint32_t keys[FUSION_KEY_WORDS];
    int l2, r2;
    int lx, ly, rx, ry;
    int hat_x, hat_y;
};

struct touchmap_state {
    struct touchmap_profile staged;
    struct touchmap_profile active;
    bool enabled;

    struct touchmap_slot slots[TOUCHMAP_MAX_SLOTS];
    int current_slot;
    int active_count;
    bool btn_touch_down;
    uint16_t next_tracking_id;
    bool dirty_syn;

    struct touchmap_binding_rt rt_b[TOUCHMAP_MAX_BINDINGS];
    struct touchmap_stick_rt rt_s[TOUCHMAP_MAX_STICKS];
    struct touchmap_source sources[TOUCHMAP_MAX_SOURCES];

    /* Edge-tracking state for TMAP CAPTURE notifications. */
    uint32_t cap_keys[FUSION_KEY_WORDS];
    bool cap_stick_deflected[2];
};

/* Device capabilities for uinput_dev_create(). */
extern const uint16_t touchmap_keys[];
extern const int touchmap_key_count;
extern const uint16_t touchmap_axes[];
extern const int touchmap_axis_count;
extern const uint16_t touchmap_props[];
extern const int touchmap_prop_count;

void touchmap_uinput_spec(struct uinput_dev_spec *spec);
bool touchmap_is_self(uint16_t vendor, uint16_t product, const char *name);

void touchmap_init(struct touchmap_state *ts);

/* Staging & commit protocol (used by control.c). */
void touchmap_stage_clear(struct touchmap_state *ts);
bool touchmap_stage_add(struct touchmap_state *ts,
                        const struct touchmap_binding *b, char *err,
                        size_t errlen);
bool touchmap_stage_stick(struct touchmap_state *ts,
                          const struct touchmap_stick *s, char *err,
                          size_t errlen);
void touchmap_commit(struct touchmap_state *ts, session_emit_fn emit,
                     void *ctx);
void touchmap_off(struct touchmap_state *ts, session_emit_fn emit, void *ctx);

/* True when there is at least one active button or stick binding. */
bool touchmap_active(const struct touchmap_state *ts);

/* Release all active touch slots cleanly (GRAB / capture / shutdown / off). */
void touchmap_release_all(struct touchmap_state *ts, session_emit_fn emit,
                          void *ctx);

/* Feed physical inputs from MCU (source 0) or external pad (pad_slot 0..7). */
void touchmap_mcu_frame(struct touchmap_state *ts, uint16_t mcu_keys,
                        const uint16_t *mcu_keymap, int mcu_home_bit,
                        int mcu_back_bit, const int axes[8], int64_t now_ms,
                        session_emit_fn emit, void *ctx);

void touchmap_pad_key(struct touchmap_state *ts, int pad_slot, uint16_t code,
                      int value, int64_t now_ms, session_emit_fn emit,
                      void *ctx);
void touchmap_pad_abs(struct touchmap_state *ts, int pad_slot, int axis_slot,
                      int scaled_value, int64_t now_ms, session_emit_fn emit,
                      void *ctx);
void touchmap_pad_clear(struct touchmap_state *ts, int pad_slot, int64_t now_ms,
                        session_emit_fn emit, void *ctx);

/* Periodic tick for turbo, swipe macros, and camera swipe. */
void touchmap_tick(struct touchmap_state *ts, int64_t now_ms,
                   session_emit_fn emit, void *ctx);

/* Milliseconds until next animation tick, or -1 if idle. */
int touchmap_timeout_ms(const struct touchmap_state *ts, int64_t now_ms);

/* Consumption queries: true when underlying gamepad event must be suppressed. */
bool touchmap_consumes_key(const struct touchmap_state *ts, uint16_t code);
bool touchmap_consumes_axis(const struct touchmap_state *ts, int axis_slot);

/* Mask consumed MCU bits and axes before forwarding to gamepad uinput/fusion. */
void touchmap_mask_mcu(const struct touchmap_state *ts, uint16_t *keys,
                       int axes[8]);

/* Parse helpers for control.c. */
bool touchmap_parse_btn_mode(const char *text, enum touchmap_btn_mode *out);
bool touchmap_parse_stick_mode(const char *text, enum touchmap_stick_mode *out);
const char *touchmap_key_name(uint16_t code);

/* Format TMAP STATUS line. */
void touchmap_status_format(const struct touchmap_state *ts, bool dev_open,
                            char *buf, size_t len);

/* Capture-edge callback: invoked for each newly pressed/released key or
 * newly deflected (>50%) stick across MCU and external pads. */
typedef void (*touchmap_capture_key_fn)(void *ctx, uint16_t code, int value,
                                        const char *name);
typedef void (*touchmap_capture_stick_fn)(void *ctx, int stick_id);

void touchmap_capture_poll(struct touchmap_state *ts,
                           touchmap_capture_key_fn on_key,
                           touchmap_capture_stick_fn on_stick, void *ctx);
void touchmap_capture_reset(struct touchmap_state *ts);

#endif /* ASHFALL_TOUCHMAP_H */
