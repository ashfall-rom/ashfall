/*
 * Host-side tests for the AshFall RP5 input extensions: calibration load
 * order, validation, deadzone math and the control socket protocol.
 *
 * SPDX-License-Identifier: Apache-2.0
 */
#include "calib.h"
#include "control.h"
#include "fusion.h"
#include "input.h"
#include "mapping.h"
#include "plat.h"
#include "pointer.h"
#include "session.h"
#include "shadow.h"
#include "syskey.h"
#include "uinput_dev.h"

#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <poll.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/inotify.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <unistd.h>

static int g_failures;

#define CHECK(cond)                                                            \
    do {                                                                       \
        if (!(cond)) {                                                         \
            fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);    \
            g_failures++;                                                      \
        }                                                                      \
    } while (0)

#define CHECK_EQ(a, b)                                                         \
    do {                                                                       \
        long _a = (long)(a), _b = (long)(b);                                    \
        if (_a != _b) {                                                        \
            fprintf(stderr, "FAIL %s:%d: %s == %ld, want %ld\n", __FILE__,     \
                    __LINE__, #a, _a, _b);                                     \
            g_failures++;                                                      \
        }                                                                      \
    } while (0)

static char g_dir[PATH_MAX];
static char g_socket[100];

#define FACTORY_TEXT                                                           \
    "left_x_center=130.0\nleft_x_min=-1100.0\nleft_x_max=1200.0\n"            \
    "left_y_center=40.0\nleft_y_min=-1150.0\nleft_y_max=1180.0\n"             \
    "right_x_center=90.0\nright_x_min=-1120.0\nright_x_max=1220.0\n"          \
    "right_y_center=-10.0\nright_y_min=-1170.0\nright_y_max=1190.0\n"         \
    "l2_min=100.0\nl2_max=1200.0\nr2_min=10.0\nr2_max=1300.0\n"

static void write_file(const char *path, const char *text)
{
    FILE *file = fopen(path, "w");

    if (!file) {
        fprintf(stderr, "cannot create %s: %s\n", path, strerror(errno));
        exit(2);
    }
    fputs(text, file);
    fclose(file);
}

static void make_dir(void)
{
    char template[] = "/tmp/ashfall-input-test.XXXXXX";

    if (!mkdtemp(template)) {
        fprintf(stderr, "mkdtemp failed\n");
        exit(2);
    }
    snprintf(g_dir, sizeof(g_dir), "%s", template);
    setenv("ASHFALL_CAL_DIR", g_dir, 1);
    snprintf(g_socket, sizeof(g_socket), "%.80s/ashfall_input", g_dir);
    setenv("ASHFALL_CONTROL_SOCKET", g_socket, 1);
    unsetenv("ANDROID_SOCKET_ashfall_input");
}

static char *user_path(void)
{
    static char path[PATH_MAX];

    snprintf(path, sizeof(path), "%.300s/joys", g_dir);
    return path;
}

static char *factory_path(void)
{
    static char path[PATH_MAX];

    snprintf(path, sizeof(path), "%.300s/joys.factory", g_dir);
    return path;
}

static void remove_file(const char *path)
{
    unlink(path);
}

/* --- calibration --------------------------------------------------------- */

static void test_defaults(void)
{
    struct calibration cal;

    calib_defaults(&cal);
    CHECK_EQ((long)cal.lx.center, 125);
    CHECK_EQ((long)cal.l2_max, 1266);
    CHECK(calib_validate(&cal, NULL, 0));
}

static void test_validation(void)
{
    struct calibration cal;
    char err[128];

    calib_defaults(&cal);
    cal.lx.center = cal.lx.max; /* min < center < max violated */
    CHECK(!calib_validate(&cal, err, sizeof(err)));
    CHECK(strstr(err, "left_x") != NULL);

    calib_defaults(&cal);
    cal.l2_max = cal.l2_min;
    CHECK(!calib_validate(&cal, err, sizeof(err)));

    calib_defaults(&cal);
    cal.ry.min = -100000.0;
    CHECK(!calib_validate(&cal, err, sizeof(err)));
}

static void test_pairs(void)
{
    struct calibration cal;
    char err[160];
    char *ok[] = {
        "left_x_center=125.0", "left_x_min=-1134.0", "left_x_max=1196.0",
        "left_y_center=31.0",  "left_y_min=-1146.0", "left_y_max=1174.0",
        "right_x_center=82.0", "right_x_min=-1121.0", "right_x_max=1218.0",
        "right_y_center=-6.0", "right_y_min=-1167.0", "right_y_max=1192.0",
        "l2_min=92.0",         "l2_max=1266.0",      "r2_min=0.0",
        "r2_max=1362.0",
    };

    CHECK(calib_parse_pairs(16, ok, &cal, err, sizeof(err)));
    CHECK_EQ((long)cal.lx.center, 125);

    /* missing key */
    CHECK(!calib_parse_pairs(15, ok, &cal, err, sizeof(err)));
    CHECK(strstr(err, "missing key") != NULL);

    /* unknown key */
    {
        char *bad[17];
        char extra[] = "foo=1.0";

        memcpy(bad, ok, sizeof(ok));
        bad[16] = extra;
        CHECK(!calib_parse_pairs(17, bad, &cal, err, sizeof(err)));
        CHECK(strstr(err, "unknown key") != NULL);
    }

    /* min >= center */
    {
        char *bad[16];

        memcpy(bad, ok, sizeof(ok));
        bad[0] = "left_x_center=2000.0";
        CHECK(!calib_parse_pairs(16, bad, &cal, err, sizeof(err)));
    }

    /* trailing junk after the number is not a value */
    {
        char *bad[16];

        memcpy(bad, ok, sizeof(ok));
        bad[0] = "left_x_center=125.0abc";
        CHECK(!calib_parse_pairs(16, bad, &cal, err, sizeof(err)));
    }

    /* malformed pair */
    {
        char *bad[16];

        memcpy(bad, ok, sizeof(ok));
        bad[0] = "left_x_center";
        CHECK(!calib_parse_pairs(16, bad, &cal, err, sizeof(err)));
    }
}

static void test_load_order(void)
{
    struct calibration cal;

    /* no files at all -> built-in defaults */
    remove_file(user_path());
    remove_file(factory_path());
    CHECK_EQ(calib_load(&cal), CAL_SOURCE_DEFAULT);
    CHECK_EQ((long)cal.lx.center, 125);

    /* factory copy only */
    write_file(factory_path(), FACTORY_TEXT);
    CHECK_EQ(calib_load(&cal), CAL_SOURCE_FACTORY);
    CHECK_EQ((long)cal.lx.center, 130);

    /* user file wins */
    write_file(user_path(), FACTORY_TEXT);
    CHECK_EQ(calib_load(&cal), CAL_SOURCE_USER);

    /* a corrupt user file must fall back to the factory copy */
    write_file(user_path(), "left_x_center=9999.0\n");
    CHECK_EQ(calib_load(&cal), CAL_SOURCE_FACTORY);

    remove_file(user_path());
    remove_file(factory_path());
}

static void test_save_roundtrip(void)
{
    struct calibration cal;
    struct calibration loaded;
    char err[160];
    char text[1024];

    calib_defaults(&cal);
    cal.lx.center = 200.0;
    CHECK(calib_save_file(user_path(), &cal, err, sizeof(err)));
    CHECK(calib_load_file(user_path(), &loaded, err, sizeof(err)));
    CHECK_EQ((long)loaded.lx.center, 200);

    calib_format(&cal, text, sizeof(text));
    CHECK(strstr(text, "left_x_center=200.0") != NULL);
    CHECK(strstr(text, "r2_max=1362.0") != NULL);
    remove_file(user_path());
}

/* --- #80: the exact stock factory file -------------------------------- */

/* Copied byte-for-byte from the archived /mnt/vendor/persist/retrostation/joys
 * of the test unit: the key order is not the canonical one, minimums are
 * negative and r2_min is 0.0, all of which the parser must accept. */
static const char FACTORY_RP5_TEXT[] =
    "right_x_center=82.0\n"
    "l2_min=92.0\n"
    "right_y_max=1192.0\n"
    "r2_min=0.0\n"
    "left_y_center=31.0\n"
    "right_x_max=1218.0\n"
    "left_x_center=125.0\n"
    "left_y_min=-1146.0\n"
    "left_x_max=1196.0\n"
    "r2_max=1362.0\n"
    "l2_max=1266.0\n"
    "right_y_min=-1167.0\n"
    "right_x_min=-1121.0\n"
    "left_x_min=-1134.0\n"
    "left_y_max=1174.0\n"
    "right_y_center=-6.0\n";

static void test_factory_rp5(void)
{
    char path[PATH_MAX];
    char err[160];
    struct calibration cal;
    struct calibration defaults;

    snprintf(path, sizeof(path), "%.300s/joys.rp5", g_dir);
    write_file(path, FACTORY_RP5_TEXT);
    CHECK(calib_load_file(path, &cal, err, sizeof(err)));
    calib_defaults(&defaults);
    CHECK(!memcmp(&cal, &defaults, sizeof(defaults)));
    remove_file(path);
}

/* --- mapping ------------------------------------------------------------- */

static void test_mapping(void)
{
    /* ADC direction is inverted: raw above the centre -> negative axis. */
    CHECK(stick_map(125, 125.0, -1134.0, 1196.0) == 0);
    CHECK(stick_map(1196, 125.0, -1134.0, 1196.0) == -32768);
    CHECK(stick_map(-1134, 125.0, -1134.0, 1196.0) == 32767);
    CHECK(stick_map(600, 125.0, -1134.0, 1196.0) < 0);

    /* Triggers rest above max and reach 255 at min. */
    CHECK_EQ(trigger_map(1266, 92.0, 1266.0), 0);
    CHECK_EQ(trigger_map(92, 92.0, 1266.0), 255);
    CHECK_EQ(trigger_map(2000, 92.0, 1266.0), 0); /* clamped */
}

static void test_deadzones(void)
{
    int x, y;

    /* inner 0 / outer 0: values pass through */
    x = 16000;
    y = -8000;
    stick_apply_deadzone(&x, &y, 0, 0);
    CHECK(x >= 15900 && x <= 16100);
    CHECK(y <= -7900 && y >= -8100);

    /* inner 10 %: a small deflection is zeroed */
    x = 1000;
    y = 1000;
    stick_apply_deadzone(&x, &y, 10, 0);
    CHECK_EQ(x, 0);
    CHECK_EQ(y, 0);

    /* full deflection still reaches full scale after the inner deadzone */
    x = -32768;
    y = 0;
    stick_apply_deadzone(&x, &y, 10, 0);
    CHECK(x <= -32700);

    /* outer 20 %: the last 20 % of travel is compressed to full scale */
    x = (int)(32767 * 0.85);
    y = 0;
    stick_apply_deadzone(&x, &y, 0, 20);
    CHECK(x >= 32000);

    /* diagonal deflection keeps its direction */
    x = 20000;
    y = 20000;
    stick_apply_deadzone(&x, &y, 5, 3);
    CHECK(x > 0 && y > 0);

    /* trigger deadzone */
    CHECK_EQ(trigger_apply_deadzone(5, 3), 0);
    CHECK_EQ(trigger_apply_deadzone(255, 3), 255);
    /* 50 % of travel after a 3 % deadzone is rescaled to ~48.6 % */
    CHECK(trigger_apply_deadzone(128, 3) >= 120);
    CHECK(trigger_apply_deadzone(128, 3) <= 128);
}

/* --- control socket ------------------------------------------------------ */

static int connect_client(void)
{
    struct sockaddr_un addr;
    struct timeval tv = {.tv_sec = 1, .tv_usec = 0};
    int fd = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);

    if (fd < 0)
        return -1;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    snprintf(addr.sun_path, sizeof(addr.sun_path), "%s", g_socket);
    if (connect(fd, (struct sockaddr *)&addr, sizeof(addr)) != 0) {
        close(fd);
        return -1;
    }
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    return fd;
}

/* Poll the server until it has something for us, then dispatch. */
static void server_pump(struct control *control, int timeout_ms)
{
    struct pollfd fds[1 + CONTROL_MAX_CLIENTS];
    int nfds = control_pollfds(control, fds, (int)(sizeof(fds) / sizeof(fds[0])));
    int rc = poll(fds, (nfds_t)nfds, timeout_ms);

    if (rc > 0)
        control_dispatch(control, fds, nfds);
}

static char *client_command(struct control *control, int client,
                            const char *command, char *reply, size_t reply_len)
{
    reply[0] = '\0';
    if (send(client, command, strlen(command), 0) < 0)
        return reply;
    /* A freshly accepted connection is not in the poll set yet, so give the
     * server a couple of rounds to accept, read and answer. */
    for (int i = 0; i < 10; i++) {
        ssize_t n;

        server_pump(control, 100);
        n = recv(client, reply, reply_len - 1, MSG_DONTWAIT);
        if (n > 0) {
            reply[n] = '\0';
            return reply;
        }
    }
    return reply;
}

static void test_control_socket(void)
{
    struct input_ctx ctx;
    struct fusion_state fusion;
    struct control *control;
    char reply[1200];
    int client;

    memset(&ctx, 0, sizeof(ctx));
    deadzones_default(&ctx.dz);
    input_reload_calibration(&ctx); /* defaults: no files */
    unsetenv(PROP_FUSION);
    fusion_defaults(&fusion);
    ctx.fusion = &fusion;

    remove_file(user_path());
    remove_file(factory_path());
    input_reload_calibration(&ctx);
    CHECK_EQ(ctx.cal_source, CAL_SOURCE_DEFAULT);

    control = control_create(&ctx);
    CHECK(control != NULL);
    if (!control)
        return;

    client = connect_client();
    CHECK(client >= 0);
    if (client < 0) {
        control_destroy(control);
        return;
    }

    client_command(control, client, "GET CAL\n", reply, sizeof(reply));
    CHECK(strncmp(reply, "OK default ", 11) == 0);
    CHECK(strstr(reply, "left_x_center=125.0") != NULL);
    CHECK(strstr(reply, "r2_max=1362.0") != NULL);

    client_command(control, client, "SET CAL left_x_center=1.0\n", reply,
                   sizeof(reply));
    CHECK(strncmp(reply, "ERR ", 4) == 0);

    client_command(control, client,
                   "SET CAL left_x_center=125.0 left_x_min=-1134.0 "
                   "left_x_max=1196.0 left_y_center=31.0 left_y_min=-1146.0 "
                   "left_y_max=1174.0 right_x_center=82.0 "
                   "right_x_min=-1121.0 right_x_max=1218.0 "
                   "right_y_center=-6.0 right_y_min=-1167.0 "
                   "right_y_max=1192.0 l2_min=92.0 l2_max=1266.0 "
                   "r2_min=0.0 r2_max=1362.0\n",
                   reply, sizeof(reply));
    CHECK(strcmp(reply, "OK\n") == 0);
    CHECK_EQ(ctx.cal_source, CAL_SOURCE_USER);
    {
        struct stat st;

        CHECK(stat(user_path(), &st) == 0);
    }

    /* the calibration survives a reload */
    input_reload_calibration(&ctx);
    CHECK_EQ(ctx.cal_source, CAL_SOURCE_USER);

    client_command(control, client, "RESET CAL\n", reply, sizeof(reply));
    CHECK(strcmp(reply, "OK\n") == 0);
    CHECK_EQ(ctx.cal_source, CAL_SOURCE_DEFAULT);
    CHECK(access(user_path(), F_OK) != 0);

    /* RAW streaming: one sample per 10 ms at most, exact format */
    client_command(control, client, "RAW ON\n", reply, sizeof(reply));
    CHECK(strcmp(reply, "OK\n") == 0);
    {
        struct raw_sample sample = {.lx = -100, .ly = 200, .rx = 300,
                                    .ry = -400, .l2 = 12, .r2 = 34,
                                    .buttons = 0x8001};

        control_stream_raw(control, 1000, &sample);
        {
            ssize_t n = recv(client, reply, sizeof(reply) - 1, 0);

            reply[n > 0 ? (size_t)n : 0] = '\0';
        }
        CHECK(strcmp(reply, "RAW -100 200 300 -400 12 34 8001\n") == 0);

        /* too soon: dropped */
        control_stream_raw(control, 1005, &sample);
        if (recv(client, reply, sizeof(reply) - 1, MSG_DONTWAIT) >= 0)
            CHECK(!"unexpected RAW sample inside the rate limit");

        /* 10 ms later: delivered again */
        control_stream_raw(control, 1010, &sample);
        {
            ssize_t n = recv(client, reply, sizeof(reply) - 1, 0);

            reply[n > 0 ? (size_t)n : 0] = '\0';
        }
        CHECK(strncmp(reply, "RAW ", 4) == 0);
    }
    client_command(control, client, "RAW OFF\n", reply, sizeof(reply));
    CHECK(strcmp(reply, "OK\n") == 0);
    {
        struct raw_sample sample = {0};

        control_stream_raw(control, 2000, &sample);
        if (recv(client, reply, sizeof(reply) - 1, MSG_DONTWAIT) >= 0)
            CHECK(!"RAW sample after RAW OFF");
    }

    /* GRAB ON/OFF (docs/phase5.md §6.2): one owner, auto-release on
     * disconnect, second client gets ERR busy. */
    client_command(control, client, "NOPE\n", reply, sizeof(reply));
    CHECK(strncmp(reply, "ERR ", 4) == 0);
    CHECK(!control_grabbed(control));
    client_command(control, client, "GRAB ON\n", reply, sizeof(reply));
    CHECK(strcmp(reply, "OK\n") == 0);
    CHECK(control_grabbed(control));
    {
        int other = connect_client();

        CHECK(other >= 0);
        if (other >= 0) {
            client_command(control, other, "GRAB ON\n", reply, sizeof(reply));
            CHECK(strncmp(reply, "ERR busy", 8) == 0);
            close(other);
            server_pump(control, 200);
        }
    }
    CHECK(control_grabbed(control)); /* still owned by the first client */
    client_command(control, client, "GRAB OFF\n", reply, sizeof(reply));
    CHECK(strcmp(reply, "OK\n") == 0);
    CHECK(!control_grabbed(control));

    /* A dangling GRAB ON is released automatically when its client goes. */
    client_command(control, client, "GRAB ON\n", reply, sizeof(reply));
    CHECK(control_grabbed(control));

    /* #138 / docs/phase6.md §9.8: the fusion grammar on the same socket. */
    client_command(control, client, "FUSION STATUS\n", reply, sizeof(reply));
    CHECK(strncmp(reply, "OK FUSION 0 PADS 0\n", 19) == 0);

    client_command(control, client, "FUSION ON\n", reply, sizeof(reply));
    CHECK(strcmp(reply, "OK\n") == 0);
    CHECK(fusion.enabled);
    /* The app owns the property: the same text must not undo the command. */
    fusion_settings_read(&fusion);
    CHECK(fusion.enabled);

    client_command(control, client, "FUSION LAYOUT 2020:3001:mcu NINTENDO\n",
                   reply, sizeof(reply));
    CHECK(strcmp(reply, "OK\n") == 0);
    CHECK_EQ(fusion.config_count, 1);
    CHECK_EQ(fusion.configs[0].layout, FUSION_LAYOUT_NINTENDO);

    client_command(control, client, "FUSION LAYOUT 2020:3001:mcu WAT\n", reply,
                   sizeof(reply));
    CHECK(strncmp(reply, "ERR ", 4) == 0);

    client_command(control, client, "FUSION REMAP 2020:3001:mcu 304->305\n",
                   reply, sizeof(reply));
    CHECK(strcmp(reply, "OK\n") == 0);
    CHECK_EQ(fusion.configs[0].map_count, 1);

    client_command(control, client, "FUSION RESCAN\n", reply, sizeof(reply));
    CHECK(strcmp(reply, "OK\n") == 0);
    CHECK(fusion.rescan);

    client_command(control, client, "FUSION NOPE\n", reply, sizeof(reply));
    CHECK(strncmp(reply, "ERR ", 4) == 0);

    /* Back to the state the rest of this test expects. */
    client_command(control, client, "FUSION OFF\n", reply, sizeof(reply));
    CHECK(strcmp(reply, "OK\n") == 0);
    CHECK(!fusion.enabled);
    fusion.rescan = false;

    close(client);
    server_pump(control, 200);
    server_pump(control, 100);
    CHECK(!control_grabbed(control));

    /* #80: a factory copy that appears after startup is picked up by a
     * reload (the daemon retries while the source is `default`), and the
     * source is published as a status property. */
    remove_file(user_path());
    remove_file(factory_path());
    input_reload_calibration(&ctx);
    CHECK_EQ(ctx.cal_source, CAL_SOURCE_DEFAULT);
    write_file(factory_path(), FACTORY_TEXT);
    input_reload_calibration(&ctx);
    CHECK_EQ(ctx.cal_source, CAL_SOURCE_FACTORY);
    CHECK(ctx.cal_source_published);
    remove_file(factory_path());
    input_reload_calibration(&ctx);
    CHECK_EQ(ctx.cal_source, CAL_SOURCE_DEFAULT);

    control_destroy(control);
    remove_file(g_socket);
}

