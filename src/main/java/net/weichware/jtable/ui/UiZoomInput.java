package net.weichware.jtable.ui;

import javax.swing.SwingUtilities;
import java.awt.AWTEvent;
import java.awt.EventQueue;
import java.awt.Toolkit;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.event.WindowEvent;

/** Process-wide Ctrl+wheel and Ctrl+numpad +/- zoom gestures. */
public final class UiZoomInput {

    private static final int EXTRA_MODIFIERS = InputEvent.ALT_DOWN_MASK | InputEvent.META_DOWN_MASK
            | InputEvent.SHIFT_DOWN_MASK;

    private final UiZoom zoom;
    private final WheelAccumulator wheel = new WheelAccumulator();

    UiZoomInput(UiZoom zoom) {
        this.zoom = zoom;
    }

    /** Installs the event filter on the current toolkit event queue. Call on the EDT. */
    public static UiZoomInput install(UiZoom zoom) {
        UiZoomInput input = new UiZoomInput(zoom);
        Toolkit.getDefaultToolkit().getSystemEventQueue().push(new EventQueue() {
            @Override
            protected void dispatchEvent(AWTEvent event) {
                if (!input.handle(event)) {
                    super.dispatchEvent(event);
                }
            }
        });
        return input;
    }

    /** Returns the zoom-level delta for a key press, or zero when the event is not a zoom gesture. */
    static int keyDelta(KeyEvent event) {
        if (event.getID() != KeyEvent.KEY_PRESSED || !isCtrlOnly(event)) {
            return 0;
        }
        if (event.getKeyCode() == KeyEvent.VK_ADD) {
            return 1;
        }
        if (event.getKeyCode() == KeyEvent.VK_SUBTRACT) {
            return -1;
        }
        return 0;
    }

    static boolean isWheelGesture(MouseWheelEvent event) {
        return event.getID() == MouseWheelEvent.MOUSE_WHEEL && isCtrlOnly(event);
    }

    private static boolean isCtrlOnly(InputEvent event) {
        return event.isControlDown() && (event.getModifiersEx() & EXTRA_MODIFIERS) == 0;
    }

    private boolean handle(AWTEvent event) {
        if (event instanceof KeyEvent keyEvent) {
            int delta = keyDelta(keyEvent);
            if (delta == 0) {
                return false;
            }
            keyEvent.consume();
            zoom.step(delta);
            return true;
        }
        if (event instanceof WindowEvent windowEvent && windowEvent.getID() == WindowEvent.WINDOW_OPENED) {
            java.awt.Window window = windowEvent.getWindow();
            SwingUtilities.invokeLater(() -> {
                UiSizing.registerAutoPack(window);
                UiSizing.clampToScreen(window);
            });
            return false;
        }
        if (event instanceof MouseWheelEvent wheelEvent) {
            if (!isWheelGesture(wheelEvent)) {
                wheel.reset();
                return false;
            }
            wheelEvent.consume();
            int steps = wheel.steps(wheelEvent);
            if (steps != 0) {
                // A negative wheel rotation (wheel up) advances to a larger zoom level.
                zoom.step(-steps);
            }
            return true;
        }
        return false;
    }

    /** Accumulates fractional high-resolution wheel movement into discrete detents. */
    static final class WheelAccumulator {
        private double remainder;
        private int direction;

        int steps(MouseWheelEvent event) {
            double rotation = event.getPreciseWheelRotation();
            if (!Double.isFinite(rotation) || rotation == 0.0) {
                rotation = event.getWheelRotation();
            }
            if (rotation == 0.0) {
                return 0;
            }
            int nextDirection = rotation < 0 ? -1 : 1;
            if (nextDirection != direction) {
                direction = nextDirection;
                remainder = 0.0;
            }
            remainder += rotation;
            int steps = (int) remainder;
            remainder -= steps;
            return steps;
        }

        void reset() {
            remainder = 0.0;
            direction = 0;
        }
    }
}
