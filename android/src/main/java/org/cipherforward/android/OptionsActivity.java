package org.cipherforward.android;

import android.os.Bundle;
import android.widget.RadioGroup;

import java.io.IOException;
import java.util.List;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.config.Profile;
import org.cipherforward.core.config.Settings;
import org.cipherforward.core.config.Settings.AfterForward;
import org.cipherforward.core.config.Settings.SyncMode;
import org.cipherforward.core.mime.MailFormat;

/** Everything that has a sensible default. */
public final class OptionsActivity extends Screen {
    private static final int[] FORMATS = {R.id.format_a, R.id.format_b, R.id.format_c};
    private static final int[] AFTER = {R.id.after_nothing, R.id.after_read, R.id.after_move};

    public OptionsActivity() {
        super(R.layout.activity_options);
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        click(R.id.battery, () -> Battery.openSettings(this));
        click(R.id.cancel, this::finish);
        click(R.id.save, this::save);
        try {
            Profile profile = profile();
            if (profile == null) {
                finish(); // removed meanwhile
                return;
            }
            set(R.id.title, getString(R.string.options_for, profile.name()));
            if (saved == null) {
                load(profile.settings());
            }
        } catch (IOException e) {
            dialog(String.valueOf(e.getMessage()));
        }
    }

    private Profile profile() throws IOException {
        return App.of(this).profiles().find(getIntent().getStringExtra(SetupActivity.MAILBOX_ID));
    }

    private void choose(int group, int button) {
        ((RadioGroup) findViewById(group)).check(button);
    }

    private int chosen(int[] buttons) {
        for (int i = 0; i < buttons.length; i++) {
            if (checked(buttons[i])) {
                return i;
            }
        }
        return 0;
    }

    private void load(Settings s) {
        choose(R.id.sync_mode, s.syncMode == SyncMode.INSTANT ? R.id.sync_instant : R.id.sync_periodic);
        set(R.id.imap_folder, s.imapFolder);
        set(R.id.subject, s.outerSubject);
        set(R.id.max_mb, String.valueOf(s.maxMessageMb));
        check(R.id.attach, s.attachOriginal);
        check(R.id.require_pq, s.requirePostQuantum);
        choose(R.id.format, FORMATS[s.format.ordinal()]);
        choose(R.id.after, AFTER[s.afterForward.ordinal()]);
        set(R.id.move_folder, s.moveFolder);
    }

    private void save() {
        try {
            Profile profile = profile();
            if (profile == null) {
                finish();
                return;
            }
            Settings s = profile.settings();
            s.syncMode = checked(R.id.sync_instant) ? SyncMode.INSTANT : SyncMode.PERIODIC;
            s.imapFolder = text(R.id.imap_folder);
            s.outerSubject = text(R.id.subject);
            s.maxMessageMb = number(R.id.max_mb);
            s.attachOriginal = checked(R.id.attach);
            s.requirePostQuantum = checked(R.id.require_pq);
            s.format = MailFormat.values()[chosen(FORMATS)];
            s.afterForward = AfterForward.values()[chosen(AFTER)];
            s.moveFolder = text(R.id.move_folder);
            List<String> problems = s.problems();
            problems.addAll(App.of(this).profiles().problems(profile, s));
            if (!problems.isEmpty()) {
                dialog(String.join("\n", problems));
                return;
            }
            profile.key().checkUsable(s.requirePostQuantum);
            profile.saveSettings(s);
            App.of(this).setSyncMode(s.syncMode);
            Schedule.apply(this, profile.id());
            finish();
        } catch (IOException | ForwardException e) {
            dialog(String.valueOf(e.getMessage()));
        }
    }
}
