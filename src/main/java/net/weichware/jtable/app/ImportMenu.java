package net.weichware.jtable.app;

import javax.swing.JMenu;
import javax.swing.JMenuItem;

/** File → Import submenu and its action items. */
final class ImportMenu {

    final JMenu menu = new JMenu("Import");
    final JMenuItem csvItem = new JMenuItem("CSV/TSV…");
    final JMenuItem fixedWidthItem = new JMenuItem("Fixed width…");
    final JMenuItem autoItem = new JMenuItem("Auto-detect…");
    final JMenuItem jsonItem = new JMenuItem("JSON/NDJSON…");
    final JMenuItem xlsxItem = new JMenuItem("XLSX…");
    final JMenuItem sqlItem = new JMenuItem("SQL Script…");
    final JMenuItem foreignItem = new JMenuItem("From Database…");

    ImportMenu(Runnable csvAction, Runnable fixedWidthAction, Runnable autoAction, Runnable jsonAction,
               Runnable xlsxAction, Runnable sqlAction, Runnable foreignAction) {
        menu.setMnemonic(java.awt.event.KeyEvent.VK_I);
        csvItem.addActionListener(e -> csvAction.run());
        fixedWidthItem.addActionListener(e -> fixedWidthAction.run());
        autoItem.addActionListener(e -> autoAction.run());
        jsonItem.addActionListener(e -> jsonAction.run());
        xlsxItem.addActionListener(e -> xlsxAction.run());
        sqlItem.addActionListener(e -> sqlAction.run());
        foreignItem.addActionListener(e -> foreignAction.run());
        menu.add(csvItem);
        menu.add(fixedWidthItem);
        menu.add(autoItem);
        menu.add(jsonItem);
        menu.add(xlsxItem);
        menu.add(sqlItem);
        menu.add(foreignItem);
    }
}
