#!/usr/bin/env python3
"""Check Nginx and Kong forwarding to a target host from Env-Scope runtime data.

Run inside the envscope-local container (read-only):

    docker --context lenovo exec -i envscope-local \
      python3 - 10.58.6.2 --ports 3000,3001 <<'PY'
    ...script...
    PY

Or pipe the file:

    docker --context lenovo exec -i envscope-local python3 - 10.58.6.2 \
      < .trae/skills/nginx-kong-route-check/scripts/check_routes.py

Outputs JSON to stdout. Never writes to /data.
"""

import argparse
import glob
import json
import os
import re
import sys

DATA_ROOT = os.environ.get("ENVSCOPE_DATA", "/data")


def load_json(path):
    with open(path, encoding="utf-8", errors="replace") as fh:
        return json.load(fh)


def active_version(data_root):
    current = os.path.join(data_root, "current.json")
    if os.path.exists(current):
        return load_json(current)["id"]
    versions = sorted(
        d for d in os.listdir(os.path.join(data_root, "versions"))
        if os.path.isdir(os.path.join(data_root, "versions", d))
    )
    return versions[-1]


def host_records(version_dir, target_ip):
    path = os.path.join(version_dir, "jumpserver-snapshot.json")
    snapshot = load_json(path)
    records = []
    for asset in snapshot.get("assets", []):
        if asset.get("ip") != target_ip:
            continue
        inspection = asset.get("inspection") or {}
        ports = {}
        for entry in inspection.get("appPorts") or []:
            port = entry.get("port")
            if port is None:
                continue
            item = ports.setdefault(
                int(port),
                {
                    "app": entry.get("app"),
                    "kind": entry.get("kind"),
                    "addresses": entry.get("addresses") or [],
                    "pids": entry.get("pids") or [],
                    "candidatePids": entry.get("candidatePids") or [],
                },
            )
            if entry.get("app") and entry.get("app") not in str(item["app"]):
                item["app"] = "{} / {}".format(item["app"], entry["app"])
        node_related_processes = []
        for proc in inspection.get("processes") or []:
            command = proc.get("command") or ""
            name = proc.get("name") or ""
            if not (name.lower().startswith("node") or "node_services" in command):
                continue
            node_related_processes.append(
                {
                    "pid": proc.get("pid"),
                    "user": proc.get("user"),
                    "name": name,
                    "command": command,
                    "startedAt": proc.get("startedAt"),
                    "elapsedSeconds": proc.get("elapsedSeconds"),
                    "elapsedDays": round((proc.get("elapsedSeconds") or 0) / 86400, 1),
                    "ports": proc.get("ports") or [],
                }
            )
        records.append(
            {
                "assetId": asset.get("id"),
                "ip": asset.get("ip"),
                "hostname": asset.get("hostname"),
                "os": asset.get("os"),
                "platform": asset.get("platform"),
                "checkedAt": inspection.get("checkedAt"),
                "loginStatus": inspection.get("loginStatus"),
                "processStatus": inspection.get("processStatus"),
                "portStatus": inspection.get("portStatus"),
                "nginxStatus": inspection.get("nginxStatus"),
                "configurationCount": inspection.get("configurationCount"),
                "appPorts": {str(p): v for p, v in sorted(ports.items())},
                "nodeRelatedProcesses": node_related_processes,
            }
        )
    return snapshot, records


def nginx_normalized(version_dir, target_ip):
    snapshot = load_json(os.path.join(version_dir, "jumpserver-snapshot.json"))
    rows = []
    for asset in snapshot.get("assets", []):
        inspection = asset.get("inspection") or {}
        for route in inspection.get("nginxRoutes") or []:
            backends = [
                {"host": b.get("host"), "port": b.get("port")}
                for b in route.get("backends") or []
                if b.get("host") == target_ip
            ]
            if not backends:
                continue
            rows.append(
                {
                    "nginxAssetId": asset.get("id"),
                    "nginxIp": asset.get("ip"),
                    "nginxHostname": asset.get("hostname"),
                    "domains": route.get("domains") or [],
                    "uri": route.get("uri"),
                    "listen": route.get("listen") or [],
                    "directive": route.get("directive"),
                    "target": route.get("target"),
                    "upstream": route.get("upstream"),
                    "backends": backends,
                    "context": route.get("context"),
                }
            )
    return rows


