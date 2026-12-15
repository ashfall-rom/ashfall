/*
 * AshFall RP5 input: GamepadFusion (#138, #299).
 *
 * Fusion is a mode of this daemon, not a second daemon: every external
 * USB/Bluetooth gamepad is opened, grabbed and routed into up to four virtual
 * Xbox-layout uinput controllers (P1..P4) alongside the internal MCU pad.
 *
 * Default slot rules (#299):
 *   - Internal MCU + External #1 share P1 (0 or 1 external pad -> only P1);
 *   - External #2..#4 dynamically create P2..P4;
 *   - Optional "Separate built-in controller" mode keeps MCU on P1 and starts
 *     external pads at P2;
 *   - P2..P4 stay warm (alive, at rest) across brief disconnects until cleared
 *     or returned to solo play;
 *   - Pads can be pinned/reassigned to P1..P4, with EVIOCGUNIQ distinguishing
 *     identical models and config persisted in /data/misc/ashfall/fusion.conf
 *     to avoid Android's 92-byte system property limit.
 *
 * This file holds the logic only - pad/slot registry state, the merge/remap
 * rules, config/property parsing and the status text - so the host tests can
 * drive all of it with a fake sink and no /dev/input, /dev/uinput or hardware.
 *
 * SPDX-License-Identifier: Apache-2.0
 */
#ifndef ASHFALL_FUSION_H
#define ASHFALL_FUSION_H

#include "mapping.h"
#include "session.h"

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define FUSION_MAX_PADS 8
#define FUSION_MAX_SLOTS 4
#define FUSION_MAX_CONFIGS 32
#define FUSION_MAX_REMAP 32
#define FUSION_KEY_MAX 32  /* "vendor:product:connection[:uniq8]" plus "~N" */
#define FUSION_NAME_MAX 64
#define FUSION_KEY_WORDS 24    /* (KEY_MAX 0x2ff) + 1 bits */
#define FUSION_ABS_MAX 0x40    /* ABS_MAX + 1; pad axis arrays are indexed by code */

#define FUSION_AXIS_COUNT 8 /* slots, in the MCU daemon's axis order */

#define FUSION_SLOT_AUTO 0 /* 0 = auto-assign, 1..FUSION_MAX_SLOTS = P1..P4 */

/* Settings properties (docs/phase6.md §9.3, #299). */
#define PROP_FUSION "persist.ashfall.pad.fusion"
#define PROP_FUSION_LAYOUTS "persist.ashfall.pad.layouts"
#define PROP_FUSION_REMAP "persist.ashfall.pad.remap"
#define PROP_FUSION_SEPARATE "persist.ashfall.pad.separate_builtin"

#define FUSION_CONFIG_PATH "/data/misc/ashfall/fusion.conf"

/* uinput identities: fusion on is the well-known Xbox One S pad (P1 keeps
 * "AshFall Fusion Controller", P2..P4 add " P2".." P4" with matching .idc
 * files and distinct UI_SET_PHYS paths), fusion off is the phase-5 device. */
#define FUSION_NAME_ON "AshFall Fusion Controller"
#define FUSION_NAME_OFF "AshFall RP5 Gamepad"
#define FUSION_VID 0x045e
#define FUSION_PID 0x028e
#define FUSION_MCU_VID 0x2020
#define FUSION_MCU_PID 0x3001

/* Home/Back keyboard device (#185): a name and IDs of its own so no gamepad
 * keylayout matches it and Android falls back to Generic.kl, where
 * KEY_HOMEPAGE/KEY_BACK are mapped. */
#define SYSKEY_NAME "AshFall System Keys"
#define SYSKEY_VID 0x2020
#define SYSKEY_PID 0x3003

#define FUSION_BITS_BYTES(bits) (((bits) + 7) / 8)

enum fusion_layout {
    FUSION_LAYOUT_DEFAULT = 0,
    FUSION_LAYOUT_XBOX,
    FUSION_LAYOUT_NINTENDO,
    FUSION_LAYOUT_SWAP_AB,
    FUSION_LAYOUT_SWAP_XY,
    FUSION_LAYOUT_CUSTOM,
    FUSION_LAYOUT_COUNT,
};

enum fusion_connection {
    FUSION_CONN_USB = 0,
    FUSION_CONN_BT,
    FUSION_CONN_MCU,
};

enum fusion_axis {
    FUSION_AXIS_L2 = 0,
    FUSION_AXIS_R2,
    FUSION_AXIS_LX,
    FUSION_AXIS_LY,
    FUSION_AXIS_RX,
    FUSION_AXIS_RY,
    FUSION_AXIS_HATX,
    FUSION_AXIS_HATY,
};

struct fusion_remap {
    uint16_t from;
    uint16_t to;
};

/* One pad's persisted layout, custom from->to code map, and optional slot pin. */
struct fusion_pad_config {
    char key[FUSION_KEY_MAX];
    enum fusion_layout layout;
    struct fusion_remap map[FUSION_MAX_REMAP];
    int map_count;
    int pinned_slot; /* 0 = auto, 1..FUSION_MAX_SLOTS = P1..P4 */
};