/* --- #71: releasing a lost MCU session ----------------------------------- */

struct captured {
    int count;
    struct {
        uint16_t type;
        uint16_t code;
        int32_t value;
    } ev[64];
};

static void capture(void *ctx, uint16_t type, uint16_t code, int32_t value)
{
    struct captured *cap = ctx;

    if (cap->count < (int)(sizeof(cap->ev) / sizeof(cap->ev[0]))) {
        cap->ev[cap->count].type = type;
        cap->ev[cap->count].code = code;
        cap->ev[cap->count].value = value;
    }
    cap->count++;
}

static const uint16_t test_keymap[SESSION_KEY_BITS] = {
    BTN_TL,      BTN_TR, BTN_SELECT, BTN_START, BTN_THUMBL, BTN_THUMBR,
    KEY_HOMEPAGE, KEY_BACK, 0, 0, 0, 0, BTN_X, BTN_Y, BTN_A, BTN_B,
};

/* Same order as the daemon's AXIS_* enum (L2, R2, LX, LY, RX, RY, HATX,
 * HATY); session_release() takes the codes, so the test pins the layout. */
enum { T_L2, T_R2, T_LX, T_LY, T_RX, T_RY, T_HATX, T_HATY };

static const uint16_t test_axes[SESSION_MAX_AXES] = {
    ABS_BRAKE, ABS_GAS, ABS_X, ABS_Y, ABS_Z, ABS_RZ, ABS_HAT0X, ABS_HAT0Y,
};

static void test_session_release(void)
{
    session_state st;
    struct captured cap;

    /* A held face button, a deflected stick and a D-pad direction. */
    memset(&st, 0, sizeof(st));
    memset(&cap, 0, sizeof(cap));
    st.keys = (uint16_t)((1u << 14) | (1u << 10)); /* BTN_A + D-pad right */
    st.axis_count = SESSION_MAX_AXES;
    st.axes[T_LX] = 12000;
    st.axes[T_HATX] = 1; /* the rest are 0, i.e. already at rest */

    CHECK_EQ(session_release(&st, test_keymap, test_axes, capture, &cap), 3);
    CHECK_EQ(cap.count, 4); /* + SYN */
    CHECK_EQ(cap.ev[0].type, EV_KEY);
    CHECK_EQ(cap.ev[0].code, BTN_A);
    CHECK_EQ(cap.ev[0].value, 0);
    CHECK_EQ(cap.ev[1].type, EV_ABS);
    CHECK_EQ(cap.ev[1].code, ABS_X);
    CHECK_EQ(cap.ev[1].value, 0);
    CHECK_EQ(cap.ev[2].type, EV_ABS);
    CHECK_EQ(cap.ev[2].code, ABS_HAT0X);
    CHECK_EQ(cap.ev[3].type, EV_SYN);

    /* The state is clean and dirty-marked: nothing is released twice, and the
     * next frame re-reports every axis. */
    CHECK_EQ(st.keys, 0);
    for (int i = 0; i < SESSION_MAX_AXES; i++)
        CHECK_EQ(st.axes[i], INT_MIN);
    memset(&cap, 0, sizeof(cap));
    CHECK_EQ(session_release(&st, test_keymap, test_axes, capture, &cap), 0);
    CHECK_EQ(cap.count, 0);

    /* A clean session must not emit anything (no spurious SYN). */
    memset(&st, 0, sizeof(st));
    memset(&cap, 0, sizeof(cap));
    st.axis_count = SESSION_MAX_AXES;
    for (int i = 0; i < SESSION_MAX_AXES; i++)
        st.axes[i] = INT_MIN;
    CHECK_EQ(session_release(&st, test_keymap, test_axes, capture, &cap), 0);
    CHECK_EQ(cap.count, 0);
}

/* --- #70: the control socket answers without any MCU session ------------- */
static void test_control_without_mcu(void)
{
    struct input_ctx ctx;
    struct control *control;
    char reply[1200] = "";
    int client;
    bool answered = false;

    memset(&ctx, 0, sizeof(ctx));
    deadzones_default(&ctx.dz);
    ctx.on_calibration_changed = NULL;
    input_reload_calibration(&ctx);

    control = control_create(&ctx);
    CHECK(control != NULL);
    if (!control)
        return;
    client = connect_client();
    CHECK(client >= 0);
    if (client < 0) {
        control_destroy(control);
        return;
    }
    if (send(client, "GET CAL\n", 8, 0) < 0) {
        close(client);
        control_destroy(control);
        return;
    }

    /* Exactly what the daemon does while there is no MCU/uinput: only
     * control_poll(), never the session loop. */
    for (int i = 0; i < 10 && !answered; i++) {
        ssize_t n;

        control_poll(control, 100);
        n = recv(client, reply, sizeof(reply) - 1, MSG_DONTWAIT);
        if (n > 0) {
            reply[n] = '\0';
            answered = true;
        }
    }
    CHECK(answered);
    CHECK(strncmp(reply, "OK ", 3) == 0);
    CHECK(strstr(reply, "left_x_center=") != NULL);

    close(client);
    control_destroy(control);
}

/* --- #138: GamepadFusion ------------------------------------------------- */

static bool has_event(const struct captured *cap, uint16_t type, uint16_t code,
                      int32_t value)
{
    for (int i = 0; i < cap->count && i < (int)(sizeof(cap->ev) / sizeof(cap->ev[0]));
         i++) {
        if (cap->ev[i].type == type && cap->ev[i].code == code &&
            cap->ev[i].value == value)
            return true;
    }
    return false;
}

static int count_type(const struct captured *cap, uint16_t type)
{
    int count = 0;

    for (int i = 0; i < cap->count && i < (int)(sizeof(cap->ev) / sizeof(cap->ev[0]));
         i++) {
        if (cap->ev[i].type == type)
            count++;
    }
    return count;
}

static void flush_into(struct fusion_state *fs, struct captured *cap)
{
    memset(cap, 0, sizeof(*cap));
    fusion_flush(fs, capture, cap);
}

/* First flush after a topology change reports every axis; call it so the
 * assertions below only see real deltas. */
static void flush_prime(struct fusion_state *fs)
{
    struct captured cap;

    flush_into(fs, &cap);
}

static void test_fusion_classify(void)
{
    uint8_t keybits[FUSION_BITS_BYTES(KEY_MAX + 1)];
    uint8_t absbits[FUSION_BITS_BYTES(ABS_MAX + 1)];
    uint8_t props[FUSION_BITS_BYTES(INPUT_PROP_MAX + 1)];
    size_t kb = sizeof(keybits);
    size_t ab = sizeof(absbits);
    size_t pb = sizeof(props);

    memset(keybits, 0, sizeof(keybits));
    memset(absbits, 0, sizeof(absbits));
    memset(props, 0, sizeof(props));

    /* A motion-only node: gyro/accelerometer with ABS_X/Y/Z and no gamepad
     * button.  It must never be classified as a pad (so it is never opened or
     * grabbed and Android's sensor path keeps it). */
    fusion_bits_set(absbits, ABS_X);
    fusion_bits_set(absbits, ABS_Y);
    fusion_bits_set(absbits, ABS_Z);
    fusion_bits_set(props, INPUT_PROP_ACCELEROMETER);
    CHECK(!fusion_classify(keybits, kb, absbits, ab, props, pb));
    CHECK(fusion_is_motion_only(keybits, kb, absbits, ab, props, pb));

    /* Same axes, but a gamepad button shows up: now it is a gamepad. */
    fusion_bits_set(keybits, BTN_SOUTH);
    CHECK(fusion_classify(keybits, kb, absbits, ab, props, pb));
    CHECK(!fusion_is_motion_only(keybits, kb, absbits, ab, props, pb));

    /* BTN_GAMEPAD and BTN_A are the same code as BTN_SOUTH on Linux. */
    memset(keybits, 0, sizeof(keybits));
    fusion_bits_set(keybits, BTN_GAMEPAD);
    CHECK(fusion_classify(keybits, kb, absbits, ab, props, pb));
    memset(keybits, 0, sizeof(keybits));
    fusion_bits_set(keybits, BTN_TRIGGER);
    CHECK(fusion_classify(keybits, kb, absbits, ab, props, pb));

    /* Buttons without a single axis are not a gamepad either. */
    memset(absbits, 0, sizeof(absbits));
    memset(props, 0, sizeof(props));
    CHECK(!fusion_classify(keybits, kb, absbits, ab, props, pb));

    /* A key-only node (the power button, a keyboard) is not motion either. */
    CHECK(!fusion_is_motion_only(keybits, kb, absbits, ab, props, pb));

    CHECK(fusion_bits_test(keybits, BTN_TRIGGER));
    CHECK(!fusion_bits_test(keybits, BTN_SOUTH));
}

static void test_fusion_identity(void)
{
    char key[FUSION_KEY_MAX];

    /* Our own uinput device, in both identities, must be ignored. */
    CHECK(fusion_is_self(0x2020, 0x3001, "AshFall RP5 Gamepad"));
    CHECK(fusion_is_self(0x045e, 0x028e, "AshFall Fusion Controller"));
    CHECK(fusion_is_self(0x045e, 0x028e, ""));
    /* A real Xbox pad shares 045e:028e but not our name. */
    CHECK(!fusion_is_self(0x045e, 0x028e, "Microsoft X-Box One pad"));
    CHECK(!fusion_is_self(0x0b05, 0x1b21, "8BitDo Ultimate 2C"));

    fusion_key_format(0x045e, 0x028e, FUSION_CONN_BT, key, sizeof(key));
    CHECK(strcmp(key, "045e:028e:bt") == 0);
    fusion_key_format(0x2020, 0x3001, FUSION_CONN_MCU, key, sizeof(key));
    CHECK(strcmp(key, "2020:3001:mcu") == 0);
    fusion_key_format(0x0b05, 0x1b21, FUSION_CONN_USB, key, sizeof(key));
    CHECK(strcmp(key, "0b05:1b21:usb") == 0);
    CHECK(strcmp(fusion_connection_name(FUSION_CONN_BT), "bt") == 0);
    CHECK(strcmp(fusion_layout_name(FUSION_LAYOUT_NINTENDO), "NINTENDO") == 0);
}

static void test_fusion_axis_sources(void)
{
    struct fusion_absinfo info[FUSION_ABS_MAX];
    uint16_t src[FUSION_AXIS_COUNT];

    /* The MCU / Android VirtualGamepad shape: triggers on ABS_BRAKE/ABS_GAS,
     * right stick on ABS_Z/ABS_RZ. */
    memset(info, 0, sizeof(info));
    info[ABS_X].present = true;
    info[ABS_Y].present = true;
    info[ABS_Z].present = true;
    info[ABS_Z].minimum = -32768;
    info[ABS_Z].maximum = 32767;
    info[ABS_RZ].present = true;
    info[ABS_RZ].minimum = -32768;
    info[ABS_RZ].maximum = 32767;
    info[ABS_BRAKE].present = true;
    info[ABS_BRAKE].minimum = 0;
    info[ABS_BRAKE].maximum = 255;
    info[ABS_GAS].present = true;
    info[ABS_HAT0X].present = true;
    info[ABS_HAT0Y].present = true;
    fusion_axis_sources(info, src);
    CHECK_EQ(src[FUSION_AXIS_LX], ABS_X);
    CHECK_EQ(src[FUSION_AXIS_LY], ABS_Y);
    CHECK_EQ(src[FUSION_AXIS_L2], ABS_BRAKE);
    CHECK_EQ(src[FUSION_AXIS_R2], ABS_GAS);
    CHECK_EQ(src[FUSION_AXIS_RX], ABS_Z);
    CHECK_EQ(src[FUSION_AXIS_RY], ABS_RZ);
    CHECK_EQ(src[FUSION_AXIS_HATX], ABS_HAT0X);
    CHECK_EQ(src[FUSION_AXIS_HATY], ABS_HAT0Y);

    /* The HID Xbox shape (an 8BitDo in XInput mode): triggers on ABS_Z/ABS_RZ
     * as 0..255, right stick on ABS_RX/ABS_RY.  A resting trigger must not be
     * read as a deflected right stick - the stock app's most-reported bug. */
    memset(info, 0, sizeof(info));
    info[ABS_X].present = true;
    info[ABS_Y].present = true;
    info[ABS_Z].present = true;
    info[ABS_Z].minimum = 0;
    info[ABS_Z].maximum = 255;
    info[ABS_RZ].present = true;
    info[ABS_RZ].minimum = 0;
    info[ABS_RZ].maximum = 255;
    info[ABS_RX].present = true;
    info[ABS_RY].present = true;
    info[ABS_HAT0X].present = true;
    info[ABS_HAT0Y].present = true;
    fusion_axis_sources(info, src);
    CHECK_EQ(src[FUSION_AXIS_L2], ABS_Z);
    CHECK_EQ(src[FUSION_AXIS_R2], ABS_RZ);
    CHECK_EQ(src[FUSION_AXIS_RX], ABS_RX);
    CHECK_EQ(src[FUSION_AXIS_RY], ABS_RY);

    /* HID Xbox with 10-bit triggers (0..1023) and right stick on ABS_RX/ABS_RY. */
    info[ABS_Z].maximum = 1023;
    info[ABS_RZ].maximum = 1023;
    fusion_axis_sources(info, src);
    CHECK_EQ(src[FUSION_AXIS_L2], ABS_Z);
    CHECK_EQ(src[FUSION_AXIS_R2], ABS_RZ);
    CHECK_EQ(src[FUSION_AXIS_RX], ABS_RX);
    CHECK_EQ(src[FUSION_AXIS_RY], ABS_RY);

    /* A pad with neither triggers nor a right stick classified as one.
     * ABS_X == 0 must still map to LX, never collide with unassigned slots. */
    memset(info, 0, sizeof(info));
    info[ABS_X].present = true;
    info[ABS_Y].present = true;
    fusion_axis_sources(info, src);
    CHECK_EQ(src[FUSION_AXIS_LX], ABS_X);
    CHECK_EQ(src[FUSION_AXIS_LY], ABS_Y);
    CHECK_EQ(src[FUSION_AXIS_L2], FUSION_AXIS_NONE);
    CHECK_EQ(src[FUSION_AXIS_R2], FUSION_AXIS_NONE);
    CHECK_EQ(src[FUSION_AXIS_RX], FUSION_AXIS_NONE);
    CHECK_EQ(src[FUSION_AXIS_RY], FUSION_AXIS_NONE);
    {
        struct shadow_source minimal = { .axis_src = src };

        CHECK_EQ(shadow_axis_slot(&minimal, ABS_X), FUSION_AXIS_LX);
        CHECK_EQ(shadow_axis_slot(&minimal, ABS_Y), FUSION_AXIS_LY);
        CHECK_EQ(shadow_axis_slot(&minimal, ABS_Z), -1);
    }
}

static void test_fusion_button_union(void)
{
    struct fusion_state fs;
    struct captured cap;
    int usb;
    int bt;

    /* Same-slot merge: MCU + external pad on P1 share buttons/union. */
    fusion_defaults(&fs);
    usb = fusion_pad_index(&fs, "2020:3001:mcu");
    CHECK_EQ(usb, -1);
    CHECK(fusion_pad_add(&fs, "2020:3001:mcu", "RP5 MCU", FUSION_CONN_MCU,
                         1000) != NULL);
    CHECK(fusion_pad_add(&fs, "0b05:1b21:bt", "8BitDo BT", FUSION_CONN_BT,
                         1000) != NULL);
    CHECK_EQ(fs.pad_count, 2);
    flush_prime(&fs);

    usb = fusion_pad_index(&fs, "2020:3001:mcu");
    bt = fusion_pad_index(&fs, "0b05:1b21:bt");
    CHECK(usb >= 0);
    CHECK(bt >= 0);

    /* Union: A on one pad, B on the other -> both pressed, one SYN. */
    fusion_key_event(&fs, usb, BTN_A, 1);
    fusion_key_event(&fs, bt, BTN_B, 1);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_KEY, BTN_A, 1));
    CHECK(has_event(&cap, EV_KEY, BTN_B, 1));
    CHECK_EQ(count_type(&cap, EV_SYN), 1);
    CHECK_EQ(count_type(&cap, EV_KEY), 2);

    /* Releasing one pad's button must not release the other pad's. */
    fusion_key_event(&fs, bt, BTN_B, 0);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_KEY, BTN_B, 0));
    CHECK_EQ(count_type(&cap, EV_KEY), 1);

    /* The same button on both pads stays pressed until both release. */
    fusion_key_event(&fs, usb, BTN_A, 0);
    fusion_key_event(&fs, bt, BTN_A, 1);
    flush_into(&fs, &cap);
    CHECK_EQ(count_type(&cap, EV_KEY), 0); /* A was already down */

    /* A second flush with no input emits nothing at all. */
    flush_into(&fs, &cap);
    CHECK_EQ(cap.count, 0);
}

static void test_fusion_axis_resolution(void)
{
    struct fusion_state fs;
    struct captured cap;
    int p0;
    int p1;

    fusion_defaults(&fs);
    fusion_pad_add(&fs, "2020:3001:mcu", "pad 0", FUSION_CONN_MCU, 1000);
    fusion_pad_add(&fs, "0b05:1b21:bt", "pad 1", FUSION_CONN_BT, 1000);
    flush_prime(&fs);
    p0 = fusion_pad_index(&fs, "2020:3001:mcu");
    p1 = fusion_pad_index(&fs, "0b05:1b21:bt");

    /* Most recent non-resting value wins. */
    fusion_abs_event(&fs, p0, FUSION_AXIS_LX, 1000, 2000);
    fusion_abs_event(&fs, p1, FUSION_AXIS_LX, 2000, 2001);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_ABS, ABS_X, 2000));

    fusion_abs_event(&fs, p0, FUSION_AXIS_LX, 3000, 2002);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_ABS, ABS_X, 3000));

    /* p0 returns to rest: p1's older deflection is still the newest
     * *non-resting* value, so the merge must fall back to it. */
    fusion_abs_event(&fs, p0, FUSION_AXIS_LX, 0, 2003);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_ABS, ABS_X, 2000));

    /* Nothing deflected any more -> rest. */
    fusion_abs_event(&fs, p1, FUSION_AXIS_LX, 0, 2004);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_ABS, ABS_X, 0));

    /* Triggers are the maximum of the pads, not the newest. */
    fusion_abs_event(&fs, p0, FUSION_AXIS_L2, 100, 2005);
    fusion_abs_event(&fs, p1, FUSION_AXIS_L2, 200, 2006);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_ABS, ABS_Z, 200));

    fusion_abs_event(&fs, p1, FUSION_AXIS_L2, 50, 2007);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_ABS, ABS_Z, 100));

    /* Range clamping: a wild pad value cannot break the advertised range. */
    fusion_abs_event(&fs, p0, FUSION_AXIS_L2, 9999, 2008);
    fusion_abs_event(&fs, p0, FUSION_AXIS_LX, 99999, 2009);
    fusion_abs_event(&fs, p0, FUSION_AXIS_HATX, 7, 2010);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_ABS, ABS_Z, 255));
    CHECK(has_event(&cap, EV_ABS, ABS_X, 32767));
    CHECK(has_event(&cap, EV_ABS, ABS_HAT0X, 1));
}

