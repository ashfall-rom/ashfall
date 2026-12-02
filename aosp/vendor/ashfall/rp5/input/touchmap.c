/*
 * AshFall RP5 input: native M:N screen button & stick touch mapper.
 *
 * SPDX-License-Identifier: Apache-2.0
 */
#include "touchmap.h"

#include <linux/input.h>
#include <math.h>
#include <stdio.h>
#include <string.h>

const uint16_t touchmap_keys[] = {BTN_TOUCH};
const int touchmap_key_count =
    (int)(sizeof(touchmap_keys) / sizeof(touchmap_keys[0]));

const uint16_t touchmap_axes[] = {
    ABS_MT_SLOT,
    ABS_MT_TRACKING_ID,
    ABS_MT_POSITION_X,
    ABS_MT_POSITION_Y,
    ABS_MT_TOUCH_MAJOR,
    ABS_MT_PRESSURE,
};
const int touchmap_axis_count =
    (int)(sizeof(touchmap_axes) / sizeof(touchmap_axes[0]));

static const struct input_absinfo touchmap_absinfo[] = {
    {.minimum = 0, .maximum = TOUCHMAP_MAX_SLOTS - 1},
    {.minimum = 0, .maximum = 65535},
    {.minimum = 0, .maximum = TOUCHMAP_COORD_MAX},
    {.minimum = 0, .maximum = TOUCHMAP_COORD_MAX},
    {.minimum = 0, .maximum = 255},
    {.minimum = 0, .maximum = 255},
};

const uint16_t touchmap_props[] = {INPUT_PROP_DIRECT};
const int touchmap_prop_count =
    (int)(sizeof(touchmap_props) / sizeof(touchmap_props[0]));

void touchmap_uinput_spec(struct uinput_dev_spec *spec)
{
    if (!spec)
        return;
    memset(spec, 0, sizeof(*spec));
    spec->name = TOUCHMAP_NAME;
    spec->bustype = BUS_USB;
    spec->vendor = TOUCHMAP_VID;
    spec->product = TOUCHMAP_PID;
    spec->version = 1;
    spec->keys = touchmap_keys;
    spec->key_count = touchmap_key_count;
    spec->axes = touchmap_axes;
    spec->axis_count = touchmap_axis_count;
    spec->absinfo = touchmap_absinfo;
    spec->props = touchmap_props;
    spec->prop_count = touchmap_prop_count;
}

bool touchmap_is_self(uint16_t vendor, uint16_t product, const char *name)
{
    if (vendor == TOUCHMAP_VID && product == TOUCHMAP_PID)
        return true;
    return name && !strcmp(name, TOUCHMAP_NAME);
}

static int clampi(int v, int lo, int hi)
{
    return v < lo ? lo : v > hi ? hi : v;
}

static void bit_set(uint32_t *words, uint16_t code, bool on)
{
    int w = code / 32;
    uint32_t mask = 1u << (code % 32);

    if (w < 0 || w >= FUSION_KEY_WORDS)
        return;
    if (on)
        words[w] |= mask;
    else
        words[w] &= ~mask;
}

static bool bit_test(const uint32_t *words, uint16_t code)
{
    int w = code / 32;

    if (w < 0 || w >= FUSION_KEY_WORDS)
        return false;
    return (words[w] & (1u << (code % 32))) != 0;
}

static void emit_ev(session_emit_fn emit, void *ctx, uint16_t type,
                    uint16_t code, int32_t value)
{
    if (emit)
        emit(ctx, type, code, value);
}

static void select_slot(struct touchmap_state *ts, int s, session_emit_fn emit,
                        void *ctx)
{
    if (ts->current_slot != s) {
        emit_ev(emit, ctx, EV_ABS, ABS_MT_SLOT, s);
        ts->current_slot = s;
        ts->dirty_syn = true;
    }
}

static void flush_syn(struct touchmap_state *ts, session_emit_fn emit,
                      void *ctx)
{
    if (!ts->dirty_syn)
        return;
    emit_ev(emit, ctx, EV_SYN, SYN_REPORT, 0);
    ts->dirty_syn = false;
}

static int find_slot(const struct touchmap_state *ts,
                     enum touchmap_owner_kind kind, int owner_id)
{
    for (int i = 0; i < TOUCHMAP_MAX_SLOTS; i++) {
        if (ts->slots[i].active && ts->slots[i].owner_kind == kind &&
            ts->slots[i].owner_id == owner_id)
            return i;
    }
    return -1;
}

static int alloc_slot(const struct touchmap_state *ts)
{
    for (int i = 0; i < TOUCHMAP_MAX_SLOTS; i++) {
        if (!ts->slots[i].active)
            return i;
    }
    return -1;
}

