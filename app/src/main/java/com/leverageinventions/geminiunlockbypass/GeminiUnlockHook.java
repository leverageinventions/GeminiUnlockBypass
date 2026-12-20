package com.leverageinventions.geminiunlockbypass;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Window;
import android.view.WindowManager;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Xposed / LSPosed / Vector module scoped exclusively to the Google App.
 *
 * Hooks only public Android Framework APIs and remains completely passive whenever the device is
 * genuinely unlocked. To preserve Google's native clean-wallpaper lock-screen presentation across
 * both cold starts and warm launches:
 * 1. Leaves the :interactor process untouched so hotword detection launches FloatyActivity in
 *    native lock-screen mode.
 * 2. Preserves the real lock state on the main UI thread throughout FloatyActivity's lifecycle
 *    startup (onCreate -> onStart -> onResume -> onWindowFocusChanged(true)), avoiding fixed
 *    startup timers that can race on cold starts or future app updates.
 * 3. Spoofs KeyguardManager lock queries on background threads and after UI focus is established,
 *    and intercepts requestDismissKeyguard so Gemini executes commands without prompting to unlock.
 */
public final class GeminiUnlockHook implements IXposedHookLoadPackage {

    private static final String TAG = "[GeminiUnlockBypass]";
    private static final String TARGET_PACKAGE = "com.google.android.googlequicksearchbox";
    private static final String INTERACTOR_PROCESS_SUFFIX = ":interactor";
    private static final String FLOATY_ACTIVITY_CLASS =
            "com.google.android.apps.search.assistant.surfaces.voice.robin.ui.floaty.activity.FloatyActivity";
    private static final String FLOATY_ACTIVITY_SUFFIX = ".FloatyActivity";

    // Dead-man's switch ceiling (ms) only if onWindowFocusChanged(true) is never delivered.
    private static final long FLOATY_INIT_SAFETY_TIMEOUT_MS = 1500L;

    @SuppressWarnings("deprecation")
    private static final int LOCKSCREEN_WINDOW_FLAGS =
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                    | WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER;

    // Thread-local guard used to query the real Android keyguard state internally.
    private static final ThreadLocal<Boolean> BYPASS_KEYGUARD_HOOK = new ThreadLocal<>();

    // Tracks the active FloatyActivity instance currently completing its lock-screen UI startup.
    private volatile int pendingFloatyActivityId = 0;
    private volatile long pendingFloatyDeadlineMs = 0L;

