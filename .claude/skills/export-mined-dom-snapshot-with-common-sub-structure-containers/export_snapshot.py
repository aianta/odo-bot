"""Export a mined DOMSnapshot, its nodeLinks graph, and its common sub-structure containers and sub-structures.

Writes to <out-dir>:
  <id>.html                 the snapshot as stored in dom_snapshots.snapshot
  <id>-node-links.json      OdoBot's nodeLinks graph (TagAndAttributeStrategy.toNodeLinks, via ExportNodeLinks.java)
  <id>-containers.json      [{clusterId, xpath, nodeId, html}]
  <id>-sub-structures.json  [{clusterId, xpath, originalXpath, nodeId, containerNodeId, html}]

Every nodeId refers to an "id" in <id>-node-links.json. The script fails rather than writing
files whose ids do not line up with the graph.

The rows are read from OdoBot's store: db/odobot.db, or Postgres when storage.backend in config/main.yaml is postgres
(needs psycopg: pip install "psycopg[binary]"). --db <file> always reads that SQLite file.

Usage:
  python export_snapshot.py <snapshot-id> <out-dir> [--odobot <odo-bot root>] [--db <path>] [--clustering <id>]
"""
import argparse
import glob
import json
import os
import pathlib
import re
import sqlite3
import subprocess
import sys
import tempfile

HERE = pathlib.Path(__file__).resolve().parent

# Jars the compiled OdoBot classes need for toNodeLinks(), found in the Gradle cache.
GRADLE_DEPS = [
    ("io.vertx", "vertx-core"),
    ("com.fasterxml.jackson.core", "jackson-core"),
    ("org.slf4j", "slf4j-api"),
    ("io.netty", "netty-common"),
    ("io.netty", "netty-buffer"),
    ("io.netty", "netty-transport"),
    ("io.netty", "netty-handler"),
    ("io.netty", "netty-codec"),
    ("io.netty", "netty-resolver"),
]


def version_key(v):
    return [int(p) if p.isdigit() else p for p in v.replace("-", ".").split(".")]


def find_jar(group, artifact):
    cache = pathlib.Path.home() / ".gradle/caches/modules-2/files-2.1" / group / artifact
    versions = sorted((d.name for d in cache.glob("*") if d.is_dir()), key=version_key) if cache.exists() else []
    for v in reversed(versions):
        jars = [j for j in glob.glob(str(cache / v / "*" / f"{artifact}-{v}.jar"))]
        if jars:
            return jars[0]
    return None


def classpath(odobot):
    classes = odobot / "build/classes/java/main"
    if not (classes / "ca/ualberta/odobot/modelconstruction/impl/TagAndAttributeStrategy.class").exists():
        sys.exit(f"No compiled OdoBot classes under {classes}; run gradlew compileJava in {odobot} first.")
    entries = [str(classes)] + glob.glob(str(odobot / "libs/jsoup-*.jar"))
    for group, artifact in GRADLE_DEPS:
        jar = find_jar(group, artifact)
        if jar is None:
            sys.exit(f"{group}:{artifact} not found in the Gradle cache; build OdoBot once with gradlew.")
        entries.append(jar)
    return os.pathsep.join(entries)


def storage_config(odobot):
    """The storage block of config/main.yaml as {key: value} and {postgres: {key: value}}, read without a YAML library."""
    path = odobot / "config/main.yaml"
    config, section = {}, None
    if not path.exists():
        return config
    in_storage = False
    for line in path.read_text(encoding="utf-8").splitlines():
        text = line.split("#", 1)[0].rstrip()
        if not text.strip():
            continue
        indent = len(line) - len(line.lstrip())
        if indent == 0:
            in_storage = text.strip() == "storage:"
            continue
        if not in_storage:
            continue
        m = re.match(r"^\s*([A-Za-z_]+):\s*(.*)$", text)
        if not m:
            continue
        key, value = m.group(1), m.group(2).strip().strip("\"'")
        if indent <= 2:
            section = key if value == "" else None
            if value != "":
                config[key] = value
            else:
                config.setdefault(key, {})
        elif section:
            config[section][key] = value
    return config


