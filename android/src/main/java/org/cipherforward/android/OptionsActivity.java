package org.cipherforward.android;

import android.os.Bundle;
import android.widget.CompoundButton;
import android.widget.RadioGroup;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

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
    private static final int[] AFTER = {R.id.after_nothing, R.id.after_read, R.id.after_move, R.id.after_trash,
        R.id.after_delete};

    public OptionsActivity() {
        super(R.layout.activity_options);
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        click(R.id.battery, () -> Battery.openSettings(this));
        click(R.id.cancel, this::finish);
        click(R.id.save, this::save);
        ((CompoundButton) findViewById(R.id.keep_subject)).setOnCheckedChangeListener((b, on) -> showChoices());
        ((CompoundButton) findViewById(R.id.show_sender)).setOnCheckedChangeListener((b, on) -> showChoices());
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

    @Override
    protected void onRestoreInstanceState(Bundle saved) {
        super.onRestoreInstanceState(saved);
        showChoices();
    }

    private void showChoices() {
        boolean keep = checked(R.id.keep_subject);
        findViewById(R.id.subject).setEnabled(!keep);
        set(R.id.subject_note, getString(keep ? R.string.subject_note_kept : R.string.subject_note));
        set(R.id.sender_note, getString(checked(R.id.show_sender) ? R.string.sender_note_shown : R.string.sender_note));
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
        check(R.id.keep_subject, s.keepSubject);
        check(R.id.show_sender, s.showSender);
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
            s.keepSubject = checked(R.id.keep_subject);
            s.showSender = checked(R.id.show_sender);
            s.maxMessageMb = number(R.id.max_mb);
            s.attachOriginal = checked(R.id.attach);
            s.requirePostQuantum = checked(R.id.require_pq);
            s.format = MailFormat.values()[chosen(FORMATS)];
            AfterForward before = s.afterForward;
            s.afterForward = AfterForward.values()[chosen(AFTER)];
            s.moveFolder = text(R.id.move_folder);
            List<String> problems = s.problems();
            problems.addAll(App.of(this).profiles().problems(profile, s));
            if (!problems.isEmpty()) {
                dialog(String.join("\n", problems));
                return;
            }
            profile.key().checkUsable(s.requirePostQuantum);
            if (s.afterForward == AfterForward.DELETE && before != AfterForward.DELETE) {
                new MaterialAlertDialogBuilder(this).setMessage(R.string.delete_question)
                    .setNegativeButton(R.string.b_cancel, null)
                    .setPositiveButton(R.string.b_delete_originals, (d, w) -> store(profile, s)).show();
            } else {
                store(profile, s);
            }
        } catch (IOException | ForwardException e) {
            dialog(String.valueOf(e.getMessage()));
        }
    }

    private void store(Profile profile, Settings s) {
        try {
            profile.saveSettings(s);
            App.of(this).setSyncMode(s.syncMode);
            Schedule.apply(this, profile.id());
            finish();
        } catch (IOException e) {
            dialog(String.valueOf(e.getMessage()));
        }
    }
}
