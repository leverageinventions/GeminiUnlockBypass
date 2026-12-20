package com.leverageinventions.geminiunlockbypass;

import android.app.Activity;
import android.app.KeyguardManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Xposed / LSPosed / Vector module scoped exclusively to the Google App.
 *
 * Hooks only public Android Framework APIs so it remains resilient across weekly Google App updates:
 * 1. Reports an unlocked state from KeyguardManager lock-query methods.
 * 2. Intercepts KeyguardManager.requestDismissKeyguard and invokes onDismissSucceeded asynchronously.
 * 3. Forces setShowWhenLocked(true) and setTurnScreenOn(true) on Gemini FloatyActivity only.
 */
public final class GeminiUnlockHook implements IXposedHookLoadPackage {

    private static final String TAG = "[GeminiUnlockBypass]";
    private static final String TARGET_PACKAGE = "com.google.android.googlequicksearchbox";
    private static final String FLOATY_ACTIVITY_CLASS =
            "com.google.android.apps.search.assistant.surfaces.voice.robin.ui.floaty.activity.FloatyActivity";
    private static final String FLOATY_ACTIVITY_SUFFIX = ".FloatyActivity";

    // Limit diagnostic log entries per hooked method per process to prevent log flooding.
    private static final int MAX_LOGS_PER_METHOD = 15;
    private static final ConcurrentHashMap<String, AtomicInteger> LOG_COUNTERS = new ConcurrentHashMap<>();

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || !TARGET_PACKAGE.equals(lpparam.packageName)) {
            return;
        }

        final String processName = lpparam.processName != null ? lpparam.processName : TARGET_PACKAGE;
        XposedBridge.log(TAG + " Loaded in process: " + processName);

        hookKeyguardLockState(processName);
        hookRequestDismissKeyguard(processName);
        hookFloatyActivityVisibility(processName);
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
                        param.setResult(Boolean.FALSE);
                        logThrottled(processName, methodName, "Returned false");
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
                        new Handler(Looper.getMainLooper()).post(new Runnable() {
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

    private void hookFloatyActivityVisibility(final String processName) {
        try {
            XposedBridge.hookAllMethods(Activity.class, "onCreate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(final MethodHookParam param) {
                    if (!(param.thisObject instanceof Activity)) {
                        return;
                    }

                    final Activity activity = (Activity) param.thisObject;
                    final String className = activity.getClass().getName();

                    if (!isTargetFloatyActivity(className)) {
                        return;
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                        try {
                            activity.setShowWhenLocked(true);
                            activity.setTurnScreenOn(true);
                            logThrottled(processName, "FloatyActivity.onCreate", "Applied showWhenLocked and turnScreenOn");
                        } catch (Throwable windowError) {
                            XposedBridge.log(TAG + " Failed to apply lock screen flags on " + className + ": " + windowError.getMessage());
                        }
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + " Failed to hook Activity.onCreate: " + t.getMessage());
        }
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
