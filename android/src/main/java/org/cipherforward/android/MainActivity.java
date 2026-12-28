package org.cipherforward.android;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.tabs.TabLayout;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.config.Profile;
import org.cipherforward.core.config.ProviderPresets;
import org.cipherforward.core.config.Settings;
import org.cipherforward.core.config.Settings.AfterForward;
import org.cipherforward.core.config.Settings.Security;
import org.cipherforward.core.config.Settings.SyncMode;
import org.cipherforward.core.engine.ForwardingEngine;
import org.cipherforward.core.engine.EngineListener;
import org.cipherforward.core.pgp.RecipientKey;

public final class MainActivity extends AppCompatActivity {
    private static final int[] PAGES = {R.id.page_mail, R.id.page_key, R.id.page_options, R.id.page_activity};

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private App app;
    private Profile profile;
    private RecipientKey key;
    private String keyText = "";
    private boolean enabled;
    /** Result of the last button press; replaced by the engine's next change. */
    private String message;
    private boolean messageBad;

    private final ActivityResultLauncher<String> openFile =
        registerForActivityResult(new ActivityResultContracts.GetContent(), this::importFile);
    private final ActivityResultLauncher<String> askNotifications =
        registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> { });

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.activity_main);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root), (v, windowInsets) -> {
            Insets i = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime()
                | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(i.left, i.top, i.right, i.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
        app = App.of(this);
        try {
            profile = app.profile();
            enabled = profile.enabled();
            load(saved == null);
        } catch (IOException e) {
            show(String.valueOf(e.getMessage()), true);
            if (profile == null) {
                return;
            }
        }
        if (saved != null) {
            keyText = saved.getString("key", "");
            try {
                key = keyText.isEmpty() ? null : RecipientKey.parse(keyText);
            } catch (ForwardException e) {
                key = null;
            }
        }
        showKey();

        TabLayout tabs = findViewById(R.id.tabs);
        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                for (int i = 0; i < PAGES.length; i++) {
                    findViewById(PAGES[i]).setVisibility(i == tab.getPosition() ? View.VISIBLE : View.GONE);
                }
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {
            }

            @Override
            public void onTabReselected(TabLayout.Tab tab) {
            }
        });
        if (saved != null) {
            tabs.selectTab(tabs.getTabAt(saved.getInt("tab")));
        }
        findViewById(R.id.email).setOnFocusChangeListener((v, focused) -> {
            if (!focused) {
                applyPreset();
            }
        });
        click(R.id.save, () -> {
            if (save()) {
                if (enabled) {
                    apply();
                }
                show(getString(R.string.saved), false);
            }
        });
        click(R.id.toggle, this::toggle);
        click(R.id.check_now, () -> Schedule.checkNow(this));
        click(R.id.test, () -> run(ForwardingEngine::testConnections, R.string.test_ok));
        click(R.id.send_test, () -> run(ForwardingEngine::sendTestMessage, R.string.sent_ok));
        click(R.id.paste, this::pasteKey);
        click(R.id.import_file, () -> openFile.launch("*/*"));
        click(R.id.battery, this::openBatterySettings);
        click(R.id.retry, () -> {
            changeFailures(true);
            if (enabled) {
                Schedule.checkNow(this);
            }
        });
        click(R.id.forget, () -> changeFailures(false));
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("key", keyText);
        out.putInt("tab", ((TabLayout) findViewById(R.id.tabs)).getSelectedTabPosition());
    }

    @Override
    protected void onStart() {
        super.onStart();
        app.observe(() -> {
            message = null;
            refresh();
        });
        refresh();
    }

    @Override
    protected void onStop() {
        app.observe(null);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }

    private void click(int id, Runnable r) {
        findViewById(id).setOnClickListener(v -> r.run());
    }

    // ---- Form

    private EditText edit(int id) {
        return findViewById(id);
    }

    private String text(int id) {
        return edit(id).getText().toString().trim();
    }

    private int number(int id) {
        try {
            return Integer.parseInt(text(id));
        } catch (NumberFormatException e) {
            return 0; // rejected by Settings.problems()
        }
    }

    private boolean checked(int id) {
        return ((CompoundButton) findViewById(id)).isChecked();
    }

    private void check(int id, boolean on) {
        ((CompoundButton) findViewById(id)).setChecked(on);
    }

    private void load(boolean fresh) throws IOException {
        if (!fresh) {
            return; // Android restores the fields itself, including unsaved edits.
        }
        Settings s = profile.settings();
        edit(R.id.email).setText(s.fromAddress);
        showServers(s);
        edit(R.id.imap_user).setText(s.imapUser);
        edit(R.id.imap_folder).setText(s.imapFolder);
        edit(R.id.smtp_user).setText(s.smtpUser);
        edit(R.id.destination).setText(s.destination);
        check(R.id.require_pq, s.requirePostQuantum);
        ((RadioGroup) findViewById(R.id.sync_mode))
            .check(s.syncMode == SyncMode.INSTANT ? R.id.sync_instant : R.id.sync_periodic);
        edit(R.id.subject).setText(s.outerSubject);
        check(R.id.attach, s.attachOriginal);
        edit(R.id.max_mb).setText(String.valueOf(s.maxMessageMb));
        ((RadioGroup) findViewById(R.id.after)).check(s.afterForward == AfterForward.MOVE ? R.id.after_move
            : s.afterForward == AfterForward.MARK_READ ? R.id.after_read : R.id.after_nothing);
        edit(R.id.move_folder).setText(s.moveFolder);
        try {
            key = profile.key();
            keyText = key == null ? "" : key.armored();
        } catch (ForwardException e) {
            show(e.getMessage(), true);
        }
        edit(R.id.password).setText(profile.loadSecret("imap"));
        edit(R.id.smtp_password).setText(profile.loadSecret("smtp"));
    }

    private void showServers(Settings s) {
        edit(R.id.imap_host).setText(s.imapHost);
        edit(R.id.imap_port).setText(String.valueOf(s.imapPort));
        check(R.id.imap_starttls, s.imapSecurity == Security.STARTTLS);
        edit(R.id.smtp_host).setText(s.smtpHost);
        edit(R.id.smtp_port).setText(String.valueOf(s.smtpPort));
        check(R.id.smtp_starttls, s.smtpSecurity == Security.STARTTLS);
    }

    private void applyPreset() {
        String address = text(R.id.email);
        if (!address.contains("@")) {
            return;
        }
        if (text(R.id.imap_user).isEmpty()) {
            edit(R.id.imap_user).setText(address);
        }
        if (text(R.id.imap_host).isEmpty()) {
            Settings s = new Settings();
            String advice = ProviderPresets.apply(address, s);
            if (!s.imapHost.isEmpty()) {
                showServers(s);
            }
            ((TextView) findViewById(R.id.advice)).setText(advice == null ? "" : advice);
        }
    }

    private boolean save() {
        applyPreset();
        try {
            Settings s = profile.settings();
            s.fromAddress = text(R.id.email);
            s.imapHost = text(R.id.imap_host);
            s.imapPort = number(R.id.imap_port);
            s.imapSecurity = checked(R.id.imap_starttls) ? Security.STARTTLS : Security.TLS;
            s.imapUser = text(R.id.imap_user);
            s.imapFolder = text(R.id.imap_folder);
            s.smtpHost = text(R.id.smtp_host);
            s.smtpPort = number(R.id.smtp_port);
            s.smtpSecurity = checked(R.id.smtp_starttls) ? Security.STARTTLS : Security.TLS;
            s.smtpUser = text(R.id.smtp_user);
            s.destination = text(R.id.destination);
            s.requirePostQuantum = checked(R.id.require_pq);
            s.syncMode = checked(R.id.sync_instant) ? SyncMode.INSTANT : SyncMode.PERIODIC;
            s.outerSubject = text(R.id.subject);
            s.attachOriginal = checked(R.id.attach);
            s.maxMessageMb = number(R.id.max_mb);
            s.afterForward = checked(R.id.after_move) ? AfterForward.MOVE
                : checked(R.id.after_read) ? AfterForward.MARK_READ : AfterForward.NOTHING;
            s.moveFolder = text(R.id.move_folder);
            String password = edit(R.id.password).getText().toString();
            List<String> problems = s.problems();
            if (password.isEmpty()) {
                problems.add(0, "Enter the mailbox password.");
            }
            if (key == null) {
                problems.add("Import the recipient's public key.");
            }
            if (!problems.isEmpty()) {
                dialog(String.join("\n", problems));
                return false;
            }
            key.checkUsable(s.requirePostQuantum);
            profile.saveSettings(s);
            profile.saveCredentials(password, edit(R.id.smtp_password).getText().toString());
            profile.saveKey(key);
            return true;
        } catch (IOException | ForwardException e) {
            dialog(String.valueOf(e.getMessage()));
            return false;
        }
    }

    // ---- Key

    private void pasteKey() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setMaxLines(8);
        input.setHint("-----BEGIN PGP PUBLIC KEY BLOCK-----");
        new MaterialAlertDialogBuilder(this)
            .setTitle(R.string.paste_title)
            .setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, (d, w) -> {
                try {
                    confirmKey(RecipientKey.parse(input.getText().toString()));
                } catch (ForwardException e) {
                    dialog(e.getMessage());
                }
            })
            .show();
    }

    private void importFile(Uri uri) {
        if (uri == null) {
            return;
        }
        worker.execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                for (int n = in == null ? -1 : in.read(buf); n >= 0; n = in.read(buf)) {
                    out.write(buf, 0, n);
                    if (out.size() > 5_000_000) {
                        throw new IOException("This file is too large to be a public key.");
                    }
                }
                RecipientKey candidate = RecipientKey.parse(out.toByteArray());
                runOnUiThread(() -> confirmKey(candidate));
            } catch (IOException | ForwardException | SecurityException e) {
                runOnUiThread(() -> dialog(String.valueOf(e.getMessage())));
            }
        });
    }

    /** Encrypting to the wrong key hands all mail to someone else, so the fingerprint is always shown. */
    private void confirmKey(RecipientKey candidate) {
        if (isFinishing()) {
            return;
        }
        try {
            candidate.checkUsable(false);
            String armored = candidate.armored();
            new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.use_key)
                .setMessage(candidate.describe() + "\n\n" + getString(R.string.compare))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    key = candidate;
                    keyText = armored;
                    showKey();
                })
                .show();
        } catch (ForwardException e) {
            dialog(e.getMessage());
        }
    }

    private void showKey() {
        ((TextView) findViewById(R.id.key_info)).setText(key == null ? getString(R.string.no_key) : key.describe());
    }

    // ---- Actions

    private void toggle() {
        try {
            if (enabled) {
                enabled = false;
                profile.setEnabled(false);
            } else {
                if (!save()) {
                    return;
                }
                enabled = true;
                profile.setEnabled(true);
                if (Build.VERSION.SDK_INT >= 33) {
                    askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS);
                }
            }
            message = null;
            apply();
        } catch (IOException e) {
            dialog(String.valueOf(e.getMessage()));
        }
        refresh();
    }

    private void apply() {
        try {
            Schedule.apply(this);
        } catch (IOException e) {
            dialog(String.valueOf(e.getMessage()));
        }
    }

    private interface Job {
        void run(ForwardingEngine e) throws ForwardException;
    }

    private void run(Job job, int success) {
        if (!save()) {
            return;
        }
        show(getString(R.string.testing), false);
        worker.execute(() -> {
            Thread.currentThread().setContextClassLoader(App.class.getClassLoader());
            String error = null;
            try {
                job.run(profile.engine(app));
            } catch (IOException | ForwardException e) {
                error = String.valueOf(e.getMessage());
            }
            String problem = error;
            runOnUiThread(() -> show(problem == null ? getString(success) : problem, problem != null));
        });
    }

    private void changeFailures(boolean retry) {
        try {
            if (retry) {
                profile.state().retryFailures();
            } else {
                profile.state().forgetFailures();
            }
        } catch (IOException e) {
            dialog(String.valueOf(e.getMessage()));
        }
        refresh();
    }

    private void openBatterySettings() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        } catch (ActivityNotFoundException e) {
            startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS));
        }
    }

    // ---- Status

    private void show(String text, boolean bad) {
        message = text;
        messageBad = bad;
        refresh();
    }

    private void refresh() {
        TextView status = findViewById(R.id.status);
        EngineListener.State s = app.state;
        String text = message;
        int color = messageBad ? R.color.bad : R.color.good;
        if (text == null) {
            if (!enabled) {
                text = getString(R.string.stopped);
                color = R.color.busy;
            } else if (s == EngineListener.State.ERROR || s == EngineListener.State.RETRYING) {
                text = app.detail;
                color = s == EngineListener.State.ERROR ? R.color.bad : R.color.busy;
            } else {
                text = getString(R.string.watching);
                color = R.color.good;
            }
        }
        status.setText(text);
        status.setTextColor(getColor(color));
        ((Button) findViewById(R.id.toggle)).setText(enabled ? R.string.stop : R.string.start);
        findViewById(R.id.check_now).setEnabled(enabled);
        boolean exempt = getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
        findViewById(R.id.battery).setVisibility(exempt ? View.GONE : View.VISIBLE);
        if (profile == null) {
            return;
        }
        int failed = profile.state().failures().size();
        ((TextView) findViewById(R.id.failures)).setText(failed == 0 ? getString(R.string.no_failures)
            : getResources().getQuantityString(R.plurals.failures, failed, failed));
        findViewById(R.id.retry).setVisibility(failed == 0 ? View.GONE : View.VISIBLE);
        findViewById(R.id.forget).setVisibility(failed == 0 ? View.GONE : View.VISIBLE);
        ((TextView) findViewById(R.id.activity)).setText(String.join("\n", profile.log().recent()));
    }

    private void dialog(String text) {
        if (!isFinishing()) {
            new MaterialAlertDialogBuilder(this).setMessage(text).setPositiveButton(android.R.string.ok, null).show();
        }
    }
}
