/*
 * Copyright (C) 2026 The AshFall Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.ashfall.parts.overlay;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.util.Log;

import org.ashfall.parts.ipc.CalClient;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Control socket client for {@code TMAP} commands on {@code /dev/socket/ashfall_input}.
 */
public final class TouchMapClient implements Closeable {

    private static final String TAG = "AshFallParts";
    private static final String SOCKET_PATH = CalClient.SOCKET_PATH;
    private static final int TIMEOUT_MS = 3000;

    public interface CaptureListener {
        void onKeyCaptured(int keyCode, boolean down, String name);

        void onStickCaptured(int stickId);
    }

    private final LocalSocket mSocket;
    private final InputStream mInput;
    private final OutputStream mOutput;

    private TouchMapClient(LocalSocket socket) throws IOException {
        mSocket = socket;
        mInput = socket.getInputStream();
        mOutput = socket.getOutputStream();
    }

    public static TouchMapClient open() throws IOException {
        final LocalSocket socket = new LocalSocket(LocalSocket.SOCKET_SEQPACKET);
        try {
            socket.connect(new LocalSocketAddress(SOCKET_PATH,
                    LocalSocketAddress.Namespace.FILESYSTEM));
            socket.setSoTimeout(TIMEOUT_MS);
            return new TouchMapClient(socket);
        } catch (IOException e) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            throw e;
        }
    }

    public String execute(String command) throws IOException {
        mOutput.write((command + "\n").getBytes(StandardCharsets.UTF_8));
        mOutput.flush();
        return readPacket();
    }

    public void command(String command) throws IOException {
        final String reply = execute(command);
        if (!reply.startsWith("OK")) {
            throw new IOException(reply);
        }
    }

    public String readPacket() throws IOException {
        final byte[] buffer = new byte[4096];
        final int n = mInput.read(buffer);
        if (n <= 0) {
            throw new IOException("EOF from " + SOCKET_PATH);
        }
        return new String(buffer, 0, n, StandardCharsets.UTF_8).trim();
    }

    public void setTimeoutMs(int timeoutMs) throws IOException {
        mSocket.setSoTimeout(timeoutMs);
    }

    @Override
    public void close() throws IOException {
        mSocket.close();
    }

    /**
     * Pushes a {@link TouchMapProfile} to {@code ashfall_rp5_input} atomically,
     * or sends {@code TMAP OFF} if the profile is null, disabled, or empty.
     */
    public static boolean applyProfile(TouchMapProfile profile) {
        try (TouchMapClient client = open()) {
            if (profile == null || !profile.enabled || profile.isEmpty()) {
                client.command("TMAP OFF");
                return true;
            }
            client.command("TMAP CLEAR");
            for (TouchMapProfile.ButtonWidget btn : profile.buttons) {
                final int x = toNorm(btn.xNorm);
                final int y = toNorm(btn.yNorm);
                final int x2 = toNorm(btn.x2Norm);
                final int y2 = toNorm(btn.y2Norm);
                final int rad = Math.max(100, Math.min(5000, btn.radiusDp * 20));
                final int pass = btn.passthrough ? 1 : 0;
                for (TouchMapProfile.KeyChord chord : btn.bindings) {
                    if (chord.keys.length == 0) {
                        continue;
                    }
                    final String cmd = String.format(Locale.US,
                            "TMAP ADD %d %s %d %d %d %d %d %d %d %d %s",
                            btn.id, btn.mode.name(), x, y, x2, y2, rad,
                            btn.paramMs, pass, btn.triggerThresh,
                            chord.toProtocolCsv());
                    client.command(cmd);
                }
            }
            for (TouchMapProfile.StickWidget st : profile.sticks) {
                if (st.stickId != TouchMapProfile.STICK_LEFT
                        && st.stickId != TouchMapProfile.STICK_RIGHT) {
                    continue;
                }
                final int cx = toNorm(st.cxNorm);
                final int cy = toNorm(st.cyNorm);
                final int pass = st.passthrough ? 1 : 0;
                final String cmd = String.format(Locale.US,
                        "TMAP STICK %d %s %d %d %d %d %d %d",
                        st.stickId, st.mode.name(), cx, cy, st.radiusNorm,
                        st.deadzonePct, st.sensitivity, pass);
                client.command(cmd);
            }
            client.command("TMAP COMMIT");
            return true;
        } catch (IOException e) {
            Log.w(TAG, "touchmap: failed to apply profile to daemon", e);
            return false;
        }
    }

    /** Clears active touch mappings in {@code ashfall_rp5_input}. */
    public static void clearActive() {
        applyProfile(null);
    }

    private static int toNorm(float f) {
        return Math.max(0, Math.min(10000, Math.round(f * 10000f)));
    }
}
