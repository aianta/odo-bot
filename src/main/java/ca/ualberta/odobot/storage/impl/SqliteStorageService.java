package ca.ualberta.odobot.storage.impl;

import ca.ualberta.odobot.storage.StorageConfig;
import io.vertx.core.Vertx;

/**
 * The odobot store in a SQLite file, {@code storage.sqlite.odobotDb} in main.yaml.
 */
public class SqliteStorageService extends AbstractJdbcStorageService {

    public SqliteStorageService(Vertx vertx, StorageConfig config) {
        super(vertx, config);
    }

    /**
     * Computes the dxpath prefix and dynamic tag from the last '/' of {@code original_xpath} with rtrim, replace and
     * instr, SQLite having no "last index of".
     *
     * <p>See https://stackoverflow.com/questions/21388820/how-to-get-the-last-index-of-a-substring-in-sqlite, and the
     * notes in thoughts 2026/March 18 - Annotation System based on common-substructures.</p>
     */
    @Override
    protected String commonSubstructuresDdl() {
        return """
                CREATE TABLE IF NOT EXISTS common_substructures(
                    clustering_id text,
                    snapshot_id text,
                    cluster_id text,
                    node_id text,
                    robust_xpath text,
                    html text,
                    original_xpath text,
                    dxpath_dynamic_tag TEXT GENERATED ALWAYS AS (
                        substr(

                        replace(
                            original_xpath, rtrim(
                                original_xpath, replace(
                                    original_xpath, '/',''
                                    )
                                ),
                                ''
                                )
                            , 1,

                            case
                            when instr(		replace(
                            original_xpath, rtrim(
                                original_xpath, replace(
                                    original_xpath, '/',''
                                    )
                                ),
                                ''
                                )
                            , '[') = 0 then length(
                                    replace(
                            original_xpath, rtrim(
                                original_xpath, replace(
                                    original_xpath, '/',''
                                    )
                                ),
                                ''
                                )
                            ) else instr(		replace(
                            original_xpath, rtrim(
                                original_xpath, replace(
                                    original_xpath, '/',''
                                    )
                                ),
                                ''
                                )
                            , '[')-1
                            END

                        )) VIRTUAL,
                	dxpath_prefix TEXT GENERATED ALWAYS AS (
                		substr(
                			rtrim(
                				original_xpath, replace(original_xpath, '/','')
                			), 1, length(
                				rtrim(
                					original_xpath, replace(original_xpath, '/','')
                				)
                			) - 1)
                	) VIRTUAL,
                    primary key(clustering_id, snapshot_id, node_id)
                )
                """;
    }

    /**
     * Appends with SQLite's JSON functions, see
     * https://stackoverflow.com/questions/49451777/sqlite-append-a-new-element-to-an-existing-array.
     */
    @Override
    protected String upsertDataEntrySql() {
        return """
                INSERT INTO data_entries(xpath, input_element, html_context, entered_data, radio_group) VALUES (?,?,?,?,?)
                ON CONFLICT(xpath) DO UPDATE SET entered_data = json_insert(entered_data, '$[#]', ?) WHERE NOT INSTR(entered_data, ?);
                """;
    }

    @Override
    protected boolean isUniqueViolation(Throwable err) {
        return messageContains(err, "UNIQUE constraint failed") || messageContains(err, "SQLITE_CONSTRAINT_UNIQUE");
    }

    @Override
    protected boolean isPrimaryKeyViolation(Throwable err) {
        return messageContains(err, "PRIMARY KEY constraint failed") || messageContains(err, "SQLITE_CONSTRAINT_PRIMARYKEY");
    }

    @Override
    protected boolean isBusy(Throwable err) {
        return messageContains(err, "SQLITE_BUSY");
    }

    /**
     * @return true if the error, or any of its causes, has a message holding the text.
     */
    static boolean messageContains(Throwable err, String text) {
        for (Throwable t = err; t != null; t = t.getCause()) {
            if (t.getMessage() != null && t.getMessage().contains(text)) {
                return true;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }
}