static int slot_down(struct touchmap_state *ts, enum touchmap_owner_kind kind,
                     int owner_id, int x, int y, session_emit_fn emit,
                     void *ctx)
{
    int existing = find_slot(ts, kind, owner_id);
    int s;
    int tid;

    if (existing >= 0)
        return existing;
    s = alloc_slot(ts);
    if (s < 0)
        return -1;

    x = clampi(x, 0, TOUCHMAP_COORD_MAX);
    y = clampi(y, 0, TOUCHMAP_COORD_MAX);
    tid = ts->next_tracking_id++;
    if (ts->next_tracking_id == 0)
        ts->next_tracking_id = 1;

    select_slot(ts, s, emit, ctx);
    emit_ev(emit, ctx, EV_ABS, ABS_MT_TRACKING_ID, tid);
    emit_ev(emit, ctx, EV_ABS, ABS_MT_POSITION_X, x);
    emit_ev(emit, ctx, EV_ABS, ABS_MT_POSITION_Y, y);
    emit_ev(emit, ctx, EV_ABS, ABS_MT_TOUCH_MAJOR, 24);
    emit_ev(emit, ctx, EV_ABS, ABS_MT_PRESSURE, 64);
    ts->slots[s].active = true;
    ts->slots[s].tracking_id = tid;
    ts->slots[s].x = x;
    ts->slots[s].y = y;
    ts->slots[s].owner_kind = kind;
    ts->slots[s].owner_id = owner_id;
    ts->active_count++;
    if (!ts->btn_touch_down) {
        emit_ev(emit, ctx, EV_KEY, BTN_TOUCH, 1);
        ts->btn_touch_down = true;
    }
    ts->dirty_syn = true;
    return s;
}

static void slot_move(struct touchmap_state *ts, int s, int x, int y,
                      session_emit_fn emit, void *ctx)
{
    if (s < 0 || s >= TOUCHMAP_MAX_SLOTS || !ts->slots[s].active)
        return;
    x = clampi(x, 0, TOUCHMAP_COORD_MAX);
    y = clampi(y, 0, TOUCHMAP_COORD_MAX);
    if (ts->slots[s].x == x && ts->slots[s].y == y)
        return;
    select_slot(ts, s, emit, ctx);
    if (ts->slots[s].x != x) {
        emit_ev(emit, ctx, EV_ABS, ABS_MT_POSITION_X, x);
        ts->slots[s].x = x;
    }
    if (ts->slots[s].y != y) {
        emit_ev(emit, ctx, EV_ABS, ABS_MT_POSITION_Y, y);
        ts->slots[s].y = y;
    }
    ts->dirty_syn = true;
}

static void slot_up(struct touchmap_state *ts, int s, session_emit_fn emit,
                    void *ctx)
{
    if (s < 0 || s >= TOUCHMAP_MAX_SLOTS || !ts->slots[s].active)
        return;
    select_slot(ts, s, emit, ctx);
    emit_ev(emit, ctx, EV_ABS, ABS_MT_TRACKING_ID, -1);
    ts->slots[s].active = false;
    ts->slots[s].tracking_id = -1;
    ts->slots[s].owner_kind = TMAP_OWNER_NONE;
    ts->slots[s].owner_id = -1;
    if (ts->active_count > 0)
        ts->active_count--;
    if (ts->active_count == 0 && ts->btn_touch_down) {
        emit_ev(emit, ctx, EV_KEY, BTN_TOUCH, 0);
        ts->btn_touch_down = false;
    }
    ts->dirty_syn = true;
}

static void reset_runtime(struct touchmap_state *ts)
{
    memset(ts->rt_b, 0, sizeof(ts->rt_b));
    for (int i = 0; i < TOUCHMAP_MAX_BINDINGS; i++)
        ts->rt_b[i].swipe_slot = -1;
    memset(ts->rt_s, 0, sizeof(ts->rt_s));
    for (int i = 0; i < TOUCHMAP_MAX_STICKS; i++)
        ts->rt_s[i].slot = -1;
}

void touchmap_init(struct touchmap_state *ts)
{
    if (!ts)
        return;
    memset(ts, 0, sizeof(*ts));
    ts->current_slot = -1;
    ts->next_tracking_id = 1;
    reset_runtime(ts);
}

void touchmap_stage_clear(struct touchmap_state *ts)
{
    if (!ts)
        return;
    memset(&ts->staged, 0, sizeof(ts->staged));
}

bool touchmap_stage_add(struct touchmap_state *ts,
                        const struct touchmap_binding *b, char *err,
                        size_t errlen)
{
    struct touchmap_binding clean;

    if (!ts || !b) {
        if (err && errlen)
            snprintf(err, errlen, "invalid binding");
        return false;
    }
    if (ts->staged.binding_count >= TOUCHMAP_MAX_BINDINGS) {
        if (err && errlen)
            snprintf(err, errlen, "too many bindings (max %d)",
                     TOUCHMAP_MAX_BINDINGS);
        return false;
    }
    if (b->widget_id < 0 || b->key_count < 1 ||
        b->key_count > TOUCHMAP_MAX_COMBO) {
        if (err && errlen)
            snprintf(err, errlen, "bad widget_id or key_count");
        return false;
    }
    if (b->x < 0 || b->x > TOUCHMAP_COORD_MAX || b->y < 0 ||
        b->y > TOUCHMAP_COORD_MAX || b->x2 < 0 || b->x2 > TOUCHMAP_COORD_MAX ||
        b->y2 < 0 || b->y2 > TOUCHMAP_COORD_MAX) {
        if (err && errlen)
            snprintf(err, errlen, "coordinates out of 0..10000");
        return false;
    }
    clean = *b;
    clean.radius = clampi(clean.radius, 0, 5000);
    if (clean.param_ms <= 0)
        clean.param_ms = (clean.mode == TMAP_MODE_SWIPE)
                             ? TOUCHMAP_DEFAULT_SWIPE_MS
                             : TOUCHMAP_DEFAULT_TURBO_MS;
    clean.param_ms = clampi(clean.param_ms, 10, 5000);
    if (clean.trigger_thresh <= 0)
        clean.trigger_thresh = TOUCHMAP_DEFAULT_THRESH;
    clean.trigger_thresh = clampi(clean.trigger_thresh, 1, 255);
    for (int i = 0; i < clean.key_count; i++) {
        if (clean.keys[i] == 0 || clean.keys[i] > KEY_MAX) {
            if (err && errlen)
                snprintf(err, errlen, "invalid key code %u", clean.keys[i]);
            return false;
        }
    }
    ts->staged.bindings[ts->staged.binding_count++] = clean;
    return true;
}

