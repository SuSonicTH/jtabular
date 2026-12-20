package net.weichware.jtable.m0;

import lombok.Value;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Verifies Lombok annotation processing works under JDK 25 with annotationProcessorPaths. */
class LombokProbeTest {

    @Value
    static class Probe {
        String name;
        int count;
    }

    @Test
    void lombokGeneratesAccessors() {
        Probe probe = new Probe("x", 3);
        assertThat(probe.getName()).isEqualTo("x");
        assertThat(probe.getCount()).isEqualTo(3);
    }
}
