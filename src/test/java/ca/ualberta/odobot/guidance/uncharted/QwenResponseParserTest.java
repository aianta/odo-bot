package ca.ualberta.odobot.guidance.uncharted;

import ca.ualberta.odobot.guidance.instructions.uncharted.*;
import ca.ualberta.odobot.guidance.uncharted.ParsedStep.Terminal;
import ca.ualberta.odobot.guidance.uncharted.QwenAgentConfig.CoordinateType;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static ca.ualberta.odobot.guidance.uncharted.QwenPrompts.KEY_PRESSES_ENABLED;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class QwenResponseParserTest {

    private static ParsedStep parse(String response) {
        return QwenResponseParser.parseResponse(response, CoordinateType.RELATIVE, 1920, 1080, 1920, 1088);
    }

    @Test
    void hermesJsonToolCallBecomesAClick() {
        ParsedStep step = parse("""
                <think>
                Maybe <tool_call>{"name": "computer_use", "arguments": {"action": "right_click", "coordinate": [1, 1]}}</tool_call>
                </think>
                Action: Click the Save button.
                <tool_call>
                {"name": "computer_use", "arguments": {"action": "left_click", "coordinate": [500, 500]}}
                </tool_call>""");

        assertEquals("Click the Save button.", step.lowLevelInstruction());
        assertEquals(Terminal.NONE, step.terminal());
        // Only the committed call counts, not the draft inside <think>.
        assertEquals(new LeftClick(960, 540, 1920, 1080), step.action());
    }

    @Test
    void xmlToolCallIsParsedToo() {
        ParsedStep step = parse("""
                Action: Scroll down the page.
                <tool_call>
                <function=computer_use>
                <parameter=action>
                scroll
                </parameter>
                <parameter=pixels>
                -5
                </parameter>
                </function>
                </tool_call>""");

        assertEquals(new Scroll(-5, null, null, 1920, 1080), step.action());
    }

    @Test
    void nestedArgumentsAreUnwrapped() {
        ParsedStep step = parse("""
                <tool_call>{"name": "computer_use", "arguments": {"arguments": {"action": "wait", "time": 2}}}</tool_call>""");

        assertEquals(new Wait(2.0), step.action());
    }

    @Test
    void keyNamesAreNormalised() {
        assumeTrue(KEY_PRESSES_ENABLED, "key presses are disabled");
        ParsedStep step = parse("""
                <tool_call>{"name": "computer_use", "arguments": {"action": "key", "keys": ["Ctrl", "B"]}}</tool_call>""");

        assertEquals(new KeyPress(List.of("ctrl", "b")), step.action());
    }

    @Test
    void keyIsRefusedWhileKeyPressesAreDisabled() {
        assumeFalse(KEY_PRESSES_ENABLED, "key presses are enabled");
        for (String keys : List.of("[\"enter\"]", "\"ctrl+a\"", "\"ctrl+l\"")) {
            ParsedStep step = parse("<tool_call>{\"name\": \"computer_use\", \"arguments\": {\"action\": \"key\", \"keys\": " + keys + "}}</tool_call>");
            assertNull(step.action(), keys);
            assertEquals(List.of("key is not available: key presses are disabled, click buttons to submit and use triple_click then type to replace text"),
                    step.unsupported(), keys);
            assertEquals(Terminal.NONE, step.terminal(), keys);
        }

        ParsedStep held = parse("<tool_call>{\"name\": \"computer_use\", \"arguments\": {\"action\": \"key_down\", \"keys\": [\"shift\"]}}</tool_call>");
        assertEquals(List.of("key_down is not available: key presses are disabled, click buttons to submit and use triple_click then type to replace text"),
                held.unsupported());
    }

    @Test
    void unclosedThinkIsDropped() {
        assertEquals("Answer", QwenResponseParser.stripReasoning("<think>a</think>\nAnswer\n<think>never closed <tool_call>"));
    }

    @Test
    void narrationReplacesGenericDescription() {
        ParsedStep step = parse("""
                I will open the course settings.
                <tool_call>{"name": "computer_use", "arguments": {"action": "left_click", "coordinate": [10, 20]}}</tool_call>""");

        assertEquals("I will open the course settings.", step.lowLevelInstruction());
    }

    @Test
    void genericDescriptionWhenThereIsNoNarration() {
        ParsedStep step = parse("<tool_call>{\"name\": \"computer_use\", \"arguments\": {\"action\": \"double_click\", \"coordinate\": [500, 500]}}</tool_call>");

        assertEquals("Performing doubleClick action", step.lowLevelInstruction());
        assertEquals(new DoubleClick(960, 540, 1920, 1080), step.action());
    }

    @Test
    void keyFormats() {
        assertEquals(List.of("ctrl", "c"), QwenResponseParser.parseKeys("ctrl+c", true));
        assertEquals(List.of("ctrl", "c"), QwenResponseParser.parseKeys("[\"ctrl\", \"c\"]", true));
        assertEquals(List.of("ctrl", "c"), QwenResponseParser.parseKeys("['ctrl', 'c']", true));
        assertEquals(List.of("Enter"), QwenResponseParser.parseKeys(" [Enter] ", false));
        assertEquals(List.of(), QwenResponseParser.parseKeys("", true));
    }

    @Test
    void multiLineTypeIsOneInstruction() {
        ParsedStep step = parse("""
                <tool_call>{"name": "computer_use", "arguments": {"action": "type", "text": "a\\r\\nb\\n"}}</tool_call>""");

        // As in Python, the JSON -> XML -> parameter round trip strips the trailing newline, so no final Enter.
        assertEquals(new TypeText("a\nb", KEY_PRESSES_ENABLED), step.action());
        assertEquals(KEY_PRESSES_ENABLED ? null : false, step.action().toJson().getBoolean("enterOnLineBreak"));
    }

    @Test
    void typeTextOnlyEncodesEnterOnLineBreakWhenOff() {
        assertFalse(new TypeText("a\nb").toJson().containsKey("enterOnLineBreak"));
        assertTrue(new TypeText("a\nb").enterOnLineBreak);
        assertEquals(false, new TypeText("a\nb", false).toJson().getBoolean("enterOnLineBreak"));
        assertEquals(new TypeText("a\nb"), new TypeText("a\nb", true));
        assertNotEquals(new TypeText("a\nb"), new TypeText("a\nb", false));
        assertEquals("Performing typewrite action", QwenResponseParser.fallbackInstruction(new TypeText("\nb", false), Terminal.NONE),
                "no Enter is pressed before the second line");
    }

    @Test
    void terminateSuccessAndFailure() {
        ParsedStep done = parse("<tool_call>{\"name\": \"computer_use\", \"arguments\": {\"action\": \"terminate\", \"status\": \"success\"}}</tool_call>");
        assertEquals(Terminal.DONE, done.terminal());
        assertNull(done.action());
        assertEquals("Task completed", done.lowLevelInstruction());

        ParsedStep failed = parse("<tool_call>{\"name\": \"computer_use\", \"arguments\": {\"action\": \"terminate\", \"status\": \"failure\"}}</tool_call>");
        assertEquals(Terminal.FAIL, failed.terminal());
        assertEquals("Need user input", failed.lowLevelInstruction());
    }

    @Test
    void terminateCarriesTheAnswer() {
        ParsedStep answered = parse("<tool_call>{\"name\": \"computer_use\", \"arguments\": {\"action\": \"terminate\", \"status\": \"success\", \"answer\": \" Quest Lumaflex™ Band \"}}</tool_call>");
        assertEquals(Terminal.DONE, answered.terminal());
        assertEquals("Quest Lumaflex™ Band", answered.answer());

        ParsedStep xml = parse("""
                <tool_call>
                <function=computer_use>
                <parameter=action>terminate</parameter>
                <parameter=status>success</parameter>
                <parameter=answer>hollister</parameter>
                </function>
                </tool_call>""");
        assertEquals("hollister", xml.answer());

        assertNull(parse("<tool_call>{\"name\": \"computer_use\", \"arguments\": {\"action\": \"terminate\", \"status\": \"success\"}}</tool_call>").answer());
        assertNull(parse("<tool_call>{\"name\": \"computer_use\", \"arguments\": {\"action\": \"terminate\", \"status\": \"success\", \"answer\": \"  \"}}</tool_call>").answer());
        // Survives the narration that replaces the generic description.
        assertEquals("6", parse("""
                Action: Report the count.
                <tool_call>{"name": "computer_use", "arguments": {"action": "terminate", "status": "success", "answer": 6}}</tool_call>""").answer());
    }

    @Test
    void actionsAfterTerminateAreDropped() {
        ParsedStep step = parse("""
                <tool_call>{"name": "computer_use", "arguments": {"action": "wait"}}</tool_call>
                <tool_call>{"name": "computer_use", "arguments": {"action": "terminate", "status": "success"}}</tool_call>
                <tool_call>{"name": "computer_use", "arguments": {"action": "left_click", "coordinate": [1, 1]}}</tool_call>""");

        assertEquals(new Wait(null), step.action());
        assertEquals(Terminal.DONE, step.terminal());
    }

    @Test
    void noToolCallEndsTheTask() {
        assertEquals(Terminal.DONE, parse("The grades have been saved.").terminal());
        assertEquals(Terminal.FAIL, parse("This task is infeasible: there is no export option.").terminal());
    }

    @Test
    void callUserDependsOnInfeasibility() {
        String call = "<tool_call>{\"name\": \"computer_use\", \"arguments\": {\"action\": \"call_user\", \"text\": \"%s\"}}</tool_call>";
        assertEquals(Terminal.DONE, parse(call.formatted("Which course?")).terminal());
        assertEquals(Terminal.FAIL, parse(call.formatted("This is not possible.")).terminal());
    }

    @Test
    void emptyResponseProducesNothing() {
        ParsedStep step = parse("<think>thinking only</think>");
        assertEquals(Terminal.NONE, step.terminal());
        assertNull(step.action());
    }

    @Test
    void otherFunctionsAreIgnored() {
        ParsedStep step = parse("<tool_call>{\"name\": \"browser\", \"arguments\": {\"action\": \"left_click\"}}</tool_call>");
        assertNull(step.action());
        assertEquals(Terminal.DONE, step.terminal());
    }

    @Test
    void removedActionsAreUnsupportedAndDoNotEndTheTask() {
        ParsedStep step = parse("""
                Action: Drag the module to the top.
                <tool_call>{"name": "computer_use", "arguments": {"action": "left_mouse_down", "coordinate": [0, 0]}}</tool_call>
                <tool_call>{"name": "computer_use", "arguments": {"action": "mouse_move", "coordinate": [10, 10]}}</tool_call>
                <tool_call>{"name": "computer_use", "arguments": {"action": "left_click_drag", "coordinate": [999, 999]}}</tool_call>
                <tool_call>{"name": "computer_use", "arguments": {"action": "navigate", "text": "https://example.com"}}</tool_call>""");

        assertEquals(Terminal.NONE, step.terminal());
        assertNull(step.action());
        assertEquals(List.of(
                "left_mouse_down is not available: dragging is not supported",
                "mouse_move is not available: there is no cursor, click elements directly",
                "left_click_drag is not available: dragging is not supported",
                "navigate is not available"), step.unsupported());
        assertEquals("Drag the module to the top.", step.lowLevelInstruction());
    }

    @Test
    void supportedActionsNextToUnsupportedOnesStillRun() {
        ParsedStep step = parse("""
                <tool_call>{"name": "computer_use", "arguments": {"action": "right_click", "coordinate": [500, 500]}}</tool_call>
                <tool_call>{"name": "computer_use", "arguments": {"action": "wait", "time": 2}}</tool_call>""");

        assertEquals(new Wait(2.0), step.action());
        assertEquals(List.of("right_click is not available: context menus cannot be opened"), step.unsupported());
        assertEquals("Waiting", step.lowLevelInstruction());
    }

    @Test
    void clicksNeedACoordinate() {
        ParsedStep step = parse("<tool_call>{\"name\": \"computer_use\", \"arguments\": {\"action\": \"left_click\"}}</tool_call>");

        assertNull(step.action());
        assertEquals(List.of("left_click needs a coordinate"), step.unsupported());
        assertEquals(Terminal.NONE, step.terminal());
        assertEquals("Performing action", step.lowLevelInstruction());
    }

    @Test
    void browserAndSystemShortcutsAreRejected() {
        for (List<String> keys : List.of(List.of("ctrl", "t"), List.of("ctrl", "shift", "s"), List.of("ctrl", "alt", "t"),
                List.of("alt", "tab"), List.of("alt", "f4"), List.of("f5"), List.of("win"), List.of("control", "l"),
                List.of("ctrl", "v"))) {
            assertTrue(QwenResponseParser.isReservedChord(keys), keys.toString());
        }
        for (List<String> keys : List.of(List.of("enter"), List.of("esc"), List.of("tab"), List.of("shift", "tab"),
                List.of("ctrl", "a"), List.of("ctrl", "b"), List.of("ctrl", "z"), List.of("pagedown"), List.of("f2"),
                List.of("delete"))) {
            assertFalse(QwenResponseParser.isReservedChord(keys), keys.toString());
        }

        assumeTrue(KEY_PRESSES_ENABLED, "key presses are disabled");
        ParsedStep step = parse("<tool_call>{\"name\": \"computer_use\", \"arguments\": {\"action\": \"key\", \"keys\": \"ctrl+l\"}}</tool_call>");
        assertNull(step.action());
        assertEquals(List.of("ctrl+l is a browser or system shortcut"), step.unsupported());
        assertEquals(Terminal.NONE, step.terminal());
    }

    @Test
    void scrollKeepsItsCoordinateAndAcceptsAmountAliases() {
        ParsedStep scroll = parse("""
                <tool_call>{"name": "computer_use", "arguments": {"action": "scroll", "coordinate": [500, 500], "scroll_amount": -10}}</tool_call>""");
        assertEquals(new Scroll(-10, 960, 540, 1920, 1080), scroll.action());

        JsonObject json = scroll.action().toJson();
        assertEquals(-10, json.getInteger("amount"));
        assertEquals(960, json.getInteger("x"));
        assertEquals(1920, json.getInteger("screenshotWidth"));

        ParsedStep hscroll = parse("""
                <tool_call>{"name": "computer_use", "arguments": {"action": "hscroll", "amount": 3}}</tool_call>""");
        assertEquals(new HScroll(3, null, null, 1920, 1080), hscroll.action());

        ParsedStep zero = parse("""
                <tool_call>{"name": "computer_use", "arguments": {"action": "scroll", "coordinate": [500, 500], "text": "5"}}</tool_call>""");
        assertNull(zero.action());
        assertEquals(List.of("scroll needs a non-zero `pixels` amount"), zero.unsupported());
        assertEquals(Terminal.NONE, zero.terminal());
    }

    @Test
    void onlyTheFirstActionRuns() {
        ParsedStep step = parse("""
                Action: Type the title and save.
                <tool_call>{"name": "computer_use", "arguments": {"action": "mouse_move", "coordinate": [500, 500]}}</tool_call>
                <tool_call>{"name": "computer_use", "arguments": {"action": "type", "text": "Week 1"}}</tool_call>
                <tool_call>{"name": "computer_use", "arguments": {"action": "key", "keys": ["enter"]}}</tool_call>
                <tool_call>{"name": "computer_use", "arguments": {"action": "terminate", "status": "success"}}</tool_call>""");

        assertEquals(new TypeText("Week 1", KEY_PRESSES_ENABLED), step.action());
        assertEquals(List.of(
                "mouse_move is not available: there is no cursor, click elements directly",
                KEY_PRESSES_ENABLED ? "key (only one action runs per step)"
                        : "key is not available: key presses are disabled, click buttons to submit and use triple_click then type to replace text"),
                step.unsupported());
        // A terminal call still ends the task after the action.
        assertEquals(Terminal.DONE, step.terminal());
    }

    @Test
    void aStepWithoutAnActionLineIsDescribedAsPythonDescribesIt() {
        assertEquals("Performing click action", QwenResponseParser.fallbackInstruction(new LeftClick(1, 1, 10, 10), Terminal.NONE));
        assertEquals("Performing tripleClick action", QwenResponseParser.fallbackInstruction(new TripleClick(1, 1, 10, 10), Terminal.NONE));
        assertEquals("Performing typewrite action", QwenResponseParser.fallbackInstruction(new TypeText("a\nb"), Terminal.NONE));
        assertEquals("Performing press action", QwenResponseParser.fallbackInstruction(new TypeText("\nb"), Terminal.NONE),
                "Python presses Enter before typing the second line");
        assertEquals("Performing press action", QwenResponseParser.fallbackInstruction(new KeyPress(List.of("enter")), Terminal.NONE));
        assertEquals("Performing hotkey action", QwenResponseParser.fallbackInstruction(new KeyPress(List.of("ctrl", "a")), Terminal.NONE));
        assertEquals("Performing scroll action", QwenResponseParser.fallbackInstruction(new Scroll(-5, null, null, 10, 10), Terminal.NONE));
        assertEquals("Performing hscroll action", QwenResponseParser.fallbackInstruction(new HScroll(3, null, null, 10, 10), Terminal.NONE));
        assertEquals("Performing typewrite action", QwenResponseParser.fallbackInstruction(new TypeText("done"), Terminal.DONE),
                "the action comes before the terminal");
    }

    @Test
    void screenshotBecomesAWait() {
        ParsedStep step = parse("<tool_call>{\"name\": \"computer_use\", \"arguments\": {\"action\": \"screenshot\"}}</tool_call>");

        assertEquals(new Wait(null), step.action());
        assertTrue(step.unsupported().isEmpty());
        assertEquals(Terminal.NONE, step.terminal());
    }

    @Test
    void theToolAdvertisesOnlyWebActions() {
        JsonObject tool = QwenPrompts.toolsDef(1920, 1088, CoordinateType.RELATIVE);
        JsonObject properties = tool.getJsonObject("function").getJsonObject("parameters").getJsonObject("properties");
        List<String> actions = KEY_PRESSES_ENABLED
                ? List.of("key", "type", "left_click", "double_click", "triple_click", "scroll", "hscroll", "wait", "terminate", "call_user")
                : List.of("type", "left_click", "double_click", "triple_click", "scroll", "hscroll", "wait", "terminate", "call_user");
        assertEquals(actions, properties.getJsonObject("action").getJsonArray("enum").getList());
        assertEquals(KEY_PRESSES_ENABLED, properties.containsKey("keys"));
        assertEquals(KEY_PRESSES_ENABLED, properties.getJsonObject("action").getString("description").contains("* `key`"));
        String description = tool.getJsonObject("function").getString("description")
                + properties.getJsonObject("action").getString("description");
        for (String removed : List.of("mouse_move", "left_click_drag", "key_down", "right_click", "middle_click", "screenshot`", "take screenshots", "move the cursor")) {
            assertFalse(description.contains(removed), removed);
        }
    }

    @Test
    void absoluteCoordinatesScaleFromProcessedSize() {
        ParsedStep step = QwenResponseParser.parseResponse(
                "<tool_call>{\"name\": \"computer_use\", \"arguments\": {\"action\": \"left_click\", \"coordinate\": [960, 544]}}</tool_call>",
                CoordinateType.ABSOLUTE, 1920, 1080, 1920, 1088);
        assertEquals(new LeftClick(960, 540, 1920, 1080), step.action());
    }

    @Test
    void instructionJson() {
        UnchartedStep step = new UnchartedStep(3, "Click", new LeftClick(1, 2, 1920, 1080));
        assertEquals("uncharted_step", step.toJson().getString("action"));
        assertEquals("left_click", step.toJson().getJsonObject("unchartedAction").getString("action"));
        assertEquals(1920, step.toJson().getJsonObject("unchartedAction").getInteger("screenshotWidth"));
    }
}
