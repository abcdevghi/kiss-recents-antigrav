package fr.neamar.kiss.dataprovider;

import android.content.Intent;
import android.content.pm.LauncherApps;
import android.os.Build;

import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.List;

import fr.neamar.kiss.broadcast.PackageAddedRemovedHandler;
import fr.neamar.kiss.loader.LoadAppPojos;
import fr.neamar.kiss.pojo.AppPojo;
import fr.neamar.kiss.utils.UserHandle;

public class AppProvider extends Provider<AppPojo> {

    @Override
    public void onCreate() {
        if (isRestrictedMode()) {
            super.onCreate();
            return;
        }

        final LauncherApps launcher = ContextCompat.getSystemService(this, LauncherApps.class);
        assert launcher != null;

        launcher.registerCallback(new LauncherAppsCallback() {
            @Override
            public void onPackageAdded(String packageName, android.os.UserHandle user) {
                handleEvent(Intent.ACTION_PACKAGE_ADDED, new String[]{packageName}, user, false);
            }

            @Override
            public void onPackageChanged(String packageName, android.os.UserHandle user) {
                handleEvent(Intent.ACTION_PACKAGE_CHANGED, new String[]{packageName}, user, true);
            }

            @Override
            public void onPackageRemoved(String packageName, android.os.UserHandle user) {
                handleEvent(Intent.ACTION_PACKAGE_REMOVED, new String[]{packageName}, user, false);
            }

            @Override
            public void onPackagesAvailable(String[] packageNames, android.os.UserHandle user, boolean replacing) {
                handleEvent(Intent.ACTION_EXTERNAL_APPLICATIONS_AVAILABLE, packageNames, user, replacing);
            }

            @Override
            public void onPackagesSuspended(String[] packageNames, android.os.UserHandle user) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    handleEvent(Intent.ACTION_PACKAGES_SUSPENDED, packageNames, user, false);
                }
            }

            @Override
            public void onPackagesUnsuspended(String[] packageNames, android.os.UserHandle user) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    handleEvent(Intent.ACTION_PACKAGES_UNSUSPENDED, packageNames, user, false);
                }
            }

            @Override
            public void onPackagesUnavailable(String[] packageNames, android.os.UserHandle user, boolean replacing) {
                handleEvent(Intent.ACTION_EXTERNAL_APPLICATIONS_UNAVAILABLE, packageNames, user, replacing);
            }

            private void handleEvent(String action, String[] packageNames, android.os.UserHandle user, boolean replacing) {
                PackageAddedRemovedHandler.handleEvent(AppProvider.this,
                        action,
                        packageNames, new UserHandle(AppProvider.this, user), replacing
                );
            }
        });

        super.onCreate();
    }

    @Override
    public void reload() {
        super.reload();
        this.initialize(new LoadAppPojos(this));
    }

    public List<AppPojo> getAllApps() {
        List<AppPojo> pojos = getPojos();
        List<AppPojo> records = new ArrayList<>(pojos.size());

        for (AppPojo pojo : pojos) {
            pojo.relevance = 0;
            records.add(pojo);
        }
        return records;
    }
}
