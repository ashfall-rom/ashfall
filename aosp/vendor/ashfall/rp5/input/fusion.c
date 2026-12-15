/*
 * AshFall RP5 input: GamepadFusion (#138, #299) - pad/slot registry state,
 * merge/remap rules, config/property parsing and status text.
 *
 * Kept free of /dev/input, /dev/uinput and sysfs so the host tests can drive
 * every rule with a fake sink (tests/test_input.c).
 *
 * SPDX-License-Identifier: Apache-2.0
 */
#include "fusion.h"
#include "plat.h"
#include "uinput_dev.h"

#include <ctype.h>
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <sys/inotify.h>
#include <sys/stat.h>
#include <unistd.h>

#include <linux/input.h>

const uint16_t fusion_axis_codes[FUSION_AXIS_COUNT] = {
    ABS_Z, ABS_RZ, ABS_X, ABS_Y, ABS_RX, ABS_RY, ABS_HAT0X, ABS_HAT0Y,
};

/* Keys the fusion uinput device advertises. */
const uint16_t fusion_key_caps[] = {
    BTN_TL,       BTN_TR,       BTN_TL2,      BTN_TR2,
    BTN_SELECT,   BTN_START,    BTN_THUMBL,   BTN_THUMBR,
    BTN_A,        BTN_B,        BTN_X,        BTN_Y,
    BTN_MODE,     BTN_C,        BTN_Z,
    BTN_DPAD_UP,  BTN_DPAD_DOWN, BTN_DPAD_LEFT, BTN_DPAD_RIGHT,
    KEY_BACK,     KEY_HOMEPAGE, KEY_MENU,     KEY_VOLUMEUP,
    KEY_VOLUMEDOWN, KEY_PLAYPAUSE,
};
const int fusion_key_cap_count = (int)(sizeof(fusion_key_caps) /
                                       sizeof(fusion_key_caps[0]));

const char *fusion_slot_name(int slot)
{
    static const char *const names[FUSION_MAX_SLOTS] = {
        FUSION_NAME_ON,
        "AshFall Fusion Controller P2",
        "AshFall Fusion Controller P3",
        "AshFall Fusion Controller P4",
    };

    if (slot < 0 || slot >= FUSION_MAX_SLOTS)
        return FUSION_NAME_ON;
    return names[slot];
}

const char *fusion_slot_phys(int slot)
{
    static const char *const phys[FUSION_MAX_SLOTS] = {
        "ashfall/fusion/p1",
        "ashfall/fusion/p2",
        "ashfall/fusion/p3",
        "ashfall/fusion/p4",
    };

    if (slot < 0 || slot >= FUSION_MAX_SLOTS)
        return phys[0];
    return phys[slot];
}

/* --- small helpers -------------------------------------------------------- */

bool fusion_bits_test(const uint8_t *bits, int bit)
{
    if (!bits || bit < 0)
        return false;
    return (bits[bit / 8] >> (bit % 8)) & 1;
}

void fusion_bits_set(uint8_t *bits, int bit)
{
    if (!bits || bit < 0)
        return;
    bits[bit / 8] |= (uint8_t)(1u << (bit % 8));
}

bool fusion_key_supported(uint16_t code)
{
    for (int i = 0; i < fusion_key_cap_count; i++) {
        if (fusion_key_caps[i] == code)
            return true;
    }
    return false;
}

static bool has_gamepad_button(const uint8_t *keybits, size_t len)
{
    static const uint16_t buttons[] = {
        BTN_GAMEPAD, BTN_SOUTH, BTN_A, BTN_TRIGGER,
    };

    for (size_t i = 0; i < sizeof(buttons) / sizeof(buttons[0]); i++) {
        if ((size_t)(buttons[i] / 8) < len && fusion_bits_test(keybits, buttons[i]))
            return true;
    }
    return false;
}

/* --- layout modes --------------------------------------------------------- */

const char *fusion_layout_name(enum fusion_layout layout)
{
    switch (layout) {
    case FUSION_LAYOUT_DEFAULT:
        return "DEFAULT";
    case FUSION_LAYOUT_XBOX:
        return "XBOX";
    case FUSION_LAYOUT_NINTENDO:
        return "NINTENDO";
    case FUSION_LAYOUT_SWAP_AB:
        return "SWAP_AB";
    case FUSION_LAYOUT_SWAP_XY:
        return "SWAP_XY";
    case FUSION_LAYOUT_CUSTOM:
        return "CUSTOM";
    default:
        break;
    }
    return "DEFAULT";
}

bool fusion_layout_parse(const char *text, enum fusion_layout *out)
{
    if (!text || !out)
        return false;
    for (int i = 0; i < FUSION_LAYOUT_COUNT; i++) {
        if (!strcasecmp(text, fusion_layout_name((enum fusion_layout)i))) {
            *out = (enum fusion_layout)i;
            return true;
        }
    }
    return false;
}

const char *fusion_connection_name(enum fusion_connection connection)
{
    switch (connection) {
    case FUSION_CONN_BT:
        return "bt";
    case FUSION_CONN_MCU:
        return "mcu";
    case FUSION_CONN_USB:
    default:
        break;
    }
    return "usb";
}

static bool uniq_is_meaningful(const char *uniq)
{
    bool has_nonzero = false;

    if (!uniq)
        return false;
    for (const char *p = uniq; *p; p++) {
        unsigned char c = (unsigned char)*p;

        if (c <= ' ' || c == ':' || c == '-' || c == '.' || c == '0')
            continue;
        has_nonzero = true;
        break;
    }
    return has_nonzero;
}

static uint32_t fnv1a_uniq(const char *uniq)
{
    uint32_t h = 2166136261u;
    const char *start = uniq;
    const char *end;

    while (*start && isspace((unsigned char)*start))
        start++;
    end = start + strlen(start);
    while (end > start && isspace((unsigned char)end[-1]))
        end--;
    for (const char *p = start; p < end; p++) {
        h ^= (uint8_t)tolower((unsigned char)*p);
        h *= 16777619u;
    }
    return h;
}

void fusion_key_format_uniq(uint16_t vendor, uint16_t product,
                            enum fusion_connection connection,
                            const char *uniq, char *buf, size_t len)
{
    if (!buf || len == 0)
        return;
    if (uniq_is_meaningful(uniq)) {
        snprintf(buf, len, "%04x:%04x:%s:%08x", vendor, product,
                 fusion_connection_name(connection), fnv1a_uniq(uniq));
    } else {
        snprintf(buf, len, "%04x:%04x:%s", vendor, product,
                 fusion_connection_name(connection));
    }
}

void fusion_key_format(uint16_t vendor, uint16_t product,
                       enum fusion_connection connection, char *buf,
                       size_t len)
{
    fusion_key_format_uniq(vendor, product, connection, NULL, buf, len);
}

uint16_t fusion_pad_layout_code(enum fusion_connection connection,
                                enum fusion_layout layout, uint16_t code)
{
    /* The RP5 internal MCU pad is natively Nintendo-layout, whereas external
     * USB/BT controllers are natively Xbox-layout. */
    bool swap_face = connection == FUSION_CONN_MCU
                         ? layout == FUSION_LAYOUT_XBOX
                         : layout == FUSION_LAYOUT_NINTENDO;
    bool swap_ab = swap_face || layout == FUSION_LAYOUT_SWAP_AB;
    bool swap_xy = swap_face || layout == FUSION_LAYOUT_SWAP_XY;

    if (swap_ab) {
        if (code == BTN_A)
            return BTN_B;
        if (code == BTN_B)
            return BTN_A;
    }
    if (swap_xy) {
        if (code == BTN_X)
            return BTN_Y;
        if (code == BTN_Y)
            return BTN_X;
    }
    return code;
}

uint16_t fusion_layout_code(enum fusion_layout layout, uint16_t code)
{
    return fusion_pad_layout_code(FUSION_CONN_USB, layout, code);
}

