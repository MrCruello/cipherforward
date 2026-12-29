package org.cipherforward.android;

import android.Manifest;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.config.Profile;
import org.cipherforward.core.config.Profiles;
import org.cipherforward.core.config.Settings;

/** Shows all mailboxes and what happens to them. */
public final class MainActivity extends Screen {
    private App app;
    private Profiles profiles;
    /** The mailboxes that the rows on the screen belong to. */
    private List<String> shown = new ArrayList<>();

    private final ActivityResultLauncher<String> askNotifications =
        registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> { });
    private final ActivityResultLauncher<Intent> setup =
        registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            if (result.getResultCode() == RESULT_OK) {
                started();
                if (result.getData() != null) {
                    offerKey(result.getData().getStringExtra(SetupActivity.MAILBOX_ID));
                }
            } else if (profiles != null && profiles.list().isEmpty()) {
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
            profiles = app.profiles();
        } catch (IOException e) {
            set(R.id.status, String.valueOf(e.getMessage()));
            return;
        }
        click(R.id.add, this::addMailbox);
        click(R.id.toggle, this::toggleAll);
        click(R.id.check_now, () -> Schedule.checkNow(this));
        click(R.id.battery, () -> Battery.openSettings(this));
        click(R.id.retry, () -> changeFailures(true));
        click(R.id.forget, () -> changeFailures(false));
        if (saved == null && profiles.list().isEmpty()) {
            addMailbox();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (profiles != null) {
            app.observe(this::refresh);
            refresh();
            Schedule.resume(this);
        }
    }

    @Override
    protected void onStop() {
        app.observe(null);
        super.onStop();
    }

    private interface Action {
        void run() throws IOException, ForwardException;
    }

    /** Shows the problem if there is one, and the new state. */
    private void act(Action a) {
        try {
            a.run();
        } catch (IOException | ForwardException e) {
            dialog(String.valueOf(e.getMessage()));
        }
        refresh();
    }

    // ---- One mailbox

    private void addMailbox() {
        act(() -> openSetup(profiles.create().id()));
    }

    private void openSetup(String id) {
        setup.launch(new Intent(this, SetupActivity.class).putExtra(SetupActivity.MAILBOX_ID, id));
    }

    private void manage(String id) {
        Profile p = profiles.find(id);
        if (p == null) {
            return;
        }
        boolean on = enabled(p);
        String[] actions = {getString(R.string.b_setup), getString(R.string.b_options),
            getString(on ? R.string.stop : R.string.start_forwarding), getString(R.string.b_remove)};
        new MaterialAlertDialogBuilder(this)
            .setTitle(p.name())
            .setItems(actions, (d, which) -> {
                switch (which) {
                    case 0: openSetup(id); break;
                    case 1:
                        startActivity(new Intent(this, OptionsActivity.class).putExtra(SetupActivity.MAILBOX_ID, id));
                        break;
                    case 2:
                        act(() -> {
                            p.setEnabled(!on);
                            Schedule.apply(this, id);
                        });
                        if (!on) {
                            started();
                        }
                        break;
                    default: askRemove(p);
                }
            })
            .show();
    }

    private void askRemove(Profile p) {
        new MaterialAlertDialogBuilder(this)
            .setMessage(getString(R.string.remove_ask, p.name()))
            .setPositiveButton(R.string.b_remove, (d, w) -> act(() -> app.remove(p)))
            .setNegativeButton(R.string.b_cancel, null)
            .show();
    }

    /** Replacing a key usually concerns every mailbox that forwards to the same address. */
    private void offerKey(String id) {
        Profile changed = profiles == null ? null : profiles.find(id);
        List<Profile> others = changed == null ? new ArrayList<>() : profiles.withOldKey(changed);
        if (others.isEmpty()) {
            return;
        }
        StringBuilder names = new StringBuilder();
        others.forEach(o -> names.append('\n').append(o.name()));
        new MaterialAlertDialogBuilder(this)
            .setMessage(getString(R.string.key_offer, names))
            .setPositiveButton(R.string.use_new_key, (d, w) -> act(() -> {
                for (Profile o : others) {
                    profiles.copyKey(changed, o);
                    if (o.enabled()) {
                        Schedule.apply(this, o.id());
                    }
                }
            }))
            .setNegativeButton(R.string.keep_keys, null)
            .show();
    }

    // ---- All mailboxes

    private static boolean enabled(Profile p) {
        try {
            return p.enabled();
        } catch (IOException e) {
            return false; // Its row shows the problem.
        }
    }

    private void toggleAll() {
        boolean on = profiles.list().stream().noneMatch(MainActivity::enabled);
        act(() -> {
            for (Profile p : profiles.list()) {
                p.setEnabled(on);
            }
            Schedule.apply(this, null);
        });
        if (on) {
            started();
        }
    }

    private void started() {
        if (Build.VERSION.SDK_INT >= 33) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS);
        }
    }

    private void changeFailures(boolean retry) {
        act(() -> {
            for (Profile p : profiles.list()) {
                if (retry) {
                    p.state().retryFailures();
                } else {
                    p.state().forgetFailures();
                }
            }
            if (retry && profiles.list().stream().anyMatch(MainActivity::enabled)) {
                Schedule.checkNow(this);
            }
        });
    }

    // ---- What is displayed

    /** Text and color of one mailbox's state. */
    private static final class Shown {
        String text;
        int color;
        int importance;

        Shown(String text, int color, int importance) {
            this.text = text;
            this.color = color;
            this.importance = importance;
        }
    }

    private Shown state(Profile p) {
        try {
            if (!p.enabled()) {
                return new Shown(getString(R.string.stopped), R.color.busy, 0);
            }
            p.settings();
        } catch (IOException e) {
            return new Shown(String.valueOf(e.getMessage()), R.color.bad, 3);
        }
        Mailbox m = app.mailbox(p.id());
        switch (m.state) {
            case ERROR: return new Shown(m.detail, R.color.bad, 3);
            case RETRYING: return new Shown(m.detail, R.color.busy, 2);
            default: return new Shown(getString(R.string.watching), R.color.good, 1);
        }
    }

    private void refresh() {
        List<Profile> all = profiles.list();
        boolean several = all.size() > 1;
        List<String> ids = new ArrayList<>();
        all.forEach(p -> ids.add(p.id()));
        LinearLayout rows = findViewById(R.id.mailboxes);
        if (!ids.equals(shown)) {
            shown = ids;
            rows.removeAllViews();
            for (String id : ids) {
                View row = getLayoutInflater().inflate(R.layout.row_mailbox, rows, false);
                row.findViewById(R.id.manage).setOnClickListener(v -> manage(id));
                rows.addView(row);
            }
        }
        Shown worst = new Shown(getString(all.isEmpty() ? R.string.no_mailbox : R.string.stopped), R.color.busy, 0);
        int on = 0;
        int failed = 0;
        for (int i = 0; i < all.size(); i++) {
            Profile p = all.get(i);
            Shown s = state(p);
            on += enabled(p) ? 1 : 0;
            failed += p.state().failures().size();
            showRow(rows.getChildAt(i), p, s, several);
            if (s.importance > worst.importance) {
                worst = s.importance > 1 && several
                    ? new Shown(p.name() + ": " + s.text, s.color, s.importance) : s;
            }
        }
        if (several && worst.importance == 1) {
            worst.text = on == all.size() ? getResources().getQuantityString(R.plurals.watching_several, on, on)
                : getString(R.string.watching_some, on, all.size());
        }
        set(R.id.status, worst.text);
        ((TextView) findViewById(R.id.status)).setTextColor(getColor(worst.color));
        set(R.id.toggle, getString(on > 0 ? several ? R.string.stop_all : R.string.stop
            : several ? R.string.start_all : R.string.b_toggle));
        findViewById(R.id.toggle).setEnabled(!all.isEmpty());
        findViewById(R.id.check_now).setEnabled(on > 0);
        findViewById(R.id.battery).setVisibility(Battery.unrestricted(this) ? View.GONE : View.VISIBLE);
        set(R.id.failures, failed == 0 ? getString(R.string.no_failures)
            : getResources().getQuantityString(R.plurals.failures, failed, failed));
        findViewById(R.id.retry).setVisibility(failed == 0 ? View.GONE : View.VISIBLE);
        findViewById(R.id.forget).setVisibility(failed == 0 ? View.GONE : View.VISIBLE);
        set(R.id.activity, String.join("\n", profiles.activity()));
    }

    private void showRow(View row, Profile p, Shown s, boolean several) {
        ((TextView) row.findViewById(R.id.name)).setText(p.name());
        String route = "";
        try {
            Settings settings = p.settings();
            route = getString(R.string.route, settings.destination, settings.format);
        } catch (IOException e) {
            // The state shows the problem.
        }
        ((TextView) row.findViewById(R.id.route)).setText(route);
        TextView state = row.findViewById(R.id.state);
        state.setText(s.text);
        state.setTextColor(getColor(s.color));
        // With only one mailbox, the title above says the same.
        state.setVisibility(several ? View.VISIBLE : View.GONE);
        row.findViewById(R.id.manage).setContentDescription(getString(R.string.manage_one, p.name()));
    }
}
