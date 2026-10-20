package net.tupenter.config;

/**
 * How fast resending repeats, as one number on one slider: slow at one end
 * (one send every so many ticks), once a tick in the middle, and several
 * sends per tick at the other end.
 *
 * <p>The stored value says what it means: positive is sends per tick (1 is
 * once a tick), negative is one send every that many ticks (-4 is one every
 * 4 ticks). 0 never comes from the slider; in a saved config it means the
 * file predates this setting.
 */
public final class ResendSpeed {

    /** The slider's stops, slowest first. Once a tick sits exactly halfway. */
    static final int[] STEPS = {
            -200, -100, -40, -20, -15, -10, -8, -6, -5, -4, -3, -2,
            1,
            2, 3, 4, 5, 6, 7, 8, 9, 10, 12, 15, 20};

    public static final int DEFAULT = 1;
    public static final int SLOWEST = STEPS[0];
    public static final int FASTEST = STEPS[STEPS.length - 1];

    private ResendSpeed() {
    }

    /** Slider positions run 0..max(); max() / 2 is once a tick. */
    public static int max() {
        return STEPS.length - 1;
    }

    public static int speedAt(int position) {
        return STEPS[Math.max(0, Math.min(max(), position))];
    }

    /** The slider stop closest to {@code speed}, compared as sends per second. */
    public static int positionOf(int speed) {
        double wanted = Math.log(perSecond(normalize(speed)));
        int best = 0;
        for (int i = 1; i < STEPS.length; i++) {
            if (Math.abs(Math.log(perSecond(STEPS[i])) - wanted)
                    < Math.abs(Math.log(perSecond(STEPS[best])) - wanted)) {
                best = i;
            }
        }
        return best;
    }

    /** How many times each firing sends (the batch, that many times over). */
    public static int sendsPerFiring(int speed) {
        return Math.max(1, speed);
    }

    /** Ticks to wait after a firing before the next one. */
    public static int ticksBetween(int speed) {
        return speed < -1 ? -speed - 1 : 0;
    }

    /** In range, and -1 / 0 (both "every tick") spelled 1. */
    public static int normalize(int speed) {
        if (speed >= -1 && speed <= 1) {
            return 1;
        }
        return Math.max(SLOWEST, Math.min(FASTEST, speed));
    }

    /**
     * The speed an older config asked for with its two settings: a Batch
     * Delay of d ticks fired every d + 1 ticks, and Sends Per Tick repeated
     * each firing. When both were set the delay wins: it was the deliberate
     * slow-down.
     */
    public static int fromLegacy(int batchDelay, int sendsPerTick) {
        if (batchDelay > 0) {
            return normalize(-(batchDelay + 1));
        }
        return normalize(Math.max(1, sendsPerTick));
    }

    /** "1 per 4 ticks (5/s)", "1 per tick (20/s)", "3 per tick (60/s)". */
    public static String label(int speed) {
        speed = normalize(speed);
        String amount = speed > 0 ? speed + " per tick" : "1 per " + -speed + " ticks";
        return amount + " (" + rate(speed) + ")";
    }

    /** The same speed in real time: "60/s", "6.7/s", "every second", "every 10 s". */
    public static String rate(int speed) {
        speed = normalize(speed);
        if (speed > 0) {
            return speed * 20 + "/s";
        }
        int ticks = -speed;
        if (ticks % 20 == 0) {
            int seconds = ticks / 20;
            return "every " + (seconds == 1 ? "second" : seconds + " s");
        }
        double perSecond = 20.0 / ticks;
        return (perSecond == Math.rint(perSecond)
                ? String.valueOf((int) perSecond)
                : String.format(java.util.Locale.ROOT, "%.1f", perSecond)) + "/s";
    }

    /** The typed form, as /tupenter settings shows and takes it: "3/tick", "1/tick", "1/4ticks". */
    public static String text(int speed) {
        speed = normalize(speed);
        return speed > 0 ? speed + "/tick" : "1/" + -speed + "ticks";
    }

    /**
     * Read the typed form back: "3/tick" (3 per tick), "1/4ticks" (1 every 4
     * ticks), "1/tick". Spaces and "tick" vs "ticks" don't matter. Null when
     * it isn't one of those shapes or is outside the slider's range.
     */
    public static Integer parse(String input) {
        String s = input.toLowerCase(java.util.Locale.ROOT).replace(" ", "");
        java.util.regex.Matcher perTick = java.util.regex.Pattern.compile("(\\d{1,6})/ticks?").matcher(s);
        if (perTick.matches()) {
            int n = Integer.parseInt(perTick.group(1));
            return n >= 1 && n <= FASTEST ? n : null;
        }
        java.util.regex.Matcher everyN = java.util.regex.Pattern.compile("1/(\\d{1,6})ticks?").matcher(s);
        if (everyN.matches()) {
            int n = Integer.parseInt(everyN.group(1));
            return n >= 1 && n <= -SLOWEST ? (n == 1 ? 1 : -n) : null;
        }
        return null;
    }

    private static double perSecond(int speed) {
        return speed > 0 ? speed * 20.0 : 20.0 / -speed;
    }
}