/* A pad the registry currently sees. */
struct fusion_pad {
    bool present;
    char key[FUSION_KEY_MAX];
    char name[FUSION_NAME_MAX];
    enum fusion_connection connection;
    enum fusion_layout layout;
    struct fusion_remap map[FUSION_MAX_REMAP];
    int map_count;
    int slot;    /* 0..FUSION_MAX_SLOTS-1 (P1..P4) */
    bool pinned; /* true if pinned to this slot by user config */
    uint32_t keys[FUSION_KEY_WORDS]; /* codes as heard from the pad, pre-remap */
    int abs[FUSION_AXIS_COUNT];
    int64_t abs_seq[FUSION_AXIS_COUNT]; /* merge order of the last abs value */
    /* Source range of each axis slot, so a pad that does not speak the uinput
     * range (BT HID pads often use -127..127, 10-bit triggers) is rescaled
     * instead of clamped.  Defaults to the target range, i.e. identity. */
    int abs_min[FUSION_AXIS_COUNT];
    int abs_max[FUSION_AXIS_COUNT];
    int64_t last_seen_ms;
};

/* One virtual player slot (P1..P4). */
struct fusion_slot {
    bool active; /* virtual uinput device should exist */
    char warm_key[FUSION_KEY_MAX]; /* last external pad key, for reconnect affinity */
    uint32_t reported_keys[FUSION_KEY_WORDS];
    int reported_abs[FUSION_AXIS_COUNT];
    bool l2_digital;
    bool r2_digital;
};

struct fusion_state {
    bool enabled;
    bool separate_builtin; /* keep MCU on P1 and start external pads on P2 */
    bool rescan; /* set by FUSION RESCAN, consumed by the daemon loop */
    int64_t seq; /* merge order counter for "most recent non-resting" */

    struct fusion_pad pads[FUSION_MAX_PADS];
    int pad_count;

    struct fusion_pad_config configs[FUSION_MAX_CONFIGS];
    int config_count;

    struct fusion_slot slots[FUSION_MAX_SLOTS];

    /* Last property text seen. */
    char enabled_text[8];
    char separate_text[8];
    char layouts_text[512];
    char remap_text[512];
    bool config_file_loaded;
    bool prop_sync_done;

    enum trigger_mode trigger_mode;
};

/* absinfo read from the pad, indexed by ABS code. */
struct fusion_absinfo {
    bool present;
    int minimum;
    int maximum;
};

extern const uint16_t fusion_axis_codes[FUSION_AXIS_COUNT];

/* Advertised key set of the fusion uinput device. */
extern const uint16_t fusion_key_caps[];
extern const int fusion_key_cap_count;

/* True when the fusion device advertises this key code. */
bool fusion_key_supported(uint16_t code);

/* Slot identity helpers (slot in 0..FUSION_MAX_SLOTS-1). */
const char *fusion_slot_name(int slot);
const char *fusion_slot_phys(int slot);

/* --- names, keys, layout modes ------------------------------------------ */

const char *fusion_layout_name(enum fusion_layout layout);
bool fusion_layout_parse(const char *text, enum fusion_layout *out);
const char *fusion_connection_name(enum fusion_connection connection);

/* "vendor:product:connection", lowercase hex, space-free and stable. */
void fusion_key_format(uint16_t vendor, uint16_t product,
                       enum fusion_connection connection, char *buf,
                       size_t len);

/* Like fusion_key_format(), appending a deterministic hash suffix when a
 * non-empty hardware EVIOCGUNIQ string is present. */
void fusion_key_format_uniq(uint16_t vendor, uint16_t product,
                            enum fusion_connection connection,
                            const char *uniq, char *buf, size_t len);

/* Layout mode mapping for a single key code. */
uint16_t fusion_layout_code(enum fusion_layout layout, uint16_t code);
uint16_t fusion_pad_layout_code(enum fusion_connection connection,
                                enum fusion_layout layout, uint16_t code);

/* Layout mode followed by the pad's custom map, i.e. what the merge sees. */
uint16_t fusion_map_code(const struct fusion_pad *pad, uint16_t code);

/* --- classification ------------------------------------------------------ */

bool fusion_bits_test(const uint8_t *bits, int bit);
void fusion_bits_set(uint8_t *bits, int bit);

bool fusion_classify(const uint8_t *keybits, size_t keybits_len,
                     const uint8_t *absbits, size_t absbits_len,
                     const uint8_t *props, size_t props_len);

bool fusion_is_motion_only(const uint8_t *keybits, size_t keybits_len,
                           const uint8_t *absbits, size_t absbits_len,
                           const uint8_t *props, size_t props_len);

bool fusion_is_self(uint16_t vendor, uint16_t product, const char *name);

/* One probed /dev/input/event* node, as the daemon saw it. */
struct fusion_node {
    uint16_t vendor;
    uint16_t product;
    enum fusion_connection connection;
    const char *name;
    const char *uniq; /* optional EVIOCGUNIQ string */
    bool gamepad;     /* fusion_classify() on the node's capability bits */
    bool motion_only; /* fusion_is_motion_only(), for the log line */
};

