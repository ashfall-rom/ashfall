/*
 * AshFall RP5 action button remapping (Home & Back, short-press & long-press).
 *
 * SPDX-License-Identifier: Apache-2.0
 */
#include "syskey.h"
#include "plat.h"

#include <ctype.h>
#include <errno.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>

#include <linux/input.h>

#ifndef KEY_APPSELECT
#define KEY_APPSELECT 0x244
#endif
#ifndef KEY_VOICECOMMAND
#define KEY_VOICECOMMAND 0x246
#endif
#ifndef KEY_ASSISTANT
#define KEY_ASSISTANT 0x247
#endif

static bool is_allowed_sys_key(uint16_t code)
{
    /* Keyboard/system keys (excluding alphanumeric Q..M so Android never hides
     * the soft keyboard as if a QWERTY hardware keyboard were attached). */
    switch (code) {
    case KEY_ESC:
    case KEY_TAB:
    case KEY_ENTER:
    case KEY_SPACE:
    case KEY_F1:
    case KEY_F2:
    case KEY_F3:
    case KEY_F4:
    case KEY_F5:
    case KEY_F6:
    case KEY_F7:
    case KEY_F8:
    case KEY_F9:
    case KEY_F10:
    case KEY_SYSRQ:
    case KEY_HOME:
    case KEY_PAGEUP:
    case KEY_END:
    case KEY_PAGEDOWN:
    case KEY_MUTE:
    case KEY_VOLUMEDOWN:
    case KEY_VOLUMEUP:
    case KEY_F11:
    case KEY_F12:
    case KEY_MENU:
    case KEY_PROG1:
    case KEY_PROG2:
    case KEY_BACK:
    case KEY_NEXTSONG:
    case KEY_PLAYPAUSE:
    case KEY_PREVIOUSSONG:
    case KEY_STOPCD:
    case KEY_HOMEPAGE:
    case KEY_CAMERA:
    case KEY_SEARCH:
    case KEY_APPSELECT:
    case KEY_VOICECOMMAND:
    case KEY_ASSISTANT:
        return true;
    default:
        return false;
    }
}

static bool parse_u16(const char *s, uint16_t *out)
{
    char *end = NULL;
    long val;

    if (!s || !isdigit((unsigned char)s[0]))
        return false;
    errno = 0;
    val = strtol(s, &end, 10);
    if (errno != 0 || end == s || (end && *end) || val <= 0 || val > KEY_MAX)
        return false;
    *out = (uint16_t)val;
    return true;
}

