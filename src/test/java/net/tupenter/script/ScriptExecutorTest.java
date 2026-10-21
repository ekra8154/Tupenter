package net.tupenter.script;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScriptExecutorTest {

    private static final class RecordingSender implements ScriptExecutor.PacketSender {
        final List<String> sent = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
        final List<String> infos = new ArrayList<>();

        @Override
        public void sendCommand(String command) {
            sent.add("/" + command);
        }

        @Override
        public void sendChat(String message) {
            sent.add(message);
        }

        @Override
        public void error(String message) {
            errors.add(message);
        }

        @Override
        public void info(String message) {
            infos.add(message);
        }
    }

    private static Script script(String... commands) {
        List<Script.SendStatement> statements = new ArrayList<>();
        for (String command : commands) {
            statements.add(new Script.SendStatement(command, Script.Kind.COMMAND, false));
        }
        return Script.ofStatements(String.join(" && ", commands), statements, Script.HistoryMode.NORMAL);
    }

    private static Script silentScript(String... commands) {
        List<Script.SendStatement> statements = new ArrayList<>();
        for (String command : commands) {
            statements.add(new Script.SendStatement(command, Script.Kind.COMMAND, true));
        }
        return Script.ofStatements(String.join(" && ", commands), statements, Script.HistoryMode.NORMAL);
    }

    private static ScriptExecutor executor(RecordingSender sender, int perTick, int perScript, int concurrent) {
        return new ScriptExecutor(sender, ScriptExecutor.limits(() -> perTick, () -> perScript, () -> concurrent));
    }

    private static Script withNotice(String noticeText, String command) {
        return Script.ofStatements(command, List.of(
                Script.SendStatement.notice(noticeText),
                new Script.SendStatement(command, Script.Kind.COMMAND, false)), Script.HistoryMode.NORMAL);
    }

    /**
     * A tick loop runs forever, so a #set notice would spam chat every tick —
     * persistent loops (submitted via trySubmit, id 0) stay quiet. An
     * interactive one-shot (submit, id != 0) still shows its "$x$ = ..."
     * feedback, which is the whole point there. This is the rainbowring
     * counter-spam fix.
     */
    @Test
    void tickLoopsSuppressNoticesButInteractiveScriptsShowThem() {
        RecordingSender interactive = new RecordingSender();
        executor(interactive, 16, 1000, 8).submit(withNotice("$x$ = 5", "say hi"));
        assertEquals(List.of("$x$ = 5"), interactive.infos, "an interactive script shows #set feedback");

        RecordingSender loop = new RecordingSender();
        ScriptExecutor executor = executor(loop, 16, 1000, 8);
        executor.trySubmit(withNotice("$rt$ = 1", "setblock ~ ~ ~ stone"));
        executor.tick();
        assertTrue(loop.infos.isEmpty(), "a tick loop's #set notices never reach chat: " + loop.infos);
        assertTrue(loop.sent.contains("/setblock ~ ~ ~ stone"), "but its commands still send");
    }

    @Test
    void smallScriptDrainsImmediatelyOnSubmit() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        executor.submit(script("a", "b", "c"));

        assertEquals(List.of("/a", "/b", "/c"), sender.sent);
        assertTrue(executor.isIdle());
    }

    @Test
    void perTickBudgetSpreadsLargeScripts() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 2, 1000, 8);

        executor.submit(script("a", "b", "c", "d", "e"));
        assertEquals(2, sender.sent.size());

        executor.tick();
        assertEquals(4, sender.sent.size());

        executor.tick();
        assertEquals(5, sender.sent.size());
        assertTrue(executor.isIdle());
    }

    @Test
    void chatStatementsGoThroughSendChat() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        executor.submit(Script.ofStatements("x", List.of(
                new Script.SendStatement("time set day", Script.Kind.COMMAND, false),
                new Script.SendStatement("Have fun!", Script.Kind.CHAT, false)
        ), Script.HistoryMode.NORMAL));

        assertEquals(List.of("/time set day", "Have fun!"), sender.sent);
    }

    /**
     * A client-side command prints into chat right inside the send, so the
     * client asks isSendingSilently() at that moment: true for a #silent
     * statement, false for its neighbours, and false again once it's sent.
     */
    @Test
    void sendingSilentlyIsTrueExactlyDuringASilentSend() {
        ScriptExecutor[] holder = new ScriptExecutor[1];
        List<String> seen = new ArrayList<>();
        ScriptExecutor.PacketSender sender = new ScriptExecutor.PacketSender() {
            @Override
            public void sendCommand(String command) {
                seen.add(command + "=" + holder[0].isSendingSilently());
            }

            @Override
            public void sendChat(String message) {
            }

            @Override
            public void error(String message) {
            }

            @Override
            public void info(String message) {
            }
        };
        holder[0] = new ScriptExecutor(sender, ScriptExecutor.limits(() -> 10, () -> 1000, () -> 8));
        holder[0].submit(Script.ofStatements("x", List.of(
                new Script.SendStatement("infinitedance enderman enable", Script.Kind.COMMAND, true),
                new Script.SendStatement("say here", Script.Kind.COMMAND, false)
        ), Script.HistoryMode.NORMAL));
        holder[0].tick();

        assertEquals(List.of("infinitedance enderman enable=true", "say here=false"), seen);
        assertFalse(holder[0].isSendingSilently(), "nothing is being sent now");
        assertTrue(holder[0].isSilenceActive(), "the server-reply grace window is a separate thing and still open");
    }

    @Test
    void mixedSilenceOnlyTriggersOnSilentStatements() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 1, 1000, 8);

        executor.submit(Script.ofStatements("x", List.of(
                new Script.SendStatement("give @s stick", Script.Kind.COMMAND, true),
                new Script.SendStatement("say here", Script.Kind.COMMAND, false)
        ), Script.HistoryMode.NORMAL));

        assertTrue(executor.isSilenceActive(), "grace opens on the silent send");
        for (int i = 0; i < 11; i++) {
            executor.tick(); // drains the non-silent send, then grace expires
        }
        assertFalse(executor.isSilenceActive());
        assertEquals(List.of("/give @s stick", "/say here"), sender.sent);
    }

    @Test
    void oversizedScriptIsRejectedWholesale() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 2, 8);

        executor.submit(script("a", "b", "c"));

        assertTrue(sender.sent.isEmpty());
        assertEquals(1, sender.errors.size());
        assertTrue(executor.isIdle());
    }

    @Test
    void concurrencyCapRejectsExcessScripts() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 1, 1000, 1);

        executor.submit(script("a", "b")); // budget 1 → "a" sent, script still running
        executor.submit(script("c"));      // cap 1 → rejected

        assertEquals(List.of("/a"), sender.sent);
        assertEquals(1, sender.errors.size());

        executor.tick(); // finishes first script
        assertEquals(List.of("/a", "/b"), sender.sent);
        assertTrue(executor.isIdle());
    }

    @Test
    void scriptsDrainFifo() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 1, 1000, 8);

        executor.submit(script("a", "b"));
        executor.submit(script("c"));

        executor.tick();
        executor.tick();

        assertEquals(List.of("/a", "/b", "/c"), sender.sent);
    }

    @Test
    void abortAllStopsEverything() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 1, 1000, 8);

        executor.submit(script("a", "b", "c"));
        executor.abortAll();
        executor.tick();

        assertEquals(List.of("/a"), sender.sent);
        assertTrue(executor.isIdle());
    }

    @Test
    void silenceWindowCoversRunAndGrace() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 1, 1000, 8);

        executor.submit(silentScript("a", "b"));
        assertTrue(executor.isSilenceActive(), "active while silent script runs");

        executor.tick(); // sends "b", script done, grace window starts
        assertTrue(executor.isSilenceActive(), "grace window after completion");

        for (int i = 0; i < 10; i++) {
            executor.tick();
        }
        assertFalse(executor.isSilenceActive(), "grace window expired");
    }

    @Test
    void nonSilentScriptsDoNotSilence() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        executor.submit(script("a"));
        assertFalse(executor.isSilenceActive());
    }

    @Test
    void emptyScriptCompletesQuietly() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        executor.submit(Script.ofStatements("#set $x$ = 5", List.of(), Script.HistoryMode.NORMAL));
        executor.tick();

        assertTrue(sender.sent.isEmpty());
        assertTrue(sender.errors.isEmpty());
        assertTrue(executor.isIdle());
    }

    @Test
    void tickLoopsAreExemptFromTheConcurrencyCap() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 1); // cap 1

        assertTrue(executor.trySubmit(parked("t1", "a")));
        assertTrue(executor.trySubmit(parked("t2", "b"))); // NOT blocked by cap 1
        assertEquals(2, executor.runningCount(), "tick loops don't count against the cap");
        assertTrue(sender.errors.isEmpty(), "tick submits never report");

        executor.submit(script("c")); // ad-hoc still fits: 0 user instances < cap 1
        assertEquals(List.of("/a", "/b", "/c"), sender.sent, "tick loops don't starve an ad-hoc submit");
    }

    @Test
    void abortClearsSilence() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 1, 1000, 8);

        executor.submit(silentScript("a", "b"));
        executor.abortAll();
        assertFalse(executor.isSilenceActive());
    }

    // --- #wait + lazy execution ---

    @Test
    void waitParksAScriptWithoutBlockingOthers() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        executor.submit(Script.ofStatements("w", List.of(
                new Script.SendStatement("first", Script.Kind.COMMAND, false),
                Script.SendStatement.waitFor(2),
                new Script.SendStatement("after", Script.Kind.COMMAND, false)
        ), Script.HistoryMode.NORMAL));
        executor.submit(script("other"));

        // "other" runs even though the first script is parked at the wait
        assertEquals(List.of("/first", "/other"), sender.sent);

        executor.tick(); // wait 2 -> 1
        assertEquals(List.of("/first", "/other"), sender.sent);
        executor.tick(); // wait 1 -> 0, "after" sends
        assertEquals(List.of("/first", "/other", "/after"), sender.sent);
        assertTrue(executor.isIdle());
    }

    @Test
    void resubmittingTheSameLineStacksAndRunsBothConcurrently() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        executor.submit(Script.ofStatements("line", List.of(
                new Script.SendStatement("a", Script.Kind.COMMAND, false),
                Script.SendStatement.waitFor(2),
                new Script.SendStatement("after", Script.Kind.COMMAND, false)
        ), Script.HistoryMode.NORMAL));
        executor.submit(Script.ofStatements("line", List.of(
                new Script.SendStatement("b", Script.Kind.COMMAND, false)
        ), Script.HistoryMode.NORMAL));

        // both ran: the first parked at its #wait but was NOT cancelled by the second
        assertEquals(List.of("/a", "/b"), sender.sent);
        assertEquals(1, executor.runningCount(), "second finished; first still parked");
        executor.tick();
        executor.tick();
        assertEquals(List.of("/a", "/b", "/after"), sender.sent, "the first instance survived and completed");
        assertTrue(executor.isIdle());
    }

    @Test
    void trySubmitDedupesARunningSameSourceScript() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        Script first = Script.ofStatements("tickline", List.of(
                new Script.SendStatement("a", Script.Kind.COMMAND, false),
                Script.SendStatement.waitFor(5),
                new Script.SendStatement("b", Script.Kind.COMMAND, false)
        ), Script.HistoryMode.NORMAL);
        assertTrue(executor.trySubmit(first));
        assertTrue(executor.trySubmit(Script.ofStatements("tickline", List.of(
                new Script.SendStatement("dup", Script.Kind.COMMAND, false)
        ), Script.HistoryMode.NORMAL)), "same source counts as success, not a new instance");

        assertEquals(List.of("/a"), sender.sent);
        assertEquals(1, executor.runningCount());
    }

    @Test
    void noticesAreReportedNotSent() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        executor.submit(Script.ofStatements("n", List.of(
                Script.SendStatement.notice("$x$ = 5"),
                new Script.SendStatement("a", Script.Kind.COMMAND, false)
        ), Script.HistoryMode.NORMAL));

        assertEquals(List.of("$x$ = 5"), sender.infos);
        assertEquals(List.of("/a"), sender.sent);
    }

    // --- lazy scripts end-to-end through the parser ---

    private static ScriptParser.Options lazyOptions(SessionVariableStore store) {
        return new ScriptParser.Options(true, NumberMathMode.AUTO_DETECT, java.util.Map.of(),
                true, true, true, true, 100, 1000, new java.util.Random(42), store, store)
                .withLazyExecution(true);
    }

    /** Sends a line through the lazy parser and executor, recording which sends were #silent. */
    private static List<String> runRecordingSilence(String line, List<String> errors) {
        List<String> sent = new ArrayList<>();
        ScriptExecutor[] holder = new ScriptExecutor[1];
        holder[0] = new ScriptExecutor(new ScriptExecutor.PacketSender() {
            @Override
            public void sendCommand(String command) {
                sent.add(command + (holder[0].isSendingSilently() ? " (silent)" : ""));
            }

            @Override
            public void sendChat(String message) {
            }

            @Override
            public void error(String message) {
                errors.add(message);
            }

            @Override
            public void info(String message) {
            }
        }, ScriptExecutor.limits(() -> 16, () -> 1000, () -> 8));
        ScriptParser.ParseResult result = ScriptParser.parse(line, lazyOptions(new SessionVariableStore()));
        if (result.error() != null) {
            errors.add(result.error());
            return sent;
        }
        holder[0].submit(result.script());
        for (int i = 0; i < 20 && !holder[0].isIdle(); i++) {
            holder[0].tick();
        }
        return sent;
    }

    /**
     * A bare #silent heading a body silences that whole body, the way it does
     * heading a line. It used to throw "only works at the start of the line"
     * in any #while/#repeat/#if body.
     */
    @Test
    void aBareSilentHeadingABodySilencesTheBody() {
        List<String> errors = new ArrayList<>();
        assertEquals(List.of("say hi (silent)", "say there (silent)", "say hi (silent)", "say there (silent)"),
                runRecordingSilence("#set n = 2 && #while ($n$ > 0) (#silent /say hi && /say there && #set $n$ = $n$ - 1)", errors));
        assertEquals(List.of("say hi (silent)", "say hi (silent)"), runRecordingSilence("#repeat 2 (#silent /say hi)", errors));
        assertEquals(List.of("say yes (silent)", "say after"),
                runRecordingSilence("#if (1 > 0) (#silent /say yes) #else (/say no) && /say after", errors),
                "only the body it heads, not what follows the #if");
        assertEquals(List.of("say no (silent)"),
                runRecordingSilence("#if (1 < 0) (/say yes) #else (#s /say no)", errors), "#s works too, in an #else body");
        assertEquals(List.of(), errors);
    }

    @Test
    void aBareSilentMidChainStillSaysToWrapIt() {
        List<String> errors = new ArrayList<>();
        runRecordingSilence("#repeat 2 (/say a && #silent /say b)", errors);
        assertEquals(1, errors.size(), errors.toString());
        assertTrue(errors.get(0).contains("or of a body"), errors.get(0));
        assertTrue(errors.get(0).contains("#silent (/give @s stick)"), errors.get(0));
    }

    @Test
    void lazyScriptsEvaluateMarkersAtPullTimeNotSubmitTime() {
        SessionVariableStore store = new SessionVariableStore();
        store.set("y", Value.ofNumber(1));
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 1, 1000, 8); // budget 1: one statement per tick

        ScriptParser.ParseResult result = ScriptParser.parse("say $y$ && /say $y$", lazyOptions(store));
        assertTrue(result.changed());
        assertTrue(result.script().isLazy());

        executor.submit(result.script()); // budget 1 → only the first statement evaluates+sends
        store.set("y", Value.ofNumber(2)); // world changed between ticks
        executor.tick();

        assertEquals(List.of("/say 1", "/say 2"), sender.sent, "second statement saw the NEW value");
        executor.tick(); // the end-of-script pull needed a fresh budget window
        assertTrue(executor.isIdle());
    }

    @Test
    void lazyWaitDefersEvaluationAcrossTheWait() {
        SessionVariableStore store = new SessionVariableStore();
        store.set("y", Value.ofNumber(1));
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        ScriptParser.ParseResult result = ScriptParser.parse("say before && #wait 2t && /say $y$", lazyOptions(store));
        executor.submit(result.script());
        assertEquals(List.of("/say before"), sender.sent);

        store.set("y", Value.ofNumber(99));
        executor.tick();
        executor.tick();

        assertEquals(List.of("/say before", "/say 99"), sender.sent, "post-wait marker read the post-wait value");
        assertTrue(executor.isIdle());
    }

    @Test
    void lazyRuntimeErrorsStopJustThatScript() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        ScriptParser.ParseResult result = ScriptParser.parse(
                "say ok && /say $nosuchvar$", lazyOptions(new SessionVariableStore()));
        executor.submit(result.script());

        assertEquals(List.of("/say ok"), sender.sent, "sends before the error stay sent");
        assertEquals(1, sender.errors.size());
        assertTrue(executor.isIdle());
    }

    @Test
    void lazySetCommitsToSessionWhenTheScriptFinishes() {
        SessionVariableStore store = new SessionVariableStore();
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        ScriptParser.ParseResult result = ScriptParser.parse("#set $x$ = 5 && /say $x$", lazyOptions(store));
        executor.submit(result.script());

        assertEquals(List.of("/say 5"), sender.sent);
        assertEquals(List.of("$x$ = 5"), sender.infos, "the #set notice arrived through the stream");
        assertEquals("5", store.resolve("x").orElseThrow().displayString());
        assertTrue(executor.isIdle());
    }

    @Test
    void lazySetCommitsToSessionAtEachWaitBoundaryNotJustAtTheEnd() {
        // A persistent tick loop never reaches the end-of-script commit, so a
        // #set/#setdefault inside it would be invisible to /tupenter vars if we
        // only committed at the end. Committing at each #wait boundary makes the
        // write visible while the loop is still running — the value is in the
        // store BEFORE the script finishes.
        SessionVariableStore store = new SessionVariableStore();
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        ScriptParser.ParseResult result = ScriptParser.parse(
                "#set $x$ = 7 && /say a && #wait 5t && /say b", lazyOptions(store));
        executor.submit(result.script());

        assertEquals(List.of("/say a"), sender.sent, "only the pre-wait send has happened");
        assertFalse(executor.isIdle(), "the script is parked on the #wait, not finished");
        assertEquals("7", store.resolve("x").orElseThrow().displayString(),
                "the #set is already visible in the session store at the wait boundary");
    }

    @Test
    void lazyYieldingLoopRunsPastTheIterationCap() {
        // maxLoopIterations = 100, but a loop that SENDS each iteration paces
        // itself across ticks and isn't bounded by that cap
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        ScriptParser.ParseResult result = ScriptParser.parse("#repeat 150 (/say $i$)", lazyOptions(new SessionVariableStore()));
        assertTrue(result.script().isLazy());
        executor.submit(result.script());
        for (int i = 0; i < 40 && !executor.isIdle(); i++) {
            executor.tick();
        }
        assertTrue(executor.isIdle(), "loop finished");
        assertEquals(150, sender.sent.size(), "all 150 iterations ran despite the 100 cap");
        assertTrue(sender.errors.isEmpty());
    }

    @Test
    void lazyScriptSendsPastMaxCommandsPerScript() {
        SessionVariableStore store = new SessionVariableStore();
        // maxLoopIterations high (guard won't trip), maxCommandsPerScript = 10
        ScriptParser.Options opts = new ScriptParser.Options(true, NumberMathMode.AUTO_DETECT, java.util.Map.of(),
                true, true, true, true, 1000, 10, new java.util.Random(42), store, store).withLazyExecution(true);
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 10, 8);

        ScriptParser.ParseResult result = ScriptParser.parse("#repeat 30 (/say hi)", opts);
        executor.submit(result.script());
        for (int i = 0; i < 20 && !executor.isIdle(); i++) {
            executor.tick();
        }
        assertTrue(executor.isIdle());
        assertEquals(30, sender.sent.size(), "a lazy script isn't bounded by the 10-command cap");
        assertTrue(sender.errors.isEmpty());
    }

    @Test
    void lazyWhileLoopsUntilConditionFalse() {
        SessionVariableStore store = new SessionVariableStore();
        store.set("n", Value.ofNumber(3));
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        ScriptParser.ParseResult result = ScriptParser.parse(
                "#while ($n$ > 0) (/say $n$ && #set $n$ = $n$ - 1)", lazyOptions(store));
        executor.submit(result.script());
        for (int i = 0; i < 20 && !executor.isIdle(); i++) {
            executor.tick();
        }
        assertEquals(List.of("/say 3", "/say 2", "/say 1"), sender.sent);
        assertTrue(executor.isIdle());
    }

    @Test
    void lazyNonYieldingLoopTripsTheGuard() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        // a while-true whose body neither sends nor waits would spin — the guard stops it
        ScriptParser.ParseResult result = ScriptParser.parse(
                "#while (1 > 0) (#local $x$ = 1)", lazyOptions(new SessionVariableStore()));
        executor.submit(result.script());
        for (int i = 0; i < 5 && !executor.isIdle(); i++) {
            executor.tick();
        }
        assertEquals(1, sender.errors.size(), "runaway guard aborted it");
        assertTrue(sender.errors.get(0).contains("without sending or waiting"), sender.errors.toString());
        assertTrue(executor.isIdle());
    }

    @Test
    void trivialLinesStayEagerEvenWithLazyEnabled() {
        ScriptParser.ParseResult result = ScriptParser.parse("say hello", lazyOptions(new SessionVariableStore()));
        assertFalse(result.changed(), "a plain single command passes through untouched");
    }

    // --- #pid: caller-chosen ids ---

    private static Script parked(String source, String first) {
        return Script.ofStatements(source, List.of(
                new Script.SendStatement(first, Script.Kind.COMMAND, false),
                Script.SendStatement.waitFor(100),
                new Script.SendStatement("never", Script.Kind.COMMAND, false)
        ), Script.HistoryMode.NORMAL);
    }

    @Test
    void submitPidRunsUnderTheChosenId() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        assertEquals(ScriptExecutor.PidResult.STARTED, executor.submitPid(parked("p", "a"), 7, false));
        assertTrue(executor.isRunning(7));
        assertEquals(7, executor.runningInfos().get(0).id());
        assertEquals(List.of("/a"), sender.sent);
    }

    @Test
    void submitPidRefusesALiveIdWithoutReplace() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        executor.submitPid(parked("p1", "a"), 3, false);
        assertEquals(ScriptExecutor.PidResult.REFUSED_RUNNING, executor.submitPid(parked("p2", "b"), 3, false));

        assertEquals(List.of("/a"), sender.sent, "the refused script never sent");
        assertEquals(1, executor.runningCount());
    }

    @Test
    void submitPidReplaceRestartsInPlace() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        executor.submitPid(parked("p1", "a"), 3, false);
        assertEquals(ScriptExecutor.PidResult.REPLACED, executor.submitPid(parked("p2", "b"), 3, true));

        assertEquals(List.of("/a", "/b"), sender.sent);
        assertEquals(1, executor.runningCount(), "old pid-3 was aborted, not stacked");
        assertTrue(executor.isRunning(3));
    }

    @Test
    void abortByIdStopsJustThatPid() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        executor.submitPid(parked("p1", "a"), 1, false);
        executor.submitPid(parked("p2", "b"), 2, false);

        assertTrue(executor.abort(1));
        assertFalse(executor.isRunning(1));
        assertTrue(executor.isRunning(2));
        assertFalse(executor.abort(1), "already gone");
    }

    @Test
    void claimingAPidBumpsTheAutoCounterPastIt() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        executor.submitPid(parked("p", "a"), 10, false); // claim a high id
        executor.submit(parked("q", "b"));               // next auto id must skip past 10

        assertTrue(executor.isRunning(10));
        assertFalse(executor.isRunning(1), "auto submit did not reuse a low id colliding path");
        int autoId = executor.runningInfos().get(1).id();
        assertTrue(autoId > 10, "auto id " + autoId + " should be past the claimed 10");
    }

    @Test
    void tickStyleWhileLoopRepeatsEachTickAndIsAbortable() {
        // exactly how TickScriptRunner now wraps an armed script:
        // #while (1 > 0) ( <body> && #wait 1t ), labelled with the raw body
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        ScriptParser.ParseResult result = ScriptParser.parseGeneratedLine(
                "#while (1 > 0) (/say hi && #wait 1t)", "/say hi", lazyOptions(new SessionVariableStore()));
        assertTrue(result.script().isLazy());

        executor.trySubmit(result.script());
        assertEquals(1, sender.sent.size(), "one body run this tick, then parked at the implicit wait");
        executor.tick();
        assertEquals(2, sender.sent.size(), "one more the next tick");
        executor.tick();
        assertEquals(3, sender.sent.size());
        assertFalse(executor.isIdle(), "a persistent tick loop never finishes on its own");
        assertTrue(executor.isRunningSource("/say hi"), "tracked by its raw-body label");

        assertEquals(1, executor.abortSource("/say hi")); // how the runner stops a disarmed loop
        assertTrue(executor.isIdle());
    }

    @Test
    void editingATickBodyReplacesTheOldLoopInsteadOfStackingIt() {
        // the reconciler's edit path: start the new body, abort the old one by
        // its source label. The two must not coexist (the "echo still fires
        // after I changed it to fireball" bug was the runner losing track of
        // the old loop, so this abort never happened).
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        ScriptParser.ParseResult oldLoop = ScriptParser.parseGeneratedLine(
                "#while (1 > 0) (/echo old && #wait 1t)", "/echo old", lazyOptions(new SessionVariableStore()));
        executor.trySubmit(oldLoop.script());

        ScriptParser.ParseResult newLoop = ScriptParser.parseGeneratedLine(
                "#while (1 > 0) (/fireball && #wait 1t)", "/fireball", lazyOptions(new SessionVariableStore()));
        executor.trySubmit(newLoop.script());
        assertEquals(1, executor.abortSource("/echo old"), "old body stopped");

        sender.sent.clear();
        executor.tick();
        executor.tick();
        assertFalse(sender.sent.contains("/echo old"), "the edited-away body must not keep firing: " + sender.sent);
        assertTrue(sender.sent.contains("/fireball"), "the new body runs: " + sender.sent);
        assertTrue(executor.isRunningSource("/fireball"));
        assertFalse(executor.isRunningSource("/echo old"));
    }

    @Test
    void concurrentScriptsShareTheBudgetFairly() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 2, 1000, 8); // 2 sends/tick

        executor.submit(script("a1", "a2", "a3", "a4")); // immediate drain grabs a1,a2
        executor.submit(script("b1", "b2", "b3", "b4"));
        for (int i = 0; i < 6 && !executor.isIdle(); i++) {
            executor.tick();
        }

        assertTrue(executor.isIdle());
        // round-robin: the second script makes progress before the first ends
        assertTrue(sender.sent.indexOf("/b1") < sender.sent.indexOf("/a4"),
                "scripts interleave instead of FIFO-hogging the budget: " + sender.sent);
    }

    @Test
    void tickInstancesRunButAreNotUserListed() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        executor.trySubmit(parked("villager restock", "a")); // tick-script style submit
        assertEquals(List.of("/a"), sender.sent);
        assertEquals(1, executor.runningCount(), "the ephemeral instance is running");
        assertTrue(executor.runningInfos().isEmpty(), "but id-0 tick instances aren't listed/abortable by id");
    }

    @Test
    void reservePidGivesAscendingIdsFromTheSameCounter() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        assertEquals(1, executor.reservePid());
        assertEquals(2, executor.reservePid());
        executor.submit(parked("p", "a")); // auto id continues past the reserved ones
        assertEquals(3, executor.runningInfos().get(0).id());
    }

    @Test
    void abortSourceStopsEveryMatchingInstance() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        executor.trySubmit(parked("restock line", "a"));
        assertEquals(1, executor.abortSource("restock line"));
        assertTrue(executor.isIdle());
        assertEquals(0, executor.abortSource("restock line"), "nothing left to stop");
    }

    @Test
    void abortInterruptsAParkedLazyScript() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        ScriptParser.ParseResult result = ScriptParser.parse(
                "say a && #wait 100t && /say b", lazyOptions(new SessionVariableStore()));
        executor.submit(result.script());
        assertEquals(List.of("/say a"), sender.sent);

        executor.abortAll();
        for (int i = 0; i < 105; i++) {
            executor.tick();
        }
        assertEquals(List.of("/say a"), sender.sent);
        assertTrue(executor.isIdle());
    }

    // ------------------------------------------------------------- aborting

    /**
     * /tupenter abort stops what YOU ran and leaves the armed tick loops going.
     *
     * <p>The split rides on the id the concurrency cap already uses: a tick loop
     * is id 0, anything a person typed has a real id. Aborting normally means
     * "stop the thing I just set off", and disarming every HUD as collateral is a
     * much bigger hammer than that.
     */
    @Test
    void abortingUserInstancesLeavesTickLoopsRunning() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        executor.trySubmit(lazyLoop("say tick"));   // id 0 — a tick script
        executor.submit(lazyLoop("say chat"));      // a line someone ran

        assertEquals(1, executor.tickLoopCount(), "one persistent loop");
        assertEquals(1, executor.abortUserInstances(), "only the typed one is stopped");
        assertEquals(1, executor.tickLoopCount(), "the tick loop survives");
        assertFalse(executor.isIdle(), "and is still running");
    }

    /** abort all is the bigger hammer, and takes everything with it. */
    @Test
    void abortAllStopsTickLoopsToo() {
        RecordingSender sender = new RecordingSender();
        ScriptExecutor executor = executor(sender, 16, 1000, 8);

        executor.trySubmit(lazyLoop("say tick"));
        executor.submit(lazyLoop("say chat"));

        executor.abortAll();
        assertEquals(0, executor.tickLoopCount());
        assertTrue(executor.isIdle());
    }

    @Test
    void abortingWithNothingRunningStopsNothing() {
        ScriptExecutor executor = executor(new RecordingSender(), 16, 1000, 8);
        assertEquals(0, executor.abortUserInstances());
        assertEquals(0, executor.tickLoopCount());
    }

    /** A script that waits, so it is still parked when the abort arrives. */
    private static Script lazyLoop(String command) {
        List<Script.SendStatement> statements = new ArrayList<>();
        statements.add(new Script.SendStatement(command, Script.Kind.COMMAND, false));
        statements.add(Script.SendStatement.waitFor(40));
        statements.add(new Script.SendStatement(command, Script.Kind.COMMAND, false));
        return Script.ofStatements(command, statements, Script.HistoryMode.NORMAL);
    }
}
