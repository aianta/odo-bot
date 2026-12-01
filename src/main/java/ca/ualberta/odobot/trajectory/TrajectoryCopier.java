package ca.ualberta.odobot.trajectory;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Copies trajectories, ids and all, from any database of the trajectory schema into a new SQLite file of it: how a
 * Postgres store is snapshotted, and how one experiment is cut out of a SQLite one.
 */
final class TrajectoryCopier {

    private static final Logger log = LoggerFactory.getLogger(TrajectoryCopier.class);

    private TrajectoryCopier() {
    }

    /**
     * The tables in the order their foreign keys need, each with the rows to copy of one experiment ({@code ?}), or
     * null for a table copied whole or by its own rule.
     */
    private static final Map<String, String> EXPERIMENT_FILTERS = new LinkedHashMap<>();

    static {
        EXPERIMENT_FILTERS.put("trajectories", "experiment_id = ?");
        EXPERIMENT_FILTERS.put("dom_snapshots", "id IN (SELECT e.dom_snapshot_id FROM timeline_entities e JOIN trajectories t ON t.id = e.trajectory_id WHERE t.experiment_id = ?)");
        EXPERIMENT_FILTERS.put("timeline_entities", "trajectory_id IN (SELECT id FROM trajectories WHERE experiment_id = ?)");
        EXPERIMENT_FILTERS.put("agent_steps", "trajectory_id IN (SELECT id FROM trajectories WHERE experiment_id = ?)");
        EXPERIMENT_FILTERS.put("step_entity_links", "step_id IN (SELECT s.id FROM agent_steps s JOIN trajectories t ON t.id = s.trajectory_id WHERE t.experiment_id = ?)");
    }

    /**
     * Create {@code target} and copy the source's trajectories into it, with its {@code dataset_meta} except writer
     * heartbeats. The source is only read.
     *
     * @param experimentId the experiment to copy, or null for every one.
     * @return how many trajectories were copied.
     */
    static int copy(Connection source, Path target, String experimentId) throws SQLException {
        if (Files.exists(target)) {
            throw new SQLException(target + " already exists");
        }
        int trajectories = 0;
        try (TrajectoryDatabase out = TrajectoryDatabase.open(target)) {
            try (PreparedStatement meta = source.prepareStatement(
                    "SELECT key, value FROM dataset_meta WHERE key <> 'writer' AND key NOT LIKE 'writer:%'");
                 ResultSet rows = meta.executeQuery()) {
                while (rows.next()) {
                    out.putMeta(rows.getString(1), rows.getString(2));
                }
            }
            if (experimentId != null) {
                out.putMeta("snapshot_of_experiment", experimentId);
            }

            for (Map.Entry<String, String> table : EXPERIMENT_FILTERS.entrySet()) {
                int copied = copyTable(source, out.connection(), table.getKey(), experimentId == null ? null : table.getValue(), experimentId);
                if (table.getKey().equals("trajectories")) {
                    trajectories = copied;
                }
            }
            out.commit();
        } catch (SQLException | RuntimeException e) {
            try {
                Files.deleteIfExists(target);
            } catch (Exception ignored) {
                //Leave it; the error below is what matters.
            }
            throw e;
        }
        log.info("Copied {} trajectories{} to {}", trajectories, experimentId == null ? "" : " of " + experimentId, target);
        return trajectories;
    }

    /**
     * Copy the columns the target table stores (generated ones are computed again) from the source table.
     *
     * @return how many rows were copied.
     */
    private static int copyTable(Connection source, Connection target, String table, String filter, String experimentId) throws SQLException {
        List<String> columns = storedColumns(target, table);
        String select = "SELECT %s FROM %s%s".formatted(String.join(", ", columns), table, filter == null ? "" : " WHERE " + filter);
        String insert = "INSERT INTO %s(%s) VALUES (%s)".formatted(table, String.join(", ", columns),
                String.join(", ", columns.stream().map(c -> "?").toList()));
        int rows = 0;
        try (PreparedStatement read = source.prepareStatement(select);
             PreparedStatement write = target.prepareStatement(insert)) {
            if (filter != null) {
                read.setString(1, experimentId);
            }
            read.setFetchSize(500);
            try (ResultSet result = read.executeQuery()) {
                while (result.next()) {
                    for (int c = 1; c <= columns.size(); c++) {
                        Object value = result.getObject(c);
                        if (value == null) {
                            write.setNull(c, Types.NULL);
                        } else {
                            write.setObject(c, value);
                        }
                    }
                    write.addBatch();
                    if (++rows % 500 == 0) {
                        write.executeBatch();
                    }
                }
            }
            write.executeBatch();
        }
        return rows;
    }

    /**
     * @return the target table's columns, its integer id included, its generated ones (which table_info omits) not.
     */
    private static List<String> storedColumns(Connection target, String table) throws SQLException {
        List<String> columns = new ArrayList<>();
        try (PreparedStatement info = target.prepareStatement("SELECT name FROM pragma_table_info(?)")) {
            info.setString(1, table);
            try (ResultSet rows = info.executeQuery()) {
                while (rows.next()) {
                    columns.add(rows.getString(1));
                }
            }
        }
        return columns;
    }
}
