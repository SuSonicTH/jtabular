package net.weichware.jtable.diff;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** Unambiguous encoding and separately stored sort components for normalized composite keys. */
public final class DiffKeyCodec {

    private DiffKeyCodec() {
    }

    /**
     * Encodes key component tokens as length-prefixed, NULL-tagged components so arbitrary
     * token text (including separator characters) cannot make two keys collide.
     */
    public static String encode(List<String> components) {
        StringBuilder out = new StringBuilder();
        for (String component : components) {
            if (component == null) {
                out.append("N;");
            } else {
                out.append('V').append(component.length()).append(':').append(component).append(';');
            }
        }
        return out.toString();
    }

    public static List<String> decode(String encoded) {
        List<String> result = new ArrayList<>();
        if (encoded == null) {
            return result;
        }
        int i = 0;
        while (i < encoded.length()) {
            char tag = encoded.charAt(i++);
            if (tag == 'N') {
                if (i < encoded.length() && encoded.charAt(i) == ';') {
                    i++;
                }
                result.add(null);
            } else if (tag == 'V') {
                int colon = encoded.indexOf(':', i);
                if (colon < 0) {
                    result.add(encoded.substring(i));
                    break;
                }
                int length;
                try {
                    length = Integer.parseInt(encoded.substring(i, colon));
                } catch (NumberFormatException e) {
                    result.add(encoded.substring(i));
                    break;
                }
                int start = colon + 1;
                int end = Math.min(encoded.length(), start + length);
                result.add(encoded.substring(start, end));
                i = end;
                if (i < encoded.length() && encoded.charAt(i) == ';') {
                    i++;
                }
            } else {
                result.add(encoded.substring(i));
                break;
            }
        }
        return result;
    }

    /**
     * Sortable representation of one key component: null sorts first ("0"), non-null values
     * are "1" followed by unsigned lowercase hex of their UTF-8 bytes. Hex lexical order is
     * exactly unsigned bytewise UTF-8 order, independent of database collation.
     */
    public static String sortComponent(String token) {
        if (token == null) {
            return "0";
        }
        return "1" + HexFormat.of().formatHex(token.getBytes(StandardCharsets.UTF_8));
    }

    /** Human-readable rendering of one decoded key component for prompts/tests. */
    public static String readableComponent(String token) {
        return token == null ? "(null)" : token;
    }
}
