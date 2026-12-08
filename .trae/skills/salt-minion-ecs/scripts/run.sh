#!/bin/bash
set -euo pipefail

scripts=$(cd -- "$(dirname -- "$0")" && pwd -P)
COPYFILE_DISABLE=1 tar -C "$scripts" -cf - atlas_salt.py salt_host.py artifacts.json |
    docker --context lenovo exec -i envscope-local python3 -c '
import sys, tarfile
expected = {"atlas_salt.py", "salt_host.py", "artifacts.json"}
with tarfile.open(fileobj=sys.stdin.buffer, mode="r|") as archive:
    bundle = {entry.name: archive.extractfile(entry).read().decode("utf-8")
              for entry in archive if entry.isfile() and entry.name in expected}
if bundle.keys() != expected:
    sys.exit("Salt skill bundle is incomplete")
sys.argv[0] = "salt-minion-ecs"
exec(compile(bundle["atlas_salt.py"], "atlas_salt.py", "exec"),
     {"__name__": "__main__", "BUNDLE": bundle})
' "$@"
