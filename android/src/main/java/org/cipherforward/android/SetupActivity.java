package org.cipherforward.android;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.config.Profile;
import org.cipherforward.core.config.Profiles;
import org.cipherforward.core.config.ProviderPresets;
import org.cipherforward.core.config.Settings;
import org.cipherforward.core.config.Settings.Security;
import org.cipherforward.core.config.Settings.SyncMode;
import org.cipherforward.core.mail.Credentials;
import org.cipherforward.core.mail.ImapMailSource;
import org.cipherforward.core.mail.SmtpMailSender;
import org.cipherforward.core.mime.MailFormat;
import org.cipherforward.core.mime.PgpMimeBuilder;
import org.cipherforward.core.pgp.RecipientKey;
import org.cipherforward.core.pgp.RecipientKey.Owner;

/**
 * Setup, one question per page: which mailbox, where to, which test message the recipient can read, and start.
 * Nothing is stored before the last page, so forwarding with the previous setup goes on until then.
 */
public final class SetupActivity extends Screen {
    static final String MAILBOX_ID = "mailbox";
    private static final int MAILBOX = 0;
    private static final int DESTINATION = 1;
    private static final int FORMATS = 2;
    private static final int START = 3;
    private static final int[] PAGES =
        {R.id.page_mailbox, R.id.page_destination, R.id.page_formats, R.id.page_start};
    private static final int[] READABLE = {R.id.read_a, R.id.read_b, R.id.read_c};

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Profiles profiles;
    private Profile profile;
    private RecipientKey key;
    private int page;
    /** Destination and key that test messages were sent to, and that the ticks belong to. */
    private String sentTarget = "";
    private String tickedTarget = "";

    private final ActivityResultLauncher<String> openFile =
        registerForActivityResult(new ActivityResultContracts.GetContent(), this::importFile);

