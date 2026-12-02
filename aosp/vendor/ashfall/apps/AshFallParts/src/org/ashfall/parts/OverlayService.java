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

package org.ashfall.parts;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import org.ashfall.parts.hw.Fan;
import org.ashfall.parts.hw.Power;
import org.ashfall.parts.overlay.ButtonMapperOverlay;
import org.ashfall.parts.overlay.ForegroundAppWatcher;
import org.ashfall.parts.overlay.GhostOverlayView;
import org.ashfall.parts.overlay.MonitorRingBuffer;
import org.ashfall.parts.overlay.OverlayConfig;
import org.ashfall.parts.overlay.RamCleaner;
import org.ashfall.parts.overlay.SideDrawerView;
import org.ashfall.parts.overlay.TouchMapClient;
import org.ashfall.parts.overlay.TouchMapProfile;
import org.ashfall.parts.overlay.TouchMapStore;
import org.ashfall.parts.ui.Ui;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Persistent foreground service hosting the Side Overlay pull-tab handle,
 * slide-out telemetry/preset/RAM drawer, continuous 500 ms telemetry logger,
 * foreground-app touch-map switcher, and interactive Screen Button Mapper editor.
 *
 * <p>External components (such as remapped hardware Home/Back buttons) may
 * toggle the drawer via {@link #ACTION_TOGGLE_PANEL}.
 */
public class OverlayService extends Service implements DisplayManager.DisplayListener {

    private static final String TAG = "AshFallParts";

    /** Public action to toggle the Side Overlay drawer from external components. */
    public static final String ACTION_TOGGLE_PANEL = "org.ashfall.parts.action.TOGGLE_OVERLAY";

    private static final String ACTION_START = "org.ashfall.parts.action.OVERLAY_START";
    private static final String ACTION_STOP = "org.ashfall.parts.action.OVERLAY_STOP";
    private static final String ACTION_REFRESH_CONFIG = "org.ashfall.parts.action.OVERLAY_REFRESH";

    private static final String CHANNEL_ID = "ashfall_overlay";
    private static final int NOTIFICATION_ID = 5001;
    private static final long TICK_MS = 500L;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mIoExecutor = Executors.newSingleThreadExecutor();
    private final MonitorRingBuffer mRingBuffer = new MonitorRingBuffer();

    private WindowManager mWm;
    private DisplayManager mDm;
    private ForegroundAppWatcher mAppWatcher;
    private TouchMapStore mStore;

    @Nullable
    private View mHandleView;
    @Nullable
    private WindowManager.LayoutParams mHandleLp;
    @Nullable
    private SideDrawerView mDrawerView;
    @Nullable
    private GhostOverlayView mGhostView;
    @Nullable
    private ButtonMapperOverlay mEditorView;
    @Nullable
    private volatile TouchMapClient mNotifyClient;
    @Nullable
    private Thread mNotifyThread;

    private String mCurrentPkg = "";
    private String mLastAppliedPkg = null;
    private boolean mRunning;
    private boolean mReceiverRegistered;
    private boolean mDisplayRegistered;

    private final Runnable mStoreListener = () -> mHandler.post(this::reapplyCurrentProfile);

    private final BroadcastReceiver mReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) {
                return;
            }
            final String action = intent.getAction();
            if (ACTION_TOGGLE_PANEL.equals(action)) {
                toggleDrawerInternal();
            } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                onScreenOff();
            } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                onScreenOn();
            }
        }
    };

    private final Runnable mTick = new Runnable() {
        @Override
        public void run() {
            if (!mRunning || !isScreenOn()) {
                OverlayConfig.setLive(false);
                return;
            }
            sampleTick();
            mHandler.postDelayed(this, TICK_MS);
        }
    };

    public static boolean start(Context context) {
        try {
            ContextCompat.startForegroundService(context,
                    new Intent(context, OverlayService.class).setAction(ACTION_START));
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "overlay: cannot start service", t);
            return false;
        }
    }

    public static void stop(Context context) {
        try {
            context.stopService(new Intent(context, OverlayService.class));
        } catch (Throwable ignored) {
        }
    }

    public static void togglePanel(Context context) {
        try {
            final Intent intent = new Intent(context, OverlayService.class)
                    .setAction(ACTION_TOGGLE_PANEL);
            ContextCompat.startForegroundService(context, intent);
        } catch (Throwable t) {
            Log.w(TAG, "overlay: cannot send toggle", t);
        }
    }

    public static void notifyConfigChanged(Context context) {
        if (!OverlayConfig.isEnabled()) {
            return;
        }
        try {
            context.startService(new Intent(context, OverlayService.class)
                    .setAction(ACTION_REFRESH_CONFIG));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        mWm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        mDm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        mAppWatcher = new ForegroundAppWatcher(this);
        mStore = TouchMapStore.get(this);
        mStore.addListener(mStoreListener);
        createNotificationChannel();

        final IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_TOGGLE_PANEL);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(mReceiver, filter, Context.RECEIVER_EXPORTED);
        mReceiverRegistered = true;

        if (mDm != null) {
            mDm.registerDisplayListener(this, mHandler);
            mDisplayRegistered = true;
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        final String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            OverlayConfig.setEnabled(false);
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            startForeground(NOTIFICATION_ID, buildNotification());
        } catch (Throwable t) {
            Log.w(TAG, "overlay: startForeground failed", t);
            stopSelf();
            return START_NOT_STICKY;
        }

        if (!OverlayConfig.isEnabled() || !OverlayConfig.ensureOverlayPermission(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }

        if (!mRunning) {
            mRunning = true;
            attachHandle();
            startNotifyListener();
            if (isScreenOn()) {
                onScreenOn();
            }
        }

        if (ACTION_TOGGLE_PANEL.equals(action)) {
            toggleDrawerInternal();
        } else if (ACTION_REFRESH_CONFIG.equals(action)) {
            refreshConfig();
        }

        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        mRunning = false;
        stopNotifyListener();
        mHandler.removeCallbacksAndMessages(null);
        OverlayConfig.setLive(false);

        if (mReceiverRegistered) {
            unregisterReceiver(mReceiver);
            mReceiverRegistered = false;
        }
        if (mDisplayRegistered && mDm != null) {
            mDm.unregisterDisplayListener(this);
            mDisplayRegistered = false;
        }
        mStore.removeListener(mStoreListener);

        detachEditor();
        detachDrawer();
        detachGhost();
        detachHandle();

        mIoExecutor.execute(TouchMapClient::clearActive);
        mIoExecutor.shutdown();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---- DisplayListener -----------------------------------------------------

    @Override
    public void onDisplayAdded(int displayId) {
    }

    @Override
    public void onDisplayRemoved(int displayId) {
    }

    @Override
    public void onDisplayChanged(int displayId) {
        if (displayId != Display.DEFAULT_DISPLAY || !mRunning) {
            return;
        }
        if (isScreenOn()) {
            onScreenOn();
            updateHandleLayout();
            if (mDrawerView != null) {
                mDrawerView.applyEdgeAlignment();
            }
        } else {
            onScreenOff();
        }
    }

    // ---- Screen / Telemetry 500 ms Loop -------------------------------------

    private void onScreenOn() {
        if (!mRunning) {
            return;
        }
        mHandler.removeCallbacks(mTick);
        mHandler.post(mTick);
    }

    private void onScreenOff() {
        mHandler.removeCallbacks(mTick);
        OverlayConfig.setLive(false);
        if (mDrawerView != null) {
            detachDrawer();
            attachHandle();
        }
    }

    private void sampleTick() {
        // Keep ashfall-hwd publishing at 500 ms even when Settings pages are closed.
        OverlayConfig.setLive(true);

        final int cpuPct = Power.cpuLoadPct();
        final int gpuPct = Power.gpuLoadPct();
        final int tempTenths = Fan.temperatureTenths();
        final int fanPct = Fan.outputPct();
        final int fanRpm = Fan.rpm();
        final int silverMhz = Power.cpuMhzSilver();
        final int goldMhz = Power.cpuMhzGold();
        final int primeMhz = Power.cpuMhzPrime();
        final int gpuMhz = Power.gpuMhz();

        mRingBuffer.append(cpuPct, gpuPct, tempTenths, fanPct, fanRpm,
                silverMhz, goldMhz, primeMhz, gpuMhz);

        final String topPkg = mAppWatcher.currentPackage();
        if (!topPkg.equals(mCurrentPkg)) {
            mCurrentPkg = topPkg;
            onForegroundAppChanged();
        } else if (mLastAppliedPkg == null && !mCurrentPkg.isEmpty()) {
            onForegroundAppChanged();
        }

        if (mDrawerView != null) {
            mDrawerView.updateTelemetry(cpuPct, gpuPct, tempTenths, fanPct, fanRpm,
                    silverMhz, goldMhz, primeMhz, gpuMhz);
            mDrawerView.updateRam(RamCleaner.readMemory(this));
        }
    }

    private void onForegroundAppChanged() {
        mLastAppliedPkg = mCurrentPkg;
        final TouchMapProfile profile = mStore.getProfile(mCurrentPkg);
        applyProfileAsync(profile);
        updateGhostOverlay(profile);
        if (mDrawerView != null) {
            mDrawerView.updateHeader(mCurrentPkg, mAppWatcher.labelFor(mCurrentPkg),
                    mAppWatcher.iconFor(mCurrentPkg), profile);
        }
    }

    private void reapplyCurrentProfile() {
        final TouchMapProfile profile = mStore.getProfile(mCurrentPkg);
        applyProfileAsync(profile);
        updateGhostOverlay(profile);
        if (mDrawerView != null) {
            mDrawerView.updateHeader(mCurrentPkg, mAppWatcher.labelFor(mCurrentPkg),
                    mAppWatcher.iconFor(mCurrentPkg), profile);
        }
    }

    private void applyProfileAsync(@Nullable TouchMapProfile profile) {
        final TouchMapProfile snapshot = profile == null ? null : profile.copy();
        mIoExecutor.execute(() -> TouchMapClient.applyProfile(snapshot));
    }

    private void refreshConfig() {
        updateHandleLayout();
        if (mDrawerView != null) {
            mDrawerView.applyEdgeAlignment();
            mDrawerView.refreshFilterChips();
            mDrawerView.rebuildPowerPresets();
            final TouchMapProfile profile = mStore.getProfile(mCurrentPkg);
            mDrawerView.updateHeader(mCurrentPkg, mAppWatcher.labelFor(mCurrentPkg),
                    mAppWatcher.iconFor(mCurrentPkg), profile);
        }
        updateGhostOverlay(mStore.getProfile(mCurrentPkg));
    }

    // ---- Edge Pull-Tab Handle ------------------------------------------------

    private void attachHandle() {
        if (mWm == null || mHandleView != null || mDrawerView != null || mEditorView != null) {
            return;
        }
        final FrameLayout root = new FrameLayout(this);
        final View bar = new View(this);
        final GradientDrawable pill = new GradientDrawable();
        pill.setColor(getColor(R.color.overlay_handle_bg));
        pill.setCornerRadius(Ui.dp(this, 6));
        pill.setStroke(Ui.dp(this, 1), getColor(R.color.overlay_handle_bar));
        bar.setBackground(pill);

        final FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                Ui.dp(this, 6), Ui.dp(this, OverlayConfig.handleSizeDp()),
                Gravity.CENTER);
        root.addView(bar, barLp);
        root.setTag(bar);

        final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                Ui.dp(this, 22),
                Ui.dp(this, OverlayConfig.handleSizeDp() + 16),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        positionHandleLp(lp);

        root.setOnTouchListener(new HandleTouchListener());
        root.setAlpha(OverlayConfig.handleOpacityPct() / 100f);

        try {
            mWm.addView(root, lp);
            mHandleView = root;
            mHandleLp = lp;
        } catch (Throwable t) {
            Log.w(TAG, "overlay: failed to add handle", t);
        }
    }

    private void detachHandle() {
        if (mWm != null && mHandleView != null) {
            try {
                mWm.removeViewImmediate(mHandleView);
            } catch (Throwable ignored) {
            }
        }
        mHandleView = null;
        mHandleLp = null;
    }

    private void updateHandleLayout() {
        if (mHandleView == null || mHandleLp == null || mWm == null) {
            return;
        }
        final View bar = (View) mHandleView.getTag();
        if (bar != null) {
            final FrameLayout.LayoutParams barLp =
                    (FrameLayout.LayoutParams) bar.getLayoutParams();
            barLp.height = Ui.dp(this, OverlayConfig.handleSizeDp());
            bar.setLayoutParams(barLp);
        }
        mHandleLp.height = Ui.dp(this, OverlayConfig.handleSizeDp() + 16);
        positionHandleLp(mHandleLp);
        mHandleView.setAlpha(OverlayConfig.handleOpacityPct() / 100f);
        try {
            mWm.updateViewLayout(mHandleView, mHandleLp);
        } catch (Throwable ignored) {
        }
    }

    private void positionHandleLp(WindowManager.LayoutParams lp) {
        final DisplayMetrics dm = getResources().getDisplayMetrics();
        final boolean left = OverlayConfig.isLeftEdge();
        lp.gravity = Gravity.TOP | (left ? Gravity.START : Gravity.END);
        lp.x = 0;
        final int usableH = Math.max(200, dm.heightPixels - lp.height);
        lp.y = Math.round((OverlayConfig.handleYPct() / 100f) * usableH);
    }

    private final class HandleTouchListener implements View.OnTouchListener {
        private float mDownRawX, mDownRawY;
        private int mStartY;
        private boolean mDraggingY;

        @Override
        public boolean onTouch(View v, MotionEvent event) {
            if (mHandleLp == null || mWm == null) {
                return false;
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    mDownRawX = event.getRawX();
                    mDownRawY = event.getRawY();
                    mStartY = mHandleLp.y;
                    mDraggingY = false;
                    return true;

                case MotionEvent.ACTION_MOVE:
                    final float dx = event.getRawX() - mDownRawX;
                    final float dy = event.getRawY() - mDownRawY;
                    final boolean left = OverlayConfig.isLeftEdge();
                    final float inwardDx = left ? dx : -dx;
                    if (!mDraggingY && inwardDx > Ui.dp(OverlayService.this, 22)) {
                        openDrawer();
                        return true;
                    }
                    if (Math.abs(dy) > Ui.dp(OverlayService.this, 10)) {
                        mDraggingY = true;
                        final DisplayMetrics dm = getResources().getDisplayMetrics();
                        final int usableH = Math.max(200, dm.heightPixels - mHandleLp.height);
                        final int minY = Math.round((OverlayConfig.MIN_HANDLE_Y_PCT / 100f) * usableH);
                        final int maxY = Math.round((OverlayConfig.MAX_HANDLE_Y_PCT / 100f) * usableH);
                        mHandleLp.y = Math.max(minY, Math.min(maxY, Math.round(mStartY + dy)));
                        try {
                            mWm.updateViewLayout(mHandleView, mHandleLp);
                        } catch (Throwable ignored) {
                        }
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (mDraggingY) {
                        final DisplayMetrics dm = getResources().getDisplayMetrics();
                        final int usableH = Math.max(200, dm.heightPixels - mHandleLp.height);
                        final int pct = Math.round((mHandleLp.y / (float) usableH) * 100f);
                        OverlayConfig.setHandleYPct(pct);
                    } else {
                        openDrawer();
                    }
                    return true;
            }
            return false;
        }
    }

    // ---- Side Drawer ---------------------------------------------------------

    private void toggleDrawerInternal() {
        if (!mRunning) {
            return;
        }
        if (mEditorView != null) {
            return;
        }
        if (mDrawerView != null) {
            closeDrawer();
        } else {
            openDrawer();
        }
    }

    private void openDrawer() {
        if (mWm == null || mDrawerView != null || mEditorView != null) {
            return;
        }
        detachHandle();

        final SideDrawerView drawer = new SideDrawerView(this, mRingBuffer,
                new SideDrawerView.Callbacks() {
                    @Override
                    public void onClose() {
                        closeDrawer();
                    }

                    @Override
                    public void onEditButtonMap() {
                        openButtonMapperEditor();
                    }

                    @Override
                    public void onAppMapToggled(boolean enabled) {
                        if (mCurrentPkg.isEmpty()) {
                            return;
                        }
                        mStore.setAppEnabled(mCurrentPkg, enabled);
                        reapplyCurrentProfile();
                    }

                    @Override
                    public void onButtonOpacityChanged(int opacityPct) {
                        OverlayConfig.setButtonOpacityPct(opacityPct);
                        updateGhostOverlay(mStore.getProfile(mCurrentPkg));
                    }

                    @Override
                    public void onFreeRamClicked() {
                        final String targetPkg = mCurrentPkg;
                        mIoExecutor.execute(() -> {
                            final RamCleaner.CleanResult res =
                                    RamCleaner.clean(OverlayService.this, targetPkg);
                            mHandler.post(() -> {
                                if (mDrawerView != null) {
                                    mDrawerView.showRamResult(res);
                                }
                            });
                        });
                    }
                });

        mCurrentPkg = mAppWatcher.currentPackage();
        final TouchMapProfile profile = mStore.getProfile(mCurrentPkg);
        drawer.updateHeader(mCurrentPkg, mAppWatcher.labelFor(mCurrentPkg),
                mAppWatcher.iconFor(mCurrentPkg), profile);
        drawer.updateRam(RamCleaner.readMemory(this));
        drawer.clearRamFeedback();
        drawer.updateTelemetry(Power.cpuLoadPct(), Power.gpuLoadPct(),
                Fan.temperatureTenths(), Fan.outputPct(), Fan.rpm(),
                Power.cpuMhzSilver(), Power.cpuMhzGold(), Power.cpuMhzPrime(),
                Power.gpuMhz());

        final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        try {
            mWm.addView(drawer, lp);
            mDrawerView = drawer;
            drawer.requestFocus();
            drawer.animateIn();
        } catch (Throwable t) {
            Log.w(TAG, "overlay: failed to open drawer", t);
            attachHandle();
        }
    }

    private void closeDrawer() {
        detachDrawer();
        if (mRunning && mEditorView == null) {
            attachHandle();
        }
    }

    private void detachDrawer() {
        if (mWm != null && mDrawerView != null) {
            try {
                mWm.removeViewImmediate(mDrawerView);
            } catch (Throwable ignored) {
            }
        }
        mDrawerView = null;
    }

    // ---- Ghost Virtual Button Overlay (0% default = hidden) ------------------

    private void updateGhostOverlay(@Nullable TouchMapProfile profile) {
        final int opacity = OverlayConfig.buttonOpacityPct();
        final boolean shouldShow = mRunning
                && mEditorView == null
                && opacity > 0
                && profile != null
                && profile.enabled
                && !profile.isEmpty();

        if (!shouldShow) {
            detachGhost();
            return;
        }
        if (mWm == null) {
            return;
        }
        if (mGhostView == null) {
            final GhostOverlayView view = new GhostOverlayView(this);
            final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            try {
                mWm.addView(view, lp);
                mGhostView = view;
            } catch (Throwable t) {
                Log.w(TAG, "overlay: failed to add ghost view", t);
                return;
            }
        }
        mGhostView.update(profile, opacity);
    }

    private void detachGhost() {
        if (mWm != null && mGhostView != null) {
            try {
                mWm.removeViewImmediate(mGhostView);
            } catch (Throwable ignored) {
            }
        }
        mGhostView = null;
    }

    // ---- Interactive Screen Button Mapper Editor -----------------------------

    private void openButtonMapperEditor() {
        if (mWm == null || mEditorView != null) {
            return;
        }
        if (mCurrentPkg == null || mCurrentPkg.isEmpty()) {
            mCurrentPkg = mAppWatcher.currentPackage();
        }
        if (mCurrentPkg == null || mCurrentPkg.isEmpty()) {
            return;
        }
        detachDrawer();
        detachHandle();
        detachGhost();

        final TouchMapProfile profile = mStore.getOrCreate(mCurrentPkg);
        final String label = mAppWatcher.labelFor(mCurrentPkg);
        final ButtonMapperOverlay editor = new ButtonMapperOverlay(this, profile, label,
                new ButtonMapperOverlay.Callbacks() {
                    @Override
                    public void onSaveAndExit(TouchMapProfile updated) {
                        mStore.save(updated);
                        detachEditor();
                        reapplyCurrentProfile();
                        if (mRunning) {
                            attachHandle();
                        }
                    }

                    @Override
                    public void onCancelExit() {
                        detachEditor();
                        reapplyCurrentProfile();
                        if (mRunning) {
                            attachHandle();
                        }
                    }
                });

        final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        try {
            mWm.addView(editor, lp);
            mEditorView = editor;
            editor.requestFocus();
        } catch (Throwable t) {
            Log.w(TAG, "overlay: failed to open button mapper editor", t);
            attachHandle();
        }
    }

    private void detachEditor() {
        if (mWm != null && mEditorView != null) {
            try {
                mWm.removeViewImmediate(mEditorView);
            } catch (Throwable ignored) {
            }
        }
        mEditorView = null;
    }

    // ---- Control Socket Event Listener (OVERLAY_TOGGLE) ----------------------

    private void startNotifyListener() {
        if (mNotifyThread != null) {
            return;
        }
        final Thread t = new Thread(this::runNotifyLoop, "AshFallOverlayNotify");
        t.setDaemon(true);
        mNotifyThread = t;
        t.start();
    }

    private void stopNotifyListener() {
        final TouchMapClient client = mNotifyClient;
        mNotifyClient = null;
        if (client != null) {
            try {
                client.close();
            } catch (IOException ignored) {
            }
        }
        final Thread t = mNotifyThread;
        mNotifyThread = null;
        if (t != null) {
            t.interrupt();
        }
    }

    private void runNotifyLoop() {
        while (mRunning) {
            TouchMapClient client = null;
            try {
                client = TouchMapClient.open();
                mNotifyClient = client;
                client.command("NOTIFY ON");
                client.setTimeoutMs(0);
                while (mRunning) {
                    final String pkt = client.readPacket();
                    if ("EVENT OVERLAY_TOGGLE".equals(pkt)) {
                        mHandler.post(this::toggleDrawerInternal);
                    }
                }
            } catch (IOException e) {
                if (mRunning) {
                    try {
                        Thread.sleep(1500L);
                    } catch (InterruptedException ie) {
                        break;
                    }
                }
            } finally {
                if (mNotifyClient == client) {
                    mNotifyClient = null;
                }
                if (client != null) {
                    try {
                        client.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }
    }

    // ---- Helpers & Notification ----------------------------------------------

    private boolean isScreenOn() {
        final PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm == null || !pm.isInteractive()) {
            return false;
        }
        if (mDm == null) {
            return true;
        }
        final Display d = mDm.getDisplay(Display.DEFAULT_DISPLAY);
        return d != null && d.getState() == Display.STATE_ON;
    }

    private void createNotificationChannel() {
        final NotificationManager nm =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        final NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                getString(R.string.overlay_notif_title),
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(getString(R.string.overlay_notif_text));
        channel.setShowBadge(false);
        channel.setSound(null, null);
        channel.enableVibration(false);
        nm.createNotificationChannel(channel);
    }

    private Notification buildNotification() {
        final PendingIntent openSettings = PendingIntent.getActivity(this, 0,
                new Intent(this, OverlayActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        final PendingIntent toggle = PendingIntent.getService(this, 1,
                new Intent(this, OverlayService.class).setAction(ACTION_TOGGLE_PANEL),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        final PendingIntent stop = PendingIntent.getService(this, 2,
                new Intent(this, OverlayService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_ashfall_overlay)
                .setContentTitle(getString(R.string.overlay_notif_title))
                .setContentText(getString(R.string.overlay_notif_text))
                .setContentIntent(openSettings)
                .addAction(new Notification.Action.Builder(0,
                        getString(R.string.overlay_notif_toggle), toggle).build())
                .addAction(new Notification.Action.Builder(0,
                        getString(R.string.overlay_notif_stop), stop).build())
                .setOngoing(true)
                .setShowWhen(false)
                .setLocalOnly(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .build();
    }
}