static void test_fusion_axis_scaling(void)
{
    struct fusion_state fs;
    struct captured cap;
    int pad;

    fusion_defaults(&fs);
    fusion_pad_add(&fs, "0b05:1b21:bt", "bt pad", FUSION_CONN_BT, 1000);
    pad = fusion_pad_index(&fs, "0b05:1b21:bt");
    CHECK(pad >= 0);
    /* A pad that does not speak the uinput range: -127..127 sticks and
     * 0..1023 triggers.  Clamping would give ~0.4 % of stick travel and a
     * full-scale trigger at the first touch. */
    fusion_pad_set_axis_range(&fs, pad, FUSION_AXIS_LX, -127, 127);
    fusion_pad_set_axis_range(&fs, pad, FUSION_AXIS_L2, 0, 1023);
    flush_prime(&fs);

    fusion_abs_event(&fs, pad, FUSION_AXIS_LX, 127, 2000);
    fusion_abs_event(&fs, pad, FUSION_AXIS_L2, 1023, 2001);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_ABS, ABS_X, 32767));
    CHECK(has_event(&cap, EV_ABS, ABS_Z, 255));

    fusion_abs_event(&fs, pad, FUSION_AXIS_LX, -127, 2002);
    fusion_abs_event(&fs, pad, FUSION_AXIS_L2, 0, 2003);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_ABS, ABS_X, -32768));
    CHECK(has_event(&cap, EV_ABS, ABS_Z, 0));

    /* Rest maps to rest, so the merge's "non-resting" rule still works. */
    fusion_abs_event(&fs, pad, FUSION_AXIS_LX, 0, 2004);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_ABS, ABS_X, 0));

    /* An identity pad is passed through unscaled (no rounding drift). */
    fusion_pad_set_axis_range(&fs, pad, FUSION_AXIS_LY, -32768, 32767);
    fusion_abs_event(&fs, pad, FUSION_AXIS_LY, 12345, 2005);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_ABS, ABS_Y, 12345));

    /* last_seen drives the FUSION STATUS age for key-only activity too. */
    fs.pads[pad].last_seen_ms = 0;
    fusion_key_event(&fs, pad, BTN_A, 1);
    CHECK(fs.pads[pad].last_seen_ms > 0);
}

/* --- #250: the desktop pointer owns the same inputs on every source -------- */

static void test_fusion_pointer_owned(void)
{
    CHECK(fusion_slot_pointer_owned(FUSION_AXIS_LX));
    CHECK(fusion_slot_pointer_owned(FUSION_AXIS_LY));
    CHECK(fusion_slot_pointer_owned(FUSION_AXIS_RX));
    CHECK(fusion_slot_pointer_owned(FUSION_AXIS_RY));
    CHECK(fusion_slot_pointer_owned(FUSION_AXIS_R2));
    CHECK(!fusion_slot_pointer_owned(FUSION_AXIS_L2));
    CHECK(!fusion_slot_pointer_owned(FUSION_AXIS_HATX));
    CHECK(!fusion_slot_pointer_owned(FUSION_AXIS_HATY));
    CHECK(!fusion_slot_pointer_owned(-1));
    CHECK(!fusion_slot_pointer_owned(FUSION_AXIS_COUNT));

    CHECK(fusion_event_pointer_owned(EV_KEY, BTN_TR, -1));
    CHECK(!fusion_event_pointer_owned(EV_KEY, BTN_A, -1));
    CHECK(!fusion_event_pointer_owned(EV_KEY, BTN_TR2, -1));
    CHECK(fusion_event_pointer_owned(EV_ABS, ABS_X, FUSION_AXIS_LX));
    CHECK(fusion_event_pointer_owned(EV_ABS, ABS_GAS, FUSION_AXIS_R2));
    CHECK(!fusion_event_pointer_owned(EV_ABS, ABS_BRAKE, FUSION_AXIS_L2));
    CHECK(!fusion_event_pointer_owned(EV_ABS, ABS_HAT0X, FUSION_AXIS_HATX));
    CHECK(!fusion_event_pointer_owned(EV_ABS, ABS_MISC, -1));
    CHECK(!fusion_event_pointer_owned(EV_SYN, SYN_REPORT, -1));
}

static void test_fusion_rescale(void)
{
    struct fusion_absinfo src;

    /* HID-Xbox style trigger: 0..1023 unipolar -> the canonical 0..255,
     * linear exactly like the merge scales it. */
    src.present = true;
    src.minimum = 0;
    src.maximum = 1023;
    CHECK_EQ(fusion_pad_rescale(&src, FUSION_AXIS_R2, 0), 0);
    CHECK_EQ(fusion_pad_rescale(&src, FUSION_AXIS_R2, 1023), 255);
    CHECK_EQ(fusion_pad_rescale(&src, FUSION_AXIS_R2, 512), 127);

    /* Bluetooth stick: -127..127 centred -> the canonical full range, rest
     * maps to rest. */
    src.minimum = -127;
    src.maximum = 127;
    CHECK_EQ(fusion_pad_rescale(&src, FUSION_AXIS_LX, -127), -32768);
    CHECK_EQ(fusion_pad_rescale(&src, FUSION_AXIS_LX, 0), 0);
    CHECK_EQ(fusion_pad_rescale(&src, FUSION_AXIS_LX, 127), 32767);

    /* Already canonical: identity, only clamped. */
    src.minimum = -32768;
    src.maximum = 32767;
    CHECK_EQ(fusion_pad_rescale(&src, FUSION_AXIS_RX, 12345), 12345);
    CHECK_EQ(fusion_pad_rescale(&src, FUSION_AXIS_RX, -40000), -32768);
    CHECK_EQ(fusion_pad_rescale(&src, FUSION_AXIS_RX, 40000), 32767);

    /* Hats keep -1..1; an unknown source range is identity. */
    src.minimum = -1;
    src.maximum = 1;
    CHECK_EQ(fusion_pad_rescale(&src, FUSION_AXIS_HATX, -1), -1);
    src.present = false;
    CHECK_EQ(fusion_pad_rescale(&src, FUSION_AXIS_RX, 777), 777);
}

static void test_fusion_consume(void)
{
    struct fusion_state fs;
    struct captured cap;
    struct fusion_pad *added;
    int pad;

    fusion_defaults(&fs);
    added = fusion_pad_add(&fs, "045e:0b12:usb", "Xbox pad", FUSION_CONN_USB,
                           1000);
    CHECK(added != NULL);
    pad = fusion_pad_index(&fs, added->key);
    CHECK(pad >= 0);

    /* Physical: R1 held, sticks deflected, R2 pulled, A held. */
    fusion_key_event(&fs, pad, BTN_TR, 1);
    fusion_key_event(&fs, pad, BTN_A, 1);
    fusion_abs_event(&fs, pad, FUSION_AXIS_RX, 20000, 1000);
    fusion_abs_event(&fs, pad, FUSION_AXIS_R2, 200, 1000);
    fusion_abs_event(&fs, pad, FUSION_AXIS_L2, 100, 1000);
    flush_prime(&fs);

    /* The pointer starts consuming: the registry loses the owned inputs and
     * the next flush reports them gone (#250). */
    fusion_pad_consume_pointer_inputs(&fs, pad);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_KEY, BTN_TR, 0));
    CHECK(has_event(&cap, EV_ABS, ABS_RX, 0));   /* right stick slot */
    CHECK(has_event(&cap, EV_ABS, ABS_RZ, 0));   /* analog R2 slot */
    CHECK(!has_event(&cap, EV_KEY, BTN_A, 0));
    CHECK(has_event(&cap, EV_ABS, ABS_Z, 100)); /* L2 is not owned */
    CHECK_EQ(fs.pads[pad].abs[FUSION_AXIS_RX], 0);
    CHECK_EQ(fs.pads[pad].abs[FUSION_AXIS_R2], 0);
    CHECK_EQ(fs.pads[pad].abs[FUSION_AXIS_L2], 100);
    CHECK_EQ((fs.pads[pad].keys[BTN_TR / 32] >> (BTN_TR % 32)) & 1, 0);
    CHECK_EQ((fs.pads[pad].keys[BTN_A / 32] >> (BTN_A % 32)) & 1, 1);

    /* Repeat consume is a no-op: nothing re-reports. */
    flush_into(&fs, &cap);
    fusion_pad_consume_pointer_inputs(&fs, pad);
    flush_into(&fs, &cap);
    CHECK_EQ(cap.count, 0);

    /* An unregistered index is ignored, not crashed on. */
    fusion_pad_consume_pointer_inputs(&fs, -1);
    fusion_pad_consume_pointer_inputs(&fs, FUSION_MAX_PADS);
}

/*
 * The consume rules the daemon applies per event, expressed as a merge
 * contract: while the pointer consumes, owned inputs never enter the merge
 * from any pad, and after it stops (re-seed) they re-report.
 */
static void test_fusion_consume_rules(void)
{
    struct fusion_state fs;
    struct captured cap;
    int a;
    int b;

    fusion_defaults(&fs);
    fusion_pad_add(&fs, "2020:3001:mcu", "pad A", FUSION_CONN_MCU, 1000);
    fusion_pad_add(&fs, "054c:05c4:bt", "pad B", FUSION_CONN_BT, 1001);
    a = fusion_pad_index(&fs, "2020:3001:mcu");
    b = fusion_pad_index(&fs, "054c:05c4:bt");
    CHECK(a >= 0 && b >= 0);

    /* The daemon feeds only the inputs the pointer does not own. */
    fusion_key_event(&fs, a, BTN_A, 1);
    fusion_abs_event(&fs, a, FUSION_AXIS_L2, 255, 2000);
    fusion_key_event(&fs, b, BTN_X, 1);
    fusion_abs_event(&fs, b, FUSION_AXIS_HATX, 1, 2001);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_KEY, BTN_A, 1));
    CHECK(has_event(&cap, EV_KEY, BTN_X, 1));
    CHECK(has_event(&cap, EV_ABS, ABS_Z, 255));
    CHECK(has_event(&cap, EV_ABS, ABS_HAT0X, 1));
    CHECK(!has_event(&cap, EV_KEY, BTN_TR, 1));
    CHECK(!has_event(&cap, EV_ABS, ABS_RX, 20000));

    /* Same values when the pointer stops owning them: they re-report. */
    fusion_key_event(&fs, a, BTN_TR, 1);
    fusion_abs_event(&fs, a, FUSION_AXIS_RX, 20000, 2002);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_KEY, BTN_TR, 1));
    CHECK(has_event(&cap, EV_ABS, ABS_RX, 20000));
}

static void test_fusion_remap(void)
{
    struct fusion_state fs;
    struct captured cap;
    struct fusion_remap map[FUSION_MAX_REMAP];
    int pad;

    fusion_defaults(&fs);
    fusion_pad_add(&fs, "0b05:1b21:usb", "pad", FUSION_CONN_USB, 1000);
    pad = fusion_pad_index(&fs, "0b05:1b21:usb");
    flush_prime(&fs);

    /* DEFAULT/XBOX are identity on external pads; NINTENDO swaps. */
    CHECK_EQ(fusion_layout_code(FUSION_LAYOUT_DEFAULT, BTN_A), BTN_A);
    CHECK_EQ(fusion_layout_code(FUSION_LAYOUT_XBOX, BTN_A), BTN_A);
    CHECK_EQ(fusion_layout_code(FUSION_LAYOUT_NINTENDO, BTN_A), BTN_B);
    CHECK_EQ(fusion_layout_code(FUSION_LAYOUT_NINTENDO, BTN_B), BTN_A);
    CHECK_EQ(fusion_layout_code(FUSION_LAYOUT_NINTENDO, BTN_X), BTN_Y);
    CHECK_EQ(fusion_layout_code(FUSION_LAYOUT_NINTENDO, BTN_Y), BTN_X);
    CHECK_EQ(fusion_layout_code(FUSION_LAYOUT_SWAP_AB, BTN_X), BTN_X);
    CHECK_EQ(fusion_layout_code(FUSION_LAYOUT_SWAP_XY, BTN_A), BTN_A);
    CHECK_EQ(fusion_layout_code(FUSION_LAYOUT_SWAP_XY, BTN_Y), BTN_X);

    /* Internal MCU pad is natively Nintendo: DEFAULT/NINTENDO are identity;
     * XBOX swaps A<->B and X<->Y. */
    CHECK_EQ(fusion_pad_layout_code(FUSION_CONN_MCU, FUSION_LAYOUT_DEFAULT, BTN_A),
             BTN_A);
    CHECK_EQ(fusion_pad_layout_code(FUSION_CONN_MCU, FUSION_LAYOUT_NINTENDO, BTN_A),
             BTN_A);
    CHECK_EQ(fusion_pad_layout_code(FUSION_CONN_MCU, FUSION_LAYOUT_NINTENDO, BTN_X),
             BTN_X);
    CHECK_EQ(fusion_pad_layout_code(FUSION_CONN_MCU, FUSION_LAYOUT_XBOX, BTN_A),
             BTN_B);
    CHECK_EQ(fusion_pad_layout_code(FUSION_CONN_MCU, FUSION_LAYOUT_XBOX, BTN_B),
             BTN_A);
    CHECK_EQ(fusion_pad_layout_code(FUSION_CONN_MCU, FUSION_LAYOUT_XBOX, BTN_X),
             BTN_Y);
    CHECK_EQ(fusion_pad_layout_code(FUSION_CONN_MCU, FUSION_LAYOUT_XBOX, BTN_Y),
             BTN_X);

    /* NINTENDO swaps both face-button pairs before the merge. */
    fusion_key_event(&fs, pad, BTN_A, 1);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_KEY, BTN_A, 1));

    CHECK(fusion_set_layout(&fs, "0b05:1b21:usb", FUSION_LAYOUT_NINTENDO));
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_KEY, BTN_A, 0));
    CHECK(has_event(&cap, EV_KEY, BTN_B, 1));

    /* SWAP_XY only touches X/Y. */
    CHECK(fusion_set_layout(&fs, "0b05:1b21:usb", FUSION_LAYOUT_SWAP_XY));
    fusion_key_event(&fs, pad, BTN_X, 1);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_KEY, BTN_Y, 1));

    /* Custom from->to map (304 = BTN_A, 305 = BTN_B). */
    CHECK(fusion_set_layout(&fs, "0b05:1b21:usb", FUSION_LAYOUT_CUSTOM));
    CHECK(fusion_set_remap(&fs, "0b05:1b21:usb", "304->305,305->304"));
    CHECK_EQ(fs.config_count, 1);
    CHECK_EQ(fs.configs[0].map_count, 2);
    CHECK_EQ(fusion_map_code(&fs.pads[pad], BTN_A), BTN_B);
    CHECK_EQ(fusion_map_code(&fs.pads[pad], BTN_B), BTN_A);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_KEY, BTN_A, 0));
    CHECK(has_event(&cap, EV_KEY, BTN_B, 1));

    /* A pad that has no custom map for a code keeps it. */
    CHECK_EQ(fusion_map_code(&fs.pads[pad], BTN_START), BTN_START);

    /* Garbage maps are ignored, never fatal. */
    CHECK_EQ(fusion_parse_remap_list("foo->bar", map, FUSION_MAX_REMAP), 0);
    CHECK_EQ(fusion_parse_remap_list("304->", map, FUSION_MAX_REMAP), 0);
    CHECK_EQ(fusion_parse_remap_list("304->305,", map, FUSION_MAX_REMAP), 1);
    CHECK_EQ(fusion_parse_remap_list("0x130->0x131", map, FUSION_MAX_REMAP), 1);
    CHECK_EQ(map[0].from, BTN_A);
    CHECK_EQ(map[0].to, BTN_B);
    CHECK_EQ(fusion_parse_remap_list("304->304", map, FUSION_MAX_REMAP), 0);
    CHECK_EQ(fusion_parse_remap_list("99999->305", map, FUSION_MAX_REMAP), 0);
}

static void test_fusion_topology_and_grab(void)
{
    struct fusion_state fs;
    struct captured cap;
    int pad;

    fusion_defaults(&fs);
    fusion_pad_add(&fs, "0b05:1b21:usb", "pad", FUSION_CONN_USB, 1000);
    pad = fusion_pad_index(&fs, "0b05:1b21:usb");
    flush_prime(&fs);

    fusion_key_event(&fs, pad, BTN_A, 1);
    fusion_abs_event(&fs, pad, FUSION_AXIS_LX, 12000, 2000);
    fusion_abs_event(&fs, pad, FUSION_AXIS_L2, 100, 2001);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_KEY, BTN_A, 1));
    CHECK(has_event(&cap, EV_ABS, ABS_X, 12000));

    /* GRAB ON / fusion off: release everything still reported, one SYN. */
    memset(&cap, 0, sizeof(cap));
    CHECK(fusion_release(&fs, capture, &cap) > 0);
    CHECK(has_event(&cap, EV_KEY, BTN_A, 0));
    CHECK(has_event(&cap, EV_ABS, ABS_X, 0));
    CHECK(has_event(&cap, EV_ABS, ABS_Z, 0));
    CHECK_EQ(count_type(&cap, EV_SYN), 1);
    /* Nothing is left reported, so a second release emits nothing. */
    flush_into(&fs, &cap); /* also DIRTY-marks every axis again */
    CHECK(has_event(&cap, EV_ABS, ABS_X, 12000));

    /* A topology change re-reports the full state: the uinput device was
     * (re)created, so keys and axes are sent from scratch. */
    fusion_reset_reported(&fs);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_KEY, BTN_A, 1));
    CHECK(has_event(&cap, EV_ABS, ABS_X, 12000));
    CHECK(has_event(&cap, EV_ABS, ABS_Z, 100));
    CHECK_EQ(count_type(&cap, EV_ABS), FUSION_AXIS_COUNT);
    CHECK_EQ(count_type(&cap, EV_SYN), 1);

    /* Removing the pad releases its keys while another pad's stay. */
    fusion_pad_add(&fs, "0b05:1b21:bt", "pad 2", FUSION_CONN_BT, 1000);
    {
        int other = fusion_pad_index(&fs, "0b05:1b21:bt");

        fusion_key_event(&fs, other, BTN_B, 1);
    }
    flush_prime(&fs);
    CHECK(fusion_pad_remove(&fs, "0b05:1b21:usb"));
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_KEY, BTN_A, 0));
    CHECK(!has_event(&cap, EV_KEY, BTN_B, 0));
    CHECK_EQ(fs.pad_count, 1);

    /* A refresh alone re-sends the axes but no key deltas. */
    fusion_refresh(&fs);
    flush_into(&fs, &cap);
    CHECK_EQ(count_type(&cap, EV_ABS), FUSION_AXIS_COUNT);
    CHECK_EQ(count_type(&cap, EV_KEY), 0);

    fusion_clear_pads(&fs);
    CHECK_EQ(fs.pad_count, 0);
}

