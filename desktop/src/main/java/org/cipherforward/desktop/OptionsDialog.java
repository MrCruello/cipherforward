package org.cipherforward.desktop;

import java.awt.BorderLayout;
import java.io.IOException;
import java.util.List;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;

import org.cipherforward.core.ForwardException;
import org.cipherforward.core.config.Profile;
import org.cipherforward.core.config.Profiles;
import org.cipherforward.core.config.Settings;
import org.cipherforward.core.config.Settings.AfterForward;
import org.cipherforward.core.mime.MailFormat;

/** Everything that has a sensible default. */
final class OptionsDialog {
    private static final String SUBJECT_HIDDEN = "The real subject is only visible after decryption.";
    private static final String SUBJECT_SHOWN = "Both mail providers can read the subject.";
    private static final String SENDER_HIDDEN = "The real sender is only visible after decryption.";
    private static final String SENDER_SHOWN = "<html>Both mail providers can read who wrote to you. A reply goes to that "
        + "person,<br>who then sees your destination address. It is normally not encrypted.</html>";

    private static final String DELETE_QUESTION = "Delete every original permanently after it was forwarded?\n\n"
        + "The encrypted copy is then the only one. If it gets lost on the way, or if you lose your private key, the "
        + "message is gone.\n\nTo keep the originals complete, also tick \"Attach the original\".";

    private final Profiles profiles;
    private final Profile profile;
    private final JDialog dialog;
    private final Settings settings;
    private final AfterForward before;
    private boolean saved;

    private final JTextField folder = new JTextField(28);
    private final JTextField subject = new JTextField(28);
    private final JCheckBox keepSubject = new JCheckBox("Keep the original subject (not encrypted)");
    private final JLabel subjectNote = new JLabel(SUBJECT_HIDDEN);
    private final JCheckBox showSender = new JCheckBox("Show the original sender (not encrypted)");
    private final JLabel senderNote = new JLabel(SENDER_HIDDEN);
    private final JComboBox<MailFormat> format = new JComboBox<>(MailFormat.values());
    private final JCheckBox attach = new JCheckBox("Attach the original as an unmodified .eml file");
    private final JCheckBox requirePq = new JCheckBox("Refuse to send unless the key is post-quantum");
    private final JSpinner maxMb = new JSpinner(new SpinnerNumberModel(25, 1, 100, 1));
    private final JComboBox<String> after = new JComboBox<>(
        new String[] {"Leave it untouched", "Mark it as read", "Move it to a folder", "Move it to the trash",
            "Delete it permanently"});
    private final JTextField moveFolder = new JTextField(28);
    private final JCheckBox autoStart = new JCheckBox("Start with Windows (all mailboxes)");

    private OptionsDialog(JFrame parent, Profiles profiles, Profile profile) throws IOException {
        this.profiles = profiles;
        this.profile = profile;
        this.settings = profile.settings();
        this.before = settings.afterForward;
        this.dialog = new JDialog(parent, "Options for " + profile.name(), true);
        folder.setText(settings.imapFolder);
        subject.setText(settings.outerSubject);
        keepSubject.addItemListener(e -> showChoices());
        showSender.addItemListener(e -> showChoices());
        keepSubject.setSelected(settings.keepSubject);
        showSender.setSelected(settings.showSender);
        format.setSelectedItem(settings.format);
        attach.setSelected(settings.attachOriginal);
        requirePq.setSelected(settings.requirePostQuantum);
        maxMb.setValue(settings.maxMessageMb);
        after.addActionListener(e -> moveFolder.setEnabled(after.getSelectedIndex() == AfterForward.MOVE.ordinal()));
        after.setSelectedIndex(settings.afterForward.ordinal());
        moveFolder.setText(settings.moveFolder);

        Ui.Form f = new Ui.Form()
            .row("Folder to watch", folder)
            .heading("Forwarded message")
            .row("Visible subject", subject)
            .wide(keepSubject, 0)
            .wide(subjectNote, 0)
            .wide(showSender, 0)
            .wide(senderNote, 0)
            .row("Format", Ui.line(format, new JLabel("Use \"Change setup\" to find a readable one.")), format)
            .row("Largest message (MB)", Ui.line(maxMb), maxMb)
            .wide(attach, 0)
            .wide(requirePq, 0)
            .heading("Original message, after forwarding")
            .row("Action", after)
            .row("Folder", moveFolder);
        if (AutoStart.available()) {
            autoStart.setSelected(AutoStart.enabled());
            f.wide(autoStart, 14);
        }
        JButton cancel = new JButton("Cancel");
        cancel.addActionListener(e -> dialog.dispose());
        JButton save = new JButton("Save");
        save.addActionListener(e -> save());
        dialog.add(f, BorderLayout.CENTER);
        dialog.add(Ui.footer(new JLabel(), cancel, save), BorderLayout.SOUTH);
        dialog.getRootPane().setDefaultButton(save);
        dialog.pack();
        dialog.setLocationRelativeTo(parent);
    }

    /** Returns whether the options were changed and stored. */
    static boolean edit(JFrame parent, Profiles profiles, Profile profile) throws IOException {
        OptionsDialog d = new OptionsDialog(parent, profiles, profile);
        d.dialog.setVisible(true);
        return d.saved;
    }

    private void showChoices() {
        subject.setEnabled(!keepSubject.isSelected());
        subjectNote.setText(keepSubject.isSelected() ? SUBJECT_SHOWN : SUBJECT_HIDDEN);
        senderNote.setText(showSender.isSelected() ? SENDER_SHOWN : SENDER_HIDDEN);
        if (dialog.isShowing()) {
            dialog.pack(); // the notes differ in length
        }
    }

    private void save() {
        settings.imapFolder = folder.getText().trim();
        settings.outerSubject = subject.getText().trim();
        settings.keepSubject = keepSubject.isSelected();
        settings.showSender = showSender.isSelected();
        settings.format = (MailFormat) format.getSelectedItem();
        settings.attachOriginal = attach.isSelected();
        settings.requirePostQuantum = requirePq.isSelected();
        settings.maxMessageMb = (Integer) maxMb.getValue();
        settings.afterForward = AfterForward.values()[after.getSelectedIndex()];
        settings.moveFolder = moveFolder.getText().trim();
        List<String> problems = settings.problems();
        problems.addAll(profiles.problems(profile, settings));
        if (!problems.isEmpty()) {
            Ui.warn(dialog, String.join("\n", problems));
            return;
        }
        try {
            profile.key().checkUsable(settings.requirePostQuantum);
            if (settings.afterForward == AfterForward.DELETE && before != AfterForward.DELETE
                && !Ui.second(dialog, DELETE_QUESTION, "Cancel", "Delete originals")) {
                return;
            }
            profile.saveSettings(settings);
        } catch (IOException | ForwardException e) {
            Ui.warn(dialog, e.getMessage());
            return;
        }
        if (AutoStart.available() && autoStart.isSelected() != AutoStart.enabled()) {
            AutoStart.set(autoStart.isSelected());
        }
        saved = true;
        dialog.dispose();
    }
}
