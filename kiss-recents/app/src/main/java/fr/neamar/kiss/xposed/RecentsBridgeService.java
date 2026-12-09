package fr.neamar.kiss.xposed;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.WallpaperInfo;
import android.app.WallpaperManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorSpace;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.hardware.HardwareBuffer;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Debug;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.RemoteException;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Binder IPC service hosted inside SystemUI (or One UI Home) by the Xposed hook.
 * Allows KISS Recents to query real system recent tasks, resume tasks by taskId via
 * {@code IActivityTaskManager.startActivityFromRecents}, and remove tasks via {@code removeTask}.
 */
final class RecentsBridgeService extends Binder {

    static final String DESCRIPTOR = "fr.neamar.kiss.xposed.IRecentsBridge";
    static final int TX_GET_RECENT_TASKS = IBinder.FIRST_CALL_TRANSACTION;
    static final int TX_START_TASK = IBinder.FIRST_CALL_TRANSACTION + 1;
    static final int TX_REMOVE_TASK = IBinder.FIRST_CALL_TRANSACTION + 2;
    static final int TX_GET_TASK_ICON = IBinder.FIRST_CALL_TRANSACTION + 3;
    static final int TX_START_TASK_POPUP = IBinder.FIRST_CALL_TRANSACTION + 4;
    static final int TX_START_TASK_SPLIT = IBinder.FIRST_CALL_TRANSACTION + 5;
    static final int TX_GET_TASK_SNAPSHOT = IBinder.FIRST_CALL_TRANSACTION + 6;
    static final int TX_GET_WALLPAPER_BITMAP = IBinder.FIRST_CALL_TRANSACTION + 7;
    static final int TX_GET_PROCESS_MEMORY = IBinder.FIRST_CALL_TRANSACTION + 8;
    static final int TX_SET_HOME_EXIT_LISTENER = IBinder.FIRST_CALL_TRANSACTION + 9;
    static final int TX_NOTIFY_RECENTS_LEFT = IBinder.FIRST_CALL_TRANSACTION + 10;
    static final String HOME_LISTENER_DESCRIPTOR = "fr.neamar.kiss.xposed.IHomeExitListener";
    static final int CB_ON_HOME_PRESSED = IBinder.FIRST_CALL_TRANSACTION;

    private static final String TARGET_ACTIVITY = "fr.neamar.kiss.MainActivity";
    private static final int ACTIVITY_TYPE_STANDARD = 1;
    private static final int ACTIVITY_TYPE_HOME = 2;
    private static final int ACTIVITY_TYPE_RECENTS = 3;
    private static final int WINDOWING_MODE_FREEFORM = 5;
    private static final int WINDOWING_MODE_MULTI_WINDOW = 6;
    private static final int MAX_ICON_PX = 256;
    private static final int MAX_SNAPSHOT_PX = 1440;
    private static final int MAX_SNAPSHOT_BINDER_BYTES = 480 * 1024;
    private static final int MAX_WALLPAPER_PX = 540;

    private static final String KEY_NO_TRANSITION = "fr.neamar.kiss.NO_TRANSITION";

    private static final RecentsBridgeService INSTANCE = new RecentsBridgeService();

    private static volatile boolean reflectionInitialized = false;
    private static volatile Object splitScreenController;
    private static volatile Context hostContext;
    private static volatile IBinder homeExitListener;
    private static volatile boolean homeExitInterceptEnabled;
    private static Object activityTaskManager;
    private static Method getRecentTasksMethod;
    private static Method getTasksMethod;
    private static int getTasksArgCount;
    private static Method startActivityFromRecentsMethod;
    private static Method removeTaskMethod;
    private static Method getTaskSnapshotMethod;
    private static Method takeTaskSnapshotMethod;
    private static Method setTaskWindowingModeMethod;
    private static Method resizeTaskMethod;
    private static Method setLaunchWindowingModeMethod;
    private static Method makeCustomTaskAnimationMethod;
    private static Method parceledListGetListMethod;

    private static Field realActivityField;
    private static Field userIdField;
    private static Field lastActiveTimeField;
    private static Field configurationField;
    private static Field windowConfigurationField;
    private static Method getActivityTypeMethod;
    private static Method taskDescGetInMemoryIconMethod;
    private static Method taskDescGetIconMethod;

    private RecentsBridgeService() {
    }

    static RecentsBridgeService getInstance() {
        return INSTANCE;
    }

    static void setSplitScreenController(Object controller) {
        if (controller != null) {
            splitScreenController = controller;
        }
    }

