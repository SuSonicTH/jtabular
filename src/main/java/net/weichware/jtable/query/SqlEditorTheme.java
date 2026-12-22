package net.weichware.jtable.query;

import com.formdev.flatlaf.FlatLaf;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.Style;
import org.fife.ui.rsyntaxtextarea.Theme;
import org.fife.ui.rsyntaxtextarea.TokenTypes;

import javax.swing.UIManager;
import java.awt.Color;
import java.io.IOException;
import java.io.InputStream;

/**
 * Loads the SQL editor theme matching the active FlatLaf light/dark look and feel.
 * Editor background, caret, selection and default text colors are synchronized with
 * FlatLaf UI values so the console blends into the surrounding window.
 */
final class SqlEditorTheme {

    private static final String LIGHT_THEME = "/net/weichware/jtable/query/sql-light.xml";
    private static final String DARK_THEME = "/net/weichware/jtable/query/sql-dark.xml";

    private SqlEditorTheme() {
    }

    static void apply(RSyntaxTextArea editor) {
        Theme theme = load(FlatLaf.isLafDark());
        if (editor.getFont() != null) {
            theme.baseFont = editor.getFont();
        }
        Color background = UIManager.getColor("TextArea.background");
        if (background != null) {
            theme.bgColor = background;
        }
        Color foreground = UIManager.getColor("TextArea.foreground");
        if (foreground != null) {
            style(theme, TokenTypes.IDENTIFIER).foreground = foreground;
            style(theme, TokenTypes.WHITESPACE).foreground = foreground;
        }
        Color caret = UIManager.getColor("TextArea.caretForeground");
        if (caret != null) {
            theme.caretColor = caret;
        }
        Color selection = UIManager.getColor("TextArea.selectionBackground");
        if (selection != null) {
            theme.selectionBG = selection;
            theme.useSelectionFG = false;
        }
        theme.apply(editor);
        editor.setAntiAliasingEnabled(true);
    }

    private static Style style(Theme theme, int tokenType) {
        Style style = theme.scheme.getStyle(tokenType);
        if (style == null) {
            style = new Style();
            theme.scheme.setStyle(tokenType, style);
        }
        return style;
    }

    private static Theme load(boolean dark) {
        String resource = dark ? DARK_THEME : LIGHT_THEME;
        try (InputStream in = SqlEditorTheme.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing SQL editor theme resource: " + resource);
            }
            return Theme.load(in);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load SQL editor theme: " + resource, e);
        }
    }
}