uint16_t fusion_map_code(const struct fusion_pad *pad, uint16_t code)
{
    uint16_t mapped;

    if (!pad)
        return code;
    mapped = fusion_pad_layout_code(pad->connection, pad->layout, code);
    for (int i = 0; i < pad->map_count && i < FUSION_MAX_REMAP; i++) {
        if (pad->map[i].from == mapped)
            return pad->map[i].to;
    }
    return mapped;
}

/* --- classification ------------------------------------------------------- */

bool fusion_classify(const uint8_t *keybits, size_t keybits_len,
                     const uint8_t *absbits, size_t absbits_len,
                     const uint8_t *props, size_t props_len)
{
    (void)props;
    (void)props_len;
    if (!keybits || !absbits)
        return false;
    if (!has_gamepad_button(keybits, keybits_len))
        return false;
    for (int code = 0; code <= ABS_MAX; code++) {
        if ((size_t)(code / 8) >= absbits_len)
            break;
        if (fusion_bits_test(absbits, code))
            return true;
    }
    return false;
}

bool fusion_is_motion_only(const uint8_t *keybits, size_t keybits_len,
                           const uint8_t *absbits, size_t absbits_len,
                           const uint8_t *props, size_t props_len)
{
    if (has_gamepad_button(keybits, keybits_len))
        return false;
    if ((size_t)(INPUT_PROP_ACCELEROMETER / 8) < props_len &&
        fusion_bits_test(props, INPUT_PROP_ACCELEROMETER))
        return true;
    for (int code = ABS_X; code <= ABS_Z; code++) {
        if ((size_t)(code / 8) < absbits_len &&
            fusion_bits_test(absbits, code))
            return true;
    }
    return false;
}

bool fusion_is_self(uint16_t vendor, uint16_t product, const char *name)
{
    bool ids = (vendor == FUSION_MCU_VID && product == FUSION_MCU_PID) ||
               (vendor == FUSION_VID && product == FUSION_PID);

    if (!ids)
        return false;
    if (!name || !name[0])
        return true;
    return strncmp(name, "AshFall ", 8) == 0;
}

bool fusion_node_mergeable(const struct fusion_node *node, char *key,
                           size_t key_len)
{
    if (!node)
        return false;
    if (key && key_len > 0)
        key[0] = '\0';
    if (fusion_is_self(node->vendor, node->product, node->name))
        return false;
    if (node->motion_only || !node->gamepad)
        return false;
    if (key && key_len > 0)
        fusion_key_format_uniq(node->vendor, node->product, node->connection,
                               node->uniq, key, key_len);
    return true;
}

bool fusion_hotplug_scan(unsigned int mask, const char *name)
{
    if (!(mask & (IN_CREATE | IN_DELETE | IN_ATTRIB | IN_MOVED_FROM |
                  IN_MOVED_TO | IN_Q_OVERFLOW)))
        return false;
    if (!name || !name[0])
        return true;
    return strncmp(name, "event", 5) == 0;
}

void fusion_axis_sources(const struct fusion_absinfo *info,
                         uint16_t out[FUSION_AXIS_COUNT])
{
    bool trigger_brake;
    bool trigger_gas;
    bool z_is_trigger;

    if (!out)
        return;
    for (int i = 0; i < FUSION_AXIS_COUNT; i++)
        out[i] = FUSION_AXIS_NONE;
    if (!info)
        return;

    if (info[ABS_X].present)
        out[FUSION_AXIS_LX] = ABS_X;
    if (info[ABS_Y].present)
        out[FUSION_AXIS_LY] = ABS_Y;
    if (info[ABS_HAT0X].present)
        out[FUSION_AXIS_HATX] = ABS_HAT0X;
    if (info[ABS_HAT0Y].present)
        out[FUSION_AXIS_HATY] = ABS_HAT0Y;

    trigger_brake = info[ABS_BRAKE].present;
    trigger_gas = info[ABS_GAS].present;
    z_is_trigger = false;
    if (!trigger_brake && !trigger_gas && info[ABS_Z].present &&
        info[ABS_Z].minimum >= 0 &&
        (info[ABS_Z].maximum <= 255 ||
         (info[ABS_RX].present && info[ABS_RY].present))) {
        z_is_trigger = true;
        out[FUSION_AXIS_L2] = ABS_Z;
        trigger_brake = true;
        if (info[ABS_RZ].present) {
            out[FUSION_AXIS_R2] = ABS_RZ;
            trigger_gas = true;
        }
    }
    if (trigger_brake && info[ABS_BRAKE].present)
        out[FUSION_AXIS_L2] = ABS_BRAKE;
    if (trigger_gas && info[ABS_GAS].present)
        out[FUSION_AXIS_R2] = ABS_GAS;

    if (info[ABS_RX].present && info[ABS_RY].present) {
        out[FUSION_AXIS_RX] = ABS_RX;
        out[FUSION_AXIS_RY] = ABS_RY;
    } else if (!z_is_trigger && info[ABS_Z].present) {
        out[FUSION_AXIS_RX] = ABS_Z;
        if (info[ABS_RZ].present)
            out[FUSION_AXIS_RY] = ABS_RZ;
    }
}

/* --- settings parsing ----------------------------------------------------- */

static bool parse_code(const char *text, size_t len, uint16_t *out)
{
    char buf[16];
    char *end = NULL;
    long value;

    if (!text || len == 0 || len >= sizeof(buf))
        return false;
    memcpy(buf, text, len);
    buf[len] = '\0';
    errno = 0;
    value = strtol(buf, &end, 0);
    if (errno != 0 || end == buf || (end && *end != '\0'))
        return false;
    if (value <= 0 || value > KEY_MAX)
        return false;
    *out = (uint16_t)value;
    return true;
}

static const char *find_arrow(const char *text, size_t len)
{
    for (size_t i = 0; i + 1 < len; i++) {
        if (text[i] == '-' && text[i + 1] == '>')
            return text + i;
    }
    return NULL;
}

int fusion_parse_remap_list(const char *text, struct fusion_remap *out, int max)
{
    const char *p = text;
    int count = 0;

    if (!text || !out || max <= 0)
        return 0;
    while (*p && count < max) {
        const char *comma = strchr(p, ',');
        size_t len = comma ? (size_t)(comma - p) : strlen(p);
        const char *arrow = find_arrow(p, len);
        uint16_t from;
        uint16_t to;

        if (arrow && parse_code(p, (size_t)(arrow - p), &from) &&
            parse_code(arrow + 2, len - (size_t)(arrow - p) - 2, &to) &&
            from != to) {
            out[count].from = from;
            out[count].to = to;
            count++;
        }
        p = comma ? comma + 1 : NULL;
        if (!p)
            break;
    }
    return count;
}

void fusion_format_remap_list(const struct fusion_remap *map, int count,
                              char *buf, size_t len)
{
    size_t used = 0;

    if (!buf || len == 0)
        return;
    buf[0] = '\0';
    for (int i = 0; i < count; i++) {
        int n = snprintf(buf + used, len - used, "%s%u->%u",
                         i ? "," : "", map[i].from, map[i].to);

        if (n <= 0 || (size_t)n >= len - used)
            return;
        used += (size_t)n;
    }
}

static bool split_entry(const char *text, size_t len, char *key, size_t key_len,
                        const char **value, size_t *value_len)
{
    const char *eq = memchr(text, '=', len);
    size_t klen;

    if (!eq)
        return false;
    klen = (size_t)(eq - text);
    if (klen == 0 || klen >= key_len)
        return false;
    memcpy(key, text, klen);
    key[klen] = '\0';
    for (size_t i = 0; i < klen; i++) {
        unsigned char c = (unsigned char)key[i];

        if (c <= ' ' || c == ';' || c == '=')
            return false;
    }
    *value = eq + 1;
    *value_len = len - klen - 1;
    return true;
}

