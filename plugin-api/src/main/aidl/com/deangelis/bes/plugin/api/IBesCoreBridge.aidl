package com.deangelis.bes.plugin.api;

/**
 * Binder IPC bridge exposed by the Better Ecosystem Services core app to signature-verified plugins.
 */
interface IBesCoreBridge {
    int getApiVersion();
    boolean isPaired();
    boolean isPaused();
    String getConnectedSummary();
    String getPeersJson();
    boolean sendMessageToPeer(String peerId, String jsonPayload);
}
