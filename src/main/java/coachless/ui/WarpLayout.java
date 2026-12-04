package coachless.ui;

import javax.swing.*;
import java.awt.*;

// A FlowLayout that wraps onto new rows when the panel is narrower
final class WrapLayout extends FlowLayout {
    private static final int DEFAULT_WIDTH = 400;

    private int lastWidth = -1;   // the width at the last layout

    WrapLayout(int align, int hgap, int vgap) { super(align, hgap, vgap); }

    // A new panel's height is worked out before it has its real width, so it can end up too short for its rows.
    // Once the width is known, ask for the right height. Only when the width changed, so this can't go on forever.
    @Override public void layoutContainer(Container target) {
        super.layoutContainer(target);
        if (target.getWidth() == lastWidth) return;
        lastWidth = target.getWidth();
        if (target.getHeight() < preferredLayoutSize(target).height) SwingUtilities.invokeLater(target::revalidate);
    }

    @Override public Dimension preferredLayoutSize(Container target) { return size(target, true); }

    @Override public Dimension minimumLayoutSize(Container target) {
        Dimension d = size(target, false);
        d.width -= getHgap() + 1;
        return d;
    }

    private Dimension size(Container target, boolean preferred) {
        synchronized (target.getTreeLock()) {
            Container c = target;
            while (c.getWidth() == 0 && c.getParent() != null) c = c.getParent();
            int width = c.getWidth() == 0 ? DEFAULT_WIDTH : c.getWidth();

            Insets in = target.getInsets();
            int hgap = getHgap(), vgap = getVgap();
            int maxRow = width - in.left - in.right - hgap * 2;

            Dimension out = new Dimension(0, 0);
            int rowW = 0, rowH = 0;
            for (Component comp : target.getComponents()) {
                if (!comp.isVisible()) continue;
                Dimension d = preferred ? comp.getPreferredSize() : comp.getMinimumSize();
                if (rowW > 0 && rowW + hgap + d.width > maxRow) {
                    addRow(out, rowW, rowH);
                    rowW = 0;
                    rowH = 0;
                }
                if (rowW > 0) rowW += hgap;
                rowW += d.width;
                rowH = Math.max(rowH, d.height);
            }
            addRow(out, rowW, rowH);

            out.width += in.left + in.right + hgap * 2;
            out.height += in.top + in.bottom + vgap * 2;
            if (SwingUtilities.getAncestorOfClass(JScrollPane.class, target) != null && target.isValid()) {
                out.width -= hgap + 1;
            }
            return out;
        }
    }

    private void addRow(Dimension d, int rowW, int rowH) {
        d.width = Math.max(d.width, rowW);
        if (d.height > 0) d.height += getVgap();
        d.height += rowH;
    }
}