static int walk_entries(const char *text, void *ctx,
                        bool (*visit)(void *ctx, const char *key,
                                      const char *value, size_t value_len))
{
    const char *p = text;
    int accepted = 0;

    if (!text)
        return 0;
    while (*p) {
        const char *semi = strchr(p, ';');
        size_t len = semi ? (size_t)(semi - p) : strlen(p);
        char key[FUSION_KEY_MAX];
        const char *value;
        size_t value_len;

        if (len > 0 && split_entry(p, len, key, sizeof(key), &value, &value_len)) {
            if (visit(ctx, key, value, value_len))
                accepted++;
        }
        p = semi ? semi + 1 : NULL;
        if (!p)
            break;
    }
    return accepted;
}

struct layouts_ctx {
    struct fusion_pad_config *out;
    int max;
    int count;
};

static bool visit_layout(void *ctx, const char *key, const char *value,
                         size_t value_len)
{
    struct layouts_ctx *state = ctx;
    char text[32];
    enum fusion_layout layout;
    struct fusion_pad_config *entry;

    if (value_len == 0 || value_len >= sizeof(text) || state->count >= state->max)
        return false;
    memcpy(text, value, value_len);
    text[value_len] = '\0';
    if (!fusion_layout_parse(text, &layout))
        return false;
    entry = &state->out[state->count++];
    memset(entry, 0, sizeof(*entry));
    snprintf(entry->key, sizeof(entry->key), "%s", key);
    entry->layout = layout;
    return true;
}

int fusion_parse_layouts(const char *text, struct fusion_pad_config *out,
                         int max)
{
    struct layouts_ctx state;

    if (!out || max <= 0)
        return 0;
    memset(&state, 0, sizeof(state));
    state.out = out;
    state.max = max;
    return walk_entries(text, &state, visit_layout);
}

struct remap_ctx {
    struct fusion_pad_config *out;
    int max;
    int count;
};

static bool visit_remap(void *ctx, const char *key, const char *value,
                        size_t value_len)
{
    struct remap_ctx *state = ctx;
    struct fusion_remap map[FUSION_MAX_REMAP];
    char text[256];
    struct fusion_pad_config *entry;
    int count;

    if (value_len >= sizeof(text) || state->count >= state->max)
        return false;
    memcpy(text, value, value_len);
    text[value_len] = '\0';
    count = fusion_parse_remap_list(text, map, FUSION_MAX_REMAP);
    if (count <= 0)
        return false;
    entry = &state->out[state->count++];
    memset(entry, 0, sizeof(*entry));
    snprintf(entry->key, sizeof(entry->key), "%s", key);
    memcpy(entry->map, map, sizeof(map[0]) * (size_t)count);
    entry->map_count = count;
    return true;
}

int fusion_parse_remap(const char *text, struct fusion_pad_config *out, int max)
{
    struct remap_ctx state;

    if (!out || max <= 0)
        return 0;
    memset(&state, 0, sizeof(state));
    state.out = out;
    state.max = max;
    return walk_entries(text, &state, visit_remap);
}

/* --- settings & persistent config ----------------------------------------- */

void fusion_defaults(struct fusion_state *fs)
{
    if (!fs)
        return;
    memset(fs, 0, sizeof(*fs));
    for (int s = 0; s < FUSION_MAX_SLOTS; s++) {
        for (int i = 0; i < FUSION_AXIS_COUNT; i++)
            fs->slots[s].reported_abs[i] = INT_MIN;
    }
    fs->enabled = false;
    fs->separate_builtin = false;
}

static struct fusion_pad_config *config_find(struct fusion_state *fs,
                                             const char *key)
{
    if (!fs || !key)
        return NULL;
    for (int i = 0; i < fs->config_count; i++) {
        if (!strcmp(fs->configs[i].key, key))
            return &fs->configs[i];
    }
    return NULL;
}

static const struct fusion_pad_config *config_find_const(
    const struct fusion_state *fs, const char *key)
{
    if (!fs || !key)
        return NULL;
    for (int i = 0; i < fs->config_count; i++) {
        if (!strcmp(fs->configs[i].key, key))
            return &fs->configs[i];
    }
    return NULL;
}

static struct fusion_pad_config *config_create(struct fusion_state *fs,
                                               const char *key)
{
    struct fusion_pad_config *config = config_find(fs, key);

    if (config)
        return config;
    if (fs->config_count >= FUSION_MAX_CONFIGS || strlen(key) >= FUSION_KEY_MAX)
        return NULL;
    config = &fs->configs[fs->config_count++];
    memset(config, 0, sizeof(*config));
    snprintf(config->key, sizeof(config->key), "%s", key);
    config->layout = FUSION_LAYOUT_DEFAULT;
    config->pinned_slot = FUSION_SLOT_AUTO;
    return config;
}

/* Extract the legacy "vendor:product:conn" prefix from "vendor:product:conn:uniq~N". */
static void base_key_of(const char *key, char *out, size_t len)
{
    int colons = 0;
    size_t i = 0;

    if (!out || len == 0)
        return;
    out[0] = '\0';
    if (!key)
        return;
    for (; key[i] && i + 1 < len; i++) {
        if (key[i] == '~')
            break;
        if (key[i] == ':') {
            colons++;
            if (colons >= 3)
                break;
        }
        out[i] = key[i];
    }
    out[i] = '\0';
}

static struct fusion_pad_config *config_find_for_pad(struct fusion_state *fs,
                                                     const char *key)
{
    struct fusion_pad_config *config = config_find(fs, key);
    char base[FUSION_KEY_MAX];

    if (config)
        return config;
    base_key_of(key, base, sizeof(base));
    if (base[0] && strcmp(base, key) != 0)
        return config_find(fs, base);
    return NULL;
}

static void apply_config(struct fusion_state *fs)
{
    for (int i = 0; i < FUSION_MAX_PADS; i++) {
        struct fusion_pad *pad = &fs->pads[i];
        struct fusion_pad_config *config;

        if (!pad->present)
            continue;
        config = config_find_for_pad(fs, pad->key);
        pad->layout = config ? config->layout : FUSION_LAYOUT_DEFAULT;
        pad->map_count = config ? config->map_count : 0;
        if (config)
            memcpy(pad->map, config->map, sizeof(pad->map));
    }
}

static void config_merge(struct fusion_state *fs,
                         const struct fusion_pad_config *parsed)
{
    struct fusion_pad_config *config = config_find(fs, parsed->key);

    if (config) {
        if (parsed->layout != FUSION_LAYOUT_DEFAULT)
            config->layout = parsed->layout;
        if (parsed->map_count > 0) {
            config->map_count = parsed->map_count;
            memcpy(config->map, parsed->map, sizeof(config->map));
        }
        if (parsed->pinned_slot != FUSION_SLOT_AUTO)
            config->pinned_slot = parsed->pinned_slot;
        return;
    }
    if (fs->config_count >= FUSION_MAX_CONFIGS)
        return;
    fs->configs[fs->config_count++] = *parsed;
}

const char *fusion_config_path(void)
{
#ifdef ASHFALL_HOST
    static char path[4096];
    const char *dir = getenv("ASHFALL_CAL_DIR");

    if (!dir || !dir[0])
        return NULL;
    snprintf(path, sizeof(path), "%s/fusion.conf", dir);
    return path;
#else
    return FUSION_CONFIG_PATH;
#endif
}

