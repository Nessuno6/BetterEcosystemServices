package com.deangelis.bes.plugin.api;

/**
 * Oneway push callbacks from Better Ecosystem Services core to connected plugin processes.
 */
oneway interface IBesCoreCallback {
    void onConnectionStateChanged(String peersJson, String statusJson);
    void onPausedChanged(boolean paused);
    void onUnpaired();
}
