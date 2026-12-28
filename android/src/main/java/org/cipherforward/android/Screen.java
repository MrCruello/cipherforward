package org.cipherforward.android;

import android.os.Bundle;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.LayoutRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** What all screens have in common: room for the system bars, and short ways to reach the fields. */
abstract class Screen extends AppCompatActivity {
    private final int layout;

    Screen(@LayoutRes int layout) {
        this.layout = layout;
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(layout);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root), (v, windowInsets) -> {
            Insets i = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime()
                | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(i.left, i.top, i.right, i.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
    }

    final void click(int id, Runnable r) {
        findViewById(id).setOnClickListener(v -> r.run());
    }

    final void set(int id, String text) {
        ((TextView) findViewById(id)).setText(text);
    }

    /** The exact content, for passwords. */
    final String raw(int id) {
        return ((EditText) findViewById(id)).getText().toString();
    }

    final String text(int id) {
        return raw(id).trim();
    }

    final int number(int id) {
        try {
            return Integer.parseInt(text(id));
        } catch (NumberFormatException e) {
            return 0; // rejected by Settings.problems()
        }
    }

    final boolean checked(int id) {
        return ((CompoundButton) findViewById(id)).isChecked();
    }

    final void check(int id, boolean on) {
        ((CompoundButton) findViewById(id)).setChecked(on);
    }

    final void dialog(String text) {
        if (!isFinishing()) {
            new MaterialAlertDialogBuilder(this).setMessage(text).setPositiveButton(android.R.string.ok, null).show();
        }
    }
}