    static void setHostContext(Context context) {
        if (context != null) {
            Context app = context.getApplicationContext();
            hostContext = app != null ? app : context;
        }
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
        if (code == INTERFACE_TRANSACTION) {
            reply.writeString(DESCRIPTOR);
            return true;
        }
        switch (code) {
            case TX_GET_RECENT_TASKS: {
                data.enforceInterface(DESCRIPTOR);
                int maxNum = data.readInt();
                int userId = data.readInt();
                handleGetRecentTasks(maxNum, userId, reply);
                return true;
            }
            case TX_START_TASK: {
                data.enforceInterface(DESCRIPTOR);
                int taskId = data.readInt();
                Bundle options = data.readInt() != 0 ? Bundle.CREATOR.createFromParcel(data) : null;
                boolean ok = startTask(taskId, options);
                reply.writeNoException();
                reply.writeInt(ok ? 1 : 0);
                return true;
            }
            case TX_REMOVE_TASK: {
                data.enforceInterface(DESCRIPTOR);
                int taskId = data.readInt();
                boolean ok = removeTask(taskId);
                reply.writeNoException();
                reply.writeInt(ok ? 1 : 0);
                return true;
            }
            case TX_GET_TASK_ICON: {
                data.enforceInterface(DESCRIPTOR);
                int taskId = data.readInt();
                Bitmap icon = getTaskIcon(taskId);
                reply.writeNoException();
                if (icon != null) {
                    reply.writeInt(1);
                    icon.writeToParcel(reply, 0);
                } else {
                    reply.writeInt(0);
                }
                return true;
            }
            case TX_START_TASK_POPUP: {
                data.enforceInterface(DESCRIPTOR);
                int taskId = data.readInt();
                Rect bounds = data.readInt() != 0 ? Rect.CREATOR.createFromParcel(data) : null;
                Bundle options = data.readInt() != 0 ? Bundle.CREATOR.createFromParcel(data) : null;
                boolean ok = startTaskPopup(taskId, bounds, options);
                reply.writeNoException();
                reply.writeInt(ok ? 1 : 0);
                return true;
            }
            case TX_START_TASK_SPLIT: {
                data.enforceInterface(DESCRIPTOR);
                int taskId = data.readInt();
                Bundle options = data.readInt() != 0 ? Bundle.CREATOR.createFromParcel(data) : null;
                boolean ok = startTaskSplit(taskId, options);
                reply.writeNoException();
                reply.writeInt(ok ? 1 : 0);
                return true;
            }
            case TX_GET_TASK_SNAPSHOT: {
                data.enforceInterface(DESCRIPTOR);
                int taskId = data.readInt();
                int maxDimPx = data.dataAvail() >= 4 ? data.readInt() : MAX_SNAPSHOT_PX;
                boolean preferLowRes = data.dataAvail() >= 4 && data.readInt() != 0;
                byte[] jpeg = getTaskSnapshotBytes(taskId, maxDimPx, preferLowRes);
                reply.writeNoException();
                reply.writeByteArray(jpeg);
                return true;
            }
            case TX_GET_WALLPAPER_BITMAP: {
                data.enforceInterface(DESCRIPTOR);
                byte[] jpeg = getWallpaperBitmapBytes();
                reply.writeNoException();
                reply.writeByteArray(jpeg);
                return true;
            }
            case TX_GET_PROCESS_MEMORY: {
                data.enforceInterface(DESCRIPTOR);
                handleGetProcessMemory(reply);
                return true;
            }
            case TX_SET_HOME_EXIT_LISTENER: {
                data.enforceInterface(DESCRIPTOR);
                IBinder listener = data.readStrongBinder();
                boolean enabled = data.readInt() != 0;
                setHomeExitListener(listener, enabled);
                reply.writeNoException();
                return true;
            }
            case TX_NOTIFY_RECENTS_LEFT: {
                data.enforceInterface(DESCRIPTOR);
                RecentsHook.markRecentsLeft();
                return true;
            }
            default:
                try {
                    return super.onTransact(code, data, reply, flags);
                } catch (Throwable t) {
                    return false;
                }
        }
    }

