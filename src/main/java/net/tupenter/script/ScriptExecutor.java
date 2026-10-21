package net.tupenter.script;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.function.IntSupplier;

/**
 * Tick-driven script scheduler (docs/SCRIPTING_DESIGN.md §2, §2.5).
 *
 * Scripts drain FIFO under a shared per-tick send budget; a script that hits
 * a {@code #wait} parks for that many ticks WITHOUT blocking the scripts
 * behind it. Lazy scripts evaluate each statement as it's pulled — that's
 * the whole point of #wait — and a runtime evaluation error stops just that
 * script (sends already made stay sent).
 *
 * Overlap policy: {@link #submit} (chat/ad-hoc) always stacks — re-running the
 * same line starts another concurrent instance, bounded only by the concurrency
 * cap (so two relative-coord /randomfills at different spots both run).
 * {@link #trySubmit} (tick scripts) instead treats a running same-source
 * instance as success, so a waiting tick script isn't stacked every tick.
 */
public final class ScriptExecutor {

    /** Bridge to the Minecraft client; the executor itself stays MC-free. */
    public interface PacketSender {
        void sendCommand(String command);

        void sendChat(String message);

        void error(String message);

        /**
         * A running script died. {@code originalLine} is what it was started
         * from (a tick script's body) and {@code customCommand} the custom
         * command whose body failed, or null, so the client can offer to
         * open the right editor.
         */
        default void scriptError(String message, String originalLine, String customCommand) {
            error(message);
        }

        /** Local info line (e.g. a #set notice from a lazy script). */
        void info(String message);
    }

    public interface Limits {
        int maxCommandsPerTick();

        int maxCommandsPerScript();

        int maxConcurrentScripts();
    }

    /** Convenience for wiring limits from config fields. */
    public static Limits limits(IntSupplier perTick, IntSupplier perScript, IntSupplier concurrent) {
        return new Limits() {
            @Override
            public int maxCommandsPerTick() {
                return Math.max(1, perTick.getAsInt());
            }

            @Override
            public int maxCommandsPerScript() {
                return Math.max(1, perScript.getAsInt());
            }

            @Override
            public int maxConcurrentScripts() {
                return Math.max(1, concurrent.getAsInt());
            }
        };
    }

    /** Ticks the silence window stays open after a #silent script's last send,
     * so feedback that arrives a moment later is still suppressed. */
    private static final int SILENCE_GRACE_TICKS = 10;

    private final PacketSender sender;
    private final Limits limits;
    private final Deque<Instance> running = new ArrayDeque<>();
    private int budgetUsedThisTick;
    private int silenceGraceTicks;
    /** True for exactly the duration of sending a #silent statement (see isSendingSilently). */
    private boolean sendingSilently;
    private long clock; // last world game-time seen — the gametime #wait clock
    private int nextId = 1; // per-session id assigned to each running instance ("PID")

    public ScriptExecutor(PacketSender sender, Limits limits) {
        this.sender = sender;
        this.limits = limits;
    }

    /**
     * Queues a script and immediately drains as much of it as this tick's
     * remaining budget allows, so small scripts behave exactly like the old
     * synchronous path. Stacks: re-running the same line starts another
     * concurrent instance (bounded by the concurrency cap), rather than
     * restarting the running one.
     */
    public void submit(Script script) {
        if (userInstanceCount() >= limits.maxConcurrentScripts()) {
            sender.error("Too many scripts running (" + limits.maxConcurrentScripts() + "). Use /tupenter abort or wait for them to finish.");
            return;
        }

        if (!script.isLazy() && script.statements().size() > limits.maxCommandsPerScript()) {
            sender.error("Script would send " + script.statements().size() + " commands (limit " + limits.maxCommandsPerScript() + ").");
            return;
        }

        running.addLast(new Instance(script, nextId++));
        drain(clock);
    }

