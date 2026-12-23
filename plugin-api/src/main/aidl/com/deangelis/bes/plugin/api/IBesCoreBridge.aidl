package com.deangelis.bes.plugin.api;

import com.deangelis.bes.plugin.api.IBesCoreCallback;

/**
 * Binder IPC bridge exposed by the Better Ecosystem Services core app to signature-verified plugins.
 */
interface IBesCoreBridge {
    int getApiVersion();
    String getDeviceId();
    String getDeviceName();
    boolean isPaired();
    boolean isPaused();
    String getConnectedSummary();
    String getStatusJson();
    String getPeersJson();
    String getPeerAddressesJson(String peerId);
    String getPairingSecret();

    boolean sendMessage(String jsonPayload);
    boolean sendMessageToPeer(String peerId, String jsonPayload);
    boolean sendMessageToPeers(in List<String> peerIds, String jsonPayload);
    boolean sendMessageToPcs(String jsonPayload);
    void wakeAndStart();

    void setDirectStreamSession(String pluginId, String peerId, boolean active);
    void setWifiDirectLend(String pluginId, boolean lent);
    void notifyDevicesProviderChanged();

    void registerCallback(String pluginId, IBesCoreCallback callback);
    void unregisterCallback(String pluginId, IBesCoreCallback callback);

    String callPlugin(String targetPluginId, String method, String argsJson);
    String exportLegacyPluginPrefs(String pluginId);
    void openCoreRoute(String route);
}