bool fusion_config_load(struct fusion_state *fs)
{
    const char *path = fusion_config_path();
    FILE *file;
    char line[1024];

    if (!fs || !path)
        return false;
    file = fopen(path, "r");
    if (!file)
        return false;
    while (fgets(line, sizeof(line), file)) {
        char *tokens[6];
        int n = 0;
        char *save = NULL;

        for (char *tok = strtok_r(line, " \t\r\n", &save); tok && n < 6;
             tok = strtok_r(NULL, " \t\r\n", &save)) {
            tokens[n++] = tok;
        }
        if (n == 0 || tokens[0][0] == '#')
            continue;
        if (!strcmp(tokens[0], "pad") && n >= 4) {
            struct fusion_pad_config entry;
            enum fusion_layout layout;
            long slot_pin;
            char *end = NULL;

            if (strlen(tokens[1]) >= FUSION_KEY_MAX)
                continue;
            if (!fusion_layout_parse(tokens[2], &layout))
                continue;
            slot_pin = strtol(tokens[3], &end, 10);
            if (end == tokens[3] || (end && *end != '\0') ||
                slot_pin < 0 || slot_pin > FUSION_MAX_SLOTS)
                continue;
            memset(&entry, 0, sizeof(entry));
            snprintf(entry.key, sizeof(entry.key), "%s", tokens[1]);
            entry.layout = layout;
            entry.pinned_slot = (int)slot_pin;
            if (n >= 5 && strcmp(tokens[4], "-") != 0)
                entry.map_count = fusion_parse_remap_list(tokens[4], entry.map,
                                                          FUSION_MAX_REMAP);
            config_merge(fs, &entry);
        }
    }
    fclose(file);
    fs->config_file_loaded = true;
    apply_config(fs);
    return true;
}

bool fusion_config_save(const struct fusion_state *fs)
{
    const char *path = fusion_config_path();
    char tmp[4112];
    FILE *file;

    if (!fs || !path || strlen(path) + 5 >= sizeof(tmp))
        return false;
    snprintf(tmp, sizeof(tmp), "%s.tmp", path);
    file = fopen(tmp, "w");
    if (!file)
        return false;
    fprintf(file, "# AshFall GamepadFusion config\n");
    for (int i = 0; i < fs->config_count; i++) {
        const struct fusion_pad_config *c = &fs->configs[i];
        char mapbuf[512];

        if (c->layout == FUSION_LAYOUT_DEFAULT && c->map_count <= 0 &&
            c->pinned_slot == FUSION_SLOT_AUTO)
            continue;
        if (c->map_count > 0)
            fusion_format_remap_list(c->map, c->map_count, mapbuf, sizeof(mapbuf));
        else
            snprintf(mapbuf, sizeof(mapbuf), "-");
        fprintf(file, "pad %s %s %d %s\n", c->key,
                fusion_layout_name(c->layout), c->pinned_slot,
                mapbuf[0] ? mapbuf : "-");
    }
    if (fflush(file) != 0) {
        fclose(file);
        unlink(tmp);
        return false;
    }
    fclose(file);
    if (rename(tmp, path) != 0) {
        unlink(tmp);
        return false;
    }
    chmod(path, 0600);
    return true;
}

void fusion_settings_read(struct fusion_state *fs)
{
    char enabled[8];
    char separate[8];
    char layouts[512];
    char remap[512];
    struct fusion_pad_config parsed[FUSION_MAX_PADS];
    int count;
    bool changed = false;

    if (!fs)
        return;

    enabled[0] = '\0';
    prop_get_str(PROP_FUSION, enabled, sizeof(enabled));
    if (strcmp(enabled, fs->enabled_text) != 0) {
        snprintf(fs->enabled_text, sizeof(fs->enabled_text), "%s", enabled);
        fs->enabled = !strcmp(enabled, "1");
    }

    separate[0] = '\0';
    prop_get_str(PROP_FUSION_SEPARATE, separate, sizeof(separate));
    if (strcmp(separate, fs->separate_text) != 0) {
        bool sep = !strcmp(separate, "1");

        snprintf(fs->separate_text, sizeof(fs->separate_text), "%s", separate);
        fusion_set_separate_builtin(fs, sep);
    }

    layouts[0] = '\0';
    remap[0] = '\0';
    prop_get_str(PROP_FUSION_LAYOUTS, layouts, sizeof(layouts));
    prop_get_str(PROP_FUSION_REMAP, remap, sizeof(remap));
    if (!fs->prop_sync_done && fs->config_file_loaded) {
        snprintf(fs->layouts_text, sizeof(fs->layouts_text), "%s", layouts);
        snprintf(fs->remap_text, sizeof(fs->remap_text), "%s", remap);
        fs->prop_sync_done = true;
        return;
    }
    fs->prop_sync_done = true;
    if (strcmp(layouts, fs->layouts_text) != 0 ||
        strcmp(remap, fs->remap_text) != 0) {
        snprintf(fs->layouts_text, sizeof(fs->layouts_text), "%s", layouts);
        snprintf(fs->remap_text, sizeof(fs->remap_text), "%s", remap);
        if (!fs->config_file_loaded)
            fs->config_count = 0;
        memset(parsed, 0, sizeof(parsed));
        count = fusion_parse_layouts(layouts, parsed, FUSION_MAX_PADS);
        for (int i = 0; i < count; i++)
            config_merge(fs, &parsed[i]);
        memset(parsed, 0, sizeof(parsed));
        count = fusion_parse_remap(remap, parsed, FUSION_MAX_PADS);
        for (int i = 0; i < count; i++)
            config_merge(fs, &parsed[i]);
        changed = true;
    }
    if (changed)
        apply_config(fs);
}

void fusion_format_settings(const struct fusion_state *fs, char *layouts,
                            size_t layouts_len, char *remap, size_t remap_len)
{
    size_t used;
    bool first = true;

    if (!fs || !layouts || !remap || layouts_len == 0 || remap_len == 0)
        return;

    layouts[0] = '\0';
    remap[0] = '\0';
    used = 0;
    for (int i = 0; i < fs->config_count; i++) {
        const struct fusion_pad_config *config = &fs->configs[i];
        int n;

        if (config->layout == FUSION_LAYOUT_DEFAULT)
            continue;
        n = snprintf(layouts + used, layouts_len - used, "%s%s=%s",
                     first ? "" : ";", config->key,
                     fusion_layout_name(config->layout));
        if (n <= 0 || (size_t)n >= layouts_len - used)
            break;
        used += (size_t)n;
        first = false;
    }

    used = 0;
    first = true;
    for (int i = 0; i < fs->config_count; i++) {
        const struct fusion_pad_config *config = &fs->configs[i];
        char list[256];
        int n;

        if (config->map_count <= 0)
            continue;
        fusion_format_remap_list(config->map, config->map_count, list,
                                 sizeof(list));
        n = snprintf(remap + used, remap_len - used, "%s%s=%s",
                     first ? "" : ";", config->key, list);
        if (n <= 0 || (size_t)n >= remap_len - used)
            break;
        used += (size_t)n;
        first = false;
    }
}

bool fusion_set_layout(struct fusion_state *fs, const char *key,
                       enum fusion_layout layout)
{
    struct fusion_pad_config *config;

    if (!fs || !key || !key[0] || layout >= FUSION_LAYOUT_COUNT)
        return false;
    config = config_create(fs, key);
    if (!config)
        return false;
    config->layout = layout;
    apply_config(fs);
    fusion_refresh(fs);
    return true;
}

bool fusion_set_remap(struct fusion_state *fs, const char *key,
                      const char *map_text)
{
    struct fusion_pad_config *config;
    struct fusion_remap map[FUSION_MAX_REMAP];
    int count;

    if (!fs || !key || !key[0] || !map_text)
        return false;
    config = config_create(fs, key);
    if (!config)
        return false;
    count = fusion_parse_remap_list(map_text, map, FUSION_MAX_REMAP);
    memset(config->map, 0, sizeof(config->map));
    memcpy(config->map, map, sizeof(map[0]) * (size_t)count);
    config->map_count = count;
    apply_config(fs);
    fusion_refresh(fs);
    return true;
}

static bool axis_is_trigger(int slot)
{
    return slot == FUSION_AXIS_L2 || slot == FUSION_AXIS_R2;
}

static void axis_target_range(int slot, int *minimum, int *maximum)
{
    if (axis_is_trigger(slot)) {
        *minimum = 0;
        *maximum = 255;
        return;
    }
    if (slot == FUSION_AXIS_HATX || slot == FUSION_AXIS_HATY) {
        *minimum = -1;
        *maximum = 1;
        return;
    }
    *minimum = -32768;
    *maximum = 32767;
}

