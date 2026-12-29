package org.cipherforward.desktop;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;

/** Building blocks shared by the windows. */
final class Ui {
    static final Color GOOD = new Color(0x1b7f3b);
    static final Color BUSY = new Color(0x8a5a00);
    static final Color BAD = new Color(0xb3261e);

    private Ui() {
    }

    /** Rows of a label and a field, or of one wide component. */
    static final class Form extends JPanel {
        private int row;

        Form() {
            super(new GridBagLayout());
            setBorder(BorderFactory.createEmptyBorder(18, 20, 18, 20));
        }

        Form title(String text) {
            return bold(text, 5, 0);
        }

        Form heading(String text) {
            return bold(text, 1, row == 0 ? 0 : 14);
        }

        private Form bold(String text, int larger, int gapAbove) {
            JLabel l = new JLabel(text);
            l.setFont(l.getFont().deriveFont(Font.BOLD, l.getFont().getSize2D() + larger));
            return wide(l, gapAbove);
        }

        Form row(String label, JComponent field) {
            return row(label, field, field);
        }

        /** @param labelled the part of the field that the label describes to screen readers */
        Form row(String label, JComponent field, JComponent labelled) {
            JLabel l = new JLabel(label);
            l.setLabelFor(labelled);
            // Fractional display scaling can make text slightly wider than measured.
            l.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 6));
            GridBagConstraints c = new GridBagConstraints();
            c.gridy = row++;
            c.anchor = GridBagConstraints.LINE_START;
            c.insets = new Insets(4, 0, 4, 14);
            add(l, c);
            c.gridx = 1;
            c.weightx = 1;
            c.fill = GridBagConstraints.HORIZONTAL;
            c.insets = new Insets(4, 0, 4, 0);
            add(field, c);
            return this;
        }

        Form wide(JComponent field, int gapAbove) {
            GridBagConstraints c = new GridBagConstraints();
            c.gridy = row++;
            c.gridwidth = 2;
            c.weightx = 1;
            c.fill = GridBagConstraints.HORIZONTAL;
            c.insets = new Insets(gapAbove, 0, 4, 0);
            add(field, c);
            return this;
        }

        /** Keeps the rows at the top and scrolls them if the window is small. */
        JComponent scrolling() {
            JPanel top = new JPanel(new BorderLayout());
            top.add(this, BorderLayout.NORTH);
            JScrollPane s = new JScrollPane(top);
            s.setBorder(null);
            s.getVerticalScrollBar().setUnitIncrement(16);
            return s;
        }
    }

    static JPanel line(Component... parts) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        for (Component c : parts) {
            if (p.getComponentCount() > 0) {
                p.add(Box.createHorizontalStrut(8));
            }
            p.add(c);
        }
        return p;
    }

    /** The bar with buttons at the bottom of a window. */
    static JPanel footer(JComponent left, Component... buttons) {
        JPanel p = new JPanel(new BorderLayout(12, 0));
        p.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(0xd0d0d0)),
            BorderFactory.createEmptyBorder(10, 20, 10, 20)));
        p.add(left, BorderLayout.CENTER);
        p.add(line(buttons), BorderLayout.EAST);
        return p;
    }

    /** A label that wraps. */
    static JLabel text(String s) {
        JLabel l = new JLabel();
        text(l, s);
        return l;
    }

    static void text(JLabel l, String s) {
        String escaped = s.replace("&", "&amp;").replace("<", "&lt;").replace("\n", "<br>");
        l.setText("<html><body style='width:480px'>" + escaped + "</body></html>");
    }

    static JTextArea readOnly(int rows, String name) {
        JTextArea a = new JTextArea(rows, 50);
        a.setEditable(false);
        a.setLineWrap(true);
        a.setWrapStyleWord(true);
        a.setMargin(new Insets(8, 8, 8, 8));
        name(a, name);
        return a;
    }

    static void name(JComponent c, String name) {
        c.getAccessibleContext().setAccessibleName(name);
    }

    static void warn(Component parent, String message) {
        JOptionPane.showMessageDialog(parent, wrapped(message), "CipherForward", JOptionPane.WARNING_MESSAGE);
    }

    /** Asks between two actions; closing the dialog counts as the first, harmless one. */
    static boolean second(Component parent, String message, String first, String second) {
        Object[] options = {first, second};
        return JOptionPane.showOptionDialog(parent, wrapped(message), "CipherForward", JOptionPane.DEFAULT_OPTION,
            JOptionPane.WARNING_MESSAGE, null, options, first) == 1;
    }

    private static JTextArea wrapped(String message) {
        JTextArea text = new JTextArea(message);
        text.setEditable(false);
        text.setOpaque(false);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setColumns(44);
        // With its final width it knows how many lines it needs; otherwise the window would be too low.
        text.setSize(text.getPreferredSize().width, Short.MAX_VALUE);
        return text;
    }
}
