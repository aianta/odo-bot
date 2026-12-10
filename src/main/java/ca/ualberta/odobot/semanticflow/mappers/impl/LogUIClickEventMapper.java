package ca.ualberta.odobot.semanticflow.mappers.impl;

import ca.ualberta.odobot.semanticflow.mappers.JsonMapper;
import ca.ualberta.odobot.semanticflow.model.BoundingBox;
import ca.ualberta.odobot.semanticflow.model.ClickEvent;
import ca.ualberta.odobot.semanticflow.model.InteractionType;
import ca.ualberta.odobot.semanticflow.model.Screenshot;
import io.vertx.core.json.JsonObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class LogUIClickEventMapper extends JsonMapper<ClickEvent> {

    private static final Logger log = LoggerFactory.getLogger(LogUIClickEventMapper.class);

    private final boolean keepDom;

    public LogUIClickEventMapper(){
        this(true);
    }

    /**
     * @param keepDom whether to keep the parsed page snapshot. A snapshot is a whole page, so a live run that keeps one per
     *                click holds many parsed pages. Without it, {@link ClickEvent#getDomSnapshot()} is null, and
     *                {@link ClickEvent#getTriggerElement()} is a detached copy of the clicked element: its own HTML, text and
     *                attributes are those of the element in the page, but it has no ancestors or siblings.
     */
    public LogUIClickEventMapper(boolean keepDom){
        this.keepDom = keepDom;
    }

    @Override
    public ClickEvent map(JsonObject event) {

        JsonObject eventDetails = event.getJsonObject("eventDetails");
        JsonObject elementData = new JsonObject(eventDetails.getString("element"));
        JsonObject domData = new JsonObject(eventDetails.getString("domSnapshot"));


        ClickEvent result = new ClickEvent();
        Document page = Jsoup.parse(domData.getString("outerHTML"));
        if(keepDom){
            result.setDomSnapshot(page);
        }
        result.setXpath(elementData.getString("xpath"));
        result.setTag(elementData.getString("localName"));
        result.setBaseURI(elementData.getString("baseURI"));
        result.setHtmlId(elementData.getString("id"));
        Element trigger = page.selectXpath(result.getXpath()).first();
        //A copy holds only the element, so that the page is not kept alive through the element's ancestors.
        result.setTriggerElement(keepDom || trigger == null ? trigger : trigger.clone());
        result.setType(InteractionType.CLICK);
        result.setScreenshot(Screenshot.fromBase64(eventDetails.getString("screenshot")));
        result.setBoundingBox(new BoundingBox(eventDetails.getJsonObject("boundingBox")));

        return result;
    }
}