static int scale_linear(int value, int src_min, int src_max, int dst_min,
                        int dst_max)
{
    long long span = (long long)src_max - src_min;
    long long out;

    if (span <= 0)
        return value;
    out = (long long)dst_min +
          ((long long)(value - src_min) * (dst_max - dst_min)) / span;
    if (out < dst_min)
        out = dst_min;
    if (out > dst_max)
        out = dst_max;
    return (int)out;
}

static int scale_centred(int value, int src_min, int src_max, int dst_min,
                         int dst_max)
{
    int centre = src_min + (src_max - src_min) / 2;

    if (src_max <= src_min)
        return value;
    if (value <= centre) {
        if (centre == src_min)
            return dst_min;
        return scale_linear(value, src_min, centre, dst_min, 0);
    }
    if (src_max == centre)
        return dst_max;
    return scale_linear(value, centre, src_max, 0, dst_max);
}

/* --- pointer-owned inputs (#250.1) ---------------------------------------- */

bool fusion_slot_pointer_owned(int slot)
{
    return slot == FUSION_AXIS_LX || slot == FUSION_AXIS_LY ||
           slot == FUSION_AXIS_RX || slot == FUSION_AXIS_RY ||
           slot == FUSION_AXIS_R2;
}

bool fusion_event_pointer_owned(uint16_t type, uint16_t code, int axis_slot)
{
    if (type == EV_KEY)
        return code == FUSION_POINTER_OWNED_KEY;
    if (type == EV_ABS)
        return axis_slot >= 0 && fusion_slot_pointer_owned(axis_slot);
    return false;
}

void fusion_slot_axis_range(int slot, int *minimum, int *maximum)
{
    axis_target_range(slot, minimum, maximum);
}

int32_t fusion_pad_rescale(const struct fusion_absinfo *src, int slot,
                           int32_t value)
{
    int dst_min;
    int dst_max;
    int32_t scaled;

    axis_target_range(slot, &dst_min, &dst_max);
    if (!src || !src->present ||
        (src->minimum == dst_min && src->maximum == dst_max)) {
        scaled = value;
    } else if (axis_is_trigger(slot)) {
        scaled = scale_linear(value, src->minimum, src->maximum, dst_min,
                              dst_max);
    } else {
        scaled = scale_centred(value, src->minimum, src->maximum, dst_min,
                               dst_max);
    }
    if (scaled < dst_min)
        return dst_min;
    if (scaled > dst_max)
        return dst_max;
    return scaled;
}

/* --- slot assignment helpers (#299) --------------------------------------- */

int fusion_slot_pad_count(const struct fusion_state *fs, int slot,
                          bool external_only)
{
    int count = 0;

    if (!fs || slot < 0 || slot >= FUSION_MAX_SLOTS)
        return 0;
    for (int i = 0; i < FUSION_MAX_PADS; i++) {
        if (!fs->pads[i].present || fs->pads[i].slot != slot)
            continue;
        if (external_only && fs->pads[i].connection == FUSION_CONN_MCU)
            continue;
        count++;
    }
    return count;
}

bool fusion_slot_is_warm(const struct fusion_state *fs, int slot)
{
    if (!fs || slot <= 0 || slot >= FUSION_MAX_SLOTS)
        return false;
    return fs->slots[slot].active &&
           fusion_slot_pad_count(fs, slot, false) == 0;
}

static bool slot_has_mcu(const struct fusion_state *fs, int slot)
{
    for (int i = 0; i < FUSION_MAX_PADS; i++) {
        if (fs->pads[i].present &&
            fs->pads[i].connection == FUSION_CONN_MCU &&
            fs->pads[i].slot == slot)
            return true;
    }
    return false;
}

static bool slot_eligible_for_auto_ext(const struct fusion_state *fs, int slot)
{
    if (slot < 0 || slot >= FUSION_MAX_SLOTS)
        return false;
    if (fs->separate_builtin && (slot == 0 || slot_has_mcu(fs, slot)))
        return false;
    return true;
}

static int find_vacant_external_slot(const struct fusion_state *fs,
                                     const char *prefer_key)
{
    int best_slot = -1;
    int best_count = FUSION_MAX_PADS + 1;

    if (prefer_key && prefer_key[0]) {
        for (int s = 0; s < FUSION_MAX_SLOTS; s++) {
            if (!slot_eligible_for_auto_ext(fs, s))
                continue;
            if (fs->slots[s].active &&
                fusion_slot_pad_count(fs, s, true) == 0 &&
                strcmp(fs->slots[s].warm_key, prefer_key) == 0)
                return s;
        }
    }

    for (int s = 0; s < FUSION_MAX_SLOTS; s++) {
        if (!slot_eligible_for_auto_ext(fs, s))
            continue;
        if (fusion_slot_pad_count(fs, s, true) == 0)
            return s;
    }

    /* All eligible slots already have an external pad; pick least loaded. */
    for (int s = 0; s < FUSION_MAX_SLOTS; s++) {
        int c;

        if (!slot_eligible_for_auto_ext(fs, s))
            continue;
        c = fusion_slot_pad_count(fs, s, false);
        if (c < best_count) {
            best_count = c;
            best_slot = s;
        }
    }
    return best_slot >= 0 ? best_slot : 0;
}

static void displace_unpinned_external(struct fusion_state *fs, int slot,
                                       const struct fusion_pad *except)
{
    for (int i = 0; i < FUSION_MAX_PADS; i++) {
        struct fusion_pad *other = &fs->pads[i];
        int next;

        if (!other->present || other == except)
            continue;
        if (other->connection == FUSION_CONN_MCU || other->pinned ||
            other->slot != slot)
            continue;
        /* Temporarily move other off `slot` so search skips `slot`. */
        other->slot = -1;
        next = find_vacant_external_slot(fs, NULL);
        if (next == slot) {
            for (int s = 0; s < FUSION_MAX_SLOTS; s++) {
                if (s != slot && slot_eligible_for_auto_ext(fs, s)) {
                    next = s;
                    break;
                }
            }
        }
        other->slot = next >= 0 ? next : slot;
        fs->slots[other->slot].active = true;
        fs->slots[other->slot].warm_key[0] = '\0';
        fusion_refresh_slot(fs, other->slot);
    }
}

static void reassign_unpinned_external(struct fusion_state *fs)
{
    int old_slots[FUSION_MAX_PADS];

    for (int i = 0; i < FUSION_MAX_PADS; i++) {
        old_slots[i] = fs->pads[i].slot;
        if (fs->pads[i].present &&
            fs->pads[i].connection != FUSION_CONN_MCU &&
            !fs->pads[i].pinned) {
            fs->pads[i].slot = -1;
        }
    }
    for (int i = 0; i < FUSION_MAX_PADS; i++) {
        struct fusion_pad *pad = &fs->pads[i];

        if (!pad->present || pad->connection == FUSION_CONN_MCU ||
            pad->pinned)
            continue;
        pad->slot = find_vacant_external_slot(fs, NULL);
        fs->slots[pad->slot].active = true;
        fs->slots[pad->slot].warm_key[0] = '\0';
        if (old_slots[i] != pad->slot) {
            if (old_slots[i] >= 0 && old_slots[i] < FUSION_MAX_SLOTS)
                fusion_refresh_slot(fs, old_slots[i]);
            fusion_refresh_slot(fs, pad->slot);
        }
    }
    for (int s = 1; s < FUSION_MAX_SLOTS; s++) {
        if (fusion_slot_pad_count(fs, s, false) == 0 &&
            !fs->slots[s].warm_key[0]) {
            fs->slots[s].active = false;
        }
    }
}

void fusion_set_separate_builtin(struct fusion_state *fs, bool separate)
{
    if (!fs || fs->separate_builtin == separate)
        return;
    fs->separate_builtin = separate;
    reassign_unpinned_external(fs);
}