    // Limit diagnostic log entries per hooked method per process to prevent log flooding.
    private static final int MAX_LOGS_PER_METHOD = 15;
    private static final ConcurrentHashMap<String, AtomicInteger> LOG_COUNTERS = new ConcurrentHashMap<>();

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || !TARGET_PACKAGE.equals(lpparam.packageName)) {
            return;
        }

        final String processName = lpparam.processName != null ? lpparam.processName : TARGET_PACKAGE;
        if (processName.endsWith(INTERACTOR_PROCESS_SUFFIX)) {
            XposedBridge.log(TAG + " Skipping :interactor process to preserve native lock-screen launch");
            return;
        }

        XposedBridge.log(TAG + " Loaded in process: " + processName);

        hookKeyguardLockState(processName);
        hookRequestDismissKeyguard(processName);
        hookFloatyActivityLifecycle(processName);
    }

    private void hookKeyguardLockState(final String processName) {
        final String[] lockQueryMethods = {
                "isKeyguardLocked",
                "isDeviceLocked",
                "inKeyguardRestrictedInputMode"
        };

        for (final String methodName : lockQueryMethods) {
            try {
                XposedBridge.hookAllMethods(KeyguardManager.class, methodName, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(final MethodHookParam param) {
                        if (Boolean.TRUE.equals(BYPASS_KEYGUARD_HOOK.get())) {
                            return;
                        }
                        if (isInFloatyUiInit(methodName)) {
                            return;
                        }
                        if (!(param.thisObject instanceof KeyguardManager)) {
                            return;
                        }
                        if (!isActuallyLocked((KeyguardManager) param.thisObject)) {
                            return;
                        }

                        param.setResult(Boolean.FALSE);
                        logThrottled(processName, methodName, "Returned false while locked");
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log(TAG + " Failed to hook KeyguardManager." + methodName + ": " + t.getMessage());
            }
        }
    }

    private void hookRequestDismissKeyguard(final String processName) {
        try {
            XposedBridge.hookAllMethods(KeyguardManager.class, "requestDismissKeyguard", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(final MethodHookParam param) {
                    if (!(param.thisObject instanceof KeyguardManager)) {
                        return;
                    }
                    if (!isActuallyLocked((KeyguardManager) param.thisObject)) {
                        return;
                    }

                    String activityName = "unknown";
                    KeyguardManager.KeyguardDismissCallback dismissCallback = null;

                    if (param.args != null) {
                        if (param.args.length >= 1 && param.args[0] instanceof Activity) {
                            activityName = param.args[0].getClass().getName();
                        }
                        if (param.args.length >= 2 && param.args[1] instanceof KeyguardManager.KeyguardDismissCallback) {
                            dismissCallback = (KeyguardManager.KeyguardDismissCallback) param.args[1];
                        }
                    }

                    logThrottled(
                            processName,
                            "requestDismissKeyguard",
                            "Intercepted for activity=" + activityName + ", hasCallback=" + (dismissCallback != null)
                    );

                    // Skip the real system lock screen bouncer.
                    param.setResult(null);

                    if (dismissCallback != null) {
                        final KeyguardManager.KeyguardDismissCallback callbackToInvoke = dismissCallback;
                        postToMainThread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    callbackToInvoke.onDismissSucceeded();
                                } catch (Throwable callbackError) {
                                    XposedBridge.log(TAG + " Error invoking onDismissSucceeded: " + callbackError.getMessage());
                                }
                            }
                        });
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + " Failed to hook KeyguardManager.requestDismissKeyguard: " + t.getMessage());
        }
    }

    private void hookFloatyActivityLifecycle(final String processName) {
        // 1. Mark FloatyActivity as starting its native lock-screen UI when created while locked.
        try {
            XposedBridge.hookAllMethods(Instrumentation.class, "callActivityOnCreate", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(final MethodHookParam param) {
                    if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof Activity)) {
                        return;
                    }

                    final Activity activity = (Activity) param.args[0];
                    if (!isTargetFloatyActivity(activity.getClass().getName()) || !isActuallyLocked(activity)) {
                        return;
                    }

                    pendingFloatyActivityId = System.identityHashCode(activity);
                    pendingFloatyDeadlineMs = SystemClock.uptimeMillis() + FLOATY_INIT_SAFETY_TIMEOUT_MS;
                    logThrottled(
                            processName,
                            "FloatyActivity.onCreate",
                            "Started lifecycle-bound native lock-screen UI init"
                    );
                }

                @Override
                protected void afterHookedMethod(final MethodHookParam param) {
                    if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof Activity)) {
                        return;
                    }

                    final Activity activity = (Activity) param.args[0];
                    if (!isTargetFloatyActivity(activity.getClass().getName()) || !isActuallyLocked(activity)) {
                        return;
                    }

                    ensureLockScreenVisibility(activity);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + " Failed to hook Instrumentation.callActivityOnCreate: " + t.getMessage());
        }

        // 2. End the native UI pass-through one main-looper frame after FloatyActivity gains window focus.
        try {
            XposedBridge.hookAllMethods(Activity.class, "onWindowFocusChanged", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(final MethodHookParam param) {
                    if (param.args == null || param.args.length < 1 || !Boolean.TRUE.equals(param.args[0])) {
                        return;
                    }
                    if (!(param.thisObject instanceof Activity)) {
                        return;
                    }

                    final int activityId = System.identityHashCode(param.thisObject);
                    if (activityId != pendingFloatyActivityId) {
                        return;
                    }

                    postToMainThread(new Runnable() {
                        @Override
                        public void run() {
                            if (pendingFloatyActivityId == activityId) {
                                pendingFloatyActivityId = 0;
                                pendingFloatyDeadlineMs = 0L;
                                logThrottled(
                                        processName,
                                        "FloatyActivity.onFocus",
                                        "Completed native lock-screen UI init -> full bypass active"
                                );
                            }
                        }
                    });
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + " Failed to hook Activity.onWindowFocusChanged: " + t.getMessage());
        }

        // 3. Clean up pending init state immediately if FloatyActivity stops or is destroyed before focus.
        final String[] teardownMethods = {
                "callActivityOnStop",
                "callActivityOnDestroy"
        };
        for (final String methodName : teardownMethods) {
            try {
                XposedBridge.hookAllMethods(Instrumentation.class, methodName, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(final MethodHookParam param) {
                        if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof Activity)) {
                            return;
                        }
                        if (System.identityHashCode(param.args[0]) == pendingFloatyActivityId) {
                            pendingFloatyActivityId = 0;
                            pendingFloatyDeadlineMs = 0L;
                        }
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log(TAG + " Failed to hook Instrumentation." + methodName + ": " + t.getMessage());
            }
        }

        // 4. While locked, prevent FloatyActivity from disabling showWhenLocked or turnScreenOn.
        final String[] forceTrueMethods = {
                "setShowWhenLocked",
                "setTurnScreenOn"
        };
        for (final String methodName : forceTrueMethods) {
            try {
                XposedBridge.hookAllMethods(Activity.class, methodName, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(final MethodHookParam param) {
                        if (param.args == null || param.args.length < 1 || !Boolean.FALSE.equals(param.args[0])) {
                            return;
                        }
                        if (!(param.thisObject instanceof Activity)) {
                            return;
                        }

                        final Activity activity = (Activity) param.thisObject;
                        if (!isTargetFloatyActivity(activity.getClass().getName()) || !isActuallyLocked(activity)) {
                            return;
                        }

                        param.args[0] = Boolean.TRUE;
                        logThrottled(processName, methodName, "Blocked false while locked -> forced true");
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log(TAG + " Failed to hook Activity." + methodName + ": " + t.getMessage());
            }
        }

        // 5. While locked, prevent Window.setFlags / Window.clearFlags from stripping lock-screen or wallpaper flags.
        try {
            XposedBridge.hookAllMethods(Window.class, "setFlags", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(final MethodHookParam param) {
                    if (param.args == null || param.args.length < 2) {
                        return;
                    }
                    if (!(param.args[0] instanceof Integer) || !(param.args[1] instanceof Integer)) {
                        return;
                    }

                    final int flags = (Integer) param.args[0];
                    final int mask = (Integer) param.args[1];
                    final int clearedLockFlags = (mask & LOCKSCREEN_WINDOW_FLAGS) & (~flags);
                    if (clearedLockFlags == 0) {
                        return;
                    }
                    if (!(param.thisObject instanceof Window)) {
                        return;
                    }

                    final Window window = (Window) param.thisObject;
                    final Activity activity = extractActivity(window.getContext());
                    if (activity == null || !isTargetFloatyActivity(activity.getClass().getName()) || !isActuallyLocked(activity)) {
                        return;
                    }

                    param.args[0] = flags | clearedLockFlags;
                    logThrottled(processName, "Window.setFlags", "Blocked clearing lockscreen/wallpaper flags while locked");
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + " Failed to hook Window.setFlags: " + t.getMessage());
        }
    }

    private void ensureLockScreenVisibility(final Activity activity) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                activity.setShowWhenLocked(true);
                activity.setTurnScreenOn(true);
            }
            final Window window = activity.getWindow();
            if (window != null) {
                window.addFlags(LOCKSCREEN_WINDOW_FLAGS);
            }
        } catch (Throwable windowError) {
            XposedBridge.log(TAG + " Failed to reinforce FloatyActivity lock-screen visibility: " + windowError.getMessage());
        }
    }

    private void postToMainThread(final Runnable action) {
        final Looper mainLooper = Looper.getMainLooper();
        if (mainLooper != null) {
            new Handler(mainLooper).post(action);
        } else {
            action.run();
        }
    }

    private boolean isInFloatyUiInit(final String methodName) {
        if ("isDeviceLocked".equals(methodName)) {
            return false;
        }
        return pendingFloatyActivityId != 0
                && Looper.myLooper() == Looper.getMainLooper()
                && SystemClock.uptimeMillis() < pendingFloatyDeadlineMs;
    }

    private boolean isActuallyLocked(final Context context) {
        if (context == null) {
            return false;
        }
        try {
            final KeyguardManager km = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
            return isActuallyLocked(km);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isActuallyLocked(final KeyguardManager keyguardManager) {
        if (keyguardManager == null) {
            return false;
        }
        BYPASS_KEYGUARD_HOOK.set(Boolean.TRUE);
        try {
            return keyguardManager.isKeyguardLocked();
        } catch (Throwable ignored) {
            return false;
        } finally {
            BYPASS_KEYGUARD_HOOK.remove();
        }
    }

    private Activity extractActivity(final Context context) {
        Context current = context;
        int depth = 0;
        while (current instanceof ContextWrapper && depth < 10) {
            if (current instanceof Activity) {
                return (Activity) current;
            }
            current = ((ContextWrapper) current).getBaseContext();
            depth++;
        }
        return current instanceof Activity ? (Activity) current : null;
    }

    private boolean isTargetFloatyActivity(final String className) {
        return FLOATY_ACTIVITY_CLASS.equals(className) || className.endsWith(FLOATY_ACTIVITY_SUFFIX);
    }

    private void logThrottled(final String processName, final String methodName, final String detail) {
        final String key = processName + ":" + methodName;
        AtomicInteger counter = LOG_COUNTERS.get(key);
        if (counter == null) {
            AtomicInteger created = new AtomicInteger(0);
            AtomicInteger existing = LOG_COUNTERS.putIfAbsent(key, created);
            counter = existing != null ? existing : created;
        }

        final int count = counter.incrementAndGet();
        if (count <= MAX_LOGS_PER_METHOD) {
            XposedBridge.log(TAG + " [" + processName + "] " + methodName + " (#" + count + "): " + detail);
        }
    }
}
