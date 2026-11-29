---
name: backend-api-traffic-analysis
description: 基于容器内已同步的 Kong access log 离线统计某后端 API 的流量（单日 + 两周/一月双时间窗，汇总与单实例双 QPS 口径，接口 TOP、业务模块、来源域名、时段分布、状态码）。当用户问"某应用每天多少请求/多少 QPS/哪些接口最热/流量从哪个域名来/要不要扩容/单台实例扛多少"时使用。只读离线分析，不登录生产服务器，不修改配置，不触发压测。
---

# 后端服务 API 流量分析（容器离线版）

## 核心前提

一个后端服务往往被 **多个域名、多台 Nginx、多台 Kong** 暴露。统计入口选 **Kong access log**，因为 Nginx 日志按域名切分且混入多个后端服务与静态资源，而 Kong route 前缀是统一入口、只计一次。

| 统计点 | 问题 |
|---|---|
| Nginx per-domain access log | 单文件混多服务 + 静态资源，实测虚高约 20% |
| Nginx 全部 server block | 同服务被多域名/多端口暴露，重复计数 |
| **Kong route 前缀** | **唯一指向一个上游服务，无论前面多少入口都过 Kong，只计一次** |

**执行环境：全部在 `envscope-local` 容器内完成，不登录 Kong / Nginx 服务器。**

---

## 数据源（容器内离线日志）

```
/data/kong-access-logs/PRODUCT/<hash>/
├── manifest.json          # 采集清单（文件名 + size + sha）
├── access.log             # 当前活跃日志（不完整日）
└── access.log-YYYYMMDD.gz # 按日归档
```

- 每个 `<hash>` 目录 = 一台 Kong 实例的采集副本
- 两台实例目录结构一致，可直接用通配符一次性覆盖
- `manifest.json` 用于确认采集完整性（文件数 / 日期范围 / sha）

### 文件筛选规则（必读）

```bash
LOGROOT=/data/kong-access-logs/PRODUCT
# 正确：只取 2026 年归档 + 当前日志
FILES=$(ls $LOGROOT/*/access.log-2026*.gz $LOGROOT/*/access.log 2>/dev/null)
```

**必须排除**：
- `access.log-20240118`（403MB 历史残留，会污染总量）
- `access.log.1.gz`（旧版命名残留）

**禁止**用 `access.log*` 通配符，会把上述残留文件一起算进去。

---

## 分析链路

### Step 0: 应用 → 真实部署 IP:端口

来源：容器内 `/data/versions/<最新快照>/devops.json`。

```bash
docker --context lenovo exec envscope-local python3 -c "
import json,os
v=sorted([d for d in os.listdir('/data/versions') if os.path.exists(f'/data/versions/{d}/devops.json')])[-1]
d=json.load(open(f'/data/versions/{v}/devops.json'))
for a in d['apps']:
    if str(a.get('id'))=='<APP_ID>':
        print(a['name'], a.get('http'), a.get('port'))
        for env,deps in a.get('envs',{}).items():
            for x in deps: print(env, x.get('ip'), x.get('port'), x.get('status'), x.get('lastPublishedAt'))
"
```

产出：`PRODUCT` 环境的实例 IP + 端口清单（含最后发布时间，可识别未跟版的老实例）。

### Step 1: 应用 → Nginx 入口 location

来源：`/data/nginx-exports/<最新>/export-*/nginx-routes-full.csv`，按 `proxy_pass` 目标 + 关键字反查。

产出：入口域名、location 路径、`proxy_pass` 目标（决定 Kong route 前缀）。

### Step 2: → Kong route + upstream targets（不登录 Kong）

来源：容器内 `/data/kong_cache.json`，结构为：

```json
{
  "<kong_ip>": {
    "routes": {
      "<route_id>": {
        "paths": ["/prod-uc-facade/usercenter"],
        "service": {
          "name": "prod-uc-facade",
          "host": "prod-uc-facade-upstream",
          "port": 80,
          "targets": ["10.179.4.204:8000:80", "10.179.5.150:8000:80", "..."]
        }
      }
    },
    "services": {}
  }
}
```

```bash
docker --context lenovo exec envscope-local python3 -c "
import json
d=json.load(open('/data/kong_cache.json'))
for ip,cfg in d.items():
    for rid,r in cfg.get('routes',{}).items():
        svc=r.get('service') or {}
        paths=' '.join(r.get('paths',[]))
        if '/prod-uc-facade' in paths:
            print(ip, paths, '|', svc.get('name'), '| targets=', svc.get('targets'))
"
```

注意：
- `targets` 格式是 `IP:PORT:权重`，**取前两段**才是真实后端
- 同一 route 在不同 Kong 实例上的 `targets` 可能不同步（新实例已摘除的老机器可能仍留在另一台上），**取并集并标注**

### Step 3: ⚠️ 关键校验 — targets 是否匹配部署 IP:PORT

