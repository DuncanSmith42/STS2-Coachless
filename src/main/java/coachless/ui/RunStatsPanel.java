package coachless.ui;

import coachless.data.Profiles;
import coachless.data.RunHistory;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableColumn;
import javax.swing.table.TableRowSorter;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.prefs.Preferences;

// Shared look for the stats tabs built from your run history (Cards, Relics): a title, a character filter,
// tick boxes, Refresh / Compare friend buttons, a summary line and a sortable table with icons,
// percentages and "vs. overall" points (green = better than your usual win rate, red = worse).
// Your runs come from the profiles picked in the Profiles menu. A friend's runs are kept apart from them
// and only fill the extra "Friend ..." columns, which are hidden until a friend's folder is picked.
// A tab only says which columns it has and how to turn the runs into rows.
abstract class RunStatsPanel extends JPanel {
    protected enum Kind { ICON, TEXT, COUNT, PERCENT, POINTS }

    protected record Column(String name, Kind kind, int width) { }

    private static final String ALL = "All characters";
    private static final String ANY_PLAYERS = "Any players";

    // The friend being compared with, or null. Shared by the tabs; forgotten when the app closes.
    private static Path friendFolder;
    private static RunHistory.Friend friend;

    protected final Preferences prefs = Preferences.userNodeForPackage(RunStatsPanel.class);
    private final List<Column> columns;        // the tab's own columns, then the friend columns
    private final int ownColumns;              // how many of them are the tab's own
    private final int[] friendSources;         // the own column each friend column repeats (not the last one)
    private final int winColumn;               // the own column holding "Win %"
    private final List<TableColumn> friendTableColumns = new ArrayList<>();
    private final int defaultSort;
    private final JButton compare = new JButton();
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
    private boolean friendShown;
    private boolean loading;

