package coachless.ui;

import coachless.data.Profiles;

import javax.swing.*;
import java.awt.*;
import java.util.List;

// The "Profiles" button: a dropdown to pick which game profiles the stats use.
// The dropdown stays open while you tick boxes; click anywhere else to close it.
final class ProfilePicker extends JButton {
    private final JPanel content = new JPanel(new BorderLayout(0, 10));
    private final JPopupMenu popup = new JPopupMenu();

    ProfilePicker() {
        content.setOpaque(false);
        content.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        popup.add(content);
        addActionListener(e -> {
            fill();
            popup.show(this, 0, getHeight() + 2);
        });
        Profiles.addListener(() -> {
            updateText();
            // later, so a clicked box isn't removed while its click is still being handled
            SwingUtilities.invokeLater(() -> {
                if (!popup.isVisible()) return;
                fill();
                popup.pack();
            });
        });
        updateText();
    }

    private void updateText() {
        List<Profiles.Profile> active = Profiles.active();
        String what = switch (Profiles.mode()) {
            case ALL -> "All";
            case CURRENT -> active.isEmpty() ? "Current" : "Current (" + active.get(0).label() + ")";
            case SELECTED -> active.isEmpty() ? "None" : active.size() <= 2 ? Profiles.describe()
                    : active.size() + " selected";
        };
        setText("Profiles: " + what + " ▼");
        setToolTipText(active.isEmpty() ? "Choose which profiles your stats come from"
                : "Your stats come from: " + Profiles.describe());
    }

    private void fill() {
        content.removeAll();

        JPanel modes = new JPanel(new GridLayout(1, 2, 8, 0));
        modes.setOpaque(false);
        modes.add(modeButton("All profiles", Profiles.Mode.ALL, "Every profile that has data"));
        modes.add(modeButton("Current profile", Profiles.Mode.CURRENT, "The profile the game saved most recently"));
        content.add(modes, BorderLayout.NORTH);

        JPanel normal = column(), modded = column();
        for (Profiles.Profile p : Profiles.all()) (p.modded() ? modded : normal).add(box(p));
        JPanel boxes = new JPanel(new GridLayout(1, 2, 16, 0));
        boxes.setOpaque(false);
        boxes.add(normal);
        boxes.add(modded);
        content.add(Profiles.all().isEmpty() ? new JLabel("No Slay the Spire 2 profiles found.") : boxes,
                BorderLayout.CENTER);

        content.revalidate();
        content.repaint();
    }

    // Clicking the mode that's already on goes back to the ticked profiles.
    private static JToggleButton modeButton(String text, Profiles.Mode mode, String tip) {
        JToggleButton b = new JToggleButton(text, Profiles.mode() == mode);
        b.setToolTipText(tip);
        b.addActionListener(e -> Profiles.setMode(b.isSelected() ? mode : Profiles.Mode.SELECTED));
        return b;
    }

    private static JCheckBox box(Profiles.Profile p) {
        JCheckBox b = new JCheckBox(p.label() + (p.hasData() ? "" : " (no data yet)"), Profiles.active().contains(p));
        b.setOpaque(false);
        b.setEnabled(p.hasData());
        b.addActionListener(e -> Profiles.setChosen(p, b.isSelected()));
        return b;
    }

    private static JPanel column() {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        return p;
    }
}