static void test_fusion_settings(void)
{
    struct fusion_state fs;
    struct fusion_pad_config parsed[FUSION_MAX_PADS];

    unsetenv(PROP_FUSION);
    unsetenv(PROP_FUSION_LAYOUTS);
    unsetenv(PROP_FUSION_REMAP);
    fusion_defaults(&fs);
    fusion_settings_read(&fs);
    CHECK(!fs.enabled); /* off by default (#138 / docs/phase6.md §9.7) */
    CHECK_EQ(fs.config_count, 0);

    setenv(PROP_FUSION, "1", 1);
    fusion_settings_read(&fs);
    CHECK(fs.enabled);

    /* Garbage falls back to the default instead of crashing. */
    setenv(PROP_FUSION, "-1", 1);
    fusion_settings_read(&fs);
    CHECK(!fs.enabled);
    setenv(PROP_FUSION, "yes", 1);
    fusion_settings_read(&fs);
    CHECK(!fs.enabled);
    setenv(PROP_FUSION, "1", 1);

    /* name=LAYOUT;name=LAYOUT, space-free pad keys. */
    CHECK_EQ(fusion_parse_layouts("0b05:1b21:usb=NINTENDO", parsed,
                                  FUSION_MAX_PADS),
             1);
    CHECK(strcmp(parsed[0].key, "0b05:1b21:usb") == 0);
    CHECK_EQ(parsed[0].layout, FUSION_LAYOUT_NINTENDO);
    CHECK_EQ(fusion_parse_layouts("a:1:usb=NINTENDO;bad;b:2:bt=XBOX", parsed,
                                  FUSION_MAX_PADS),
             2);
    CHECK_EQ(parsed[1].layout, FUSION_LAYOUT_XBOX);
    /* Unknown modes and malformed keys are skipped. */
    CHECK_EQ(fusion_parse_layouts("a:1:usb=WAT", parsed, FUSION_MAX_PADS), 0);
    CHECK_EQ(fusion_parse_layouts("a b=NINTENDO", parsed, FUSION_MAX_PADS), 0);
    CHECK_EQ(fusion_parse_layouts("=NINTENDO", parsed, FUSION_MAX_PADS), 0);

    /* name=304->305,305->304;... */
    CHECK_EQ(fusion_parse_remap("a:1:usb=304->305,305->304", parsed,
                                FUSION_MAX_PADS),
             1);
    CHECK_EQ(parsed[0].map_count, 2);
    CHECK_EQ(parsed[0].map[1].from, BTN_B);
    CHECK_EQ(fusion_parse_remap("a:1:usb=garbage", parsed, FUSION_MAX_PADS), 0);
    /* A malformed entry is skipped without shifting the valid ones. */
    memset(parsed, 0, sizeof(parsed));
    CHECK_EQ(fusion_parse_remap("a:1:usb=;b:2:usb=304->305", parsed,
                                FUSION_MAX_PADS),
             1);
    CHECK(strcmp(parsed[0].key, "b:2:usb") == 0);
    CHECK_EQ(parsed[0].map_count, 1);

    /* Live: a configured pad picks its layout and custom map up on arrival.
     * Both properties name the same pad and must merge into one entry. */
    setenv(PROP_FUSION_LAYOUTS, "0b05:1b21:usb=NINTENDO", 1);
    setenv(PROP_FUSION_REMAP, "0b05:1b21:usb=304->305", 1);
    fusion_settings_read(&fs);
    CHECK_EQ(fs.config_count, 1);
    fusion_pad_add(&fs, "0b05:1b21:usb", "pad", FUSION_CONN_USB, 1000);
    {
        int pad = fusion_pad_index(&fs, "0b05:1b21:usb");

        CHECK(pad >= 0);
        CHECK_EQ(fs.pads[pad].layout, FUSION_LAYOUT_NINTENDO);
        CHECK_EQ(fs.pads[pad].map_count, 1);
    }

    /* Only non-default entries are serialised, one per pad. */
    {
        char layouts[256];
        char remap[256];

        fusion_set_layout(&fs, "2020:3001:mcu", FUSION_LAYOUT_SWAP_AB);
        fusion_format_settings(&fs, layouts, sizeof(layouts), remap,
                              sizeof(remap));
        CHECK(strstr(layouts, "0b05:1b21:usb=NINTENDO") != NULL);
        CHECK(strstr(layouts, "2020:3001:mcu=SWAP_AB") != NULL);
        CHECK(strstr(remap, "0b05:1b21:usb=304->305") != NULL);

        /* A default layout is not serialised at all. */
        fusion_set_layout(&fs, "0b05:1b21:usb", FUSION_LAYOUT_DEFAULT);
        fusion_format_settings(&fs, layouts, sizeof(layouts), remap,
                              sizeof(remap));
        CHECK(strstr(layouts, "0b05:1b21:usb") == NULL);
        CHECK(strstr(layouts, "2020:3001:mcu=SWAP_AB") != NULL);
    }

    /* The app owns the properties: a poll with unchanged text must not undo a
     * live FUSION command. */
    CHECK(fusion_set_layout(&fs, "2020:3001:mcu", FUSION_LAYOUT_SWAP_XY));
    fusion_settings_read(&fs);
    CHECK_EQ(fusion_pad_index(&fs, "2020:3001:mcu") >= 0, 0);
    CHECK_EQ(fs.config_count, 2);
    CHECK_EQ(fs.configs[0].layout, FUSION_LAYOUT_DEFAULT);
    CHECK_EQ(fs.configs[1].layout, FUSION_LAYOUT_SWAP_XY);

    /* Bad keys/layouts are rejected, not applied. */
    CHECK(!fusion_set_layout(&fs, "", FUSION_LAYOUT_XBOX));
    CHECK(!fusion_set_layout(&fs, "x", FUSION_LAYOUT_COUNT));
    CHECK(!fusion_set_remap(&fs, "", "304->305"));

    unsetenv(PROP_FUSION);
    unsetenv(PROP_FUSION_LAYOUTS);
    unsetenv(PROP_FUSION_REMAP);
}

static void test_fusion_status(void)
{
    struct fusion_state fs;
    char text[1024];

    fusion_defaults(&fs);
    CHECK(fusion_status_format(&fs, 1000, text, sizeof(text)) > 0);
    CHECK(strncmp(text, "OK FUSION 0 PADS 0\n", 19) == 0);

    fs.enabled = true;
    fusion_pad_add(&fs, "2020:3001:mcu", "RP5 internal (MCU)",
                   FUSION_CONN_MCU, 1000);
    fusion_pad_add(&fs, "0b05:1b21:usb", "8BitDo Ultimate 2C",
                   FUSION_CONN_USB, 500);
    fusion_set_layout(&fs, "0b05:1b21:usb", FUSION_LAYOUT_NINTENDO);
    CHECK(fusion_status_format(&fs, 1500, text, sizeof(text)) > 0);
    CHECK(strncmp(text, "OK FUSION 1 PADS 2\n", 19) == 0);
    CHECK(strstr(text, "PAD 2020:3001:mcu DEFAULT 500 RP5 internal (MCU)\n") !=
          NULL);
    /* The name is the rest of the line, spaces included. */
    CHECK(strstr(text, "PAD 0b05:1b21:usb NINTENDO 1000 8BitDo Ultimate 2C\n") !=
          NULL);

    /* A kernel-provided name cannot break the framing. */
    memset(&fs.pads[0].name, 0, sizeof(fs.pads[0].name));
    snprintf(fs.pads[0].name, sizeof(fs.pads[0].name), "bad\nname");
    fusion_status_format(&fs, 1000, text, sizeof(text));
    CHECK(strstr(text, "bad name") != NULL);
}

/* --- #156: uinput capability/device-setup construction ------------------- */

#define CALL_MAX 160

struct uinput_call {
    unsigned long request;
    unsigned long arg;
};

/*
 * A fake kernel: it records the sequence and, optionally, enforces the two
 * rules that made the fusion device fail on the device -
 *
 *   drivers/input/misc/uinput.c: UI_DEV_CREATE rejects EV_FF without
 *   ff_effects_max, and an unsupported FF bit is refused at UI_SET_FFBIT.
 *
 * so the test fails if the daemon ever sends the sequence #156 shipped.
 */
struct uinput_fake {
    int opens;
    int closes;
    int fd;
    bool ffbit_supported;
    bool enforce_ff_rule;
    bool ff_set; /* EV_FF seen on the current fd */
    struct uinput_call calls[CALL_MAX];
    int call_count;
    struct uinput_setup setup;
    char phys[64];
    int creates;
    struct uinput_abs_setup abs_setups[ABS_MAX + 1];
    int abs_setup_count;
};

static int fake_open(void *ctx)
{
    struct uinput_fake *fake = ctx;

    fake->opens++;
    fake->fd = 64 + fake->opens;
    fake->ff_set = false;
    return fake->fd;
}

static void fake_record(struct uinput_fake *fake, unsigned long request,
                        unsigned long arg)
{
    if (fake->call_count >= CALL_MAX)
        return;
    fake->calls[fake->call_count].request = request;
    fake->calls[fake->call_count].arg = arg;
    fake->call_count++;
}

static int fake_ioctl(void *ctx, int fd, unsigned long request,
                      unsigned long arg)
{
    struct uinput_fake *fake = ctx;

    (void)fd;
    fake_record(fake, request, arg);

    switch (request) {
    case UI_SET_EVBIT:
        if ((int)arg == EV_FF) {
            if (!fake->ffbit_supported) {
                errno = EINVAL;
                return -1;
            }
            fake->ff_set = true;
        }
        return 0;
    case UI_SET_FFBIT:
        if (!fake->ffbit_supported) {
            errno = EINVAL;
            return -1;
        }
        return 0;
    case UI_DEV_SETUP:
        memcpy(&fake->setup, (const void *)(uintptr_t)arg,
               sizeof(fake->setup));
        return 0;
#ifdef UI_SET_PHYS
    case UI_SET_PHYS:
        snprintf(fake->phys, sizeof(fake->phys), "%s",
                 (const char *)(uintptr_t)arg);
        return 0;
#endif
    case UI_ABS_SETUP:
        if (fake->abs_setup_count <= ABS_MAX) {
            memcpy(&fake->abs_setups[fake->abs_setup_count++],
                   (const void *)(uintptr_t)arg, sizeof(struct uinput_abs_setup));
        }
        return 0;
    case UI_DEV_CREATE:
        fake->creates++;
        if (fake->enforce_ff_rule && fake->ff_set &&
            fake->setup.ff_effects_max == 0) {
            errno = EINVAL;
            return -1;
        }
        return 0;
    default:
        return 0;
    }
}

static int fake_write(void *ctx, int fd, const void *buf, size_t len)
{
    struct uinput_fake *fake = ctx;

    (void)fd;
    (void)buf;
    (void)len;
    fake_record(fake, 0xdeadbeef, 0);
    return 0;
}

static void fake_close(void *ctx, int fd)
{
    struct uinput_fake *fake = ctx;

    (void)fd;
    fake->closes++;
}

static const struct uinput_dev_ops fake_ops = {
    .ctx = NULL, /* filled in per test */
    .open = fake_open,
    .ioctl = fake_ioctl,
    .write = fake_write,
    .close = fake_close,
};

/* First call index for a request, or -1. */
static int call_index(const struct uinput_fake *fake, unsigned long request)
{
    for (int i = 0; i < fake->call_count; i++) {
        if (fake->calls[i].request == request)
            return i;
    }
    return -1;
}

static int call_count_of(const struct uinput_fake *fake, unsigned long request,
                         unsigned long arg)
{
    int count = 0;

    for (int i = 0; i < fake->call_count; i++) {
        if (fake->calls[i].request == request && fake->calls[i].arg == arg)
            count++;
    }
    return count;
}

/* The UI_ABS_SETUP record for one axis code, or NULL. */
static const struct uinput_abs_setup *abs_setup_of(
    const struct uinput_fake *fake, uint16_t code)
{
    for (int i = 0; i < fake->abs_setup_count; i++) {
        if (fake->abs_setups[i].code == code)
            return &fake->abs_setups[i];
    }
    return NULL;
}

static void fake_init(struct uinput_fake *fake, struct uinput_dev_ops *ops)
{
    memset(fake, 0, sizeof(*fake));
    fake->ffbit_supported = true;
    fake->enforce_ff_rule = true;
    *ops = fake_ops;
    ops->ctx = fake;
}

/* The full fusion capability set, exactly as the daemon advertises it. */
static struct input_absinfo g_fusion_absinfo[FUSION_AXIS_COUNT];

static void fusion_spec(struct uinput_dev_spec *spec)
{
    memset(spec, 0, sizeof(*spec));
    memset(g_fusion_absinfo, 0, sizeof(g_fusion_absinfo));
    for (int i = 0; i < FUSION_AXIS_COUNT; i++) {
        fusion_slot_axis_range(i, &g_fusion_absinfo[i].minimum,
                               &g_fusion_absinfo[i].maximum);
    }
    spec->name = FUSION_NAME_ON;
    spec->bustype = BUS_USB;
    spec->vendor = FUSION_VID;
    spec->product = FUSION_PID;
    spec->version = 1;
    spec->keys = fusion_key_caps;
    spec->key_count = fusion_key_cap_count;
    spec->axes = fusion_axis_codes;
    spec->axis_count = FUSION_AXIS_COUNT;
    spec->absinfo = g_fusion_absinfo;
    spec->rumble = true;
}

static void test_uinput_fusion_caps(void)
{
    struct uinput_dev_spec spec;
    struct uinput_dev_ops ops;
    struct uinput_fake fake;
    bool rumble = false;
    int fd;

    fake_init(&fake, &ops);
    fusion_spec(&spec);
    fd = uinput_dev_create(&ops, &spec, &rumble);

    CHECK(fd >= 0);
    CHECK(rumble);
    CHECK_EQ(fake.opens, 1);
    CHECK_EQ(fake.creates, 1);

    /* Event types first, then key bits, then FF, then axes and only then the
     * device setup the kernel reads ff_effects_max from. */
    CHECK_EQ(fake.calls[0].request, UI_SET_EVBIT);
    CHECK_EQ(fake.calls[0].arg, EV_KEY);
    CHECK(call_index(&fake, UI_SET_KEYBIT) < call_index(&fake, UI_SET_FFBIT));
    CHECK(call_index(&fake, UI_SET_FFBIT) < call_index(&fake, UI_DEV_SETUP));
    CHECK(call_index(&fake, UI_DEV_SETUP) < call_index(&fake, UI_DEV_CREATE));
    CHECK(call_index(&fake, UI_DEV_CREATE) == fake.call_count - 1);
    CHECK(call_index(&fake, UI_ABS_SETUP) < call_index(&fake, UI_DEV_SETUP));

    /* Force feedback: EV_FF + FF_RUMBLE, and the non-zero effect count that
     * UI_DEV_CREATE requires (the #156 EINVAL). */
    CHECK_EQ(call_count_of(&fake, UI_SET_EVBIT, EV_FF), 1);
    CHECK_EQ(call_count_of(&fake, UI_SET_FFBIT, FF_RUMBLE), 1);
    CHECK(fake.setup.ff_effects_max == UINPUT_DEV_FF_EFFECTS);
    CHECK(fake.setup.ff_effects_max > 0);

    /* Identity: the well-known Xbox pad, so apps bind their gamepad profile. */
    CHECK(strcmp(fake.setup.name, FUSION_NAME_ON) == 0);
    CHECK_EQ(fake.setup.id.vendor, FUSION_VID);
    CHECK_EQ(fake.setup.id.product, FUSION_PID);
    CHECK_EQ(fake.setup.id.bustype, BUS_USB);

    /* Every advertised key and axis is set, hats/triggers with their ranges. */
    CHECK_EQ(call_count_of(&fake, UI_SET_KEYBIT, BTN_A), 1);
    CHECK_EQ(call_count_of(&fake, UI_SET_KEYBIT, BTN_MODE), 1);
    CHECK_EQ(call_count_of(&fake, UI_SET_ABSBIT, ABS_HAT0X), 1);
    CHECK_EQ(call_count_of(&fake, UI_SET_ABSBIT, ABS_Z), 1);
    CHECK_EQ(call_count_of(&fake, UI_SET_ABSBIT, ABS_RX), 1);
    CHECK_EQ(call_count_of(&fake, UI_SET_ABSBIT, ABS_RY), 1);
    {
        const struct uinput_abs_setup *l2 = abs_setup_of(&fake, ABS_Z);
        const struct uinput_abs_setup *rx = abs_setup_of(&fake, ABS_RX);

        CHECK(l2 != NULL && l2->absinfo.minimum == 0 &&
              l2->absinfo.maximum == 255);
        CHECK(rx != NULL && rx->absinfo.minimum == -32768 &&
              rx->absinfo.maximum == 32767);
    }
    for (int i = 0; i < spec.key_count; i++) {
        if (spec.keys[i] == 0)
            continue;
        CHECK_EQ(call_count_of(&fake, UI_SET_KEYBIT, spec.keys[i]), 1);
    }
}

static void test_uinput_phase5_device(void)
{
    static const uint16_t keys[] = {
        /* The MCU keymap has holes for the D-pad bits: a 0 entry must never
         * reach the kernel. */
        BTN_TL, BTN_TR, BTN_A, 0, KEY_HOMEPAGE, KEY_BACK,
    };
    struct uinput_dev_spec spec;
    struct uinput_dev_ops ops;
    struct uinput_fake fake;
    bool rumble = true;
    int fd;

    fake_init(&fake, &ops);
    memset(&spec, 0, sizeof(spec));
    spec.name = FUSION_NAME_OFF;
    spec.bustype = BUS_USB;
    spec.vendor = FUSION_MCU_VID;
    spec.product = FUSION_MCU_PID;
    spec.version = 1;
    spec.keys = keys;
    spec.key_count = (int)(sizeof(keys) / sizeof(keys[0]));
    spec.axes = fusion_axis_codes;
    spec.axis_count = FUSION_AXIS_COUNT;
    spec.rumble = false;

    fd = uinput_dev_create(&ops, &spec, &rumble);
    CHECK(fd >= 0);
    /* Fusion off is the phase-5 device: no EV_FF, no FF bits, no effect
     * slots.  It must stay byte-for-byte the device apps already know. */
    CHECK(!rumble);
    CHECK_EQ(fake.creates, 1);
    CHECK_EQ(call_index(&fake, UI_DEV_SETUP) >= 0, 1);
    CHECK(call_count_of(&fake, UI_SET_EVBIT, EV_FF) == 0);
    CHECK(call_count_of(&fake, UI_SET_FFBIT, FF_RUMBLE) == 0);
    CHECK(call_count_of(&fake, UI_SET_EVBIT, EV_REL) == 0);
    CHECK(call_count_of(&fake, UI_SET_PROPBIT, INPUT_PROP_POINTER) == 0);
    /* Holes in the keymap are skipped, never set as code 0. */
    CHECK(call_count_of(&fake, UI_SET_KEYBIT, 0) == 0);
    CHECK(call_count_of(&fake, UI_SET_KEYBIT, BTN_A) == 1);
    CHECK_EQ(fake.setup.ff_effects_max, 0);
    CHECK(strcmp(fake.setup.name, FUSION_NAME_OFF) == 0);
    CHECK_EQ(fake.setup.id.vendor, FUSION_MCU_VID);
    CHECK_EQ(fake.setup.id.product, FUSION_MCU_PID);
}

static void test_uinput_ff_refused(void)
{
    struct uinput_dev_spec spec;
    struct uinput_dev_ops ops;
    struct uinput_fake fake;
    bool rumble = true;
    int fd;

    /* A kernel that does not take EV_FF: the pad must still be created, with
     * rumble honestly reported as unavailable. */
    fake_init(&fake, &ops);
    fake.ffbit_supported = false;
    fusion_spec(&spec);

    fd = uinput_dev_create(&ops, &spec, &rumble);
    CHECK(fd >= 0);
    CHECK(!rumble);
    CHECK_EQ(fake.opens, 2); /* first attempt without FF is closed again */
    CHECK_EQ(fake.closes, 1);
    CHECK_EQ(fake.creates, 1);
    CHECK_EQ(fake.setup.ff_effects_max, 0);
    CHECK(strcmp(fake.setup.name, FUSION_NAME_ON) == 0);
}

static void test_uinput_axis_range(void)
{
    int min = 0;
    int max = 0;

    uinput_dev_axis_range(ABS_BRAKE, &min, &max);
    CHECK_EQ(min, 0);
    CHECK_EQ(max, 255);
    uinput_dev_axis_range(ABS_GAS, &min, &max);
    CHECK_EQ(max, 255);
    uinput_dev_axis_range(ABS_HAT0X, &min, &max);
    CHECK_EQ(min, -1);
    CHECK_EQ(max, 1);
    uinput_dev_axis_range(ABS_HAT0Y, &min, &max);
    CHECK_EQ(min, -1);
    uinput_dev_axis_range(ABS_X, &min, &max);
    CHECK_EQ(min, -32768);
    CHECK_EQ(max, 32767);
    uinput_dev_axis_range(ABS_RZ, &min, &max);
    CHECK_EQ(max, 32767);
}

/* The #250 shadows carry per-axis ranges: an HID pad's ABS_Z trigger must
 * stay a trigger even though uinput_dev_axis_range(ABS_Z) is a stick's. */
static void test_uinput_absinfo_override(void)
{
    struct uinput_dev_spec spec;
    struct uinput_dev_ops ops;
    struct uinput_fake fake;
    struct input_absinfo ranges[2] = {
        { .minimum = 0, .maximum = 255 },
        { .minimum = -32768, .maximum = 32767 },
    };
    uint16_t axes[2] = { ABS_Z, ABS_X };
    bool rumble = true;
    const struct uinput_abs_setup *setup;
    int fd;

    fake_init(&fake, &ops);
    memset(&spec, 0, sizeof(spec));
    spec.name = "override";
    spec.bustype = BUS_USB;
    spec.axes = axes;
    spec.axis_count = 2;
    spec.absinfo = ranges;

    fd = uinput_dev_create(&ops, &spec, &rumble);
    CHECK(fd >= 0);
    CHECK_EQ(fake.abs_setup_count, 2);
    setup = abs_setup_of(&fake, ABS_Z);
    CHECK(setup != NULL);
    if (setup) {
        CHECK_EQ(setup->absinfo.minimum, 0);
        CHECK_EQ(setup->absinfo.maximum, 255);
    }
    setup = abs_setup_of(&fake, ABS_X);
    CHECK(setup != NULL);
    if (setup) {
        CHECK_EQ(setup->absinfo.minimum, -32768);
        CHECK_EQ(setup->absinfo.maximum, 32767);
    }
}

/* --- #156: external pad detection and hotplug ---------------------------- */

