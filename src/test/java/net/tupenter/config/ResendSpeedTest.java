package net.tupenter.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResendSpeedTest {

    @Test
    void onceATickIsHalfway() {
        assertEquals(ResendSpeed.max(), 2 * ResendSpeed.positionOf(1), "the middle of the slider");
        assertEquals(1, ResendSpeed.speedAt(ResendSpeed.max() / 2));
        assertEquals(ResendSpeed.SLOWEST, ResendSpeed.speedAt(0));
        assertEquals(ResendSpeed.FASTEST, ResendSpeed.speedAt(ResendSpeed.max()));
    }

    @Test
    void theSlowHalfWaitsAndTheFastHalfRepeats() {
        assertEquals(1, ResendSpeed.sendsPerFiring(-4));
        assertEquals(3, ResendSpeed.ticksBetween(-4), "one send every 4 ticks: 3 idle between");
        assertEquals(1, ResendSpeed.sendsPerFiring(1));
        assertEquals(0, ResendSpeed.ticksBetween(1));
        assertEquals(5, ResendSpeed.sendsPerFiring(5));
        assertEquals(0, ResendSpeed.ticksBetween(5));
    }

    @Test
    void theSliderGetsFasterAllTheWayAcross() {
        double last = 0;
        for (int position = 0; position <= ResendSpeed.max(); position++) {
            int speed = ResendSpeed.speedAt(position);
            double perSecond = speed > 0 ? speed * 20.0 : 20.0 / -speed;
            assertTrue(perSecond > last, "position " + position + " is faster than the one before");
            last = perSecond;
            assertEquals(position, ResendSpeed.positionOf(speed), "every stop maps back to itself");
        }
    }

    @Test
    void anOffStepSpeedLandsOnTheNearestStop() {
        // 1 per 7 ticks is 2.86/s: nearer 1 per 8 (2.5/s) than 1 per 6 (3.33/s) as a ratio
        assertEquals(-8, ResendSpeed.speedAt(ResendSpeed.positionOf(-7)));
        assertEquals(-200, ResendSpeed.speedAt(ResendSpeed.positionOf(-5000)));
        assertEquals(20, ResendSpeed.speedAt(ResendSpeed.positionOf(500)));
    }

    @Test
    void outOfRangeAndEveryTickSpellingsNormalize() {
        assertEquals(1, ResendSpeed.normalize(0));
        assertEquals(1, ResendSpeed.normalize(-1), "one send every 1 tick is once a tick");
        assertEquals(ResendSpeed.SLOWEST, ResendSpeed.normalize(-9999));
        assertEquals(ResendSpeed.FASTEST, ResendSpeed.normalize(9999));
        assertEquals(-7, ResendSpeed.normalize(-7), "values between stops are kept until the slider saves");
    }

    @Test
    void anOlderConfigKeepsItsPace() {
        assertEquals(1, ResendSpeed.fromLegacy(0, 1), "the old defaults");
        assertEquals(-5, ResendSpeed.fromLegacy(4, 1), "Batch Delay 4 fired every 5 ticks");
        assertEquals(3, ResendSpeed.fromLegacy(0, 3), "Sends Per Tick 3");
        assertEquals(-3, ResendSpeed.fromLegacy(2, 6), "both set: the delay was the deliberate slow-down");
        assertEquals(ResendSpeed.SLOWEST, ResendSpeed.fromLegacy(100000, 1));
    }

    @Test
    void labelsSayTheRate() {
        assertEquals("1 per tick (20/s)", ResendSpeed.label(1));
        assertEquals("3 per tick (60/s)", ResendSpeed.label(3));
        assertEquals("1 per 4 ticks (5/s)", ResendSpeed.label(-4));
        assertEquals("1 per 3 ticks (6.7/s)", ResendSpeed.label(-3));
        assertEquals("1 per 20 ticks (every second)", ResendSpeed.label(-20));
        assertEquals("1 per 200 ticks (every 10 s)", ResendSpeed.label(-200));
    }
}
