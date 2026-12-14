#!/usr/bin/env python3
"""Replace the proxy_pass host:port inside a given nginx location block.

Example:
    python3 nginx_replace_proxy_pass.py \
        --conf /etc/nginx/conf.d/vpcfcrm.folidaymall.com.conf \
        --location /fyh_survey/ \
        --new-host 10.179.5.147 --new-port 8091

Dry-run by default: prints the planned changes without touching the file.
Pass --apply to write the file (a timestamped .bak backup is kept first).

Only direct `proxy_pass http://host[:port][/uri]` directives are rewritten.
Upstream-name references (proxy_pass http://some_upstream/) and variable
hosts (proxy_pass http://$backend) are reported as unsupported on purpose,
so the script never silently rewrites the wrong thing.
"""
import argparse
import re
import shutil
import sys
import time
from pathlib import Path

LOCATION_RE = re.compile(r"^\s*location\s+(?:(=|~\*|~|\^~)\s+)?(?P<path>\S+)\s*\{")
PROXY_PASS_RE = re.compile(
    r"^(\s*proxy_pass\s+)(?P<scheme>https?://)(?P<host>[^/\s;]+)(?P<rest>.*)$"
)
UPSTREAM_RE = re.compile(r"^\s*upstream\s+(?P<name>\S+)\s*\{")


class ReplaceError(Exception):
    pass


def strip_comment(line):
    idx = line.find("#")
    return line if idx == -1 else line[:idx]


def find_locations(lines):
    """Return (start, end_exclusive, path, modifier) spans for location blocks."""
    results = []
    depth = 0
    open_loc = None
    for i, raw in enumerate(lines):
        code = strip_comment(raw)
        if open_loc is None:
            m = LOCATION_RE.match(code)
            if m:
                open_loc = {
                    "start": i,
                    "depth": depth,
                    "path": m.group("path"),
                    "mod": m.group(1) or "",
                }
        depth += code.count("{") - code.count("}")
        if open_loc is not None and depth <= open_loc["depth"]:
            results.append((open_loc["start"], i + 1, open_loc["path"], open_loc["mod"]))
            open_loc = None
    if open_loc is not None:
        raise ReplaceError(
            f"location {open_loc['path']} (line {open_loc['start'] + 1}) 花括号不配对，配置文件可能不完整"
        )
    return results


def upstream_names(lines):
    return {m.group("name") for line in lines if (m := UPSTREAM_RE.match(strip_comment(line)))}


def split_hostport(hostport):
    host, sep, port = hostport.rpartition(":")
    if sep and port.isdigit():
        return host, port
    return hostport, ""


def plan_changes(lines, spans, new_host, new_port, expect_host, expect_port):
    """Return a list of (line_index, old_line, new_line) for proxy_pass edits."""
    names = upstream_names(lines)
    changes = []
    for start, end, loc_path, _mod in spans:
        for i in range(start, end):
            raw = lines[i]
            m = PROXY_PASS_RE.match(strip_comment(raw))
            if not m:
                continue
            hostport = m.group("host")
            if "$" in hostport:
                raise ReplaceError(f"第 {i + 1} 行 proxy_pass 使用变量 ({hostport})，不支持自动替换，请手工处理")
            host, port = split_hostport(hostport)
            if ":" not in host and "." not in host and host in names:
                raise ReplaceError(
                    f"第 {i + 1} 行 proxy_pass 指向上游 upstream '{host}'，"
                    "请修改 upstream 块中的 server 指令，本脚本不直接改 upstream"
                )
            if expect_host is not None and host != expect_host:
                raise ReplaceError(f"第 {i + 1} 行当前 host 为 {host}，与 --expect-host {expect_host} 不符，已中止")
            if expect_port is not None and port != expect_port:
                raise ReplaceError(f"第 {i + 1} 行当前端口为 {port or '(无)'}，与 --expect-port {expect_port} 不符，已中止")
            new_hostport = new_host + f":{new_port}" if new_port else new_host + (f":{port}" if port else "")
            new_line = raw[: m.start("host")] + new_hostport + raw[m.end("host"):]
            changes.append((i, raw, new_line))
    return changes


def main(argv=None):
    parser = argparse.ArgumentParser(description="替换 nginx location 块中 proxy_pass 的 host:port")
    parser.add_argument("--conf", required=True, help="nginx 配置文件路径")
    parser.add_argument("--location", required=True, help="location 路径，例如 /fyh_survey/")
    parser.add_argument("--new-host", required=True, help="新的后端 IP 或主机名")
    parser.add_argument("--new-port", default=None, help="新的端口；省略时保留原端口")
    parser.add_argument("--expect-host", default=None, help="安全校验：仅当当前 host 等于该值时才替换")
    parser.add_argument("--expect-port", default=None, help="安全校验：仅当当前端口等于该值时才替换")
    parser.add_argument("--apply", action="store_true", help="实际写盘；默认 dry-run 只打印计划")
    args = parser.parse_args(argv)

    path = Path(args.conf)
    try:
        text = path.read_text(encoding="utf-8")
    except OSError as exc:
        print(f"读取失败: {exc}", file=sys.stderr)
        return 2

    lines = text.splitlines()
    try:
        blocks = find_locations(lines)
        matched = [b for b in blocks if b[2] == args.location]
        if not matched:
            available = "\n  ".join(f"line {s + 1}: {m}{' ' if m else ''}{p}" for s, e, p, m in blocks)
            raise ReplaceError(
                f"未找到 location {args.location}。文件中的 location 有:\n  {available or '(无)'}"
            )
        changes = plan_changes(lines, matched, args.new_host, args.new_port, args.expect_host, args.expect_port)
    except ReplaceError as exc:
        print(f"错误: {exc}", file=sys.stderr)
        return 1

    if not changes:
        print(f"location {args.location} 中没有找到 proxy_pass 指令，无需变更")
        return 1

    for i, old, new in changes:
        print(f"line {i + 1}:")
        print(f"  - {old.strip()}")
        print(f"  + {new.strip()}")

    if not args.apply:
        print("\ndry-run 完成，未修改文件。确认无误后追加 --apply 执行。")
        return 0

    backup = path.with_name(f"{path.name}.bak.{time.strftime('%Y%m%d%H%M%S')}")
    shutil.copy2(path, backup)
    for i, _old, new in changes:
        lines[i] = new
    path.write_text("\n".join(lines) + ("\n" if text.endswith("\n") else ""), encoding="utf-8")
    print(f"\n已写入 {path}（备份: {backup}）")
    print("请执行 nginx -t 校验通过后再 reload。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