bool touchmap_stage_stick(struct touchmap_state *ts,
                          const struct touchmap_stick *s, char *err,
                          size_t errlen)
{
    struct touchmap_stick clean;

    if (!ts || !s) {
        if (err && errlen)
            snprintf(err, errlen, "invalid stick");
        return false;
    }
    if (ts->staged.stick_count >= TOUCHMAP_MAX_STICKS) {
        if (err && errlen)
            snprintf(err, errlen, "too many sticks (max %d)",
                     TOUCHMAP_MAX_STICKS);
        return false;
    }
    if (s->stick_id != 0 && s->stick_id != 1) {
        if (err && errlen)
            snprintf(err, errlen, "stick_id must be 0 or 1");
        return false;
    }
    if (s->cx < 0 || s->cx > TOUCHMAP_COORD_MAX || s->cy < 0 ||
        s->cy > TOUCHMAP_COORD_MAX) {
        if (err && errlen)
            snprintf(err, errlen, "stick center out of 0..10000");
        return false;
    }
    clean = *s;
    clean.radius = clampi(clean.radius, 100, 5000);
    clean.deadzone_pct = clampi(clean.deadzone_pct, 0, 50);
    if (clean.sensitivity <= 0)
        clean.sensitivity = 50;
    clean.sensitivity = clampi(clean.sensitivity, 1, 200);
    ts->staged.sticks[ts->staged.stick_count++] = clean;
    return true;
}

void touchmap_release_all(struct touchmap_state *ts, session_emit_fn emit,
                          void *ctx)
{
    if (!ts)
        return;
    for (int i = 0; i < TOUCHMAP_MAX_SLOTS; i++) {
        if (ts->slots[i].active)
            slot_up(ts, i, emit, ctx);
    }
    flush_syn(ts, emit, ctx);
    reset_runtime(ts);
}

void touchmap_commit(struct touchmap_state *ts, session_emit_fn emit, void *ctx)
{
    if (!ts)
        return;
    touchmap_release_all(ts, emit, ctx);
    ts->active = ts->staged;
    ts->enabled =
        (ts->active.binding_count > 0 || ts->active.stick_count > 0);
}

void touchmap_off(struct touchmap_state *ts, session_emit_fn emit, void *ctx)
{
    if (!ts)
        return;
    touchmap_release_all(ts, emit, ctx);
    touchmap_stage_clear(ts);
    memset(&ts->active, 0, sizeof(ts->active));
    ts->enabled = false;
}

bool touchmap_active(const struct touchmap_state *ts)
{
    return ts && ts->enabled &&
           (ts->active.binding_count > 0 || ts->active.stick_count > 0);
}

static bool agg_key_down(const struct touchmap_state *ts, uint16_t code,
                         int trigger_thresh)
{
    for (int i = 0; i < TOUCHMAP_MAX_SOURCES; i++) {
        const struct touchmap_source *src = &ts->sources[i];

        if (bit_test(src->keys, code))
            return true;
        if (code == BTN_TL2 && src->l2 >= trigger_thresh)
            return true;
        if (code == BTN_TR2 && src->r2 >= trigger_thresh)
            return true;
        if (code == BTN_DPAD_LEFT && src->hat_x < 0)
            return true;
        if (code == BTN_DPAD_RIGHT && src->hat_x > 0)
            return true;
        if (code == BTN_DPAD_UP && src->hat_y < 0)
            return true;
        if (code == BTN_DPAD_DOWN && src->hat_y > 0)
            return true;
    }
    return false;
}

static bool binding_triggered(const struct touchmap_state *ts,
                              const struct touchmap_binding *b)
{
    if (b->key_count <= 0)
        return false;
    for (int i = 0; i < b->key_count; i++) {
        if (!agg_key_down(ts, b->keys[i], b->trigger_thresh))
            return false;
    }
    return true;
}

static void agg_stick(const struct touchmap_state *ts, int stick_id, int *out_x,
                      int *out_y)
{
    int best_x = 0;
    int best_y = 0;
    double best_mag = -1.0;

    for (int i = 0; i < TOUCHMAP_MAX_SOURCES; i++) {
        const struct touchmap_source *src = &ts->sources[i];
        int x = stick_id == 0 ? src->lx : src->rx;
        int y = stick_id == 0 ? src->ly : src->ry;
        double mag = (double)x * x + (double)y * y;

        if (mag > best_mag) {
            best_mag = mag;
            best_x = x;
            best_y = y;
        }
    }
    *out_x = best_x;
    *out_y = best_y;
}