    private static void ensureReflection() {
        if (reflectionInitialized) {
            return;
        }
        synchronized (RecentsBridgeService.class) {
            if (reflectionInitialized) {
                return;
            }
            try {
                Class<?> atmClass = Class.forName("android.app.ActivityTaskManager");
                Method getService = atmClass.getMethod("getService");
                activityTaskManager = getService.invoke(null);
                if (activityTaskManager != null) {
                    Class<?> iatmClass = activityTaskManager.getClass();
                    getRecentTasksMethod = iatmClass.getMethod("getRecentTasks", int.class, int.class, int.class);
                    getTasksMethod = findMethod(iatmClass, "getTasks", int.class, boolean.class, boolean.class, int.class);
                    if (getTasksMethod != null) {
                        getTasksArgCount = 4;
                    } else {
                        getTasksMethod = findMethod(iatmClass, "getTasks", int.class, boolean.class, boolean.class);
                        if (getTasksMethod != null) {
                            getTasksArgCount = 3;
                        } else {
                            getTasksMethod = findMethod(iatmClass, "getTasks", int.class);
                            getTasksArgCount = getTasksMethod != null ? 1 : 0;
                        }
                    }
                    startActivityFromRecentsMethod = iatmClass.getMethod("startActivityFromRecents", int.class, Bundle.class);
                    removeTaskMethod = iatmClass.getMethod("removeTask", int.class);
                    getTaskSnapshotMethod = findMethod(iatmClass, "getTaskSnapshot", int.class, boolean.class, boolean.class);
                    if (getTaskSnapshotMethod == null) {
                        getTaskSnapshotMethod = findMethod(iatmClass, "getTaskSnapshot", int.class, boolean.class);
                    }
                    takeTaskSnapshotMethod = findMethod(iatmClass, "takeTaskSnapshot", int.class, boolean.class);
                    if (takeTaskSnapshotMethod == null) {
                        takeTaskSnapshotMethod = findMethod(iatmClass, "takeTaskSnapshot", int.class);
                    }
                    setTaskWindowingModeMethod = findMethod(iatmClass, "setTaskWindowingMode", int.class, int.class, boolean.class);
                    resizeTaskMethod = findMethod(iatmClass, "resizeTask", int.class, Rect.class, int.class);
                }
                setLaunchWindowingModeMethod = findMethod(ActivityOptions.class, "setLaunchWindowingMode", int.class);
                for (Method m : ActivityOptions.class.getMethods()) {
                    if ("makeCustomTaskAnimation".equals(m.getName()) && m.getParameterCount() == 6) {
                        Class<?>[] p = m.getParameterTypes();
                        if (p[0] == Context.class && p[1] == int.class && p[2] == int.class) {
                            m.setAccessible(true);
                            makeCustomTaskAnimationMethod = m;
                            break;
                        }
                    }
                }
                Class<?> sliceClass = Class.forName("android.content.pm.ParceledListSlice");
                parceledListGetListMethod = sliceClass.getMethod("getList");

                Class<?> taskInfoClass = ActivityManager.RecentTaskInfo.class;
                realActivityField = findField(taskInfoClass, "realActivity");
                userIdField = findField(taskInfoClass, "userId");
                lastActiveTimeField = findField(taskInfoClass, "lastActiveTime");
                configurationField = findField(taskInfoClass, "configuration");
                if (configurationField != null) {
                    windowConfigurationField = findField(Configuration.class, "windowConfiguration");
                    if (windowConfigurationField != null) {
                        getActivityTypeMethod = findMethod(windowConfigurationField.getType(), "getActivityType");
                    }
                }
                Class<?> tdClass = ActivityManager.TaskDescription.class;
                taskDescGetInMemoryIconMethod = findMethod(tdClass, "getInMemoryIcon");
                taskDescGetIconMethod = findMethod(tdClass, "getIcon");
            } catch (Throwable t) {
                HookLog.log("RecentsBridgeService init failed: " + t);
            } finally {
                reflectionInitialized = true;
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static List<ActivityManager.RecentTaskInfo> queryRecentTasks(int maxNum, int userId) {
        ensureReflection();
        if (activityTaskManager == null || getRecentTasksMethod == null) {
            return null;
        }
        long token = Binder.clearCallingIdentity();
        try {
            Object slice = getRecentTasksMethod.invoke(activityTaskManager, maxNum, 0, userId);
            if (slice == null) {
                return Collections.emptyList();
            }
            Object list = parceledListGetListMethod.invoke(slice);
            if (list instanceof List<?>) {
                return (List<ActivityManager.RecentTaskInfo>) list;
            }
        } catch (Throwable t) {
            HookLog.log("getRecentTasks failed: " + t);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static List<ActivityManager.RunningTaskInfo> queryRunningTasks(int maxNum) {
        ensureReflection();
        if (activityTaskManager == null || getTasksMethod == null) {
            return null;
        }
        long token = Binder.clearCallingIdentity();
        try {
            Object list;
            if (getTasksArgCount == 4) {
                list = getTasksMethod.invoke(activityTaskManager, maxNum, false, false, 0);
            } else if (getTasksArgCount == 3) {
                list = getTasksMethod.invoke(activityTaskManager, maxNum, false, false);
            } else {
                list = getTasksMethod.invoke(activityTaskManager, maxNum);
            }
            if (list instanceof List<?>) {
                return (List<ActivityManager.RunningTaskInfo>) list;
            }
        } catch (Throwable ignored) {
        } finally {
            Binder.restoreCallingIdentity(token);
        }
        return null;
    }

    static boolean isHomeOnTop() {
        List<ActivityManager.RunningTaskInfo> running = queryRunningTasks(4);
        if (running != null && !running.isEmpty()) {
            for (ActivityManager.RunningTaskInfo rti : running) {
                if (rti == null) {
                    continue;
                }
                ComponentName cmp = rti.topActivity != null ? rti.topActivity : rti.baseActivity;
                if (cmp != null && isKissPackage(cmp.getPackageName())) {
                    continue;
                }
                int activityType = readActivityType(rti);
                if (activityType == ACTIVITY_TYPE_RECENTS) {
                    continue;
                }
                if (activityType == ACTIVITY_TYPE_HOME
                        || (rti.baseIntent != null && rti.baseIntent.hasCategory(Intent.CATEGORY_HOME))) {
                    return true;
                }
                return false;
            }
        }
        List<ActivityManager.RecentTaskInfo> recent = queryRecentTasks(5, 0);
        if (recent != null) {
            for (ActivityManager.RecentTaskInfo info : recent) {
                if (info == null) {
                    continue;
                }
                ComponentName cmp = resolveComponent(info);
                if (cmp != null && isKissPackage(cmp.getPackageName())) {
                    continue;
                }
                int activityType = readActivityType(info);
                if (activityType == ACTIVITY_TYPE_RECENTS) {
                    continue;
                }
                if (activityType == ACTIVITY_TYPE_HOME
                        || (info.baseIntent != null && info.baseIntent.hasCategory(Intent.CATEGORY_HOME))) {
                    return true;
                }
                return false;
            }
        }
        return false;
    }

    static boolean isKissOnTop() {
        List<ActivityManager.RunningTaskInfo> running = queryRunningTasks(3);
        if (running != null && !running.isEmpty()) {
            for (ActivityManager.RunningTaskInfo rti : running) {
                if (rti == null) {
                    continue;
                }
                ComponentName cmp = rti.topActivity != null ? rti.topActivity : rti.baseActivity;
                if (cmp != null) {
                    return isKissPackage(cmp.getPackageName())
                            && TARGET_ACTIVITY.equals(cmp.getClassName());
                }
            }
        }
        return false;
    }

    private static void setHomeExitListener(IBinder listener, boolean enabled) {
        if (!enabled || listener == null) {
            homeExitInterceptEnabled = false;
            homeExitListener = null;
            return;
        }
        homeExitListener = listener;
        homeExitInterceptEnabled = true;
    }

    static boolean tryInterceptHomeButton() {
        if (!homeExitInterceptEnabled) {
            return false;
        }
        IBinder listener = homeExitListener;
        if (listener == null || !listener.pingBinder()) {
            homeExitInterceptEnabled = false;
            homeExitListener = null;
            return false;
        }
        if (!isKissOnTop()) {
            return false;
        }
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(HOME_LISTENER_DESCRIPTOR);
            boolean sent = listener.transact(CB_ON_HOME_PRESSED, data, null, IBinder.FLAG_ONEWAY);
            if (sent) {
                homeExitInterceptEnabled = false;
                RecentsHook.markRecentsLeft();
            } else {
                homeExitInterceptEnabled = false;
                homeExitListener = null;
            }
            return sent;
        } catch (RemoteException e) {
            homeExitInterceptEnabled = false;
            homeExitListener = null;
            return false;
        } catch (Throwable t) {
            return false;
        } finally {
            data.recycle();
        }
    }

    private static boolean isKissPackage(String pkg) {
        return "claude.recents.kiss".equals(pkg) || "claude.recents.kiss.debug".equals(pkg);
    }

    private static void handleGetRecentTasks(int maxNum, int userId, Parcel reply) {
        List<ActivityManager.RecentTaskInfo> tasks = queryRecentTasks(maxNum, userId);
        reply.writeNoException();
        if (tasks == null) {
            reply.writeInt(-1);
            return;
        }

        // Write into a temporary buffer count first by filtering valid standard tasks
        int validCount = 0;
        for (ActivityManager.RecentTaskInfo info : tasks) {
            if (isIncludeableTask(info)) {
                validCount++;
            }
        }
        reply.writeInt(validCount);
        for (ActivityManager.RecentTaskInfo info : tasks) {
            if (!isIncludeableTask(info)) {
                continue;
            }
            ComponentName component = resolveComponent(info);
            String pkg = component != null ? component.getPackageName() : "";
            String cls = component != null ? component.getClassName() : "";
            CharSequence labelSeq = info.taskDescription != null ? info.taskDescription.getLabel() : null;
            String label = labelSeq != null ? labelSeq.toString() : "";
            boolean hasIcon = extractTaskIcon(info.taskDescription) != null;

            reply.writeInt(info.taskId);
            reply.writeInt(readIntField(userIdField, info, 0));
            reply.writeString(pkg);
            reply.writeString(cls);
            reply.writeString(label);
            reply.writeLong(readLongField(lastActiveTimeField, info, 0L));
            reply.writeInt(hasIcon ? 1 : 0);
        }
    }

    private static void handleGetProcessMemory(Parcel reply) {
        Context ctx = resolveHostContext();
        if (ctx == null) {
            reply.writeNoException();
            reply.writeInt(-1);
            return;
        }
        long token = Binder.clearCallingIdentity();
        try {
            ActivityManager am = ctx.getSystemService(ActivityManager.class);
            if (am == null) {
                reply.writeNoException();
                reply.writeInt(-1);
                return;
            }
            List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
            if (procs == null || procs.isEmpty()) {
                reply.writeNoException();
                reply.writeInt(0);
                return;
            }
            int n = procs.size();
            int[] pids = new int[n];
            String[] pkgs = new String[n];
            int count = 0;
            for (int i = 0; i < n; i++) {
                ActivityManager.RunningAppProcessInfo info = procs.get(i);
                if (info == null || info.pid <= 0) {
                    continue;
                }
                String pkg = null;
                if (info.pkgList != null && info.pkgList.length > 0 && info.pkgList[0] != null) {
                    pkg = info.pkgList[0];
                } else if (info.processName != null) {
                    int colon = info.processName.indexOf(':');
                    pkg = colon < 0 ? info.processName : info.processName.substring(0, colon);
                }
                if (pkg == null || pkg.indexOf('.') < 0) {
                    continue;
                }
                if (info.uid > 0 && info.uid < Process.FIRST_APPLICATION_UID && !"com.android.settings".equals(pkg)) {
                    continue;
                }
                pids[count] = info.pid;
                pkgs[count] = pkg;
                count++;
            }
            Map<String, Long> totals = new HashMap<>();
            final int chunk = 32;
            for (int offset = 0; offset < count; offset += chunk) {
                int end = Math.min(count, offset + chunk);
                int[] slice = Arrays.copyOfRange(pids, offset, end);
                Debug.MemoryInfo[] memInfos = am.getProcessMemoryInfo(slice);
                if (memInfos == null) {
                    continue;
                }
                int limit = Math.min(slice.length, memInfos.length);
                for (int j = 0; j < limit; j++) {
                    Debug.MemoryInfo mi = memInfos[j];
                    if (mi == null) {
                        continue;
                    }
                    int pssKb = mi.getTotalPss();
                    if (pssKb > 0) {
                        String pkg = pkgs[offset + j];
                        Long prev = totals.get(pkg);
                        totals.put(pkg, (prev == null ? 0L : prev) + pssKb);
                    }
                }
            }
            reply.writeNoException();
            reply.writeInt(totals.size());
            for (Map.Entry<String, Long> e : totals.entrySet()) {
                reply.writeString(e.getKey());
                reply.writeLong(e.getValue());
            }
        } catch (Throwable t) {
            HookLog.debug("getProcessMemory failed: " + t);
            reply.writeNoException();
            reply.writeInt(-1);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static boolean startTask(int taskId, Bundle options) {
        ensureReflection();
        if (activityTaskManager == null || startActivityFromRecentsMethod == null || taskId <= 0) {
            return false;
        }
        Bundle effectiveOptions = options;
        if (options != null && options.getBoolean(KEY_NO_TRANSITION, false)) {
            effectiveOptions = buildNoTransitionBundle(options);
        }
        long token = Binder.clearCallingIdentity();
        try {
            Object res = startActivityFromRecentsMethod.invoke(activityTaskManager, taskId, effectiveOptions);
            return !(res instanceof Integer) || (Integer) res >= 0;
        } catch (Throwable t) {
            HookLog.log("startActivityFromRecents(" + taskId + ") failed: " + t);
            return false;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static Bundle buildNoTransitionBundle(Bundle baseOptions) {
        Bundle merged = new Bundle(baseOptions);
        merged.remove(KEY_NO_TRANSITION);
        Context ctx = resolveHostContext();
        if (ctx == null) {
            return merged;
        }
        try {
            ActivityOptions ao = null;
            if (makeCustomTaskAnimationMethod != null) {
                Object res = makeCustomTaskAnimationMethod.invoke(null, ctx, 0, 0, null, null, null);
                if (res instanceof ActivityOptions) {
                    ao = (ActivityOptions) res;
                }
            }
            if (ao == null) {
                ao = ActivityOptions.makeCustomAnimation(ctx, 0, 0);
            }
            Bundle noAnim = ao.toBundle();
            if (noAnim != null) {
                merged.putAll(noAnim);
            }
        } catch (Throwable ignored) {
        }
        return merged;
    }

    private static boolean startTaskPopup(int taskId, Rect bounds, Bundle baseOptions) {
        ensureReflection();
        if (activityTaskManager == null || startActivityFromRecentsMethod == null || taskId <= 0) {
            return false;
        }
        Bundle mergedOptions = mergeWindowingOptions(baseOptions, WINDOWING_MODE_FREEFORM, bounds);
        long token = Binder.clearCallingIdentity();
        try {
            if (setTaskWindowingModeMethod != null) {
                try {
                    setTaskWindowingModeMethod.invoke(activityTaskManager, taskId, WINDOWING_MODE_FREEFORM, true);
                } catch (Throwable ignored) {
                }
            }
            if (resizeTaskMethod != null && bounds != null) {
                try {
                    resizeTaskMethod.invoke(activityTaskManager, taskId, bounds, 0);
                } catch (Throwable ignored) {
                }
            }
            Object res = startActivityFromRecentsMethod.invoke(activityTaskManager, taskId, mergedOptions);
            boolean started = !(res instanceof Integer) || (Integer) res >= 0;
            if (started && resizeTaskMethod != null && bounds != null) {
                try {
                    resizeTaskMethod.invoke(activityTaskManager, taskId, bounds, 0);
                } catch (Throwable ignored) {
                }
            }
            return started;
        } catch (Throwable t) {
            HookLog.log("startTaskPopup(" + taskId + ") failed: " + t);
            return false;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static boolean startTaskSplit(int taskId, Bundle baseOptions) {
        ensureReflection();
        if (taskId <= 0) {
            return false;
        }
        Object controller = splitScreenController;
        if (controller != null && invokeSplitControllerStartTask(controller, taskId, baseOptions)) {
            return true;
        }
        if (activityTaskManager == null || startActivityFromRecentsMethod == null) {
            return false;
        }
        Bundle mergedOptions = mergeWindowingOptions(baseOptions, WINDOWING_MODE_MULTI_WINDOW, null);
        long token = Binder.clearCallingIdentity();
        try {
            if (setTaskWindowingModeMethod != null) {
                try {
                    setTaskWindowingModeMethod.invoke(activityTaskManager, taskId, WINDOWING_MODE_MULTI_WINDOW, true);
                } catch (Throwable ignored) {
                }
            }
            Object res = startActivityFromRecentsMethod.invoke(activityTaskManager, taskId, mergedOptions);
            return !(res instanceof Integer) || (Integer) res >= 0;
        } catch (Throwable t) {
            HookLog.log("startTaskSplit(" + taskId + ") failed: " + t);
            return false;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static boolean invokeSplitControllerStartTask(Object controller, int taskId, Bundle options) {
        long token = Binder.clearCallingIdentity();
        try {
            for (Method method : controller.getClass().getMethods()) {
                if (!"startTask".equals(method.getName())) {
                    continue;
                }
                Class<?>[] params = method.getParameterTypes();
                if (params.length == 3 && params[0] == int.class && params[1] == int.class && params[2] == Bundle.class) {
                    method.invoke(controller, taskId, 0, options);
                    return true;
                }
                if (params.length == 4 && params[0] == int.class && params[1] == int.class && params[2] == Bundle.class) {
                    Object fourth = params[3] == int.class ? Integer.valueOf(0) : null;
                    method.invoke(controller, taskId, 0, options, fourth);
                    return true;
                }
            }
        } catch (Throwable t) {
            HookLog.log("SplitScreenController.startTask(" + taskId + ") failed: " + t);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
        return false;
    }

    private static Bundle mergeWindowingOptions(Bundle baseOptions, int windowingMode, Rect bounds) {
        Bundle merged = baseOptions != null ? new Bundle(baseOptions) : new Bundle();
        try {
            ActivityOptions ao = ActivityOptions.makeBasic();
            if (setLaunchWindowingModeMethod != null) {
                setLaunchWindowingModeMethod.invoke(ao, windowingMode);
            }
            if (bounds != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                ao.setLaunchBounds(bounds);
            }
            Bundle modeBundle = ao.toBundle();
            if (modeBundle != null) {
                merged.putAll(modeBundle);
            }
        } catch (Throwable ignored) {
        }
        return merged;
    }

    private static boolean removeTask(int taskId) {
        ensureReflection();
        if (activityTaskManager == null || removeTaskMethod == null || taskId <= 0) {
            return false;
        }
        long token = Binder.clearCallingIdentity();
        try {
            Object res = removeTaskMethod.invoke(activityTaskManager, taskId);
            return res instanceof Boolean && (Boolean) res;
        } catch (Throwable t) {
            HookLog.log("removeTask(" + taskId + ") failed: " + t);
            return false;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static Bitmap getTaskIcon(int taskId) {
        List<ActivityManager.RecentTaskInfo> tasks = queryRecentTasks(64, 0);
        if (tasks == null) {
            return null;
        }
        for (ActivityManager.RecentTaskInfo info : tasks) {
            if (info.taskId == taskId) {
                Bitmap bitmap = extractTaskIcon(info.taskDescription);
                if (bitmap == null) {
                    return null;
                }
                int w = bitmap.getWidth();
                int h = bitmap.getHeight();
                if (w > MAX_ICON_PX || h > MAX_ICON_PX) {
                    float scale = Math.min((float) MAX_ICON_PX / w, (float) MAX_ICON_PX / h);
                    return Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)), true);
                }
                return bitmap;
            }
        }
        return null;
    }

    private static byte[] getTaskSnapshotBytes(int taskId, int maxDimPx, boolean preferLowRes) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || taskId <= 0) {
            return null;
        }
        ensureReflection();
        if (activityTaskManager == null) {
            return null;
        }
        Object snapshot = null;
        long token = Binder.clearCallingIdentity();
        try {
            if (getTaskSnapshotMethod != null) {
                if (preferLowRes) {
                    if (getTaskSnapshotMethod.getParameterCount() == 3) {
                        snapshot = getTaskSnapshotMethod.invoke(activityTaskManager, taskId, true, false);
                    } else {
                        snapshot = getTaskSnapshotMethod.invoke(activityTaskManager, taskId, true);
                    }
                }
                if (snapshot == null) {
                    if (getTaskSnapshotMethod.getParameterCount() == 3) {
                        snapshot = getTaskSnapshotMethod.invoke(activityTaskManager, taskId, false, !preferLowRes);
                    } else {
                        snapshot = getTaskSnapshotMethod.invoke(activityTaskManager, taskId, false);
                    }
                }
            }
            if (!preferLowRes && (snapshot == null || isLowResolutionSnapshot(snapshot)) && takeTaskSnapshotMethod != null) {
                Object liveSnapshot;
                if (takeTaskSnapshotMethod.getParameterCount() == 2) {
                    liveSnapshot = takeTaskSnapshotMethod.invoke(activityTaskManager, taskId, true);
                } else {
                    liveSnapshot = takeTaskSnapshotMethod.invoke(activityTaskManager, taskId);
                }
                if (liveSnapshot != null) {
                    snapshot = liveSnapshot;
                }
            }
        } catch (Throwable t) {
            HookLog.debug("getTaskSnapshot(" + taskId + ") failed: " + t);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
        if (snapshot == null) {
            return null;
        }

        int effectiveMaxPx = maxDimPx > 0 ? Math.min(MAX_SNAPSHOT_PX, maxDimPx) : MAX_SNAPSHOT_PX;
        HardwareBuffer hardwareBuffer = null;
        Bitmap hwBitmap = null;
        Bitmap swBitmap = null;
        Bitmap scaledBitmap = null;
        try {
            Method getHwBuffer = snapshot.getClass().getMethod("getHardwareBuffer");
            Object hbObj = getHwBuffer.invoke(snapshot);
            if (!(hbObj instanceof HardwareBuffer)) {
                return null;
            }
            hardwareBuffer = (HardwareBuffer) hbObj;
            ColorSpace colorSpace = null;
            try {
                Method getCs = snapshot.getClass().getMethod("getColorSpace");
                Object csObj = getCs.invoke(snapshot);
                if (csObj instanceof ColorSpace) {
                    colorSpace = (ColorSpace) csObj;
                }
            } catch (Throwable ignored) {
            }
            hwBitmap = Bitmap.wrapHardwareBuffer(hardwareBuffer, colorSpace);
            if (hwBitmap == null) {
                return null;
            }
            swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false);
            if (swBitmap == null) {
                return null;
            }
            Bitmap outBitmap = swBitmap;
            int w = swBitmap.getWidth();
            int h = swBitmap.getHeight();
            if (w > effectiveMaxPx || h > effectiveMaxPx) {
                float scale = Math.min((float) effectiveMaxPx / w, (float) effectiveMaxPx / h);
                scaledBitmap = Bitmap.createScaledBitmap(
                        swBitmap,
                        Math.max(1, Math.round(w * scale)),
                        Math.max(1, Math.round(h * scale)),
                        true);
                outBitmap = scaledBitmap;
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream(preferLowRes ? 32 * 1024 : 64 * 1024);
            int jpegQuality = preferLowRes ? 80 : 88;
            outBitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, baos);
            if (baos.size() > MAX_SNAPSHOT_BINDER_BYTES) {
                baos.reset();
                outBitmap.compress(Bitmap.CompressFormat.JPEG, 72, baos);
            }
            return baos.toByteArray();
        } catch (Throwable t) {
            HookLog.debug("TaskSnapshot decode failed for task " + taskId + ": " + t);
            return null;
        } finally {
            if (scaledBitmap != null && scaledBitmap != swBitmap && !scaledBitmap.isRecycled()) {
                scaledBitmap.recycle();
            }
            if (swBitmap != null && !swBitmap.isRecycled()) {
                swBitmap.recycle();
            }
            if (hwBitmap != null && !hwBitmap.isRecycled()) {
                hwBitmap.recycle();
            }
            if (hardwareBuffer != null) {
                try {
                    hardwareBuffer.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static boolean isLowResolutionSnapshot(Object snapshot) {
        try {
            Method m = snapshot.getClass().getMethod("isLowResolution");
            Object res = m.invoke(snapshot);
            return Boolean.TRUE.equals(res);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static byte[] getWallpaperBitmapBytes() {
        Context ctx = resolveHostContext();
        if (ctx == null) {
            return null;
        }
        long token = Binder.clearCallingIdentity();
        Bitmap decodedFileBitmap = null;
        Bitmap copiedSoftBitmap = null;
        Bitmap rendered = null;
        Bitmap scaled = null;
        try {
            WallpaperManager wm = WallpaperManager.getInstance(ctx);
            if (wm == null) {
                return null;
            }
            Bitmap outBitmap = null;

            // 1. Prefer reading the backed system wallpaper file directly (works for static wallpapers on Android 13+)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                try (ParcelFileDescriptor pfd = wm.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)) {
                    if (pfd != null) {
                        decodedFileBitmap = decodeSampledWallpaper(pfd);
                        outBitmap = decodedFileBitmap;
                    }
                } catch (Throwable ignored) {
                }
            }

            // 2. Fallback: WallpaperManager.getBitmap(false)
            if (outBitmap == null) {
                try {
                    Method getBitmap = wm.getClass().getMethod("getBitmap", boolean.class);
                    Object bmpObj = getBitmap.invoke(wm, false);
                    if (bmpObj instanceof Bitmap) {
                        outBitmap = (Bitmap) bmpObj;
                    }
                } catch (Throwable ignored) {
                }
            }

            // 3. Fallback: getDrawable() / peekDrawable() / live wallpaper thumbnail
            if (outBitmap == null) {
                Drawable drawable = null;
                try {
                    drawable = wm.getDrawable();
                } catch (Throwable ignored) {
                }
                if (drawable == null) {
                    try {
                        drawable = wm.peekDrawable();
                    } catch (Throwable ignored) {
                    }
                }
                if (drawable == null) {
                    try {
                        WallpaperInfo info = wm.getWallpaperInfo();
                        if (info != null && ctx.getPackageManager() != null) {
                            drawable = info.loadThumbnail(ctx.getPackageManager());
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (drawable == null) {
                    return null;
                }
                if (drawable instanceof BitmapDrawable && ((BitmapDrawable) drawable).getBitmap() != null) {
                    outBitmap = ((BitmapDrawable) drawable).getBitmap();
                } else {
                    int dw = drawable.getIntrinsicWidth() > 1 ? drawable.getIntrinsicWidth() : MAX_WALLPAPER_PX;
                    int dh = drawable.getIntrinsicHeight() > 1 ? drawable.getIntrinsicHeight() : MAX_WALLPAPER_PX;
                    float scale = Math.min(1f, (float) MAX_WALLPAPER_PX / Math.max(dw, dh));
                    int tw = Math.max(16, Math.round(dw * scale));
                    int th = Math.max(16, Math.round(dh * scale));
                    rendered = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
                    Canvas canvas = new Canvas(rendered);
                    drawable.setBounds(0, 0, tw, th);
                    drawable.draw(canvas);
                    outBitmap = rendered;
                }
            }

            if (outBitmap == null || outBitmap.isRecycled()) {
                return null;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && outBitmap.getConfig() == Bitmap.Config.HARDWARE) {
                copiedSoftBitmap = outBitmap.copy(Bitmap.Config.ARGB_8888, false);
                if (copiedSoftBitmap == null) {
                    return null;
                }
                outBitmap = copiedSoftBitmap;
            }

            int w = outBitmap.getWidth();
            int h = outBitmap.getHeight();
            if (w > MAX_WALLPAPER_PX || h > MAX_WALLPAPER_PX) {
                float scale = Math.min((float) MAX_WALLPAPER_PX / w, (float) MAX_WALLPAPER_PX / h);
                scaled = Bitmap.createScaledBitmap(
                        outBitmap,
                        Math.max(16, Math.round(w * scale)),
                        Math.max(16, Math.round(h * scale)),
                        true);
                outBitmap = scaled;
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream(32 * 1024);
            outBitmap.compress(Bitmap.CompressFormat.JPEG, 86, baos);
            return baos.toByteArray();
        } catch (Throwable t) {
            HookLog.debug("getWallpaperBitmap failed: " + t);
            return null;
        } finally {
            if (scaled != null && !scaled.isRecycled()) {
                scaled.recycle();
            }
            if (rendered != null && !rendered.isRecycled()) {
                rendered.recycle();
            }
            if (copiedSoftBitmap != null && !copiedSoftBitmap.isRecycled()) {
                copiedSoftBitmap.recycle();
            }
            if (decodedFileBitmap != null && !decodedFileBitmap.isRecycled()) {
                decodedFileBitmap.recycle();
            }
            Binder.restoreCallingIdentity(token);
        }
    }

    private static Bitmap decodeSampledWallpaper(ParcelFileDescriptor pfd) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor(), null, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        int sampleSize = 1;
        int maxSide = Math.max(bounds.outWidth, bounds.outHeight);
        while (maxSide / (sampleSize * 2) >= MAX_WALLPAPER_PX) {
            sampleSize *= 2;
        }
        BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
        decodeOpts.inSampleSize = sampleSize;
        decodeOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor(), null, decodeOpts);
    }

    private static Context resolveHostContext() {
        Context cached = hostContext;
        if (cached != null) {
            return cached;
        }
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            Method currentApp = atClass.getMethod("currentApplication");
            Object app = currentApp.invoke(null);
            if (app instanceof Context) {
                hostContext = (Context) app;
                return hostContext;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean isIncludeableTask(ActivityManager.RecentTaskInfo info) {
        if (info == null || info.taskId <= 0) {
            return false;
        }
        if (info.baseIntent != null && info.baseIntent.hasCategory(Intent.CATEGORY_HOME)) {
            return false;
        }
        int activityType = readActivityType(info);
        if (activityType != 0 && activityType != ACTIVITY_TYPE_STANDARD) {
            return false;
        }
        return resolveComponent(info) != null;
    }

    private static ComponentName resolveComponent(ActivityManager.RecentTaskInfo info) {
        ComponentName real = readComponentField(realActivityField, info);
        if (real != null) {
            return real;
        }
        if (info.baseActivity != null) {
            return info.baseActivity;
        }
        if (info.topActivity != null) {
            return info.topActivity;
        }
        if (info.origActivity != null) {
            return info.origActivity;
        }
        return info.baseIntent != null ? info.baseIntent.getComponent() : null;
    }

    private static int readActivityType(Object info) {
        if (configurationField == null || windowConfigurationField == null || getActivityTypeMethod == null) {
            return 0;
        }
        try {
            Object config = configurationField.get(info);
            if (config == null) {
                return 0;
            }
            Object winConfig = windowConfigurationField.get(config);
            if (winConfig == null) {
                return 0;
            }
            Object res = getActivityTypeMethod.invoke(winConfig);
            return res instanceof Integer ? (Integer) res : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    @SuppressWarnings("deprecation")
    private static Bitmap extractTaskIcon(ActivityManager.TaskDescription td) {
        if (td == null) {
            return null;
        }
        try {
            if (taskDescGetInMemoryIconMethod != null) {
                Object bmp = taskDescGetInMemoryIconMethod.invoke(td);
                if (bmp instanceof Bitmap) {
                    return (Bitmap) bmp;
                }
            }
            if (taskDescGetIconMethod != null) {
                Object bmp = taskDescGetIconMethod.invoke(td);
                if (bmp instanceof Bitmap) {
                    return (Bitmap) bmp;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Field findField(Class<?> clazz, String name) {
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static Method findMethod(Class<?> clazz, String name, Class<?>... parameterTypes) {
        try {
            Method m = clazz.getMethod(name, parameterTypes);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static ComponentName readComponentField(Field field, Object target) {
        if (field == null) {
            return null;
        }
        try {
            Object value = field.get(target);
            return value instanceof ComponentName ? (ComponentName) value : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int readIntField(Field field, Object target, int fallback) {
        if (field == null) {
            return fallback;
        }
        try {
            return field.getInt(target);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static long readLongField(Field field, Object target, long fallback) {
        if (field == null) {
            return fallback;
        }
        try {
            return field.getLong(target);
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
