package ca.ualberta.odobot.semanticflow.mappers.impl;

import ca.ualberta.odobot.semanticflow.model.ClickEvent;
import ca.ualberta.odobot.semanticflow.model.InputChange;
import ca.ualberta.odobot.semanticflow.model.SelectEvent;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Live runs map clicks, selects and input changes without keeping the page they carry: their elements are detached copies
 * that hold the same HTML, text and attributes as the elements in the page.
 */
class LogUIInteractionMappersTest {

    private static final String PAGE = "<html><head><title>Orders</title></head><body>"
            + "<div id='grid'><p>Filter <b>orders</b></p>"
            + "<form><button class='action primary' type='submit' title='Search'><span>Search</span> now</button>"
            + "<select name='status'><option value='p'>Pending</option><option value='c' selected>Complete</option></select>"
            + "<input type='text' name='q' placeholder='Order #'></form></div></body></html>";

    private static final String BUTTON = "/html/body/div/form/button";
    private static final String SELECT = "/html/body/div/form/select";

    private static JsonObject boundingBox() {
        return new JsonObject().put("x", 1).put("y", 2).put("width", 3).put("height", 4)
                .put("top", 2).put("bottom", 6).put("left", 1).put("right", 4);
    }

    private static JsonObject event(String eventType, String name, String xpath, JsonObject element) {
        return new JsonObject().put("eventType", eventType)
                .put("metadata", new JsonArray().add(new JsonObject().put("name", "fieldValue").put("value", "100")))
                .put("eventDetails", new JsonObject()
                        .put("name", name)
                        .put("xpath", xpath)
                        .put("element", element.encode())
                        .put("domSnapshot", new JsonObject().put("outerHTML", PAGE).encode())
                        .put("boundingBox", boundingBox()));
    }

    private static JsonObject click() {
        return event("interactionEvent", "ELEMENT_CLICK", BUTTON, new JsonObject().put("xpath", BUTTON)
                .put("localName", "button").put("baseURI", "http://shop.test/admin/sales/order/").put("id", ""));
    }

    private static JsonObject select() {
        return event("interactionEvent", "SELECT", SELECT, new JsonObject().put("localName", "select"));
    }

    private static JsonObject input() {
        return event("interactionEvent", "INPUT_CHANGE", "/html/body/div/form/input", new JsonObject()
                .put("localName", "input").put("baseURI", "http://shop.test/admin/sales/order/").put("id", "")
                .put("outerHTML", "<input type='text' name='q' placeholder='Order #'>"));
    }

    private static Element inPage(String xpath) {
        return Jsoup.parse(PAGE).selectXpath(xpath).first();
    }

    private static void assertDetachedCopyOf(String xpath, Element element) {
        Element original = inPage(xpath);
        assertEquals(original.outerHtml(), element.outerHtml());
        assertEquals(original.text(), element.text());
        assertEquals(original.attributes(), element.attributes());
        Document owner = element.ownerDocument();
        assertNotNull(owner);
        assertEquals(1, owner.childNodeSize(), "the copy's document holds only the copy, not the page");
        assertSame(element, owner.child(0));
        assertTrue(owner.select("#grid").isEmpty());
    }

    @Test
    void aLiveClickKeepsADetachedCopyOfItsTargetAndNoPage() {
        ClickEvent click = new LogUIClickEventMapper(false).map(click());

        assertNull(click.getDomSnapshot());
        assertDetachedCopyOf(BUTTON, click.getTriggerElement());
        assertEquals("Search now", click.getTriggerElement().text());
        assertNull(click.getScreenshot(), "this event carries no screenshot");
    }

    @Test
    void aClickKeepsThePageByDefault() {
        ClickEvent click = new LogUIClickEventMapper().map(click());

        assertNotNull(click.getDomSnapshot());
        assertSame(click.getDomSnapshot(), click.getTriggerElement().ownerDocument());
    }

    @Test
    void aLiveSelectKeepsADetachedCopyWithItsOptionsAndNoPage() {
        SelectEvent select = new LogUISelectEventMapper(false).map(select());

        assertNull(select.getDomSnapshot());
        assertDetachedCopyOf(SELECT, select.selectElement());
        assertEquals(2, select.selectElement().select("option").size());
        assertEquals("c", select.selectElement().select("option[selected]").first().val());
    }

    @Test
    void aSelectKeepsThePageByDefault() {
        SelectEvent select = new LogUISelectEventMapper().map(select());

        assertNotNull(select.getDomSnapshot());
        assertSame(select.getDomSnapshot(), select.selectElement().ownerDocument());
    }

    @Test
    void aLiveInputChangeParsesNoPage() {
        InputChange change = new LogUIInputChangeMapper(false).map(input());

        assertNull(change.getDomSnapshot());
        assertEquals("q", change.getInputElement().attr("name"));
        assertEquals("Order #", change.getPlaceholderText());
        assertEquals("100", change.getValue());
    }

    @Test
    void anInputChangeKeepsThePageByDefault() {
        InputChange change = new LogUIInputChangeMapper().map(input());

        assertNotNull(change.getDomSnapshot());
        assertEquals("Orders", change.getDomSnapshot().title());
    }
}
