package net.weichware.jtable.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Result of validating a form: either valid, a list of general messages, or a mapping from
 * field identifiers to inline error messages. Immutable helper factories are provided for
 * the common cases.
 */
public final class ValidationResult {

    private final Map<String, String> fieldErrors;
    private final List<String> generalErrors;

    private ValidationResult(Map<String, String> fieldErrors, List<String> generalErrors) {
        this.fieldErrors = Collections.unmodifiableMap(new LinkedHashMap<>(fieldErrors));
        this.generalErrors = Collections.unmodifiableList(new ArrayList<>(generalErrors));
    }

    /** Creates a valid result. */
    public static ValidationResult ok() {
        return new ValidationResult(Map.of(), List.of());
    }

    /** Creates a result with one general (non-field) error message. */
    public static ValidationResult error(String message) {
        return new ValidationResult(Map.of(), message == null ? List.of() : List.of(message));
    }

    /** Creates a result with general error messages. */
    public static ValidationResult errors(List<String> messages) {
        List<String> copy = new ArrayList<>();
        if (messages != null) {
            for (String message : messages) {
                if (message != null && !message.isBlank()) {
                    copy.add(message);
                }
            }
        }
        return new ValidationResult(Map.of(), copy);
    }

    /** Creates a result with one inline field error. */
    public static ValidationResult fieldError(String fieldId, String message) {
        LinkedHashMap<String, String> errors = new LinkedHashMap<>();
        if (fieldId != null && message != null && !message.isBlank()) {
            errors.put(fieldId, message);
        }
        return new ValidationResult(errors, List.of());
    }

    /** Creates a result from field errors and general errors. */
    public static ValidationResult of(Map<String, String> fieldErrors, List<String> generalErrors) {
        return new ValidationResult(fieldErrors == null ? Map.of() : fieldErrors,
                generalErrors == null ? List.of() : generalErrors);
    }

    public boolean isValid() {
        return fieldErrors.isEmpty() && generalErrors.isEmpty();
    }

    public boolean valid() {
        return isValid();
    }

    public boolean hasErrors() {
        return !isValid();
    }

    public Map<String, String> fieldErrors() {
        return fieldErrors;
    }

    public List<String> generalErrors() {
        return generalErrors;
    }

    /** General errors plus field errors in field insertion order. */
    public List<String> errors() {
        List<String> all = new ArrayList<>(generalErrors);
        all.addAll(fieldErrors.values());
        return all;
    }

    public List<String> allErrors() {
        return errors();
    }

    public List<String> messages() {
        return errors();
    }

    public String firstError() {
        if (!generalErrors.isEmpty()) {
            return generalErrors.get(0);
        }
        return fieldErrors.values().stream().findFirst().orElse(null);
    }

    /** Returns a new result with an additional field error. */
    public ValidationResult withFieldError(String fieldId, String message) {
        LinkedHashMap<String, String> errors = new LinkedHashMap<>(fieldErrors);
        if (fieldId != null && message != null && !message.isBlank()) {
            errors.put(fieldId, message);
        }
        return new ValidationResult(errors, generalErrors);
    }

    /** Returns a new result with an additional general error. */
    public ValidationResult withError(String message) {
        List<String> general = new ArrayList<>(generalErrors);
        if (message != null && !message.isBlank()) {
            general.add(message);
        }
        return new ValidationResult(fieldErrors, general);
    }
}
