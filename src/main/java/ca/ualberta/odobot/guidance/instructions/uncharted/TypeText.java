package ca.ualberta.odobot.guidance.instructions.uncharted;

import io.vertx.core.json.JsonObject;

/**
 * Type text into the focused element. Line breaks are normalised to {@code \n}.
 *
 * <p>Synthetic key events insert no text, so OdoX edits the element itself:</p>
 * <ul>
 *     <li>An {@code input}, {@code textarea} or contenteditable element gets the text at the caret, replacing the
 *     selection (so a {@link TripleClick} followed by a TypeText replaces the field's text). OdoX uses
 *     {@code execCommand('insertText')}, falling back to the native value setter as {@code performInput} in
 *     guidance.js does, and dispatches a single {@code input} event for the whole text. One event per character
 *     would make LogUI record, and screenshot, every character.</li>
 *     <li>With {@link #enterOnLineBreak} (the default), each {@code \n} is handled as a {@link KeyPress} of
 *     {@code enter}: a line break in a textarea or contenteditable element, a form submission in an input. Without
 *     it, no key is pressed: a textarea or contenteditable element gets the line break as text, and an input drops
 *     it.</li>
 *     <li>A focused {@code select} selects the first option whose visible text matches the text (case-insensitive,
 *     exact match before prefix match) and dispatches {@code input} and {@code change}. Synthetic clicks cannot
 *     open the native option list, so this is how the agent picks an option.</li>
 * </ul>
 */
public class TypeText extends UnchartedInstruction {

    public final String text;

    /**
     * Whether each line break is an Enter key press. Sent to OdoX only when false, so an instruction that presses
     * Enter is encoded, and compares, as it always was.
     */
    public final boolean enterOnLineBreak;

    public TypeText(String text) {
        this(text, true);
    }

    public TypeText(String text, boolean enterOnLineBreak) {
        this.text = text == null ? "" : text.replace("\r\n", "\n").replace("\r", "\n");
        this.enterOnLineBreak = enterOnLineBreak;
    }

    @Override
    public String action() {
        return "type";
    }

    @Override
    public JsonObject toJson() {
        JsonObject json = super.toJson().put("text", text);
        if (!enterOnLineBreak) {
            json.put("enterOnLineBreak", false);
        }
        return json;
    }
}
