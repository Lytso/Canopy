// IShelterService.aidl — Lytso Shelter Cross-Profile IPC Contract
package net.typeblog.shelter.services;

import net.typeblog.shelter.services.IAppInstallCallback;
import net.typeblog.shelter.services.IGetAppsCallback;
import net.typeblog.shelter.services.ILoadIconCallback;
import net.typeblog.shelter.services.IStartActivityProxy;
import net.typeblog.shelter.util.ApplicationInfoWrapper;
import net.typeblog.shelter.util.UriForwardProxy;

interface IShelterService {
    void ping();
    void stopShelterService(boolean kill);
    void getApps(IGetAppsCallback callback, boolean showAll);
    void loadIcon(in ApplicationInfoWrapper info, ILoadIconCallback callback);
    void installApp(in ApplicationInfoWrapper app, IAppInstallCallback callback);
    void installApk(in UriForwardProxy uri, IAppInstallCallback callback);
    void installSplitApk(in UriForwardProxy uri, String fileName, IAppInstallCallback callback);
    void uninstallApp(in ApplicationInfoWrapper app, IAppInstallCallback callback);

    // Freeze / Suspend / Batch lifecycle
    void freezeApp(in ApplicationInfoWrapper app);
    void unfreezeApp(in ApplicationInfoWrapper app);
    void suspendApp(String pkgName, boolean suspended);
    void freezePackages(in List<String> packages);
    void unfreezePackages(in List<String> packages);
    void suspendPackages(in List<String> packages, boolean suspended);

    // App protection, ephemeral wipe, and metered data
    void setUninstallBlocked(String pkgName, boolean blocked);
    boolean isUninstallBlocked(String pkgName);
    void setMeteredDataDisabled(String pkgName, boolean disabled);
    List<String> getMeteredDataDisabledPackages();
    void clearAppUserData(String pkgName);

    // Permissions & Managed Configurations
    int getPermissionPolicy();
    void setPermissionPolicy(int policy);
    List<String> getAppRequestedPermissions(String pkgName);
    int getAppPermissionGrantState(String pkgName, String permission);
    boolean setAppPermissionGrantState(String pkgName, String permission, int state);
    String getApplicationRestrictionsJson(String pkgName);
    void setApplicationRestrictionsJson(String pkgName, String json);

    // Special access checks
    boolean hasUsageStatsPermission();
    boolean hasSystemAlertPermission();
    boolean hasAllFileAccessPermission();

    // Cross-profile widgets & interaction
    List<String> getCrossProfileWidgetProviders();
    boolean setCrossProfileWidgetProviderEnabled(String pkgName, boolean enabled);
    void setStartActivityProxy(in IStartActivityProxy proxy);
    List<String> getCrossProfilePackages();
    void setCrossProfilePackages(in List<String> packages);

    // Network, VPN, CA Certs
    String getAlwaysOnVpnPackage();
    boolean isAlwaysOnVpnLockdown();
    boolean setAlwaysOnVpn(String vpnPackage, boolean lockdown, in List<String> allowlist);
    List<String> getInstalledCaCertSummaries();
    boolean installCaCert(in byte[] certBytes);
    boolean uninstallCaCertByIndex(int index);

    // IME & Accessibility Whitelists
    List<String> getPermittedInputMethods();
    boolean setPermittedInputMethods(in List<String> packages);
    List<String> getPermittedAccessibilityServices();
    boolean setPermittedAccessibilityServices(in List<String> packages);

    // Security, Work Challenge, Batch Work Freeze, Customization, Clipboard Bridge & Telemetry
    void applyPoliciesNow();
    boolean syncBooleanPolicy(String key, boolean value);
    boolean syncAllBooleanPolicies(in List<String> keys, in boolean[] values);
    int freezeAllWorkApps();
    int unfreezeAllWorkApps();
    boolean isUsingUnifiedPassword();
    long getMaximumTimeToLock();
    void setMaximumTimeToLock(long timeMs);
    void openWorkPasswordSetup();
    boolean lockWorkProfileNow();
    void deliverClipboardOnce(String text, int clearAfterSeconds);
    void setProfileCustomization(String profileName, String orgName, int colorArgb);
    String getProfileTelemetryJson();
}
