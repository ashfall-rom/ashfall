/*
 * AshFall RP5 action button remapping (Home & Back, short-press & long-press).
 *
 * Reads the persist.ashfall.pad.btn_{home,back}{,_long} settings and runs the
 * short/long-press state machine without depending on /dev/input or /dev/uinput,
 * so host unit tests can exercise every preset, custom keycode, hold timing,
 * and release transition.
 *
 * SPDX-License-Identifier: Apache-2.0
 */
#ifndef ASHFALL_SYSKEY_H
#define ASHFALL_SYSKEY_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define PROP_SYSKEY_HOME "persist.ashfall.pad.btn_home"
#define PROP_SYSKEY_HOME_LONG "persist.ashfall.pad.btn_home_long"
#define PROP_SYSKEY_BACK "persist.ashfall.pad.btn_back"
#define PROP_SYSKEY_BACK_LONG "persist.ashfall.pad.btn_back_long"

#define SYSKEY_DEFAULT_HOME "HOME"
#define SYSKEY_DEFAULT_BACK "BACK"
#define SYSKEY_DEFAULT_LONG "NONE"

#define SYSKEY_LONG_PRESS_MS 450
#define SYSKEY_TAP_HOLD_MS 24

enum syskey_button {
    SYSKEY_BTN_HOME = 0,
    SYSKEY_BTN_BACK = 1,
    SYSKEY_BTN_COUNT = 2,
};

enum syskey_kind {
    SYSKEY_NONE = 0,
    SYSKEY_SYS,     /* emitted on the "AshFall System Keys" device */
    SYSKEY_PAD,     /* routed to the gamepad/fusion uinput pipeline */
    SYSKEY_OVERLAY, /* broadcasts OVERLAY_TOGGLE on the control socket */
};

struct syskey_action {
    enum syskey_kind kind;
    uint16_t code;
};

struct syskey_slot {
    struct syskey_action short_act;
    struct syskey_action long_act;
    char short_text[32];
    char long_text[32];

    bool phys_down;
    int64_t press_ms;
    bool waiting_long;
    bool long_fired;
    struct syskey_action held_action;

    /* Deferred synthetic tap release when short press shares a button with a
     * configured long-press action. */
    bool tap_pending;
    int64_t tap_release_ms;
    struct syskey_action tap_action;
};

struct syskey_state {
    struct syskey_slot slots[SYSKEY_BTN_COUNT];
};

typedef void (*syskey_emit_fn)(void *ctx, const struct syskey_action *action,
                               bool down);

void syskey_defaults(struct syskey_state *st);
bool syskey_parse_action(const char *text, struct syskey_action *out);
void syskey_read_props(struct syskey_state *st, syskey_emit_fn emit, void *ctx);

void syskey_update(struct syskey_state *st, bool home_down, bool back_down,
                   int64_t now_ms, syskey_emit_fn emit, void *ctx);
void syskey_tick(struct syskey_state *st, int64_t now_ms,
                 syskey_emit_fn emit, void *ctx);
int syskey_next_timeout_ms(const struct syskey_state *st, int64_t now_ms);
void syskey_release_all(struct syskey_state *st, syskey_emit_fn emit, void *ctx);

/* True when either remapped button is currently holding `btn_code` in gamepad space. */
bool syskey_pad_held(const struct syskey_state *st, uint16_t btn_code);

#endif /* ASHFALL_SYSKEY_H */