bool fusion_set_pad_slot(struct fusion_state *fs, const char *key,
                         int slot_1based)
{
    int idx;
    struct fusion_pad *pad;
    struct fusion_pad_config *config;
    int old_slot;
    int target;

    if (!fs || !key || !key[0] ||
        slot_1based < 0 || slot_1based > FUSION_MAX_SLOTS)
        return false;
    config = config_create(fs, key);
    if (!config)
        return false;
    config->pinned_slot = slot_1based;

    idx = fusion_pad_index(fs, key);
    if (idx < 0)
        return true;

    pad = &fs->pads[idx];
    old_slot = pad->slot;
    if (slot_1based == FUSION_SLOT_AUTO) {
        pad->pinned = false;
        if (pad->connection == FUSION_CONN_MCU) {
            target = 0;
        } else {
            pad->slot = -1;
            target = find_vacant_external_slot(fs, NULL);
        }
    } else {
        target = slot_1based - 1;
        pad->pinned = true;
        if (pad->connection != FUSION_CONN_MCU && old_slot != target) {
            /* If another external pad is already in `target`, move it to
             * `old_slot` (swap) so two players don't silently collide. */
            for (int i = 0; i < FUSION_MAX_PADS; i++) {
                struct fusion_pad *other = &fs->pads[i];

                if (!other->present || other == pad ||
                    other->connection == FUSION_CONN_MCU ||
                    other->slot != target)
                    continue;
                other->slot = old_slot;
                if (other->pinned) {
                    struct fusion_pad_config *oc = config_find(fs, other->key);

                    other->pinned = false;
                    if (oc)
                        oc->pinned_slot = FUSION_SLOT_AUTO;
                }
                break;
            }
        }
    }

    pad->slot = target;
    fs->slots[target].active = true;
    fs->slots[target].warm_key[0] = '\0';
    if (old_slot >= 1 && old_slot < FUSION_MAX_SLOTS && old_slot != target &&
        fusion_slot_pad_count(fs, old_slot, false) == 0 &&
        !fs->slots[old_slot].warm_key[0]) {
        fs->slots[old_slot].active = false;
    }
    if (old_slot >= 0 && old_slot < FUSION_MAX_SLOTS)
        fusion_refresh_slot(fs, old_slot);
    fusion_refresh_slot(fs, target);
    return true;
}

bool fusion_swap_pads(struct fusion_state *fs, const char *key_a,
                      const char *key_b)
{
    int ia;
    int ib;
    int sa;
    int sb;

    if (!fs || !key_a || !key_b)
        return false;
    ia = fusion_pad_index(fs, key_a);
    ib = fusion_pad_index(fs, key_b);
    if (ia < 0 || ib < 0 || ia == ib)
        return false;
    sa = fs->pads[ia].slot;
    sb = fs->pads[ib].slot;
    fs->pads[ia].slot = sb;
    fs->pads[ib].slot = sa;
    if (fs->pads[ia].pinned) {
        struct fusion_pad_config *ca = config_create(fs, fs->pads[ia].key);

        if (ca)
            ca->pinned_slot = sb + 1;
    }
    if (fs->pads[ib].pinned) {
        struct fusion_pad_config *cb = config_create(fs, fs->pads[ib].key);

        if (cb)
            cb->pinned_slot = sa + 1;
    }
    fs->slots[sa].active = true;
    fs->slots[sb].active = true;
    fusion_refresh_slot(fs, sa);
    fusion_refresh_slot(fs, sb);
    return true;
}

int fusion_clear_idle_slots(struct fusion_state *fs)
{
    int cleared = 0;

    if (!fs)
        return 0;
    for (int s = 1; s < FUSION_MAX_SLOTS; s++) {
        if (!fs->slots[s].active)
            continue;
        if (fusion_slot_pad_count(fs, s, false) > 0)
            continue;
        fs->slots[s].active = false;
        fs->slots[s].warm_key[0] = '\0';
        fs->slots[s].l2_digital = false;
        fs->slots[s].r2_digital = false;
        memset(fs->slots[s].reported_keys, 0, sizeof(fs->slots[s].reported_keys));
        for (int a = 0; a < FUSION_AXIS_COUNT; a++)
            fs->slots[s].reported_abs[a] = INT_MIN;
        cleared++;
    }
    return cleared;
}

/* --- pad registry --------------------------------------------------------- */

int fusion_pad_index(const struct fusion_state *fs, const char *key)
{
    if (!fs || !key)
        return -1;
    for (int i = 0; i < FUSION_MAX_PADS; i++) {
        if (fs->pads[i].present && !strcmp(fs->pads[i].key, key))
            return i;
    }
    return -1;
}

static void unique_key(const struct fusion_state *fs, const char *key,
                       char *buf, size_t len)
{
    snprintf(buf, len, "%s", key);
    for (int n = 2; n < 100 && fusion_pad_index(fs, buf) >= 0; n++)
        snprintf(buf, len, "%.*s~%d", FUSION_KEY_MAX - 6, key, n);
}

struct fusion_pad *fusion_pad_add(struct fusion_state *fs, const char *key,
                                  const char *name,
                                  enum fusion_connection connection,
                                  int64_t now_ms)
{
    struct fusion_pad *pad = NULL;
    struct fusion_pad_config *config;
    char unique[FUSION_KEY_MAX];

    if (!fs || !key || !key[0] || fs->pad_count >= FUSION_MAX_PADS)
        return NULL;
    unique_key(fs, key, unique, sizeof(unique));
    for (int i = 0; i < FUSION_MAX_PADS; i++) {
        if (!fs->pads[i].present) {
            pad = &fs->pads[i];
            break;
        }
    }
    if (!pad)
        return NULL;

    memset(pad, 0, sizeof(*pad));
    pad->present = true;
    pad->slot = -1;
    snprintf(pad->key, sizeof(pad->key), "%s", unique);
    snprintf(pad->name, sizeof(pad->name), "%s", name ? name : unique);
    pad->connection = connection;
    pad->last_seen_ms = now_ms;
    fs->pad_count++;

    config = config_find(fs, pad->key);
    if (!config) {
        char base[FUSION_KEY_MAX];

        /* Exact match first; only fall back to base key for layout/remap on
         * legacy configs, never for slot pinning across identical pads. */
        base_key_of(pad->key, base, sizeof(base));
        if (base[0] && strcmp(base, pad->key) != 0)
            config = config_find(fs, base);
        if (!config)
            config = config_find(fs, key);
        if (!config)
            config = config_create(fs, pad->key);
    }
    if (config) {
        pad->layout = config->layout;
        pad->map_count = config->map_count;
        memcpy(pad->map, config->map, sizeof(pad->map));
    }

    if (config && config->pinned_slot >= 1 &&
        config->pinned_slot <= FUSION_MAX_SLOTS &&
        !strcmp(config->key, pad->key)) {
        pad->slot = config->pinned_slot - 1;
        pad->pinned = true;
        if (connection != FUSION_CONN_MCU)
            displace_unpinned_external(fs, pad->slot, pad);
    } else if (connection == FUSION_CONN_MCU) {
        pad->slot = 0;
        pad->pinned = false;
    } else {
        pad->slot = find_vacant_external_slot(fs, pad->key);
        pad->pinned = false;
    }
    fs->slots[pad->slot].active = true;
    if (connection != FUSION_CONN_MCU)
        fs->slots[pad->slot].warm_key[0] = '\0';

    for (int slot = 0; slot < FUSION_AXIS_COUNT; slot++)
        axis_target_range(slot, &pad->abs_min[slot], &pad->abs_max[slot]);
    fusion_refresh_slot(fs, pad->slot);
    return pad;
}