UPSTREAM_RE = re.compile(r"upstream\s+([^\s{]+)\s*\{([^}]*)\}", re.S)
SERVER_RE = re.compile(r"^\s*server\s+([^;]+);", re.M)


def nginx_raw(version_dir, target_ip, asset_index):
    results = []
    pattern = re.compile(re.escape(target_ip) + r":(\d+)")
    for path in glob.glob(os.path.join(version_dir, "nginx-configs", "*.json")):
        try:
            archive = load_json(path)
        except (OSError, ValueError):
            continue
        files = archive.get("files") or []
        if not any(target_ip in (f.get("content") or "") for f in files):
            continue
        asset_id = archive.get("assetId")
        host = asset_index.get(asset_id) or {}
        upstreams = []
        direct_refs = set()
        paths = []
        for cfg in files:
            content = cfg.get("content") or ""
            if target_ip not in content:
                continue
            paths.append(cfg.get("path"))
            for match in pattern.finditer(content):
                direct_refs.add(int(match.group(1)))
            for match in UPSTREAM_RE.finditer(content):
                body = match.group(2)
                if target_ip not in body:
                    continue
                servers = [s.strip() for s in SERVER_RE.findall(body)]
                upstreams.append(
                    {
                        "path": cfg.get("path"),
                        "name": match.group(1),
                        "servers": servers,
                        "targetServers": [s for s in servers if target_ip in s],
                    }
                )
        results.append(
            {
                "assetId": asset_id,
                "nginxIp": host.get("ip"),
                "nginxHostname": host.get("hostname"),
                "paths": sorted(set(p for p in paths if p)),
                "directPortRefs": sorted(direct_refs),
                "upstreams": upstreams,
            }
        )
    return results


def normalize_kong_targets(targets_doc):
    """Handle both nested upstream groups and flat target lists."""
    records = []
    items = targets_doc if isinstance(targets_doc, list) else [targets_doc]
    for item in items:
        if not isinstance(item, dict):
            continue
        if isinstance(item.get("targets"), list):
            for target in item["targets"]:
                records.append(
                    {
                        "target": target.get("target"),
                        "weight": target.get("weight"),
                        "upstreamId": item.get("upstreamId") or (target.get("upstream") or {}).get("id"),
                        "upstreamName": item.get("upstreamName"),
                    }
                )
        elif item.get("target"):
            records.append(
                {
                    "target": item.get("target"),
                    "weight": item.get("weight"),
                    "upstreamId": (item.get("upstream") or {}).get("id"),
                    "upstreamName": item.get("upstreamName"),
                }
            )
    return records


def kong_check(kong_root, target_ip):
    clusters = []
    for cluster_dir in sorted(glob.glob(os.path.join(kong_root, "*"))):
        if not os.path.isdir(cluster_dir):
            continue
        manifest_path = os.path.join(cluster_dir, "manifest.json")
        if not os.path.exists(manifest_path):
            continue
        manifest = load_json(manifest_path)
        targets = normalize_kong_targets(
            load_json(os.path.join(cluster_dir, "targets.json"))
        )
        upstreams = {u.get("id"): u for u in load_json(os.path.join(cluster_dir, "upstreams.json"))}
        services = load_json(os.path.join(cluster_dir, "services.json"))
        routes = load_json(os.path.join(cluster_dir, "routes.json"))
        matches = []
        for record in targets:
            if not str(record.get("target") or "").startswith(target_ip + ":"):
                continue
            upstream_name = record.get("upstreamName") or (
                upstreams.get(record.get("upstreamId")) or {}
            ).get("name")
            related_services = [
                {
                    "id": s.get("id"),
                    "name": s.get("name"),
                    "host": s.get("host"),
                    "port": s.get("port"),
                    "path": s.get("path"),
                    "protocol": s.get("protocol"),
                }
                for s in services
                if s.get("host") in (upstream_name, record.get("upstreamId"))
            ]
            related_routes = []
            for service in related_services:
                for route in routes:
                    if (route.get("service") or {}).get("id") != service["id"]:
                        continue
                    related_routes.append(
                        {
                            "name": route.get("name"),
                            "paths": route.get("paths"),
                            "hosts": route.get("hosts"),
                            "methods": route.get("methods"),
                        }
                    )
            matches.append(
                {
                    "target": record.get("target"),
                    "weight": record.get("weight"),
                    "upstreamName": upstream_name,
                    "services": related_services,
                    "routes": related_routes,
                }
            )
        clusters.append(
            {
                "cluster": os.path.basename(cluster_dir),
                "ip": manifest.get("ip"),
                "nodeId": manifest.get("nodeId"),
                "snapshotVersion": manifest.get("snapshotVersion"),
                "finishedAt": manifest.get("finishedAt"),
                "counts": manifest.get("collections"),
                "matches": matches,
            }
        )
    return clusters


