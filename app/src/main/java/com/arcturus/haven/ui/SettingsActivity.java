package com.arcturus.haven.ui;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;
import android.view.View;

import androidx.activity.EdgeToEdge;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;

import com.arcturus.haven.R;
import com.arcturus.haven.launcher.bridge.HavenProfileSession;
import com.arcturus.haven.services.IHavenService;

public class SettingsActivity extends AppCompatActivity {
    private static final String SHOW_POLICIES = "show_work_profile_policies";

    private static final String LAUNCHER_SESSION = "launcher_profile_session";
    private boolean openingPage;
    private final String launcherConsumer = "haven-settings-" + java.util.UUID.randomUUID();

    public static Intent fromLauncher(Context context, IHavenService work) {
        return createIntent(context, work, false).putExtra(LAUNCHER_SESSION, true);
    }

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
        IBinder binder = extras == null ? null : extras.getBinder("profile_service");
        return binder != null && binder.isBinderAlive() ? IHavenService.Stub.asInterface(binder) : null;
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        if (getIntent().getBooleanExtra(LAUNCHER_SESSION, false)) {
            HavenProfileSession.INSTANCE.retain(launcherConsumer);
        }
        setContentView(R.layout.activity_settings);
        View root = findViewById(R.id.settings_root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
        setSupportActionBar(findViewById(R.id.settings_toolbar));
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        boolean showPolicies = getIntent().getBooleanExtra(SHOW_POLICIES, false);
        getSupportFragmentManager().addOnBackStackChangedListener(this::updateTitle);
        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction()
                    .replace(R.id.settings_fragment_container,
                            showPolicies ? new WorkProfilePoliciesFragment() : new SettingsFragment())
                    .commitNow();
        }
        updateTitle();
    }

    private void updateTitle() {
        openingPage = false;
        Fragment page = getSupportFragmentManager().findFragmentById(R.id.settings_fragment_container);
        if (page instanceof FreezeGroupsFragment) setTitle(R.string.freeze_groups);
        else if (page instanceof WorkBackgroundFragment) setTitle(R.string.work_background);
        else if (page instanceof WorkProfilePoliciesFragment) setTitle(R.string.work_policy_title);
        else if (page instanceof WorkAppPicker) setTitle(((WorkAppPicker) page).getPageTitle());
        else setTitle(R.string.settings_work_profile_title);
    }

    void openPage(Fragment fragment) {
        if (openingPage || getSupportFragmentManager().isStateSaved()) return;
        openingPage = true;
        getSupportFragmentManager().beginTransaction()
                .setReorderingAllowed(true)
                .replace(R.id.settings_fragment_container, fragment)
                .addToBackStack(null)
                .commit();
    }

    @Override
    protected void onDestroy() {
        if (getIntent().getBooleanExtra(LAUNCHER_SESSION, false)) {
            HavenProfileSession.INSTANCE.release(launcherConsumer);
        }
        super.onDestroy();
    }

    @Override
    public boolean onSupportNavigateUp() {
        if (getSupportFragmentManager().getBackStackEntryCount() == 0) finish();
        else getSupportFragmentManager().popBackStack();
        return true;
    }
}