bool syskey_parse_action(const char *text, struct syskey_action *out)
{
    static const struct {
        const char *name;
        enum syskey_kind kind;
        uint16_t code;
    } table[] = {
        {"NONE", SYSKEY_NONE, 0},
        {"OFF", SYSKEY_NONE, 0},
        {"DISABLED", SYSKEY_NONE, 0},
        {"HOME", SYSKEY_SYS, KEY_HOMEPAGE},
        {"BACK", SYSKEY_SYS, KEY_BACK},
        {"RECENTS", SYSKEY_SYS, KEY_APPSELECT},
        {"APP_SWITCH", SYSKEY_SYS, KEY_APPSELECT},
        {"MENU", SYSKEY_SYS, KEY_MENU},
        {"SCREENSHOT", SYSKEY_SYS, KEY_SYSRQ},
        {"SYSRQ", SYSKEY_SYS, KEY_SYSRQ},
        {"SEARCH", SYSKEY_SYS, KEY_SEARCH},
        {"ASSIST", SYSKEY_SYS, KEY_ASSISTANT},
        {"VOICE_ASSIST", SYSKEY_SYS, KEY_VOICECOMMAND},
        {"PLAY_PAUSE", SYSKEY_SYS, KEY_PLAYPAUSE},
        {"VOL_UP", SYSKEY_SYS, KEY_VOLUMEUP},
        {"VOL_DOWN", SYSKEY_SYS, KEY_VOLUMEDOWN},
        {"MUTE", SYSKEY_SYS, KEY_MUTE},
        {"CAMERA", SYSKEY_SYS, KEY_CAMERA},
        {"ESCAPE", SYSKEY_SYS, KEY_ESC},
        {"ESC", SYSKEY_SYS, KEY_ESC},
        {"ENTER", SYSKEY_SYS, KEY_ENTER},
        {"SPACE", SYSKEY_SYS, KEY_SPACE},
        {"TAB", SYSKEY_SYS, KEY_TAB},
        {"LAUNCHER_SWITCHER", SYSKEY_SYS, KEY_F24},
        {"PAD_MODE", SYSKEY_PAD, BTN_MODE},
        {"PAD_START", SYSKEY_PAD, BTN_START},
        {"PAD_SELECT", SYSKEY_PAD, BTN_SELECT},
        {"PAD_L3", SYSKEY_PAD, BTN_THUMBL},
        {"PAD_R3", SYSKEY_PAD, BTN_THUMBR},
        {"PAD_L1", SYSKEY_PAD, BTN_TL},
        {"PAD_R1", SYSKEY_PAD, BTN_TR},
        {"PAD_A", SYSKEY_PAD, BTN_A},
        {"PAD_B", SYSKEY_PAD, BTN_B},
        {"PAD_X", SYSKEY_PAD, BTN_X},
        {"PAD_Y", SYSKEY_PAD, BTN_Y},
    };
    uint16_t code;

    if (!out)
        return false;
    if (!text || !text[0])
        return false;
    for (size_t i = 0; i < sizeof(table) / sizeof(table[0]); i++) {
        if (!strcasecmp(text, table[i].name)) {
            out->kind = table[i].kind;
            out->code = table[i].code;
            return true;
        }
    }
    if (!strncasecmp(text, "KEY:", 4) && parse_u16(text + 4, &code) &&
        is_allowed_sys_key(code)) {
        out->kind = SYSKEY_SYS;
        out->code = code;
        return true;
    }
    if (!strncasecmp(text, "PAD:", 4) && parse_u16(text + 4, &code) &&
        code >= BTN_MISC) {
        out->kind = SYSKEY_PAD;
        out->code = code;
        return true;
    }
    return false;
}

void syskey_defaults(struct syskey_state *st)
{
    if (!st)
        return;
    memset(st, 0, sizeof(*st));
    st->slots[SYSKEY_BTN_HOME].short_act.kind = SYSKEY_SYS;
    st->slots[SYSKEY_BTN_HOME].short_act.code = KEY_HOMEPAGE;
    st->slots[SYSKEY_BTN_HOME].long_act.kind = SYSKEY_SYS;
    st->slots[SYSKEY_BTN_HOME].long_act.code = KEY_F24;
    snprintf(st->slots[SYSKEY_BTN_HOME].short_text,
             sizeof(st->slots[SYSKEY_BTN_HOME].short_text), "%s",
             SYSKEY_DEFAULT_HOME);
    snprintf(st->slots[SYSKEY_BTN_HOME].long_text,
             sizeof(st->slots[SYSKEY_BTN_HOME].long_text), "%s",
             SYSKEY_DEFAULT_HOME_LONG);

    st->slots[SYSKEY_BTN_BACK].short_act.kind = SYSKEY_SYS;
    st->slots[SYSKEY_BTN_BACK].short_act.code = KEY_BACK;
    snprintf(st->slots[SYSKEY_BTN_BACK].short_text,
             sizeof(st->slots[SYSKEY_BTN_BACK].short_text), "%s",
             SYSKEY_DEFAULT_BACK);
    snprintf(st->slots[SYSKEY_BTN_BACK].long_text,
             sizeof(st->slots[SYSKEY_BTN_BACK].long_text), "%s",
             SYSKEY_DEFAULT_BACK_LONG);
}

static void emit_safe(syskey_emit_fn emit, void *ctx,
                      const struct syskey_action *act, bool down)
{
    if (emit && act && act->kind != SYSKEY_NONE)
        emit(ctx, act, down);
}