static void test_fusion_node_mergeable(void)
{
    struct fusion_node node;
    char key[FUSION_KEY_MAX];

    memset(&node, 0, sizeof(node));
    node.vendor = 0x0b05;
    node.product = 0x1b21;
    node.connection = FUSION_CONN_USB;
    node.name = "8BitDo Ultimate 2C";
    node.gamepad = true;
    CHECK(fusion_node_mergeable(&node, key, sizeof(key)));
    CHECK(strcmp(key, "0b05:1b21:usb") == 0);

    /* The same pad over Bluetooth keeps its own stable key. */
    node.connection = FUSION_CONN_BT;
    CHECK(fusion_node_mergeable(&node, key, sizeof(key)));
    CHECK(strcmp(key, "0b05:1b21:bt") == 0);

    /* Our own uinput device is never a pad, in either identity. */
    node.vendor = FUSION_VID;
    node.product = FUSION_PID;
    node.name = FUSION_NAME_ON;
    CHECK(!fusion_node_mergeable(&node, key, sizeof(key)));
    CHECK_EQ(key[0], '\0');
    node.vendor = FUSION_MCU_VID;
    node.product = FUSION_MCU_PID;
    node.name = FUSION_NAME_OFF;
    CHECK(!fusion_node_mergeable(&node, key, sizeof(key)));

    /* Motion-only and key-only nodes stay with their own subsystems. */
    node.vendor = 0x0001;
    node.product = 0x0001;
    node.name = "accelerometer";
    node.motion_only = true;
    CHECK(!fusion_node_mergeable(&node, key, sizeof(key)));
    node.motion_only = false;
    node.gamepad = false;
    CHECK(!fusion_node_mergeable(&node, key, sizeof(key)));

    /* A short buffer truncates the key but never overflows it. */
    node.gamepad = true;
    node.name = "pad";
    memset(key, 'x', sizeof(key));
    CHECK(fusion_node_mergeable(&node, key, 6));
    CHECK_EQ(strlen(key), 5);
    CHECK(fusion_node_mergeable(&node, NULL, 0));
}

static void test_fusion_hotplug(void)
{
    /* A pad that appears or disappears is a rescan now, not on the next
     * 2 s tick. */
    CHECK(fusion_hotplug_scan(IN_CREATE, "event7"));
    CHECK(fusion_hotplug_scan(IN_DELETE, "event7"));
    CHECK(fusion_hotplug_scan(IN_ATTRIB, "event12"));
    CHECK(fusion_hotplug_scan(IN_MOVED_FROM, "event3"));
    CHECK(fusion_hotplug_scan(IN_MOVED_TO, "event3"));
    /* Queue overflow and directory-level changes: look again. */
    CHECK(fusion_hotplug_scan(IN_Q_OVERFLOW, ""));
    CHECK(fusion_hotplug_scan(IN_CREATE, ""));
    CHECK(fusion_hotplug_scan(IN_CREATE, NULL));
    /* Nodes that are not event devices, and events we do not watch. */
    CHECK(!fusion_hotplug_scan(IN_CREATE, "mouse0"));
    CHECK(!fusion_hotplug_scan(IN_CREATE, "js0"));
    CHECK(!fusion_hotplug_scan(IN_IGNORED, "event7"));
    CHECK(!fusion_hotplug_scan(IN_OPEN, "event7"));
}

/* --- #74: out-of-range deadzone properties use the contract default ------ */

static void test_deadzone_props(void)
{
    struct deadzones dz;

    deadzones_default(&dz);
    unsetenv("persist.ashfall.pad.deadzone_inner");
    unsetenv("persist.ashfall.pad.deadzone_outer");
    unsetenv("persist.ashfall.pad.trigger_deadzone");
    deadzones_read(&dz);
    CHECK_EQ(dz.inner_pct, 5);
    CHECK_EQ(dz.outer_pct, 3);
    CHECK_EQ(dz.trigger_pct, 3);

    setenv("persist.ashfall.pad.deadzone_inner", "12", 1);
    setenv("persist.ashfall.pad.deadzone_outer", "0", 1);
    setenv("persist.ashfall.pad.trigger_deadzone", "30", 1);
    deadzones_read(&dz);
    CHECK_EQ(dz.inner_pct, 12);
    CHECK_EQ(dz.outer_pct, 0);
    CHECK_EQ(dz.trigger_pct, 30);

    /* Out of range is invalid, not "clamp to the boundary". */
    setenv("persist.ashfall.pad.deadzone_inner", "99", 1);
    setenv("persist.ashfall.pad.deadzone_outer", "99", 1);
    setenv("persist.ashfall.pad.trigger_deadzone", "-1", 1);
    deadzones_read(&dz);
    CHECK_EQ(dz.inner_pct, 5);
    CHECK_EQ(dz.outer_pct, 3);
    CHECK_EQ(dz.trigger_pct, 3);

    unsetenv("persist.ashfall.pad.deadzone_inner");
    unsetenv("persist.ashfall.pad.deadzone_outer");
    unsetenv("persist.ashfall.pad.trigger_deadzone");
}

/* --- #131: external-display gamepad pointer ------------------------------ */

#define CAPTURE_MAX 512

struct pointer_capture {
    int count;
    uint16_t type[CAPTURE_MAX];
    uint16_t code[CAPTURE_MAX];
    int32_t value[CAPTURE_MAX];
};

static void capture_emit(void *ctx, uint16_t type, uint16_t code, int32_t value)
{
    struct pointer_capture *cap = ctx;

    if (cap->count >= CAPTURE_MAX)
        return;
    cap->type[cap->count] = type;
    cap->code[cap->count] = code;
    cap->value[cap->count] = value;
    cap->count++;
}

static int capture_count(const struct pointer_capture *cap, uint16_t type,
                         uint16_t code, int32_t value)
{
    int count = 0;

    for (int i = 0; i < cap->count; i++) {
        if (cap->type[i] == type && cap->code[i] == code &&
            cap->value[i] == value)
            count++;
    }
    return count;
}

static int capture_sum(const struct pointer_capture *cap, uint16_t type,
                       uint16_t code)
{
    int sum = 0;

    for (int i = 0; i < cap->count; i++) {
        if (cap->type[i] == type && cap->code[i] == code)
            sum += cap->value[i];
    }
    return sum;
}

static int capture_max_abs(const struct pointer_capture *cap, uint16_t type,
                           uint16_t code)
{
    int best = 0;

    for (int i = 0; i < cap->count; i++) {
        int value;

        if (cap->type[i] != type || cap->code[i] != code)
            continue;
        value = cap->value[i] < 0 ? -cap->value[i] : cap->value[i];
        if (value > best)
            best = value;
    }
    return best;
}

static void test_pointer_switch(void)
{
    struct pointer_state ps;
    bool on = false;

    pointer_defaults(&ps);
    CHECK(!ps.on);
    CHECK(pointer_switch_parse("1", &on));
    CHECK(on);
    CHECK(pointer_switch_parse("0", &on));
    CHECK(!on);
    CHECK(!pointer_switch_parse("on", &on));
    CHECK(!pointer_switch_parse("2", &on));
    CHECK(!pointer_switch_parse("", &on));
    CHECK(!pointer_switch_parse(NULL, &on));

    /* Missing property: off, and the first read only adopts the default. */
    unsetenv(PROP_PAD_POINTER);
    pointer_defaults(&ps);
    CHECK(!pointer_switch_read(&ps));
    CHECK(!ps.on);
    CHECK(!pointer_switch_read(&ps));

    setenv(PROP_PAD_POINTER, "1", 1);
    CHECK(pointer_switch_read(&ps));
    CHECK(ps.on);
    CHECK(!pointer_switch_read(&ps));

    setenv(PROP_PAD_POINTER, "0", 1);
    CHECK(pointer_switch_read(&ps));
    CHECK(!ps.on);
    CHECK(!pointer_switch_read(&ps));

    /* A malformed value never flips the switch, and the adopted text stops a
     * log line every 250 ms. */
    CHECK(pointer_set_enabled(&ps, true));
    setenv(PROP_PAD_POINTER, "desktop", 1);
    CHECK(!pointer_switch_read(&ps));
    CHECK(ps.on);
    CHECK(!pointer_switch_read(&ps));

    /* The same text again is a no-op, not a re-adopt. */
    CHECK(!pointer_switch_observe(&ps, "desktop"));
    CHECK(ps.on);

    unsetenv(PROP_PAD_POINTER);
}

static void test_pointer_movement(void)
{
    struct pointer_state ps;
    struct pointer_capture cap;
    int64_t t = 1000;
    int total;

    /* Off: emits nothing, even with the right stick at full deflection. */
    pointer_defaults(&ps);
    memset(&cap, 0, sizeof(cap));
    pointer_frame(&ps, POINTER_KEY_R1, 0, 0, 32767, 32767, 255, t);
    for (int i = 0; i < 20; i++)
        pointer_tick(&ps, t + (int64_t)i * POINTER_TICK_MS, capture_emit, &cap, NULL);
    CHECK_EQ(cap.count, 0);
    CHECK(!ps.btn_left);
    CHECK(!ps.btn_right);

    /* On, full right deflection: the ramp reaches ~1200 px/s and never
     * exceeds it.  125 ticks is one second of motion. */
    CHECK(pointer_set_enabled(&ps, true));
    pointer_frame(&ps, 0, 0, 0, 32767, 0, 0, t);
    pointer_release(&ps, NULL, NULL, NULL);
    memset(&cap, 0, sizeof(cap));
    pointer_tick(&ps, t, capture_emit, &cap, NULL); /* prime the dt */
    for (int i = 1; i <= 125; i++)
        pointer_tick(&ps, t + (int64_t)i * POINTER_TICK_MS, capture_emit, &cap, NULL);
    total = capture_sum(&cap, EV_REL, REL_X);
    CHECK(total > 1000);
    CHECK(total <= 1200);
    CHECK(capture_max_abs(&cap, EV_REL, REL_X) <= 10);
    CHECK_EQ(capture_sum(&cap, EV_REL, REL_Y), 0);

    /* Left deflection moves left. */
    pointer_release(&ps, NULL, NULL, NULL);
    pointer_frame(&ps, 0, 0, 0, -32767, 0, 0, t);
    memset(&cap, 0, sizeof(cap));
    pointer_tick(&ps, t, capture_emit, &cap, NULL);
    for (int i = 1; i <= 40; i++)
        pointer_tick(&ps, t + (int64_t)i * POINTER_TICK_MS, capture_emit, &cap, NULL);
    CHECK(capture_sum(&cap, EV_REL, REL_X) < 0);

    /* The left stick scrolls, it never moves the cursor. */
    pointer_release(&ps, NULL, NULL, NULL);
    pointer_frame(&ps, 0, 32767, 0, 0, 0, 0, t);
    memset(&cap, 0, sizeof(cap));
    pointer_tick(&ps, t, capture_emit, &cap, NULL);
    for (int i = 1; i <= 40; i++)
        pointer_tick(&ps, t + (int64_t)i * POINTER_TICK_MS, capture_emit, &cap, NULL);
    CHECK_EQ(capture_sum(&cap, EV_REL, REL_X), 0);
    CHECK_EQ(capture_sum(&cap, EV_REL, REL_Y), 0);
}

static void test_pointer_deadzone_and_fraction(void)
{
    struct pointer_state ps;
    struct pointer_capture cap;
    int64_t t = 1000;
    int total = 0;

    memset(&cap, 0, sizeof(cap));
    pointer_defaults(&ps);
    pointer_set_enabled(&ps, true);

    /* 4.9 % of travel: inside the fixed 5 % deadzone, no motion at all. */
    pointer_frame(&ps, 0, 0, 0, 1600, 0, 0, t);
    pointer_tick(&ps, t, capture_emit, &cap, NULL);
    for (int i = 1; i <= 50; i++)
        pointer_tick(&ps, t + (int64_t)i * POINTER_TICK_MS, capture_emit, &cap, NULL);
    CHECK_EQ(capture_sum(&cap, EV_REL, REL_X), 0);

    /* Just above the deadzone the speed is far below 1 px/tick.  Without
     * fractional accumulation every tick would round to zero and the pointer
     * would never move. */
    pointer_release(&ps, NULL, NULL, NULL);
    pointer_frame(&ps, 0, 0, 0, 4000, 0, 0, t);
    memset(&cap, 0, sizeof(cap));
    pointer_tick(&ps, t, capture_emit, &cap, NULL);
    for (int i = 1; i <= 100; i++)
        pointer_tick(&ps, t + (int64_t)i * POINTER_TICK_MS, capture_emit, &cap, NULL);
    total = capture_sum(&cap, EV_REL, REL_X);
    CHECK(total >= 4);
    CHECK(total <= 30);
    CHECK_EQ(capture_max_abs(&cap, EV_REL, REL_X), 1);

    /* The scroll deadzone is per axis, not radial. */
    pointer_release(&ps, NULL, NULL, NULL);
    pointer_frame(&ps, 0, 1600, 1600, 0, 0, 0, t);
    memset(&cap, 0, sizeof(cap));
    pointer_tick(&ps, t, capture_emit, &cap, NULL);
    for (int i = 1; i <= 50; i++)
        pointer_tick(&ps, t + (int64_t)i * POINTER_TICK_MS, capture_emit, &cap, NULL);
    CHECK_EQ(capture_sum(&cap, EV_REL, REL_WHEEL), 0);
    CHECK_EQ(capture_sum(&cap, EV_REL, REL_HWHEEL), 0);
}

static void test_pointer_buttons(void)
{
    struct pointer_state ps;
    struct pointer_capture cap;
    int64_t t = 1000;

    memset(&cap, 0, sizeof(cap));
    pointer_defaults(&ps);
    pointer_set_enabled(&ps, true);

    /* R1 = left button; holding it is the drag gesture. */
    pointer_frame(&ps, POINTER_KEY_R1, 0, 0, 0, 0, 0, t);
    pointer_tick(&ps, t, capture_emit, &cap, NULL);
    CHECK(ps.btn_left);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_LEFT, 1), 1);

    /* Still held: one press, no repeats. */
    pointer_frame(&ps, POINTER_KEY_R1, 0, 0, 0, 0, 0, t + 8);
    pointer_tick(&ps, t + 8, capture_emit, &cap, NULL);
    CHECK(ps.btn_left);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_LEFT, 1), 1);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_LEFT, 0), 0);

    /* A, R3, L1 and L2 stay gamepad buttons: they must not click. */
    pointer_frame(&ps, POINTER_KEY_A | POINTER_KEY_R3, 0, 0, 0, 0, 0, t + 16);
    pointer_tick(&ps, t + 16, capture_emit, &cap, NULL);
    CHECK(!ps.btn_left);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_LEFT, 0), 1);

    /* R2 = right button, with 50 %/37.5 % hysteresis. */
    pointer_frame(&ps, 0, 0, 0, 0, 0, 255, t + 24);
    pointer_tick(&ps, t + 24, capture_emit, &cap, NULL);
    CHECK(ps.btn_right);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_RIGHT, 1), 1);
    pointer_frame(&ps, 0, 0, 0, 0, 0, 100, t + 32);
    pointer_tick(&ps, t + 32, capture_emit, &cap, NULL);
    CHECK(ps.btn_right);
    pointer_frame(&ps, 0, 0, 0, 0, 0, 90, t + 40);
    pointer_tick(&ps, t + 40, capture_emit, &cap, NULL);
    CHECK(!ps.btn_right);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_RIGHT, 0), 1);

    /* Right stick button / L1 stay gamepad buttons too. */
    pointer_frame(&ps, POINTER_KEY_L1, 0, 0, 0, 0, 0, t + 48);
    pointer_tick(&ps, t + 48, capture_emit, &cap, NULL);
    CHECK(!ps.btn_left);
    CHECK(!ps.btn_right);

    /* A change is followed by exactly one SYN in that tick. */
    CHECK(capture_count(&cap, EV_SYN, SYN_REPORT, 0) >= 1);
}

/* Advance the 125 Hz clock in whole ticks, so the daemon's internal tick
 * schedule stays aligned (a tick that lands early returns without running). */
static void advance(struct pointer_state *ps, struct pointer_capture *cap,
                    int64_t *now_ms, int64_t until_ms)
{
    while (*now_ms + POINTER_TICK_MS <= until_ms) {
        *now_ms += POINTER_TICK_MS;
        pointer_tick(ps, *now_ms, capture_emit, cap, NULL);
    }
}

static void test_pointer_scroll(void)
{
    struct pointer_state ps;
    struct pointer_capture cap;
    int64_t t = 1000;
    int64_t now = t;

    pointer_defaults(&ps);
    pointer_set_enabled(&ps, true);

    /* Stick up (negative ABS_Y): one wheel notch at once (+1 = scroll up),
     * then 60 ms repeats at full deflection. */
    memset(&cap, 0, sizeof(cap));
    pointer_frame(&ps, 0, 0, -32767, 0, 0, 0, now);
    pointer_tick(&ps, now, capture_emit, &cap, NULL);
    CHECK_EQ(capture_count(&cap, EV_REL, REL_WHEEL, 1), 1);
    advance(&ps, &cap, &now, t + 56);
    CHECK_EQ(capture_count(&cap, EV_REL, REL_WHEEL, 1), 1);
    advance(&ps, &cap, &now, t + 64);
    CHECK_EQ(capture_count(&cap, EV_REL, REL_WHEEL, 1), 2);
    advance(&ps, &cap, &now, t + 124);
    CHECK_EQ(capture_count(&cap, EV_REL, REL_WHEEL, 1), 3);

    /* Release stops it; the opposite direction clicks immediately. */
    pointer_frame(&ps, 0, 0, 0, 0, 0, 0, now);
    advance(&ps, &cap, &now, now + POINTER_TICK_MS);
    CHECK_EQ(capture_count(&cap, EV_REL, REL_WHEEL, -1), 0);
    pointer_frame(&ps, 0, 0, 32767, 0, 0, 0, now);
    advance(&ps, &cap, &now, now + POINTER_TICK_MS);
    CHECK_EQ(capture_count(&cap, EV_REL, REL_WHEEL, -1), 1);
    CHECK_EQ(capture_count(&cap, EV_REL, REL_WHEEL, 1), 3);

    /* A slight deflection repeats slowly (~250 ms), not at the 60 ms rate. */
    pointer_frame(&ps, 0, 0, 0, 0, 0, 0, now);
    advance(&ps, &cap, &now, now + POINTER_TICK_MS);
    memset(&cap, 0, sizeof(cap));
    pointer_frame(&ps, 0, 0, -1700, 0, 0, 0, now);
    advance(&ps, &cap, &now, now + 8);
    CHECK_EQ(capture_count(&cap, EV_REL, REL_WHEEL, 1), 1);
    advance(&ps, &cap, &now, now + 240);
    CHECK_EQ(capture_count(&cap, EV_REL, REL_WHEEL, 1), 1);
    advance(&ps, &cap, &now, now + 16);
    CHECK_EQ(capture_count(&cap, EV_REL, REL_WHEEL, 1), 2);

    /* Horizontal: stick right scrolls right (REL_HWHEEL +1), left -> -1. */
    pointer_frame(&ps, 0, 0, 0, 0, 0, 0, now);
    advance(&ps, &cap, &now, now + POINTER_TICK_MS);
    memset(&cap, 0, sizeof(cap));
    pointer_frame(&ps, 0, 32767, 0, 0, 0, 0, now);
    advance(&ps, &cap, &now, now + POINTER_TICK_MS);
    CHECK_EQ(capture_count(&cap, EV_REL, REL_HWHEEL, 1), 1);
    pointer_frame(&ps, 0, -32767, 0, 0, 0, 0, now);
    advance(&ps, &cap, &now, now + POINTER_TICK_MS);
    CHECK_EQ(capture_count(&cap, EV_REL, REL_HWHEEL, -1), 1);
    CHECK_EQ(capture_count(&cap, EV_REL, REL_WHEEL, 1), 0);
}

static void test_pointer_no_chord(void)
{
    struct pointer_state ps;
    struct pointer_capture cap;
    int64_t t = 1000;

    /* L1+R1+Start used to switch modes; now L1 is the left button and the
     * other two stay gamepad buttons.  Holding all three for 2 s must do
     * nothing but hold the left button. */
    memset(&cap, 0, sizeof(cap));
    pointer_defaults(&ps);
    pointer_set_enabled(&ps, true);
    pointer_frame(&ps, POINTER_KEY_L1 | POINTER_KEY_R1 | POINTER_KEY_START, 0, 0,
                  0, 0, 0, t);
    pointer_tick(&ps, t, capture_emit, &cap, NULL);
    for (int i = 1; i <= 250; i++)
        pointer_tick(&ps, t + (int64_t)i * POINTER_TICK_MS, capture_emit, &cap, NULL);
    CHECK(ps.on);
    CHECK(ps.btn_left);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_LEFT, 1), 1);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_LEFT, 0), 0);
}

