package net.weichware.jtable.config;

import net.weichware.jtable.model.DataCategory;
import net.weichware.jtable.model.DisplayFormatValidator;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Validation of global/file display default maps used by the settings dialog. */
public final class DisplaySettingsValidator {

    private DisplaySettingsValidator() {
    }

    public static List<String> validate(Map<String, String> values) {
        List<String> errors = new ArrayList<>();
        Map<String, String> complete = DisplayDefaults.completeSnapshot(values);
        validateTemporal(complete, DisplayDefaults.KEY_DATE_FORMAT, "Date format", DataCategory.DATE, errors);
        validateTemporal(complete, DisplayDefaults.KEY_TIME_FORMAT, "Time format", DataCategory.TIME, errors);
        validateTemporal(complete, DisplayDefaults.KEY_TIMESTAMP_FORMAT, "Timestamp format",
                DataCategory.TIMESTAMP, errors);
        validateTemporal(complete, DisplayDefaults.KEY_TIMESTAMP_TZ_FORMAT, "Timestamp with time zone format",
                DataCategory.TIMESTAMP_TZ, errors);
        validateTemporal(complete, DisplayDefaults.KEY_DECIMAL_FORMAT, "Decimal format", DataCategory.DECIMAL,
                errors);

        String widthText = complete.get(DisplayDefaults.KEY_DEFAULT_WIDTH);
        if (widthText != null && !widthText.isBlank()) {
            try {
                int width = Integer.parseInt(widthText.trim());
                if (width < ColumnDisplay.MIN_WIDTH || width > ColumnDisplay.MAX_WIDTH) {
                    errors.add("Default column width must be between " + ColumnDisplay.MIN_WIDTH + " and "
                            + ColumnDisplay.MAX_WIDTH + " px");
                }
            } catch (NumberFormatException e) {
                errors.add("Default column width must be an integer (px)");
            }
        }
        String alignment = complete.get(DisplayDefaults.KEY_DEFAULT_ALIGNMENT);
        if (alignment != null && !alignment.isBlank()) {
            String upper = alignment.trim().toUpperCase(Locale.ROOT);
            if (!upper.equals("DEFAULT") && !upper.equals("LEFT") && !upper.equals("CENTER")
                    && !upper.equals("RIGHT")) {
                errors.add("Default alignment must be Default, Left, Center or Right");
            }
        }
        return errors;
    }

    private static void validateTemporal(Map<String, String> values, String key, String label,
                                         DataCategory category, List<String> errors) {
        String pattern = values.get(key);
        if (pattern == null || pattern.isBlank()) {
            errors.add(label + " pattern is required");
            return;
        }
        DisplayFormatValidator.validate(category, pattern)
                .ifPresent(error -> errors.add(label + ": " + error));
    }
}