void fusion_pad_set_axis_range(struct fusion_state *fs, int index, int slot,
                               int minimum, int maximum)
{
    struct fusion_pad *pad;

    if (!fs || index < 0 || index >= FUSION_MAX_PADS)
        return;
    if (slot < 0 || slot >= FUSION_AXIS_COUNT)
        return;
    pad = &fs->pads[index];
    if (!pad->present || maximum <= minimum)
        return;
    pad->abs_min[slot] = minimum;
    pad->abs_max[slot] = maximum;
}

bool fusion_pad_remove(struct fusion_state *fs, const char *key)
{
    int index = fusion_pad_index(fs, key);
    int old_slot;
    bool was_ext;
    char old_key[FUSION_KEY_MAX];

    if (index < 0)
        return false;
    old_slot = fs->pads[index].slot;
    was_ext = fs->pads[index].connection != FUSION_CONN_MCU;
    snprintf(old_key, sizeof(old_key), "%s", fs->pads[index].key);

    memset(&fs->pads[index], 0, sizeof(fs->pads[index]));
    fs->pads[index].present = false;
    if (fs->pad_count > 0)
        fs->pad_count--;

    if (was_ext && old_slot >= 1 && old_slot < FUSION_MAX_SLOTS &&
        fusion_slot_pad_count(fs, old_slot, false) == 0) {
        /* Keep P2..P4 warm across brief disconnects so emulators do not lose
         * or scramble player ports mid-game. */
        fs->slots[old_slot].active = true;
        snprintf(fs->slots[old_slot].warm_key,
                 sizeof(fs->slots[old_slot].warm_key), "%s", old_key);
    }
    fusion_refresh_slot(fs, old_slot);
    return true;
}

void fusion_pad_clear(struct fusion_state *fs, int index)
{
    struct fusion_pad *pad;

    if (!fs || index < 0 || index >= FUSION_MAX_PADS)
        return;
    pad = &fs->pads[index];
    if (!pad->present)
        return;
    memset(pad->keys, 0, sizeof(pad->keys));
    memset(pad->abs, 0, sizeof(pad->abs));
    for (int i = 0; i < FUSION_AXIS_COUNT; i++)
        pad->abs_seq[i] = 0;
    fusion_refresh_slot(fs, pad->slot);
}

void fusion_clear_pads(struct fusion_state *fs)
{
    if (!fs)
        return;
    for (int i = 0; i < FUSION_MAX_PADS; i++) {
        memset(&fs->pads[i], 0, sizeof(fs->pads[i]));
        fs->pads[i].present = false;
    }
    fs->pad_count = 0;
    for (int s = 0; s < FUSION_MAX_SLOTS; s++) {
        fs->slots[s].active = false;
        fs->slots[s].warm_key[0] = '\0';
        fs->slots[s].l2_digital = false;
        fs->slots[s].r2_digital = false;
    }
}

/* --- merge --------------------------------------------------------------- */

static void set_pad_key(struct fusion_pad *pad, uint16_t code, bool down)
{
    if (code > KEY_MAX)
        return;
    if (down)
        pad->keys[code / 32] |= 1u << (code % 32);
    else
        pad->keys[code / 32] &= ~(1u << (code % 32));
}

void fusion_pad_consume_pointer_inputs(struct fusion_state *fs, int index)
{
    struct fusion_pad *pad;
    bool changed = false;

    if (!fs || index < 0 || index >= FUSION_MAX_PADS)
        return;
    pad = &fs->pads[index];
    if (!pad->present)
        return;
    for (int slot = 0; slot < FUSION_AXIS_COUNT; slot++) {
        if (fusion_slot_pointer_owned(slot) && pad->abs[slot] != 0) {
            pad->abs[slot] = 0;
            changed = true;
        }
    }
    if ((pad->keys[FUSION_POINTER_OWNED_KEY / 32] >>
         (FUSION_POINTER_OWNED_KEY % 32)) & 1) {
        set_pad_key(pad, FUSION_POINTER_OWNED_KEY, false);
        changed = true;
    }
    if (!changed)
        return;
    fusion_refresh_slot(fs, pad->slot);
}

void fusion_key_event(struct fusion_state *fs, int index, uint16_t code,
                      int32_t value)
{
    struct fusion_pad *pad;

    if (!fs || index < 0 || index >= FUSION_MAX_PADS)
        return;
    pad = &fs->pads[index];
    if (!pad->present)
        return;
    set_pad_key(pad, code, value != 0);
    pad->last_seen_ms = ah_now_ms();
}

void fusion_abs_event(struct fusion_state *fs, int index, int slot,
                      int32_t value, int64_t now_ms)
{
    struct fusion_pad *pad;
    struct fusion_absinfo src;
    int32_t clamped;

    if (!fs || index < 0 || index >= FUSION_MAX_PADS)
        return;
    if (slot < 0 || slot >= FUSION_AXIS_COUNT)
        return;
    pad = &fs->pads[index];
    if (!pad->present)
        return;
    src.present = true;
    src.minimum = pad->abs_min[slot];
    src.maximum = pad->abs_max[slot];
    clamped = fusion_pad_rescale(&src, slot, value);

    pad->abs[slot] = clamped;
    pad->abs_seq[slot] = ++fs->seq;
    pad->last_seen_ms = now_ms;
}

static void merge_slot_state(const struct fusion_state *fs, int slot,
                             uint32_t *keys, int *abs)
{
    int64_t best_seq[FUSION_AXIS_COUNT];

    memset(keys, 0, sizeof(uint32_t) * FUSION_KEY_WORDS);
    for (int a = 0; a < FUSION_AXIS_COUNT; a++) {
        abs[a] = 0;
        best_seq[a] = 0;
    }

    for (int i = 0; i < FUSION_MAX_PADS; i++) {
        const struct fusion_pad *pad = &fs->pads[i];

        if (!pad->present || pad->slot != slot)
            continue;
        for (int w = 0; w < FUSION_KEY_WORDS; w++) {
            uint32_t bits = pad->keys[w];

            while (bits) {
                int bit = __builtin_ctz(bits);
                uint16_t code = (uint16_t)(w * 32 + bit);
                uint16_t mapped = fusion_map_code(pad, code);

                bits &= bits - 1;
                if (slot > 0 &&
                    (mapped == KEY_HOMEPAGE || mapped == KEY_BACK))
                    continue; /* system nav keys restricted to P1 in multi-player */
                if (mapped <= KEY_MAX)
                    keys[mapped / 32] |= 1u << (mapped % 32);
            }
        }
        for (int a = 0; a < FUSION_AXIS_COUNT; a++) {
            int value = pad->abs[a];

            if (axis_is_trigger(a)) {
                if (value > abs[a])
                    abs[a] = value;
            } else if (value != 0 && pad->abs_seq[a] > best_seq[a]) {
                best_seq[a] = pad->abs_seq[a];
                abs[a] = value;
            }
        }
    }
}

static void apply_trigger_mode_slot(struct fusion_state *fs, int slot,
                                    uint32_t *keys, int *abs)
{
    struct fusion_slot *st = &fs->slots[slot];
    bool raw_l2 = (keys[BTN_TL2 / 32] >> (BTN_TL2 % 32)) & 1;
    bool raw_r2 = (keys[BTN_TR2 / 32] >> (BTN_TR2 % 32)) & 1;
    bool dig_l2;
    bool dig_r2;

    if (raw_l2 && abs[FUSION_AXIS_L2] == 0)
        abs[FUSION_AXIS_L2] = 255;
    if (raw_r2 && abs[FUSION_AXIS_R2] == 0)
        abs[FUSION_AXIS_R2] = 255;

    st->l2_digital = trigger_digital_hysteresis(abs[FUSION_AXIS_L2],
                                                st->l2_digital);
    st->r2_digital = trigger_digital_hysteresis(abs[FUSION_AXIS_R2],
                                                st->r2_digital);
    dig_l2 = raw_l2 || st->l2_digital;
    dig_r2 = raw_r2 || st->r2_digital;

    if (fs->trigger_mode == TRIGGER_MODE_ANALOG) {
        keys[BTN_TL2 / 32] &= ~(1u << (BTN_TL2 % 32));
        keys[BTN_TR2 / 32] &= ~(1u << (BTN_TR2 % 32));
    } else {
        if (dig_l2)
            keys[BTN_TL2 / 32] |= 1u << (BTN_TL2 % 32);
        else
            keys[BTN_TL2 / 32] &= ~(1u << (BTN_TL2 % 32));
        if (dig_r2)
            keys[BTN_TR2 / 32] |= 1u << (BTN_TR2 % 32);
        else
            keys[BTN_TR2 / 32] &= ~(1u << (BTN_TR2 % 32));
        if (fs->trigger_mode == TRIGGER_MODE_DIGITAL) {
            abs[FUSION_AXIS_L2] = 0;
            abs[FUSION_AXIS_R2] = 0;
        }
    }
}

