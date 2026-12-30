package net.weichware.jtable.ui;

import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.List;

/**
 * Shared searchable value-checklist presentation used by the grid header filter popup
 * and the pivot field filter dialog. Both dialogs provide adapters over their distinct
 * backing models (grid pattern/comparison selections vs pivot include/exclude conditions);
 * this component owns NULL entry rendering, Select All/None, empty/unavailable states and
 * keyboard-friendly controls.
 */
public final class FilterValueListView extends JPanel {

    /** One displayable value in the list. */
    public record ValueItem(String key, Object typedValue, String displayText) {
    }

    /** Adapter over a dialog's filter model. */
    public interface Adapter {
        boolean listable();

        boolean truncated();

        boolean listEnabled();

        boolean hasNull();

        boolean nullSelected();

        boolean nullEnabled();

        List<ValueItem> values();

        boolean isSelected(String key);

        void toggleNull();

        /** Toggles a value; returns whether the checkbox should remain selected. */
        boolean toggleValue(String key, Object typedValue);

        void selectAll();

        void selectNone();

        default String unavailableMessage() {
            return "No value list is available for this column type.";
        }

        default String emptyMessage() {
            return "No values match the current filters/search.";
        }
    }

    private final Adapter adapter;
    private final Runnable onChange;
    private final JPanel listPanel = new JPanel();
    private final JScrollPane scroll;
    private final JButton selectAllButton = new JButton("Select All");
    private final JButton selectNoneButton = new JButton("Select None");
    private final JPanel selectionBar = new JPanel(new FlowLayout(FlowLayout.LEFT, UiSizing.px(6), 0));

    public FilterValueListView(Adapter adapter, Runnable onChange) {
        super(new BorderLayout());
        this.adapter = adapter;
        this.onChange = onChange == null ? () -> {
        } : onChange;
        listPanel.setLayout(new BoxLayout(listPanel, BoxLayout.Y_AXIS));
        scroll = new JScrollPane(listPanel);
        UiSizing.setPreferredSize(scroll, 340, 230);
        selectAllButton.setMnemonic(java.awt.event.KeyEvent.VK_A);
        selectNoneButton.setMnemonic(java.awt.event.KeyEvent.VK_N);
        selectAllButton.addActionListener(e -> {
            adapter.selectAll();
            rebuild();
            this.onChange.run();
        });
        selectNoneButton.addActionListener(e -> {
            adapter.selectNone();
            rebuild();
            this.onChange.run();
        });
        selectionBar.add(selectAllButton);
        selectionBar.add(selectNoneButton);
        add(scroll, BorderLayout.CENTER);
    }

    /** Returns the Select All/None button strip for placement in a dialog footer row. */
    public JPanel selectionBar() {
        return selectionBar;
    }

    /** Rebuilds checkboxes from the adapter's current state and updates button enablement. */
    public void rebuild() {
        listPanel.removeAll();
        boolean listEnabled = adapter.listEnabled();
        if (!adapter.listable()) {
            JLabel note = new JLabel("<html>" + adapter.unavailableMessage() + "</html>");
            note.setBorder(UiSizing.emptyBorder(4, 4, 4, 4));
            listPanel.add(note);
        }
        if (adapter.hasNull()) {
            JCheckBox nullBox = new JCheckBox("(NULL)", adapter.nullSelected());
            nullBox.setEnabled(adapter.nullEnabled());
            nullBox.addActionListener(e -> {
                adapter.toggleNull();
                onChange.run();
            });
            listPanel.add(nullBox);
        }
        for (ValueItem item : adapter.values()) {
            JCheckBox box = new JCheckBox(item.displayText(), adapter.isSelected(item.key()));
            box.setEnabled(listEnabled);
            box.setToolTipText(item.displayText());
            box.addActionListener(e -> {
                if (!adapter.toggleValue(item.key(), item.typedValue())) {
                    box.setSelected(adapter.isSelected(item.key()));
                }
                onChange.run();
            });
            listPanel.add(box);
        }
        if (adapter.values().isEmpty() && !adapter.hasNull() && adapter.listable()) {
            listPanel.add(new JLabel(adapter.emptyMessage()));
        }
        listPanel.add(Box.createVerticalGlue());
        listPanel.revalidate();
        listPanel.repaint();

        boolean canSelect = adapter.listable() && listEnabled;
        selectAllButton.setEnabled(canSelect && !adapter.truncated());
        selectNoneButton.setEnabled(canSelect);
        selectAllButton.setToolTipText(!canSelect ? "Choose Include or Exclude selected values first"
                : (adapter.truncated() ? "Refine the search; Select All is disabled for truncated lists" : null));
        selectNoneButton.setToolTipText(!canSelect ? "Choose Include or Exclude selected values first" : null);
    }
}