```
部署:  10.179.4.204:8000, 10.179.5.150:8000, 10.179.5.152:8000
池中:  10.179.4.204:8000, 10.179.5.150:8000, 10.179.5.152:8000   → LIVE ✅
反例:  equity-manage 部署 8100，池中 8877                        → DEAD ❌
```

- ✅ 至少一台匹配 → 继续
- ❌ 完全不匹配 → 报"该应用在此入口是 dead route"，停止统计
- ⚠️ 部分匹配（老实例已摘除）→ 正常，但要在报告中注明

### Step 4: 确定 grep 前缀

| 场景 | 前缀 |
|---|---|
| 独立 service | `/prod-<service>/` |
| 共享 service + 子路径 | `/prod-<service>/<location>/` |

判断依据：Nginx `proxy_pass` 中 location 是否拼在 service 名后面。`proxy_pass kong_servers/prod-uc-facade/usercenter/` → 前缀 `/prod-uc-facade/usercenter/`。

**前缀必须带末尾斜杠**，否则会误命中相似路径。

### Step 5: 抽取 + 双时间窗统计

一次抽取，多窗口复用（避免重复解压）：

```bash
docker --context lenovo exec -i envscope-local sh -s <<'SCRIPT'
LOGROOT=/data/kong-access-logs/PRODUCT
PREFIX='/prod-uc-facade/usercenter/'
FILES=$(ls $LOGROOT/*/access.log-2026*.gz $LOGROOT/*/access.log 2>/dev/null)

s=$(date +%s%N)
zgrep -h "$PREFIX" $FILES > /tmp/traffic.log
e=$(date +%s%N)

echo "elapsed_ms=$(( (e-s)/1000000 ))"
echo "lines=$(wc -l < /tmp/traffic.log)"
echo "--- 覆盖范围 ---"
head -1 /tmp/traffic.log | cut -c1-80
tail -1 /tmp/traffic.log | cut -c1-80
echo "--- 按日 ---"
awk '{print substr($4,2,11)}' /tmp/traffic.log | sort | uniq -c
SCRIPT
```

### Step 6: QPS 双口径（必须都输出）

定义（写在报告口径里）：

| 指标 | 公式 |
|---|---|
| 汇总日均 QPS | 时间窗总请求 / 天数 / 86400 |
| 汇总峰值小时 QPS | 最大单小时请求 / 3600 |
| 单实例日均 QPS | 汇总日均 QPS / target 实例数 |
| 单实例峰值小时 QPS | 汇总峰值小时 QPS / target 实例数 |
| 单日 QPS | 当日请求 / 86400（仅完整日） |

单实例值为**均分估算**（Kong 轮询 + 等权重），报告必须标注"（均分估算）"。

---

## 统计脚本

### 双时间窗取数

```bash
# 最新完整日（默认昨天，避免不完整日拉低均值）
DAY=$(awk '{print substr($4,2,11)}' /tmp/traffic.log | sort | uniq -c | sort -k2 | tail -2 | head -1 | awk '{print $2}')

# 单日
awk -v d="$DAY" 'substr($4,2,11)==d' /tmp/traffic.log > /tmp/day.log
wc -l < /tmp/day.log

# 两周 / 一月（按实际覆盖天数，不足要声明）
wc -l < /tmp/traffic.log
```

### 7 个分类维度

```bash
L=/tmp/traffic.log

# 1. 业务模块（前缀后第 1 段）
awk '{print $7}' $L | cut -d'?' -f1 | cut -d/ -f5 | sort | uniq -c | sort -rn | head -20

# 2. 接口 TOP（去 query + 数字归一化 + 去前缀）
awk '{print $7}' $L | cut -d'?' -f1 \
  | sed -E 's#^/prod-uc-facade/usercenter##; s#/[0-9]{2,}#/{id}#g' \
  | sort | uniq -c | sort -rn | head -25

# 3. 方法（含 CORS 预检）
awk '{gsub(/"/,"",$6); print $6}' $L | sort | uniq -c | sort -rn

# 4. 状态码
awk '{print $9}' $L | sort | uniq -c | sort -rn | head -12

# 5. 来源域名（referer）
awk '{print $11}' $L | sed -E 's#^"https?://([^/"]+).*#\1#; s#^"-"$#(none)#' | sort | uniq -c | sort -rn | head -12

# 6. 时段（小时）
awk '{print substr($4,14,2)}' $L | sort | uniq -c

# 7. 调用方类型（UA，按 " 切分最稳）
awk -F'"' '{print $6}' $L | cut -c1-40 | sort | uniq -c | sort -rn | head -15
```

UA 是判断"用户流量 vs 内部服务调用"的关键：`Java/`、`Apache-HttpClient`、`HttpHelper` 占比高 → 内部 RPC。

### QPS 计算

