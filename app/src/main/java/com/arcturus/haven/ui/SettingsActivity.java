package com.arcturus.haven.ui;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import androidx.activity.EdgeToEdge;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.arcturus.haven.R;
import com.arcturus.haven.services.IHavenService;

public class SettingsActivity extends AppCompatActivity {
    private static final String SHOW_POLICIES = "show_work_profile_policies";

    static Intent createIntent(Context context, IHavenService work, boolean showPolicies) {
        Intent intent = new Intent(context, SettingsActivity.class).putExtra(SHOW_POLICIES, showPolicies);
        if (work != null && work.asBinder().isBinderAlive()) {
            Bundle extras = new Bundle();
            extras.putBinder("profile_service", work.asBinder());
            intent.putExtra("extras", extras);
        }
        return intent;
    }

    @Nullable
    static IHavenService workService(Intent intent) {
        Bundle extras = intent.getBundleExtra("extras");
        return IHavenService.Stub.asInterface(extras == null ? null : extras.getBinder("profile_service"));
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        setSupportActionBar(findViewById(R.id.settings_toolbar));
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        boolean showPolicies = getIntent().getBooleanExtra(SHOW_POLICIES, false);
        setTitle(showPolicies ? R.string.work_policy_title : R.string.settings);
        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction()
                    .replace(R.id.settings_fragment_container,
                            showPolicies ? new WorkProfilePoliciesFragment() : new SettingsFragment())
                    .commitNow();
        }
    }

    @Override
    public boolean onSupportNavigateUp() {
        finish();
        return true;
    }
}
