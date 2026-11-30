package coachless.ui;

import coachless.data.Names;
import coachless.data.ProgressSave;
import coachless.data.SaveFileManager;
 
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;
import java.awt.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BiFunction;
import java.util.regex.Pattern;

public class TablePanel extends JPanel {
    private final SaveFileManager saves;
    private final DefaultTableModel model;
    private final BiFunction<List<ProgressSave>, String, List<Object[]>> rows;
    private final JComboBox<String> characterBox;
    private final JLabel status = new JLabel();
    private final TableRowSorter<DefaultTableModel> sorter;
    private final JTextField search = new JTextField(18);
    private final JTable table;
    private final JPanel controls;

    // Only set if a subclass calls addJunkButton; otherwise junkButton stays null
    private JToggleButton junkButton;
    private int categoryColumn;
    private List<String> junkCategories;

    protected TablePanel(SaveFileManager saves, String title, String subtitle, boolean characterFilter,
        int sortColumn, String[] columns, Class<?>[] types, BiFunction<List<ProgressSave>, String, List<Object[]>> rows) {
        
        super(new BorderLayout(0, 12));
        this.saves = saves;
        this.rows = rows;
        setBorder(BorderFactory.createEmptyBorder(24, 24, 24, 24));
 
        model = new DefaultTableModel(columns, 0) {
            @Override public Class<?> getColumnClass(int c) { return types[c]; }
            @Override public boolean isCellEditable(int r, int c) { return false; }
        };

        table = new JTable(model);
        sorter = new TableRowSorter<>(model);
        table.setRowSorter(sorter);
        // every number column keeps its "-" (missing) rows at the bottom, whichever way it's sorted
        for (int c = 0; c < types.length; c++) {
            if (types[c] == Double.class) {
                sorter.setComparator(c, new MissingLastComparator(sorter, c));
            }
        }
        sorter.setSortKeys(List.of(new RowSorter.SortKey(sortColumn, SortOrder.DESCENDING)));
        table.setFillsViewportHeight(true);
        table.setRowHeight(Math.max(table.getRowHeight(), 28));
        table.setShowVerticalLines(false);
        table.setDefaultRenderer(Double.class, new DefaultTableCellRenderer() {
            { setHorizontalAlignment(RIGHT); }
            @Override protected void setValue(Object v) {
                double d = (Double) v;
                setText(Double.isNaN(d) ? "-" : String.format("%.1f", d));
            }
        });
 
        // header
        JLabel titleLabel = new JLabel(title);
        titleLabel.putClientProperty("FlatLaf.styleClass", "h1");
        JLabel sub = new JLabel(subtitle);
        sub.setForeground(UIManager.getColor("Label.disabledForeground"));
        JPanel header = new JPanel(new GridLayout(2, 1));
        header.setOpaque(false);
        header.add(titleLabel);
        header.add(sub);
 
        // controls
        controls = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        controls.setOpaque(false);
        search.putClientProperty("JTextField.placeholderText", "Search...");
        controls.add(search);
        if (characterFilter) {
            List<String> labels = new ArrayList<>();
            labels.add("All characters");
            for (String id : ProgressSave.CharacterIDs) labels.add(Names.PrettyPrint(id));
            characterBox = new JComboBox<>(labels.toArray(new String[0]));
            characterBox.addActionListener(e -> refresh());
            controls.add(characterBox);
        } else {
            characterBox = null;
        }
        status.setForeground(UIManager.getColor("Label.disabledForeground"));
        controls.add(status);
 
        search.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { applyFilters(); }
            @Override public void removeUpdate(DocumentEvent e) { applyFilters(); }
            @Override public void changedUpdate(DocumentEvent e) { applyFilters(); }
        });
 
        JPanel top = new JPanel(new BorderLayout(0, 12));
        top.setOpaque(false);
        top.add(header, BorderLayout.NORTH);
        top.add(controls, BorderLayout.SOUTH);
 
        add(top, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
 
        saves.addListener(this::refresh);
        refresh();
    }
 
    private void refresh() {
        String character = null;
        if (characterBox != null && characterBox.getSelectedIndex() > 0) {
            character = ProgressSave.CharacterIDs.get(characterBox.getSelectedIndex() - 1);
        }
        List<ProgressSave> valid = saves.validSaves();
        model.setRowCount(0);
        for (Object[] r : rows.apply(valid, character)) model.addRow(r);
        updateStatus();
    }

    // Adds the "Remove junk" on/off button. A subclass calls this after super(...).
    //   categoryColumn: the column holding each row's category (this also hides it from the screen)
    //   junkCategories: the categories to hide while the button is on
    //   available:      false if the categories couldn't be loaded, which disables the button
    protected void addJunkButton(int categoryColumn, List<String> junkCategories, boolean available) {
        this.categoryColumn = categoryColumn;
        this.junkCategories = junkCategories;

        // Takes the column off the screen only. The model keeps it, so the filter can still read it.
        table.removeColumn(table.getColumnModel().getColumn(categoryColumn));

        junkButton = new JToggleButton("Remove junk: Off");
        if (available) {
            junkButton.setToolTipText("Hides these card types: " + String.join(", ", junkCategories));
        } else {
            junkButton.setEnabled(false);
            junkButton.setToolTipText("Unavailable: cards.json couldn't be loaded");
        }
        junkButton.addActionListener(e -> {
            junkButton.setText(junkButton.isSelected() ? "Remove junk: On" : "Remove junk: Off");
            applyFilters();
        });

        // the row count is the last control, so this puts the button just before it
        controls.add(junkButton, controls.getComponentCount() - 1);
    }

    // Decides which rows are visible. A row has to pass every filter in the list.
    private void applyFilters() {
        List<RowFilter<Object, Object>> filters = new ArrayList<>();

        String text = search.getText().trim();
        if (!text.isEmpty()) {
            filters.add(RowFilter.regexFilter("(?i)" + Pattern.quote(text), 0));
        }
        if (junkButton != null && junkButton.isSelected()) {
            filters.add(new HideJunkFilter(categoryColumn, junkCategories));
        }

        if (filters.isEmpty()) {
            sorter.setRowFilter(null);   // no filters: show everything
        } else {
            sorter.setRowFilter(RowFilter.andFilter(filters));
        }
        updateStatus();
    }

    // "637 rows", or "601 of 637 rows" when some are hidden
    private void updateStatus() {
        int total = model.getRowCount();     // every row, including hidden ones
        int visible = table.getRowCount();   // only the rows on screen

        if (saves.validSaves().isEmpty()) {
            status.setText("No data yet. Add your progress.save file above.");
        } else if (visible == total) {
            status.setText(total + " rows");
        } else {
            status.setText(visible + " of " + total + " rows");
        }
    }

    // Hides every row whose category is in the junk list
    private static class HideJunkFilter extends RowFilter<Object, Object> {
        private final int categoryColumn;
        private final List<String> junkCategories;

        HideJunkFilter(int categoryColumn, List<String> junkCategories) {
            this.categoryColumn = categoryColumn;
            this.junkCategories = junkCategories;
        }

        // The sorter calls this once per row: true = show the row, false = hide it
        @Override
        public boolean include(Entry<? extends Object, ? extends Object> row) {
            String category = row.getStringValue(categoryColumn);
            return !junkCategories.contains(category);
        }
    }

    // puts "-" at the bottom.
    // flip it first, the two flips cancel out and the "-" rows stay last.
    private static class MissingLastComparator implements Comparator<Double> {
        private final TableRowSorter<?> sorter;
        private final int column;

        MissingLastComparator(TableRowSorter<?> sorter, int column) {
            this.sorter = sorter;
            this.column = column;
        }

        @Override
        public int compare(Double a, Double b) {
            boolean aMissing = Double.isNaN(a);
            boolean bMissing = Double.isNaN(b);

            if (!aMissing && !bMissing) {
                return Double.compare(a, b);   // two real numbers: normal order
            }
            if (aMissing && bMissing) {
                return 0;                      // both "-": treat as equal
            }

            // exactly one is missing; in low -> high order, missing should count as the bigger one
            int missingLast;
            if (aMissing) {
                missingLast = 1;
            } else {
                missingLast = -1;
            }

            if (isDescending()) {
                return -missingLast;           // pre-flip, sorter will flip it back
            }
            return missingLast;
        }

        // Looks up which direction this column is currently sorted in
        private boolean isDescending() {
            for (RowSorter.SortKey key : sorter.getSortKeys()) {
                if (key.getColumn() == column) {
                    return key.getSortOrder() == SortOrder.DESCENDING;
                }
            }
            return false;
        }
    }
}