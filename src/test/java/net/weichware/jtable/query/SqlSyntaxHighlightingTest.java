package net.weichware.jtable.query;

import org.fife.ui.rsyntaxtextarea.RSyntaxDocument;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;
import org.fife.ui.rsyntaxtextarea.Theme;
import org.fife.ui.rsyntaxtextarea.Token;
import org.fife.ui.rsyntaxtextarea.TokenTypes;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class SqlSyntaxHighlightingTest {

    @Test
    void editorHighlightsSqlTokensWithTheme() throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            try {
                RSyntaxTextArea editor = new RSyntaxTextArea(8, 80);
                editor.setSyntaxEditingStyle(SyntaxConstants.SYNTAX_STYLE_SQL);
                SqlEditorTheme.apply(editor);
                editor.setText("SELECT 'it''s' \"col\" 42 1.5 -- note\n/* block */ UPDATE t SET x = 1;");
                List<Integer> types = tokenTypes((RSyntaxDocument) editor.getDocument());
                assertThat(types).contains(
                        TokenTypes.RESERVED_WORD,
                        TokenTypes.LITERAL_STRING_DOUBLE_QUOTE,
                        TokenTypes.LITERAL_NUMBER_DECIMAL_INT,
                        TokenTypes.LITERAL_NUMBER_FLOAT,
                        TokenTypes.COMMENT_EOL,
                        TokenTypes.COMMENT_MULTILINE,
                        TokenTypes.IDENTIFIER);
                Color keyword = editor.getSyntaxScheme().getStyle(TokenTypes.RESERVED_WORD).foreground;
                Color comment = editor.getSyntaxScheme().getStyle(TokenTypes.COMMENT_EOL).foreground;
                Color identifier = editor.getSyntaxScheme().getStyle(TokenTypes.IDENTIFIER).foreground;
                assertThat(keyword).isNotNull();
                assertThat(comment).isNotNull();
                assertThat(identifier).isNotNull();
                assertThat(keyword).isNotEqualTo(identifier);
                assertThat(comment).isNotEqualTo(identifier);

                // Malformed and empty input must not throw from the editor or highlighter.
                editor.setText("");
                assertThat(tokenTypes((RSyntaxDocument) editor.getDocument())).isEmpty();
                editor.setText("SELECT 'unterminated");
                assertThat(tokenTypes((RSyntaxDocument) editor.getDocument()))
                        .contains(TokenTypes.LITERAL_CHAR);

                SqlEditorTheme.apply(editor);
                assertThat(editor.getBackground()).isNotNull();
                assertThat(editor.getForeground()).isNotNull();
            } catch (Throwable t) {
                failure.set(t);
            }
        });
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
    }

    @Test
    void darkThemeResourceLoads() throws Exception {
        try (var in = SqlSyntaxHighlightingTest.class.getResourceAsStream(
                "/net/weichware/jtable/query/sql-dark.xml")) {
            assertThat(in).isNotNull();
            assertThat(Theme.load(in)).isNotNull();
        }
    }

    private static List<Integer> tokenTypes(RSyntaxDocument document) {
        List<Integer> types = new ArrayList<>();
        int lines = document.getDefaultRootElement().getElementCount();
        for (int line = 0; line < lines; line++) {
            Token token = document.getTokenListForLine(line);
            while (token != null && token.isPaintable()) {
                types.add(token.getType());
                token = token.getNextToken();
            }
        }
        return types;
    }
}