class Store:
    """Read-only queries against the odobot store, SQLite or Postgres, with sqlite3-style ? placeholders."""

    def __init__(self, odobot, db_arg):
        cfg = storage_config(odobot)
        if db_arg is None and cfg.get("backend", "sqlite").lower() == "postgres":
            try:
                import psycopg
            except ImportError:
                sys.exit('storage.backend is postgres: install psycopg first (pip install "psycopg[binary]"), or pass --db <sqlite file>.')
            pg = cfg.get("postgres", {})
            host = os.environ.get("ODOBOT_PG_HOST") or pg.get("host", "localhost")
            if host == "odobot-postgres":
                host = "localhost"  # the container's name on odobot-net; from the host it is published on localhost
            self.where = f"postgres://{host}:{pg.get('port', '5432')}/{pg.get('database')}"
            self.con = psycopg.connect(host=host, port=int(pg.get("port", 5432)), dbname=pg.get("database"),
                                       user=pg.get("user"), password=os.environ.get("ODOBOT_PG_PASSWORD") or pg.get("password"))
            self.con.read_only = True
            self.placeholder = "%s"
        else:
            db = pathlib.Path(db_arg).resolve() if db_arg else odobot / "db/odobot.db"
            self.where = str(db)
            self.con = sqlite3.connect(db.as_uri() + "?mode=ro", uri=True)
            self.placeholder = "?"

    def all(self, sql, params=()):
        return self.con.execute(sql.replace("?", self.placeholder), params).fetchall()

    def one(self, sql, params=()):
        rows = self.all(sql, params)
        return rows[0] if rows else None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("snapshot_id")
    ap.add_argument("out_dir")
    ap.add_argument("--odobot", default=None, help="odo-bot repo root (default: found from this file's location)")
    ap.add_argument("--db", default=None, help="SQLite db to read (default: the store in config/main.yaml, db/odobot.db or Postgres)")
    ap.add_argument("--clustering", default=None, help="clustering_id (default: the only/first one that mined the snapshot)")
    args = ap.parse_args()

    odobot = pathlib.Path(args.odobot).resolve() if args.odobot else HERE.parents[2]
    store = Store(odobot, args.db)
    out = pathlib.Path(args.out_dir)
    out.mkdir(parents=True, exist_ok=True)
    sid = args.snapshot_id

    row = store.one("SELECT snapshot FROM dom_snapshots WHERE id = ?", (sid,))
    if row is None:
        sys.exit(f"Snapshot {sid} is not in dom_snapshots of {store.where}.")
    html = row[0]

    clusterings = [r[0] for r in store.all(
        "SELECT DISTINCT clustering_id FROM common_substructure_containers WHERE snapshot_id = ?", (sid,))]
    if not clusterings:
        sys.exit(f"Snapshot {sid} has no common_substructure_containers rows (it was not mined).")
    clustering = args.clustering or clusterings[0]
    if len(clusterings) > 1 and not args.clustering:
        print(f"warning: snapshot mined by {len(clusterings)} clusterings, using {clustering}; pass --clustering to choose")

    containers = store.all(
        "SELECT cluster_id, robust_xpath, html FROM common_substructure_containers "
        "WHERE clustering_id = ? AND snapshot_id = ? ORDER BY CAST(cluster_id AS INTEGER)", (clustering, sid))
    subs = store.all(
        "SELECT cluster_id, node_id, robust_xpath, original_xpath, html FROM common_substructures "
        "WHERE clustering_id = ? AND snapshot_id = ? ORDER BY CAST(node_id AS INTEGER)", (clustering, sid))

    # 1. Snapshot HTML, byte for byte as stored.
    html_path = out / f"{sid}.html"
    html_path.write_text(html, encoding="utf-8", newline="")

    # 2. nodeLinks via OdoBot's own code.
    links_path = out / f"{sid}-node-links.json"
    subprocess.run(["java", "-cp", classpath(odobot), str(HERE / "ExportNodeLinks.java"), str(html_path), str(links_path)],
                   check=True, stderr=subprocess.DEVNULL)
    graph = json.loads(links_path.read_text(encoding="utf-8"))
    nodes = {n["id"]: n for n in graph["nodes"]}
    parent = {l["target"]: l["source"] for l in graph["links"]}
    by_xpath = {}
    for n in graph["nodes"]:
        if "robustXpath" in n:
            by_xpath.setdefault(n["robustXpath"], []).append(n["id"])

    errors = []

    # 3. Containers: located by their xpath (computeXpathNoRoot on the same cleaned and pruned DOM).
    container_out, container_node = [], {}
    for cluster_id, xpath, chtml in containers:
        ids = by_xpath.get(xpath, [])
        if len(ids) != 1:
            errors.append(f"container cluster {cluster_id}: xpath {xpath} matches {len(ids)} nodes")
            continue
        container_node[cluster_id] = ids[0]
        container_out.append({"clusterId": cluster_id, "xpath": xpath, "nodeId": ids[0], "html": chtml})

    # 4. Sub-structures: node_id is the nodeLinks id from mining; check it against xpath, oxp and parent.
    sub_out = []
    for cluster_id, node_id, xpath, oxp, shtml in subs:
        n = nodes.get(node_id)
        if n is None or n.get("robustXpath") != xpath or (oxp and n.get("oxp") != oxp):
            errors.append(f"sub-structure node {node_id} (cluster {cluster_id}): graph node does not match xpath {xpath} / oxp {oxp}")
            continue
        cnode = container_node.get(cluster_id)
        if cnode is None or parent.get(node_id) != cnode:
            errors.append(f"sub-structure node {node_id} (cluster {cluster_id}): parent {parent.get(node_id)} is not container node {cnode}")
            continue
        sub_out.append({"clusterId": cluster_id, "xpath": xpath, "originalXpath": oxp, "nodeId": node_id,
                        "containerNodeId": cnode, "html": shtml})

    if errors:
        print("\n".join(errors[:50]))
        sys.exit(f"{len(errors)} rows did not line up with the nodeLinks graph; container/sub-structure files not written.")

    (out / f"{sid}-containers.json").write_text(json.dumps(container_out, indent=2), encoding="utf-8")
    (out / f"{sid}-sub-structures.json").write_text(json.dumps(sub_out, indent=2), encoding="utf-8")
    print(f"clustering={clustering} nodes={len(nodes)} containers={len(container_out)} sub-structures={len(sub_out)} -> {out}")


if __name__ == "__main__":
    main()