```bash
TOTAL=$(wc -l < /tmp/traffic.log)
DAYS=14
TARGETS=3          # 来自 Step 2 的 targets 数量
PEAK_HOUR=$(awk '{print substr($4,14,2)}' /tmp/traffic.log | sort | uniq -c | sort -rn | head -1 | awk '{print $1}')

awk -v t=$TOTAL -v d=$DAYS -v n=$TARGETS -v p=$PEAK_HOUR 'BEGIN{
  avg=t/d/86400;
  printf "汇总日均QPS=%.2f  单实例日均QPS=%.2f\n", avg, avg/n;
  printf "峰值小时QPS=%.2f  单实例峰值QPS=%.2f\n", p/3600, p/3600/n;
}'
```

---

## 输出模板（每次必须包含）

```markdown
## 一句话结论
<应用> 近 <N> 天日均 X 次，汇总 Y QPS，单实例约 Z QPS（均分估算）

## 口径表
| 时间窗 | 天数 | 请求总数 | 日均请求 | 汇总日均QPS | 单实例日均QPS | 峰值小时QPS(汇总/单实例) |
|---|---|---|---|---|---|---|
| 单日(YYYY-MM-DD) | 1 | | | | | |
| 近两周 | 14 | | | | | |
| 近一月 | 30 | | | | | |

## 明细
依次给：日趋势 / 接口TOP / 模块 / 方法 / 状态码 / 来源 / 时段 / 调用方

## 校验与盲区
实例数来源、部分匹配的老实例、旁路入口、缺失字段
```

---

## 校验规则

- 各采集目录行数差异 **< 1%** → 采集完整；差异大 → 目录缺失或某台日志截断
- 日均 QPS 必须写清是**汇总**还是**单实例**
- 单实例 QPS 必须标注"（均分估算）"，因为离线日志无 `upstream_addr` 字段
- 报数声明口径：**时间窗 + 天数 + 是否含 OPTIONS + 几个采集目录 + target 数**
- 非 2xx 单独列出，不混入总量
- OPTIONS 预检单独标出（实测占比 0.04%–17.5%，差异极大）
- 最新一天通常不完整（各目录截止时刻不同），**不得计入日均**

---

## 已证实的无效尝试（踩坑清单）

1. **假设"Nginx 配置了 location = 有流量"** —— 实测配置齐全但 0 命中。
2. **假设"路径段名 = 应用名"** —— `/sys/equity-manage/` 的真实 upstream 是 8877 端口（service-api），不是 8100 端口（equity-manage）。
3. **用 access log 的 upstream_addr 找后端** —— 本环境该字段为空/不稳定，必须用 `kong_cache.json` 的 targets。
4. **只看一台 Kong** —— 多机各 50%，会少一半。
5. **用 Nginx 日志行数当服务请求数** —— 混多服务 + 静态资源。
6. **`awk '{print $NF}'` 取上游/UA** —— UA 含空格，`$NF` 落在碎片上；取 UA 用 `-F'"' '{print $6}'`。
7. **用 `access.log*` 通配符** —— 会吃进 `access.log-20240118`（403MB）和 `access.log.1.gz` 历史残留。
8. **按服务名裸 grep**（如 `uc-facade`）—— 命中 UA / referer / 路径文本；必须用完整 route 前缀且带末尾斜杠。
9. **把 15 天累计值当成单日或单小时** —— 实测 `175,154` 是"单台 Kong × 15 天 × 19 点"累计，单日实为约 11,677。
10. **只有汇总 QPS 没有单实例 QPS** —— 容量评估必须两者都给。
11. **把不完整的当天计入日均** —— 各采集目录截止时刻不同（实测 19:18 vs 19:58），会拉低均值。
12. **登录 Kong 服务器跑 grep** —— 已不必要，容器内有完整离线副本；登录还带来超时、提权提示污染、影响生产等风险。

---

## 已证实的有效方法

1. **先做身份校验（Step 3），再统计流量** —— 区分 live/dead route 的唯一可靠方式。
2. **`/data/kong_cache.json` 的 `routes[].service.targets`** 是离线环境下的权威 upstream 来源，无需登录。
3. **一次 zgrep 抽到 `/tmp/traffic.log`，多窗口、多维度复用**，避免重复解压。
4. **用 `ls $LOGROOT/*/access.log-2026*.gz $LOGROOT/*/access.log` 一次覆盖所有采集目录**。
5. 聚合在容器内完成，不落生产、不产生隐私外发。
6. URI 归一化：`cut -d'?' -f1` + `sed 's#/[0-9]{2,}#/{id}#g'`。
7. 多目录行数交叉校验判断采集完整性。
8. referer 还原来源域名；UA 区分内部调用与终端用户。
9. 同时输出单日 + 多日 + 双 QPS 口径。
10. `awk -F'"'` 按引号切分，稳定取 request / referer / UA 三段。

---

## 判读约束

- **只读离线分析**：不登录服务器、不改配置、不重启、不压测。
- 不输出密码、Cookie、Token。
- 分析结束清理容器内 `/tmp/traffic.log`、`/tmp/day.log`。
- Step 3 校验失败时，报数前必须明确写"此应用在该入口是 dead route"。
- 单实例 QPS 为均分估算，不得表述为实测值。
