#!/usr/bin/env python3
# 在 ops-admin 7 个 chunk 中为 JDK 版本下拉追加 JDK21，并原地备份。
import glob
import os
import re
import sys

JS_DIR = "/opt/front/ops-admin/js"
PATTERN = re.compile(
    r'(?P<pre>,)(?P<fn>[A-Za-z_$][A-Za-z0-9_$]*)'
    r'\("el-option",\{attrs:\{label:"JDK18",value:"JDK18"\}\}\)'
)

total = 0
changed_files = []
for path in sorted(glob.glob(os.path.join(JS_DIR, "*.js"))):
    with open(path, "r", encoding="utf-8", errors="surrogateescape") as fh:
        text = fh.read()
    if 'label:"JDK18"' not in text:
        continue
    if 'label:"JDK21"' in text:
        print("skip(already patched):", os.path.basename(path))
        continue
    count = 0

    def repl(match):
        global count
        count += 1
        fn = match.group("fn")
        return match.group("pre") + fn + '("el-option",{attrs:{label:"JDK18",value:"JDK18"}})' \
            + "," + fn + '("el-option",{attrs:{label:"JDK21",value:"JDK21"}})'

    new_text = PATTERN.sub(repl, text)
    if count == 0:
        print("no match:", os.path.basename(path))
        continue
    backup = path + ".bak-jdk21"
    if not os.path.exists(backup):
        with open(backup, "w", encoding="utf-8", errors="surrogateescape") as fh:
            fh.write(text)
    with open(path, "w", encoding="utf-8", errors="surrogateescape") as fh:
        fh.write(new_text)
    total += count
    changed_files.append((os.path.basename(path), count))
    print("patched:", os.path.basename(path), "options:", count)

print("files:", len(changed_files), "options:", total)
sys.exit(0 if total > 0 else 2)