bool fusion_node_mergeable(const struct fusion_node *node, char *key,
                           size_t key_len);

bool fusion_hotplug_scan(unsigned int mask, const char *name);

#define FUSION_AXIS_NONE UINT16_MAX

void fusion_axis_sources(const struct fusion_absinfo *info,
                         uint16_t out[FUSION_AXIS_COUNT]);

/* --- settings & persistent config ---------------------------------------- */

void fusion_defaults(struct fusion_state *fs);
void fusion_settings_read(struct fusion_state *fs);

const char *fusion_config_path(void);
bool fusion_config_load(struct fusion_state *fs);
bool fusion_config_save(const struct fusion_state *fs);

void fusion_format_settings(const struct fusion_state *fs, char *layouts,
                            size_t layouts_len, char *remap, size_t remap_len);

int fusion_parse_layouts(const char *text, struct fusion_pad_config *out,
                         int max);
int fusion_parse_remap(const char *text, struct fusion_pad_config *out,
                       int max);
int fusion_parse_remap_list(const char *text, struct fusion_remap *out, int max);
void fusion_format_remap_list(const struct fusion_remap *map, int count,
                              char *buf, size_t len);

bool fusion_set_layout(struct fusion_state *fs, const char *key,
                       enum fusion_layout layout);
bool fusion_set_remap(struct fusion_state *fs, const char *key,
                      const char *map_text);

/* --- multi-player slot controls (#299) ----------------------------------- */

void fusion_set_separate_builtin(struct fusion_state *fs, bool separate);

/* Pin/move a pad to slot_1based (1..FUSION_MAX_SLOTS) or unpin (0 = auto). */
bool fusion_set_pad_slot(struct fusion_state *fs, const char *key,
                         int slot_1based);

/* Swap the slot assignments of two connected pads. */
bool fusion_swap_pads(struct fusion_state *fs, const char *key_a,
                      const char *key_b);

/* Tear down idle warm P2..P4 slots (0 pads attached).  Returns count cleared. */
int fusion_clear_idle_slots(struct fusion_state *fs);

/* Number of present pads in `slot` (0..FUSION_MAX_SLOTS-1). */
int fusion_slot_pad_count(const struct fusion_state *fs, int slot,
                          bool external_only);
bool fusion_slot_is_warm(const struct fusion_state *fs, int slot);

/* --- pad registry (state only; the fds live in the daemon) --------------- */

void fusion_pad_set_axis_range(struct fusion_state *fs, int index, int slot,
                               int minimum, int maximum);

int fusion_pad_index(const struct fusion_state *fs, const char *key);
struct fusion_pad *fusion_pad_add(struct fusion_state *fs, const char *key,
                                  const char *name,
                                  enum fusion_connection connection,
                                  int64_t now_ms);
bool fusion_pad_remove(struct fusion_state *fs, const char *key);
void fusion_pad_clear(struct fusion_state *fs, int index);

/* --- merge --------------------------------------------------------------- */

void fusion_key_event(struct fusion_state *fs, int index, uint16_t code,
                      int32_t value);
void fusion_abs_event(struct fusion_state *fs, int index, int slot,
                      int32_t value, int64_t now_ms);

/* Per-slot merge/flush/refresh/reset/release (slot in 0..FUSION_MAX_SLOTS-1). */
int fusion_flush_slot(struct fusion_state *fs, int slot, session_emit_fn emit,
                      void *ctx);
void fusion_refresh_slot(struct fusion_state *fs, int slot);
void fusion_reset_slot_reported(struct fusion_state *fs, int slot);
int fusion_release_slot(struct fusion_state *fs, int slot, session_emit_fn emit,
                        void *ctx);

/* Slot-0 / all-slot convenience entry points kept for callers and tests. */
int fusion_flush(struct fusion_state *fs, session_emit_fn emit, void *ctx);
void fusion_refresh(struct fusion_state *fs);
void fusion_reset_reported(struct fusion_state *fs);
void fusion_set_trigger_mode(struct fusion_state *fs, enum trigger_mode mode);
int fusion_release(struct fusion_state *fs, session_emit_fn emit, void *ctx);
void fusion_clear_pads(struct fusion_state *fs);

/* --- pointer-owned inputs (#250.1) ---------------------------------------- */

bool fusion_slot_pointer_owned(int slot);

#define FUSION_POINTER_OWNED_KEY BTN_TR

bool fusion_event_pointer_owned(uint16_t type, uint16_t code, int axis_slot);
void fusion_slot_axis_range(int slot, int *minimum, int *maximum);
int32_t fusion_pad_rescale(const struct fusion_absinfo *src, int slot,
                           int32_t value);
void fusion_pad_consume_pointer_inputs(struct fusion_state *fs, int index);

/* --- status -------------------------------------------------------------- */

size_t fusion_status_format(const struct fusion_state *fs, int64_t now_ms,
                            char *buf, size_t len);

#endif /* ASHFALL_FUSION_H */
