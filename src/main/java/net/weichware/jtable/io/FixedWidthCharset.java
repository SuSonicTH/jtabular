package net.weichware.jtable.io;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Restricted list of stateless fixed-width character sets. UTF-16 and UTF-32 are deliberately
 * excluded because ordinary text contains zero bytes and they are not stateless without a BOM.
 */
public enum FixedWidthCharset {
    UTF_8("UTF-8", "UTF-8"),
    US_ASCII("US-ASCII", "US-ASCII"),
    ISO_8859_1("ISO-8859-1", "ISO-8859-1"),
    ISO_8859_15("ISO-8859-15", "ISO-8859-15"),
    WINDOWS_1250("windows-1250", "Windows-1250"),
    WINDOWS_1251("windows-1251", "Windows-1251"),
    WINDOWS_1252("windows-1252", "Windows-1252"),
    WINDOWS_1253("windows-1253", "Windows-1253"),
    WINDOWS_1254("windows-1254", "Windows-1254"),
    WINDOWS_1255("windows-1255", "Windows-1255"),
    WINDOWS_1256("windows-1256", "Windows-1256"),
    WINDOWS_1257("windows-1257", "Windows-1257"),
    WINDOWS_1258("windows-1258", "Windows-1258"),
    IBM_437("IBM437", "DOS 437"),
    IBM_850("IBM850", "DOS 850"),
    IBM_037("IBM037", "EBCDIC 037"),
    IBM_500("IBM500", "EBCDIC 500"),
    IBM_1047("IBM1047", "EBCDIC 1047"),
    IBM_1140("IBM1140", "EBCDIC 1140"),
    SHIFT_JIS("Shift_JIS", "Shift-JIS"),
    WINDOWS_31J("windows-31j", "Windows-31J"),
    EUC_JP("EUC-JP", "EUC-JP"),
    EUC_KR("EUC-KR", "EUC-KR"),
    GB18030("GB18030", "GB18030"),
    BIG5("Big5", "Big5");

    private final String charsetName;
    private final String displayName;

    FixedWidthCharset(String charsetName, String displayName) {
        this.charsetName = charsetName;
        this.displayName = displayName;
    }

    public Charset charset() {
        return Charset.forName(charsetName);
    }

    public String charsetName() {
        return charsetName;
    }

    public String displayName() {
        return displayName;
    }

    /** Character sets in this restricted list that are supported by the running JVM. */
    public static List<FixedWidthCharset> available() {
        List<FixedWidthCharset> result = new ArrayList<>();
        for (FixedWidthCharset value : values()) {
            if (Charset.isSupported(value.charsetName)) {
                result.add(value);
            }
        }
        return List.copyOf(result);
    }

    public static FixedWidthCharset fromName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            throw new IllegalArgumentException("Fixed-width character set is required");
        }
        String wanted = rawName.trim();
        for (FixedWidthCharset value : values()) {
            if (!Charset.isSupported(value.charsetName)) {
                continue;
            }
            if (value.name().equalsIgnoreCase(wanted)
                    || value.charsetName.equalsIgnoreCase(wanted)
                    || value.charset().name().equalsIgnoreCase(wanted)) {
                return value;
            }
        }
        throw new IllegalArgumentException("Unsupported fixed-width character set: " + rawName
                + " (supported: " + String.join(", ", available().stream().map(Enum::name).toList()) + ")");
    }

    @Override
    public String toString() {
        return displayName + " (" + charsetName + ")";
    }

    /** Normalized key for case-insensitive lookup. */
    public String key() {
        return charsetName.toLowerCase(Locale.ROOT);
    }
}
