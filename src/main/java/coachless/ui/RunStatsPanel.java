package coachless.ui;

import coachless.data.RunHistory;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableRowSorter;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.prefs.Preferences;

// Shared look for the stats tabs built from your run history (Cards, Relics): a title, a character filter,
// tick boxes, Refresh / History folder buttons, a summary line and a sortable table with icons,
// percentages and "vs. overall" points (green = better than your usual win rate, red = worse).
// A tab only says which columns it has and how to turn the runs into rows.
abstract class RunStatsPanel extends JPanel {
    protected enum Kind { ICON, TEXT, COUNT, PERCENT, POINTS }

    protected record Column(String name, Kind kind, int width) { }

    private static final String ALL = "All characters";
    private static final String ANY_PLAYERS = "Any players";
    private static final String PREF_FOLDER = "runHistoryFolder";

    protected final Preferences prefs = Preferences.userNodeForPackage(RunStatsPanel.class);
    private final List<Column> columns;
    private final JComboBox<String> character = new JComboBox<>(new String[] { ALL });
    private final JComboBox<String> playerCount = new JComboBox<>(new String[] { ANY_PLAYERS });
    private final JCheckBox enoughRuns;
    private final JPanel filters = new JPanel(new WrapLayout(FlowLayout.LEFT, 10, 4));
    private final JLabel summary = new JLabel(" ");
    private final JTextField search = new JTextField(14);
    private String summaryText = " ";
    private final Model model = new Model();
    private final JTable table;
    private final TableRowSorter<Model> sorter;
    private JButton refresh;
    private List<RunHistory.Run> runs = List.of();
    private Path folder;
    private boolean loading;

