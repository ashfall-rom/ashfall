/*
 * AshFall RP5 input control socket: /dev/socket/ashfall_input.
 *
 * One text command per seqpacket, one reply per command:
 *   GET CAL                  -> OK <source> k=v k=v ...
 *   SET CAL k=v ...           -> OK | ERR <reason>
 *   RESET CAL                 -> OK
 *   RAW ON | RAW OFF          -> OK   (<= 100 Hz raw samples to that client)
 *   GRAB ON | GRAB OFF        -> OK | ERR busy
 *     GRAB ON releases every held input and stops all uinput injection for as
 *     long as that client stays connected (auto GRAB OFF on disconnect); the
 *     RAW stream keeps carrying every button, including Home/Back/Select/
 *     Start/B (see docs/rp5/input.md for the bit layout).
 *   FUSION STATUS             -> OK FUSION <0|1> PADS <n> + one PAD line/pad
 *   FUSION ON | OFF           -> OK   (live state; the app owns the property)
 *   FUSION LAYOUT <key> <mode> -> OK | ERR <reason>
 *   FUSION REMAP <key> <map>  -> OK | ERR <reason>   (map: 304->305,305->304)
 *   FUSION RUMBLE <key> <pct> -> OK | ERR <reason>   (0..100%)
 *   FUSION RESCAN             -> OK   (fresh /dev/input scan on the next tick)
 *   NOTIFY ON | NOTIFY OFF    -> OK   (receives async EVENT <name> packets)
 *   The fusion grammar is fixed by docs/phase6.md §9.8.
 *   TMAP CLEAR                -> OK
 *   TMAP ADD <wid> <mode> <x> <y> <x2> <y2> <rad> <ms> <pass> <thr> <k1,k2..> -> OK | ERR
 *   TMAP STICK <id> <mode> <cx> <cy> <rad> <dz> <sens> <pass> -> OK | ERR
 *   TMAP COMMIT               -> OK
 *   TMAP OFF                  -> OK
 *   TMAP STATUS               -> OK TMAP <0|1> DEV <0|1> BTNS <n> STICKS <m>
 *   TMAP CAPTURE ON | OFF     -> OK | ERR busy  (streams CAPTURE KEY / STICK)
 *
 * The socket itself is created by init (`socket ashfall_input seqpacket 0660
 * system system`) and inherited as $ANDROID_SOCKET_ashfall_input.  For
 * standalone experiments the server falls back to binding the path itself.
 *
 * SPDX-License-Identifier: Apache-2.0
 */
#ifndef ASHFALL_CONTROL_H
#define ASHFALL_CONTROL_H

#include "input.h"

#include <poll.h>
#include <stdbool.h>
#include <stdint.h>

#define CONTROL_MAX_CLIENTS 8

struct control;

struct control *control_create(struct input_ctx *ctx);
void control_destroy(struct control *control);

/* Append this server's fds to a poll() set.  Returns the count appended. */
int control_pollfds(const struct control *control, struct pollfd *fds, int max);

/* Handle the revents of the entries appended by control_pollfds(). */
void control_dispatch(struct control *control, struct pollfd *fds, int nfds);

/* Wait up to timeout_ms for control traffic and dispatch it.  This is the
 * "outside a session" entry point: the socket must be serviced even when the
 * MCU or /dev/uinput is unavailable (GET/SET CAL must always answer).
 * Returns poll()'s result, or 0 when there is no socket/traffic. */
int control_poll(struct control *control, int timeout_ms);

/* Stream a raw sample to every subscribed client (100 Hz cap per client). */
void control_stream_raw(struct control *control, int64_t now_ms,
                        const struct raw_sample *sample);

/* Send a short async event line (e.g. "EVENT OVERLAY_TOGGLE\n") to clients
 * that subscribed with NOTIFY ON. */
void control_broadcast(struct control *control, const char *event);

/* True while a client owns GRAB ON: the daemon must not inject into uinput. */
bool control_grabbed(const struct control *control);

/* True while a client owns TMAP CAPTURE ON. */
bool control_capturing(const struct control *control);

/* Send a captured key or stick event to the TMAP CAPTURE client. */
void control_send_capture_key(struct control *control, uint16_t code, int value,
                              const char *name);
void control_send_capture_stick(struct control *control, int stick_id);

#endif /* ASHFALL_CONTROL_H */