    // Icons are loaded on a background thread so scrolling never waits on a picture. Until one is ready
    // its cell is just blank; the table repaints when it arrives. Optional.empty() = no picture.
    private static final java.util.concurrent.ExecutorService ICON_LOADER =
        java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "stats-icon-loader");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        });
    private final Map<String, java.util.Optional<ImageIcon>> icons = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Set<String> iconsLoading = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Timer repaintSoon = new Timer(60, e -> repaintTable());

    protected RunStatsPanel(String title, List<Column> columns, int sortColumn) {
        super(new BorderLayout(0, 8));
        ownColumns = columns.size();
        defaultSort = sortColumn;
        friendSources = java.util.stream.IntStream.range(0, ownColumns)
                .filter(c -> c == runsColumn() || columns.get(c).kind() == Kind.PERCENT).toArray();
        winColumn = columns.stream().map(Column::name).toList().indexOf("Win %");
        this.columns = new ArrayList<>(columns);
        for (int c : friendSources) {
            String name = columns.get(c).name();
            this.columns.add(new Column("Friend " + name.toLowerCase(), columns.get(c).kind(), 0));
        }
        this.columns.add(new Column("vs. friend", Kind.POINTS, 0));
        setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

        JLabel heading = new JLabel(title);
        heading.setFont(heading.getFont().deriveFont(Font.BOLD, 18f));
        summary.setForeground(UIManager.getColor("Label.disabledForeground"));

        JButton refresh = new JButton("Refresh");
        this.refresh = refresh;
        refresh.addActionListener(e -> {
            if (friendFolder != null) friend = RunHistory.loadFriend(friendFolder, Profiles.accountIds());
            reload();
        });
        compare.addActionListener(e -> toggleFriend());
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
        filters.add(compare);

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
        // "-" rows stay at the bottom, whichever way a column is sorted
        for (int c = 0; c < this.columns.size(); c++) {
            if (model.getColumnClass(c) == Double.class) {
                sorter.setComparator(c, new TablePanel.MissingLastComparator(sorter, c));
            }
        }
        sorter.setSortKeys(List.of(new RowSorter.SortKey(sortColumn, SortOrder.DESCENDING)));
        for (int c = 0; c < this.columns.size(); c++) {
            var col = table.getColumnModel().getColumn(c);
            col.setCellRenderer(new Renderer(this.columns.get(c).kind()));
            if (c >= ownColumns) {
                friendTableColumns.add(col);
                continue;
            }
            if (columns.get(c).width() > 0) {
                col.setPreferredWidth(columns.get(c).width());
                if (columns.get(c).kind() == Kind.ICON) col.setMaxWidth(columns.get(c).width());
            }
        }

        for (TableColumn col : friendTableColumns) table.removeColumn(col);   // hidden until there's a friend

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

        // the picked profiles changed, or one of them has a new run
        Profiles.addListener(() -> { if (isShowing()) reload(); });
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
        // tabs' own boxes go before the Refresh / Compare friend buttons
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

    // "Compare friend..." picks a folder with a friend's runs; pressing it again stops comparing.
    private void toggleFriend() {
        if (friend != null) {
            friend = null;
            friendFolder = null;
            reload();
            return;
        }
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Select the folder with your friend's .run files");
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path picked = fc.getSelectedFile().toPath();
        RunHistory.Friend found = RunHistory.loadFriend(picked, Profiles.accountIds());
        if (found.runs().isEmpty()) {
            JOptionPane.showMessageDialog(this, found.skipped() == 0 ? "No .run files were found in that folder."
                    : "That folder only has co-op runs, and it isn't clear which player is your friend.\n"
                    + "Ask them for their whole Steam id folder (the one with the long number) and pick that.",
                    "Compare friend", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        friendFolder = picked;
        friend = found;
        reload();
    }

    private void showFriendColumns() {
        boolean show = friend != null;
        compare.setText(show ? "Stop comparing" : "Compare friend...");
        compare.setToolTipText(show ? "Comparing with " + friendFolder
                : "Pick a folder with a friend's .run files to see their stats next to yours");
        if (show == friendShown) return;
        friendShown = show;
        for (TableColumn col : friendTableColumns) {
            if (show) table.addColumn(col);
            else table.removeColumn(col);
        }
        // don't stay sorted by a column that's now hidden
        if (!show && sorter.getSortKeys().stream().anyMatch(k -> k.getColumn() >= ownColumns)) {
            sorter.setSortKeys(List.of(new RowSorter.SortKey(defaultSort, SortOrder.DESCENDING)));
        }
    }

    private void reload() {
        showFriendColumns();
        runs = new ArrayList<>();
        for (Profiles.Profile p : Profiles.active()) runs.addAll(RunHistory.load(p.history()));
        List<RunHistory.Run> everyone = new ArrayList<>(runs);
        if (friend != null) everyone.addAll(friend.runs());
        String chosen = (String) character.getSelectedItem();
        TreeSet<String> names = new TreeSet<>();
        for (RunHistory.Run r : everyone) if (!r.character().isEmpty()) names.add(BattleView.pretty(r.character()));
        loading = true;
        character.removeAllItems();
        character.addItem(ALL);
        for (String n : names) character.addItem(n);
        character.setSelectedItem(chosen != null && names.contains(chosen) ? chosen : ALL);

        // only offer the player counts that appear in the runs
        String chosenPlayers = (String) playerCount.getSelectedItem();
        java.util.TreeSet<Integer> counts = new java.util.TreeSet<>();
        for (RunHistory.Run r : everyone) counts.add(r.players());
        playerCount.removeAllItems();
        playerCount.addItem(ANY_PLAYERS);
        for (int n : counts) playerCount.addItem(playersLabel(n));
        playerCount.setSelectedItem(chosenPlayers);
        if (playerCount.getSelectedIndex() < 0) playerCount.setSelectedItem(ANY_PLAYERS);
        loading = false;
        rebuild();
    }

    private void rebuild() {
        List<RunHistory.Run> mine = filtered(runs);
        List<RunHistory.Run> theirs = friend == null ? List.of() : filtered(friend.runs());

        Map<Object, Object[]> friendRows = new LinkedHashMap<>();   // item id (first column) -> friend's row
        for (Object[] row : rows(theirs, winRate(theirs))) friendRows.put(row[0], row);
        List<Object[]> rows = new ArrayList<>();
        for (Object[] row : rows(mine, winRate(mine))) addRow(rows, row, friendRows.remove(row[0]));
        for (Object[] row : friendRows.values()) addRow(rows, null, row);   // only your friend has had these
        model.setRows(rows);

        String filter = selectedCharacter();
        int players = selectedPlayers();
        String who = (filter == null ? "" : " with " + character.getSelectedItem())
                + (players == 0 ? "" : " (" + playersLabel(players).toLowerCase() + ")");
        String from = Profiles.describe();
        if (from.isEmpty()) {
            summaryText = "No profiles with data are selected. Choose them with the Profiles button above.";
        } else if (mine.isEmpty()) {
            summaryText = "No finished runs" + who + " in " + from;
        } else {
            summaryText = totals(mine) + who + "  -  " + from + "  -  {shown} shown. Hover a name for details.";
        }
        if (friend != null) {
            summaryText += "   |   Friend: " + (theirs.isEmpty() ? "no finished runs" + who : totals(theirs))
                    + (friend.skipped() == 0 ? "" : " (" + friend.skipped()
                    + " co-op runs left out: can't tell which player is your friend)");
        }
        showSummary();
    }

    // Finished runs that match the character and player count filters.
    private List<RunHistory.Run> filtered(List<RunHistory.Run> from) {
        String filter = selectedCharacter();
        int players = selectedPlayers();
        List<RunHistory.Run> out = new ArrayList<>();
        for (RunHistory.Run r : from) {
            if (r.abandoned() || (filter != null && !filter.equals(r.character()))) continue;
            if (players > 0 && r.players() != players) continue;
            out.add(r);
        }
        return out;
    }

    private static int wins(List<RunHistory.Run> runs) {
        return (int) runs.stream().filter(RunHistory.Run::win).count();
    }

    private static double winRate(List<RunHistory.Run> runs) {
        return rate(wins(runs), runs.size());
    }

    // "40 runs  -  10 wins  -  25% overall"
    private static String totals(List<RunHistory.Run> runs) {
        int n = runs.size(), wins = wins(runs);
        return n + (n == 1 ? " run  -  " : " runs  -  ") + wins + (wins == 1 ? " win  -  " : " wins  -  ")
                + Math.round(winRate(runs) * 100) + "% overall";
    }

    // Adds one table row: your columns followed by the friend columns. Either side can be null, not both.
    // "At least 3 runs" keeps the row if either of you has 3 runs.
    private void addRow(List<Object[]> rows, Object[] mine, Object[] theirs) {
        if (mine == null) {
            mine = new Object[ownColumns];
            for (int c = 0; c < ownColumns; c++) {
                Kind kind = columns.get(c).kind();
                mine[c] = kind == Kind.ICON || kind == Kind.TEXT ? theirs[c] : none(kind);
            }
        }
        Object[] row = Arrays.copyOf(mine, columns.size());
        int at = ownColumns;
        for (int c : friendSources) row[at++] = theirs == null ? none(columns.get(c).kind()) : theirs[c];
        row[at] = theirs == null ? Double.NaN : (Double) mine[winColumn] - (Double) theirs[winColumn];

        int most = Math.max((Integer) mine[runsColumn()], theirs == null ? 0 : (Integer) theirs[runsColumn()]);
        if (!enoughRuns.isSelected() || most >= 3) rows.add(row);
    }

    private static Object none(Kind kind) {
        return kind == Kind.COUNT ? (Object) 0 : (Object) Double.NaN;
    }

    // ---- table ---------------------------------------------------------------

    // The icon if it's loaded; otherwise starts loading it and returns null for now.
    private ImageIcon cachedIcon(String id) {
        java.util.Optional<ImageIcon> hit = icons.get(id);
        if (hit != null) return hit.orElse(null);
        if (iconsLoading.add(id)) {
            ICON_LOADER.submit(() -> {
                ImageIcon icon = null;
                try {
                    icon = icon(id);
                } catch (Exception ignored) {
                    // no picture
                }
                icons.put(id, java.util.Optional.ofNullable(icon));
                iconsLoading.remove(id);
                SwingUtilities.invokeLater(repaintSoon::restart);   // one repaint for a batch of icons
            });
        }
        return null;
    }

    private void repaintTable() {
        repaintSoon.stop();
        table.repaint();
    }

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
            setIcon(kind == Kind.ICON && v instanceof String id ? cachedIcon(id) : null);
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
