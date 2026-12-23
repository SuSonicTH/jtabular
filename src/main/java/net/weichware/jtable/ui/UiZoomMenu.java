package net.weichware.jtable.ui;

import javax.swing.ButtonGroup;
import javax.swing.JMenu;
import javax.swing.JRadioButtonMenuItem;
import java.awt.event.KeyEvent;
import java.util.EnumMap;
import java.util.Map;

/** Builds the Zoom submenu and keeps its selected radio item in sync with application zoom. */
public final class UiZoomMenu {

    private UiZoomMenu() {
    }

    public static JMenu create(UiZoom zoom) {
        JMenu menu = new JMenu("Zoom");
        menu.setMnemonic(KeyEvent.VK_Z);
        ButtonGroup group = new ButtonGroup();
        Map<UiZoomLevel, JRadioButtonMenuItem> items = new EnumMap<>(UiZoomLevel.class);
        for (UiZoomLevel level : UiZoomLevel.values()) {
            JRadioButtonMenuItem item = new JRadioButtonMenuItem(level.label(), level == zoom.level());
            item.addActionListener(e -> zoom.setLevel(level));
            group.add(item);
            items.put(level, item);
            menu.add(item);
        }
        zoom.addListener(() -> sync(items, zoom.level()));
        return menu;
    }

    static void sync(Map<UiZoomLevel, JRadioButtonMenuItem> items, UiZoomLevel active) {
        for (Map.Entry<UiZoomLevel, JRadioButtonMenuItem> entry : items.entrySet()) {
            boolean selected = entry.getKey() == active;
            if (entry.getValue().isSelected() != selected) {
                entry.getValue().setSelected(selected);
            }
        }
    }
}
