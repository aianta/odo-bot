package ca.ualberta.odobot.semanticflow.mappers.impl;

import ca.ualberta.odobot.semanticflow.mappers.JsonMapper;
import ca.ualberta.odobot.semanticflow.model.*;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

import static ca.ualberta.odobot.semanticflow.mappers.impl.InputChangeMapper.getMetadataValue;

public class LogUIInputChangeMapper extends JsonMapper<InputChange> {

    private static final Logger log = LoggerFactory.getLogger(LogUIInputChangeMapper.class);

    private final boolean keepDom;

    public LogUIInputChangeMapper(){
        this(true);
    }

    /**
     * @param keepDom whether to parse and keep the page snapshot. A snapshot is a whole page, so a live run that keeps one
     *                per input change holds many parsed pages. Without it, {@link InputChange#getDomSnapshot()} is null. The
     *                input element is unaffected: it is parsed from the event's own copy of the element either way.
     */
    public LogUIInputChangeMapper(boolean keepDom){
        this.keepDom = keepDom;
    }

    @Override
    public InputChange map(JsonObject event) {

        JsonObject eventDetails = event.getJsonObject("eventDetails");
        JsonObject elementData = new JsonObject(eventDetails.getString("element"));
        JsonArray metadata = event.getJsonArray("metadata");

        Element element = extractElement(elementData.getString("outerHTML"));

        /**
         * Handle the different kinds of input change events:
         * TinyMCE, Checkbox, RadioButton, or regular input changes (text).
         */
        InputChange result = null;
        if (eventDetails.containsKey("source") && eventDetails.getString("source").equals("tinyMCE")){
            result = new TinymceEvent();
            ((TinymceEvent)result).setInputType(eventDetails.getString("inputType"));
            ((TinymceEvent)result).setEditorId(eventDetails.getString("editorId"));
            ((TinymceEvent)result).setValue(eventDetails.getString("editorContent"));

            result.setInputElement(element);

        }else if (isCheckbox(element)){
            result = new CheckboxEvent();

        }else if (isRadioButton(element)){
            result = new RadioButtonEvent();
            ((RadioButtonEvent) result).setRadioGroup(eventDetails.getString("radioGroup"));

            //Extract the other radio buttons in the radio group.
            JsonArray relatedElements = new JsonArray(eventDetails.getString("relatedElements"));
            List<RadioButtonEvent.RadioButton> buttons = relatedElements.stream().map(o->(JsonObject)o)
                    .map(_element->{
                        RadioButtonEvent.RadioButton radioButton = new RadioButtonEvent.RadioButton(
                                _element.getString("baseURI"),
                                _element.getString("xpath"),
                                _element.getString("html"),
                                _element.getBoolean("checked"),
                                _element.getString("value")
                        );
                        return radioButton;
                    }).toList();
            for (RadioButtonEvent.RadioButton radioButton : buttons){
                ((RadioButtonEvent) result).addOption(radioButton);
            }
            result.setInputElement(element);

        }else {
            result = new InputChange();
            result.setInputElement(element); //Input element needs to be set before placeholder
            result.setHtmlId(elementData.getString("id"));
            result.setPlaceholderText(result.getInputElement().attr("placeholder"));
            result.setValue(getMetadataValue("fieldValue", metadata));
        }

        if(keepDom){
            JsonObject domData = new JsonObject(eventDetails.getString("domSnapshot"));
            result.setDomSnapshot(Jsoup.parse(domData.getString("outerHTML")));
        }
        result.setXpath(eventDetails.getString("xpath"));
        result.setTag(elementData.getString("localName"));
        result.setBaseURI(elementData.getString("baseURI"));
        //LogUI sends TinyMCE edits as custom events, which carry no bounding box.
        JsonObject boundingBox = eventDetails.getJsonObject("boundingBox");
        result.setBoundingBox(boundingBox != null? new BoundingBox(boundingBox): null);
        result.setScreenshot(Screenshot.fromBase64(eventDetails.getString("screenshot")));



        return result;
    }

    private static boolean isRadioButton(Element element){
        if(element.hasAttr("type")){
            return element.attr("type").equals("radio");
        }
        return false;
    }

    private static boolean isCheckbox(Element element){
        if (element.hasAttr("type")){
            return element.attr("type").equals("checkbox");
        }
        return false;
    }
}