static void test_pointer_release(void)
{
    struct pointer_state ps;
    struct pointer_capture cap;
    int64_t t = 1000;
    int emitted;

    memset(&cap, 0, sizeof(cap));
    pointer_defaults(&ps);
    pointer_set_enabled(&ps, true);

    /* R1 + R2 pulled: both buttons down, plus a scroll in flight. */
    pointer_frame(&ps, POINTER_KEY_R1, 0, -32767, 0, 0, 255, t);
    pointer_tick(&ps, t, capture_emit, &cap, NULL);
    CHECK(ps.btn_left);
    CHECK(ps.btn_right);
    CHECK_EQ(capture_count(&cap, EV_REL, REL_WHEEL, 1), 1);

    emitted = pointer_release(&ps, capture_emit, &cap, NULL);
    CHECK_EQ(emitted, 2);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_LEFT, 0), 1);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_RIGHT, 0), 1);
    CHECK_EQ(capture_count(&cap, EV_SYN, SYN_REPORT, 0), 2);
    CHECK(!ps.btn_left);
    CHECK(!ps.btn_right);
    CHECK(ps.vx == 0.0);
    CHECK(ps.frac_x == 0.0);
    CHECK(!ps.scroll_y.held);

    /* Nothing held: no second release. */
    CHECK_EQ(pointer_release(&ps, capture_emit, &cap, NULL), 0);

    /* Silent release still clears the state (GRAB ON / shutdown path). */
    pointer_frame(&ps, POINTER_KEY_R1, 0, 0, 0, 0, 0, t + 8);
    pointer_tick(&ps, t + 8, capture_emit, &cap, NULL);
    CHECK(ps.btn_left);
    CHECK_EQ(pointer_release(&ps, NULL, NULL, NULL), 0);
    CHECK(!ps.btn_left);
}

static void test_pointer_stale_frame(void)
{
    struct pointer_state ps;
    struct pointer_capture cap;
    int64_t t = 1000;

    memset(&cap, 0, sizeof(cap));
    pointer_defaults(&ps);
    pointer_set_enabled(&ps, true);
    pointer_frame(&ps, POINTER_KEY_R1, 0, 0, 32767, 0, 0, t);
    pointer_tick(&ps, t, capture_emit, &cap, NULL);
    CHECK(ps.btn_left);

    /* The MCU went quiet for >2 s: the held click must not stay down and the
     * stick must stop. */
    pointer_tick(&ps, t + POINTER_FRAME_TIMEOUT_MS + 1, capture_emit, &cap, NULL);
    CHECK(!ps.btn_left);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_LEFT, 0), 1);
    CHECK_EQ(capture_sum(&cap, EV_REL, REL_X), 0);
}

static void test_pointer_timeout(void)
{
    struct pointer_state ps;

    pointer_defaults(&ps);
    CHECK_EQ(pointer_timeout_ms(&ps, 1000), -1);

    pointer_set_enabled(&ps, true);
    CHECK_EQ(pointer_timeout_ms(&ps, 1000), 1);
    pointer_release(&ps, NULL, NULL, NULL);
    /* pointer_release() resets the tick reference: the first tick primes it. */
    CHECK_EQ(pointer_timeout_ms(&ps, 1000), 1);

    CHECK(pointer_set_enabled(&ps, false));
    CHECK_EQ(pointer_timeout_ms(&ps, 1000), -1);
}

static void test_uinput_pointer_device(void)
{
    struct uinput_dev_spec spec;
    struct uinput_dev_ops ops;
    struct uinput_fake fake;
    bool rumble = true;
    int fd;

    fake_init(&fake, &ops);
    memset(&spec, 0, sizeof(spec));
    spec.name = POINTER_NAME;
    spec.bustype = BUS_USB;
    spec.vendor = POINTER_VID;
    spec.product = POINTER_PID;
    spec.version = 1;
    spec.keys = pointer_keys;
    spec.key_count = pointer_key_count;
    spec.rels = pointer_rels;
    spec.rel_count = pointer_rel_count;
    spec.props = pointer_props;
    spec.prop_count = pointer_prop_count;

    fd = uinput_dev_create(&ops, &spec, &rumble);
    CHECK(fd >= 0);
    CHECK(!rumble);
    CHECK_EQ(fake.creates, 1);
    CHECK(strcmp(fake.setup.name, POINTER_NAME) == 0);
    CHECK_EQ(fake.setup.id.vendor, POINTER_VID);
    CHECK_EQ(fake.setup.id.product, POINTER_PID);
    CHECK_EQ(fake.setup.id.bustype, BUS_USB);
    CHECK_EQ(fake.setup.ff_effects_max, 0);

    /* A pointer, not a gamepad: EV_KEY/EV_REL/EV_SYN only. */
    CHECK_EQ(call_count_of(&fake, UI_SET_EVBIT, EV_KEY), 1);
    CHECK_EQ(call_count_of(&fake, UI_SET_EVBIT, EV_REL), 1);
    CHECK_EQ(call_count_of(&fake, UI_SET_EVBIT, EV_SYN), 1);
    CHECK_EQ(call_count_of(&fake, UI_SET_EVBIT, EV_ABS), 0);
    CHECK_EQ(call_count_of(&fake, UI_SET_EVBIT, EV_FF), 0);

    for (int i = 0; i < pointer_key_count; i++)
        CHECK_EQ(call_count_of(&fake, UI_SET_KEYBIT, pointer_keys[i]), 1);
    for (int i = 0; i < pointer_rel_count; i++)
        CHECK_EQ(call_count_of(&fake, UI_SET_RELBIT, pointer_rels[i]), 1);
    CHECK_EQ(call_count_of(&fake, UI_SET_PROPBIT, INPUT_PROP_POINTER), 1);

    /* The two buttons the new mapping drives are part of the capability set. */
    {
        bool left = false;
        bool right = false;

        for (int i = 0; i < pointer_key_count; i++) {
            left = left || pointer_keys[i] == BTN_LEFT;
            right = right || pointer_keys[i] == BTN_RIGHT;
        }
        CHECK(left);
        CHECK(right);
    }
}

/* --- #250: shared buttons, per-source state, per-pad shadows --------------- */

#define SHADOW_VID 0x045e
#define SHADOW_PID 0x0b12

static void absinfo_set(struct fusion_absinfo *info, uint16_t code, int min,
                        int max)
{
    info[code].present = true;
    info[code].minimum = min;
    info[code].maximum = max;
}

struct shadow_fix {
    struct shadow_source src;
    struct fusion_absinfo absinfo[FUSION_ABS_MAX];
    uint8_t keybits[FUSION_BITS_BYTES(KEY_MAX + 1)];
    uint8_t absbits[FUSION_BITS_BYTES(ABS_MAX + 1)];
    uint16_t axis_src[FUSION_AXIS_COUNT];
};

static void shadow_fix_bits(uint8_t *bits, size_t len, const uint16_t *codes,
                            int count)
{
    memset(bits, 0, len);
    for (int i = 0; i < count; i++)
        fusion_bits_set(bits, codes[i]);
}

/* Android/VirtualGamepad convention: triggers on ABS_BRAKE/ABS_GAS, right
 * stick on ABS_Z/ABS_RZ.  The trigger range is 0..1023 to prove the rescale. */
static void shadow_fix_android(struct shadow_fix *fix)
{
    static const uint16_t keys[] = {
        BTN_A, BTN_B, BTN_X, BTN_Y, BTN_TL, BTN_TR, BTN_START, BTN_SELECT,
    };
    static const uint16_t abs[] = {
        ABS_X, ABS_Y, ABS_Z, ABS_RZ, ABS_BRAKE, ABS_GAS, ABS_HAT0X, ABS_HAT0Y,
    };
    static char name[] = "Generic USB Pad";

    memset(fix, 0, sizeof(*fix));
    fix->src.name = name;
    fix->src.id.bustype = BUS_USB;
    fix->src.id.vendor = SHADOW_VID;
    fix->src.id.product = SHADOW_PID;
    fix->src.id.version = 0x0900;
    shadow_fix_bits(fix->keybits, sizeof(fix->keybits), keys,
                    (int)(sizeof(keys) / sizeof(keys[0])));
    shadow_fix_bits(fix->absbits, sizeof(fix->absbits), abs,
                    (int)(sizeof(abs) / sizeof(abs[0])));
    absinfo_set(fix->absinfo, ABS_X, -32768, 32767);
    absinfo_set(fix->absinfo, ABS_Y, -32768, 32767);
    absinfo_set(fix->absinfo, ABS_Z, -32768, 32767);
    absinfo_set(fix->absinfo, ABS_RZ, -32768, 32767);
    absinfo_set(fix->absinfo, ABS_BRAKE, 0, 1023);
    absinfo_set(fix->absinfo, ABS_GAS, 0, 1023);
    absinfo_set(fix->absinfo, ABS_HAT0X, -1, 1);
    absinfo_set(fix->absinfo, ABS_HAT0Y, -1, 1);
    fusion_axis_sources(fix->absinfo, fix->axis_src);
    fix->src.keybits = fix->keybits;
    fix->src.keybits_len = sizeof(fix->keybits);
    fix->src.absbits = fix->absbits;
    fix->src.absbits_len = sizeof(fix->absbits);
    fix->src.absinfo = fix->absinfo;
    fix->src.axis_src = fix->axis_src;
}

/* HID Xbox convention: triggers on ABS_Z/ABS_RZ (small unipolar), right stick
 * on ABS_RX/ABS_RY.  The shadow must keep the trigger a trigger. */
static void shadow_fix_hid(struct shadow_fix *fix)
{
    static const uint16_t keys[] = { BTN_SOUTH, BTN_EAST, BTN_TR };
    static const uint16_t abs[] = {
        ABS_X, ABS_Y, ABS_Z, ABS_RZ, ABS_RX, ABS_RY, ABS_HAT0X,
    };
    static char name[] = "Xbox Wireless Controller";

    memset(fix, 0, sizeof(*fix));
    fix->src.name = name;
    fix->src.id.bustype = BUS_USB;
    fix->src.id.vendor = SHADOW_VID;
    fix->src.id.product = SHADOW_PID;
    fix->src.id.version = 0x0e00;
    shadow_fix_bits(fix->keybits, sizeof(fix->keybits), keys,
                    (int)(sizeof(keys) / sizeof(keys[0])));
    shadow_fix_bits(fix->absbits, sizeof(fix->absbits), abs,
                    (int)(sizeof(abs) / sizeof(abs[0])));
    absinfo_set(fix->absinfo, ABS_X, -32768, 32767);
    absinfo_set(fix->absinfo, ABS_Y, -32768, 32767);
    absinfo_set(fix->absinfo, ABS_Z, 0, 255);
    absinfo_set(fix->absinfo, ABS_RZ, 0, 255);
    absinfo_set(fix->absinfo, ABS_RX, -32768, 32767);
    absinfo_set(fix->absinfo, ABS_RY, -32768, 32767);
    absinfo_set(fix->absinfo, ABS_HAT0X, -1, 1);
    fusion_axis_sources(fix->absinfo, fix->axis_src);
    fix->src.keybits = fix->keybits;
    fix->src.keybits_len = sizeof(fix->keybits);
    fix->src.absbits = fix->absbits;
    fix->src.absbits_len = sizeof(fix->absbits);
    fix->src.absinfo = fix->absinfo;
    fix->src.axis_src = fix->axis_src;
}

static void test_pointer_shared_buttons(void)
{
    struct pointer_shared sh;
    struct pointer_capture cap;

    pointer_shared_init(&sh);
    memset(&cap, 0, sizeof(cap));

    /* The first source's press reaches the device. */
    CHECK_EQ(pointer_shared_button(&sh, true, true, capture_emit, &cap), 1);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_LEFT, 1), 1);
    /* A second source pressing the same button: the device sees nothing. */
    CHECK_EQ(pointer_shared_button(&sh, true, true, capture_emit, &cap), 0);
    /* The first source letting go must not release under the second. */
    CHECK_EQ(pointer_shared_button(&sh, true, false, capture_emit, &cap), 0);
    /* The last holder does. */
    CHECK_EQ(pointer_shared_button(&sh, true, false, capture_emit, &cap), 1);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_LEFT, 0), 1);

    /* The right button is tracked independently. */
    CHECK_EQ(pointer_shared_button(&sh, false, true, capture_emit, &cap), 1);
    CHECK_EQ(pointer_shared_button(&sh, false, true, capture_emit, &cap), 0);
    /* One claim dropping under another: no release yet. */
    CHECK_EQ(pointer_shared_button(&sh, false, false, capture_emit, &cap), 0);
    /* The last holder does. */
    CHECK_EQ(pointer_shared_button(&sh, false, false, capture_emit, &cap), 1);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_RIGHT, 0), 1);
    /* A silent claim drop (emit NULL) still frees the button for the next
     * press. */
    CHECK_EQ(pointer_shared_button(&sh, false, true, capture_emit, &cap), 1);
    CHECK_EQ(pointer_shared_button(&sh, false, false, NULL, NULL), 0);
    CHECK_EQ(pointer_shared_button(&sh, false, true, capture_emit, &cap), 1);

    /* Clearing forgets claims held without a release. */
    CHECK_EQ(pointer_shared_button(&sh, true, true, capture_emit, &cap), 1);
    pointer_shared_clear(&sh);
    memset(&cap, 0, sizeof(cap));
    CHECK_EQ(pointer_shared_button(&sh, true, true, capture_emit, &cap), 1);
}

static void test_pointer_tick_shared(void)
{
    struct pointer_state a;
    struct pointer_state b;
    struct pointer_shared sh;
    struct pointer_capture cap;

    pointer_defaults(&a);
    pointer_defaults(&b);
    pointer_shared_init(&sh);
    pointer_set_enabled(&a, true);
    pointer_set_enabled(&b, true);
    memset(&cap, 0, sizeof(cap));

    /* Two sources press R1 within the same tick: exactly one press. */
    pointer_frame(&a, POINTER_KEY_R1, 0, 0, 0, 0, 0, 1000);
    pointer_frame(&b, POINTER_KEY_R1, 0, 0, 0, 0, 0, 1000);
    pointer_tick(&a, 1000, capture_emit, &cap, &sh);
    pointer_tick(&b, 1000, capture_emit, &cap, &sh);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_LEFT, 1), 1);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_LEFT, 0), 0);

    /* The first source releases: the button stays down for the second. */
    pointer_frame(&a, 0, 0, 0, 0, 0, 0, 1016);
    pointer_tick(&a, 1016, capture_emit, &cap, &sh);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_LEFT, 0), 0);
    pointer_frame(&b, 0, 0, 0, 0, 0, 0, 1032);
    pointer_tick(&b, 1032, capture_emit, &cap, &sh);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_LEFT, 0), 1);
}

static void test_pointer_release_shared(void)
{
    struct pointer_state mcu;
    struct pointer_state pad;
    struct pointer_shared sh;
    struct pointer_capture cap;

    pointer_defaults(&mcu);
    pointer_defaults(&pad);
    pointer_shared_init(&sh);
    pointer_set_enabled(&mcu, true);
    pointer_set_enabled(&pad, true);
    memset(&cap, 0, sizeof(cap));

    /* MCU and pad both hold R1: one press. */
    pointer_frame(&mcu, POINTER_KEY_R1, 0, 0, 0, 0, 0, 1000);
    pointer_frame(&pad, POINTER_KEY_R1, 0, 0, 0, 0, 0, 1000);
    pointer_tick(&mcu, 1000, capture_emit, &cap, &sh);
    pointer_tick(&pad, 1000, capture_emit, &cap, &sh);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_LEFT, 1), 1);

    /* The pad is unplugged mid-press (pad_drop's release path): the button
     * stays down, the pad's claim is gone. */
    CHECK_EQ(pointer_release(&pad, capture_emit, &cap, &sh), 0);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_LEFT, 0), 0);
    pointer_frame(&pad, 0, 0, 0, 0, 0, 0, 1016);
    CHECK_EQ(pointer_tick(&pad, 1016, capture_emit, &cap, &sh), 0);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_LEFT, 0), 0);

    /* The MCU source releases: the device sees exactly one release. */
    pointer_frame(&mcu, 0, 0, 0, 0, 0, 0, 1016);
    pointer_tick(&mcu, 1016, capture_emit, &cap, &sh);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_LEFT, 0), 1);
}

static void test_pointer_per_source(void)
{
    struct pointer_state a;
    struct pointer_state b;
    struct pointer_capture cap;
    struct pointer_capture cap_b;

    pointer_defaults(&a);
    pointer_defaults(&b);
    pointer_set_enabled(&a, true);
    pointer_set_enabled(&b, true);

    /* A scrolls with its left stick while B sits in the deadzone: B emits
     * nothing and A's repeat cadence is its own.  Stick up (negative ABS_Y)
     * is REL_WHEEL +1. */
    pointer_frame(&a, 0, 0, -20000, 0, 0, 0, 1000);
    pointer_frame(&b, 0, 0, 0, 0, 0, 0, 1000);
    memset(&cap, 0, sizeof(cap));
    pointer_tick(&a, 1000, capture_emit, &cap, NULL);
    pointer_tick(&b, 1000, capture_emit, &cap, NULL);
    CHECK_EQ(capture_count(&cap, EV_REL, REL_WHEEL, 1), 1);
    for (int i = 1; i <= 40; i++) {
        int64_t t = 1000 + (int64_t)i * 8;

        pointer_frame(&a, 0, 0, -32767, 0, 0, 0, t);
        pointer_tick(&a, t, capture_emit, &cap, NULL);
        pointer_tick(&b, t, capture_emit, &cap, NULL);
    }
    CHECK(capture_count(&cap, EV_REL, REL_WHEEL, 1) > 3);
    CHECK_EQ(capture_count(&cap, EV_REL, REL_WHEEL, -1), 0);

    /* B's own stick scrolls the other way without A's state moving. */
    pointer_frame(&a, 0, 0, 0, 0, 0, 0, 1332);
    pointer_frame(&b, 0, 0, 20000, 0, 0, 0, 1332);
    pointer_tick(&a, 1332, capture_emit, &cap, NULL);
    pointer_tick(&b, 1332, capture_emit, &cap, NULL);
    CHECK(capture_count(&cap, EV_REL, REL_WHEEL, -1) >= 1);

    /* Velocity and fraction are per source: A's right stick moves the
     * cursor, B's idle state contributes nothing. */
    memset(&cap, 0, sizeof(cap));
    memset(&cap_b, 0, sizeof(cap_b));
    pointer_frame(&a, 0, 0, 0, 32767, 0, 0, 2000);
    pointer_frame(&b, 0, 0, 0, 0, 0, 0, 2000);
    pointer_tick(&a, 2000, capture_emit, &cap, NULL);
    pointer_tick(&b, 2000, capture_emit, &cap_b, NULL);
    for (int i = 1; i <= 40; i++) {
        int64_t t = 2000 + (int64_t)i * 8;

        pointer_frame(&a, 0, 0, 0, 32767, 0, 0, t);
        pointer_frame(&b, 0, 0, 0, 0, 0, 0, t);
        pointer_tick(&a, t, capture_emit, &cap, NULL);
        pointer_tick(&b, t, capture_emit, &cap_b, NULL);
    }
    CHECK(capture_sum(&cap, EV_REL, REL_X) > 0);
    CHECK_EQ(capture_sum(&cap_b, EV_REL, REL_X), 0);
    CHECK_EQ(capture_sum(&cap_b, EV_REL, REL_Y), 0);
}

/* The spec constructor must own every field: poison first, then build. */
static void spec_poison(struct uinput_dev_spec *spec)
{
    memset(spec, 0xAA, sizeof(*spec));
}

