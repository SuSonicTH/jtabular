package net.weichware.jtable.ui;

import org.junit.jupiter.api.Test;

import javax.swing.JPanel;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseWheelEvent;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class UiZoomTest {

    @Test
    void ladderMatchesRequestedStepsInAscendingOrder() {
        assertThat(UiZoomLevel.values())
                .extracting(UiZoomLevel::percent)
                .containsExactly(50, 67, 75, 80, 90, 100, 110, 125, 150, 175, 200);
        assertThat(UiZoomLevel.DEFAULT).isEqualTo(UiZoomLevel.Z100);
    }

    @Test
    void steppingStopsAtBothEndsWithoutWrapping() {
        assertThat(UiZoomLevel.Z100.shift(0)).isEqualTo(UiZoomLevel.Z100);
        assertThat(UiZoomLevel.Z100.shift(1)).isEqualTo(UiZoomLevel.Z110);
        assertThat(UiZoomLevel.Z100.shift(-1)).isEqualTo(UiZoomLevel.Z90);
        assertThat(UiZoomLevel.Z100.shift(100)).isEqualTo(UiZoomLevel.Z200);
        assertThat(UiZoomLevel.Z100.shift(-100)).isEqualTo(UiZoomLevel.Z50);
        assertThat(UiZoomLevel.Z200.higher()).isEmpty();
        assertThat(UiZoomLevel.Z50.lower()).isEmpty();
    }

    @Test
    void fullUpAndDownSequencesUseTheLadder() {
        UiZoomLevel level = UiZoomLevel.Z100;
        List<Integer> up = new ArrayList<>();
        while (level.higher().isPresent()) {
            level = level.higher().orElseThrow();
            up.add(level.percent());
        }
        assertThat(up).containsExactly(110, 125, 150, 175, 200);

        level = UiZoomLevel.Z100;
        List<Integer> down = new ArrayList<>();
        while (level.lower().isPresent()) {
            level = level.lower().orElseThrow();
            down.add(level.percent());
        }
        assertThat(down).containsExactly(90, 80, 75, 67, 50);
    }

    @Test
    void persistedZoomParsesOnlySupportedPercentages() {
        assertThat(UiZoomLevel.parseStored("125")).isEqualTo(UiZoomLevel.Z125);
        assertThat(UiZoomLevel.parseStored(" 67% ")).isEqualTo(UiZoomLevel.Z67);
        assertThat(UiZoomLevel.parseStored(null)).isEqualTo(UiZoomLevel.Z100);
        assertThat(UiZoomLevel.parseStored("")).isEqualTo(UiZoomLevel.Z100);
        assertThat(UiZoomLevel.parseStored("115")).isEqualTo(UiZoomLevel.Z100);
        assertThat(UiZoomLevel.parseStored("1.25")).isEqualTo(UiZoomLevel.Z100);
    }

    @Test
    void ctrlNumpadPlusAndMinusMapToHigherAndLowerLevels() {
        JPanel source = new JPanel();
        assertThat(UiZoomInput.keyDelta(key(source, KeyEvent.VK_ADD, InputEvent.CTRL_DOWN_MASK))).isEqualTo(1);
        assertThat(UiZoomInput.keyDelta(key(source, KeyEvent.VK_SUBTRACT, InputEvent.CTRL_DOWN_MASK))).isEqualTo(-1);
        assertThat(UiZoomInput.keyDelta(key(source, KeyEvent.VK_ADD, 0))).isZero();
        assertThat(UiZoomInput.keyDelta(key(source, KeyEvent.VK_EQUALS, InputEvent.CTRL_DOWN_MASK))).isZero();
        assertThat(UiZoomInput.keyDelta(key(source, KeyEvent.VK_ADD,
                InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK))).isZero();
        KeyEvent release = new KeyEvent(source, KeyEvent.KEY_RELEASED, 0, InputEvent.CTRL_DOWN_MASK,
                KeyEvent.VK_ADD, KeyEvent.CHAR_UNDEFINED);
        assertThat(UiZoomInput.keyDelta(release)).isZero();
    }

    @Test
    void ctrlWheelIsAZoomGestureAndPlainWheelIsNot() {
        JPanel source = new JPanel();
        assertThat(UiZoomInput.isWheelGesture(wheel(source, InputEvent.CTRL_DOWN_MASK, -1.0))).isTrue();
        assertThat(UiZoomInput.isWheelGesture(wheel(source, 0, -1.0))).isFalse();
        assertThat(UiZoomInput.isWheelGesture(wheel(source,
                InputEvent.CTRL_DOWN_MASK | InputEvent.ALT_DOWN_MASK, -1.0))).isFalse();
    }

    @Test
    void fractionalWheelMovementAccumulatesIntoWholeDetents() {
        JPanel source = new JPanel();
        UiZoomInput.WheelAccumulator accumulator = new UiZoomInput.WheelAccumulator();
        assertThat(accumulator.steps(wheel(source, InputEvent.CTRL_DOWN_MASK, -0.4))).isZero();
        assertThat(accumulator.steps(wheel(source, InputEvent.CTRL_DOWN_MASK, -0.4))).isZero();
        assertThat(accumulator.steps(wheel(source, InputEvent.CTRL_DOWN_MASK, -0.4))).isEqualTo(-1);
        assertThat(accumulator.steps(wheel(source, InputEvent.CTRL_DOWN_MASK, -0.8))).isEqualTo(-1);
        assertThat(accumulator.steps(wheel(source, InputEvent.CTRL_DOWN_MASK, 1.0))).isEqualTo(1);
        assertThat(accumulator.steps(wheel(source, InputEvent.CTRL_DOWN_MASK, 0.2))).isZero();
        accumulator.reset();
        assertThat(accumulator.steps(wheel(source, InputEvent.CTRL_DOWN_MASK, 0.2))).isZero();
    }

    private static KeyEvent key(JPanel source, int keyCode, int modifiers) {
        return new KeyEvent(source, KeyEvent.KEY_PRESSED, 0, modifiers, keyCode, KeyEvent.CHAR_UNDEFINED);
    }

    private static MouseWheelEvent wheel(JPanel source, int modifiers, double preciseRotation) {
        return new MouseWheelEvent(source, MouseWheelEvent.MOUSE_WHEEL, 0, modifiers, 0, 0, 0, 0, 0, false,
                MouseWheelEvent.WHEEL_UNIT_SCROLL, 1, (int) preciseRotation, preciseRotation);
    }
}
