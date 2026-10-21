package net.tupenter.command;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The chat-bar highlighter, which turns out to load fine under JUnit — so the
 * one piece of it with real logic rather than colour choices gets checked here.
 *
 * <p>That piece is the list-pipe overlay. It runs last, over the whole line, and
 * has to agree with the evaluator about which pipes are SEPARATORS: a pipe
 * inside quotes or a marker is content, {@code ||} is boolean or, and a
 * {@code list(} in plain chat is prose rather than code.
 */
class ChatInputStylerTest {

    private static final TextColor GOLD = TextColor.fromLegacyFormat(ChatFormatting.GOLD);

    /** Is the character at {@code index} painted as a separator? */
    private static boolean gold(String line, int index) {
        Style[] styles = ChatInputStyler.stylesFor(line);
        return GOLD.equals(styles[index].getColor());
    }

    private static int pipeAt(String line, int occurrence) {
        int at = -1;
        for (int n = 0; n <= occurrence; n++) {
            at = line.indexOf('|', at + 1);
        }
        assertTrue(at >= 0, "no pipe #" + occurrence + " in: " + line);
        return at;
    }

    @Test
    void separatorPipesAreGoldInADirective() {
        String line = "#local g = list(a | b | c)";
        assertTrue(gold(line, pipeAt(line, 0)), line);
        assertTrue(gold(line, pipeAt(line, 1)), line);
    }

    /**
     * Bodies here are directives rather than commands throughout: a /command
     * statement sends the styler down Brigadier's path, which needs a live
     * Minecraft. The overlay itself is indifferent to which it is.
     */
    @Test
    void andInsideAForeachHeader() {
        String line = "#foreach $x$ in list(short | tall) (#set y = 1)";
        assertTrue(gold(line, pipeAt(line, 0)), line);
    }

    @Test
    void andInsideAMarker() {
        String line = "#local h = $nth(list(a | b), 0)$";
        assertTrue(gold(line, pipeAt(line, 0)), line);
    }

    /** Plain chat is prose — "list(a | b)" there is text someone typed, not code. */
    @Test
    void notInPlainChat() {
        String line = "say list(a | b)";
        assertFalse(gold(line, pipeAt(line, 0)), line);
    }

    @Test
    void booleanOrIsNotASeparator() {
        String line = "#if (a || b) (#set x = 1)";
        assertFalse(gold(line, pipeAt(line, 0)), line);
        assertFalse(gold(line, pipeAt(line, 1)), line);
    }

    /**
     * The quote and escape rules the splitter uses, mirrored — a pipe the
     * evaluator treats as content must not be painted as if it split something.
     */
    @Test
    void contentPipesAreNotPainted() {
        String quoted = "#local g = list(\"a|b\" | c)";
        assertFalse(gold(quoted, pipeAt(quoted, 0)), "inside quotes: content");
        assertTrue(gold(quoted, pipeAt(quoted, 1)), "outside: the real separator");

        String escaped = "#local g = list(a\\|b | c)";
        assertFalse(gold(escaped, pipeAt(escaped, 0)), "escaped: content");
        assertTrue(gold(escaped, pipeAt(escaped, 1)), "the real separator");

        String comma = "#local g = list(\"a|b\", \"c\")";
        assertFalse(gold(comma, pipeAt(comma, 0)), "a comma list has no separator pipe at all");
    }

    /** A name that merely ends in "list" is not a list call. */
    @Test
    void onlyAWholeWordListCounts() {
        String line = "#local g = mylist(a | b)";
        assertFalse(gold(line, pipeAt(line, 0)), line);
    }

    @Test
    void theStyleArrayCoversTheWholeLine() {
        String line = "#local g = list(a | b)";
        assertEquals(line.length(), ChatInputStyler.stylesFor(line).length);
    }

    // -------------------------------------------------------------------- #pid

    private static final TextColor RED = TextColor.fromLegacyFormat(ChatFormatting.RED);
    private static final TextColor PREFIX = TextColor.fromLegacyFormat(ChatFormatting.LIGHT_PURPLE);

    private static TextColor colorAt(String line, int index) {
        return ChatInputStyler.stylesFor(line)[index].getColor();
    }

    /**
     * #pid is client-side, so the parser deliberately doesn't know it - and for a
     * while nothing in the styler did either, which meant a #pid line got no
     * highlighting at all.
     */
    @Test
    void pidLinesAreStyled() {
        assertTrue(ChatInputStyler.shouldStyle("#pid 7 #while (true) (#set x = 1)"),
                "a #pid line should be claimed for styling");
        assertEquals(PREFIX, colorAt("#pid 7 #while (true) (#set x = 1)", 1),
                "the #pid word is an annotation, like #silent");
    }

    /**
     * The trap this form sets: #pid is the one prefix with an ARGUMENT between it
     * and the statement it runs. Ordinary header text marks "content seen", and a
     * statement head after content is painted red as a missing && - so the id has
     * to be stepped over deliberately or a valid line looks broken.
     */
    @Test
    void theStatementAfterAPidIsNotFlaggedAsMissingAnAmpersand() {
        String line = "#pid 7 #while (true) (#set x = 1)";
        int whileAt = line.indexOf("#while");
        assertEquals(false, RED.equals(colorAt(line, whileAt)),
                "#while follows the pid's id legitimately, not a missing &&");
    }

    @Test
    void theIdAndReplaceBelongToThePrefix() {
        String line = "#pid 7 replace #while (true) (#set x = 1)";
        assertEquals(PREFIX, colorAt(line, line.indexOf('7')), "the id is part of the prefix");
        assertEquals(PREFIX, colorAt(line, line.indexOf("replace")), "and so is replace");
    }

    /**
     * The statement after the prefix has to be styled as a STATEMENT. It was
     * being painted as chat instead: the statement start landed on the id, which
     * is neither "/" nor "#", so everything from there was treated as plain text
     * and the #while never got its directive colour.
     */
    @Test
    void theStatementAfterAPidIsStyledAsOne() {
        for (String line : java.util.List.of(
                "#pid 7 #while (true) (#set x = 1)",
                "#pid 7 replace #while (true) (#set x = 1)")) {
            assertEquals(GOLD, colorAt(line, line.indexOf("#while")),
                    "#while is a directive, not chat: " + line);
        }
    }

    // ---------------------------------------------------------------- comments

    private static final TextColor COMMENT = TextColor.fromLegacyFormat(ChatFormatting.DARK_GRAY);

    @Test
    void aCommentIsGrayedOut() {
        String line = "#set x = 1 && ## why";
        assertTrue(ChatInputStyler.shouldStyle(line), "a line with a comment is worth styling");
        assertEquals(COMMENT, colorAt(line, line.indexOf("##")));
        assertEquals(COMMENT, colorAt(line, line.length() - 1), "to the end of the line");
        assertEquals(GOLD, colorAt(line, 0), "and the statement before it is untouched");
    }

    /**
     * A comment ends at the next &&, and the statement after it is styled as a
     * statement again. This is the one-liner shape - notes between statements on
     * a single line - so getting it wrong greys out the rest of the line.
     */
    @Test
    void aCommentEndsAtTheNextChain() {
        String line = "#set x = 1 && ## why && #set y = 2";
        int note = line.indexOf("## why");
        assertEquals(COMMENT, colorAt(line, note), line);
        assertEquals(COMMENT, colorAt(line, note + "## why &&".length() - 1),
                "the && that ended it is greyed with it");
        assertEquals(GOLD, colorAt(line, line.lastIndexOf("#set")),
                "and what follows is a directive again, not more comment");
    }

    /** Mid-statement the characters are content, and content is not grayed out. */
    @Test
    void hashesInTheMiddleAreLeftAlone() {
        String line = "#set x = 1 && #set y = 2 ## why";
        assertFalse(COMMENT.equals(colorAt(line, line.indexOf("## why"))), line);
    }

    /**
     * Vanilla strips the slash before the parser sees the line, so "/## note" is
     * a comment to the parser. The highlighter has to scan past the slash to
     * agree with it.
     */
    @Test
    void aSlashDoesNotHideALeadingComment() {
        assertTrue(ChatInputStyler.shouldStyle("/## note"),
                "claimed for styling — the parser reads this one as a comment too");
        assertFalse(ChatInputStyler.shouldStyle("/##note"), "no space, no comment, nothing to claim");
    }

    /** The editor finds comments in the RAW text, before newlines flatten to spaces. */
    @Test
    void theEditorGraysCommentLines() {
        String raw = "## header" + "\n" + "#set x = 1";
        Style[] styles = ChatInputStyler.editorStyles(raw, false);
        assertEquals(raw.length(), styles.length);
        assertEquals(COMMENT, styles[0].getColor());
        assertEquals(COMMENT, styles[raw.indexOf("header")].getColor());
        assertFalse(COMMENT.equals(styles[raw.indexOf("#set")].getColor()),
                "the statement below it styles normally");
    }

    /** A real missing && is still caught, so the step-over didn't blunt the check. */
    @Test
    void aStatementHeadAfterRealContentIsStillRed() {
        String line = "#set x = 1 #set y = 2";
        assertEquals(RED, colorAt(line, line.lastIndexOf("#set")),
                "the second #set has no && before it");
    }

    /**
     * An #if chain styles link by link. "The body" used to be the LAST group
     * in the statement, which with an #else after it was the #else's body, so
     * the #if's own body (a #silent inside it too) and the #else word were all
     * painted as condition.
     */
    @Test
    void anIfChainStylesEachBodyAsStatements() {
        TextColor aqua = TextColor.fromLegacyFormat(ChatFormatting.AQUA);
        String line = "#if (on) (#silent (#set a = 1)) #elseif (other) (#set a = 2) #else (#silent(#set a = 3))";
        int firstSilent = line.indexOf("#silent");
        int secondSilent = line.lastIndexOf("#silent");
        assertEquals(PREFIX, colorAt(line, firstSilent), "#silent in the #if body is a prefix, not condition");
        assertEquals(PREFIX, colorAt(line, secondSilent), "and the same in the #else body");
        assertNotEquals(aqua, colorAt(line, line.indexOf("#elseif")), "#elseif is a keyword, not condition text");
        assertNotEquals(aqua, colorAt(line, line.indexOf("#else ")));
        assertEquals(aqua, colorAt(line, line.indexOf("other")), "the #elseif condition is still an expression");
        assertNotEquals(aqua, colorAt(line, line.indexOf("#set a = 2")), "the #elseif body is statements");
    }

    /** A bare #silent heads a line or a body; after an && the parser rejects it, so it's red. */
    @Test
    void aBareSilentIsFineHeadingABodyAndRedMidChain() {
        String line = "#repeat 2 (#silent #set a = 1 && #silent #set b = 2 && #silent (#set c = 3))";
        assertEquals(PREFIX, colorAt(line, line.indexOf("#silent")), "heading the body: a prefix");
        assertEquals(RED, colorAt(line, line.indexOf("#silent #set b")), "after an &&, bare: red");
        assertEquals(PREFIX, colorAt(line, line.indexOf("#silent (")), "after an &&, as a group: fine");
    }

    /** #else only continues an #if: one that starts a statement (an && ended the #if) is red. */
    @Test
    void anElseThatStartsAStatementIsRed() {
        String broken = "#if (x) (#set a = 1) && #else (#set a = 2)";
        assertEquals(RED, colorAt(broken, broken.indexOf("#else")), "the && ended the #if, so this #else is orphaned");
        String brokenIf = "#if (x) (#set a = 1) && #elseif (y) (#set a = 2)";
        assertEquals(RED, colorAt(brokenIf, brokenIf.indexOf("#elseif")));
        String fine = "#if (x) (#set a = 1) #else (#set a = 2)";
        assertNotEquals(RED, colorAt(fine, fine.indexOf("#else")), "straight after the body it's fine");
        String chained = "#if (x) (#set a = 1) #elseif (y) (#set a = 2) #else (#set a = 3)";
        assertNotEquals(RED, colorAt(chained, chained.indexOf("#elseif")));
        assertNotEquals(RED, colorAt(chained, chained.indexOf("#else ")));
    }

    /** Where a condition's completion token starts, for a cursor at the end of {@code line}. */
    private static int conditionToken(String line) {
        return ChatInputStyler.headerExprTokenStart(line, line.length());
    }

    @Test
    void anIfConditionCompletesWhileItIsTheOnlyGroup() {
        // still typing the condition: there is no body yet, so the one group is it
        assertEquals("#if (".length(), conditionToken("#if (cli"));
        // auto-bracket already closed it: the cursor is still inside
        assertEquals("#if (".length(), ChatInputStyler.headerExprTokenStart("#if (cli)", "#if (cli".length()));
        // after an earlier statement, as in a script body
        String chained = "#setdefault on = false && #if (cli";
        assertEquals(chained.length() - "cli".length(), conditionToken(chained));
    }

    @Test
    void aBodyGroupIsStillNotACondition() {
        assertEquals(-1, conditionToken("#if (x) (/sa"), "inside the body: statements, not an expression");
        assertEquals(-1, conditionToken("#if (/sa"), "a lone group starting like a statement is a body");
    }

    /** Where an assignment's name token starts, for a cursor at the end of {@code line}. */
    private static int nameToken(String line) {
        return ChatInputStyler.assignNameTokenStart(line, line.length());
    }

    @Test
    void theNameAfterSetCompletes() {
        assertEquals("#set ".length(), nameToken("#set jacksp"));
        assertEquals("#set ".length(), nameToken("#set "), "nothing typed yet: every variable");
        assertEquals("#setdefault ".length(), nameToken("#setdefault jacksp"));
        assertEquals("#set ".length(), nameToken("#set client.x"), "dotted names too");
        String chained = "/say hi && #set jacksp";
        assertEquals(chained.length() - "jacksp".length(), nameToken(chained));
    }

    @Test
    void onlyTheNameOfSetCompletesAsAName() {
        assertEquals(-1, nameToken("#set"), "still typing the directive");
        assertEquals(-1, nameToken("#se"));
        assertEquals(-1, nameToken("#local jacksp"), "#local names a fresh variable");
        assertEquals(-1, nameToken("#set jackspeed = 2"), "past the name: the value is an expression");
        assertEquals(-1, nameToken("#set jackspeed:"), "the :type has its own completions");
        assertEquals(-1, nameToken("/say #set jacksp"), "not a statement");
        assertEquals(-1, nameToken("#set $jacksp"), "a marker is completed as one");
    }
}