static void stick_pad_eval(struct touchmap_state *ts, int idx, int sx, int sy,
                           int64_t now_ms, session_emit_fn emit, void *ctx)
{
    const struct touchmap_stick *st = &ts->active.sticks[idx];
    struct touchmap_stick_rt *rt = &ts->rt_s[idx];
    double nx = clampi(sx, -32767, 32767) / 32767.0;
    double ny = clampi(sy, -32767, 32767) / 32767.0;
    double mag = hypot(nx, ny);
    double dz = st->deadzone_pct / 100.0;

    (void)now_ms;
    if (mag <= dz) {
        if (rt->slot >= 0) {
            slot_up(ts, rt->slot, emit, ctx);
            rt->slot = -1;
            rt->anchored = false;
        }
        return;
    }

    double clamped_mag = mag > 1.0 ? 1.0 : mag;
    double scaled = (clamped_mag - dz) / (1.0 - dz);
    double ux = nx / mag;
    double uy = ny / mag;
    int tx = clampi((int)llround(st->cx + ux * scaled * st->radius), 0,
                    TOUCHMAP_COORD_MAX);
    int ty = clampi((int)llround(st->cy + uy * scaled * st->radius), 0,
                    TOUCHMAP_COORD_MAX);

    if (rt->slot < 0) {
        /* Anchor down at the virtual stick center first, flush SYN, then move
         * to the deflected point so games with dynamic joysticks lock properly. */
        rt->slot = slot_down(ts, TMAP_OWNER_STICK, idx, st->cx, st->cy, emit,
                             ctx);
        if (rt->slot >= 0) {
            flush_syn(ts, emit, ctx);
            slot_move(ts, rt->slot, tx, ty, emit, ctx);
            rt->anchored = true;
        }
    } else {
        slot_move(ts, rt->slot, tx, ty, emit, ctx);
    }
}

static void stick_cam_eval(struct touchmap_state *ts, int idx, int sx, int sy,
                           int64_t now_ms, session_emit_fn emit, void *ctx)
{
    const struct touchmap_stick *st = &ts->active.sticks[idx];
    struct touchmap_stick_rt *rt = &ts->rt_s[idx];
    double nx = clampi(sx, -32767, 32767) / 32767.0;
    double ny = clampi(sy, -32767, 32767) / 32767.0;
    double mag = hypot(nx, ny);
    double dz = st->deadzone_pct / 100.0;

    if (mag <= dz) {
        if (rt->slot >= 0) {
            slot_up(ts, rt->slot, emit, ctx);
            rt->slot = -1;
        }
        rt->recenter_pending = false;
        rt->last_tick_ms = now_ms;
        return;
    }

    if (rt->slot < 0) {
        rt->cam_x = st->cx;
        rt->cam_y = st->cy;
        rt->last_tick_ms = now_ms;
        rt->recenter_pending = false;
        rt->slot = slot_down(ts, TMAP_OWNER_STICK, idx, st->cx, st->cy, emit,
                             ctx);
    }
}

static void evaluate_all(struct touchmap_state *ts, int64_t now_ms,
                         session_emit_fn emit, void *ctx)
{
    bool widget_down[TOUCHMAP_MAX_BINDINGS];
    int widget_x[TOUCHMAP_MAX_BINDINGS];
    int widget_y[TOUCHMAP_MAX_BINDINGS];
    int widget_ids[TOUCHMAP_MAX_BINDINGS];
    int widget_count = 0;

    if (!touchmap_active(ts))
        return;

    /* 1. Update trigger edge transitions for every binding. */
    for (int i = 0; i < ts->active.binding_count; i++) {
        const struct touchmap_binding *b = &ts->active.bindings[i];
        struct touchmap_binding_rt *rt = &ts->rt_b[i];
        bool now_trig = binding_triggered(ts, b);

        if (b->mode == TMAP_MODE_TURBO) {
            if (now_trig && !rt->triggered) {
                rt->turbo_down = true;
                rt->next_ms = now_ms + (b->param_ms / 2);
            } else if (!now_trig) {
                rt->turbo_down = false;
                rt->next_ms = 0;
            }
        } else if (b->mode == TMAP_MODE_SWIPE) {
            if (now_trig && !rt->triggered && !rt->swipe_active) {
                rt->swipe_active = true;
                rt->swipe_start_ms = now_ms;
                rt->swipe_slot = slot_down(ts, TMAP_OWNER_BINDING, i, b->x, b->y,
                                           emit, ctx);
            }
        }
        rt->triggered = now_trig;

        if (b->mode == TMAP_MODE_HOLD || b->mode == TMAP_MODE_TURBO) {
            bool active = (b->mode == TMAP_MODE_HOLD) ? rt->triggered
                                                      : rt->turbo_down;
            int widx = -1;

            for (int w = 0; w < widget_count; w++) {
                if (widget_ids[w] == b->widget_id) {
                    widx = w;
                    break;
                }
            }
            if (widx < 0) {
                widx = widget_count++;
                widget_ids[widx] = b->widget_id;
                widget_down[widx] = false;
                widget_x[widx] = b->x;
                widget_y[widx] = b->y;
            }
            if (active)
                widget_down[widx] = true;
        }
    }

    /* 2. Apply widget HOLD/TURBO slots (ref-counted by widget_id for N:1). */
    for (int w = 0; w < widget_count; w++) {
        int s = find_slot(ts, TMAP_OWNER_WIDGET, widget_ids[w]);

        if (widget_down[w] && s < 0) {
            slot_down(ts, TMAP_OWNER_WIDGET, widget_ids[w], widget_x[w],
                      widget_y[w], emit, ctx);
        } else if (!widget_down[w] && s >= 0) {
            slot_up(ts, s, emit, ctx);
        }
    }

    /* 3. Update sticks. */
    for (int i = 0; i < ts->active.stick_count; i++) {
        int sx = 0, sy = 0;

        agg_stick(ts, ts->active.sticks[i].stick_id, &sx, &sy);
        if (ts->active.sticks[i].mode == TMAP_STICK_PAD)
            stick_pad_eval(ts, i, sx, sy, now_ms, emit, ctx);
        else
            stick_cam_eval(ts, i, sx, sy, now_ms, emit, ctx);
    }

    flush_syn(ts, emit, ctx);
}