static void release_slot_held(struct syskey_slot *slot, syskey_emit_fn emit,
                              void *ctx)
{
    if (slot->held_action.kind != SYSKEY_NONE) {
        emit_safe(emit, ctx, &slot->held_action, false);
        slot->held_action.kind = SYSKEY_NONE;
        slot->held_action.code = 0;
    }
    if (slot->tap_pending) {
        emit_safe(emit, ctx, &slot->tap_action, false);
        slot->tap_pending = false;
        slot->tap_action.kind = SYSKEY_NONE;
        slot->tap_action.code = 0;
    }
    slot->waiting_long = false;
    slot->long_fired = false;
}

static void load_prop(struct syskey_slot *slot, const char *prop_name,
                      const char *fallback, bool is_long,
                      syskey_emit_fn emit, void *ctx)
{
    char buf[32];
    char *saved = is_long ? slot->long_text : slot->short_text;
    struct syskey_action *target = is_long ? &slot->long_act : &slot->short_act;
    struct syskey_action parsed;

    if (prop_get_str(prop_name, buf, sizeof(buf)) <= 0)
        snprintf(buf, sizeof(buf), "%s", fallback);
    if (!strcmp(buf, saved))
        return;

    if (!syskey_parse_action(buf, &parsed)) {
        ah_logf(AH_LOG_WARN, "syskey: ignoring invalid %s=\"%s\"",
                prop_name, buf);
        snprintf(saved, 32, "%s", buf);
        return;
    }

    release_slot_held(slot, emit, ctx);
    *target = parsed;
    snprintf(saved, 32, "%s", buf);
    ah_logf(AH_LOG_INFO, "syskey: %s=%s", prop_name, saved);
}

void syskey_read_props(struct syskey_state *st, syskey_emit_fn emit, void *ctx)
{
    if (!st)
        return;
    load_prop(&st->slots[SYSKEY_BTN_HOME], PROP_SYSKEY_HOME,
              SYSKEY_DEFAULT_HOME, false, emit, ctx);
    load_prop(&st->slots[SYSKEY_BTN_HOME], PROP_SYSKEY_HOME_LONG,
              SYSKEY_DEFAULT_HOME_LONG, true, emit, ctx);
    load_prop(&st->slots[SYSKEY_BTN_BACK], PROP_SYSKEY_BACK,
              SYSKEY_DEFAULT_BACK, false, emit, ctx);
    load_prop(&st->slots[SYSKEY_BTN_BACK], PROP_SYSKEY_BACK_LONG,
              SYSKEY_DEFAULT_BACK_LONG, true, emit, ctx);
}

static bool is_oneshot_sys_action(const struct syskey_action *act)
{
    if (!act || act->kind != SYSKEY_SYS)
        return false;
    switch (act->code) {
    case KEY_VOLUMEUP:
    case KEY_VOLUMEDOWN:
    case KEY_ENTER:
    case KEY_SPACE:
    case KEY_TAB:
    case KEY_HOME:
    case KEY_END:
    case KEY_PAGEUP:
    case KEY_PAGEDOWN:
        return false;
    default:
        return true;
    }
}

static void start_tap(struct syskey_slot *slot, const struct syskey_action *act,
                      int64_t now_ms, syskey_emit_fn emit, void *ctx)
{
    slot->tap_action = *act;
    slot->tap_pending = true;
    slot->tap_release_ms = now_ms + SYSKEY_TAP_HOLD_MS;
    emit_safe(emit, ctx, &slot->tap_action, true);
}

static void update_slot(struct syskey_slot *slot, bool down, int64_t now_ms,
                        syskey_emit_fn emit, void *ctx)
{
    if (down == slot->phys_down)
        return;
    slot->phys_down = down;

    if (down) {
        /* Finish any previous synthetic short tap cleanly before new press. */
        if (slot->tap_pending) {
            emit_safe(emit, ctx, &slot->tap_action, false);
            slot->tap_pending = false;
            slot->tap_action.kind = SYSKEY_NONE;
            slot->tap_action.code = 0;
        }
        if (slot->long_act.kind == SYSKEY_NONE) {
            /* Zero-latency pass-through when no long-press is bound.
             * KEY_APPSELECT must be a short tap because Android's
             * AppSwitchKeyRule suppresses Recents if held > 500 ms. */
            if (slot->short_act.kind == SYSKEY_SYS &&
                slot->short_act.code == KEY_APPSELECT) {
                start_tap(slot, &slot->short_act, now_ms, emit, ctx);
            } else if (slot->short_act.kind != SYSKEY_NONE) {
                slot->held_action = slot->short_act;
                emit_safe(emit, ctx, &slot->held_action, true);
            }
        } else {
            slot->press_ms = now_ms;
            slot->waiting_long = true;
            slot->long_fired = false;
        }
        return;
    }

    /* Button released. */
    if (slot->waiting_long) {
        slot->waiting_long = false;
        if (!slot->long_fired && slot->short_act.kind != SYSKEY_NONE)
            start_tap(slot, &slot->short_act, now_ms, emit, ctx);
    }
    if (slot->held_action.kind != SYSKEY_NONE) {
        emit_safe(emit, ctx, &slot->held_action, false);
        slot->held_action.kind = SYSKEY_NONE;
        slot->held_action.code = 0;
    }
    slot->long_fired = false;
}