    /**
     * Like {@link #submit} but silently refuses instead of reporting — for
     * tick scripts, which retry next tick anyway and must never spam chat.
     * A same-source instance still running (e.g. parked at a #wait) counts
     * as success, so waiting tick scripts don't stack.
     *
     * @return false when a cap refused the script
     */
    public boolean trySubmit(Script script) {
        for (Instance instance : running) {
            if (instance.script.originalLine().equals(script.originalLine())) {
                script.source().close();
                return true; // already running — resubmitting would stack it
            }
        }
        if (!script.isLazy() && script.statements().size() > limits.maxCommandsPerScript()) {
            return false;
        }
        // Tick scripts run as ONE persistent lazy #while(true) loop each. They
        // take id 0 — kept out of runningInfos() (shown via the client's tick
        // pid registry instead) and exempt from the concurrency cap, which is
        // for interactive ad-hoc scripts; the armed tick count is the user's to
        // manage in Mod Menu.
        running.addLast(new Instance(script, 0));
        drain(clock);
        return true;
    }

    /**
     * Called once per client tick with the current world game-time
     * ({@code level.getGameTime()}) — the gametime #wait clock. Because it's
     * world time, a gametime wait speeds up under /tick sprint, freezes under
     * /tick freeze, and pauses when the world is paused; it does NOT track
     * /time set|add (that only moves the day-time, not elapsed ticks).
     */
    public void tick(long gameTime) {
        this.clock = gameTime;
        budgetUsedThisTick = 0;
        if (silenceGraceTicks > 0) {
            silenceGraceTicks--;
        }
        drain(gameTime);
    }

    /** Test/fallback tick: advances the game-time clock by one. */
    public void tick() {
        tick(clock + 1);
    }

    public void abortAll() {
        running.forEach(Instance::close);
        running.clear();
        silenceGraceTicks = 0;
    }

    /**
     * Stop the instances YOU started — ad-hoc lines and #pid ones — and leave
     * the persistent tick loops alone.
     *
     * <p>The split is the same one the concurrency cap already uses: a tick loop
     * runs under id 0, everything a person typed has a real id. Aborting is
     * usually "stop what I just set off", and taking the armed HUDs down with it
     * is a much bigger hammer than the situation asks for.
     *
     * @return how many were stopped
     */
    public int abortUserInstances() {
        int stopped = 0;
        for (java.util.Iterator<Instance> it = running.iterator(); it.hasNext(); ) {
            Instance instance = it.next();
            if (instance.id != 0) {
                instance.close();
                it.remove();
                stopped++;
            }
        }
        if (running.isEmpty()) {
            silenceGraceTicks = 0;
        }
        return stopped;
    }

    /** How many persistent tick loops (id 0) are live. */
    public int tickLoopCount() {
        int count = 0;
        for (Instance instance : running) {
            if (instance.id == 0) {
                count++;
            }
        }
        return count;
    }

    /**
     * True shortly after a #silent statement was sent — the window in which
     * its server feedback arrives and gets suppressed.
     */
    public boolean isSilenceActive() {
        return silenceGraceTicks > 0;
    }

    /**
     * True only while a #silent statement is being sent. A client-side
     * command (another mod's, or Tupenter's own) runs right there, inside the
     * send, and prints straight into chat with no server reply to catch, so
     * this is the moment its output can be held back.
     */
    public boolean isSendingSilently() {
        return sendingSilently;
    }

    public boolean isIdle() {
        return running.isEmpty();
    }

    public int runningCount() {
        return running.size();
    }

    /** A running instance's id ("PID"), source preview and wait state — for /tupenter running and the HUD. */
    public record RunningInfo(int id, String preview, String state) {
        /** "id 3  /randomfill … — active" — the plain-text form used by the HUD. */
        public String line() {
            return "id " + id + "  " + preview + " — " + state;
        }
    }