    protected RunStatsPanel(String title, List<Column> columns, int sortColumn) {
        super(new BorderLayout(0, 8));
        this.columns = columns;
        setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

        JLabel heading = new JLabel(title);
        heading.setFont(heading.getFont().deriveFont(Font.BOLD, 18f));
        summary.setForeground(UIManager.getColor("Label.disabledForeground"));

        JButton refresh = new JButton("Refresh");
        this.refresh = refresh;
        refresh.addActionListener(e -> reload());
        JButton pick = new JButton("History folder...");
        pick.addActionListener(e -> pickFolder());
        character.addActionListener(e -> { if (!loading) rebuild(); });
        playerCount.addActionListener(e -> { if (!loading) rebuild(); });
        playerCount.setToolTipText("Only count runs with this many players");

        filters.setOpaque(false);
        filters.add(heading);
        filters.add(search);
        filters.add(character);
        filters.add(playerCount);
        enoughRuns = addFilter("At least 3 runs", "minRuns", true);
        filters.add(refresh);
        filters.add(pick);

        JPanel top = new JPanel(new BorderLayout(0, 4));
        top.setOpaque(false);
        top.add(filters, BorderLayout.NORTH);
        top.add(summary, BorderLayout.SOUTH);

        table = new JTable(model) {
            @Override public String getToolTipText(MouseEvent e) {
                // details only over the icon or the name, so they don't cover the numbers
                int r = rowAtPoint(e.getPoint()), c = columnAtPoint(e.getPoint());
                if (r < 0 || c < 0) return null;
                Kind kind = RunStatsPanel.this.columns.get(convertColumnIndexToModel(c)).kind();
                if (kind != Kind.ICON && kind != Kind.TEXT) return null;
                return tooltip(model.rows.get(convertRowIndexToModel(r)));
            }
        };
        table.setRowHeight(36);
        table.setFillsViewportHeight(true);
        table.setShowGrid(false);
        sorter = new TableRowSorter<>(model);
        table.setRowSorter(sorter);
        sorter.setSortKeys(List.of(new RowSorter.SortKey(sortColumn, SortOrder.DESCENDING)));
        for (int c = 0; c < columns.size(); c++) {
            var col = table.getColumnModel().getColumn(c);
            col.setCellRenderer(new Renderer(columns.get(c).kind()));
            if (columns.get(c).width() > 0) {
                col.setPreferredWidth(columns.get(c).width());
                if (columns.get(c).kind() == Kind.ICON) col.setMaxWidth(columns.get(c).width());
            }
        }

        // search box: keeps only rows whose name contains the typed text (any case)
        search.putClientProperty("JTextField.placeholderText", "Search...");
        search.putClientProperty("JTextField.showClearButton", true);
        search.setToolTipText("Filter by name");
        search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { applySearch(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { applySearch(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { applySearch(); }
        });

        add(top, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);

        String saved = prefs.get(PREF_FOLDER, "");
        folder = saved.isEmpty() ? RunHistory.defaultFolder() : Path.of(saved);

        // re-read when the tab is opened, so new runs show up without pressing Refresh
        addHierarchyListener(e -> {
            if ((e.getChangeFlags() & java.awt.event.HierarchyEvent.SHOWING_CHANGED) != 0 && isShowing()) reload();
        });
    }

    private void applySearch() {
        String text = search.getText().trim();
        int nameColumn = -1;
        for (int c = 0; c < columns.size(); c++) if (columns.get(c).kind() == Kind.TEXT) { nameColumn = c; break; }
        sorter.setRowFilter(text.isEmpty() || nameColumn < 0 ? null
                : RowFilter.regexFilter("(?i)" + java.util.regex.Pattern.quote(text), nameColumn));
        showSummary();
    }

    private void showSummary() {
        summary.setText(summaryText.replace("{shown}", String.valueOf(table.getRowCount())));
    }

    // ---- what each tab provides ----------------------------------------------

    // One row per item, values in column order. ICON columns hold the item id; COUNT = Integer;
    // PERCENT / POINTS = Double (NaN shows "-"). runs: already filtered by character, no abandoned runs.
    protected abstract List<Object[]> rows(List<RunHistory.Run> runs, double baseline);

    protected abstract String tooltip(Object[] row);

    protected abstract ImageIcon icon(String id);

    // The column holding "Runs", used by the "At least 3 runs" box.
    protected abstract int runsColumn();

    // ---- helpers for the tabs ------------------------------------------------

    // A tick box in the top bar; its state is remembered between app starts. Changing it redraws the table.
    protected final JCheckBox addFilter(String text, String prefKey, boolean byDefault) {
        String key = getClass().getSimpleName() + "." + prefKey;
        JCheckBox box = new JCheckBox(text, prefs.getBoolean(key, byDefault));
        box.setOpaque(false);
        box.addActionListener(e -> {
            prefs.putBoolean(key, box.isSelected());
            rebuild();
        });
        // tabs' own boxes go before the Refresh / History folder buttons
        int at = refresh == null ? -1 : java.util.Arrays.asList(filters.getComponents()).indexOf(refresh);
        filters.add(box, at < 0 ? filters.getComponentCount() : at);
        return box;
    }

    // The character picked in the filter, like "SILENT", or null for all characters.
    protected final String selectedCharacter() {
        String chosen = (String) character.getSelectedItem();
        return chosen == null || chosen.equals(ALL) ? null : chosen.toUpperCase().replace(' ', '_');
    }

    // The player count picked in the filter, or 0 for any.
    protected final int selectedPlayers() {
        int i = playerCount.getSelectedIndex();
        if (i <= 0) return 0;
        String label = (String) playerCount.getSelectedItem();
        return label.equals("Solo") ? 1 : Integer.parseInt(label.substring(0, label.indexOf(' ')));
    }

    private static String playersLabel(int n) {
        return n == 1 ? "Solo" : n + " players";
    }

    protected static double rate(int part, int whole) {
        return whole == 0 ? Double.NaN : part / (double) whole;
    }

    // Call once at the end of the subclass constructor.
    protected final void start() {
        reload();
    }

    // ---- loading -------------------------------------------------------------

    private void pickFolder() {
        JFileChooser fc = new JFileChooser(folder == null ? null : folder.toFile());
        fc.setDialogTitle("Select the folder with your .run files (saves/history)");
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        folder = fc.getSelectedFile().toPath();
        prefs.put(PREF_FOLDER, folder.toString());
        reload();
    }

    private void reload() {
        if (folder == null) folder = RunHistory.defaultFolder();
        runs = RunHistory.load(folder);
        String chosen = (String) character.getSelectedItem();
        TreeSet<String> names = new TreeSet<>();
        for (RunHistory.Run r : runs) if (!r.character().isEmpty()) names.add(BattleView.pretty(r.character()));
        loading = true;
        character.removeAllItems();
        character.addItem(ALL);
        for (String n : names) character.addItem(n);
        character.setSelectedItem(chosen != null && names.contains(chosen) ? chosen : ALL);

        // only offer the player counts that appear in your runs
        String chosenPlayers = (String) playerCount.getSelectedItem();
        java.util.TreeSet<Integer> counts = new java.util.TreeSet<>();
        for (RunHistory.Run r : runs) counts.add(r.players());
        playerCount.removeAllItems();
        playerCount.addItem(ANY_PLAYERS);
        for (int n : counts) playerCount.addItem(playersLabel(n));
        playerCount.setSelectedItem(chosenPlayers);
        if (playerCount.getSelectedIndex() < 0) playerCount.setSelectedItem(ANY_PLAYERS);
        loading = false;
        rebuild();
    }

    private void rebuild() {
        String filter = selectedCharacter();
        int players = selectedPlayers();
        List<RunHistory.Run> picked = new ArrayList<>();
        int wins = 0;
        for (RunHistory.Run r : runs) {
            if (r.abandoned() || (filter != null && !filter.equals(r.character()))) continue;
            if (players > 0 && r.players() != players) continue;
            picked.add(r);
            if (r.win()) wins++;
        }
        double base = rate(wins, picked.size());

        List<Object[]> rows = new ArrayList<>();
        for (Object[] row : rows(picked, base)) {
            if (enoughRuns.isSelected() && row[runsColumn()] instanceof Integer n && n < 3) continue;
            rows.add(row);
        }
        model.setRows(rows);

        String who = (filter == null ? "" : " with " + character.getSelectedItem())
                + (players == 0 ? "" : " (" + playersLabel(players).toLowerCase() + ")");
        if (folder == null) {
            summaryText = "No run history found. Use \"History folder...\" to pick the folder with your .run files.";
        } else if (picked.isEmpty()) {
            summaryText = "No finished runs" + who + " in " + folder;
        } else {
            summaryText = picked.size() + (picked.size() == 1 ? " run  -  " : " runs  -  ") + wins + (wins == 1 ? " win  -  " : " wins  -  ") + Math.round(base * 100) + "% overall"
                    + who + "  -  {shown} shown. Hover a name for details.";
        }
        showSummary();
    }

    // ---- table ---------------------------------------------------------------

    private class Model extends AbstractTableModel {
        List<Object[]> rows = new ArrayList<>();

        void setRows(List<Object[]> r) {
            rows = r;
            fireTableDataChanged();
        }

        @Override public int getRowCount() { return rows.size(); }

        @Override public int getColumnCount() { return columns.size(); }

        @Override public String getColumnName(int c) { return columns.get(c).name(); }

        @Override public Class<?> getColumnClass(int c) {
            return switch (columns.get(c).kind()) {
                case COUNT -> Integer.class;
                case PERCENT, POINTS -> Double.class;
                default -> String.class;
            };
        }

        @Override public Object getValueAt(int r, int c) { return rows.get(r)[c]; }
    }

    private class Renderer extends DefaultTableCellRenderer {
        private final Kind kind;

        Renderer(Kind kind) { this.kind = kind; }

        @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean focus,
                                                                 int r, int c) {
            String text = switch (kind) {
                case ICON -> "";
                case PERCENT -> v instanceof Double d && !d.isNaN() ? Math.round(d * 100) + "%" : "-";
                case POINTS -> v instanceof Double d && !d.isNaN()
                        ? (Math.round(d * 100) > 0 ? "+" : "") + Math.round(d * 100) + " pts" : "-";
                default -> v == null ? "" : v.toString();
            };
            super.getTableCellRendererComponent(t, text, sel, focus, r, c);
            setIcon(kind == Kind.ICON && v instanceof String id ? icon(id) : null);
            setHorizontalAlignment(kind == Kind.ICON ? CENTER : kind == Kind.TEXT ? LEFT : RIGHT);
            setFont(t.getFont().deriveFont(kind == Kind.PERCENT ? Font.BOLD : Font.PLAIN));
            if (!sel) {
                Color fg = UIManager.getColor("Label.foreground");
                if (kind == Kind.POINTS && v instanceof Double d && !d.isNaN() && Math.abs(d) >= 0.05) {
                    fg = d > 0 ? new Color(0x7EE08A) : new Color(0xFF8A7A);
                }
                setForeground(fg);
            }
            return this;
        }
    }
}