void touchmap_tick(struct touchmap_state *ts, int64_t now_ms,
                   session_emit_fn emit, void *ctx)
{
    bool widget_down[TOUCHMAP_MAX_BINDINGS];
    int widget_x[TOUCHMAP_MAX_BINDINGS];
    int widget_y[TOUCHMAP_MAX_BINDINGS];
    int widget_ids[TOUCHMAP_MAX_BINDINGS];
    int widget_count = 0;

    if (!touchmap_active(ts))
        return;

    /* 1. Turbo & Swipe macros. */
    for (int i = 0; i < ts->active.binding_count; i++) {
        const struct touchmap_binding *b = &ts->active.bindings[i];
        struct touchmap_binding_rt *rt = &ts->rt_b[i];

        if (b->mode == TMAP_MODE_TURBO && rt->triggered) {
            int half = b->param_ms / 2;

            if (half < 5)
                half = 5;
            if (now_ms >= rt->next_ms) {
                rt->turbo_down = !rt->turbo_down;
                rt->next_ms = now_ms + half;
            }
        } else if (b->mode == TMAP_MODE_SWIPE && rt->swipe_active) {
            int64_t elapsed = now_ms - rt->swipe_start_ms;

            if (elapsed >= b->param_ms) {
                if (rt->swipe_slot >= 0) {
                    slot_move(ts, rt->swipe_slot, b->x2, b->y2, emit, ctx);
                    flush_syn(ts, emit, ctx);
                    slot_up(ts, rt->swipe_slot, emit, ctx);
                    rt->swipe_slot = -1;
                }
                rt->swipe_active = false;
            } else {
                double frac = (double)elapsed / (double)b->param_ms;
                int nx = (int)llround(b->x + (b->x2 - b->x) * frac);
                int ny = (int)llround(b->y + (b->y2 - b->y) * frac);

                if (rt->swipe_slot >= 0)
                    slot_move(ts, rt->swipe_slot, nx, ny, emit, ctx);
            }
        }

        if (b->mode == TMAP_MODE_HOLD || b->mode == TMAP_MODE_TURBO) {
            bool active = (b->mode == TMAP_MODE_HOLD) ? rt->triggered
                                                      : rt->turbo_down;
            int widx = -1;

            for (int w = 0; w < widget_count; w++) {
                if (widget_ids[w] == b->widget_id) {
                    widx = w;
                    break;
                }
            }
            if (widx < 0) {
                widx = widget_count++;
                widget_ids[widx] = b->widget_id;
                widget_down[widx] = false;
                widget_x[widx] = b->x;
                widget_y[widx] = b->y;
            }
            if (active)
                widget_down[widx] = true;
        }
    }

    for (int w = 0; w < widget_count; w++) {
        int s = find_slot(ts, TMAP_OWNER_WIDGET, widget_ids[w]);

        if (widget_down[w] && s < 0) {
            slot_down(ts, TMAP_OWNER_WIDGET, widget_ids[w], widget_x[w],
                      widget_y[w], emit, ctx);
        } else if (!widget_down[w] && s >= 0) {
            slot_up(ts, s, emit, ctx);
        }
    }

    /* 2. Camera swipe continuous motion. */
    for (int i = 0; i < ts->active.stick_count; i++) {
        const struct touchmap_stick *st = &ts->active.sticks[i];
        struct touchmap_stick_rt *rt = &ts->rt_s[i];
        int sx = 0, sy = 0;

        if (st->mode != TMAP_STICK_CAMERA)
            continue;
        agg_stick(ts, st->stick_id, &sx, &sy);
        double nx = clampi(sx, -32767, 32767) / 32767.0;
        double ny = clampi(sy, -32767, 32767) / 32767.0;
        double mag = hypot(nx, ny);
        double dz = st->deadzone_pct / 100.0;

        if (mag <= dz) {
            if (rt->slot >= 0) {
                slot_up(ts, rt->slot, emit, ctx);
                rt->slot = -1;
            }
            rt->recenter_pending = false;
            rt->last_tick_ms = now_ms;
            continue;
        }

        if (rt->recenter_pending) {
            rt->cam_x = st->cx;
            rt->cam_y = st->cy;
            rt->last_tick_ms = now_ms;
            rt->recenter_pending = false;
            rt->slot = slot_down(ts, TMAP_OWNER_STICK, i, st->cx, st->cy, emit,
                                 ctx);
            continue;
        }

        if (rt->slot < 0) {
            rt->cam_x = st->cx;
            rt->cam_y = st->cy;
            rt->last_tick_ms = now_ms;
            rt->slot = slot_down(ts, TMAP_OWNER_STICK, i, st->cx, st->cy, emit,
                                 ctx);
            continue;
        }

        int64_t dt_ms = now_ms - rt->last_tick_ms;
        if (dt_ms < 0)
            dt_ms = 0;
        if (dt_ms > 50)
            dt_ms = 50;
        rt->last_tick_ms = now_ms;

        double clamped_mag = mag > 1.0 ? 1.0 : mag;
        double norm = (clamped_mag - dz) / (1.0 - dz);
        double curve = pow(norm, 1.3);
        double speed = TOUCHMAP_CAM_MAX_PX_S * (st->sensitivity / 100.0) * curve;
        double dt_s = dt_ms / 1000.0;

        rt->cam_x += (nx / mag) * speed * dt_s;
        rt->cam_y += (ny / mag) * speed * dt_s;

        if (rt->cam_x < st->cx - st->radius ||
            rt->cam_x > st->cx + st->radius ||
            rt->cam_y < st->cy - st->radius ||
            rt->cam_y > st->cy + st->radius || rt->cam_x < 100.0 ||
            rt->cam_x > TOUCHMAP_COORD_MAX - 100.0 || rt->cam_y < 100.0 ||
            rt->cam_y > TOUCHMAP_COORD_MAX - 100.0) {
            /* Edge reached: lift cleanly so the next tick centers a new touch
             * at (cx, cy) for seamless infinite camera pan. */
            slot_up(ts, rt->slot, emit, ctx);
            rt->slot = -1;
            rt->recenter_pending = true;
        } else {
            slot_move(ts, rt->slot, (int)llround(rt->cam_x),
                      (int)llround(rt->cam_y), emit, ctx);
        }
    }

    flush_syn(ts, emit, ctx);
}