    /** One entry per user-facing running instance (ephemeral tick instances excluded), in run order. */
    public java.util.List<RunningInfo> runningInfos() {
        java.util.List<RunningInfo> out = new java.util.ArrayList<>();
        for (Instance instance : running) {
            if (instance.id == 0) {
                continue; // ephemeral tick-script instance — represented by its tick pid instead
            }
            String state;
            if (instance.waitUntilGameTime > clock) {
                state = "waiting " + (instance.waitUntilGameTime - clock) + "t";
            } else if (instance.waitUntilMillis > System.currentTimeMillis()) {
                long secs = Math.max(0, (instance.waitUntilMillis - System.currentTimeMillis() + 999) / 1000);
                state = "waiting " + secs + "s (realtime)";
            } else {
                state = "active";
            }
            out.add(new RunningInfo(instance.id, preview(instance.script.originalLine()), state));
        }
        return out;
    }

    /** Aborts just the running instance with the given id (its "PID"); true if one was found. */
    public boolean abort(int id) {
        for (Iterator<Instance> iterator = running.iterator(); iterator.hasNext(); ) {
            Instance instance = iterator.next();
            if (instance.id == id) {
                instance.close();
                iterator.remove();
                return true;
            }
        }
        return false;
    }

    /**
     * Reserves a unique, small user-facing id. The client uses this to give a
     * stable session pid to an armed tick script — drawn from the same counter
     * as instance ids so an {@code /tupenter abort N} number is never ambiguous.
     */
    public int reservePid() {
        return nextId++;
    }

    /**
     * Aborts every running instance whose source line matches — including the
     * ephemeral id-0 tick instances — e.g. when a tick script is switched off.
     *
     * @return how many instances were stopped
     */
    public int abortSource(String originalLine) {
        int removed = 0;
        for (Iterator<Instance> iterator = running.iterator(); iterator.hasNext(); ) {
            Instance instance = iterator.next();
            if (instance.script.originalLine().equals(originalLine)) {
                instance.close();
                iterator.remove();
                removed++;
            }
        }
        return removed;
    }

    /** True while any instance (tick loops included) has this exact source line. */
    public boolean isRunningSource(String originalLine) {
        for (Instance instance : running) {
            if (instance.script.originalLine().equals(originalLine)) {
                return true;
            }
        }
        return false;
    }

    /** Ad-hoc/#pid instances (id != 0) count against the concurrency cap; persistent tick loops (id 0) don't. */
    private int userInstanceCount() {
        int count = 0;
        for (Instance instance : running) {
            if (instance.id != 0) {
                count++;
            }
        }
        return count;
    }

    /** True while an instance with this id is still running. */
    public boolean isRunning(int id) {
        for (Instance instance : running) {
            if (instance.id == id) {
                return true;
            }
        }
        return false;
    }

    /** Outcome of a {@link #submitPid} — the caller turns it into a chat line. */
    public enum PidResult { STARTED, REPLACED, REFUSED_RUNNING, REJECTED }

    /**
     * Runs a script under a caller-chosen id ("PID"). Without {@code replace},
     * a live id is left alone ({@link PidResult#REFUSED_RUNNING}); with it, the
     * old instance is aborted first. Claiming an id at or above the auto
     * counter bumps the counter so a later auto-submit won't reuse it.
     */
    public PidResult submitPid(Script script, int id, boolean replace) {
        boolean existed = isRunning(id);
        if (existed && !replace) {
            script.source().close();
            return PidResult.REFUSED_RUNNING;
        }
        if (userInstanceCount() - (existed ? 1 : 0) >= limits.maxConcurrentScripts()
                || (!script.isLazy() && script.statements().size() > limits.maxCommandsPerScript())) {
            script.source().close();
            return PidResult.REJECTED;
        }
        if (existed) {
            abort(id); // replace: stop the old one first
        }
        running.addLast(new Instance(script, id));
        if (id >= nextId) {
            nextId = id + 1;
        }
        drain(clock);
        return existed ? PidResult.REPLACED : PidResult.STARTED;
    }

