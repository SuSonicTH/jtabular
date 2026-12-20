package net.weichware.jtable.io;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PushbackReader;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;

/**
 * Streaming, quote-aware CSV tokenizer. Returns value + quoted flag, strips a leading
 * UTF-8/UTF-16 BOM character, supports doubled quotes (and optional backslash escapes),
 * CRLF/LF/CR, quoted newlines and skips completely blank lines.
 */
public final class CsvReader implements AutoCloseable {

    private final PushbackReader reader;
    private final char delimiter;
    private final char quote;
    private final boolean backslashEscape;
    private boolean bomChecked;

    public CsvReader(Reader reader, char delimiter, char quote, boolean backslashEscape) {
        this.reader = new PushbackReader(new BufferedReader(reader), 2);
        this.delimiter = delimiter;
        this.quote = quote;
        this.backslashEscape = backslashEscape;
    }

    /** Reads the next non-blank row, or null at end of input. */
    public List<CsvField> nextRow() throws IOException {
        List<CsvField> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        boolean inQuotes = false;
        boolean afterClosingQuote = false;
        boolean sawAnyChar = false;
        boolean sawDelimiter = false;

        while (true) {
            int raw = readChar();
            if (raw == -1) {
                if (inQuotes) {
                    throw new IOException("Unterminated quoted field");
                }
                if (!sawAnyChar && row.isEmpty()) {
                    return null;
                }
                if (afterClosingQuote || sawAnyChar || sawDelimiter) {
                    row.add(new CsvField(field.toString(), quoted));
                }
                return row;
            }
            char ch = (char) raw;
            sawAnyChar = true;

            if (inQuotes) {
                if (backslashEscape && ch == '\\') {
                    int next = reader.read();
                    if (next == -1) {
                        throw new IOException("Unterminated escape in quoted field");
                    }
                    field.append((char) next);
                } else if (ch == quote) {
                    int next = reader.read();
                    if (next == quote) {
                        field.append(quote);
                    } else {
                        inQuotes = false;
                        afterClosingQuote = true;
                        if (next != -1) {
                            reader.unread(next);
                        }
                    }
                } else {
                    field.append(ch);
                }
                continue;
            }

            if (afterClosingQuote) {
                if (ch == delimiter) {
                    row.add(new CsvField(field.toString(), true));
                    field.setLength(0);
                    quoted = false;
                    afterClosingQuote = false;
                    sawDelimiter = true;
                } else if (ch == '\r' || ch == '\n') {
                    consumeLineFeedAfterCr(ch);
                    row.add(new CsvField(field.toString(), true));
                    return row;
                } else if (Character.isWhitespace(ch)) {
                    // Tolerate whitespace after a closing quote.
                } else {
                    throw new IOException("Unexpected character after closing quote: '" + ch + "'");
                }
                continue;
            }

            if (ch == quote && field.length() == 0 && !quoted) {
                inQuotes = true;
                quoted = true;
            } else if (ch == delimiter) {
                row.add(new CsvField(field.toString(), quoted));
                field.setLength(0);
                quoted = false;
                sawDelimiter = true;
            } else if (ch == '\r' || ch == '\n') {
                consumeLineFeedAfterCr(ch);
                if (!sawDelimiter && row.isEmpty() && field.length() == 0 && !quoted) {
                    // Skip completely blank line.
                    sawAnyChar = false;
                    continue;
                }
                row.add(new CsvField(field.toString(), quoted));
                return row;
            } else {
                field.append(ch);
            }
        }
    }

    private int readChar() throws IOException {
        int raw = reader.read();
        if (!bomChecked) {
            bomChecked = true;
            if (raw == 0xFEFF) {
                raw = reader.read();
            }
        }
        return raw;
    }

    private void consumeLineFeedAfterCr(char ch) throws IOException {
        if (ch == '\r') {
            int next = reader.read();
            if (next != -1 && next != '\n') {
                reader.unread(next);
            }
        }
    }

    @Override
    public void close() throws IOException {
        reader.close();
    }
}