int touchmap_timeout_ms(const struct touchmap_state *ts, int64_t now_ms)
{
    int best = -1;

    if (!touchmap_active(ts))
        return -1;

    for (int i = 0; i < ts->active.binding_count; i++) {
        const struct touchmap_binding *b = &ts->active.bindings[i];
        const struct touchmap_binding_rt *rt = &ts->rt_b[i];

        if (b->mode == TMAP_MODE_TURBO && rt->triggered) {
            int rem = (int)(rt->next_ms - now_ms);

            if (rem < 1)
                rem = 1;
            if (best < 0 || rem < best)
                best = rem;
        } else if (b->mode == TMAP_MODE_SWIPE && rt->swipe_active) {
            if (best < 0 || TOUCHMAP_TICK_MS < best)
                best = TOUCHMAP_TICK_MS;
        }
    }

    for (int i = 0; i < ts->active.stick_count; i++) {
        const struct touchmap_stick *st = &ts->active.sticks[i];
        const struct touchmap_stick_rt *rt = &ts->rt_s[i];

        if (st->mode == TMAP_STICK_CAMERA &&
            (rt->slot >= 0 || rt->recenter_pending)) {
            if (best < 0 || TOUCHMAP_TICK_MS < best)
                best = TOUCHMAP_TICK_MS;
        }
    }

    return best;
}

void touchmap_mcu_frame(struct touchmap_state *ts, uint16_t mcu_keys,
                        const uint16_t *mcu_keymap, int mcu_home_bit,
                        int mcu_back_bit, const int axes[8], int64_t now_ms,
                        session_emit_fn emit, void *ctx)
{
    struct touchmap_source *src;

    if (!ts || !mcu_keymap || !axes)
        return;
    src = &ts->sources[0];
    memset(src->keys, 0, sizeof(src->keys));
    for (int i = 0; i < 16; i++) {
        if (i == mcu_home_bit || i == mcu_back_bit || mcu_keymap[i] == 0)
            continue;
        if ((mcu_keys >> i) & 1)
            bit_set(src->keys, mcu_keymap[i], true);
    }
    src->l2 = clampi(axes[FUSION_AXIS_L2], 0, 255);
    src->r2 = clampi(axes[FUSION_AXIS_R2], 0, 255);
    src->lx = axes[FUSION_AXIS_LX];
    src->ly = axes[FUSION_AXIS_LY];
    src->rx = axes[FUSION_AXIS_RX];
    src->ry = axes[FUSION_AXIS_RY];
    src->hat_x = clampi(axes[FUSION_AXIS_HATX], -1, 1);
    src->hat_y = clampi(axes[FUSION_AXIS_HATY], -1, 1);

    evaluate_all(ts, now_ms, emit, ctx);
}

void touchmap_pad_key(struct touchmap_state *ts, int pad_slot, uint16_t code,
                      int value, int64_t now_ms, session_emit_fn emit,
                      void *ctx)
{
    if (!ts || pad_slot < 0 || pad_slot >= FUSION_MAX_PADS || code == 0 ||
        code > KEY_MAX)
        return;
    bit_set(ts->sources[1 + pad_slot].keys, code, value != 0);
    evaluate_all(ts, now_ms, emit, ctx);
}

