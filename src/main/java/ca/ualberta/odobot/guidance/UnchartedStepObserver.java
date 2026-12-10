package ca.ualberta.odobot.guidance;

import ca.ualberta.odobot.semanticflow.model.Observation;
import ca.ualberta.odobot.semanticflow.model.Screenshot;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.Consumer;

/**
 * Makes the observation of each uncharted step, as OSWorld does: execute the action, wait, take a screenshot.
 *
 * <p>OdoX takes the page's DOM snapshot with the screenshot, so the observation carries both.</p>
 *
 * <p>Observing starts once OdoX reports the step done (EXECUTE_DONE), so the action has run, and a {@code wait} action
 * has already waited, before the observer's clock starts. Every event OdoX sends restarts a quiet period; when the page
 * has been quiet for {@link #quietPeriod} the screenshot is requested, and the resulting {@link Observation} (trigger
 * {@link Observation.Trigger#UNCHARTED_ACTION}) goes to the uncharted agent. So every step yields exactly one screenshot,
 * taken after the step, once the page has settled, whatever events the step produced, including none. A page that never
 * goes quiet is screenshotted after {@link #maxWait}.</p>
 *
 * <p>A quiet event stream does not mean the page is done: OdoX sends a request's NETWORK_EVENT only once it completes,
 * so a slow navigation or XHR looks quiet while it is in flight. So OdoX, on GET_SCREENSHOT, first waits for the
 * observed tab to settle and only then captures it (odo-sight's {@code scripts/pageActivity.js}). The tab is busy while
 * a top-frame navigation is pending, or a relevant request is in flight: one of that tab's, to an http(s) URL on the
 * target host (the check charted NETWORK_EVENTs use, OdoBot's own hosts excluded), of any type but websocket, media,
 * beacon, ping, csp_report and speculative, not yet completed or failed, and under 60 s old. Once the tab has been idle
 * for {@link #settleMs} it is captured, after {@link #settleMaxMs} in any case. This does not change which requests are
 * charted. The reply says how long that took, which the {@link Observation} keeps ({@link Observation#getSettle()}).</p>
 *
 * <p>Calls must come from a single Vert.x context; the timers it sets run there too.</p>
 */
public class UnchartedStepObserver {

    private static final Logger log = LoggerFactory.getLogger(UnchartedStepObserver.class);

    /**
     * The duration OdoX waits for a {@code wait} action without one, UNCHARTED_DEFAULT_WAIT_SECONDS in guidance.js.
     */
    private static final double DEFAULT_WAIT_SECONDS = 2.0;

    /**
     * How long, in milliseconds, the page must go without an event before the screenshot is taken.
     */
    public long quietPeriod = 1500;

    /**
     * How long, in milliseconds, after the step was done the screenshot is taken even if the page is still busy.
     */
    public long maxWait = 15000;

    /**
     * How long, in milliseconds, to wait for OdoX's reply to a screenshot request before asking again: a minute, well
     * past OdoX's longest wait for the page to settle ({@link #settleMaxMs}), so OdoX is not asked again while it is
     * still waiting. Never less than {@link #settleMaxMs} plus {@link #settleReplyMargin} in any case.
     */
    public long replyTimeout = 60000;

    /**
     * How long, in milliseconds, OdoX's observed tab must stay idle (no navigation pending, no relevant request in
     * flight) before OdoX captures it. Sent with GET_SCREENSHOT.
     */
    public long settleMs = 500;

    /**
     * How long, in milliseconds, OdoX waits at most for the observed tab to settle before capturing it anyway. Sent with
     * GET_SCREENSHOT. Raised from 8 s to 30 s on 2026-12-09, as slow Magento admin pages (e.g. a product edit page)
     * were still loading at 8 s. Keep it below {@link #replyTimeout}; the reply timeout is stretched if it is not.
     */
    public long settleMaxMs = 30000;

    /**
     * Time, in milliseconds, allowed for OdoX's capture and reply on top of {@link #settleMaxMs}.
     */
    public long settleReplyMargin = 2000;

    /**
     * How many times a screenshot is requested before giving up on the step.
     */
    public int maxScreenshotRequests = 3;

    private final Vertx vertx;
    private final Runnable requestScreenshot;
    private final Consumer<Observation> onObservation;

    /**
     * The step being observed, as sent to OdoX, or null.
     */
    private JsonObject step = null;
    private long doneAt;
    private long timer = -1;
    private int screenshotRequests = 0;

    /**
     * @param requestScreenshot sends a GET_SCREENSHOT request to OdoX. Its reply must be passed to {@link #onScreenshot}.
     * @param onObservation receives the observation of each step.
     */
    public UnchartedStepObserver(Vertx vertx, Runnable requestScreenshot, Consumer<Observation> onObservation){
        this.vertx = vertx;
        this.requestScreenshot = requestScreenshot;
        this.onObservation = onObservation;
    }