def secondpass_summary(data_root, version_id, asset_ids, target_ip):
    pattern = os.path.join(
        data_root, "checks", "secondpass-app-*-{}-r*".format(version_id)
    )
    dirs = sorted(glob.glob(pattern))
    if not dirs:
        return None
    base = dirs[-1]
    result = {"dir": os.path.basename(base), "host": None, "processes": []}
    for asset_id in asset_ids:
        host_path = os.path.join(base, "{}-host.json".format(asset_id))
        if os.path.exists(host_path):
            result["host"] = load_json(host_path)
        for path in sorted(glob.glob(os.path.join(base, "{}*.json".format(asset_id)))):
            if path.endswith("-host.json"):
                continue
            record = load_json(path)
            if record.get("ip") != target_ip:
                continue
            result["processes"].append(
                {
                    "pid": record.get("pid"),
                    "type": record.get("type"),
                    "name": record.get("name"),
                    "startedAt": record.get("startedAt"),
                    "businessClass": record.get("businessClass"),
                    "appName": (record.get("app") or {}).get("appName"),
                    "observedAt": record.get("observedAt"),
                }
            )
    return result


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("ip", help="target host IP")
    parser.add_argument("--ports", help="comma separated ports to focus on")
    parser.add_argument("--version", help="snapshot version id (default: current)")
    parser.add_argument("--data-root", default=DATA_ROOT)
    args = parser.parse_args()

    version_id = args.version or active_version(args.data_root)
    version_dir = os.path.join(args.data_root, "versions", version_id)
    if not os.path.isdir(version_dir):
        sys.exit("snapshot version not found: {}".format(version_dir))

    snapshot, hosts = host_records(version_dir, args.ip)
    asset_index = {asset.get("id"): asset for asset in snapshot.get("assets", [])}
    normalized = nginx_normalized(version_dir, args.ip)
    raw = nginx_raw(version_dir, args.ip, asset_index)
    kong_root = os.path.join(args.data_root, "download_config", "Kong")
    kong = kong_check(kong_root, args.ip) if os.path.isdir(kong_root) else []
    secondpass = secondpass_summary(
        args.data_root, version_id, [h["assetId"] for h in hosts], args.ip
    )

    listening = {}
    for host in hosts:
        for port, info in host["appPorts"].items():
            listening.setdefault(int(port), []).append(
                {
                    "assetId": host["assetId"],
                    "addresses": info["addresses"],
                    "pids": info["pids"],
                    "app": info["app"],
                }
            )

    focus_ports = sorted(
        {int(p) for p in args.ports.split(",") if p.strip()}
    ) if args.ports else sorted(listening)

    nginx_ports = sorted(
        {int(b["port"]) for row in normalized for b in row["backends"] if b.get("port")}
    )
    raw_ports = sorted({p for row in raw for p in row["directPortRefs"]})
    kong_ports = sorted(
        {
            int(m["target"].rsplit(":", 1)[1])
            for cluster in kong
            for m in cluster["matches"]
            if ":" in str(m.get("target"))
        }
    )

    coverage = []
    for port in focus_ports:
        coverage.append(
            {
                "port": port,
                "host_listening": port in listening,
                "nginx_normalized": port in nginx_ports,
                "nginx_raw": port in raw_ports,
                "kong": port in kong_ports,
            }
        )

    result = {
        "target": args.ip,
        "snapshotVersion": version_id,
        "collectedAt": snapshot.get("collectedAt"),
        "hosts": hosts,
        "listening": {str(p): v for p, v in sorted(listening.items())},
        "coverage": coverage,
        "nginx": {"normalized": normalized, "raw": raw},
        "kong": kong,
        "secondpass": secondpass,
        "warnings": [],
    }
    if not hosts:
        result["warnings"].append("target IP not found in JumpServer assets of this snapshot")
    if not normalized and not raw:
        result["warnings"].append(
            "no Nginx reference found by literal IP; hostname-based upstreams are not resolved"
        )
    if not kong:
        result["warnings"].append("no Kong config export found under /data/download_config/Kong")
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