void touchmap_pad_abs(struct touchmap_state *ts, int pad_slot, int axis_slot,
                      int scaled_value, int64_t now_ms, session_emit_fn emit,
                      void *ctx)
{
    struct touchmap_source *src;

    if (!ts || pad_slot < 0 || pad_slot >= FUSION_MAX_PADS)
        return;
    src = &ts->sources[1 + pad_slot];
    switch (axis_slot) {
    case FUSION_AXIS_L2:
        src->l2 = clampi(scaled_value, 0, 255);
        break;
    case FUSION_AXIS_R2:
        src->r2 = clampi(scaled_value, 0, 255);
        break;
    case FUSION_AXIS_LX:
        src->lx = scaled_value;
        break;
    case FUSION_AXIS_LY:
        src->ly = scaled_value;
        break;
    case FUSION_AXIS_RX:
        src->rx = scaled_value;
        break;
    case FUSION_AXIS_RY:
        src->ry = scaled_value;
        break;
    case FUSION_AXIS_HATX:
        src->hat_x = clampi(scaled_value, -1, 1);
        break;
    case FUSION_AXIS_HATY:
        src->hat_y = clampi(scaled_value, -1, 1);
        break;
    default:
        return;
    }
    evaluate_all(ts, now_ms, emit, ctx);
}

void touchmap_pad_clear(struct touchmap_state *ts, int pad_slot, int64_t now_ms,
                        session_emit_fn emit, void *ctx)
{
    if (!ts || pad_slot < 0 || pad_slot >= FUSION_MAX_PADS)
        return;
    memset(&ts->sources[1 + pad_slot], 0, sizeof(ts->sources[0]));
    evaluate_all(ts, now_ms, emit, ctx);
}

static bool binding_uses_key(const struct touchmap_binding *b, uint16_t code)
{
    for (int i = 0; i < b->key_count; i++) {
        if (b->keys[i] == code)
            return true;
    }
    return false;
}

bool touchmap_consumes_key(const struct touchmap_state *ts, uint16_t code)
{
    if (!touchmap_active(ts) || code == 0)
        return false;
    for (int i = 0; i < ts->active.binding_count; i++) {
        const struct touchmap_binding *b = &ts->active.bindings[i];

        if (b->passthrough || !binding_uses_key(b, code))
            continue;
        if (b->key_count == 1 || ts->rt_b[i].triggered)
            return true;
    }
    return false;
}

bool touchmap_consumes_axis(const struct touchmap_state *ts, int axis_slot)
{
    if (!touchmap_active(ts))
        return false;
    switch (axis_slot) {
    case FUSION_AXIS_LX:
    case FUSION_AXIS_LY:
        for (int i = 0; i < ts->active.stick_count; i++) {
            if (ts->active.sticks[i].stick_id == 0 &&
                !ts->active.sticks[i].passthrough)
                return true;
        }
        return false;
    case FUSION_AXIS_RX:
    case FUSION_AXIS_RY:
        for (int i = 0; i < ts->active.stick_count; i++) {
            if (ts->active.sticks[i].stick_id == 1 &&
                !ts->active.sticks[i].passthrough)
                return true;
        }
        return false;
    case FUSION_AXIS_L2:
        return touchmap_consumes_key(ts, BTN_TL2);
    case FUSION_AXIS_R2:
        return touchmap_consumes_key(ts, BTN_TR2);
    case FUSION_AXIS_HATX:
        return touchmap_consumes_key(ts, BTN_DPAD_LEFT) ||
               touchmap_consumes_key(ts, BTN_DPAD_RIGHT);
    case FUSION_AXIS_HATY:
        return touchmap_consumes_key(ts, BTN_DPAD_UP) ||
               touchmap_consumes_key(ts, BTN_DPAD_DOWN);
    default:
        return false;
    }
}

void touchmap_mask_mcu(const struct touchmap_state *ts, uint16_t *keys,
                       int axes[8])
{
    static const uint16_t mcu_codes[16] = {
        BTN_TL,   BTN_TR,   BTN_SELECT, BTN_START, BTN_THUMBL, BTN_THUMBR,
        0,        0,        0,          0,         0,          0,
        BTN_X,    BTN_Y,    BTN_A,      BTN_B,
    };

    if (!touchmap_active(ts) || !keys || !axes)
        return;

    for (int i = 0; i < 16; i++) {
        if (mcu_codes[i] && touchmap_consumes_key(ts, mcu_codes[i]))
            *keys &= (uint16_t)~(1u << i);
    }

    if (touchmap_consumes_key(ts, BTN_DPAD_UP))
        *keys &= (uint16_t)~(1u << 8);
    if (touchmap_consumes_key(ts, BTN_DPAD_DOWN))
        *keys &= (uint16_t)~(1u << 9);
    if (touchmap_consumes_key(ts, BTN_DPAD_LEFT))
        *keys &= (uint16_t)~(1u << 10);
    if (touchmap_consumes_key(ts, BTN_DPAD_RIGHT))
        *keys &= (uint16_t)~(1u << 11);

    axes[FUSION_AXIS_HATX] =
        ((*keys & (1u << 11)) ? 1 : 0) - ((*keys & (1u << 10)) ? 1 : 0);
    axes[FUSION_AXIS_HATY] =
        ((*keys & (1u << 9)) ? 1 : 0) - ((*keys & (1u << 8)) ? 1 : 0);

    if (touchmap_consumes_axis(ts, FUSION_AXIS_L2))
        axes[FUSION_AXIS_L2] = 0;
    if (touchmap_consumes_axis(ts, FUSION_AXIS_R2))
        axes[FUSION_AXIS_R2] = 0;
    if (touchmap_consumes_axis(ts, FUSION_AXIS_LX)) {
        axes[FUSION_AXIS_LX] = 0;
        axes[FUSION_AXIS_LY] = 0;
    }
    if (touchmap_consumes_axis(ts, FUSION_AXIS_RX)) {
        axes[FUSION_AXIS_RX] = 0;
        axes[FUSION_AXIS_RY] = 0;
    }
}