    /**
     * Starts observing a step OdoX has just reported done, or one that never ran and is observed again (see
     * {@link RequestManager#onInstructionLost}). A step still being observed is abandoned.
     * @param step the step instruction as sent, with its action under {@code unchartedAction}.
     */
    public void observe(JsonObject step){
        if(this.step != null){
            log.warn("Uncharted step {} was done before step {} was observed, abandoning the observation of step {}.",
                    step.getValue("step"), this.step.getValue("step"), this.step.getValue("step"));
        }
        this.step = step;
        this.doneAt = System.currentTimeMillis();
        this.screenshotRequests = 0;
        schedule(quietPeriod);
    }

    /**
     * An event arrived from OdoX: the page is not quiet yet.
     */
    public void onEvent(){
        if(step == null || screenshotRequests > 0){
            return;
        }
        long now = System.currentTimeMillis();
        long deadline = doneAt + maxWait;
        schedule(Math.max(0, Math.min(quietPeriod, deadline - now)));
    }

    /**
     * OdoX's reply to a screenshot request.
     * @param base64Screenshot the screenshot, or null.
     * @param userLocation the url of the active tab, or null.
     * @param domSnapshot the page's DOM snapshot taken with the screenshot, or null.
     */
    public void onScreenshot(String base64Screenshot, String userLocation, String domSnapshot){
        onScreenshot(base64Screenshot, userLocation, domSnapshot, null);
    }

    /**
     * OdoX's reply to a screenshot request.
     * @param base64Screenshot the screenshot, or null.
     * @param userLocation the url of the active tab, or null.
     * @param domSnapshot the page's DOM snapshot taken with the screenshot, or null.
     * @param settle how long OdoX waited for the page to settle first, {@code {waitedMs, cappedOut, pending}}, or null if
     *               it did not.
     */
    public void onScreenshot(String base64Screenshot, String userLocation, String domSnapshot, JsonObject settle){
        if(step == null || screenshotRequests == 0){
            log.warn("Got a screenshot that no uncharted step is waiting for, ignoring it.");
            return;
        }
        cancelTimer();
        Observation observation = new Observation(Observation.Trigger.UNCHARTED_ACTION, step.getJsonObject("unchartedAction"),
                userLocation, Screenshot.fromBase64(base64Screenshot), System.currentTimeMillis(),
                step.getInteger("step"), step.getString("id"), domSnapshot).setSettle(settle);
        if(domSnapshot == null){
            log.warn("OdoX observed uncharted step {} without a DOM snapshot.", step.getValue("step"));
        }
        if(settle == null){
            log.info("OdoX did not wait for the page to settle before observing uncharted step {}.", step.getValue("step"));
        }else if(settle.getBoolean("cappedOut", false)){
            log.warn("OdoX observed uncharted step {} while the page was still busy after {} ms: {}", step.getValue("step"),
                    settle.getValue("waitedMs"), settle.getValue("pending"));
        }else{
            log.info("OdoX waited {} ms for the page to settle before observing uncharted step {}.", settle.getValue("waitedMs"),
                    step.getValue("step"));
        }
        log.info("Observed uncharted step {} {} ms after it was done.", step.getValue("step"), observation.timestamp() - doneAt);
        step = null;
        screenshotRequests = 0;
        onObservation.accept(observation);
    }

    /**
     * Stops observing, e.g. when the task ends.
     */
    public void stop(){
        cancelTimer();
        step = null;
        screenshotRequests = 0;
    }

    private void schedule(long delay){
        cancelTimer();
        timer = vertx.setTimer(Math.max(1, delay), id->{
            timer = -1;
            onTimer();
        });
    }

    private void onTimer(){
        if(step == null){
            return;
        }
        if(screenshotRequests >= maxScreenshotRequests){
            log.error("OdoX did not answer {} screenshot requests for uncharted step {}, giving up on observing it.",
                    screenshotRequests, step.getValue("step"));
            stop();
            return;
        }
        if(screenshotRequests > 0){
            log.warn("No reply to the screenshot request for uncharted step {}, asking again.", step.getValue("step"));
        }
        screenshotRequests++;
        requestScreenshot.run();
        schedule(effectiveReplyTimeout());
    }

    /**
     * {@link #replyTimeout}, stretched to cover OdoX's wait for the page to settle.
     */
    long effectiveReplyTimeout(){
        return Math.max(replyTimeout, settleMaxMs + settleReplyMargin);
    }

    private void cancelTimer(){
        if(timer != -1){
            vertx.cancelTimer(timer);
            timer = -1;
        }
    }

    /**
     * How long a wait action makes OdoX wait, in milliseconds, or 0 for other actions. The dispatcher allows for it when
     * it waits for the step's EXECUTE_DONE.
     */
    static long waitMillis(JsonObject action){
        if(action == null || !"wait".equals(action.getString("action"))){
            return 0;
        }
        Double seconds = action.getDouble("seconds");
        return Math.round(1000 * Math.max(0, seconds != null ? seconds : DEFAULT_WAIT_SECONDS));
    }
}
