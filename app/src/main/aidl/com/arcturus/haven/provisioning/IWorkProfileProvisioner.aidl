package com.arcturus.haven.provisioning;

import android.os.Bundle;

interface IWorkProfileProvisioner {
    Bundle provision() = 0;
    boolean forceStopWorkApp(String targetPackage) = 1;
    void destroy() = 16777114;
}
