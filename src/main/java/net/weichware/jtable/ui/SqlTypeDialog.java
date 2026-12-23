package net.weichware.jtable.ui;

import net.weichware.jtable.io.CsvTypeSpec;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.util.Optional;

/**
 * Shared column-type selector used by CSV import and Modify Table. It offers a base-type
 * dropdown, parameter fields (including free decimal precision/scale), and an optional
 * custom SQL type fallback so existing types outside the dropdown round-trip unchanged.
 */
final class SqlTypeDialog {

    private static final String CUSTOM_LABEL = "Custom SQL type…";

    private SqlTypeDialog() {
    }

    static Optional<String> edit(Component parent, String initialSql, boolean allowCustom) {
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, "Column type", JDialog.ModalityType.APPLICATION_MODAL);
        JComboBox<String> typeCombo = new JComboBox<>();
        for (CsvTypeSpec.Base base : CsvTypeSpec.Base.values()) {
            typeCombo.addItem(baseLabel(base));
        }
        if (allowCustom) {
            typeCombo.addItem(CUSTOM_LABEL);
        }
        JTextField lengthField = new JTextField(8);
        JTextField precisionField = new JTextField(8);
        JTextField scaleField = new JTextField(8);
        JTextField customField = new JTextField(24);
        JLabel lengthLabel = new JLabel("Length:");
        JLabel precisionLabel = new JLabel("Precision:");
        JLabel scaleLabel = new JLabel("Scale:");

        lengthField.setText("0");
        precisionField.setText("10");
        scaleField.setText("2");
        String initial = initialSql == null ? "" : initialSql.trim();
        boolean parsed = false;
        if (!initial.isBlank()) {
            try {
                CsvTypeSpec spec = CsvTypeSpec.parse(initial);
                typeCombo.setSelectedItem(baseLabel(spec.base()));
                switch (spec.base()) {
                    case VARCHAR -> lengthField.setText(String.valueOf(spec.length()));
                    case CHAR -> lengthField.setText(String.valueOf(spec.length()));
                    case DECIMAL -> {
                        precisionField.setText(String.valueOf(spec.precision()));
                        scaleField.setText(String.valueOf(spec.scale()));
                    }
                    default -> {
                        // no parameters
                    }
                }
                parsed = true;
            } catch (IllegalArgumentException ignored) {
                // Existing arbitrary type: keep it as custom when allowed.
            }
        }
        if (!parsed && allowCustom) {
            typeCombo.setSelectedItem(CUSTOM_LABEL);
            customField.setText(initial);
        }

        Runnable syncFields = () -> {
            String selected = (String) typeCombo.getSelectedItem();
            boolean custom = CUSTOM_LABEL.equals(selected);
            boolean length = !custom && (CsvTypeSpec.Base.VARCHAR.name().equals(selected)
                    || CsvTypeSpec.Base.CHAR.name().equals(selected));
            boolean decimal = !custom && CsvTypeSpec.Base.DECIMAL.name().equals(selected);
            lengthField.setEnabled(length);
            lengthLabel.setEnabled(length);
            precisionField.setEnabled(decimal);
            precisionLabel.setEnabled(decimal);
            scaleField.setEnabled(decimal);
            scaleLabel.setEnabled(decimal);
            customField.setEnabled(custom);
            if (decimal && precisionField.getText().isBlank()) {
                precisionField.setText("10");
            }
            if (decimal && scaleField.getText().isBlank()) {
                scaleField.setText("2");
            }
            if (length && lengthField.getText().isBlank()) {
                lengthField.setText(CsvTypeSpec.Base.CHAR.name().equals(selected) ? "255" : "0");
            }
        };
        typeCombo.addActionListener(e -> syncFields.run());
        syncFields.run();

        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(UiSizing.emptyBorder(10, 10, 4, 10));
        GridBagConstraints gc = new GridBagConstraints();
        UiSizing.setInsets(gc, 3, 4, 3, 4);
        gc.anchor = GridBagConstraints.WEST;
        gc.gridx = 0;
        gc.gridy = 0;
        form.add(new JLabel("Type:"), gc);
        gc.gridx = 1;
        form.add(typeCombo, gc);
        gc.gridx = 0;
        gc.gridy++;
        form.add(lengthLabel, gc);
        gc.gridx = 1;
        form.add(lengthField, gc);
        gc.gridx = 0;
        gc.gridy++;
        form.add(precisionLabel, gc);
        gc.gridx = 1;
        form.add(precisionField, gc);
        gc.gridx = 0;
        gc.gridy++;
        form.add(scaleLabel, gc);
        gc.gridx = 1;
        form.add(scaleField, gc);
        gc.gridx = 0;
        gc.gridy++;
        form.add(new JLabel("Custom SQL:"), gc);
        gc.gridx = 1;
        form.add(customField, gc);

        JButton ok = new JButton("OK");
        JButton cancel = new JButton("Cancel");
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(ok);
        buttons.add(cancel);
        dialog.getContentPane().setLayout(new BorderLayout());
        dialog.getContentPane().add(form, BorderLayout.CENTER);
        dialog.getContentPane().add(buttons, BorderLayout.SOUTH);

        final String[] result = {null};
        Runnable accept = () -> {
            try {
                String selected = (String) typeCombo.getSelectedItem();
                String sql;
                if (CUSTOM_LABEL.equals(selected)) {
                    sql = customField.getText().trim();
                    if (sql.isEmpty()) {
                        throw new IllegalArgumentException("Enter a custom SQL type");
                    }
                } else {
                    CsvTypeSpec.Base base = CsvTypeSpec.Base.valueOf(selected.replace(' ', '_'));
                    sql = switch (base) {
                        case VARCHAR -> new CsvTypeSpec(base, intField(lengthField, "Length"), 0, 0).sql();
                        case CHAR -> new CsvTypeSpec(base, intField(lengthField, "Length"), 0, 0).sql();
                        case DECIMAL -> new CsvTypeSpec(base, 0, intField(precisionField, "Precision"),
                                intField(scaleField, "Scale")).sql();
                        default -> CsvTypeSpec.of(base).sql();
                    };
                }
                result[0] = sql;
                dialog.dispose();
            } catch (IllegalArgumentException e) {
                JOptionPane.showMessageDialog(dialog, e.getMessage(), "Invalid column type",
                        JOptionPane.ERROR_MESSAGE);
            }
        };
        ok.addActionListener(e -> accept.run());
        cancel.addActionListener(e -> dialog.dispose());
        dialog.getRootPane().setDefaultButton(ok);
        UiSizing.setWindowSize(dialog, 420, 230);
        dialog.setResizable(false);
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
        return Optional.ofNullable(result[0]);
    }

    private static int intField(JTextField field, String label) {
        try {
            return Integer.parseInt(field.getText().trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + " must be a whole number");
        }
    }

    private static String baseLabel(CsvTypeSpec.Base base) {
        return base.name().replace('_', ' ');
    }
}