    private void drain(long clock) {
        // waits and notices are free, but bound total pulls so a
        // pathological script can't spin the loop forever within one tick
        int pullsLeft = limits.maxCommandsPerTick() * 8 + 32;

        // Round-robin: each pass gives every READY instance a single statement,
        // so concurrent scripts share the per-tick budget and interleave rather
        // than the first one hogging it until it finishes. Keep passing while
        // someone made progress and budget/pulls remain.
        boolean progress = true;
        while (progress && budgetUsedThisTick < limits.maxCommandsPerTick() && pullsLeft > 0) {
            progress = false;
            for (Iterator<Instance> iterator = running.iterator(); iterator.hasNext(); ) {
                Instance instance = iterator.next();
                if (!instance.isReady(clock)) {
                    continue; // parked at a #wait — skip this pass
                }
                if (budgetUsedThisTick >= limits.maxCommandsPerTick() || pullsLeft <= 0) {
                    break;
                }
                pullsLeft--;

                Script.SendStatement statement;
                try {
                    statement = instance.next();
                } catch (Script.RuntimeError error) {
                    sender.scriptError("Script stopped: " + error.getMessage()
                            + " (line: " + preview(instance.script.originalLine()) + ")",
                            instance.script.originalLine(), error.customCommand());
                    instance.close();
                    iterator.remove();
                    continue;
                }

                if (statement == null) {
                    instance.close();
                    iterator.remove();
                    continue;
                }
                progress = true;

                switch (statement.kind()) {
                    case COMMAND, CHAT -> {
                        budgetUsedThisTick++;
                        if (statement.silent()) {
                            silenceGraceTicks = SILENCE_GRACE_TICKS;
                        }
                        sendingSilently = statement.silent();
                        try {
                            if (statement.kind() == Script.Kind.COMMAND) {
                                sender.sendCommand(statement.content());
                            } else {
                                sender.sendChat(statement.content());
                            }
                        } finally {
                            sendingSilently = false;
                        }
                    }
                    case WAIT -> {
                        if (statement.waitRealtime()) {
                            // wall-clock: 50ms per tick, immune to TPS/lag/freeze
                            instance.waitUntilMillis = System.currentTimeMillis() + statement.waitTicks() * 50L;
                        } else {
                            // gametime: a deadline in world ticks (sprint/freeze-aware)
                            instance.waitUntilGameTime = clock + statement.waitTicks();
                        }
                    }
                    case NOTICE -> {
                        // a persistent tick loop (id 0) runs every tick forever, so a
                        // #set notice would spam chat endlessly — tick scripts stay
                        // quiet. An interactive one-shot script still shows its
                        // "$x$ = ..." feedback, which is the whole point there.
                        if (instance.id != 0) {
                            sender.info(statement.content());
                        }
                    }
                }

                // completion is detectable without a pull for list-backed
                // scripts — don't let the budget strand a finished script
                if (instance.drained()) {
                    instance.close();
                    iterator.remove();
                }
            }
        }
    }

    private static String preview(String line) {
        return line.length() > 40 ? line.substring(0, 40) + "…" : line;
    }

    private static final class Instance {
        private final Script script;
        private final Script.StatementSource source;
        private final int id;
        private long waitUntilGameTime; // gametime wait: world-tick deadline (0 = none)
        private long waitUntilMillis;   // realtime wait: wall-clock deadline (0 = none)

        private Instance(Script script, int id) {
            this.script = script;
            this.id = id;
            this.source = script.source();
        }

        /** Ready to pull the next statement — no gametime or realtime wait pending. */
        private boolean isReady(long clock) {
            if (waitUntilGameTime > 0) {
                if (clock < waitUntilGameTime) {
                    return false;
                }
                waitUntilGameTime = 0; // deadline reached — resume
            }
            if (waitUntilMillis > 0) {
                if (System.currentTimeMillis() < waitUntilMillis) {
                    return false;
                }
                waitUntilMillis = 0;
            }
            return true;
        }

        private Script.SendStatement next() {
            return source.next();
        }

        private boolean drained() {
            return source.drained();
        }

        private void close() {
            source.close();
        }
    }
}
