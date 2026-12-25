package com.arcturus.haven.ui;

import android.app.Activity;
import android.os.Bundle;

import com.arcturus.haven.util.AuthenticationUtility;
import com.arcturus.haven.util.Utility;

/** A result-only entry point that can return to a caller in the parent profile. */
public class WorkProfileProbeActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (DummyActivity.TRY_START_SERVICE.equals(getIntent().getAction())
                && Utility.isHavenManagedProfile(this)
                && AuthenticationUtility.checkIntent(getIntent())) {
            setResult(RESULT_OK);
        }
        finish();
    }
}