bool touchmap_parse_btn_mode(const char *text, enum touchmap_btn_mode *out)
{
    if (!text || !out)
        return false;
    if (!strcmp(text, "HOLD")) {
        *out = TMAP_MODE_HOLD;
        return true;
    }
    if (!strcmp(text, "TURBO")) {
        *out = TMAP_MODE_TURBO;
        return true;
    }
    if (!strcmp(text, "SWIPE")) {
        *out = TMAP_MODE_SWIPE;
        return true;
    }
    return false;
}

bool touchmap_parse_stick_mode(const char *text, enum touchmap_stick_mode *out)
{
    if (!text || !out)
        return false;
    if (!strcmp(text, "PAD")) {
        *out = TMAP_STICK_PAD;
        return true;
    }
    if (!strcmp(text, "CAMERA")) {
        *out = TMAP_STICK_CAMERA;
        return true;
    }
    return false;
}

const char *touchmap_key_name(uint16_t code)
{
    switch (code) {
    case BTN_A:
        return "A";
    case BTN_B:
        return "B";
    case BTN_X:
        return "X";
    case BTN_Y:
        return "Y";
    case BTN_TL:
        return "L1";
    case BTN_TR:
        return "R1";
    case BTN_TL2:
        return "L2";
    case BTN_TR2:
        return "R2";
    case BTN_SELECT:
        return "SELECT";
    case BTN_START:
        return "START";
    case BTN_THUMBL:
        return "L3";
    case BTN_THUMBR:
        return "R3";
    case BTN_DPAD_UP:
        return "UP";
    case BTN_DPAD_DOWN:
        return "DOWN";
    case BTN_DPAD_LEFT:
        return "LEFT";
    case BTN_DPAD_RIGHT:
        return "RIGHT";
    default:
        return "KEY";
    }
}

void touchmap_status_format(const struct touchmap_state *ts, bool dev_open,
                            char *buf, size_t len)
{
    if (!buf || len == 0)
        return;
    if (!ts) {
        snprintf(buf, len, "OK TMAP 0 DEV 0 BTNS 0 STICKS 0\n");
        return;
    }
    snprintf(buf, len, "OK TMAP %d DEV %d BTNS %d STICKS %d\n",
             touchmap_active(ts) ? 1 : 0, dev_open ? 1 : 0,
             ts->active.binding_count, ts->active.stick_count);
}

void touchmap_capture_reset(struct touchmap_state *ts)
{
    if (!ts)
        return;
    memset(ts->cap_keys, 0, sizeof(ts->cap_keys));
    ts->cap_stick_deflected[0] = false;
    ts->cap_stick_deflected[1] = false;
}

void touchmap_capture_poll(struct touchmap_state *ts,
                           touchmap_capture_key_fn on_key,
                           touchmap_capture_stick_fn on_stick, void *ctx)
{
    static const uint16_t capture_codes[] = {
        BTN_A,         BTN_B,        BTN_X,        BTN_Y,
        BTN_TL,        BTN_TR,       BTN_TL2,      BTN_TR2,
        BTN_SELECT,    BTN_START,    BTN_THUMBL,   BTN_THUMBR,
        BTN_DPAD_UP,   BTN_DPAD_DOWN, BTN_DPAD_LEFT, BTN_DPAD_RIGHT,
    };

    if (!ts)
        return;

    for (size_t i = 0; i < sizeof(capture_codes) / sizeof(capture_codes[0]);
         i++) {
        uint16_t code = capture_codes[i];
        bool down = agg_key_down(ts, code, TOUCHMAP_DEFAULT_THRESH);
        bool prev = bit_test(ts->cap_keys, code);

        if (down != prev) {
            bit_set(ts->cap_keys, code, down);
            if (on_key)
                on_key(ctx, code, down ? 1 : 0, touchmap_key_name(code));
        }
    }

    for (int s = 0; s < 2; s++) {
        int sx = 0, sy = 0;
        bool deflected;

        agg_stick(ts, s, &sx, &sy);
        deflected = hypot((double)sx, (double)sy) >= 16384.0;
        if (deflected && !ts->cap_stick_deflected[s]) {
            ts->cap_stick_deflected[s] = true;
            if (on_stick)
                on_stick(ctx, s);
        } else if (!deflected) {
            ts->cap_stick_deflected[s] = false;
        }
    }
}
