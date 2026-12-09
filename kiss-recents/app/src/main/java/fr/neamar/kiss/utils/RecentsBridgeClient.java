package fr.neamar.kiss.utils;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Client for the privileged Recents Binder service attached to launch intents by {@code RecentsHook}.
 */
public final class RecentsBridgeClient {

    public static final String EXTRA_BRIDGE_BUNDLE = "fr.neamar.kiss.RECENTS_BRIDGE_BUNDLE";
    public static final String KEY_BRIDGE_BINDER = "bridge_binder";
    public static final String KEY_NO_TRANSITION = "fr.neamar.kiss.NO_TRANSITION";

    public static final String HOME_LISTENER_DESCRIPTOR = "fr.neamar.kiss.xposed.IHomeExitListener";
    public static final int CB_ON_HOME_PRESSED = IBinder.FIRST_CALL_TRANSACTION;

    private static final String DESCRIPTOR = "fr.neamar.kiss.xposed.IRecentsBridge";
    private static final int TX_GET_RECENT_TASKS = IBinder.FIRST_CALL_TRANSACTION;
    private static final int TX_START_TASK = IBinder.FIRST_CALL_TRANSACTION + 1;
    private static final int TX_REMOVE_TASK = IBinder.FIRST_CALL_TRANSACTION + 2;
    private static final int TX_GET_TASK_ICON = IBinder.FIRST_CALL_TRANSACTION + 3;

    private static final int TX_START_TASK_POPUP = IBinder.FIRST_CALL_TRANSACTION + 4;
    private static final int TX_START_TASK_SPLIT = IBinder.FIRST_CALL_TRANSACTION + 5;
    private static final int TX_GET_TASK_SNAPSHOT = IBinder.FIRST_CALL_TRANSACTION + 6;
    private static final int TX_GET_WALLPAPER_BITMAP = IBinder.FIRST_CALL_TRANSACTION + 7;
    private static final int TX_GET_PROCESS_MEMORY = IBinder.FIRST_CALL_TRANSACTION + 8;
    private static final int TX_SET_HOME_EXIT_LISTENER = IBinder.FIRST_CALL_TRANSACTION + 9;
    private static final int TX_NOTIFY_RECENTS_LEFT = IBinder.FIRST_CALL_TRANSACTION + 10;

    private static final long BINDER_PING_INTERVAL_MS = 1500L;

    private static volatile IBinder bridgeBinder;
    private static volatile long lastPingUptimeMs = 0L;

    private RecentsBridgeClient() {
    }

    public static void attachFromIntent(@Nullable Intent intent) {
        if (intent == null) {
            return;
        }
        Bundle bundle = intent.getBundleExtra(EXTRA_BRIDGE_BUNDLE);
        if (bundle == null) {
            return;
        }
        IBinder binder = bundle.getBinder(KEY_BRIDGE_BINDER);
        if (binder != null && binder.pingBinder()) {
            bridgeBinder = binder;
            lastPingUptimeMs = SystemClock.uptimeMillis();
        }
    }

    public static boolean isAvailable() {
        IBinder binder = bridgeBinder;
        if (binder == null) {
            return false;
        }
        long now = SystemClock.uptimeMillis();
        if (lastPingUptimeMs > 0L && (now - lastPingUptimeMs) < BINDER_PING_INTERVAL_MS) {
            return true;
        }
        if (!binder.pingBinder()) {
            bridgeBinder = null;
            lastPingUptimeMs = 0L;
            return false;
        }
        lastPingUptimeMs = now;
        return true;
    }

