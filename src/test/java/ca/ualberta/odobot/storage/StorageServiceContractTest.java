package ca.ualberta.odobot.storage;

import ca.ualberta.odobot.storage.impl.AbstractJdbcStorageService;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * What the odobot store must do the same on every backend. {@link SqliteStorageServiceTest} and
 * {@link PostgresStorageServiceTest} run it.
 */
abstract class StorageServiceContractTest {

    protected Vertx vertx;
    protected StorageService storage;

    /**
     * @return the configuration of a new, empty store.
     */
    protected abstract StorageConfig newStore() throws Exception;

    protected void dropStore() throws Exception {
    }

    @BeforeEach
    void open() throws Exception {
        vertx = Vertx.vertx();
        storage = StorageService.create(vertx, newStore());
        await(((AbstractJdbcStorageService) storage).schemaReady());
    }

    @AfterEach
    void close() throws Exception {
        if (storage != null) {
            await(((AbstractJdbcStorageService) storage).close());
        }
        await(vertx.close());
        dropStore();
    }

    static <T> T await(Future<T> future) throws Exception {
        return future.toCompletionStage().toCompletableFuture().get(60, TimeUnit.SECONDS);
    }

    @Test
    void aNormalizedLinkIsUpsertedAndFoundByLabel() throws Exception {
        await(storage.saveNormalizedLink("/courses/:id", "Course"));
        await(storage.saveNormalizedLink("/courses/:id", "Course page"));
        await(storage.saveNormalizedLink("/users/:id", "User"));

        assertEquals("Course page", await(storage.getLabelByNormalizedHref("/courses/:id")));
        assertEquals(Set.of("/courses/:id"), await(storage.getNormalizedHrefsByLabel("Course page")));
        assertEquals(Set.of(), await(storage.getNormalizedHrefsByLabel("Course")));
        assertEquals(Set.of("Course page", "User"), await(storage.getResourceParameterLabels()));
    }

    @Test
    void enteredDataIsAppendedOnceEach() throws Exception {
        for (String entered : List.of("alice", "bob", "alice")) {
            await(storage.saveDataEntryInfo(new JsonObject()
                    .put("xpath", "/html/body/form/input[1]")
                    .put("input_element", "<input name='user'>")
                    .put("html_context", "<form></form>")
                    .put("entered_data", entered)));
        }
        List<JsonObject> entries = await(storage.getAllDataEntryInfo());
        assertEquals(1, entries.size());
        assertEquals(new JsonArray().add("alice").add("bob"), entries.get(0).getJsonArray("enteredData"));
    }

    @Test
    void annotationsJoinTheirDataEntries() throws Exception {
        await(storage.saveDataEntryInfo(new JsonObject().put("xpath", "/x").put("input_element", "<input>")
                .put("html_context", "<form>").put("entered_data", "42").put("radio_group", "g")));
        await(storage.saveDataEntryAnnotation(new JsonObject().put("xpath", "/x").put("label", "Age")
                .put("description", "How old").put("radioGroup", "g")));

        List<JsonObject> annotations = await(storage.getAllDataEntryAnnotations());
        assertEquals(1, annotations.size());
        assertEquals("Age", annotations.get(0).getString("label"));

        JsonObject info = await(storage.getAllDataEntryInfoForXpath("/x"));
        assertEquals("Age", info.getString("label"));
        assertEquals("g", info.getString("radioGroup"));
        assertEquals(new JsonArray().add("42"), info.getJsonArray("enteredData"));
    }

    @Test
    void aDuplicateEventMappingIsIgnored() throws Exception {
        await(storage.saveEventNodeMapping("t1#1", "n1", 1, "t1"));
        await(storage.saveEventNodeMapping("t1#1", "n1", 1, "t1"));
        assertEquals(Set.of("n1"), await(storage.getModelNodeIdsForTrajectory("t1")));
    }

    @Test
    void theNavModelDistanceIsTheDifferenceOfAveragePositions() throws Exception {
        await(storage.saveEventNodeMapping("t1#1", "A", 1, "t1"));
        await(storage.saveEventNodeMapping("t1#4", "B", 4, "t1"));
        await(storage.saveEventNodeMapping("t2#2", "A", 2, "t2"));
        await(storage.saveEventNodeMapping("t2#6", "B", 6, "t2"));
        await(storage.saveEventNodeMapping("t3#9", "C", 9, "t3"));

        assertEquals(3.5, await(storage.getEstimatedNavModelDistance("A", "B")), 1e-9);
        assertNull(await(storage.getEstimatedNavModelDistance("A", "C")), "never seen together");

        await(storage.mergeEventNodeMappings(Set.of("A"), "A2"));
        assertEquals(Set.of("A2", "B"), await(storage.getModelNodeIdsForTrajectory("t1")));
    }