void syskey_update(struct syskey_state *st, bool home_down, bool back_down,
                   int64_t now_ms, syskey_emit_fn emit, void *ctx)
{
    if (!st)
        return;
    update_slot(&st->slots[SYSKEY_BTN_HOME], home_down, now_ms, emit, ctx);
    update_slot(&st->slots[SYSKEY_BTN_BACK], back_down, now_ms, emit, ctx);
}

void syskey_tick(struct syskey_state *st, int64_t now_ms,
                 syskey_emit_fn emit, void *ctx)
{
    if (!st)
        return;
    for (int i = 0; i < SYSKEY_BTN_COUNT; i++) {
        struct syskey_slot *slot = &st->slots[i];

        if (slot->tap_pending && now_ms >= slot->tap_release_ms) {
            emit_safe(emit, ctx, &slot->tap_action, false);
            slot->tap_pending = false;
            slot->tap_action.kind = SYSKEY_NONE;
            slot->tap_action.code = 0;
        }
        if (slot->waiting_long && slot->phys_down && !slot->long_fired &&
            now_ms - slot->press_ms >= SYSKEY_LONG_PRESS_MS) {
            slot->waiting_long = false;
            slot->long_fired = true;
            if (is_oneshot_sys_action(&slot->long_act)) {
                start_tap(slot, &slot->long_act, now_ms, emit, ctx);
            } else if (slot->long_act.kind != SYSKEY_NONE) {
                slot->held_action = slot->long_act;
                emit_safe(emit, ctx, &slot->held_action, true);
            }
        }
    }
}

int syskey_next_timeout_ms(const struct syskey_state *st, int64_t now_ms)
{
    int best = -1;

    if (!st)
        return -1;
    for (int i = 0; i < SYSKEY_BTN_COUNT; i++) {
        const struct syskey_slot *slot = &st->slots[i];

        if (slot->tap_pending) {
            int rem = (int)(slot->tap_release_ms - now_ms);

            if (rem < 0)
                rem = 0;
            if (best < 0 || rem < best)
                best = rem;
        }
        if (slot->waiting_long && slot->phys_down && !slot->long_fired) {
            int rem = (int)((slot->press_ms + SYSKEY_LONG_PRESS_MS) - now_ms);

            if (rem < 0)
                rem = 0;
            if (best < 0 || rem < best)
                best = rem;
        }
    }
    return best;
}

void syskey_release_all(struct syskey_state *st, syskey_emit_fn emit, void *ctx)
{
    if (!st)
        return;
    for (int i = 0; i < SYSKEY_BTN_COUNT; i++) {
        st->slots[i].phys_down = false;
        release_slot_held(&st->slots[i], emit, ctx);
    }
}

bool syskey_pad_held(const struct syskey_state *st, uint16_t btn_code)
{
    if (!st || btn_code == 0)
        return false;
    for (int i = 0; i < SYSKEY_BTN_COUNT; i++) {
        const struct syskey_slot *slot = &st->slots[i];

        if (slot->held_action.kind == SYSKEY_PAD &&
            slot->held_action.code == btn_code)
            return true;
        if (slot->tap_pending && slot->tap_action.kind == SYSKEY_PAD &&
            slot->tap_action.code == btn_code)
            return true;
    }
    return false;
}
