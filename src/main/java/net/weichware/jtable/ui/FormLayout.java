package net.weichware.jtable.ui;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.border.TitledBorder;
import java.awt.Color;
import java.awt.Component;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * GridBag-based form builder with logical scaled insets, label/field associations,
 * accessible names, optional helper text and inline validation errors.
 */
public final class FormLayout extends JPanel {

    private static final String CLIENT_ID = "FormLayout.fieldId";

    private final GridBagConstraints constraints = new GridBagConstraints();
    private final DialogButtons.MnemonicAllocator mnemonics = new DialogButtons.MnemonicAllocator();
    private final Map<String, JComponent> fields = new LinkedHashMap<>();
    private final Map<String, JLabel> rowLabels = new LinkedHashMap<>();
    private final Map<String, JLabel> errorLabels = new LinkedHashMap<>();
    private final Map<JComponent, JLabel> helperLabels = new LinkedHashMap<>();
    private final Map<String, String> fieldErrorMessages = new LinkedHashMap<>();
    private JLabel generalErrorLabel;
    private int row;

    public FormLayout() {
        super(new GridBagLayout());
        constraints.gridx = 0;
        constraints.gridy = 0;
        constraints.anchor = GridBagConstraints.WEST;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        constraints.weightx = 0;
        UiSizing.setInsets(constraints, 3, 4, 3, 4);
    }

    /** Adds a label + field row, deriving the field id from the label text. */
    public <T extends JComponent> T addRow(String labelText, T field) {
        return addRow(labelText, labelText, field, null);
    }

    /** Adds a label + field row with helper text. */
    public <T extends JComponent> T addRow(String labelText, T field, String helperText) {
        return addRow(labelText, labelText, field, helperText);
    }

    /** Adds a label + field row with an explicit validation field id and optional helper text. */
    public <T extends JComponent> T addRow(String fieldId, String labelText, T field, String helperText) {
        if (field == null) {
            throw new IllegalArgumentException("field must not be null");
        }
        String id = fieldId == null || fieldId.isBlank() ? labelText : fieldId;
        registerField(id, field);
        if (labelText != null && !labelText.isBlank()) {
            JLabel label = new JLabel(labelText);
            mnemonics.assign(label, field);
            rowLabels.put(id, label);
            constraints.gridx = 0;
            constraints.gridy = row;
            constraints.gridwidth = 1;
            constraints.weightx = 0;
            constraints.anchor = GridBagConstraints.WEST;
            constraints.fill = GridBagConstraints.NONE;
            add(label, constraints);
            constraints.gridx = 1;
            constraints.weightx = 1;
            constraints.fill = GridBagConstraints.HORIZONTAL;
            add(field, constraints);
        } else {
            constraints.gridx = 0;
            constraints.gridy = row;
            constraints.gridwidth = 2;
            constraints.weightx = 1;
            constraints.fill = GridBagConstraints.HORIZONTAL;
            add(field, constraints);
            constraints.gridwidth = 1;
        }
        if (field.getAccessibleContext() != null
                && (field.getAccessibleContext().getAccessibleName() == null
                || field.getAccessibleContext().getAccessibleName().isBlank())) {
            field.getAccessibleContext().setAccessibleName(labelText == null ? id : labelText);
        }
        row++;

        if (helperText != null && !helperText.isBlank()) {
            JLabel helper = new JLabel(helperText);
            helper.setForeground(ThemeColors.mutedForeground());
            helper.putClientProperty("FormLayout.helper", Boolean.TRUE);
            constraints.gridx = 1;
            constraints.gridy = row;
            constraints.gridwidth = 1;
            constraints.weightx = 1;
            constraints.fill = GridBagConstraints.HORIZONTAL;
            add(helper, constraints);
            helperLabels.put(field, helper);
            row++;
        }

        JLabel error = new JLabel(" ");
        error.setForeground(ThemeColors.errorForeground());
        error.setVisible(false);
        error.putClientProperty(CLIENT_ID, id);
        if (field.getAccessibleContext() != null) {
            error.getAccessibleContext().setAccessibleName(labelText == null ? id : labelText);
        }
        constraints.gridx = 1;
        constraints.gridy = row;
        constraints.gridwidth = 1;
        constraints.weightx = 1;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        add(error, constraints);
        errorLabels.put(id, error);
        row++;
        return field;
    }

    /** Adds a row spanning the full width without a label (sections, checkboxes, hints). */
    public void addFullRow(JComponent component) {
        constraints.gridx = 0;
        constraints.gridy = row++;
        constraints.gridwidth = 2;
        constraints.weightx = 1;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        constraints.anchor = GridBagConstraints.WEST;
        add(component, constraints);
        constraints.gridwidth = 1;
    }

    /** Adds a full-width titled section header. */
    public void addSection(String title) {
        JLabel section = new JLabel(title);
        section.putClientProperty("FormLayout.section", Boolean.TRUE);
        section.setBorder(javax.swing.BorderFactory.createTitledBorder(title));
        section.setText("");
        addFullRow(section);
    }

