package net.weichware.jtable.ui;

import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.Window;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Process-wide reference-counted hourglass cursor. While active, all components of visible
 * windows show the wait cursor; the previous cursors are restored when the last operation
 * finishes.
 */
public final class WaitCursor {

    private static final Cursor WAIT = Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR);
    private static final Map<Component, Cursor> PREVIOUS = new IdentityHashMap<>();
    private static int depth;
    private static boolean applied; // accessed only on the EDT

    private WaitCursor() {
    }

    /** Shows the wait cursor until the matching {@link #pop()} call. */
    public static void push() {
        boolean apply;
        synchronized (WaitCursor.class) {
            depth++;
            apply = depth == 1;
        }
        if (apply) {
            scheduleSync();
        }
    }

    /** Releases one wait-cursor request and restores cursors when none remain. */
    public static void pop() {
        boolean restore;
        synchronized (WaitCursor.class) {
            if (depth == 0) {
                return;
            }
            depth--;
            restore = depth == 0;
        }
        if (restore) {
            scheduleSync();
        }
    }

    public static boolean isActive() {
        synchronized (WaitCursor.class) {
            return depth > 0;
        }
    }

    private static void applyWaitCursor(boolean wait) {
        if (wait) {
            List<Component> components = new ArrayList<>();
            for (Window window : Window.getWindows()) {
                if (window.isShowing()) {
                    collectComponents(window, components);
                }
            }
            for (Component component : components) {
                PREVIOUS.putIfAbsent(component, component.getCursor());
            }
            for (Component component : components) {
                try {
                    component.setCursor(WAIT);
                } catch (RuntimeException ignored) {
                    // Component may have been disposed concurrently.
                }
            }
        } else {
            for (Map.Entry<Component, Cursor> entry : PREVIOUS.entrySet()) {
                try {
                    entry.getKey().setCursor(entry.getValue());
                } catch (RuntimeException ignored) {
                    // Component may have been disposed concurrently.
                }
            }
            PREVIOUS.clear();
        }
    }

    private static void collectComponents(Component component, List<Component> out) {
        out.add(component);
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                collectComponents(child, out);
            }
        }
    }

    private static void scheduleSync() {
        if (SwingUtilities.isEventDispatchThread()) {
            syncCursor();
        } else {
            SwingUtilities.invokeLater(WaitCursor::syncCursor);
        }
    }

    /** Reads the current reference count on the EDT so stale queued updates are harmless. */
    private static void syncCursor() {
        boolean wait;
        synchronized (WaitCursor.class) {
            wait = depth > 0;
        }
        if (wait == applied) {
            return;
        }
        applyWaitCursor(wait);
        applied = wait;
    }
}
