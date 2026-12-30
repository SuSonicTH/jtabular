package net.weichware.jtable.ui;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** Guards the UX plan's UI conventions with an allowlist for intentional exceptions. */
class UiConventionTest {

    private static final Path ROOT = Path.of("src/main/java/net/weichware/jtable");
    private static final List<String> ALLOWED_FILES = List.of(
            "ui/UiSizing.java", "ui/ThemeColors.java", "ui/Dialogs.java", "ui/DialogButtons.java",
            "ui/WrapLayout.java", "ui/StyleRuleEditorPanel.java", "ui/DocumentationPanel.java",
            "diff/DiffPalette.java", "grid/HeaderRenderer.java", "grid/TableTab.java",
            "pivot/PivotTab.java", "app/AppErrorHandler.java", "app/Main.java");

    @Test
    void uiPackagesAvoidRawSizingChromeColorsAndPromptDialogs() throws IOException {
        Pattern rawConfirmOrInput = Pattern.compile(
                "JOptionPane\\.(showConfirmDialog|showInputDialog|showOptionDialog)\\s*\\(");
        Pattern rawDimension = Pattern.compile("new\\s+(?:java\\.awt\\.)?Dimension\\s*\\(");
        Pattern rawRowHeight = Pattern.compile("(?<!UiSizing\\.)setRowHeight\\s*\\(");
        Pattern rawColor = Pattern.compile("new\\s+(?:java\\.awt\\.)?Color\\s*\\(");
        Pattern rawMessageDialog = Pattern.compile("JOptionPane\\.showMessageDialog\\s*\\(");
        List<String> violations = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(ROOT)) {
            for (Path file : stream.filter(p -> p.toString().endsWith(".java")).toList()) {
                String relative = ROOT.relativize(file).toString().replace('\\', '/');
                if (ALLOWED_FILES.contains(relative)) {
                    continue;
                }
                String source = Files.readString(file);
                if (rawConfirmOrInput.matcher(source).find()) {
                    violations.add(relative + ": raw JOptionPane confirm/input/option dialog");
                }
                if (rawRowHeight.matcher(source).find()) {
                    violations.add(relative + ": raw setRowHeight (use UiSizing/TableSupport)");
                }
                if (rawDimension.matcher(source).find()) {
                    violations.add(relative + ": raw new Dimension (use UiSizing.dimension)");
                }
                if (rawColor.matcher(source).find()) {
                    violations.add(relative + ": raw new Color (use ThemeColors/UI keys)");
                }
                if (rawMessageDialog.matcher(source).find()) {
                    violations.add(relative + ": raw JOptionPane message dialog (use Dialogs helpers)");
                }
            }
        }
        assertThat(violations).isEmpty();
    }
}
