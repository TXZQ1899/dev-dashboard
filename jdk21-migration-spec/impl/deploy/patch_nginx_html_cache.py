#!/usr/bin/env python3
# 为入口 HTML 增加 no-store，保证 index.html 每次重新校验；js/css 继续由已存在的 no-cache 规则覆盖。
CONF = "/etc/nginx/conf.d/devops41.conf"
text = open(CONF, encoding="utf-8").read()
if "no-store" in text:
    print("skip: already patched")
    raise SystemExit(0)
anchor = '''    location ~* \\.(js|css)$ {
        add_header Cache-Control "no-cache, must-revalidate";
    }
'''
if anchor not in text:
    raise SystemExit("js/css location not found")
addition = anchor + '''
    location = / {
        add_header Cache-Control "no-store";
        root /opt/front/ops-admin;
        index index.html;
    }

    location ~* \\.html?$ {
        add_header Cache-Control "no-store";
    }
'''
open(CONF, "w", encoding="utf-8").write(text.replace(anchor, addition, 1))
print("patched html no-store")
