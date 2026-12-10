package ca.ualberta.odobot.semanticflow.mappers.impl;

import ca.ualberta.odobot.semanticflow.mappers.JsonMapper;
import ca.ualberta.odobot.semanticflow.model.BoundingBox;
import ca.ualberta.odobot.semanticflow.model.Screenshot;
import ca.ualberta.odobot.semanticflow.model.SelectEvent;
import io.vertx.core.json.JsonObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class LogUISelectEventMapper extends JsonMapper<SelectEvent> {

    private static final Logger log = LoggerFactory.getLogger(LogUISelectEventMapper.class);

    private final boolean keepDom;

    public LogUISelectEventMapper(){
        this(true);
    }

    /**
     * @param keepDom whether to keep the parsed page snapshot. A snapshot is a whole page, so a live run that keeps one per
     *                select holds many parsed pages. Without it, {@link SelectEvent#getDomSnapshot()} is null, and
     *                {@link SelectEvent#selectElement()} is a detached copy of the select element: its own HTML, options and
     *                attributes are those of the element in the page, but it has no ancestors or siblings.
     */
    public LogUISelectEventMapper(boolean keepDom){
        this.keepDom = keepDom;
    }

    public SelectEvent map(JsonObject event){
        JsonObject eventDetails = event.getJsonObject("eventDetails");
        JsonObject elementData = new JsonObject(eventDetails.getString("element"));
        JsonObject domData = new JsonObject(eventDetails.getString("domSnapshot"));

        SelectEvent selectEvent = new SelectEvent();
        Document page = Jsoup.parse(domData.getString("outerHTML"));
        if(keepDom){
            selectEvent.setDomSnapshot(page);
        }
        selectEvent.setXpath(eventDetails.getString("xpath"));
        selectEvent.setTag(elementData.getString("localName"));
        Element select = page.selectXpath(selectEvent.getXpath()).first();
        //A copy holds only the element, so that the page is not kept alive through the element's ancestors.
        selectEvent.setSelectElement(keepDom || select == null ? select : select.clone());

        selectEvent.setScreenshot(Screenshot.fromBase64(eventDetails.getString("screenshot")));
        selectEvent.setBoundingBox(new BoundingBox(eventDetails.getJsonObject("boundingBox")));

        return selectEvent;
    }

}