static void test_shadow_spec_caps(void)
{
    struct shadow_fix fix;
    struct shadow_spec_buf buf;
    struct uinput_dev_spec spec;
    struct uinput_dev_ops ops;
    struct uinput_fake fake;
    const struct uinput_abs_setup *setup;
    bool rumble = true;
    int fd;

    shadow_fix_android(&fix);
    shadow_spec(&fix.src, &buf, &spec);
    /* Poisoned storage: the constructor must have zeroed every field it
     * does not set itself, or build() walks wild rel/prop lists. */
    spec_poison(&spec);
    shadow_spec(&fix.src, &buf, &spec);
    CHECK_EQ(spec.rel_count, 0);
    CHECK_EQ(spec.prop_count, 0);
    CHECK(spec.rels == NULL);
    CHECK(spec.props == NULL);
    CHECK_EQ(spec.rumble, false);
    fake_init(&fake, &ops);
    fd = uinput_dev_create(&ops, &spec, &rumble);
    CHECK(fd >= 0);
    CHECK(!rumble);
    CHECK_EQ(fake.creates, 1);
    CHECK(strcmp(fake.setup.name, "Generic USB Pad") == 0);
    CHECK_EQ(fake.setup.id.vendor, SHADOW_VID);
    CHECK_EQ(fake.setup.id.product, SHADOW_PID);
    CHECK_EQ(fake.setup.id.bustype, BUS_USB);
    CHECK_EQ(fake.setup.id.version, 0x0900);
    /* Never rumble: a shadow does not relay force feedback. */
    CHECK_EQ(fake.setup.ff_effects_max, 0);
    CHECK_EQ(call_count_of(&fake, UI_SET_EVBIT, EV_FF), 0);
    CHECK_EQ(call_count_of(&fake, UI_SET_FFBIT, FF_RUMBLE), 0);
    /* A gamepad pass-through: no relative axes, no pointer props. */
    CHECK_EQ(call_count_of(&fake, UI_SET_EVBIT, EV_KEY), 1);
    CHECK_EQ(call_count_of(&fake, UI_SET_EVBIT, EV_ABS), 1);
    CHECK_EQ(call_count_of(&fake, UI_SET_EVBIT, EV_SYN), 1);
    CHECK_EQ(call_count_of(&fake, UI_SET_EVBIT, EV_REL), 0);
    CHECK_EQ(call_count_of(&fake, UI_SET_RELBIT, REL_X), 0);
    CHECK_EQ(call_count_of(&fake, UI_SET_PROPBIT, INPUT_PROP_POINTER), 0);
    /* Every key and axis the pad advertises is mirrored. */
    for (int code = 1; code <= KEY_MAX; code++) {
        bool set = (bool)((fix.keybits[code / 8] >> (code % 8)) & 1);

        CHECK_EQ(call_count_of(&fake, UI_SET_KEYBIT, (unsigned long)code) > 0,
                 set);
    }
    for (int code = 0; code <= ABS_MAX; code++) {
        bool set = (bool)((fix.absbits[code / 8] >> (code % 8)) & 1);

        CHECK_EQ(call_count_of(&fake, UI_SET_ABSBIT, (unsigned long)code) > 0,
                 set);
    }
    /* Canonical ranges for the codes that feed a slot. */
    setup = abs_setup_of(&fake, ABS_X);
    CHECK(setup != NULL);
    if (setup) {
        CHECK_EQ(setup->absinfo.minimum, -32768);
        CHECK_EQ(setup->absinfo.maximum, 32767);
    }
    setup = abs_setup_of(&fake, ABS_GAS); /* the R2 slot: trigger range */
    CHECK(setup != NULL);
    if (setup) {
        CHECK_EQ(setup->absinfo.minimum, 0);
        CHECK_EQ(setup->absinfo.maximum, 255);
    }
    setup = abs_setup_of(&fake, ABS_HAT0X);
    CHECK(setup != NULL);
    if (setup) {
        CHECK_EQ(setup->absinfo.minimum, -1);
        CHECK_EQ(setup->absinfo.maximum, 1);
    }
}

static void test_shadow_spec_hid(void)
{
    struct shadow_fix fix;
    struct shadow_spec_buf buf;
    struct uinput_dev_spec spec;
    struct uinput_dev_ops ops;
    struct uinput_fake fake;
    const struct uinput_abs_setup *setup;
    bool rumble = false;

    shadow_fix_hid(&fix);
    CHECK_EQ(shadow_axis_slot(&fix.src, ABS_X), FUSION_AXIS_LX);
    CHECK_EQ(shadow_axis_slot(&fix.src, ABS_Z), FUSION_AXIS_L2);
    CHECK_EQ(shadow_axis_slot(&fix.src, ABS_RX), FUSION_AXIS_RX);
    CHECK_EQ(shadow_axis_slot(&fix.src, ABS_BRAKE), -1);

    spec_poison(&spec);
    shadow_spec(&fix.src, &buf, &spec);
    CHECK_EQ(spec.rel_count, 0);
    CHECK_EQ(spec.prop_count, 0);
    fake_init(&fake, &ops);
    CHECK(uinput_dev_create(&ops, &spec, &rumble) >= 0);
    /* ABS_Z is this pad's left trigger: the canonical trigger range, not the
     * right-stick range the code itself would suggest. */
    setup = abs_setup_of(&fake, ABS_Z);
    CHECK(setup != NULL);
    if (setup) {
        CHECK_EQ(setup->absinfo.minimum, 0);
        CHECK_EQ(setup->absinfo.maximum, 255);
    }
    setup = abs_setup_of(&fake, ABS_RX);
    CHECK(setup != NULL);
    if (setup) {
        CHECK_EQ(setup->absinfo.minimum, -32768);
        CHECK_EQ(setup->absinfo.maximum, 32767);
    }
    /* Codes that feed no slot keep the pad's own range. */
    CHECK_EQ(fusion_slot_pointer_owned(FUSION_AXIS_L2), false);
}

static void test_shadow_route(void)
{
    struct shadow_fix fix;
    struct shadow_state ss;
    struct pointer_capture cap;

    shadow_fix_android(&fix);
    shadow_state_init(&ss);

    /* While the pointer consumes, the owned inputs never reach the shadow:
     * R1 suppressed, sticks and R2 at rest. */
    memset(&cap, 0, sizeof(cap));
    CHECK_EQ(shadow_route_event(&fix.src, &ss, true, EV_KEY, BTN_TR, 1,
                                capture_emit, &cap), 0);
    CHECK_EQ(shadow_route_event(&fix.src, &ss, true, EV_ABS, ABS_GAS, 800,
                                capture_emit, &cap), 0);
    CHECK_EQ(shadow_route_event(&fix.src, &ss, true, EV_ABS, ABS_X, 12345,
                                capture_emit, &cap), 0);
    CHECK_EQ(shadow_route_event(&fix.src, &ss, true, EV_ABS, ABS_Z, -20000,
                                capture_emit, &cap), 0);
    CHECK_EQ(cap.count, 0);
    /* Every other button still reaches the app. */
    CHECK_EQ(shadow_route_event(&fix.src, &ss, true, EV_KEY, BTN_A, 1,
                                capture_emit, &cap), 1);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_A, 1), 1);
    /* Non-owned axes are rescaled into the canonical range: 0..1023 -> 0..255. */
    CHECK_EQ(shadow_route_event(&fix.src, &ss, true, EV_ABS, ABS_BRAKE, 1023,
                                capture_emit, &cap), 1);
    CHECK_EQ(capture_count(&cap, EV_ABS, ABS_BRAKE, 255), 1);
    /* Everything else passes through; SYN only ends a forwarded report. */
    CHECK_EQ(shadow_route_event(&fix.src, &ss, true, EV_MSC, MSC_SCAN, 4,
                                capture_emit, &cap), 1);
    CHECK_EQ(shadow_route_event(&fix.src, &ss, true, EV_SYN, SYN_REPORT, 0,
                                capture_emit, &cap), 1);
    CHECK_EQ(shadow_route_event(&fix.src, &ss, true, EV_SYN, SYN_REPORT, 0,
                                capture_emit, &cap), 0);
    /* An FF event is never forwarded: the shadow has no EV_FF. */
    CHECK_EQ(shadow_route_event(&fix.src, &ss, true, EV_FF, 0, 1,
                                capture_emit, &cap), 0);

    /* Gate off (the pointer device went away): everything flows again. */
    memset(&cap, 0, sizeof(cap));
    shadow_state_init(&ss);
    CHECK_EQ(shadow_route_event(&fix.src, &ss, false, EV_ABS, ABS_GAS, 1023,
                                capture_emit, &cap), 1);
    CHECK_EQ(capture_count(&cap, EV_ABS, ABS_GAS, 255), 1);
    CHECK_EQ(shadow_route_event(&fix.src, &ss, false, EV_KEY, BTN_TR, 1,
                                capture_emit, &cap), 1);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_TR, 1), 1);

    /* Gate back on: the stale nonzero values go to rest exactly once. */
    CHECK_EQ(shadow_route_event(&fix.src, &ss, true, EV_ABS, ABS_GAS, 500,
                                capture_emit, &cap), 1);
    CHECK_EQ(capture_count(&cap, EV_ABS, ABS_GAS, 0), 1);
    CHECK_EQ(shadow_route_event(&fix.src, &ss, true, EV_ABS, ABS_GAS, 600,
                                capture_emit, &cap), 0);
    CHECK_EQ(shadow_route_event(&fix.src, &ss, true, EV_KEY, BTN_TR, 0,
                                capture_emit, &cap), 1);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_TR, 0), 1);
    CHECK_EQ(shadow_route_event(&fix.src, &ss, true, EV_KEY, BTN_TR, 1,
                                capture_emit, &cap), 0);
    CHECK_EQ(capture_count(&cap, EV_KEY, BTN_TR, 1), 1); /* still one */

    /* Identity rescale: an already-canonical axis passes unchanged. */
    memset(&cap, 0, sizeof(cap));
    shadow_state_init(&ss);
    CHECK_EQ(shadow_route_event(&fix.src, &ss, false, EV_ABS, ABS_Z, -9000,
                                capture_emit, &cap), 1);
    CHECK_EQ(capture_count(&cap, EV_ABS, ABS_Z, -9000), 1);
    /* The HID fixture's ABS_Z trigger rescales to the trigger range. */
    shadow_fix_hid(&fix);
    shadow_state_init(&ss);
    memset(&cap, 0, sizeof(cap));
    CHECK_EQ(shadow_route_event(&fix.src, &ss, false, EV_ABS, ABS_Z, 128,
                                capture_emit, &cap), 1);
    CHECK_EQ(capture_count(&cap, EV_ABS, ABS_Z, 128), 1);
    /* The left trigger (ABS_Z here) is not pointer-owned: it flows even with
     * the pointer consuming. */
    CHECK_EQ(shadow_route_event(&fix.src, &ss, true, EV_ABS, ABS_Z, 128,
                                capture_emit, &cap), 1);
    CHECK_EQ(capture_count(&cap, EV_ABS, ABS_Z, 128), 2);
    /* The right trigger (ABS_RZ here) is owned: at rest while consuming. */
    CHECK_EQ(shadow_route_event(&fix.src, &ss, true, EV_ABS, ABS_RZ, 128,
                                capture_emit, &cap), 0);
}

static void test_screen_state(void)
{
    unsetenv("debug.tracing.screen_state");
    CHECK(input_screen_is_on());

    setenv("debug.tracing.screen_state", "", 1);
    CHECK(input_screen_is_on());

    setenv("debug.tracing.screen_state", "2", 1);
    CHECK(input_screen_is_on());

    setenv("debug.tracing.screen_state", "1", 1);
    CHECK(!input_screen_is_on());

    setenv("debug.tracing.screen_state", "3", 1);
    CHECK(input_screen_is_on());

    unsetenv("debug.tracing.screen_state");

    /* Internal gamepad override while docked with screen off. */
    unsetenv("ashfall.ui.dock_active");
    unsetenv("persist.ashfall.dock.internal_gamepad");
    CHECK(input_mcu_wanted());

    setenv("debug.tracing.screen_state", "1", 1);
    CHECK(!input_mcu_wanted());
    /* Docked with internal screen off keeps the MCU active by default (#299). */
    setenv("ashfall.ui.dock_active", "1", 1);
    CHECK(input_mcu_wanted());
    setenv("persist.ashfall.dock.internal_gamepad", "1", 1);
    CHECK(input_mcu_wanted());
    setenv("persist.ashfall.dock.internal_gamepad", "0", 1);
    CHECK(!input_mcu_wanted());
    unsetenv("ashfall.ui.dock_active");
    setenv("persist.ashfall.dock.internal_gamepad", "1", 1);
    CHECK(!input_mcu_wanted());

    unsetenv("debug.tracing.screen_state");
    unsetenv("ashfall.ui.dock_active");
    unsetenv("persist.ashfall.dock.internal_gamepad");
}

struct syskey_capture_event {
    enum syskey_kind kind;
    uint16_t code;
    bool down;
};

struct syskey_capture {
    struct syskey_capture_event ev[16];
    int count;
};

static void syskey_cap_emit(void *ctx, const struct syskey_action *act, bool down)
{
    struct syskey_capture *cap = ctx;

    if (cap->count >= 16)
        return;
    cap->ev[cap->count].kind = act->kind;
    cap->ev[cap->count].code = act->code;
    cap->ev[cap->count].down = down;
    cap->count++;
}

static void test_syskey_remap(void)
{
    struct syskey_state st;
    struct syskey_capture cap;
    struct syskey_action act;

    CHECK(syskey_parse_action("HOME", &act) && act.kind == SYSKEY_SYS &&
          act.code == KEY_HOMEPAGE);
    CHECK(syskey_parse_action("LAUNCHER_SWITCHER", &act) &&
          act.kind == SYSKEY_SYS && act.code == KEY_F24);
    CHECK(syskey_parse_action("RECENTS", &act) && act.kind == SYSKEY_SYS &&
          act.code == KEY_APPSELECT);
    CHECK(syskey_parse_action("PAD_MODE", &act) && act.kind == SYSKEY_PAD &&
          act.code == BTN_MODE);
    CHECK(syskey_parse_action("KEY:115", &act) && act.kind == SYSKEY_SYS &&
          act.code == KEY_VOLUMEUP);
    CHECK(!syskey_parse_action("KEY:30", &act)); /* reject alpha Q..Z */
    CHECK(syskey_parse_action("NONE", &act) && act.kind == SYSKEY_NONE);

    unsetenv(PROP_SYSKEY_HOME);
    unsetenv(PROP_SYSKEY_HOME_LONG);
    unsetenv(PROP_SYSKEY_BACK);
    unsetenv(PROP_SYSKEY_BACK_LONG);

    syskey_defaults(&st);
    syskey_read_props(&st, NULL, NULL);
    memset(&cap, 0, sizeof(cap));

    /* Default Back has no long-press: immediate zero-latency pass-through. */
    syskey_update(&st, false, true, 1000, syskey_cap_emit, &cap);
    CHECK_EQ(cap.count, 1);
    CHECK_EQ(cap.ev[0].code, KEY_BACK);
    CHECK(cap.ev[0].down);
    CHECK_EQ(syskey_next_timeout_ms(&st, 1000), -1);
    syskey_update(&st, false, false, 1020, syskey_cap_emit, &cap);
    CHECK_EQ(cap.count, 2);
    CHECK(!cap.ev[1].down);

    /* Default Home long-press opens Launcher Switcher (KEY_F24) as a 24 ms tap
     * at 450 ms, without waiting for physical release. */
    memset(&cap, 0, sizeof(cap));
    syskey_update(&st, true, false, 1500, syskey_cap_emit, &cap);
    CHECK_EQ(cap.count, 0);
    syskey_tick(&st, 1500 + SYSKEY_LONG_PRESS_MS, syskey_cap_emit, &cap);
    CHECK_EQ(cap.count, 1);
    CHECK_EQ(cap.ev[0].kind, SYSKEY_SYS);
    CHECK_EQ(cap.ev[0].code, KEY_F24);
    CHECK(cap.ev[0].down);
    syskey_tick(&st, 1500 + SYSKEY_LONG_PRESS_MS + SYSKEY_TAP_HOLD_MS,
                syskey_cap_emit, &cap);
    CHECK_EQ(cap.count, 2);
    CHECK(!cap.ev[1].down);
    syskey_update(&st, false, false, 2000, syskey_cap_emit, &cap);
    CHECK_EQ(cap.count, 2);

    /* Separate short & long press on Back -> RECENTS short, SCREENSHOT long. */
    setenv(PROP_SYSKEY_BACK, "RECENTS", 1);
    setenv(PROP_SYSKEY_BACK_LONG, "SCREENSHOT", 1);
    setenv(PROP_SYSKEY_HOME, "PAD_MODE", 1);
    setenv(PROP_SYSKEY_HOME_LONG, "NONE", 1);
    syskey_read_props(&st, syskey_cap_emit, &cap);
    memset(&cap, 0, sizeof(cap));

    /* Short tap on Back: waits until release (< 450 ms), then fires tap. */
    syskey_update(&st, false, true, 2000, syskey_cap_emit, &cap);
    CHECK_EQ(cap.count, 0);
    CHECK(syskey_next_timeout_ms(&st, 2000) > 0);
    syskey_update(&st, false, false, 2100, syskey_cap_emit, &cap);
    CHECK_EQ(cap.count, 1);
    CHECK_EQ(cap.ev[0].code, KEY_APPSELECT);
    CHECK(cap.ev[0].down);
    syskey_tick(&st, 2100 + SYSKEY_TAP_HOLD_MS, syskey_cap_emit, &cap);
    CHECK_EQ(cap.count, 2);
    CHECK(!cap.ev[1].down);

    /* Long press on Back: >= 450 ms fires SCREENSHOT (KEY_SYSRQ) as a 24 ms tap. */
    memset(&cap, 0, sizeof(cap));
    syskey_update(&st, false, true, 3000, syskey_cap_emit, &cap);
    CHECK_EQ(cap.count, 0);
    syskey_tick(&st, 3000 + SYSKEY_LONG_PRESS_MS, syskey_cap_emit, &cap);
    CHECK_EQ(cap.count, 1);
    CHECK_EQ(cap.ev[0].kind, SYSKEY_SYS);
    CHECK_EQ(cap.ev[0].code, KEY_SYSRQ);
    CHECK(cap.ev[0].down);
    syskey_tick(&st, 3000 + SYSKEY_LONG_PRESS_MS + SYSKEY_TAP_HOLD_MS,
                syskey_cap_emit, &cap);
    CHECK_EQ(cap.count, 2);
    CHECK(!cap.ev[1].down);
    syskey_update(&st, false, false, 3600, syskey_cap_emit, &cap);
    CHECK_EQ(cap.count, 2);

    /* Gamepad target held state tracking for BTN_MODE on Home. */
    syskey_update(&st, true, false, 4000, syskey_cap_emit, &cap);
    CHECK(syskey_pad_held(&st, BTN_MODE));
    syskey_release_all(&st, syskey_cap_emit, &cap);
    CHECK(!syskey_pad_held(&st, BTN_MODE));

    unsetenv(PROP_SYSKEY_HOME);
    unsetenv(PROP_SYSKEY_HOME_LONG);
    unsetenv(PROP_SYSKEY_BACK);
    unsetenv(PROP_SYSKEY_BACK_LONG);
}

static void test_trigger_mode(void)
{
    struct trigger_mode_state tm;
    enum trigger_mode parsed = TRIGGER_MODE_ANALOG;

    trigger_mode_defaults(&tm);
    CHECK_EQ(tm.mode, TRIGGER_MODE_ANALOG);
    CHECK(strcmp(trigger_mode_name(TRIGGER_MODE_ANALOG), "analog") == 0);
    CHECK(strcmp(trigger_mode_name(TRIGGER_MODE_DIGITAL), "digital") == 0);
    CHECK(strcmp(trigger_mode_name(TRIGGER_MODE_BOTH), "both") == 0);

    CHECK(trigger_mode_parse("digital", &parsed) &&
          parsed == TRIGGER_MODE_DIGITAL);
    CHECK(trigger_mode_parse("BOTH", &parsed) && parsed == TRIGGER_MODE_BOTH);
    CHECK(trigger_mode_parse("Analog", &parsed) &&
          parsed == TRIGGER_MODE_ANALOG);
    CHECK(!trigger_mode_parse("bogus", &parsed));

    CHECK(!trigger_mode_observe(&tm, ""));
    CHECK(trigger_mode_observe(&tm, "digital"));
    CHECK_EQ(tm.mode, TRIGGER_MODE_DIGITAL);
    CHECK(!trigger_mode_observe(&tm, "digital"));
    CHECK(trigger_mode_observe(&tm, "both"));
    CHECK_EQ(tm.mode, TRIGGER_MODE_BOTH);
    /* Invalid text falls back to analog and logs once. */
    CHECK(trigger_mode_observe(&tm, "invalid"));
    CHECK_EQ(tm.mode, TRIGGER_MODE_ANALOG);
    CHECK(!trigger_mode_observe(&tm, "invalid"));

    /* Hysteresis: on >= 128, off <= 96, hold in between. */
    CHECK(!trigger_digital_hysteresis(127, false));
    CHECK(trigger_digital_hysteresis(128, false));
    CHECK(trigger_digital_hysteresis(100, true));
    CHECK(!trigger_digital_hysteresis(96, true));
}

