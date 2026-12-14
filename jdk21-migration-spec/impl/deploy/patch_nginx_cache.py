#!/usr/bin/env python3
# 为 41 平台前端静态资源追加 no-cache 头，避免 7 个 chunk 被浏览器长期缓存。
import os
import shutil

CONF = "/etc/nginx/conf.d/devops41.conf"
SNIPPET = '''    location ~* \\.(js|css)$ {
        add_header Cache-Control "no-cache, must-revalidate";
    }
'''
text = open(CONF, encoding="utf-8").read()
if "no-cache, must-revalidate" in text:
    print("skip: already patched")
    raise SystemExit(0)
anchor = "    index  index.html index.htm;"
if anchor not in text:
    raise SystemExit("anchor not found: " + anchor)
shutil.copyfile(CONF, CONF + ".bak-jdk21")
text = text.replace(anchor, anchor + "\n\n" + SNIPPET, 1)
open(CONF, "w", encoding="utf-8").write(text)
print("patched:", CONF)
