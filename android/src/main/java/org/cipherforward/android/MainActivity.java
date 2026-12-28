package org.cipherforward.android;

import android.Manifest;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;

import java.io.IOException;

import org.cipherforward.core.config.Profile;
import org.cipherforward.core.config.Settings;
import org.cipherforward.core.engine.EngineListener;

/** Shows what the app is doing. */
public final class MainActivity extends Screen {
    private App app;
    private Profile profile;

    private final ActivityResultLauncher<String> askNotifications =
        registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> { });
    private final ActivityResultLauncher<Intent> setup =
        registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            if (result.getResultCode() == RESULT_OK) {
                started();
            } else if (!configured()) {
                finish();
            }
        });

    public MainActivity() {
        super(R.layout.activity_main);
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        app = App.of(this);
        try {
            profile = app.profile();
        } catch (IOException e) {
            set(R.id.status, String.valueOf(e.getMessage()));
            return;
        }
        click(R.id.setup, this::openSetup);
        click(R.id.options, () -> startActivity(new Intent(this, OptionsActivity.class)));
        click(R.id.toggle, this::toggle);
        click(R.id.check_now, () -> Schedule.checkNow(this));
        click(R.id.battery, () -> Battery.openSettings(this));
        click(R.id.retry, () -> changeFailures(true));
        click(R.id.forget, () -> changeFailures(false));
        if (saved == null && !configured()) {
            openSetup();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (profile != null) {
            app.observe(this::refresh);
            refresh();
        }
    }

    @Override
    protected void onStop() {
        app.observe(null);
        super.onStop();
    }

    private void openSetup() {
        setup.launch(new Intent(this, SetupActivity.class));
    }

    private boolean configured() {
        try {
            return profile == null || profile.configured();
        } catch (IOException e) {
            return true; // Damaged settings are shown, not silently replaced.
        }
    }

    private void toggle() {
        try {
            boolean on = !profile.enabled();
            profile.setEnabled(on);
            Schedule.apply(this);
            if (on) {
                started();
            }
        } catch (IOException e) {
            dialog(String.valueOf(e.getMessage()));
        }
        refresh();
    }

    private void started() {
        if (Build.VERSION.SDK_INT >= 33) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS);
        }
    }

    private void changeFailures(boolean retry) {
        try {
            if (retry) {
                profile.state().retryFailures();
                if (profile.enabled()) {
                    Schedule.checkNow(this);
                }
            } else {
                profile.state().forgetFailures();
            }
        } catch (IOException e) {
            dialog(String.valueOf(e.getMessage()));
        }
        refresh();
    }

    private void refresh() {
        boolean enabled = false;
        String text;
        int color = R.color.busy;
        try {
            enabled = profile.enabled();
            Settings s = profile.settings();
            set(R.id.route, s.fromAddress.isEmpty() ? ""
                : getString(R.string.route, s.fromAddress, s.destination, s.format));
            if (!enabled) {
                text = getString(R.string.stopped);
            } else if (app.state == EngineListener.State.ERROR || app.state == EngineListener.State.RETRYING) {
                text = app.detail;
                color = app.state == EngineListener.State.ERROR ? R.color.bad : R.color.busy;
            } else {
                text = getString(R.string.watching);
                color = R.color.good;
            }
        } catch (IOException e) {
            text = String.valueOf(e.getMessage());
            color = R.color.bad;
        }
        set(R.id.status, text);
        ((TextView) findViewById(R.id.status)).setTextColor(getColor(color));
        set(R.id.toggle, getString(enabled ? R.string.stop : R.string.b_toggle));
        findViewById(R.id.check_now).setEnabled(enabled);
        findViewById(R.id.battery).setVisibility(Battery.unrestricted(this) ? View.GONE : View.VISIBLE);
        int failed = profile.state().failures().size();
        set(R.id.failures, failed == 0 ? getString(R.string.no_failures)
            : getResources().getQuantityString(R.plurals.failures, failed, failed));
        findViewById(R.id.retry).setVisibility(failed == 0 ? View.GONE : View.VISIBLE);
        findViewById(R.id.forget).setVisibility(failed == 0 ? View.GONE : View.VISIBLE);
        set(R.id.activity, String.join("\n", profile.log().recent()));
    }
}