    @Test
    void eventDescriptionsAndApiCallsJoinOnTrajectoryAndIndex() throws Exception {
        await(storage.saveTrajectoryEventDescription(1, "t1", "idx", "Clicked Save", "SAVE", "2026-12-01T00:00:00Z", "m"));
        await(storage.saveTrajectoryEventDescription(2, "t1", "idx", "Typed a name", "TYPE", "2026-12-01T00:00:01Z", "m"));
        await(storage.saveEventNodeMapping("t1#1", "n-save", 1, "t1"));
        await(storage.saveTrajectoryAPICall("t1", 1, "POST", "/api/save", "saveThing",
                new JsonObject().put("a", 1).encode(), new JsonObject().put("ok", true).encode(), "idx"));

        assertEquals(Set.of("n-save"), await(storage.getModelNodeIdsBySymbol("SAVE")));
        assertEquals(Set.of("t1"), await(storage.getEventDescriptionsTrajectoryIds("idx")));

        List<JsonObject> calls = await(storage.getAPICallsForTrajectory("t1"));
        assertEquals(1, calls.size());
        assertEquals(1, calls.get(0).getInteger("eventIndex"));
        assertEquals("Clicked Save", calls.get(0).getString("description"));
        assertEquals(new JsonObject().put("ok", true), calls.get(0).getJsonObject("response"));

        Set<JsonObject> descriptions = await(storage.getEventDescriptionsForNodeId("n-save"));
        assertEquals(Set.of("Clicked Save"), descriptions.stream().map(d -> d.getString("description")).collect(Collectors.toSet()));
    }

    @Test
    void syntheticTasksAreSavedAndRead() throws Exception {
        await(storage.saveSyntheticTask("t1", "Create a course", "2026-12-01", "m", "idx"));
        assertEquals("Create a course", await(storage.getTaskDescription("t1")));
        assertEquals(Set.of("t1"), await(storage.getSyntheticTaskTrajectoryIds("idx")));
        assertEquals(1, await(storage.getSyntheticTasks()).size());
    }

    /**
     * The generated prefix and dynamic tag of {@code common_substructures} are the same on every backend.
     */
    @Test
    void commonSubstructuresGetTheirPrefixAndDynamicTag() throws Exception {
        Map<String, List<String>> expected = Map.of(
                "/html/body/div[2]/span", List.of("/html/body/div[2]", "span"),
                "/html/body/div[2]", List.of("/html/body", "div"),
                "/a", List.of("", "a"),
                "div[3]", List.of("", "div"),
                "/html/body/ul/li[@class='x/y']", List.of("/html/body/ul/li[@class='x", "y']"));
        int node = 0;
        for (String xpath : expected.keySet()) {
            await(storage.saveCommonSubstructure("c1", new JsonObject().put("snapshotId", "s1").put("clusterId", "1")
                    .put("nodeId", String.valueOf(node++)).put("robustXpath", xpath).put("html", "<b>" + xpath + "</b>")
                    .put("originalXpath", xpath)));
        }
        Set<JsonObject> containers = await(storage.getUniqueCommonSubstructureContainers());
        assertEquals(expected.size(), containers.size());
        for (JsonObject container : containers) {
            List<String> want = expected.get(container.getString("original_xpath"));
            assertEquals(want, List.of(container.getString("prefix"), container.getString("dynamic_tag")),
                    container.getString("original_xpath"));
        }
        assertEquals(Set.of("s1"), await(storage.getMinedSnapshotIds("c1")));
    }

    @Test
    void hrefValuesAreDistinctAnchorHrefs() throws Exception {
        await(storage.saveHTMLAttribute("a", "href", "/x"));
        await(storage.saveHTMLAttribute("a", "href", "/x"));
        await(storage.saveHTMLAttributes(List.of(new JsonArray().add("a").add("href").add("/y"),
                new JsonArray().add("div").add("href").add("/z"),
                new JsonArray().add("a").add("title").add("it's"))));
        assertEquals(Set.of("/x", "/y"), new HashSet<>(await(storage.getDistinctHrefValues())));
    }

    @Test
    void domSnapshotsAreReadById() throws Exception {
        await(storage.saveDOMSnapshot("d1", "<html>1</html>", "http://h/a?b=1", "idx"));
        await(storage.saveDOMSnapshot("d2", "<html>2</html>", "http://h/c", "idx"));
        List<JsonObject> snapshots = await(storage.getDomSnapshots(Set.of("d1", "d2")));
        assertEquals(Set.of("<html>1</html>", "<html>2</html>"),
                snapshots.stream().map(s -> s.getString("snapshot")).collect(Collectors.toSet()));
    }
}