static void test_fusion_trigger_mode(void)
{
    struct fusion_state fs;
    struct captured cap;
    int mcu;
    int ext;

    fusion_defaults(&fs);
    fusion_pad_add(&fs, "2020:3001:mcu", "RP5 internal (MCU)", FUSION_CONN_MCU,
                   1000);
    fusion_pad_add(&fs, "057e:2009:bt", "Switch Pro", FUSION_CONN_BT, 1000);
    mcu = fusion_pad_index(&fs, "2020:3001:mcu");
    ext = fusion_pad_index(&fs, "057e:2009:bt");
    CHECK(mcu >= 0 && ext >= 0);
    flush_prime(&fs);

    /* Analog (default): analog trigger emits ABS_Z, suppresses BTN_TL2. */
    fusion_abs_event(&fs, mcu, FUSION_AXIS_L2, 200, 1001);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_ABS, ABS_Z, 200));
    CHECK(!has_event(&cap, EV_KEY, BTN_TL2, 1));

    /* Switch to Digital: BTN_TL2 goes 1 and ABS_Z drops to 0. */
    fusion_set_trigger_mode(&fs, TRIGGER_MODE_DIGITAL);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_KEY, BTN_TL2, 1));
    CHECK(has_event(&cap, EV_ABS, ABS_Z, 0));

    /* Switch to Both: ABS_Z returns to 200 while BTN_TL2 stays 1. */
    fusion_set_trigger_mode(&fs, TRIGGER_MODE_BOTH);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_ABS, ABS_Z, 200));
    CHECK(!has_event(&cap, EV_KEY, BTN_TL2, 0));

    /* Digital-only external pad pressing BTN_TL2 works in Analog mode too. */
    fusion_abs_event(&fs, mcu, FUSION_AXIS_L2, 0, 1002);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_ABS, ABS_Z, 0));
    CHECK(has_event(&cap, EV_KEY, BTN_TL2, 0));

    fusion_set_trigger_mode(&fs, TRIGGER_MODE_ANALOG);
    flush_prime(&fs);
    fusion_key_event(&fs, ext, BTN_TL2, 1);
    flush_into(&fs, &cap);
    CHECK(has_event(&cap, EV_ABS, ABS_Z, 255));
    CHECK(!has_event(&cap, EV_KEY, BTN_TL2, 1));
}

/* --- #299: multi-player virtual slots (P1..P4) --------------------------- */

static void flush_slot_into(struct fusion_state *fs, int slot,
                            struct captured *cap)
{
    memset(cap, 0, sizeof(*cap));
    fusion_flush_slot(fs, slot, capture, cap);
}

static void test_uinput_phys_and_slots(void)
{
    struct uinput_dev_spec spec;
    struct uinput_dev_ops ops;
    struct uinput_fake fake;
    bool rumble = false;

    CHECK(strcmp(fusion_slot_name(0), "AshFall Fusion Controller") == 0);
    CHECK(strcmp(fusion_slot_name(1), "AshFall Fusion Controller P2") == 0);
    CHECK(strcmp(fusion_slot_name(2), "AshFall Fusion Controller P3") == 0);
    CHECK(strcmp(fusion_slot_name(3), "AshFall Fusion Controller P4") == 0);
    CHECK(strcmp(fusion_slot_phys(0), "ashfall/fusion/p1") == 0);
    CHECK(strcmp(fusion_slot_phys(3), "ashfall/fusion/p4") == 0);

    for (int s = 0; s < FUSION_MAX_SLOTS; s++) {
        CHECK(fusion_is_self(FUSION_VID, FUSION_PID, fusion_slot_name(s)));
    }

    fake_init(&fake, &ops);
    fusion_spec(&spec);
    spec.name = fusion_slot_name(1);
    spec.phys = fusion_slot_phys(1);
    CHECK(uinput_dev_create(&ops, &spec, &rumble) >= 0);
    CHECK(strcmp(fake.setup.name, "AshFall Fusion Controller P2") == 0);
    CHECK(strcmp(fake.phys, "ashfall/fusion/p2") == 0);
#ifdef UI_SET_PHYS
    CHECK(call_index(&fake, UI_SET_PHYS) >= 0);
    CHECK(call_index(&fake, UI_SET_PHYS) < call_index(&fake, UI_DEV_CREATE));
#endif
}

static void test_fusion_uniq_keys(void)
{
    struct fusion_node n1;
    struct fusion_node n2;
    char k1[FUSION_KEY_MAX];
    char k2[FUSION_KEY_MAX];

    memset(&n1, 0, sizeof(n1));
    n1.vendor = 0x2dc8;
    n1.product = 0x3106;
    n1.connection = FUSION_CONN_BT;
    n1.name = "8BitDo Ultimate 2C";
    n1.gamepad = true;
    n2 = n1;

    /* Empty or all-zero uniq stays legacy vendor:product:conn. */
    n1.uniq = "";
    n2.uniq = "00:00:00:00:00:00";
    CHECK(fusion_node_mergeable(&n1, k1, sizeof(k1)));
    CHECK(fusion_node_mergeable(&n2, k2, sizeof(k2)));
    CHECK(strcmp(k1, "2dc8:3106:bt") == 0);
    CHECK(strcmp(k2, "2dc8:3106:bt") == 0);

    /* Distinct hardware EVIOCGUNIQ strings produce distinct persistent keys. */
    n1.uniq = "aa:bb:cc:dd:ee:01";
    n2.uniq = "aa:bb:cc:dd:ee:02";
    CHECK(fusion_node_mergeable(&n1, k1, sizeof(k1)));
    CHECK(fusion_node_mergeable(&n2, k2, sizeof(k2)));
    CHECK(strncmp(k1, "2dc8:3106:bt:", 13) == 0);
    CHECK(strncmp(k2, "2dc8:3106:bt:", 13) == 0);
    CHECK(strcmp(k1, k2) != 0);
}

static void test_fusion_multiplayer_slots(void)
{
    struct fusion_state fs;
    struct captured cap;
    struct fusion_pad *mcu;
    struct fusion_pad *p1_ext;
    struct fusion_pad *p2_ext;
    struct fusion_pad *p3_ext;
    struct fusion_pad *p4_ext;

    fusion_defaults(&fs);
    fs.enabled = true;

    /* 0 or 1 external pad + MCU -> only P1 active; MCU + Ext #1 share P1. */
    mcu = fusion_pad_add(&fs, "2020:3001:mcu", "RP5 internal (MCU)",
                         FUSION_CONN_MCU, 1000);
    CHECK(mcu != NULL);
    CHECK_EQ(mcu->slot, 0);
    CHECK(fs.slots[0].active);
    CHECK(!fs.slots[1].active);

    p1_ext = fusion_pad_add(&fs, "2dc8:3106:bt:11111111", "Pad 1",
                            FUSION_CONN_BT, 1000);
    CHECK(p1_ext != NULL);
    CHECK_EQ(p1_ext->slot, 0);
    CHECK(!fs.slots[1].active);

    /* 2..4 external pads dynamically create P2..P4. */
    p2_ext = fusion_pad_add(&fs, "2dc8:3106:bt:22222222", "Pad 2",
                            FUSION_CONN_BT, 1000);
    p3_ext = fusion_pad_add(&fs, "057e:2009:usb", "Pad 3", FUSION_CONN_USB,
                            1000);
    p4_ext = fusion_pad_add(&fs, "054c:0ce6:bt", "Pad 4", FUSION_CONN_BT, 1000);
    CHECK(p2_ext != NULL && p3_ext != NULL && p4_ext != NULL);
    CHECK_EQ(p2_ext->slot, 1);
    CHECK_EQ(p3_ext->slot, 2);
    CHECK_EQ(p4_ext->slot, 3);
    CHECK(fs.slots[1].active && fs.slots[2].active && fs.slots[3].active);

    /* Isolation & system-key restriction: P2 button/axis only hits P2, and
     * KEY_HOMEPAGE/KEY_BACK on P2 are dropped. */
    for (int s = 0; s < FUSION_MAX_SLOTS; s++)
        flush_slot_into(&fs, s, &cap);
    fusion_key_event(&fs, fusion_pad_index(&fs, p2_ext->key), BTN_A, 1);
    fusion_key_event(&fs, fusion_pad_index(&fs, p2_ext->key), KEY_HOMEPAGE, 1);
    fusion_abs_event(&fs, fusion_pad_index(&fs, p2_ext->key), FUSION_AXIS_LX,
                     15000, 1010);
    flush_slot_into(&fs, 0, &cap);
    CHECK_EQ(cap.count, 0);
    flush_slot_into(&fs, 1, &cap);
    CHECK(has_event(&cap, EV_KEY, BTN_A, 1));
    CHECK(!has_event(&cap, EV_KEY, KEY_HOMEPAGE, 1));
    CHECK(has_event(&cap, EV_ABS, ABS_X, 15000));

    /* P1 keeps KEY_HOMEPAGE. */
    fusion_key_event(&fs, fusion_pad_index(&fs, p1_ext->key), KEY_HOMEPAGE, 1);
    flush_slot_into(&fs, 0, &cap);
    CHECK(has_event(&cap, EV_KEY, KEY_HOMEPAGE, 1));

    /* Warm slots: disconnecting P2 releases its inputs and keeps P2 warm. */
    CHECK(fusion_pad_remove(&fs, "2dc8:3106:bt:22222222"));
    CHECK(fs.slots[1].active);
    CHECK(fusion_slot_is_warm(&fs, 1));
    flush_slot_into(&fs, 1, &cap);
    CHECK(has_event(&cap, EV_KEY, BTN_A, 0));
    CHECK(has_event(&cap, EV_ABS, ABS_X, 0));

    /* Disconnect P3 too, then reconnect P3 first: P3 must reclaim P3 (not P2). */
    CHECK(fusion_pad_remove(&fs, "057e:2009:usb"));
    CHECK(fusion_slot_is_warm(&fs, 2));
    p3_ext = fusion_pad_add(&fs, "057e:2009:usb", "Pad 3", FUSION_CONN_USB,
                            2000);
    CHECK_EQ(p3_ext->slot, 2);
    CHECK(fusion_slot_is_warm(&fs, 1));

    /* Clearing idle slots drops warm P2 while keeping P3 & P4 alive. */
    CHECK_EQ(fusion_clear_idle_slots(&fs), 1);
    CHECK(!fs.slots[1].active);
    CHECK(fs.slots[2].active && fs.slots[3].active);

    /* Re-add P2 -> takes lowest vacant slot (P2). */
    p2_ext = fusion_pad_add(&fs, "2dc8:3106:bt:22222222", "Pad 2",
                            FUSION_CONN_BT, 2100);
    CHECK_EQ(p2_ext->slot, 1);

    /* Remove P3 and P4, clear idle, then test Separate Built-in mode. */
    fusion_pad_remove(&fs, "057e:2009:usb");
    fusion_pad_remove(&fs, "054c:0ce6:bt");
    fusion_pad_remove(&fs, "2dc8:3106:bt:22222222");
    fusion_clear_idle_slots(&fs);
    CHECK_EQ(fusion_pad_index(&fs, "2dc8:3106:bt:11111111"), 1);
    CHECK_EQ(fs.pads[fusion_pad_index(&fs, "2dc8:3106:bt:11111111")].slot, 0);

    /* Turning Separate Built-in ON moves Ext #1 from P1 to P2. */
    fusion_set_separate_builtin(&fs, true);
    CHECK_EQ(fs.pads[fusion_pad_index(&fs, "2020:3001:mcu")].slot, 0);
    CHECK_EQ(fs.pads[fusion_pad_index(&fs, "2dc8:3106:bt:11111111")].slot, 1);
    CHECK(fs.slots[1].active);

    /* Turning Separate Built-in OFF moves Ext #1 back to P1 and clears P2. */
    fusion_set_separate_builtin(&fs, false);
    CHECK_EQ(fs.pads[fusion_pad_index(&fs, "2dc8:3106:bt:11111111")].slot, 0);
    CHECK(!fs.slots[1].active);

    /* Manual slot pinning / swapping. */
    p2_ext = fusion_pad_add(&fs, "2dc8:3106:bt:22222222", "Pad 2",
                            FUSION_CONN_BT, 2200);
    CHECK_EQ(p2_ext->slot, 1);
    CHECK(fusion_set_pad_slot(&fs, "2dc8:3106:bt:22222222", 1));
    CHECK_EQ(fs.pads[fusion_pad_index(&fs, "2dc8:3106:bt:22222222")].slot, 0);
    CHECK(fs.pads[fusion_pad_index(&fs, "2dc8:3106:bt:22222222")].pinned);
    CHECK_EQ(fs.pads[fusion_pad_index(&fs, "2dc8:3106:bt:11111111")].slot, 1);

    CHECK(fusion_swap_pads(&fs, "2dc8:3106:bt:22222222",
                           "2dc8:3106:bt:11111111"));
    CHECK_EQ(fs.pads[fusion_pad_index(&fs, "2dc8:3106:bt:22222222")].slot, 1);
    CHECK_EQ(fs.pads[fusion_pad_index(&fs, "2dc8:3106:bt:11111111")].slot, 0);

    CHECK(fusion_set_pad_slot(&fs, "2dc8:3106:bt:22222222", FUSION_SLOT_AUTO));
    CHECK(!fs.pads[fusion_pad_index(&fs, "2dc8:3106:bt:22222222")].pinned);
}

static void test_fusion_config_file(void)
{
    struct fusion_state fs;
    struct fusion_state loaded;

    fusion_defaults(&fs);
    CHECK(fusion_set_layout(&fs, "2dc8:3106:bt:11111111", FUSION_LAYOUT_NINTENDO));
    CHECK(fusion_set_remap(&fs, "2dc8:3106:bt:11111111",
                           "304->305,305->304,307->308,308->307"));
    CHECK(fusion_set_pad_slot(&fs, "2dc8:3106:bt:11111111", 3));
    CHECK(fusion_set_layout(&fs, "054c:0ce6:bt:22222222", FUSION_LAYOUT_SWAP_AB));
    CHECK(fusion_set_remap(&fs, "054c:0ce6:bt:22222222",
                           "310->311,311->310,312->313,313->312"));
    CHECK(fusion_set_pad_slot(&fs, "054c:0ce6:bt:22222222", 2));
    CHECK(fusion_config_save(&fs));

    fusion_defaults(&loaded);
    CHECK(fusion_config_load(&loaded));
    loaded.enabled = true;
    {
        struct fusion_pad *p1 = fusion_pad_add(&loaded, "2dc8:3106:bt:11111111",
                                               "Pad A", FUSION_CONN_BT, 1000);
        struct fusion_pad *p2 = fusion_pad_add(&loaded, "054c:0ce6:bt:22222222",
                                               "Pad B", FUSION_CONN_BT, 1000);

        CHECK(p1 != NULL && p2 != NULL);
        CHECK_EQ(p1->layout, FUSION_LAYOUT_NINTENDO);
        CHECK_EQ(p1->slot, 2);
        CHECK(p1->pinned);
        CHECK_EQ(p1->map_count, 4);
        CHECK_EQ(p2->layout, FUSION_LAYOUT_SWAP_AB);
        CHECK_EQ(p2->slot, 1);
        CHECK_EQ(p2->map_count, 4);
    }
    remove_file(fusion_config_path());
}

static void test_fusion_control_multiplayer(void)
{
    struct input_ctx ctx;
    struct fusion_state fs;
    struct control *control;
    int client;
    char reply[4096];

    unsetenv(PROP_FUSION);
    unsetenv(PROP_FUSION_SEPARATE);
    memset(&ctx, 0, sizeof(ctx));
    calib_defaults(&ctx.cal);
    deadzones_default(&ctx.dz);
    fusion_defaults(&fs);
    fs.enabled = true;
    fs.slots[0].active = true;
    fusion_pad_add(&fs, "2020:3001:mcu", "RP5 internal (MCU)",
                   FUSION_CONN_MCU, 1000);
    fusion_pad_add(&fs, "2dc8:3106:bt:11111111", "8BitDo 1", FUSION_CONN_BT,
                   1000);
    fusion_pad_add(&fs, "2dc8:3106:bt:22222222", "8BitDo 2", FUSION_CONN_BT,
                   1000);
    ctx.fusion = &fs;

    control = control_create(&ctx);
    CHECK(control != NULL);
    client = connect_client();
    CHECK(client >= 0);

    client_command(control, client, "FUSION SEPARATE 1\n", reply, sizeof(reply));
    CHECK(strncmp(reply, "OK", 2) == 0);
    CHECK(fs.separate_builtin);
    CHECK_EQ(fs.pads[fusion_pad_index(&fs, "2dc8:3106:bt:11111111")].slot, 1);
    CHECK_EQ(fs.pads[fusion_pad_index(&fs, "2dc8:3106:bt:22222222")].slot, 2);

    client_command(control, client, "FUSION SLOT 2dc8:3106:bt:22222222 4\n",
                   reply, sizeof(reply));
    CHECK(strncmp(reply, "OK", 2) == 0);
    CHECK_EQ(fs.pads[fusion_pad_index(&fs, "2dc8:3106:bt:22222222")].slot, 3);

    client_command(control, client, "FUSION STATUS\n", reply, sizeof(reply));
    CHECK(strstr(reply, "MODE SEPARATE 1\n") != NULL);
    CHECK(strstr(reply, "SLOT 4 ACTIVE\n") != NULL);
    CHECK(strstr(reply, "PADMETA 2dc8:3106:bt:22222222 4 1 ") != NULL);

    /* Disconnect P4 pad -> P4 stays warm until cleared. */
    CHECK(fusion_pad_remove(&fs, "2dc8:3106:bt:22222222"));
    client_command(control, client, "FUSION STATUS\n", reply, sizeof(reply));
    CHECK(strstr(reply, "SLOT 4 WARM\n") != NULL);

    client_command(control, client, "FUSION CLEAR_SLOTS\n", reply,
                   sizeof(reply));
    CHECK(strncmp(reply, "OK", 2) == 0);
    CHECK(!fs.slots[3].active);

    close(client);
    control_destroy(control);
    remove_file(g_socket);
    remove_file(fusion_config_path());
}

int main(void)
{
    make_dir();
    setenv("ASHFALL_LOG", "0", 1);

    test_defaults();
    test_factory_rp5();
    test_validation();
    test_pairs();
    test_load_order();
    test_save_roundtrip();
    test_mapping();
    test_deadzones();
    test_control_socket();
    test_session_release();
    test_control_without_mcu();
    test_deadzone_props();
    test_fusion_classify();
    test_fusion_identity();
    test_fusion_axis_sources();
    test_fusion_button_union();
    test_fusion_axis_resolution();
    test_fusion_axis_scaling();
    test_fusion_remap();
    test_fusion_topology_and_grab();
    test_fusion_settings();
    test_fusion_status();
    test_uinput_fusion_caps();
    test_uinput_phase5_device();
    test_uinput_ff_refused();
    test_uinput_axis_range();
    test_uinput_absinfo_override();
    test_fusion_pointer_owned();
    test_fusion_rescale();
    test_fusion_consume();
    test_fusion_consume_rules();
    test_pointer_switch();
    test_pointer_movement();
    test_pointer_deadzone_and_fraction();
    test_pointer_buttons();
    test_pointer_scroll();
    test_pointer_no_chord();
    test_pointer_release();
    test_pointer_stale_frame();
    test_pointer_timeout();
    test_uinput_pointer_device();
    test_pointer_shared_buttons();
    test_pointer_tick_shared();
    test_pointer_release_shared();
    test_pointer_per_source();
    test_shadow_spec_caps();
    test_shadow_spec_hid();
    test_shadow_route();
    test_fusion_node_mergeable();
    test_fusion_hotplug();
    test_screen_state();
    test_syskey_remap();
    test_trigger_mode();
    test_fusion_trigger_mode();
    test_uinput_phys_and_slots();
    test_fusion_uniq_keys();
    test_fusion_multiplayer_slots();
    test_fusion_config_file();
    test_fusion_control_multiplayer();

    {
        char cmd[PATH_MAX + 32];

        snprintf(cmd, sizeof(cmd), "rm -rf '%s'", g_dir);
        if (system(cmd) != 0)
            fprintf(stderr, "warning: could not remove %s\n", g_dir);
    }

    if (g_failures) {
        fprintf(stderr, "%d check(s) failed\n", g_failures);
        return 1;
    }
    printf("ashfall-rp5-input host tests: all checks passed\n");
    return 0;
}
