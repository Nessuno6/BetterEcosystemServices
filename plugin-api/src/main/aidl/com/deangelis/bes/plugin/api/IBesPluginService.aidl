package com.deangelis.bes.plugin.api;

/**
 * Binder IPC interface implemented by each Better Ecosystem Services plugin APK.
 */
interface IBesPluginService {
    String getPluginId();
    int getPluginVersionCode();
    String getPluginVersionName();
    boolean hasRequiredPermissions();
    String getStatusSummary();
    void onCoreMessage(String peerId, String jsonPayload);
}
