package com.arcturus.haven.provisioning;

oneway interface IWorkUidObserver {
    void onReady();
    void onState(String packageName, long ticket);
    void onClosed();
}
