# Application Atlas：Nginx 转发目标在线修改功能实现计划

## Context

Application Atlas（environment-web）已能采集 Nginx 进程与配置，并在服务器详情页「Nginx 域名 / URI / Upstream」表格中展示每条路由的转发目标。本功能让用户在该表格中搜索到目标路由（如 `/fyh_survey/` → `http://10.179.4.251:8091/`）后，直接在页面把 proxy_pass 的 IP:端口改为新目标（如 `10.179.5.147:8091`），经 JumpServer 在目标服务器上完成替换、`nginx -t` 校验、失败自动回滚、成功后 reload，并留审计记录。

已确认的三个决策：
1. **预览确认制**：先 dry-run 出差异预览，用户确认后才写盘执行
2. **nginx -t 失败自动回滚**：写盘前服务器端备份，校验失败立即还原，不 reload
3. **v1 仅支持直连 IP:端口** 的 proxy_pass（命名 upstream / 变量 / unix socket / 域名后端不支持，按钮置灰说明原因）；容器化 Nginx（独立挂载命名空间）v1 拒绝

## 已核实的架构事实

- `/api/*` 端点由 Python 后端 [service.py](file:///Users/vian/WorkSpace/devops-analysis/environment-web/runtime/service.py) 的 `Handler.do_GET/do_POST`（ThreadingHTTPServer :3000）实现，自带 `allowed_host` + Origin 校验 + 64KB body 限制；**无 Next.js route 文件**
- 远端同步操作既有模式：`Service.container_information()`（service.py L1479）→ `open_terminal(asset, credentials(), read(DATA/'secrets/ip-password-map.json',{}))` → `terminal.run(单行命令)` 逐条执行 → 同步返回
- `Terminal.run` 仅支持单行命令（PTY MAX_CANON 4096 字节）；远端复杂操作用 `python3 -c exec(<snippet>)` 内嵌代码模式（[kong_admin_via_jumpserver.py](file:///Users/vian/WorkSpace/devops-analysis/environment-web/runtime/kong_admin_via_jumpserver.py#L18-L28) 的 `REMOTE_READ` 先例）
- `Terminal` 带 `self.account`（JumpServer 账号 dict）→ 审计 "who"
- 快照路由行**没有 location 字段**；前端用 `findLocationBlock(content, uri)`（[lib/server-processes.ts](file:///Users/vian/WorkSpace/devops-analysis/environment-web/lib/server-processes.ts#L32)）定位，修改时前端把 location 字符串传给后端，后端用 `nginx_replace_proxy_pass.find_locations` 复核
- 配置文件权威清单：`/data/versions/<version>/nginx-configs/<sha256(assetId)>.json` 的 `files[].path`（service.py `nginx_configs()` L1764）
- 复用逻辑：上一轮已写的 [nginx_replace_proxy_pass.py](file:///Users/vian/WorkSpace/devops-analysis/environment-web/runtime/nginx_replace_proxy_pass.py) 的 `find_locations` / `plan_changes`

## 实施步骤

### 1. 新建 `runtime/nginx_route_modify.py`（核心逻辑模块）

纯函数 + 接收 terminal 的执行函数（测试用 FakeTerminal）：

- `validate_target(new_host, new_port) -> (str, int)`：私有 IPv4（`ipaddress.ip_address` + `is_private`，拒绝环回/链路本地）+ 端口 1-65535
- `load_collected_files(data, version, asset_id) -> list[dict]`：读 `versions/<v>/nginx-configs/<sha256(asset_id)>.json`
- `match_route(routes, conf, uri) -> dict`：快照中按 file+uri 唯一匹配，且 `backends` 恰为 1 条 `resolution=='ip'`；否则 ValueError，附不支持原因（hostname/dynamic/unix/多后端/多路由）
- `plan(text, location, new_host, new_port, expect_host, expect_port) -> changes`：复用 `nginx_replace_proxy_pass.find_locations + plan_changes`；强制恰好 1 条变更（多条 proxy_pass 拒绝）；返回 `(line_no, old_line, new_line, sha256(old_line))`
- `read_remote_file(terminal, conf) -> str`：仿 `collect_config_files` 的 marker+base64 单文件版
- `write_remote_lines(terminal, conf, backup, changes)`：远端命令（单行）：
  ```
  python3 -c exec(<REMOTE_WRITE!r>) <conf> <line_no> <b64(old_line)> <b64(new_line)>
  ```
  snippet 校验 `lines[n-1] == b64decode(old)` 后替换，写 `<conf>.tmp.<pid>` + `os.replace` 原子落盘（命令总长 < 4096）
- `nginx_master(terminal, instance) -> dict`：从路由 instance 提取 pid，`/proc/<pid>/` 验证仍是 nginx master 且存活，重建 `-p/-c` 选项（与 `server_inventory.nginx_commands()` 同构）；`nginx_mount_root()` 非空 → raise「容器化 nginx 暂不支持在线修改」
- `test_and_reload(terminal, exe, opts, backup, conf) -> dict`：
  - 备份：`cp -a -- <conf> <conf>.bak.<YYYYmmddHHMMSS>`
  - `/proc/<pid>/exe -t -p ... -c ...` 失败（rc≠0）→ `cp -a -- <backup> <conf>` 还原并校验，返回 `{'error':'nginx -t 失败，已自动还原','testOutput':<截断4KB>}`，不 reload
  - 成功 → `-s reload`；reload 失败仅上报不回滚（配置已合法），提示人工检查

### 2. `runtime/service.py`：新增两个 POST 端点 + Service 方法

do_POST 增加路由（沿用现有 guard 与异常映射 ValueError→400）：

```python
if self.path=='/api/nginx/route-target/preview': ...
elif self.path=='/api/nginx/route-target/apply': ...
```

`Service.nginx_route_target_preview/apply(payload)` 共用流程：
1. 版本取 `read(DATA/'current.json')['id']`（不接受客户端 version，防错位；前端 `configurationVersion` 不一致时报「请重新采集」）
2. 资产解析仿 `application_process_target`（L1453）：uuid 正则 → jumpserver-snapshot.json 唯一匹配
3. conf 校验：绝对路径、`posixpath.normpath==path`、无 `..`、必须在该版本 nginx-configs 清单中、与快照路由 `r['file']` 一致
4. `match_route` 从快照推导 `expect_host/expect_port`（**以快照 backends 为准，不信任客户端**）
5. `open_terminal` → `nginx_master`（pid 失效拒绝，提示重新采集）→ 容器化拒绝
6. preview：读远端文件 → plan → 返回 `{changes:[{line,old,new,oldSha256}], backupPath, uri, conf}`，零副作用
7. apply：1-6 全部重做 + 重读文件，核对客户端回传 `oldSha256` 与当前文件行一致（防 TOCTOU）→ 备份 → 写 → test → 失败还原 / reload → 写审计 → 返回结果
8. 并发防护：`self.nginx_change_locks: dict[asset_id, threading.Lock]`，apply 全程持锁

### 3. 审计日志

apply 结束（无论成败）由 service 方法追加一行 JSON 到 `/data/nginx-change-log.jsonl`（容器卷内，满足持久化规则）：
`{at, assetId, assetIp, account: terminal.account['username'], conf, location, old, new, backup, testRc, testOutput(截断), reloadRc, status}`

### 4. UI：修改 [components/server-inspections.tsx](file:///Users/vian/WorkSpace/devops-analysis/environment-web/components/server-inspections.tsx#L217-L232)

展开行（L222-228 `<tr>` 内）新增 `RouteTargetEditor` 组件：

- 可修改条件：`r.backends.length===1 && r.backends[0].resolution==='ip' && r.file`，且 `expandedFile` 已加载、`findLocationBlock(file.content, r.uri)` 能定位；不满足则按钮置灰 + 原因文案
- 状态机：`form`（新 IP / 新端口两个 Input）→ `preview`（调 preview 接口，展示 `第 N 行 -old / +new` 差异与将创建的备份名）→ 确认 → `apply` → `result`（成功含 reload 结果；失败含 nginx -t 输出与「已自动还原」提示）
- fetch 风格仿 `loadFiles()`（L167-175）；中文文案、`role="alert"/"status"` 与现有一致；行内面板，不引入 Dialog
- UI 固定警示文案：reload 会连带生效该机上其他未发布配置变更；nginx 重启过需先「单独重新采集此服务器」

### 5. 测试

- 新建 `runtime/test_nginx_route_modify.py`（unittest，仿 `test_nginx_replace_proxy_pass.py`）：validate_target（私网/环回/IPv6/端口越界）、match_route（无路由/多路由/非 ip resolution）、plan（复用现有 fixture）、FakeTerminal 覆盖 `write_remote_lines` 原子替换与 old 行不匹配拒绝、`test_and_reload` 的 -t 失败还原路径
- 运行：`python3 runtime/test_nginx_route_modify.py` 及现有 `runtime/test_nginx_replace_proxy_pass.py` 回归

## 验证（端到端，安全顺序）

1. 单测全绿 + `npm run test`（tests/*.test.cjs）无回归
2. 容器重建（`docker --context lenovo compose build/up`）后，对 **TEST 环境一台 nginx** 先只做 preview：确认 diff 且无任何写副作用
3. 对测试机 apply：经 JumpServer 登录核对 `.bak.<ts>` 存在、`nginx -t` 通过、reload 生效、`/data/nginx-change-log.jsonl` 审计行写入（经容器卷查，不查宿主）
4. 还原路径：测试机手工改坏 conf 后走 apply 验证自动还原分支（或单测覆盖）；测试机全链路通过前不对生产使用

## 风险与已接受限制

- **无用户登录体系**：service.py 仅 Origin 守护，能打开页面者可触发变更；v1 依赖 JumpServer 账号审计留痕
- 提权（sudo）失败的服务器无法执行写盘/`nginx -t`，错误信息中体现
- 同 location 多条 proxy_pass（if 分支）、变量式、4 层 stream 路由：v1 一律拒绝
- reload 连带生效该机其他未发布变更（固有风险，UI 警示）
- nginx 进程重启导致 pid 失效会被拒，需重新采集后再操作
