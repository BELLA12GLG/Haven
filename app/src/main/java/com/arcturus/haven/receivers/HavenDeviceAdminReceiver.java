package com.arcturus.haven.receivers;

import android.app.admin.DeviceAdminReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PersistableBundle;

import com.arcturus.haven.util.Utility;

public class HavenDeviceAdminReceiver extends DeviceAdminReceiver {
    @Override
    public void onProfileProvisioningComplete(Context context, Intent intent) {
        super.onProfileProvisioningComplete(context, intent);
        // After Oreo, FinalizeActivity handles ACTION_PROVISIONING_SUCCESSFUL directly.
    }

    @Override
    public void onTransferOwnershipComplete(Context context, PersistableBundle bundle) {
        super.onTransferOwnershipComplete(context, bundle);
        Utility.finishWorkProfileTransfer(context);
    }
}