    public SetupActivity() {
        super(R.layout.activity_setup);
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Settings stored;
        try {
            profiles = App.of(this).profiles();
            // Also continues a new mailbox if Android ended the app during its setup.
            profile = profiles.open(getIntent().getStringExtra(MAILBOX_ID));
            stored = profiles.startingSettings(profile);
        } catch (IOException e) {
            finish();
            return;
        }
        if (saved == null) {
            key = storedKey();
            prefill(stored);
        } else {
            // The user leaves for the mail app to read the test messages, and Android may end this one meanwhile.
            sentTarget = saved.getString("sent", "");
            tickedTarget = saved.getString("ticked", "");
            page = saved.getInt("page");
            try {
                String text = saved.getString("key", "");
                key = text.isEmpty() ? null : RecipientKey.parse(text);
            } catch (ForwardException e) {
                page = Math.min(page, DESTINATION);
            }
        }
        findViewById(R.id.email).setOnFocusChangeListener((v, focused) -> {
            if (!focused) {
                fillServers();
            }
        });
        findViewById(R.id.destination).setOnFocusChangeListener((v, focused) -> {
            if (!focused) {
                showKey();
            }
        });
        click(R.id.special, this::showSpecial);
        click(R.id.import_file, () -> openFile.launch("*/*"));
        click(R.id.paste, this::pasteKey);
        click(R.id.send, this::sendTests);
        for (int id : READABLE) {
            click(id, () -> check(R.id.read_none, false));
        }
        click(R.id.read_none, () -> {
            for (int id : READABLE) {
                check(id, false);
            }
        });
        click(R.id.next, this::advance);
        click(R.id.back, this::goBack);
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                goBack();
            }
        });
    }

    /** After Android has restored the fields, which the pages depend on. */
    @Override
    protected void onPostCreate(Bundle saved) {
        super.onPostCreate(saved);
        if (profile != null) {
            showSpecial();
            showKey();
            show(page);
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("page", page);
        out.putString("sent", sentTarget);
        out.putString("ticked", tickedTarget);
        try {
            out.putString("key", key == null ? "" : key.armored());
        } catch (ForwardException e) {
            // Then the key has to be chosen again.
        }
    }

    @Override
    protected void onDestroy() {
        worker.shutdown();
        if (isFinishing() && profile != null) {
            try {
                profiles.discard(profile); // does nothing if the setup was completed
            } catch (IOException e) {
                // Deleted at the next start instead.
            }
        }
        super.onDestroy();
    }

    private RecipientKey storedKey() {
        try {
            return profiles.startingKey(profile);
        } catch (IOException | ForwardException e) {
            return null; // The user chooses it again.
        }
    }

    // ---- Moving between pages

    private void show(int target) {
        page = target;
        for (int i = 0; i < PAGES.length; i++) {
            findViewById(PAGES[i]).setVisibility(i == page ? View.VISIBLE : View.GONE);
        }
        set(R.id.next, getString(page == START ? R.string.start_forwarding : R.string.b_next));
        if (page == FORMATS) {
            showTicks();
        } else if (page == START) {
            Settings s = read();
            set(R.id.summary, getString(R.string.summary, s.fromAddress, s.destination, best(), key.describe()));
        }
        working(null);
    }

    private void goBack() {
        if (page == MAILBOX) {
            finish();
        } else if (findViewById(R.id.back).isEnabled()) {
            show(page - 1);
        }
    }

    private void advance() {
        switch (page) {
            case MAILBOX: checkMailbox(); break;
            case DESTINATION: checkDestination(); break;
            case FORMATS: checkFormats(); break;
            default: start();
        }
    }

    private void status(String text, int color) {
        TextView status = findViewById(R.id.status);
        status.setText(text);
        status.setTextColor(getColor(color));
        status.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /** Blocks the buttons while something runs; null means nothing does. */
    private void working(String what) {
        for (int id : new int[] {R.id.next, R.id.back, R.id.send}) {
            findViewById(id).setEnabled(what == null);
        }
        status(what == null ? "" : what, R.color.busy);
    }

    private interface Job {
        void run() throws IOException, ForwardException;
    }

    private void run(int what, Job job, Runnable whenDone) {
        working(getString(what));
        worker.execute(() -> {
            // The mail library finds its parts through this class loader.
            Thread.currentThread().setContextClassLoader(App.class.getClassLoader());
            String problem = null;
            try {
                job.run();
            } catch (IOException | ForwardException | RuntimeException e) {
                problem = String.valueOf(e.getMessage());
            }
            String p = problem;
            runOnUiThread(() -> {
                if (isDestroyed()) {
                    return;
                }
                working(null);
                if (p == null) {
                    whenDone.run();
                } else {
                    dialog(p);
                }
            });
        });
    }

    // ---- The form

    private void prefill(Settings s) {
        set(R.id.email, s.fromAddress);
        showServers(s);
        set(R.id.imap_user, s.imapUser.equals(s.fromAddress) ? "" : s.imapUser);
        set(R.id.smtp_user, s.smtpUser);
        set(R.id.destination, s.destination);
        ((RadioGroup) findViewById(R.id.sync_mode))
            .check(s.syncMode == SyncMode.INSTANT ? R.id.sync_instant : R.id.sync_periodic);
        try {
            set(R.id.password, profile.loadSecret("imap"));
            set(R.id.smtp_password, profile.loadSecret("smtp"));
        } catch (IOException e) {
            // Then the user enters them again.
        }
        check(R.id.special, !text(R.id.imap_user).isEmpty() || !s.smtpUser.isEmpty()
            || !raw(R.id.smtp_password).isEmpty());
    }

    private void showServers(Settings s) {
        set(R.id.imap_host, s.imapHost);
        set(R.id.imap_port, String.valueOf(s.imapPort));
        check(R.id.imap_starttls, s.imapSecurity == Security.STARTTLS);
        set(R.id.smtp_host, s.smtpHost);
        set(R.id.smtp_port, String.valueOf(s.smtpPort));
        check(R.id.smtp_starttls, s.smtpSecurity == Security.STARTTLS);
    }

    private void showSpecial() {
        findViewById(R.id.special_fields).setVisibility(checked(R.id.special) ? View.VISIBLE : View.GONE);
    }

    private void fillServers() {
        String address = text(R.id.email);
        Settings s = new Settings();
        String hint = address.contains("@") ? ProviderPresets.apply(address, s) : null;
        set(R.id.advice, hint == null ? "" : hint);
        if (!s.imapHost.isEmpty() && text(R.id.imap_host).isEmpty()) {
            showServers(s);
        }
    }

    /** The stored settings with everything from the form. Fields that are hidden do not count. */
    private Settings read() {
        Settings s;
        try {
            s = profiles.startingSettings(profile);
        } catch (IOException e) {
            s = new Settings();
        }
        boolean special = checked(R.id.special);
        s.fromAddress = text(R.id.email);
        s.imapHost = text(R.id.imap_host);
        s.imapPort = number(R.id.imap_port);
        s.imapSecurity = checked(R.id.imap_starttls) ? Security.STARTTLS : Security.TLS;
        s.imapUser = special && !text(R.id.imap_user).isEmpty() ? text(R.id.imap_user) : s.fromAddress;
        s.smtpHost = text(R.id.smtp_host);
        s.smtpPort = number(R.id.smtp_port);
        s.smtpSecurity = checked(R.id.smtp_starttls) ? Security.STARTTLS : Security.TLS;
        s.smtpUser = special ? text(R.id.smtp_user) : "";
        s.destination = text(R.id.destination);
        s.syncMode = checked(R.id.sync_instant) ? SyncMode.INSTANT : SyncMode.PERIODIC;
        return s;
    }

    private String smtpSecret() {
        return checked(R.id.special) ? raw(R.id.smtp_password) : "";
    }

    private Credentials credentials() {
        return new Credentials(raw(R.id.password), smtpSecret());
    }

    // ---- 1. Mailbox

    private void checkMailbox() {
        fillServers();
        if (!text(R.id.email).contains("@") || raw(R.id.password).isEmpty()) {
            dialog(getString(R.string.need_login));
            return;
        }
        Settings s = read();
        // Only the mailbox is complete at this point.
        s.destination = "someone@example.org";
        List<String> problems = s.problems();
        problems.addAll(profiles.problems(profile, s));
        if (!problems.isEmpty()) {
            dialog(String.join("\n", problems));
            return;
        }
        Credentials c = credentials();
        run(R.string.checking, () -> {
            try (ImapMailSource in = new ImapMailSource(s, c); SmtpMailSender out = new SmtpMailSender(s, c)) {
                in.connect();
                out.connect();
            }
        }, () -> show(DESTINATION));
    }

    // ---- 2. Destination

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
                    use(RecipientKey.parse(input.getText().toString()));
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
                runOnUiThread(() -> use(candidate));
            } catch (IOException | ForwardException | SecurityException e) {
                runOnUiThread(() -> dialog(String.valueOf(e.getMessage())));
            }
        });
    }

    private void use(RecipientKey candidate) {
        try {
            candidate.checkUsable(false);
            key = candidate;
            showKey();
        } catch (ForwardException e) {
            dialog(e.getMessage());
        }
    }

    private void showKey() {
        set(R.id.key_info, key == null ? getString(R.string.no_key) : key.describe());
        String to = text(R.id.destination);
        boolean other = key != null && !to.isEmpty() && key.ownerIs(to) == Owner.OTHER_ADDRESS;
        set(R.id.key_warning, other ? getString(R.string.wrong_key, String.join(", ", key.userIds()), to) : "");
        findViewById(R.id.key_warning).setVisibility(other ? View.VISIBLE : View.GONE);
    }

    private void checkDestination() {
        showKey();
        Settings s = read();
        List<String> problems = s.problems();
        problems.addAll(profiles.problems(profile, s));
        if (key == null) {
            problems.add(getString(R.string.need_key));
        }
        if (!problems.isEmpty()) {
            dialog(String.join("\n", problems));
            return;
        }
        try {
            key.checkUsable(s.requirePostQuantum);
        } catch (ForwardException e) {
            dialog(e.getMessage());
            return;
        }
        if (key.ownerIs(s.destination) == Owner.OTHER_ADDRESS) {
            new MaterialAlertDialogBuilder(this)
                .setMessage(getString(R.string.wrong_key_ask, s.destination))
                .setPositiveButton(R.string.another_key, null)
                .setNegativeButton(R.string.use_anyway, (d, w) -> show(FORMATS))
                .show();
        } else {
            show(FORMATS);
        }
    }

    // ---- 3. Formats

    private String target() {
        return key == null ? "" : key.fingerprint() + " " + text(R.id.destination);
    }

    /** Answers for another key or address do not count any more. */
    private void showTicks() {
        if (!target().equals(tickedTarget)) {
            tickedTarget = target();
            check(R.id.read_none, false);
            MailFormat stored = profiles.knownFormat(key, text(R.id.destination));
            for (int i = 0; i < READABLE.length; i++) {
                check(READABLE[i], MailFormat.values()[i] == stored);
            }
        }
    }

    private void sendTests() {
        Settings s = read();
        Credentials c = credentials();
        String target = target();
        run(R.string.sending, () -> {
            PgpMimeBuilder builder = new PgpMimeBuilder(s, key, profile.state().installId());
            try (SmtpMailSender out = new SmtpMailSender(s, c)) {
                for (MailFormat f : MailFormat.values()) {
                    out.send(builder.formatTest(f));
                }
            }
        }, () -> {
            sentTarget = target;
            status(getString(R.string.sent, s.destination), R.color.good);
        });
    }

    /** The preferred one of the readable formats, or null. */
    private MailFormat best() {
        for (int i = 0; i < READABLE.length; i++) {
            if (checked(READABLE[i])) {
                return MailFormat.values()[i];
            }
        }
        return null;
    }

    private void checkFormats() {
        if (!target().equals(sentTarget) && profiles.knownFormat(key, text(R.id.destination)) == null) {
            dialog(getString(R.string.need_send));
        } else if (checked(R.id.read_none)) {
            new MaterialAlertDialogBuilder(this)
                .setMessage(R.string.none_readable)
                .setPositiveButton(R.string.another_key, (d, w) -> show(DESTINATION))
                .setNegativeButton(R.string.close, null)
                .show();
        } else if (best() == null) {
            dialog(getString(R.string.need_tick));
        } else {
            show(START);
        }
    }

    // ---- 4. Start

    private void start() {
        Settings s = read();
        s.format = best();
        try {
            // A check that starts while this is half stored must not use a mixture of old and new.
            profile.setEnabled(false);
            profile.saveCredentials(raw(R.id.password), smtpSecret());
            profile.saveKey(key);
            profile.saveSettings(s);
            profile.setEnabled(true);
            App.of(this).setSyncMode(s.syncMode);
            Schedule.apply(this, profile.id());
        } catch (IOException | ForwardException e) {
            dialog(String.valueOf(e.getMessage()));
            return;
        }
        setResult(RESULT_OK, new Intent().putExtra(MAILBOX_ID, profile.id()));
        finish();
    }
}