    /** Registers a field under an id for inline validation. */
    public void registerField(String fieldId, JComponent field) {
        if (fieldId == null || field == null) {
            return;
        }
        fields.put(fieldId, field);
        field.putClientProperty(CLIENT_ID, fieldId);
    }

    public JComponent field(String fieldId) {
        return fields.get(fieldId);
    }

    public Map<String, JComponent> fields() {
        return java.util.Collections.unmodifiableMap(fields);
    }

    /** Shows an inline error below a field; sets the field's invalid client property. */
    public void setFieldError(String fieldId, String message) {
        JComponent field = fields.get(fieldId);
        JLabel error = errorLabels.get(fieldId);
        if (field != null) {
            boolean invalid = message != null && !message.isBlank();
            field.putClientProperty("validation.invalid", invalid);
            field.putClientProperty("validation.message", invalid ? message : null);
            if (field.getAccessibleContext() != null) {
                field.getAccessibleContext().setAccessibleDescription(invalid ? message : null);
            }
        }
        if (error != null) {
            boolean invalid = message != null && !message.isBlank();
            error.setText(invalid ? message : " ");
            error.setVisible(invalid);
        }
        if (message != null && !message.isBlank()) {
            fieldErrorMessages.put(fieldId, message);
        } else {
            fieldErrorMessages.remove(fieldId);
        }
        revalidate();
        repaint();
    }

    /** Removes all inline and general errors. */
    public void clearErrors() {
        for (String fieldId : new ArrayList<>(fieldErrorMessages.keySet())) {
            setFieldError(fieldId, null);
        }
        if (generalErrorLabel != null) {
            generalErrorLabel.setText(" ");
            generalErrorLabel.setVisible(false);
        }
        revalidate();
        repaint();
    }

    /** Enables/disables a field and its associated row label together. */
    public void setFieldEnabled(String fieldId, boolean enabled) {
        JComponent field = fields.get(fieldId);
        if (field != null) {
            field.setEnabled(enabled);
        }
        JLabel label = rowLabels.get(fieldId);
        if (label != null) {
            label.setEnabled(enabled);
        }
    }

    /** Reapplies semantic colours after a light/dark theme switch. */
    public void refreshThemeColors() {
        for (JLabel error : errorLabels.values()) {
            error.setForeground(ThemeColors.errorForeground());
        }
        for (JLabel helper : helperLabels.values()) {
            helper.setForeground(ThemeColors.mutedForeground());
        }
        if (generalErrorLabel != null) {
            generalErrorLabel.setForeground(ThemeColors.errorForeground());
        }
    }

    /**
     * Applies a validation result to the form: field errors are bound inline, general
     * errors go to the footer label. Returns {@code result.isValid()}.
     */
    public boolean apply(ValidationResult result) {
        clearErrors();
        if (result == null || result.isValid()) {
            return true;
        }
        for (Map.Entry<String, String> entry : result.fieldErrors().entrySet()) {
            setFieldError(entry.getKey(), entry.getValue());
        }
        if (!result.generalErrors().isEmpty()) {
            setGeneralError(String.join("\n", result.generalErrors()));
        }
        return false;
    }

    /** Alias for {@link #apply(ValidationResult)}. */
    public boolean setValidationResult(ValidationResult result) {
        return apply(result);
    }

    /** Shows a general error message at the bottom of the form. */
    public void setGeneralError(String message) {
        if (generalErrorLabel == null) {
            generalErrorLabel = new JLabel(" ");
            generalErrorLabel.setForeground(ThemeColors.errorForeground());
            generalErrorLabel.setVisible(false);
            addFullRow(generalErrorLabel);
        }
        boolean visible = message != null && !message.isBlank();
        generalErrorLabel.setText(visible ? message : " ");
        generalErrorLabel.setVisible(visible);
        revalidate();
        repaint();
    }

    public JLabel generalErrorLabel() {
        return generalErrorLabel;
    }

    public boolean hasErrors() {
        return !fieldErrorMessages.isEmpty()
                || (generalErrorLabel != null && generalErrorLabel.isVisible());
    }

    /** Focuses the first field marked invalid, scrolling it into view. */
    public boolean focusFirstInvalid() {
        boolean focused = Dialogs.focusFirstInvalid(this);
        if (!focused && generalErrorLabel != null && generalErrorLabel.isVisible()) {
            generalErrorLabel.requestFocusInWindow();
            return true;
        }
        return focused;
    }

    /** Convenience: marks a field invalid and immediately focuses it. */
    public void showErrorAndFocus(String fieldId, String message) {
        setFieldError(fieldId, message);
        JComponent field = fields.get(fieldId);
        if (field != null) {
            Dialogs.focusComponent(field);
        }
    }

    /** Returns the helper label for a field, if present. */
    public JLabel helperLabel(JComponent field) {
        return helperLabels.get(field);
    }
}
