package net.weichware.jtable.config;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Built-in display defaults and setting key names shared by global and file snapshots. */
public final class DisplayDefaults {

    public static final String KEY_NULL_DISPLAY = "display.null";
    public static final String KEY_DATE_FORMAT = "format.date";
    public static final String KEY_TIME_FORMAT = "format.time";
    public static final String KEY_TIMESTAMP_FORMAT = "format.timestamp";
    public static final String KEY_TIMESTAMP_TZ_FORMAT = "format.timestampTz";
    public static final String KEY_DECIMAL_FORMAT = "format.decimal";
    public static final String KEY_BOOLEAN_TRUE = "format.boolean.true";
    public static final String KEY_BOOLEAN_FALSE = "format.boolean.false";
    public static final String KEY_DEFAULT_WIDTH = "display.width";
    public static final String KEY_DEFAULT_ALIGNMENT = "display.alignment";

    public static final Map<String, String> BUILT_IN;

    static {
        Map<String, String> map = new LinkedHashMap<>();
        map.put(KEY_NULL_DISPLAY, "");
        map.put(KEY_DATE_FORMAT, "uuuu-MM-dd");
        map.put(KEY_TIME_FORMAT, "HH:mm:ss");
        map.put(KEY_TIMESTAMP_FORMAT, "uuuu-MM-dd HH:mm:ss");
        map.put(KEY_TIMESTAMP_TZ_FORMAT, "uuuu-MM-dd HH:mm:ssXXX");
        map.put(KEY_DECIMAL_FORMAT, "#,##0.###");
        map.put(KEY_BOOLEAN_TRUE, "true");
        map.put(KEY_BOOLEAN_FALSE, "false");
        map.put(KEY_DEFAULT_WIDTH, "140");
        map.put(KEY_DEFAULT_ALIGNMENT, "DEFAULT");
        BUILT_IN = Collections.unmodifiableMap(map);
    }

    private DisplayDefaults() {
    }

    /** A complete settings snapshot: built-ins overridden by stored values. */
    public static Map<String, String> completeSnapshot(Map<String, String> stored) {
        Map<String, String> result = new LinkedHashMap<>(BUILT_IN);
        if (stored != null) {
            for (String key : BUILT_IN.keySet()) {
                String value = stored.get(key);
                if (value != null) {
                    result.put(key, value);
                }
            }
        }
        return Collections.unmodifiableMap(result);
    }
}