int fusion_flush_slot(struct fusion_state *fs, int slot, session_emit_fn emit,
                      void *ctx)
{
    uint32_t keys[FUSION_KEY_WORDS];
    int abs[FUSION_AXIS_COUNT];
    struct fusion_slot *st;
    int emitted = 0;

    if (!fs || !emit || slot < 0 || slot >= FUSION_MAX_SLOTS)
        return 0;
    st = &fs->slots[slot];
    merge_slot_state(fs, slot, keys, abs);
    apply_trigger_mode_slot(fs, slot, keys, abs);

    for (int w = 0; w < FUSION_KEY_WORDS; w++) {
        uint32_t diff = keys[w] ^ st->reported_keys[w];

        st->reported_keys[w] = keys[w];
        while (diff) {
            int bit = __builtin_ctz(diff);
            uint16_t code = (uint16_t)(w * 32 + bit);

            diff &= diff - 1;
            emit(ctx, EV_KEY, code, (keys[w] >> bit) & 1);
            emitted++;
        }
    }
    for (int a = 0; a < FUSION_AXIS_COUNT; a++) {
        if (st->reported_abs[a] == abs[a])
            continue;
        emit(ctx, EV_ABS, fusion_axis_codes[a], abs[a]);
        st->reported_abs[a] = abs[a];
        emitted++;
    }
    if (emitted > 0)
        emit(ctx, EV_SYN, SYN_REPORT, 0);
    return emitted;
}

int fusion_flush(struct fusion_state *fs, session_emit_fn emit, void *ctx)
{
    return fusion_flush_slot(fs, 0, emit, ctx);
}

void fusion_refresh_slot(struct fusion_state *fs, int slot)
{
    if (!fs || slot < 0 || slot >= FUSION_MAX_SLOTS)
        return;
    for (int a = 0; a < FUSION_AXIS_COUNT; a++)
        fs->slots[slot].reported_abs[a] = INT_MIN;
}

void fusion_refresh(struct fusion_state *fs)
{
    if (!fs)
        return;
    for (int s = 0; s < FUSION_MAX_SLOTS; s++)
        fusion_refresh_slot(fs, s);
}

void fusion_reset_slot_reported(struct fusion_state *fs, int slot)
{
    if (!fs || slot < 0 || slot >= FUSION_MAX_SLOTS)
        return;
    memset(fs->slots[slot].reported_keys, 0,
           sizeof(fs->slots[slot].reported_keys));
    fs->slots[slot].l2_digital = false;
    fs->slots[slot].r2_digital = false;
    fusion_refresh_slot(fs, slot);
}

void fusion_reset_reported(struct fusion_state *fs)
{
    if (!fs)
        return;
    for (int s = 0; s < FUSION_MAX_SLOTS; s++)
        fusion_reset_slot_reported(fs, s);
}

void fusion_set_trigger_mode(struct fusion_state *fs, enum trigger_mode mode)
{
    if (!fs || fs->trigger_mode == mode)
        return;
    fs->trigger_mode = mode;
    fusion_refresh(fs);
}

int fusion_release_slot(struct fusion_state *fs, int slot, session_emit_fn emit,
                        void *ctx)
{
    struct fusion_slot *st;

    if (!fs || !emit || slot < 0 || slot >= FUSION_MAX_SLOTS)
        return 0;
    st = &fs->slots[slot];
    st->l2_digital = false;
    st->r2_digital = false;
    return session_release_bits(st->reported_keys, FUSION_KEY_WORDS,
                                st->reported_abs, fusion_axis_codes,
                                FUSION_AXIS_COUNT, emit, ctx);
}

int fusion_release(struct fusion_state *fs, session_emit_fn emit, void *ctx)
{
    return fusion_release_slot(fs, 0, emit, ctx);
}

/* --- status --------------------------------------------------------------- */

static void sanitize_name(const char *in, char *out, size_t len)
{
    size_t used = 0;

    if (!out || len == 0)
        return;
    out[0] = '\0';
    if (!in)
        return;
    for (size_t i = 0; in[i] && used + 1 < len; i++) {
        unsigned char c = (unsigned char)in[i];

        out[used++] = (c < 0x20 || c == 0x7f) ? ' ' : (char)c;
    }
    out[used] = '\0';
}

size_t fusion_status_format(const struct fusion_state *fs, int64_t now_ms,
                            char *buf, size_t len)
{
    size_t used;
    int n;

    if (!buf || len == 0)
        return 0;
    buf[0] = '\0';
    if (!fs)
        return 0;

    used = (size_t)snprintf(buf, len, "OK FUSION %d PADS %d\n",
                            fs->enabled ? 1 : 0, fs->pad_count);
    if (used >= len)
        return len - 1;

    n = snprintf(buf + used, len - used, "MODE SEPARATE %d\n",
                 fs->separate_builtin ? 1 : 0);
    if (n > 0 && (size_t)n < len - used)
        used += (size_t)n;

    for (int s = 0; s < FUSION_MAX_SLOTS && used + 1 < len; s++) {
        const char *state = "OFF";

        if (fs->enabled && fs->slots[s].active)
            state = fusion_slot_pad_count(fs, s, false) > 0 ? "ACTIVE" : "WARM";
        n = snprintf(buf + used, len - used, "SLOT %d %s\n", s + 1, state);
        if (n <= 0 || (size_t)n >= len - used)
            return len - 1;
        used += (size_t)n;
    }

    for (int i = 0; i < FUSION_MAX_PADS && used + 1 < len; i++) {
        const struct fusion_pad *pad = &fs->pads[i];
        const struct fusion_pad_config *cfg;
        char mapbuf[256];

        if (!pad->present)
            continue;
        cfg = config_find_const(fs, pad->key);
        if (pad->map_count > 0)
            fusion_format_remap_list(pad->map, pad->map_count, mapbuf,
                                     sizeof(mapbuf));
        else if (cfg && cfg->map_count > 0)
            fusion_format_remap_list(cfg->map, cfg->map_count, mapbuf,
                                     sizeof(mapbuf));
        else
            snprintf(mapbuf, sizeof(mapbuf), "-");
        n = snprintf(buf + used, len - used, "PADMETA %s %d %d %s\n",
                     pad->key, pad->slot + 1, pad->pinned ? 1 : 0,
                     mapbuf[0] ? mapbuf : "-");
        if (n <= 0 || (size_t)n >= len - used)
            return len - 1;
        used += (size_t)n;
    }

    for (int i = 0; i < FUSION_MAX_PADS && used + 1 < len; i++) {
        const struct fusion_pad *pad = &fs->pads[i];
        char name[FUSION_NAME_MAX];
        int64_t age;

        if (!pad->present)
            continue;
        age = now_ms - pad->last_seen_ms;
        if (age < 0)
            age = 0;
        sanitize_name(pad->name, name, sizeof(name));
        n = snprintf(buf + used, len - used, "PAD %s %s %lld %s\n", pad->key,
                     fusion_layout_name(pad->layout), (long long)age, name);
        if (n <= 0)
            break;
        if ((size_t)n >= len - used)
            return len - 1;
        used += (size_t)n;
    }
    return used;
}
