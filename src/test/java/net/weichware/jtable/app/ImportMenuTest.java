package net.weichware.jtable.app;

import org.junit.jupiter.api.Test;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ImportMenuTest {

    @Test
    void groupsAllImportActionsUnderImportSubmenu() {
        List<String> invoked = new ArrayList<>();
        ImportMenu menu = new ImportMenu(() -> invoked.add("csv"), () -> invoked.add("fixed"),
                () -> invoked.add("auto"), () -> invoked.add("json"), () -> invoked.add("xlsx"),
                () -> invoked.add("sql"), () -> invoked.add("foreign"));

        assertThat(menu.menu.getText()).isEqualTo("Import");
        assertThat(menu.menu.getItemCount()).isEqualTo(7);
        assertThat(menu.menu.getMenuComponents()).extracting(c -> ((javax.swing.JMenuItem) c).getText())
                .containsExactly("CSV/TSV…", "Fixed width…", "Auto-detect…", "JSON/NDJSON…", "XLSX…",
                        "SQL Script…", "From Database…");
        menu.csvItem.doClick();
        menu.fixedWidthItem.doClick();
        menu.autoItem.doClick();
        menu.jsonItem.doClick();
        menu.xlsxItem.doClick();
        menu.sqlItem.doClick();
        menu.foreignItem.doClick();
        assertThat(invoked).containsExactly("csv", "fixed", "auto", "json", "xlsx", "sql", "foreign");
    }

    @Test
    void viewTogglesUseAltEAndAltS() {
        assertThat(MainWindow.TOGGLE_EXPLORER_ACCELERATOR).isEqualTo(
                javax.swing.KeyStroke.getKeyStroke(KeyEvent.VK_E, InputEvent.ALT_DOWN_MASK));
        assertThat(MainWindow.TOGGLE_SQL_CONSOLE_ACCELERATOR).isEqualTo(
                javax.swing.KeyStroke.getKeyStroke(KeyEvent.VK_S, InputEvent.ALT_DOWN_MASK));
    }
}
