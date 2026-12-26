package com.arcturus.haven.provisioning;

import android.os.Bundle;
import com.arcturus.haven.provisioning.IWorkUidObserver;
import com.arcturus.haven.provisioning.IWorkActionGuard;

interface IWorkProfileProvisioner {
    Bundle provision() = 0;
    boolean forceStopWorkApp(String targetPackage) = 1;
    int backgroundCapabilities() = 2;
    int[] cleanLockedApps(boolean all, in List<String> allow, in List<String> deny, IWorkActionGuard guard) = 3;
    boolean watchBackground(in List<String> packages, IWorkUidObserver observer) = 4;
    boolean applyBackground(String targetPackage, long ticket, boolean cache, IWorkActionGuard guard) = 5;
    void destroy() = 16777114;
}
