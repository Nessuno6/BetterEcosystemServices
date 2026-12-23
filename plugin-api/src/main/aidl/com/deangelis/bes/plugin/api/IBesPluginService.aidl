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
    String getHomeSubtitle();
    List<String> getHandledMessageTypes();
    String getSearchEntriesJson();

    void onCoreMessage(String senderId, String senderName, String via, String jsonPayload);
    void onPeerHello(String peerId, String peerName, boolean isPc);
    void onPeerRemoved(String peerId);
    void onPeerEnabledChanged(String peerId, boolean enabled);
    void onCoreStarted();
    void onCoreStopped();
    void onUnpaired();

    String handlePluginCall(String callerPackage, String method, String argsJson);
}