    public static void setHomeExitListener(@Nullable IBinder listener, boolean enabled) {
        IBinder binder = bridgeBinder;
        if (binder == null) {
            return;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeStrongBinder(listener);
            data.writeInt(enabled ? 1 : 0);
            if (binder.transact(TX_SET_HOME_EXIT_LISTENER, data, reply, 0)) {
                reply.readException();
            }
        } catch (RemoteException e) {
            bridgeBinder = null;
        } catch (Throwable ignored) {
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public static void notifyRecentsLeft() {
        IBinder binder = bridgeBinder;
        if (binder == null) {
            return;
        }
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            binder.transact(TX_NOTIFY_RECENTS_LEFT, data, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException e) {
            bridgeBinder = null;
        } catch (Throwable ignored) {
        } finally {
            data.recycle();
        }
    }

    @Nullable
    public static List<RecentTasks.Task> getRecentTasks(int maxNum, int userId) {
        IBinder binder = bridgeBinder;
        if (binder == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(maxNum);
            data.writeInt(userId);
            if (!binder.transact(TX_GET_RECENT_TASKS, data, reply, 0)) {
                return null;
            }
            reply.readException();
            int count = reply.readInt();
            if (count < 0) {
                return null;
            }
            List<RecentTasks.Task> tasks = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                int taskId = reply.readInt();
                int taskUserId = reply.readInt();
                String packageName = reply.readString();
                String activityName = reply.readString();
                String label = reply.readString();
                long lastActiveTime = reply.readLong();
                boolean hasIcon = reply.readInt() != 0;
                if (packageName != null && !packageName.isEmpty() && activityName != null && !activityName.isEmpty()) {
                    tasks.add(new RecentTasks.Task(taskId, taskUserId, packageName, activityName, label, lastActiveTime, hasIcon));
                }
            }
            return tasks;
        } catch (RemoteException e) {
            bridgeBinder = null;
            return null;
        } catch (Throwable t) {
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public static boolean startTask(int taskId, @Nullable Bundle options) {
        IBinder binder = bridgeBinder;
        if (binder == null || taskId <= 0) {
            return false;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(taskId);
            if (options != null) {
                data.writeInt(1);
                options.writeToParcel(data, 0);
            } else {
                data.writeInt(0);
            }
            if (!binder.transact(TX_START_TASK, data, reply, 0)) {
                return false;
            }
            reply.readException();
            return reply.readInt() != 0;
        } catch (RemoteException e) {
            bridgeBinder = null;
            return false;
        } catch (Throwable t) {
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public static boolean startTaskPopup(int taskId, @Nullable Rect bounds, @Nullable Bundle options) {
        IBinder binder = bridgeBinder;
        if (binder == null || taskId <= 0) {
            return false;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(taskId);
            if (bounds != null) {
                data.writeInt(1);
                bounds.writeToParcel(data, 0);
            } else {
                data.writeInt(0);
            }
            if (options != null) {
                data.writeInt(1);
                options.writeToParcel(data, 0);
            } else {
                data.writeInt(0);
            }
            if (!binder.transact(TX_START_TASK_POPUP, data, reply, 0)) {
                return false;
            }
            reply.readException();
            return reply.readInt() != 0;
        } catch (RemoteException e) {
            bridgeBinder = null;
            return false;
        } catch (Throwable t) {
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public static boolean startTaskSplit(int taskId, @Nullable Bundle options) {
        IBinder binder = bridgeBinder;
        if (binder == null || taskId <= 0) {
            return false;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(taskId);
            if (options != null) {
                data.writeInt(1);
                options.writeToParcel(data, 0);
            } else {
                data.writeInt(0);
            }
            if (!binder.transact(TX_START_TASK_SPLIT, data, reply, 0)) {
                return false;
            }
            reply.readException();
            return reply.readInt() != 0;
        } catch (RemoteException e) {
            bridgeBinder = null;
            return false;
        } catch (Throwable t) {
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public static boolean removeTask(int taskId) {
        IBinder binder = bridgeBinder;
        if (binder == null || taskId <= 0) {
            return false;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(taskId);
            if (!binder.transact(TX_REMOVE_TASK, data, reply, 0)) {
                return false;
            }
            reply.readException();
            return reply.readInt() != 0;
        } catch (RemoteException e) {
            bridgeBinder = null;
            return false;
        } catch (Throwable t) {
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    @Nullable
    public static Bitmap getTaskIcon(int taskId) {
        IBinder binder = bridgeBinder;
        if (binder == null || taskId <= 0) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(taskId);
            if (!binder.transact(TX_GET_TASK_ICON, data, reply, 0)) {
                return null;
            }
            reply.readException();
            if (reply.readInt() != 0) {
                return Bitmap.CREATOR.createFromParcel(reply);
            }
            return null;
        } catch (RemoteException e) {
            bridgeBinder = null;
            return null;
        } catch (Throwable t) {
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    @Nullable
    public static Bitmap getTaskSnapshot(int taskId) {
        return getTaskSnapshot(taskId, 960, false);
    }

    @Nullable
    public static Bitmap getTaskSnapshot(int taskId, int maxDimPx, boolean preferLowRes) {
        IBinder binder = bridgeBinder;
        if (binder == null || taskId <= 0) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(taskId);
            data.writeInt(maxDimPx);
            data.writeInt(preferLowRes ? 1 : 0);
            if (!binder.transact(TX_GET_TASK_SNAPSHOT, data, reply, 0)) {
                return null;
            }
            reply.readException();
            byte[] jpeg = reply.createByteArray();
            if (jpeg == null || jpeg.length == 0) {
                return null;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            if (preferLowRes) {
                opts.inPreferredConfig = Bitmap.Config.RGB_565;
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                opts.inPreferredConfig = Bitmap.Config.HARDWARE;
            } else {
                opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            }
            return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, opts);
        } catch (RemoteException e) {
            bridgeBinder = null;
            return null;
        } catch (Throwable t) {
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    @Nullable
    public static Bitmap getWallpaperBitmap() {
        IBinder binder = bridgeBinder;
        if (binder == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            if (!binder.transact(TX_GET_WALLPAPER_BITMAP, data, reply, 0)) {
                return null;
            }
            reply.readException();
            byte[] jpeg = reply.createByteArray();
            if (jpeg == null || jpeg.length == 0) {
                return null;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, opts);
        } catch (RemoteException e) {
            bridgeBinder = null;
            return null;
        } catch (Throwable t) {
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    @Nullable
    public static Map<String, Long> getProcessMemoryKb() {
        IBinder binder = bridgeBinder;
        if (binder == null) {
            return null;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            if (!binder.transact(TX_GET_PROCESS_MEMORY, data, reply, 0)) {
                return null;
            }
            reply.readException();
            int count = reply.readInt();
            if (count < 0) {
                return null;
            }
            Map<String, Long> result = new HashMap<>(count);
            for (int i = 0; i < count; i++) {
                String pkg = reply.readString();
                long kb = reply.readLong();
                if (pkg != null && !pkg.isEmpty() && kb > 0L) {
                    result.put(pkg, kb);
                }
            }
            return result;
        } catch (RemoteException e) {
            bridgeBinder = null;
            return null;
        } catch (Throwable t) {
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }
}
