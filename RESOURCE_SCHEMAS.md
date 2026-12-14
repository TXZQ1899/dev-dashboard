# Application Atlas 资源采集数据 Schema 整理

- 整理对象：`environment-web` 当前使用的快照数据与 `/resources` 宽表计算结果。
- 说明：字段类型按 JSON 实际数据和代码定义归纳；`?` 表示可空/条件存在；`[]` 后的 `T` 表示数组元素类型。
- 样本原则：每个实体保留 1 条最小但有代表性的记录，数组适当截短，避免泄露大面积内部清单。
- 当前 checked-in 快照状态：DevOps 545 个应用、Codeup/仓库 556 条、ECS 204 台、JumpServer 421 台、DNS 481 条、EIP 53 条。当前仓库中的 `clb-snapshot.json`、`nat-snapshot.json` 和 `dms-snapshot.json` 是 `available: false` 占位，但 CLB 有 2026-09-14 原始导出，NAT 与 DMS 结构由采集器定义；三者样本按实际/规范化结构展示。

## 总览

### 多租户增量契约（schemaVersion=2）

以下是新采集版本的附加契约；后文无租户字段的示例是兼容的单账号旧结构。

- ECS、CLB、DMS、NAT 按启用租户各自的凭据采集；Cookie 模式仅支持上海地域。云 DNS 目前仅支持 AccessKey，Cookie 租户全量同步时跳过云 DNS 并保留既有切片及原观察时间，不表示已刷新。Codeup 仅使用 `legacy-aliyun` 现有租户。静态 DNS / EIP 保持原来源，不能批量归属某个新租户。云 DNS 独立保存为 `cloud-dns-snapshot.json`。
- ECS `instances[]` / `projects[]`、CLB `instances[]`、NAT `gateways[]` / `entries[]`、DMS `instances[]` 增加 `tenantId`（AppAtlas 稳定 ID）、`tenantName`、`accountId`（采集账号 UID）。资源行增加 `resourceKey`、`region`、`observedAt`。ECS / CLB 有来源字段时保留 `vpcId`、`vswitchId`。
- `resourceKey` 是 `[tenantId, resourceType, region, nativeId]` 的规范 JSON 字符串，原生 `id` 保持不变。DNAT 的 nativeId 包含网关 ID 和条目 ID。资源组名称按租户 + 资源组 ID 查询。
- DMS 的 `resourceKey` 在 nativeId 中包含 Tid + 实例地址；`sourceKeys[]` 保留 `[tenantId, "dms-record", dmsTenantId, 原生DMS记录ID]`。DMS `dmsTenantId` 是 DMS Tid，独立于 AppAtlas 租户 ID。旧版根 `tenantId` 表示 Tid，新版汇总根移除此字段。
- DMS Cookie 记录的 `实例ID` 来源是控制台云产品实例 ID，AK 记录的同名字段来源是 DMS ListInstances 原生记录 ID；不要互换解释。新增 `cloudInstanceId` 仅在有明确云产品 ID 时填写，否则为空。`accountId` 表示采集账号，不证明被登记数据库的真实云账号所有权。
- 云资源快照根增加 `tenants[]`：`tenantId`、`tenantName`、`accountId`、`region`、`dmsTenantId?`、`collectedAt`、`complete`、`count`、`credentialVersion`、`scope: credential-visible`、`sourceVersion`。DMS 与云 DNS 的范围 `region` 为空，分别按 DMS Tid / 账号枚举，不随 ECS 地域重复。`regions[]` 汇总实际地域；旧根 `region` 仅在单一地域时有值。
- 根 `fetchedAt` / `collectedAt` 为切片时间的最大值；独立同步保留其他切片时间，不能将该最大值解释为全部租户都已刷新。每次任务的非敏感 `cloudPlan` 保存在 `version.json`，验证缺失切片、配置版本和完整性后才允许原子激活。
- 新采集原始输出在 `versions/<version>/sources/aliyun/<tenantId>/<source>/<region-or-all>/`，不共用输出目录或凭据上下文。独立同步的旧切片先复制到版本内 `base/`，采集成功后按租户替换；零条记录也会替换旧清单。
- 旧快照保持可读，不原地重写；派生新版本并保留旧单账号切片时，仅将旧云资源标记为 `legacy-aliyun`，`tenants[].legacy=true`，账号 UID 留空，保留旧观察时间。静态 DNS / EIP 和独立 DevOps / JumpServer 不套用该映射。
- IP 宽表仍按 IP 聚合，新增 `tenants[] = {id, name, accountId}[]`，只从云资源证据附加。拓扑沿用现有关联与置信度，云资源节点 identity / attributes 及 Evidence 保留租户 ID 和采集账号，不改变 UNKNOWN / AMBIGUOUS 等结论。当前前提是租户网段已规划为互不重叠。

| 数据域 | 主要文件 | 主键 | 实体数量 | 与宽表的关联 |
|---|---|---|---:|---|
| DevOps 应用环境 | `environment-web/lib/snapshot.json` | `apps[].id`；部署记录建议 `appId + env + ip + deploy` | 545 app / 1947 环境部署记录 | 提供 `sources.devops`、应用/环境/端口/仓库关联 |
| Codeup / Local GitLab 仓库 | `environment-web/lib/repositories.json` | `repos[].id`（Git URL 哈希） | 556 repo / 15 group | 提供仓库 URL 与代码组归属 |
| DNS 解析 | `environment-web/lib/dns-snapshot.json` | `records[].id = zone:row` | 481 | A/AAAA 地址进入宽表 `sources.dns` |
| 云 DNS | 版本目录 `cloud-dns-snapshot.json` | `tenantId + visibility + zoneId`；记录增加 RecordId | 按版本采集 | 公网 / 内网独立域名列表；A/AAAA 进入宽表 |
| EIP | `environment-web/lib/eip-snapshot.json` | `records[].id` | 53 | EIP 地址进入宽表 `sources.eip` |
| NAT 网关 / DNAT | `environment-web/lib/nat-snapshot.json` | `gateways[].id`；`gateways[].entries[].id` | 当前 checked-in 为空占位 | 外网/内网 IP 均进入宽表 `sources.nat` |
| ECS | `environment-web/lib/ecs-snapshot.json` | `instances[].id` | 204 | 私网/公网 IP 进入宽表 `sources.aliyun` |
| CLB | `environment-web/lib/clb-snapshot.json` | `instances[].id` | 当前 checked-in 为空占位；原始导出 19 台 | CLB IP 与后端 IP 进入宽表 |
| 阿里云 DMS 实例 | `environment-web/lib/dms-snapshot.json` | `instances[].实例ID` + `instances[].实例地址` | 当前 checked-in 为空占位；2026-10-20 实测 65 实例 | 仅 `/aliyun/dms` 页面展示，IP 暂不进入宽表与拓扑 |
| JumpServer 资产 / Nginx | `environment-web/lib/jumpserver-snapshot.json`；版本目录 `nginx-configs/<sha256(assetId)>.json` | `assets[].id`；分组 `groups[].id` | 421 asset / 20 group | 资产 IP 进入宽表 `sources.jumpserver` |
| 宽表 | 运行时由 `environment-web/lib/resource-comparison.ts` 生成，不单独落盘 | `ip` | 610 | 按 IP 汇总以上来源 |

服务器资源页的 App Atlas 人工标签独立保存于数据卷 `server-tags.json`，以 `[tenantId（旧数据为 legacy-aliyun）, region, ECS 实例 ID]` 的紧凑 JSON 字符串为键，值为标签键值字典。该数据不写回 ECS 或采集快照，采集和版本切换不覆盖它；新增时验证当前 ECS 快照中实例唯一且标签键未存在。页面将人工标签与 ECS 标签分别展示并标注来源，筛选和导出包含两者；若之后 ECS 采集出现同键标签，两种来源仍分别保留，分组使用 ECS 值。

运行时读取 jumpserver-assets.json 或 jumpserver-routes.json 时，服务从指定就绪版本的 JumpServer 快照生成浏览器视图。资产视图保留分组、资产身份及登录观察，路由视图保留 Nginx 路由与归档版本引用。两个视图均保留来源观察时间，不作为新的采集证据。

## 1. DevOps 应用环境

应用列表的按需 Git 地址检查独立于采集快照，结果写入数据卷 `checks/git-address/latest.json`，包含来源版本、DevOps 快照时间、检查时间及各应用的原始地址、状态与原因；不修改原始快照。检查覆盖应用及各环境声明的地址，按规范化地址去重；当前仅检查 Codeup，其他平台保留待核实。`missing` 表示接口返回未找到（可能受账号权限限制），`denied` 表示明确无权，`unknown` 包含网络及不支持的地址。检测到登录或安全验证中断时，任务报错并保留此前结果，不将未检查地址写成新的结果。应用列表只对匹配当前快照时间和原始地址的结果显示标签，并忽略旧结果中的登录中断类标签；检查不验证 Git clone 凭据。

### 根对象

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `collectedAt` | `string` | 是 | ISO-8601 时间戳，含时区 |
| `source` | `string` | 是 | 采集版本/来源标识 |
| `scope` | `string` | 是 | 采集范围，当前为 `all` |
| `complete` | `boolean` | 是 | 采集完整性声明 |
| `apps` | `Application[]` | 是 | 应用清单 |

### `Application`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `id` | `string` | 是 | DevOps 应用 ID |
| `name` | `string` | 是 | 应用名 |
| `http` | `string` | 是 | HTTP 名称/路径 |
| `port` | `string` | 是 | 应用端口；空字符串表示未提供 |
| `repository` | `string` | 是 | DevOps 记录的仓库地址 |
| `branch` | `string` | 是 | 应用默认/声明分支 |
| `productionVersion` | `object?` | 条件 | 新采集的生产版本列表结果，旧快照可能缺失；见下文 |
| `envs` | `Record<'TEST' \| 'SIMULATION' \| 'PRODUCT', Deployment[]>` | 是 | 三环境部署记录 |
| `capturedAt` | `string` | 是 | 该应用采集时间 |

`productionVersion` 为应用级结果，不逐实例复制。存在生产部署实例时，按应用 ID 分页读取 DevOps 的 `/theone-web/ops/app/version/list`，在 `isOnline` 为 `true` 或 `1` 的记录中按 `createTime` 选最新版本。`status` 为 `found`、`not_found`（列表中没有线上标记）或 `no_deployment`（没有生产实例，未查询）。`code` 取自 `appVersionCode`，`id` 为版本记录 ID（字符串），`createTime` 为来源毫秒时间戳。未找到时分别为空字符串、空字符串和 null。该结果仅表示 DevOps 版本列表中的最新线上标记。查询失败、无法确认完整分页或无法唯一确定最新版本时采集失败。缺少该字段的旧检查点会重新采集。

### `Deployment`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `ip` | `string` | 是 | 部署服务器 IP |
| `deploy` | `string` | 是 | 部署实例 ID |
| `config` | `string` | 是 | 配置 ID；可为空 |
| `status` | `string` | 是 | DevOps 采集状态 |
| `error` | `string` | 是 | 错误信息；成功时为空 |
| `port` | `string` | 是 | 部署端口 |
| `branch` | `string` | 是 | 实例实际/推断分支 |
| `branchSource` | `string` | 是 | 分支推断依据 |
| `repository` | `string` | 是 | 该部署使用的仓库地址 |
| `lastPublishedAt` | `string` | 是 | 最近发布时间，`YYYY-MM-DD HH:mm:ss`；可为空 |
| `publishStatus` | `string` | 是 | 最近 PushIn 状态 |
| `publishTimeSource` | `string` | 是 | 发布时间来源说明 |
| `pushIn` | `PushIn[]` | 是 | PushIn 步骤明细；可为空数组 |

`branch`/`branchSource` 按环境确定：TEST 读取实例配置接口 `/theone-web/ops/instance/config/list` 的 `versionControlName`（来源 `测试实例配置 versionControlName`）；SIMULATION 对 Git 代码库（`defaultContrVersionType` 为 `git`）读取 `/theone-web/ops/app/appVersion` 返回的默认分支，每个应用只查询一次（来源 `仿真发布默认分支 appVersion`），非 Git 代码库不猜测分支（来源 `非 Git 代码库，仿真无分支`）；PRODUCT 仍按约定记录 master（来源 `非测试环境按约定使用 master`）。约定来源仅作展示，配置同步不将其作为分支证据。

### `PushIn`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `build_id` | `string` | 是 | 构建 ID |
| `resource_id` | `string` | 是 | DevOps 资源 ID |
| `action_id` | `string` | 是 | 动作 ID |
| `operation` | `string` | 是 | 动作名，当前主要是 `PushIn` |
| `resource_name` | `string` | 是 | 资源名 |
| `ip` | `string` | 是 | 目标 IP |
| `startTime` | `string?` | 条件 | 开始时间 |
| `endTime` | `string?` | 条件 | 结束时间 |
| `status` | `string` | 是 | 步骤状态 |
| `toActionRunId` | `number?` | 条件 | 关联动作运行 ID |

### 样本

```json
{
  "id": "1913",
  "name": "fosun-aggregation-processor",
  "http": "/aggregation/processor",
  "port": "9015",
  "repository": "https://codeup.aliyun.com/61a9cf2465322dff5b9e01f2/fcrm/fosun-aggregation-center.git",
  "branch": "master",
  "envs": {
    "TEST": [{
      "ip": "10.58.10.91",
      "deploy": "19130",
      "config": "18551",
      "status": "成功",
      "error": "",
      "port": "9015",
      "branch": "release-test",
      "branchSource": "测试实例配置 versionControlName",
      "repository": "https://codeup.aliyun.com/61a9cf2465322dff5b9e01f2/fcrm/fosun-aggregation-center.git",
      "lastPublishedAt": "2026-08-13 14:10:00",
      "publishStatus": "SUCCESS",
      "publishTimeSource": "Push In endTime",
      "pushIn": [{
        "build_id": "1386813",
        "resource_id": "38272",
        "action_id": "24",
        "operation": "PushIn",
        "resource_name": "TEST-fosun-aggregation-processor-APP-19130",
        "ip": "10.58.10.91",
        "startTime": "2026-08-13 14:10:00",
        "endTime": "2026-08-13 14:10:00",
        "status": "SUCCESS",
        "toActionRunId": 3629940
      }]
    }]
  },
  "capturedAt": "2026-09-07T18:20:49.520091+08:00"
}
```

## 2. Codeup / Local GitLab 仓库

Local GitLab 采集任务已下线，不再执行独立、全量或定时采集，也不校验其 Cookie。历史快照仍可读取；未重新采集的仓库状态不得据此推断为不存在或不可访问。

### 根对象

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `source` | `string` | 是 | 快照来源版本 |
| `snapshotDate` / `accessDate` | `string` | 是 | 快照和权限确认时间 |
| `complete` | `boolean` | 是 | 完整性声明 |
| `scope` | `string` | 是 | 当前账号可见范围 |
| `groups` | `CodeGroup[]` | 是 | Codeup 代码组 |
| `repos` | `Repository[]` | 是 | 归一化仓库清单 |
| `comparison` | `object` | 是 | 差异汇总：`both`、`codeup_only`、`devops_only` |
| `invalidReferences` | `InvalidReference[]` | 是 | DevOps 无效仓库引用 |
| `devopsCollectedAt` / `codeupCollectedAt` | `string` | 是 | 两来源采集时间 |

### `Repository`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `id` | `string` | 是 | Git URL 规范化后哈希 |
| `codeupId` | `string` | 是 | Codeup 仓库 ID；非 Codeup 域名时为空 |
| `name` | `string` | 是 | 仓库名 |
| `path` | `string` | 是 | 组/命名空间 + 仓库 |
| `url` | `string` | 是 | 原始 Git URL |
| `groupName` | `string` | 是 | 展示用组名 |
| `groupId` | `string` | 是 | 关联 `groups[].id`；可为空 |
| `access` | `string` | 是 | 访问结论 |
| `reason` | `string` | 是 | 访问结论依据 |
| `match` | `string` | 是 | DevOps/Codeup 匹配方式 |
| `apps` | `{ id, name, branch }[]?` | 条件 | 关联 DevOps 应用 |
| `inCodeup` | `boolean` | 是 | 是否出现在 Codeup/Local GitLab 清单 |
| `inDevops` | `boolean` | 是 | 是否被 DevOps 引用 |
| `difference` | `string` | 是 | `both` / `codeup_only` / `devops_only` |
| `branches` | `number?` | 条件 | 可确认分支数 |
| `mergeRequests` | `number?` | 条件 | 可确认 MR 数 |
| `commits` | `number?` | 条件 | 统计提交数 |
| `namespaceId` | `string` | 条件 | Codeup 命名空间 ID |
| `updatedAt` | `string` | 是 | 仓库更新时间；可为空 |
| `description` | `string` | 是 | 描述；可为空 |

### `CodeGroup`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `id` | `string` | 是 | Codeup 组 ID |
| `name` | `string` | 是 | 组名 |
| `description` | `string` | 是 | 描述；可为空 |
| `path` | `string` | 是 | Codeup 路径 |
| `total` | `number` | 是 | 组内仓库总数 |
| `listed` | `boolean` | 是 | 是否已进入详细仓库清单 |

代码组保留完整 `path` 和采集到的 `description`；父子层级由完整路径确定。页面可从仓库路径补出未采集到元数据的中间层，标注说明未采集，不视为已获取组详情。仓库归入路径最深的已知组；父子组统计不能相加作为仓库总数。

### 样本

```json
{
  "groups": [{
    "id": "1022919",
    "name": "tcg-spark",
    "description": "分销平台",
    "path": "61a9cf2465322dff5b9e01f2/tcg-spark",
    "total": 9,
    "listed": true
  }],
  "repos": [{
    "id": "2c32b56e03c1f94934cd",
    "codeupId": "",
    "name": "bank-session-portal",
    "path": "Fotel/bank-session-portal",
    "url": "https://code.aliyun.com/Fotel/bank-session-portal.git",
    "groupName": "Fotel",
    "groupId": "",
    "access": "无法确认",
    "reason": "非 Codeup 域名，不在本次 Codeup 清单范围",
    "match": "完整地址未匹配",
    "apps": [{ "id": "1652", "name": "bank-session-portal", "branch": "master" }],
    "inCodeup": false,
    "inDevops": true,
    "difference": "devops_only",
    "branches": null,
    "mergeRequests": null,
    "commits": null,
    "namespaceId": null,
    "updatedAt": "",
    "description": ""
  }],
  "invalidReferences": [{ "appId": "1865", "appName": "cat", "reason": "仓库路径无效" }]
}
```

## 3. DNS 解析

### 根对象

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `zones` | `string[]` | 是 | 静态导出的 Zone |
| `sources` | `{ file, zone }[]` | 是 | Excel 来源 |
| `records` | `DnsRecord[]` | 是 | 解析记录 |

### `DnsRecord`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `id` | `string` | 是 | `zone:row` |
| `zone` | `string` | 是 | DNS Zone |
| `name` | `string` | 是 | 记录名/FQDN |
| `type` | `string` | 是 | A、AAAA、CNAME、MX 等 |
| `value` | `string` | 是 | 记录值 |
| `line` | `string` | 是 | 解析线路 |
| `status` | `string` | 是 | 启用/暂停 |
| `ttl` | `number` | 是 | TTL 秒数 |
| `weight` | `number?` | 条件 | 权重；仅权重策略存在 |
| `policy` | `string` | 是 | 解析策略 |
| `remark` | `string` | 是 | 备注；可为空 |
| `source` | `string` | 是 | 来源 Excel 文件 |
| `row` | `number` | 是 | Excel 原始行号 |

### 样本

```json
{
  "id": "folidaymall.com:2",
  "zone": "folidaymall.com",
  "name": "psimage.folidaymall.com",
  "type": "CNAME",
  "value": "psimage.folidaymall.com.w.cdngslb.com",
  "line": "默认",
  "status": "启用",
  "ttl": 600,
  "weight": 1,
  "policy": "权重",
  "remark": "",
  "source": "folidaymall.com_1789445988602.xlsx",
  "row": 2
}
```

### 云 DNS（独立增量来源）

两份静态 Excel 及 `dns-snapshot.json` 保留原样（481 条），不为其补造租户。两个启用租户分别调用公网 AliDNS 与内网 PrivateZone 的只读接口；不执行实时 DNS 查询。

- `cloud-dns-snapshot.json` 根：`schemaVersion: 2`、`available`、`complete`、`collectedAt`、`tenants[]`、`zones[]`、`zoneCount`、`recordCount`、`scope: credential-visible`、`realtimeDns: false`。
- `zones[]`：`id`（DomainId / ZoneId）、`name`、`visibility: public | private`、`recordCount`、`recordsCollected`、`skipReason`、`records[]`、`raw`；附加租户、账号、resourceKey、observedAt。公网与内网同名域名，以及不同租户的同名域名分别保存。
- `records[]`：保留旧 DnsRecord 的 name/type/value/line/status/ttl/weight/policy/remark/source 字段（无 Excel row），增加原始 `id`、`zoneId`、`visibility`、`providerStatus`、`priority`、`raw` 及租户、账号、resourceKey、observedAt。`ENABLE` / `DISABLE` 映射为启用 / 暂停，缺失或其他状态为未知，不参与当前链路。未返回的线路、权重和策略不补造；原始字段保存在 raw。
- zone resourceKey 为 `[tenantId, dns-zone-public|dns-zone-private, "", nativeId]`；record resourceKey 为 `[tenantId, dns-record-public|dns-record-private, "", zoneId/recordId]`。UI 使用 resourceKey 区分记录，原始 ID 不改写。
- 列表中的 `RecordCount === 0` 时，保留域名，`records: []`、`recordsCollected: false`、`skipReason: zero-records`，不调用该域名解析详情。未知条数不能当作零条。非空域名核对详情分页及总数；缺失、重复、计数变化或域名清单变化导致来源失败，不激活新版本。
- `sources/aliyun/<tenantId>/cloud-dns/all/cloud-dns-raw.json` 保留单租户原始结果。同步按租户替换，包括零域名/零记录的合法结果；不改写其他租户观察时间。旧版本缺文件时使用未采集占位，不借用其他版本的结果。
- DNS 页面先展示域名列表，点击进入记录；公网权威解析 / 内网域名解析分 Tab，静态来源在公网列表中单独保留。CNAME 仅在同租户、同公网/内网来源范围内匹配，不借用静态来源补齐云采集链。内网 IP 与 CLB 的候选关联仍需结合 VPC 可见范围确认。
- IP 宽表同时保留静态和云 DNS 地址证据，云记录附加采集租户；静态记录不归属租户。Topology 仅追加公网云记录，同 Zone 的云采集证据替代静态证据参与派生，原文件保留；未采集到的其他静态 Zone 继续使用。PrivateZone 缺少 VPC 查询上下文，暂不添加全局 DOMAIN 边，避免把不同内网视图拼成链路。

接口依据：[公网域名列表](https://www.alibabacloud.com/help/en/dns/api-alidns-2015-01-09-describedomains)、[公网解析记录](https://help.aliyun.com/en/dns/api-alidns-2015-01-09-describedomainrecords)、[PrivateZone 列表](https://www.alibabacloud.com/help/en/dns/api-pvtz-2018-01-01-describezones)、[PrivateZone 记录](https://www.alibabacloud.com/help/en/dns/api-pvtz-2018-01-01-describezonerecords)。

## 4. EIP

### 根对象

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `region` | `string` | 是 | 当前 `cn-shanghai` |
| `snapshotDate` | `string` | 是 | CSV 导出日期 |
| `sources` | `{ file, owner, count }[]` | 是 | 三份 CSV 来源及数量 |
| `records` | `EipRecord[]` | 是 | EIP 清单 |

### `EipRecord`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `id` | `string` | 是 | EIP 实例 ID |
| `name` | `string` | 是 | EIP 名称 |
| `protection` | `string` | 是 | 安全保护属性 |
| `tags` | `string` | 是 | 标签；CSV 空值以 `-` 或空串表示 |
| `ip` | `string` | 是 | 公网 IP |
| `bindingType` | `string` | 是 | 绑定资源类型 |
| `bindingId` | `string` | 是 | 绑定资源 ID |
| `bindingName` | `string` | 是 | 绑定资源名称 |
| `status` | `string` | 是 | 分配状态 |
| `bandwidth` | `string` | 是 | 带宽，含单位 |
| `network` | `string` | 是 | 线路类型 |
| `bandwidthPackage` | `string` | 是 | 带宽包状态 |
| `poolId` | `string` | 是 | 资源池 ID |
| `billing` | `string` | 是 | 计费模式 |
| `allocatedAt` | `string` | 是 | 分配时间 |
| `resourceGroup` | `string` | 是 | 资源组 ID |
| `key` | `string` | 是 | 源表唯一键，通常 `owner:id` |
| `owner` | `string` | 是 | CSV 归属/负责人 |
| `source` | `string` | 是 | 来源 CSV 文件 |
| `row` | `number` | 是 | CSV 原始行号 |
| `notes` | `{ value: string, ... }[]` | 是 | 补充备注列表；可为空数组 |

### 样本

```json
{
  "id": "eip-uf6cy9vtbvyopmajt0clm",
  "name": "eroaduateip",
  "protection": "-",
  "tags": "",
  "ip": "47.117.144.217",
  "bindingType": "NAT网关",
  "bindingId": "ngw-uf6gthlzntscth3modciw",
  "bindingName": "nat_gw",
  "status": "已分配",
  "bandwidth": "10 Mbps",
  "network": "BGP(多线)/公网",
  "bandwidthPackage": "未加入带宽包服务",
  "poolId": "-",
  "billing": "后付费",
  "allocatedAt": "2025年3月25日 19:48:24",
  "resourceGroup": "rg-aek2gjsbyw5o5my",
  "key": "泛宥:eip-uf6cy9vtbvyopmajt0clm",
  "owner": "泛宥",
  "source": "泛宥-弹性公网IP eip_list_cn-shanghai_2026-06-26.csv",
  "row": 2,
  "notes": []
}
```

## 5. NAT 网关与 DNAT

### 根对象

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `available` | `boolean` | 是 | 是否有完整 NAT 快照 |
| `collectedAt` | `string` | 是 | 采集时间 |
| `region` | `string` | 是 | 区域 |
| `gateways` | `NatGateway[]` | 是 | NAT 网关；可为空数组 |

### `NatGateway`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `id` | `string` | 是 | NAT 网关 ID |
| `name` | `string` | 是 | 名称；可为空 |
| `status` | `string` | 是 | 网关状态 |
| `vpcId` | `string` | 是 | VPC ID |
| `entries` | `DnatEntry[]` | 是 | DNAT 映射 |

### `DnatEntry`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `id` | `string` | 是 | DNAT 条目 ID |
| `tableId` | `string` | 是 | 转发表 ID |
| `name` | `string` | 是 | 条目名；可为空 |
| `externalIp` | `string` | 是 | 公网/外部 IP |
| `externalPort` | `string` | 是 | 外部端口，可为数字、范围或 `Any` |
| `internalIp` | `string` | 是 | 内部 IP |
| `internalPort` | `string` | 是 | 内部端口，可为数字、范围或 `Any` |
| `protocol` | `string` | 是 | 协议，可为 `Any` |
| `status` | `string` | 是 | 条目状态 |

### 样本（按采集器规范化结构）

```json
{
  "available": true,
  "collectedAt": "2026-09-14T15:00:00+08:00",
  "region": "cn-shanghai",
  "gateways": [{
    "id": "ngw-uf6gthlzntscth3modciw",
    "name": "nat_gw",
    "status": "Available",
    "vpcId": "vpc-uf6xxxxxxxxxxxxxxxx",
    "entries": [{
      "id": "fwd-uf6xxxxxxxxxxxxxxxx",
      "tableId": "ftb-uf6xxxxxxxxxxxxxxxx",
      "name": "web",
      "externalIp": "47.117.144.217",
      "externalPort": "443",
      "internalIp": "10.179.6.15",
      "internalPort": "443",
      "protocol": "TCP",
      "status": "Available"
    }]
  }]
}
```

## 6. ECS

### 根对象

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `fetchedAt` | `string` | 是 | 原始 ECS 清单采集时间 |
| `region` | `string` | 是 | 区域 |
| `projects` | `Project[]` | 是 | 资源组 |
| `instances` | `Instance[]` | 是 | ECS 实例 |

### `Project`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `id` | `string` | 是 | 资源组 ID |
| `name` | `string` | 是 | 资源组名 |
| `code` | `string` | 是 | 资源组编码 |

### `Instance`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `id` | `string` | 是 | ECS 实例 ID |
| `name` | `string` | 是 | 实例名 |
| `projectId` | `string` | 是 | 资源组 ID；可为空 |
| `cpu` | `number` | 是 | vCPU 数 |
| `memoryGiB` | `number` | 是 | 内存 GiB |
| `os` | `string` | 是 | 操作系统名 |
| `privateIps` | `string[]` | 是 | 去重后的私网 IP |
| `publicIps` | `string[]` | 是 | 去重后的公网/EIP IP；可为空 |
| `tags` | `Record<string,string>` | 是 | 标签字典 |
| `status` | `string` | 是 | 实例状态 |
| `region` | `string` | 是 | 区域 |
| `zone` | `string` | 是 | 可用区 |
| `instanceType` | `string` | 是 | 规格族 |
| `chargeType` | `string` | 否 | 来源 `InstanceChargeType`，如 `PrePaid` / `PostPaid`；空值表示未知 |
| `renewalStatus` | `string` | 否 | 包年包月实例续费状态：`AutoRenewal`、`Normal` 或 `NotRenewal`；空值表示未知。AccessKey 通过 ECS DescribeInstanceAutoRenewAttribute 查询；Cookie 列表未提供时留空 |
| `expiredAt` | `string` | 否 | 来源 `ExpiredTime`，保留原始时间及其时区；空值表示未知 |

### 样本

```json
{
  "id": "i-uf6htx2n3srj1akyreoz",
  "name": "ai-staff",
  "projectId": "",
  "cpu": 4,
  "memoryGiB": 16.0,
  "os": "Alibaba Cloud Linux  4 LTS 64位",
  "privateIps": ["10.179.0.202"],
  "publicIps": ["8.153.146.109"],
  "tags": {},
  "status": "Running",
  "region": "cn-shanghai",
  "zone": "cn-shanghai-g",
  "instanceType": "ecs.u1-c1m4.xlarge"
}
```

## 7. CLB / SLB

> 当前 `lib/clb-snapshot.json` 是空占位；以下样本来自一次 CLB 控制台导出经 `normalize_clb()` 规范化后的结果。

AccessKey 采集按 LB 隔离故障。列表或详情明确为 `inactive` / `locked` 的 LB 跳过；其他 LB 的详情、监听器、规则或服务器组请求持续超时、异常或缺少必要字段时，跳过整个 LB，避免输出虚假的空服务器组或不完整路由。证书元数据或后端 ECS IP 补查失败保留已知数据，未知 IP 不补造。实例枚举失败、枚举鉴权失败、前后清单不稳定仍使来源失败。

此模式的原始结果及多租户快照中，`complete: true` 表示列表枚举和稳定性复核完成、所有 LB 已按跳过策略处理，允许任务成功并激活版本；它不保证所有实例详情齐全。存在跳过或补查失败时，根与对应 `tenants[]` 额外保存 `partial: true` 和 `warnings[]`。Warning 包含 `action`、`params`、`reason`、脱敏 `error`、`skipped`；实例 Warning 额外包含 `loadBalancerId` 和实际观察到的 `status`。规范化及汇总时附加 `tenantId` / `tenantName` / `accountId` / `region`，独立刷新替换当前租户 Warning 并保留其他租户 Warning。被跳过的 LB 不进入 `instances[]`，不将其当作已确认删除，也不复用旧详情伪装为本次成功采集。旧 Cookie 采集完整性规则不变。

### 根对象

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `available` | `boolean` | 是 | 是否有可用 CLB 快照；AccessKey 模式允许按上述策略跳过个别 LB |
| `collectedAt` | `string` | 是 | 采集时间 |
| `region` | `string` | 是 | 区域 |
| `instances` | `ClbInstance[]` | 是 | CLB 实例 |
| `partial` | `boolean` | 否 | 是否存在跳过或补查失败；旧快照可能缺少 |
| `warnings` | `object[]` | 否 | 按实例/请求保留的 Warning，包含跳过原因与来源范围 |

### `ClbInstance`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `id` | `string` | 是 | 负载均衡实例 ID |
| `name` | `string` | 是 | 名称 |
| `ip` | `string` | 是 | CLB 地址 |
| `addressType` | `string` | 是 | `intranet` / `internet` |
| `status` | `string` | 是 | 实例状态 |
| `listeners` | `Listener[]` | 是 | 监听器 |
| `groups` | `ServerGroup[]` | 是 | 默认、虚拟、主备服务器组 |

### `Listener`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `protocol` | `string` | 是 | HTTP/HTTPS/TCP/UDP 等 |
| `port` | `number` | 是 | 监听端口 |
| `status` | `string` | 是 | 监听状态 |
| `description` | `string` | 是 | 描述 |
| `groupId` | `string` | 是 | 默认或指定服务器组 |
| `backendPort` | `number?` | 条件 | 后端端口 |
| `forwardPort` | `number?` | 条件 | 重定向/转发端口 |
| `healthCheck` | `string` | 是 | 健康检查状态 |
| `certificates` | `Certificate[]` | 是 | 证书列表 |
| `rules` | `Rule[]` | 是 | 七层转发规则 |

### `ServerGroup` / `BackendServer` / `Rule` / `Certificate`

| 字段 | 类型 | 说明 |
|---|---|---|
| `ServerGroup.id` | `string` | 服务器组 ID，默认组为 `default` |
| `ServerGroup.name` | `string` | 组名 |
| `ServerGroup.kind` | `string` | `default` / `virtual` / `masterSlave` |
| `ServerGroup.servers` | `BackendServer[]` | 后端列表 |
| `BackendServer.id` | `string` | ECS/ENI/ IP 后端 ID |
| `BackendServer.ip` | `string` | 后端 IP |
| `BackendServer.port` | `number` | 后端端口 |
| `BackendServer.weight` | `number` | 权重 |
| `BackendServer.type` | `string` | 后端类型 |
| `Rule.id` | `string` | 规则 ID |
| `Rule.domain` | `string` | 域名 |
| `Rule.path` | `string` | URI/路径 |
| `Rule.groupId` | `string` | 转发目标服务器组 |
| `Certificate.id` | `string` | 证书 ID |
| `Certificate.name` | `string` | 证书名 |
| `Certificate.domain` | `string` | 域名扩展；默认为空 |
| `Certificate.commonName` | `string` | 证书 CN |
| `Certificate.expiresAt` | `string` | 过期时间 |

### 样本

```json
{
  "id": "lb-uf6ilo3pkp5rdccw53kt9",
  "name": "prod-aigo-slb",
  "ip": "10.179.6.15",
  "addressType": "intranet",
  "status": "active",
  "listeners": [{
    "protocol": "HTTPS",
    "port": 443,
    "status": "running",
    "description": "https_443",
    "groupId": "rsp-uf6j5njnrgca7",
    "backendPort": null,
    "forwardPort": null,
    "healthCheck": "off",
    "certificates": [{
      "id": "1182781005114574_19a7c76178d_-2004459417_988617003",
      "name": "*.folidaymall.com",
      "domain": "",
      "commonName": "*.folidaymall.com",
      "expiresAt": "2026-12-14T23:59:59Z"
    }],
    "rules": [{ "id": "rule-uf6820hrphe5o", "domain": "*.folidaymall.com", "path": "", "groupId": "rsp-uf6j5njnrgca7" }]
  }],
  "groups": [{
    "id": "rsp-uf6j5njnrgca7",
    "name": "prod-aigo",
    "kind": "virtual",
    "servers": [{ "id": "i-uf617oajn8u89ccrt3tp", "ip": "10.179.6.4", "port": 80, "weight": 100, "type": "ecs" }]
  }]
}
```

## 8. JumpServer 与 Nginx

### 根对象

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `collectedAt` | `string` | 是 | 采集时间 |
| `assets` | `Asset[]` | 是 | 当前账号授权资产 |
| `groups` | `Node[]` | 是 | 授权分组/节点 |

### `Asset`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `id` | `string` | 是 | JumpServer 资产 ID |
| `hostname` | `string` | 是 | 主机名 |
| `ip` | `string` | 是 | 管理地址/主 IP |
| `os` | `string?` | 条件 | 操作系统；49 条为 `null` |
| `platform` | `string` | 是 | 平台 |
| `inspection` | `Inspection?` | 条件 | 服务器进程/Nginx 采集结果；当前 checked-in 快照没有该字段 |

### `Node`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `id` | `string` | 是 | 节点 ID |
| `name` | `string` | 是 | 节点名 |
| `key` | `string` | 是 | JumpServer 树形 key |
| `value` | `string` | 是 | 展示名 |
| `org_id` | `string` | 是 | 组织 ID |
| `assets_amount` | `number` | 是 | API 报告资产数 |
| `parentKey` | `string?` | 条件 | 父节点 key |
| `path` | `string` | 是 | `Default / 组 / 子组` 路径 |
| `fetchedAssetCount` | `number` | 是 | 实际分页拉取资产数 |
| `assetIds` | `string[]` | 是 | 节点资产 ID 列表 |
| `assetsOutsideChildGroups` | `number` | 是 | 本节点直属、非子节点资产数 |

### `Inspection`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `checkedAt` | `string` | 是 | 服务器检查时间 |
| `loginStatus` | `string` | 是 | `can_login` / `cannot_login` |
| `reason` | `string` | 是 | 不能登录原因或空 |
| `account` | `string?` | 条件 | 成功登录账号 |
| `sudoStatus` | `string?` | 条件 | root、passwordless、password、denied 等 |
| `processStatus` | `string` | 是 | complete / partial / failed / not_collected |
| `processes` | `Process[]` | 是 | 成功解析的进程，包含使用 `system` 标记的系统进程 |
| `excludedSystemProcesses` | `number?` | 条件 | 被识别并标记为系统进程的行数；原始 `processes` 中仍保留这些记录 |
| `appPorts` | `AppPort[]` | 是 | 应用监听端口，按 (应用名, 端口) 归并；未采集或无应用端口为空数组 |
| `portStatus` | `string?` | 条件 | TCP 监听端口查询状态：complete / failed / not_collected；与 PID 是否可见独立。failed 的空列表不能解释为没有监听；旧快照缺失时不补采集结论 |
| `docker` | `DockerInventory?` | 条件 | 运行中 Docker 容器清单；旧快照或登录失败时不存在 |
| `nginxStatus` | `string` | 是 | complete / partial / failed / not_running 等 |
| `nginxRoutes` | `Route[]` | 是 | 静态解析出的 Nginx 路由 |
| `configurationCount` | `number?` | 条件 | 原始配置文件数 |
| `configurationVersion` | `string?` | 条件 | 配置归档版本 ID |
| `warnings` | `string[]` | 是 | 采集警告 |
| `attempts` | `{ account, reason }[]?` | 条件 | 登录尝试 |

### 本地机房服务器规格

JumpServer 提权映射支持 `method: sudo-su`，表示已验证 `sudo su` 可用，不保存密码。每次采集优先尝试免密 `sudo -n su`，包括已有 `password_error` 标记的资产；成功后更新映射，失败后沿用原有映射和密码探测规则。失败标记仍阻止重复密码尝试。运维在“单独采集”时可为该资产选择提权方式：填写新 root 密码（映射写入 `method: su` 和该密码），或选择 `sudo su`（映射写入 `method: sudo-su`、`password: null`）；选择后者的资产在免密 `sudo su` 失败时，会用已配置的 folidev 密码再试一次交互式 `sudo su`，密码仍只保存在设置中而不写入映射。

仅资产地址中含有效 IPv4 且属于 `10.58.1.0/24`、`10.58.9.0/24`、`10.58.10.0/24`、`10.58.140.0/24` 的资产采集规格。登录成功后、提权之前采集；规格命令超时会关闭失步终端，重新登录并重试一次。CPU 沿用 `nproc` 的当前进程可用逻辑 CPU 口径，内存为 `/proc/meminfo` 的 MemTotal。CPU、内存和 OS 独立保留，缺失数值用 0 表示未知，不能解释为真实容量为零。

规格写入版本内 `server-specs.json` 的 `specs[]`，包括 `assetId`、`ip`、`hostname`、`loginStatus`、`checkedAt`、`cpu`、`memoryMB`、`os`、`cpuSource`、`specsStatus`、`specsReason`；`specsStatus` 为 `complete`、`partial`、`failed`、`not_collected`，`specsReason` 是安全的失败类别或逗号分隔的缺失字段。`specsCollected` 表示 CPU 和内存均为正值；OS 缺失时仍可为 true。旧快照缺少新增字段仍可读取。单台重新采集只更新该资产，其他记录保留各自检查时间；本次失败不会冒充上次成功数据。显示层可独立展示已采集字段。

### JumpServer 页面纳管总览

部署单元应用实例详情的 `processObservation` 是快照的派生观察：`status` 为 `MATCHED`、`NOT_FOUND`、`AMBIGUOUS` 或 `UNKNOWN`，并可包含采集时间、PID、进程启动时间、采集时运行秒数、PID 持有的监听端口和端口采集状态。应用关联依据同环境、主机及进程名称推断；同主机多部署还需唯一端口。仅完整进程采集且未按名称匹配时返回 `NOT_FOUND`，不等同于实时确认进程不存在；历史目录、未采集和歧义不推断无进程。端口不使用声明值或命令行参数补全。目录更新时计算观察，原子保存至数据卷 `catalog-process-observations.json`，绑定目录导入 ID、DevOps 快照哈希和当前版本 ID；展开实例只读取结果。手动更新强制重新计算。后台同步核对规则版本、目录批次、DevOps 哈希及进程证据摘要，输入一致时可重新关联到当前版本并保留原观察时间。尚未核对的版本或目录不一致时显示待确认。

应用环境巡检通过 `POST /api/catalog/environment-check` 接收 `unitId` 和正式环境，通过 `GET /api/catalog/environment-check?id=...` 返回任务阶段、进度事件和报告就绪状态，`GET /api/catalog/environment-check/download?id=...` 下载 Excel。任务固定当前版本与目录范围，执行配置、Nginx、Kong、DNS、进程/JVM、日志、Dubbo 与逐实例 300 秒 TCP；无法确认唯一资产、PID 或启动时间的实例保留 `unresolved`。事件是受限的程序进度信息，不记录原始终端输出；报告保留错误、未解析条目与覆盖限制。任务、Excel、原始 TCP 报告、脱敏配置摘要和原始日志归档保存于数据卷 `checks/<任务ID>/`，重启时未完成条目标记失败，保留已保存结果。报告中的目标服务器历史资源分析仍为 `UNKNOWN`。

应用配置巡检读取数据卷中该应用的配置快照。没有可用清单或所选环境没有可分析的配置时，结果为 `UNKNOWN`，报告保留具体原因。脱敏摘要写入失败时保留已分析的组件和 URL，并继续用已识别的注册中心证据执行 Dubbo 阶段。Dubbo 阶段独立记录结果。缺少已确认的 ZooKeeper 注册中心地址时，注册关系保持 `UNKNOWN`。

环境巡检的 Nginx 覆盖 JumpServer 同版本全部已采集路由（包括 partial 资产），服务器、具有路由记录的进程实例和配置文件计数分别展示；没有路由记录不证明进程没有路由。入口匹配优先读取同版本 API 监测后端应用导出；不可用时回退到按来源版本创建时间排序的最近可用旧导出，按当前巡检端点匹配并使用导出来源版本的进程分类，报告保留来源版本、生成时间及过期限制；成功分析后标为 COMPLETE；缺失导出、身份未确认或未匹配都不能证明没有实际流量。Kong 配置可来自逐网关 Admin 完整缓存（观察时间随结果保留，可能已变化），或首次缺少缓存时的实时查询。Kong 流量分析仅对该次 Admin 观察中存在匹配所选应用端点的正权重 Target、且该 Upstream 的正权重 Target 均属于所选应用端点、路径与其他服务不重叠的无条件普通 Route 进行统计；逐网关列出参与统计的 Target，未匹配网关不读取日志，查询不完整保留未知；只读取定时任务已提交到数据卷的日志缓存，不重复下载。Excel 展示可解析日志最早和最晚时间、最近完整同步时间及按 API、时间、方法、状态码、Referer 域名的聚合，明确包含 OPTIONS。当前路由无法证明历史路由未变化；活动日志的尾部连续性是 `INFERRED`，须等待归档校验；未解析路径、未确认轮转、缺失或损坏文件均保留限制，不将零命中视为无流量。

Kong 定时同步覆盖已确认的四台生产网关 `10.179.4.220`、`10.179.4.73`、`10.58.16.5`、`10.58.6.145`，通过 JumpServer 分块只读；默认每小时 20/50 分触发，最大单网关 256 KiB/s，网关侧使用低 CPU/I/O 优先级，网络并发为 1。任务配置、状态与断点位于数据卷 `kong-log-schedule/`，缓存位于 `kong-access-logs/PRODUCT/`；Settings 的 `定时任务` 页面展示配置、进度和文件。重启后合并补跑，活动日志按 inode、大小及尾部校验增量同步；轮转旧代次隔离，只有本地归档解压前缀摘要一致才清除隔离。归档需连续两次观察稳定至少 120 秒且未观察到 gzip/pigz 进程，按块校验下载，在容器内验证 gzip 并按北京时间记录日分片。分片先持久提交再删除原始缓存文件；默认保留 2 个自然月，支持 1 或 2 个月，过期分片只清理数据卷。异常格式、无法校验、未确认衔接及活动文件保持原样并报告；活动文件若长期不轮转，可能暂时包含超期数据。原始和分片日志可能包含敏感内容，目录及文件权限为 0700/0600。未完成的一次性轮转任务阻止该网关被定时任务重复接管。

页面可按网关人工选择删除数据卷内已登记文件，提交时核对列表版本并与同步和归档分片互斥；历史分片删除后保留其来源索引，未完成归档和活动日志后续可能重新同步。远端目录预览仅经 JumpServer 读取 `/usr/local/kong/logs` 的目录项及元数据，最多返回 1000 项并标示截断和读取错误，不提供远端删除或读取文件内容。

定时任务下载前使用当前配置的保留期（最多 2 个自然月）过滤：带日期的归档以文件名日期为准，其余归档与活动日志使用修改日期，日期无效则不下载。该文件级日期筛选不能证明文件内所有日志记录均在保留期内；本地分片继续按记录时间执行保留。

巡检的 Nginx「已完成」表示对已采集数据的本轮分析已完成，不表示所有资产的原始采集完整；Kong 网关「已完成」表示已读取各网关的完整配置缓存或实时配置；Target 健康状态仍未核验。采集与关联限制保留在 Excel 的核查限制工作表中；读取错误或网关查询失败仍按实际情况标记未完成。

`runtime/kong_rotation_watch.py` 是用户明确要求启动的一次性 Kong 轮转监测工作进程，不属于默认巡检或常驻定时任务。进程每小时通过 JumpServer 检查活动日志身份与新日期归档；确认无 gzip 压缩进程且归档两分钟内未变后，以网关低 CPU/I/O 优先级、最大 256 KiB/s 分块传输，保存断点并在容器内验证 gzip。最终经网关锁写入 `kong-access-logs/PRODUCT/` 并更新缓存清单，状态与临时分块位于数据卷 `checks/kong-rotation-watch/<任务ID>/`。任务状态与文件在重启后保留，但后台进程不会在容器重启后自动恢复，需人工重新启动并核对状态；任务不修改网关文件或轮转配置。

总览基于当前版本快照派生，不回写采集数据。JumpServer 图按授权资产计数，ECS 图按实例计数；两图统计范围不同。使用 JumpServer 资产地址与 ECS 私网 / 公网地址的有效 IPv4 建立双向唯一匹配，未匹配仅表示在当前可见清单中找不到对应地址。地址缺失或格式未识别、多候选、以及本地机房网段与 ECS 证据冲突保留为「关联待确认」；不推断停机或真实纳管状态。本地机房按 `datacenter-networks.ts` 已确认网段识别。

登录分类基于每个资产最新检查：`can_login` 且 `sudoStatus` 为 root / passwordless / password 表示已提权；denied / password_error / sudo_password_error / password_required 表示本次仅普通账号权限；其他提权状态为未知。不可登录和未检查单独显示。ECS 的 Running / Stopped / Starting / Stopping 分别归入运行中、已停止、过渡中，其余状态为未知。ECS 和 JumpServer 的采集时间可能不同，多租户按各切片展示时间，不将根时间视为所有租户时间。

### `Process`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `pid` | `number` | 是 | 进程 ID |
| `ppid` | `number` | 是 | 父进程 ID |
| `user` | `string` | 是 | 运行用户 |
| `name` | `string` | 是 | `comm` |
| `kind` | `string` | 是 | 采集器识别类型 |
| `startedAt` | `string` | 是 | UTC ISO-8601 启动时间 |
| `elapsedSeconds` | `number` | 是 | 采集时已运行秒数 |
| `command` | `string` | 是 | 完整命令；敏感参数已脱敏 |
| `ports` | `number[]?` | 条件 | 当前版本仅保存 `ss` 直接观察到此 PID 持有的 TCP 监听端口，不包含推断候选；旧快照沿用原采集口径 |
| `inferredPorts` | `{port, address, protocol: "tcp", confidence: "INFERRED", basis}[]?` | 条件 | 实测监听 Endpoint 的唯一进程候选，未直接核验 FD/inode 所有权；与 `ports` 分开保存、显示及搜索，不用作直接 PID 证据 |

服务器进程页面对指定的运维、监控和系统辅助进程做展示过滤（包括 tuned、salt-minion、AliYunDunMonitor、AliYunDun、AliYunDunUpdate、systemd-journald、cloudmonitor wrapper、指定的 cloudmonitor Java 应用、aliyun-service、rsync daemon、lvmetad、haveged、snmpd、Postfix master/qmgr/pickup、process-exporter 和 node_exporter）。过滤依据可执行文件及必要的命令参数，不改变原始采集、其他查询或端口证据；整机 CPU 差异判断仍计入隐藏的非系统进程。系统进程标记基于有限规则，未标记不证明一定是业务进程。

服务器进程详情从 Java 启动命令的 JVM 参数中提取 `-Xms` 和 `-Xmx`，显示采集时 RSS（MiB）及 RSS / Xmx 百分比。只使用命令中明确给出的有效 Xmx，不推测 JVM 默认值；未识别、缺少 RSS 或非 Java 进程的比值显示为未知。RSS 包含堆外内存，因此比值可以超过 100%；Nginx worker 合并行不代表单一进程，不展示其 RSS。

JVM 堆分析在数据卷 `/data/jvm/dumps/<应用ID>_<应用名>/<YYYY-MM-DD>/<任务ID>.hprof.gz` 保留校验成功的压缩转储，日期按北京时间生成。报告 `dump.archivePath` 和 `dump.application` 记录位置与应用归属。按同版本部署主机和进程名称线索匹配，唯一候选为 `INFERRED`。多候选或未知保留 `AMBIGUOUS` / `UNKNOWN`，以 `<IP>_<进程ID>` 命名归档目录。应用名仅作安全路径字符转换。后续分析失败或取消时保留已归档转储，任务结束时清理目标服务器临时文件、未校验文件、解压文件及 MAT 索引。归档由操作人员手动删除，文件可能包含敏感堆数据。

JVM 分析的 `POST /api/settings/application-jvm` 可选 `dumpMode`，默认为 `all`。`live` 需同时提供 `confirmFullGc: true`，执行前复核进程启动标识。任务的 `dumpMode` 与报告的 `dump.mode` 记录采集方式。`runtime.flags` 保存从 `jcmd VM.flags` 读取的生效参数。`runtime.dumpGc` 保存 `live` 转储前后的 `jstat` 样本及 Full GC 次数和累计耗时差值。`status` 区分观察到一次、观察到多次、未观察到、计数不可比较与进程身份未确认。缺失指标省略。前后样本是转储附近的运行时占用，MAT 堆对象统计使用单独口径。旧报告可缺少这些可选字段。

部署单元的 `POST /api/catalog/devops-jvm` 按目录应用身份和所选正式环境实时读取 DevOps 的全部部署实例及各自配置表单，`action=preview` 返回实例前后值和配置摘要 token，`action=apply` 重新读取并核对摘要后逐实例更新、回读；失败或结果不确定时停止后续实例并分别报告。使用 DevOps 原页面的整表 JSON 提交格式，仅替换 Xms 起始大小及 Xmx，原样保留其他属性和 Xms 后缀。可选 Java 8 GC 参数要求明确的日志绝对路径，保留已有参数，冲突时拒绝；该路径可由已识别且一致的进程 JAR 路径推测，未识别的实例不阻止建议，但不代表各实例目录已核验。成功实例写入调整历史，DevOps 配置需重新部署才能生效；采集的运行时参数不被改写。由于上游未验证提供条件更新，并发检查不能消除竞争。

堆缩容建议规则版本 2 仅以 Full GC 后堆用量的 2 倍、3 倍分别计算 Xms、Xmx，按当前 Xmx 决定的档位向上取整，不超过当前对应配置，Xms 还受候选 Xmx 限制；回收前用量仅用于样本有效性校验及展示。仅针对完成且同一进程观察到一次 Full GC 的有效样本生成。旧报告展示时按当前规则重算，不改写其保存的原建议与采样；结果是单次采样的灰度候选，不保证覆盖峰值。

已完成且包含可比较 Full GC 样本的 `report.json` 保存可选 `heapSizing`，包含规则版本、来源任务和完成时间、当前及拟调整 `Xms/Xmx`、计算用量和取整档位，容量单位均为字节。`GET /api/settings/application-jvm?asset=<资产ID>&pid=<PID>` 按资产、PID 和进程启动时间恢复最近任务及最近有效 `recommendation`。当前快照缺少该进程或请求带 `history=1` 时，返回只读历史结果并设置 `historical: true`。失败、取消和无有效样本的任务不会覆盖此前有效建议。旧任务可用原快照核对进程启动时间，证据齐全的旧报告可在读取时补存建议。原有按任务 ID 查询仍可用。

“服务器与进程”的可登录列表支持导出 Excel：服务器清单和进程明细覆盖当前全局筛选后的全部分页，不受单台进程详情的展开状态、分类标签、搜索或分页影响。明细采用默认可见的非系统进程及相同展示过滤，Nginx worker 沿用页面合并口径；监听端口的推断标记、容器分类推断标记和采集状态保留。系统进程告警可出现在服务器分类中，但不纳入默认进程明细。

导出的 ECS 名称、实例 ID、租户和到期时间仅取 JumpServer 与 ECS 地址双向唯一匹配的实例；未确认时实例名称为“—”。进程应用 ID/名称由当前资产地址及唯一匹配实例的内公网地址，与 DevOps 各环境部署声明和进程名称规则关联；若直接观察到进程监听端口且部署端口已知，则要求端口吻合。多个候选无法唯一确认时保留未知，容器或 Pod 进程不据此强行关联。服务器部署应用按整台服务器的非系统、非过滤进程匹配结果按应用 ID 去重，不受页面全局进程搜索或运行时间筛选影响；这是可识别的观察数量，不表示全部实际部署。部分采集时已匹配数仍是不完整的下限，无匹配时数量为未知。

### `AppPort`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `app` | `string` | 是 | 应用名；Java 取 `-Dappid` / `-Dspring.application.name` / jar 名，其他取 `kind` |
| `kind` | `string` | 是 | 采集器识别的进程类型（Nginx / Java / Redis ...） |
| `port` | `number` | 是 | 监听端口 |
| `addresses` | `string[]` | 是 | 绑定地址（去括号；`*` 表示全部接口） |
| `pids` | `number[]` | 是 | 占用该端口的进程 PID |
| `candidatePids` | `number[]?` | 条件 | PID 不可见时的推断候选；不写入 `pids`。不同候选集合或依据的监听记录分别保留，不能只按端口合并归属 |
| `ownershipConfidence` | `string?` | 条件 | INFERRED（唯一候选）/ AMBIGUOUS（多候选或依据冲突）/ UNKNOWN（无候选）；只说明进程归属，端口监听本身仍是直接观察 |
| `basis` | `string?` | 条件 | socket UID、启动参数或服务角色等匹配依据；UID 优先使用同一 `ss` 监听行的 `uid:`，不覆盖直接观察到的 PID |

无 root 时仍采集主机 TCP 监听端口，PID 不可见的端口保留为 `未知进程`（`pids=[]`），不因进程列表为空而跳过。共享 UID 本身不足以识别服务角色；仅有 root UID 也不生成进程候选。RabbitMQ 的 `5672/15672/25672` 仅在 socket UID 一致、命令为 `beam.smp ... -s rabbit boot` 的主进程候选唯一时加入 `inferredPorts`；同 UID 的 EPMD / Erlang 辅助进程不因此获得这些端口。多个 RabbitMQ 主进程保留 AMBIGUOUS；缺少 UID 时不按常用端口强配 RabbitMQ。此处不执行协议握手，不查询容器网络空间，容器内部监听不能从宿主机发布端口强行关联。页面同时展示服务器端口清单与进程推断标记。

### `DockerInventory`

`status` 为 `complete`、`partial`、`failed` 或 `not_available`；失败和未采集不代表没有容器。通过 JumpServer 登录后的 Docker CLI 只枚举运行中容器，定向读取容器 ID、名称、配置镜像、init 宿主机 PID、运行时 Path/Args 和端口配置，不读取环境变量或完整 inspect。每个 `containers[]` 包含 `id`、`name`、`image`、`initPid`、`command`、`ports[]`；命令按敏感参数规则脱敏，不能还原原始 docker run / Compose 命令。端口项为 `{containerPort, hostIp, hostPort}`，容器端口含协议；宿主机端口为空表示未发布。这些是 Docker 配置，不证明进程实际监听；init PID 也不代表容器内所有业务进程。需要有权访问目标服务器的 Docker daemon，容器变化和权限不足可能导致部分或失败。

进程列表使用同次采集中的 init PID 和父子进程关系展示容器名称、镜像及启动命令；Docker 代理仅在命令中的协议、宿主机地址与端口、容器端口和唯一容器发布配置完全一致时展示对应容器，并标注端口映射推断。子进程归属也标注为进程树推断。进程与容器采集并非原子操作，不能据此断言当前状态或将 Docker 代理视作业务进程；候选不唯一时不关联。容器信息不直接用于关联 DevOps 应用。

服务器进程列表对无法直接识别的容器 init 进程，以及唯一匹配容器发布配置的 Docker 代理，可根据容器启动命令或已知镜像名推断组件分类，并标注“容器推断”；代理行同时标明“Docker 端口代理”。这不确认该 PID 的实际服务角色，也不对容器子进程继承此分类。

进程列表对有容器关联的行提供「容器信息」入口。页面通过 `POST /api/settings/container-info` 读取信息，参数为资产 ID、PID、当前快照中的完整容器 ID 及 `action: info | refresh | browse`。`info` 优先返回数据卷 `checks/container-info/<身份哈希>.json` 的缓存；没有缓存时实时采集，`refresh` 强制重新采集。缓存身份包含资产 ID、PID、快照进程启动时间和容器 ID，不按快照版本失效；响应 `cacheHit` 表示是否使用缓存，`observedAt` 保留实际采集时间。刷新失败保留旧缓存；缓存文件权限为 `0600`。实时采集重新核验所选进程及容器进程树，代理额外核验 Docker TCP 发布映射和唯一监听进程。信息返回镜像名称及 ID、容器 ID、init PID、关联依据及 `mounts[]`（`type`、`name`、`source`、`destination`、`readWrite`、`driver`、`propagation`）；只读取指定字段，不读取 Docker 环境变量。`bind` 和 `volume` 归为持久化挂载，其他类型单独展示，不以无挂载证明应用没有其他存储。

`browse` 必须同时提交挂载索引、原来源与目标路径、相对于挂载根的路径；文件列表不缓存，在读取前后实时核验进程、容器和挂载身份，变化时拒绝返回。只按需列出宿主机挂载源的直接子项，每页最多 200 项，支持前后翻页，包含名称、文件类型、大小和修改时间，不读取内容，不跟随符号链接；挂载源本身是文件时列出该文件。权限不足、容器停止、代理或路径不唯一时保留错误，不推断空目录。该功能不修改原始采集快照。

### `Route`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `domains` | `string[]` | 是 | `server_name` |
| `listen` | `string[]` | 是 | `listen` 指令参数 |
| `uri` | `string` | 是 | `location` URI；非 location 为空 |
| `directive` | `string` | 是 | `proxy_pass`、`fastcgi_pass` 等；静态/其他为 `static/other`，访问控制声明为 `access_control` |
| `target` | `string` | 是 | 原转发目标；`static/other` 时为由 `alias`/`root` 解析出的静态目录（如 `/var/www/webapps/tc-fostay`），无 alias/root 或旧快照为空；`access_control` 时保留原声明如 `deny all`，不表示已核验实际访问结果 |
| `upstream` | `string` | 是 | upstream 名称或直接目标 |
| `instance` | `string` | 是 | 运行中的 Nginx 可执行文件 |
| `backends` | `Backend[]` | 是 | upstream 展开后的后端 |
| `context` | `string` | 是 | `http` / `stream` |

`Backend`：`{ host: string, port: string | null, resolution: 'ip' | 'hostname' | 'dynamic' | 'unix' }`。

JumpServer 路由详情可在同一批次替换及移除 HTTP `proxy_pass` 引用的命名 upstream 中一个或多个显式 IPv4:端口成员。页面展示 `location` 来源和 upstream 定义文件。预览、执行从当前快照验证路由和旧成员，并按同一 Nginx 实例在配置归档和实时 `nginx -T` 中复核唯一定义，预览列出全部行差异及实时磁盘配置中识别到的静态引用。确认时重新验证版本、文件摘要、整批成员、最终地址是否重复及引用范围，变更后须至少保留一个成员。归并后的定义文件备份一次并原子写入，保留其余成员、指令参数和 `proxy_pass` 引用。整批通过一次 `nginx -t` 后请求一次 reload，校验失败时还原整份备份并跳过 reload。无法定位唯一声明的配置保留原因。审计日志 `nginx-change-log.jsonl` 记录路由来源、实际修改文件和整批行差异，移除成员的 `new` 为 `null`。

### 原始 Nginx 配置归档

DNS 域名详情仅在展开时读取归档，同一页面按配置版本和资产复用请求结果。归档读取检查版本为 `ready` 且资产属于该版本，不重新执行整份版本完整性校验；归档、来源版本和资产身份仍是证据，不修改原始数据。

每个可采集资产保存为 `versions/<version>/nginx-configs/<sha256(assetId)>.json`。

| 字段 | 类型 | 说明 |
|---|---|---|
| `assetId` | `string` | JumpServer 资产 ID |
| `collectedAt` | `string` | 与 `inspection.checkedAt` 一致 |
| `files` | `ConfigFile[]` | 原始配置文件 |

`ConfigFile`：

| 字段 | 类型 | 说明 |
|---|---|---|
| `path` | `string` | 远端配置文件绝对路径 |
| `instance` | `string` | 使用的 Nginx 可执行文件 |
| `content` | `string` | UTF-8 解码文本，失败字符替换 |
| `base64` | `string` | 精确原始字节 Base64 |
| `bytes` | `number` | 原始字节数 |

### 样本

```json
{
  "id": "f5f90b74-cbdf-40a1-8c79-fd943ba75053",
  "hostname": "121.58.110.120_pos1",
  "ip": "121.58.110.120",
  "os": "CentOS",
  "platform": "Linux",
  "inspection": {
    "checkedAt": "2026-09-20T02:00:00+00:00",
    "loginStatus": "can_login",
    "reason": "",
    "account": "folidev",
    "sudoStatus": "password",
    "processStatus": "complete",
    "processes": [{
      "pid": 1234,
      "ppid": 1,
      "user": "root",
      "name": "nginx",
      "kind": "Nginx",
      "startedAt": "2026-09-01T00:00:00+00:00",
      "elapsedSeconds": 172800,
      "command": "nginx: master process /usr/sbin/nginx -c /etc/nginx/nginx.conf"
    }],
    "appPorts": [
      { "app": "Nginx", "kind": "Nginx", "port": 80, "addresses": ["0.0.0.0"], "pids": [1234] },
      { "app": "fosun_cashier", "kind": "Java", "port": 7084, "addresses": ["::"], "pids": [384] }
    ],
    "nginxStatus": "complete",
    "nginxRoutes": [{
      "domains": ["api.example.internal"],
      "listen": ["443", "ssl"],
      "uri": "/v1/",
      "directive": "proxy_pass",
      "target": "http://app_backend",
      "upstream": "app_backend",
      "instance": "/proc/1234/exe",
      "backends": [{ "host": "10.179.1.10", "port": "8080", "resolution": "ip" }],
      "context": "http"
    }],
    "configurationCount": 1,
    "configurationVersion": "20260920-020000-000000",
    "warnings": [],
    "attempts": []
  }
}
```

## 9. `/resources` 宽表

宽表不是落盘 JSON，而是 `resource-comparison.ts` 在构建/运行时把 DevOps、ECS、JumpServer、Codeup、DNS、EIP、NAT、CLB 聚合成 `ResourceRow[]`。当前 checked-in 数据计算结果为 610 个唯一 IP。

### `ResourceRow`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `ip` | `string` | 是 | 归一化后的唯一键；非 IPv4 原样保留 |
| `resourceType` | `string` | 是 | 阿里云 / 阿里云 CLB / 阿里云 EIP / NAT 映射 / CLB 后端 / DNS 记录 / 公司机房 / 空字符串 |
| `classificationConflict` | `boolean` | 是 | 多来源资源类型分类冲突 |
| `cloudInstanceIds` | `string[]` | 是 | 匹配到的 ECS 实例 ID |
| `clbInstanceIds` | `string[]` | 是 | 匹配到的 CLB 实例 ID |
| `projectNames` | `string[]` | 是 | ECS 资源组名 |
| `jumpGroups` | `string[]` | 是 | JumpServer 节点 path |
| `associations` | `Association[]` | 是 | DevOps 应用/环境与 Codeup 仓库关联 |
| `references` | `{ label, href }[]` | 是 | 可点击证据链接 |
| `searchTerms` | `string[]` | 是 | 参与搜索的域名、状态、类型等 |
| `sources` | `Sources` | 是 | 七个来源命中布尔值 |
| `otherManagedIps` | `string[]` | 是 | 同 ECS 实例但本 IP 未纳管时的其他已纳管 IP |

### `Association`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `key` | `string` | 是 | `appId/env/port/git` JSON 数组字符串 |
| `appId` | `string` | 是 | DevOps 应用 ID |
| `name` | `string` | 是 | 应用名 |
| `env` | `string` | 是 | TEST / SIMULATION / PRODUCT |
| `port` | `string` | 是 | 端口；可为空 |
| `git` | `string` | 是 | 规范化 Git URL；可为空 |
| `gitLink` | `string` | 是 | 展示链接；可为空 |
| `codeGroup` | `string` | 是 | Codeup 组名；可为空 |
| `pushIn` | `string` | 是 | 最近发布时间；可为空 |

### `Sources`

| 字段 | 类型 | 说明 |
|---|---|---|
| `devops` | `boolean` | DevOps 部署 IP |
| `aliyun` | `boolean` | ECS 私网/公网 IP |
| `jumpserver` | `boolean` | JumpServer 资产 IP |
| `eip` | `boolean` | EIP 记录 IP |
| `nat` | `boolean` | NAT 外网或 DNAT 内部 IP |
| `dns` | `boolean` | DNS A/AAAA 地址 |
| `clbBackend` | `boolean` | CLB 后端 IP |

### 样本

```json
{
  "ip": "10.179.2.11",
  "resourceType": "阿里云",
  "classificationConflict": false,
  "cloudInstanceIds": ["i-uf62pf615c0j8odiufrk"],
  "clbInstanceIds": [],
  "projectNames": ["商旅"],
  "jumpGroups": ["Default / VPC_kuyi / UAT", "Default / VPC上海 / UAT"],
  "associations": [{
    "key": "[\"1865\",\"TEST\",\"8098\",\"https://code.aliyun.com/foliday/tims-uaa.git\"]",
    "appId": "1865",
    "name": "cat",
    "env": "TEST",
    "port": "8098",
    "git": "https://code.aliyun.com/foliday/tims-uaa.git",
    "gitLink": "https://code.aliyun.com/foliday/tims-uaa.git",
    "codeGroup": "",
    "pushIn": ""
  }],
  "references": [],
  "searchTerms": [],
  "sources": {
    "devops": true,
    "aliyun": true,
    "jumpserver": true,
    "eip": false,
    "nat": false,
    "dns": false,
    "clbBackend": false
  },
  "otherManagedIps": []
}
```

## 统计与质量口径

当前 checked-in 数据经 `/resources` 计算后的汇总：

- 唯一 IP：610
- DevOps IP：145；ECS/阿里云 IP：265；JumpServer IP：415
- JumpServer 比较范围：337；未匹配 JumpServer：157
- DevOps 未匹配 JumpServer：30；阿里云未匹配 JumpServer：140
- 公司机房 `10.58.0.0/16`：153；位置未知：147
- 同 ECS 实例存在其他已纳管 IP：20

注意事项：

1. 所有数据均为静态快照，不表示实时状态。
2. DNS 的暂停记录、CNAME 和外部目标不会推断为当前生效链路；A/AAAA 地址才进入宽表。
3. EIP 是 2026-06-26 静态 CSV 导出，绑定关系不代表实时状态。
4. NAT、CLB 的空占位只说明当前 checked-in `lib` 文件不可用，不代表采集器不支持。
5. Nginx 原始配置归档按资产 ID SHA-256 命名；采集过程中不保存终端 transcript、密码、Cookie。

---

# 10. Topology Graph Schema

> 本节描述 Application Atlas 在原始快照和 `/resources` 宽表之上的统一拓扑模型。
> 原始快照仍然是事实来源；Topology 不取代原始 Schema，而是为路径查询、架构图和风险分析提供统一图模型。

## 10.1 设计目标

Topology 层主要解决：

1. 将 DNS、EIP、NAT、CLB、ECS、JumpServer、Nginx、DevOps、Repository 串成统一链路。
2. 支持 Domain → Application 等 Graph Traversal。
3. 保留每条关系的 evidence 与 confidence。
4. 不因缺失数据而伪造关系。
5. 为 Risk Analyzer 和 Architecture Renderer 提供稳定输入。

## 10.2 Graph 根对象

建议结构：

```ts
interface TopologyGraph {
  generatedAt: string;
  nodes: TopologyNode[];
  edges: TopologyEdge[];
  stats: {
    nodeCount: number;
    edgeCount: number;
    ambiguousEdges: number;
    unresolvedNodes: number;
  };
}
```

## 10.3 Node 通用结构

```ts
interface TopologyNode {
  id: string;
  type: NodeType;
  name?: string;
  environment?: "TEST" | "SIMULATION" | "PRODUCT";
  attributes?: Record<string, unknown>;
  evidence?: Evidence[];
  observedAt?: string;
}
```

第一阶段 `NodeType`：

```text
DOMAIN
EIP
NAT_GATEWAY
DNAT_RULE
CLB
CLB_LISTENER
SERVER_GROUP
HOST
ENDPOINT
NGINX_ROUTE
UPSTREAM
APPLICATION
DEPLOYMENT
REPOSITORY
```

后续可扩展：

```text
SYSTEM
VPC
ZONE
CERTIFICATE
DATABASE
REDIS
MQ
K8S_SERVICE
POD
```

## 10.4 Edge 通用结构

```ts
interface TopologyEdge {
  id: string;
  from: string;
  to: string;
  type: EdgeType;
  environment?: "TEST" | "SIMULATION" | "PRODUCT";
  evidence: Evidence[];
  confidence: "EXACT" | "INFERRED" | "AMBIGUOUS" | "UNKNOWN";
  observedAt?: string;
  attributes?: Record<string, unknown>;
}
```

建议的 `EdgeType` 包括：

```text
RESOLVES_TO
CNAME_TO
BOUND_TO
HAS_DNAT_RULE
FORWARDS_TO
HAS_LISTENER
ROUTES_TO
HAS_SERVER_GROUP
SERVED_BY
USES_UPSTREAM
HAS_DEPLOYMENT
LISTENS_ON
ON_HOST
BUILT_FROM
CONTAINS
```

## 10.5 Evidence

所有推断或关联关系必须能够追溯来源。

建议：

```ts
interface Evidence {
  source:
    | "devops"
    | "codeup"
    | "dns"
    | "eip"
    | "nat"
    | "ecs"
    | "clb"
    | "jumpserver"
    | "nginx"
    | "derived";
  sourceId?: string;
  file?: string;
  field?: string;
  value?: string;
  note?: string;
}
```

原则：

- `EXACT` 也应尽量保留 evidence。
- `INFERRED` / `AMBIGUOUS` 必须有 evidence。
- 不允许为了让图连通而创建无法解释来源的 edge。

## 10.6 Confidence

统一使用：

| 值 | 含义 |
|---|---|
| `EXACT` | 原始数据直接给出，或多个来源通过稳定唯一键精确匹配 |
| `INFERRED` | 由可信规则推断，但不是原始来源直接声明 |
| `AMBIGUOUS` | 有多个合理候选，无法唯一确认 |
| `UNKNOWN` | 关系或状态无法确认 |

Path confidence 建议采用“最弱边决定整条路径”的规则。

## 10.7 HOST

`HOST` 是逻辑主机，不应机械拆成 ECS Host、JumpServer Host、DevOps Host 三套节点。

应尽量把：

- ECS instance
- JumpServer Asset
- DevOps Deployment IP

归并成同一个逻辑 Host，并将各来源信息放入 attributes / evidence。

建议属性：

```ts
{
  ips: string[];
  hostname?: string;
  ecsInstanceId?: string;
  jumpserverAssetId?: string;
  region?: string;
  zone?: string;
  cpu?: number;
  memoryGiB?: number;
  os?: string;
}
```

## 10.8 ENDPOINT

Endpoint 是拓扑中最重要的关联实体之一。

身份应尽量包含：

```text
IP + Port + Protocol
```

建议 ID：

```text
endpoint:<ip>:<port>:<protocol>
```

例如：

```text
endpoint:10.179.1.10:8080:tcp
```

Endpoint 用于连接：

- DevOps Deployment
- Nginx Backend
- CLB Backend
- NAT / DNAT target
- Host

只有 IP、没有 Port 的数据不能随意绑定到某一个 Application；当 Host 上存在多个候选应用端口时，应使用 `AMBIGUOUS` 或保持 unresolved。

## 10.9 APPLICATION 与 DEPLOYMENT

建议关系：

```text
APPLICATION
  --HAS_DEPLOYMENT-->
DEPLOYMENT
  --LISTENS_ON-->
ENDPOINT
  --ON_HOST-->
HOST
```

Deployment 至少应保留：

- appId
- env
- deploy id
- IP
- port
- branch
- repository
- publish state
- observedAt

## 10.10 DNS

Topology 与 `/resources` 宽表的处理方式不同。

宽表可以只让 A/AAAA IP 进入 IP 汇总；Topology 应保留 CNAME：

```text
DOMAIN
  --CNAME_TO-->
DOMAIN
```

A/AAAA：

```text
DOMAIN
  --RESOLVES_TO-->
IP / EIP / Endpoint-related node
```

外部 CNAME 或无法继续解析的目标可以保留：

```text
external = true
unresolved = true
```

不应直接丢弃。

## 10.11 NAT / DNAT

NAT 关系必须保留端口与协议：

```text
External Endpoint
  --FORWARDS_TO-->
Internal Endpoint
```

例如：

```text
47.117.144.217:443/TCP
  →
10.179.6.15:443/TCP
```

不能退化成：

```text
47.117.144.217 → 10.179.6.15
```

否则同一 IP 的多个服务会被错误合并。

## 10.12 CLB

建议结构：

```text
CLB
  --HAS_LISTENER-->
CLB_LISTENER

CLB_LISTENER
  --ROUTES_TO-->
SERVER_GROUP

SERVER_GROUP
  --FORWARDS_TO-->
ENDPOINT
```

七层规则的 domain / path 应作为 Listener/Rule 的 attributes 或独立 Rule 节点保留。

Risk Analyzer 后续可利用 ServerGroup 的实际 distinct Host / Endpoint 数量判断后端单点。

## 10.13 Nginx

根据 `nginxRoutes` 建模：

```text
DOMAIN
  --SERVED_BY-->
NGINX_ROUTE

NGINX_ROUTE
  --USES_UPSTREAM-->
UPSTREAM

UPSTREAM
  --FORWARDS_TO-->
ENDPOINT
```

Route 建议保留：

- domains
- listen
- uri
- directive
- target
- upstream
- context
- Nginx host / asset
- configurationVersion
- file（兼容旧拓扑）及 files（同一路由对应的所有已采集配置文件路径；缺失时为空）
- `attributes.recordedBackends`（可选）保留该路由自身采集到的后端。请求查询按实际命中的路由取后端；旧图的同名直连主机端口可用该路由的字面量 `proxy_pass` 校验。命名 upstream 的成员端口保留配置口径，无法区分的端口保留歧义。

请求链路可在数据卷的 `topology/<拓扑版本>/private-dns-confirmations.json` 使用来源主机级 DNS 查验结果。每条包含 `sourceAssetId`、`hostname`、`zoneId`、`ip` 和 `observedAt`。命中的 Nginx 路由必须属于该资产，且该拓扑来源版本必须保留唯一匹配的启用 PrivateZone A/AAAA 记录。符合条件的内部查询优先使用已观察到的地址，保留快照和查询时间，目的资源关联为推断。此记录仅用于该版本的请求链路；入口 DNS 和通用拓扑边仍使用公网视图。

## 10.14 Repository

建议：

```text
APPLICATION
  --BUILT_FROM-->
REPOSITORY
```

如果 DevOps 与 Codeup 之间存在无法唯一确认的 repository match，应保留原始 match 结论，不应强制 EXACT。

## 10.15 SYSTEM（规划）

当前采集 Schema 没有稳定 System 主数据。

后续建议增加：

```text
SYSTEM
  --CONTAINS-->
APPLICATION
```

System → Application 关系优先使用人工维护或明确主数据，命名规则、Codeup group 等只能作为辅助推断。

建议属性：

```text
name
businessDomain
owner
criticality
```

## 10.16 Path Explorer 输出建议

```ts
interface TopologyPath {
  startNodeId: string;
  endNodeId?: string;
  nodes: TopologyNode[];
  edges: TopologyEdge[];
  confidence: "EXACT" | "INFERRED" | "AMBIGUOUS" | "UNKNOWN";
  hops: number;
  status: "RESOLVED" | "UNRESOLVED";
  stoppedAt?: string;
  reason?: string;
  warnings: string[];
}
```

第一阶段查询：

```text
Domain → Application
Application → Domain
Application → Host
Host → Application
Domain → Endpoint
```

要求：

- 返回完整 path
- 支持 environment filter
- 防止 cycle
- 支持 maxDepth
- 保留 unresolved path
- 多候选 lookup 不得随机选择
- traversal 应基于 graph index，而不是每次扫描全部 edges

## 10.17 Risk Analyzer 首批规则

| 规则 | 基础判定 |
|---|---|
| Application 单点 | PRODUCT Application 的 distinct Host = 1 |
| 同主机伪 HA | Deployment > 1 且 distinct Host = 1 |
| 同 AZ 风险 | distinct Host > 1 且 distinct Zone = 1 |
| CLB Backend 单点 | ServerGroup 的有效 distinct Host / Endpoint = 1 |
| Nginx 单点 | 关键 Domain 链路只有一个入口 Nginx Host |
| 服务器共用 | 单 Host 承载多个 PRODUCT Application |
| Topology Gap | 预期链路无法遍历到 Application |
| Stale / Unknown | 关键 evidence 过旧、采集失败或 confidence 不足 |

## 10.18 数据质量与时间

所有 Node / Edge 应尽量有：

```text
observedAt
```

分析时区分：

```text
NOT_FOUND
UNKNOWN
STALE
```

例如：

- `nginxStatus = not_running` 可以支持“不存在运行中 Nginx”的判断。
- `loginStatus = cannot_login` 只能说明无法确认，不应判断为“没有 Nginx”。
- 静态 CSV / 历史导出不能被当成实时事实。

## 10.19 Topology Builder 校验建议

至少检查：

- duplicate node id
- duplicate edge id
- edge 引用不存在的 node
- endpoint identity / format 异常
- deployment 缺少 endpoint
- 理论可归属 Host 的 endpoint 未归属 Host
- ambiguous edge 数量
- unresolved node / path 数量

# 11. 单应用运行核验报告

核验数据与采集快照、Topology 分开保存，不覆盖 `Inspection` 或自动生成拓扑边。

- 启动：`POST /api/settings/application-check`，参数 `{ asset, pid, environment, duration }`。`environment` 可省略，由实时目标进程、监听端口与部署匹配自动识别；显式传入时为 `TEST / SIMULATION / PRODUCT`，`duration` 为 10–300 秒；目标 PID 必须存在于当前版本的目标资产快照中，执行前重新验证启动时间。
- 查询：`GET /api/settings/application-check?id=<task-id>`；省略 ID 返回最近一次任务。
- 取消：`POST /api/settings/application-check/cancel`，参数 `{ id }`。
- 存储：`${ENVSCOPE_DATA:-/data}/checks/<task-id>/job.json`、`report.json`；`checks/latest.json` 保存最近任务。文件权限为 `0600`。

响应为 `{ job, report }`，执行中 `report` 可为空。任务/报告状态为 `running`（仅任务）、`complete`、`partial`、`failed`、`cancelled`。容器重启把运行中任务标为 `failed`。

任务新增可选实时进度字段：`updatedAt` 为最近一次活动上报时间；`progress` 包含 `samplingStartedAt / samplingFinishedAt`（采样窗口起止）、`samples`（已返回的目标有效帧数）、`elapsedSeconds`（最近一批返回时的采样耗时）、`lastObservedAt`、`upstream / downstream`（当前已观察的连接数）。`activities[]` 按目标机或对端资产保留最新活动 `{ key, scope: target | peer, serverIp, phase, stage, updatedAt, samples? }`；`events[]` 保留最近 60 条安全活动记录 `{ at, key, scope, serverIp, message }`。仅记录程序生成的阶段说明与统计，不保存终端原文、命令或凭证；随 `job.json` 在原数据卷持久化，旧任务可缺少以上字段。页面每 2 秒读取进度、每秒更新本地耗时，明确区分采样窗口计时、已返回帧数和最终有效观察覆盖；等待较久及同步中断会提示，取消、失败、容器重启保留已有记录。进度统计不改变报告证据或归属置信度。

失败报告附带 `error: { stage, code, exitCode, message, diagnostics[] }`。`stage` 区分登录、目标探针、对端探针与 worker；`exitCode` 未知时为 `null`。诊断只保存已识别的安全错误分类，不保存原始终端输出或 stderr。后台内部异常也生成失败报告，避免只有笼统状态而无法定位原因。

只读 socket 探针等待终端返回的单次上限为 35 秒，实际终端超时后关闭会话，不在已失步会话上重试；仍可同步的兼容终端至多重试一次。超时返回 `SOCKET_PROBE_TIMEOUT` 及对应探针阶段，不包含原始异常内容。部分失败报告保留最后一次有效采样和目标进程身份，失败等待不计入额外观察覆盖；尚无有效采样时为 `0`。页面不重复展示已在错误块中出现的错误和诊断。探针不使用旧 `iproute2-ss130716` 不支持的 `-H`，解析器兼容带表头输出。

正式 socket 会话把探针脚本及长过滤参数分段写入私有远端临时目录：先 gzip 压缩再 Base64 编码，每段最多 768 字符，每段作为独立短命令发送，在远端解码并校验原文 SHA-256，文件权限为 `0600`。相同脚本和参数在同一会话内复用，稳态采样只发送短执行命令；未通过校验的内容不会执行，会话关闭时清理目录。避免每次交互输入整段长脚本或嵌套引号；完整 Endpoint 与源端口匹配条件保持不变。非缓存执行路径仍兼容按 512 字符分段转义的参数。

目标会话初始化在观察计时开始前完成，任务总耗时还包含登录、初始化与配置核对；对端初始化前仍有发现空档。显式传输/校验失败使用 `PROBE_UPLOAD_FAILED`、阶段 `socket_probe`，不作为 TCP 连接失败或没有连接的证据。

快速批次在发送下一条命令前、收到结束标记后，均等待交互 Shell 的命令提示符就绪；结束标记不等同于交互终端已准备接收下一条输入。该行为仅由 socket 探针显式启用，其他终端调用维持原有默认行为，等待仍计入单次 35 秒上限。

正式检测采用 `ss-batched-polling`：每次在远端连续采集最多 5 帧，目标周期为 0.2 秒；按上一次查询开始时间扣除查询耗时后等待，默认批次之间不再额外等待 2 秒。累计约 5 秒后不再开始下一帧，已开始的只读查询仍按原有超时上限执行。每帧保留独立 socket、字节计数、PID 启动计数和观察时间，不以批次最后一帧覆盖短连接。进程元数据只在同一短批次、启动计数、executable 和网络空间均未改变时复用，并以版本引用对应每帧；长命令行元数据每批只在采样完成后传输一次，避免阻塞逐帧观察。目标与对端仍为异步采样，短于实际间隔的连接和对端启动前的连接可能漏采。

目标端不再通过 `ss -p` 扫描全机进程：使用所选 PID 的 `/proc/<pid>/fd` 在枚举前后的 socket inode 交集，与同一帧 `ss -antnie` 结果关联，监听端口也从该帧提取。`coverage.targetOwnershipMethod = "proc-fd-inode"`；目标端 `pids` 表示已核验的所选 PID，不声明共享 socket 的完整进程所有者清单。无法读取文件描述符时显式失败，不当作没有连接。对端仍检查实时 socket/PID；两端 socket cookie 或 inode 不可跨机器互相比较。

探针仅回传原有报告所需的 socket 行、`bytes_acked` 和 `bytes_received`，省略未使用的 TCP 内部统计以减少终端传输；字节差值、缺失计数为未知等语义不变。文件描述符枚举期间有条目消失或不可读时保留已验证交集并警告；整个目标目录不可读时失败。

对端先按已观察连接的完整反向五元组定向采样，再交替按服务 Endpoint 和客户端 IP 预采样，以保留后续发现短连接的机会。Docker 目标同时查询已核验的宿主机发布 Endpoint；转发归属仍为推断。最终归属始终检查完整客户端端点和观察窗口。每台对端最多缓冲 2000 条 socket 观察，单帧最多接收 400 条记录；缓冲区按完整端点索引，匹配保留源端口及协议。PID 不能从另一个连接复制到本条连接。目标采样中的前后缺失帧限制连接的可能存续窗口，窗口外的对端观察不作为归属依据；同一五元组在时间边界内有多个本地 socket 候选时保留 `AMBIGUOUS`。

历史对端观察按序号增量关联，环境或应用清单上下文变化时才重新匹配历史；同帧、同 PID、同主机及同环境的应用归属匹配复用，不复用连接所有者证据。缓存仅在该帧存续期间有效，新帧重新读取身份与监听证据。每帧最多核验 40 个对端 PID，超过时显式告警；不能把未核验进程当作不存在。对端观察时间上下界写入可选 `coverage.peers[].observationStart / observationEnd`；明确无时间重叠时在未解析原因中说明。

同一资产上的对端继续按已发现的完整反向连接查询，避免相同客户端 IP 把其他本机应用的连接一并扩大到当前检查。每个已发现且能唯一匹配资产的对端（含同机及回环地址）保留独立采样 worker，不设上游/下游对端台数上限，避免对端排队至观察窗口结束后被跳过。采样结束前新发现的对端、登录较慢的对端仍尝试至少一次查询（取消检测除外），观察窗口外的结果仍不作为原连接归属证据。对端 400 条限制在远端传输、进程元数据枚举前执行，并保留超限警告；不把截断后的结果当作全量。

每帧记录远端 `ss` 枚举开始/结束时间，以容器请求发出/接收时间及远端批次时钟边界估计时钟偏移上下界，不假设两台服务器时钟同步。`observedAt` 为换算后的观察区间中点，`observationStart / observationEnd` 包含枚举和传输误差。只有整个对端观察区间被同一目标 socket 的连续观察包围、两端 socket 身份存在时，进程归属才可为 `EXACT`；单次或时间边界不足仍为 `INFERRED`。缺失 TCP 状态为 `UNKNOWN`，不能默认填充 `ESTAB`。

报告 `schemaVersion = 1`，包含 `taskId`、`sourceVersion`、`environment`、`startedAt`、`finishedAt`、`target`、`upstream[]`、`downstream[]`、`configuration`、`coverage`、`warnings[]`。

每条连接记录包含：

| 字段 | 语义 |
|---|---|
| `local` / `peer` | `{ ip, port, protocol: "tcp" }`，保留临时源端口；IPv4-mapped IPv6 归一化为 IPv4 |
| `socketId` / `pids` | 本机 socket cookie（缺少时 inode）与所有者 PID；两端 socket ID 不可互相比较 |
| `direction` / `directionConfidence` / `directionBasis` | `upstream` 或 `downstream` 是基于所选进程监听端口的连接角色推断，未对握手取证 |
| `firstSeenAt` / `lastSeenAt` / `samples` | 本次窗口内的观察时间及采样次数 |
| `sentDelta` / `receivedDelta` | 同一 socket 的 TCP ACK 字节/接收字节差值；缺少计数、仅一次采样或计数回退时为 `null`，不能解释成零 |
| `networkActivity` | `DATA_OBSERVED / NO_DATA_OBSERVED / UNKNOWN`，不代表业务分类或可删除结论 |
| `remoteProcesses[]` | `{ serverIp, pid, startedAt, processName, application, service, observedAt, confidence }`，来自对端实时反向五元组检查；无法确认时为空 |
| `peerListeningProcesses[]` | 可选下游监听进程候选，含 `{ serverIp, pid, startedAt, processName, application, service, observedAt, confidence, endpoint, basis }`。在反向连接归属未解析时，按对端 IP、端口、TCP 协议查询实时监听，保留全部 PID 候选；进程关联置信度为 `INFERRED`，不填入 `remoteProcesses`，不提升 `resolution`。`endpoint` 保留实际监听地址（含通配绑定），`observedAt` 可晚于原连接观察窗口，不代表历史连接所有者 |
| `remoteProcesses[].observationStart` / `.observationEnd` | 可选观察时间上下界，包含远端枚举耗时与时钟/传输不确定性；`observedAt` 不是整次探针回传时间 |
| `remoteProcesses[].container` / `.connection` | Docker 容器服务的可选证据：`container = { id, name, initPid }`；`connection = { published, local, peer, socketId }`，Endpoint 均为 `{ ip, port, protocol }`。`pid` 保留宿主机 PID，`local` 是容器实际地址/端口；原连接 `peer` 仍为宿主机发布 Endpoint |
| `dockerMappings[]` | 可选 `{ containerId, containerName, initPid, published, target, observedAt?, service? }`，来自实时 Docker 发布端口配置；仅为映射候选，不单独证明连接归属。容器监听进程可提供 `INFERRED` 服务类型，不能当作连接所有者 |
| `proxyProcesses[]` | 可选 `{ pid, startedAt, processName, observedAt }`，记录反向连接匹配到的 Docker 代理，不把代理当作最终业务进程 |
| `resolution` / `reason` | 对端进程归属的置信度与说明；连接消失、资产多候选和权限不足保留未解析结果 |
| `service` | `{ name, confidence, basis }`；常用端口与配置声明仅为类型推断，进程命令可提供直接类型证据 |
| `configurationMatches[]` | 与对端地址、端口匹配的配置声明；域名需使用目标机 DNS 解析结果辅助关联 |

`application` 独立包含 `appId`、`appName`、`confidence`、`basis`、`candidates[]`。仅在已识别/显式指定的单一环境、目标主机部署范围内匹配；环境不唯一时应用归属为 `UNKNOWN`，不合并多环境候选。进程声明与监听/部署端口共同唯一匹配时可为 `EXACT`；名称/目录或端口推断为 `INFERRED`；多个候选保留 `AMBIGUOUS`，不会任意选择 ID。

对端应用匹配在检测环境未识别时，使用已实时确认的对端进程、对端主机部署记录与该 PID 的监听端口单独识别唯一环境；环境仍不唯一时保留 `UNKNOWN`。已指定/识别的检测环境继续约束对端匹配，不自动跨环境回退。Tomcat 优先使用 `catalina.base`、其次 `catalina.home` 的实例业务名，Java 使用启动 jar/war 名，忽略大小写及 `-_.` 分隔符差异；业务名完全匹配优先于仅子串/目录提示，冲突的显式声明或监听端口候选仍保留。连接归属置信度与应用匹配置信度独立，不因已精确确认 PID 就提升应用归属。

页面提供「连接明细」（默认）与「连接聚合」Tab。两种视图优先显示 `remoteProcesses`，缺少时显示 `peerListeningProcesses` 并标注「端口监听（推断）」。聚合仅用于展示，上游、下游分别按 `peer.ip + 进程证据类型 + 对端进程 PID/名称集合` 分组，端口不参与分组；监听候选与连接所有者分别聚合，多候选集合按相同集合聚合，未确认进程仅与同 IP 的未确认记录聚合。聚合表仅展示对端 IP、类型、对端进程 PID/名称、DevOps 应用 ID/名称，保留不同服务/应用归属及置信度，不展示网络活动、配置核对/连接证据；聚合不修改原始报告或 JSON 导出。

`configuration.endpoints[]` 仅保存 `{ host, port, protocol, kind, file, key, line, resolvedIps? }`，不保存 URL 认证、查询参数、密码或原始配置。读取限定为进程推导目录，最多 20 个文件、单文件 128 KiB、总量 1 MiB，最多解析 8 个域名；配置中心、占位符、生效 profile 与 jar 内配置暂不展开。

Tomcat 配置检测和实时文件列表会读取该实例 `conf/server.xml` 中 Host 下明确声明的 Context `docBase`，采集其展开目录的 `WEB-INF`；相对 `docBase` 相对于 Host 的 `appBase`（默认 `catalina.base/webapps`）。未展开的 WAR、包含变量的路径和无效 XML 不作猜测；多 Context 仅表示同一 JVM 的声明，不证明应用归属。检测仍受上述文件和大小限额约束，发现的目录优先读取。目录符号链接在远端解析。

配置文件列表对 Tomcat 检查进程根文件系统；与宿主机不同时，通过 `/proc/<pid>/root` 读取进程推导的配置目录，路径仍为容器内路径，条目 `source` 为 `container`，列表 `processType` 为 `CONTAINER_TOMCAT`。读取前后核验 PID 启动时间，沿用配置忽略规则和快照限制；目录或文件路径包含符号链接时跳过，访问失败保留警告，不回退到宿主机同名路径。该支持限于配置文件列表与快照，TCP 配置端点解析及日志采集仍使用原有方式。

容器内 Tomcat 配置列表还检查 `server.xml` 中 Host 明确指定的 `appBase`（没有可用 Host 时检查默认 `catalina.base/webapps`）下一级已展开应用的 `WEB-INF` 和 `config` 目录，最多发现 128 个目录；不展开 WAR、跟随符号链接或推断目录已实际部署。文件仍遵循忽略规则与原快照限制。

从 Docker 端口代理打开配置文件时，先核验代理的完整 TCP 发布映射、唯一运行容器和该容器网络空间中唯一的实时监听 PID，再按该服务进程采集；无法确认或存在多个候选时返回原因，不选取猜测目标。列表 `dockerTarget` 记录容器 ID、名称、服务 PID 和启动时间标识，`selectedStartTicks` 记录所选代理进程的启动时间标识；原 `pid` / `startTicks` 属于实际采集的服务进程。代理重启后旧会话不会误用新进程，已保存的配置快照仍按原会话身份读取。

`application*.yml/yaml` 和 `bootstrap*.yml/yaml` 中明确的 `nacos.config` 简单 YAML 声明支持 `server-addr`、`data-id`、`group`、`namespace` 及可选 `username` / `password`；多文档 YAML 分段解析，不跨文档拼接属性。仅访问声明的单个服务器，使用容器网络和 Nacos v1 配置 API，默认组为 `DEFAULT_GROUP`。顶层 `nacos.dataId` 按逗号拆分为完整 Data ID（包含冒号），使用顶层 `nacosUrl` 和 `namespace`；若顶层未声明 `group`，通过 Nacos 配置列表查询该命名空间和完整 Data ID，只有结果完整且可见 Group 唯一时才读取，并提示查询结果不证明应用实际使用该 Group。无权限、未匹配、多个 Group 和截断均保留警告。不推测变量、多个服务器、复杂 YAML、其他客户端配置格式或生效 profile。检测时配置内容仅用于提取 Endpoint，不写入报告；配置文件列表刷新时成功获取的原文写入 `checks/<id>/config-snapshots/<snapshot-id>/nacos/<identity-hash>.yaml|txt`（权限 `0600`），列表记录来源和不透明存储名，预览明文显示密码并遮盖其他常见凭证。每次最多读取 20 项，单文件最多 256 KiB，连接超时 5 秒，失败保留警告；容器必须能够访问 Nacos。原文可能包含凭据，应保护数据卷及其备份。

Spring Cloud Alibaba 的 `spring.cloud.nacos.config` 支持从无 profile 文档读取 `spring.application.name` 和 `spring.profiles.active`，以进程命令中明确的同名参数覆盖，再选择一个匹配的 profile 文档。基于 `prefix` / `name` / 应用名及文件扩展名生成无后缀、带扩展名和带 profile 的 Data ID 候选。profile 不唯一、配置冲突或变量未解析时不跨环境猜测；环境变量及其他配置来源未核实，页面保留推导警告。暂不解析共享或扩展配置列表。

配置读取与实时配置文件列表共用 `runtime/application-config.ignorelist`，并追加数据卷 `${ENVSCOPE_DATA:-/data}/application-config.ignorelist` 中的规则。每行是按完整路径匹配的 glob（空行与 `#` 注释忽略），匹配目录在远端剪枝，匹配文件在列表输出和内容读取前排除，不占用文件数/大小限额；规则每次请求重新读取。默认排除 `classes/mapper`、`mybatis-config` / `mybatis-config.*`、Tomcat 通用配置文件及 `WEB-INF/web.xml`，保留 `server.xml`、`context.xml` 和业务配置。旧列表中的已忽略配置也不可继续读取；日志操作不应用这些规则。报告和文件列表的响应字段不变。

`coverage` 明确记录 TCP 周期采样、实际观察时长与局限。短连接可能漏采；最多 100 条连接，所有已发现且能唯一匹配资产的对端均参与周期连接采样，不按对端台数截断；目标服务器上的同机对端另行核验。未解析下游的唯一资产在采样结束后追加一次监听端口核验，按主机合并查询、最多并发 4 台并遍历全部待查主机，不查询上游临时客户端端口；取消检测后不再启动核验。结果统计独立写入可选 `coverage.listenerChecks[]`，包含 `serverIp`、`status` 和观察统计，不计入原始连接采样覆盖。未纳管托管数据库、CLB/NAT 地址和共享 Tomcat JVM 不能强制归属到一个应用。

新报告额外包含 `requestedSamplePeriodSeconds`、`samplesPerBatch`、`batchPauseSeconds`、`samples`、`firstObservedAt`、`lastObservedAt`、`averageIntervalSeconds`、`maxIntervalSeconds` 及 `peers[]` 中每台对端的相同观察统计。旧字段 `intervalSeconds` 保留，表示批次完成后的额外等待，默认 `0`，不表示实际观察间隔。平均/最长间隔按有效帧测算，包含批次间查询与传输空档；只有一次采样时为 `null`。页面明确显示最近一次观察到的 TCP 状态与时间。默认未匹配原因仅说明未确认对端进程，不把连接消失或权限不足当作已查明原因；实际未提权或无有效对端采样时单独说明。

新报告以 `coverage.samplingElapsedSeconds` 区分采样阶段耗时与有效观察跨度：有该字段时，`actualSeconds` 为最后与最早有效目标帧 `observedAt` 的差值（不足两帧为 `0`），不把回传后的匹配、共享锁等待和失败等待计作观察。跨度包含帧间空档，不代表连续抓包。旧报告没有该字段时保留原展示口径；任务总耗时还包含登录、准备、配置核对及等待对端结束。采样循环在开始下一批前也检查时限，已发出的只读查询仍按原超时上限等待。

下游未确认连接或 Docker 代理连接会继续核验 Docker 发布端口（区分宿主机 IP、TCP/UDP、宿主机和容器端口），最多读取 64 个运行容器的网络元数据、核验 8 个匹配容器。对端通过 `nsenter -t <initPid> -n -- ss` 查询容器网络空间，保留宿主机 PID；不依赖容器安装 `ss`，不读取 Docker Env/完整 inspect、不挂载本服务的 Docker socket。容器 init PID 启动计数和网络空间在探针执行前后核验，并重新读取该容器映射，容器重启/映射变化保留未解析结果。只有容器反向连接的客户端 IP、源端口、协议和映射目标 Endpoint 完整匹配、进程处于该网络空间、socket 身份及目标观察时间重叠充分时，连接归属才为 `EXACT`；多个容器候选为 `AMBIGUOUS`。代理重建连接、SNAT、缺少 Docker/nsenter 或权限不足时不猜测客户端映射。Docker 服务类型可由实际进程确认为 Redis、MQ 等，DevOps 应用独立保留 `UNKNOWN`，不按宿主机部署端口强制关联。字节统计仍使用所选进程原 socket，缺失计数仍为未知。

当检测入口本身为 `docker-proxy*` 时，先实时复核入口 PID，再按其 TCP 发布地址/端口与容器地址/端口匹配 Docker 网络元数据，并在容器网络空间核验对应端口的唯一监听 PID。`target.pid / processName / startedAt / startTicks` 保留入口代理身份；新增可选 `target.dockerTarget = { resolution, reason, mappings[], processes[], pid?, processName?, startedAt?, startTicks?, networkNamespace?, observedAt? }`。`mappings[]` 沿用 `CheckDockerMapping`；`processes[] = { pid, processName: string | null }[]` 保留监听候选。唯一定位为 `INFERRED`，只表示由映射和监听定位检测对象，不声称代理 socket 与容器 socket 为同一连接。成功后采样该服务进程的全部 TCP 连接（包含其他监听端口与主动外连），保留容器实际 Endpoint、FD/inode 所有权和字节计数；保留容器实际地址；对上游连接额外按已确认的发布端口和宿主机资产地址查询客户端完整 Endpoint。客户端连接、发布映射与容器连接在观察窗口内吻合时，转发归属为 `INFERRED`，记录 `remoteProcesses[].dockerTargetConnection = { published, client, container, socketId }`；不声称已核验 NAT 转换，多个发布端点候选保留 `AMBIGUOUS`。每批校验服务 PID 启动计数/网络空间并重新确认容器身份及发布映射，变化后停止并保留先前证据。多容器或多监听 PID 返回 `AMBIGUOUS`；映射缺失、容器端口未监听或身份不可读返回 `UNKNOWN` 和明确错误，不能以空连接表示成功。容器目标的 DevOps 应用归属保持 `UNKNOWN`，配置核对为 `not_collected`，不把容器内路径当作宿主机路径读取。配置/日志页仍绑定原入口 PID，不随 TCP 服务定位自动切换。

### 11.1 实时配置与日志文件

- ZooKeeper 服务端配置发现：实时进程命令包含 `org.apache.zookeeper.server.quorum.QuorumPeerMain` 时，配置页从 `/proc/<pid>/cmdline` 的原始参数中确认唯一主类及其唯一配置参数；相对路径以该进程可确认的工作目录解析。不扫描父目录，文件路径需规范且不含符号链接，并遵守 ignorelist、进程身份校验和既有快照限额。清单可包含 `processType: ZOOKEEPER`、`typeConfidence`、`typeEvidence`、`discoveryVersion: zookeeper-v1`，文件标记 `role: primary` 和 `discoveryEvidence`；无法定位或读取时返回警告。旧 ZooKeeper 缓存会在下次打开时刷新，刷新失败保留旧快照。本期不跟随关联配置，不解析 ZooKeeper 配置中的上下游 Endpoint；检测报告标记 `not_collected`，不套用业务应用解析。

- 独立页面：`/jumpserver/check/<asset-id>/<pid>`；所有入口新标签页打开，提供「TCP 连接检测」（默认）、「配置文件」、「日志文件」三个页签，无手动环境选择。配置/日志操作不依赖 TCP 检测报告；切换页签保留已打开的内容和任务。
- 独立文件会话：`POST /api/settings/application-files`，`{ action: "open", asset, pid }` 返回 `{ id, sourceVersion, assetId, pid }`。验证当前快照中唯一资产/PID 后，以版本、资产、PID、快照启动时间生成稳定会话 ID，同一进程的配置与日志复用该会话，不创建 TCP 任务或覆盖 `checks/latest.json`。后续调用同一接口传 `{ id, action: "list" | "read", kind: "config" | "log", file? }`；列表和读取响应沿用下述结构。配置列表不枚举日志；日志列表仍读取 Logback 声明以限定共享目录范围，仅返回日志条目。配置/日志列表分别持久化，互不覆盖。配置页预览沿用 256 KiB 上限，截断时明确提示。
- 独立日志操作：同接口 `{ id, kind: "log", action: "archive" | "cancel-archive", group: "history" }`；`GET /api/settings/application-files/logs?id=<session-id>` 查询状态，`GET /api/settings/application-files/logs/download?id=<session-id>` 下载。下面原 `/application-check/*` API 保持兼容，继续接受已有检测任务 ID。
- `POST /api/settings/application-check/files`：`{ id, action: "list" }` 返回 `{ files[], roots: {config[], log[]}, warnings[], observedAt, pid, startTicks }`。文件包含不透明 `id`、`kind: config | log`、`path`、`root`、`size`（bytes）、`modifiedAt`（Unix seconds）。日志额外包含 `logGroup: current | history`，分别对应「当前日志」和「历史日志」Tab；当前日志只接收 `.log/.out/.txt` 普通文本文件（空文件保留，前 4 KiB 二进制检测）；历史日志接收这些扩展名后的数字/日期轮转后缀及 `gz/tar.gz/bz2/xz/zip` 压缩后缀。Logback 明确声明的 `gz/bz2/xz/zip/tgz` 滚动文件按文件名范围接收，不能扩展为共享目录内其他应用文件。列表和打包在遍历时跳过 `apache-flume-*` 目录及其内容。额外保留 `logScopes: { root, patterns[] }[]`：进程推导目录为 `*`，Logback 共享目录按配置的文件名和滚动规则限定；配置、当前日志、历史日志分别最多列出最近更新的 1000 个文件，目录不可读/截断显示警告。
- `{ id, kind: "config", action: "cached" }` 仅读取同一会话、原进程身份和数据卷内的最近配置快照目录，返回 `{ catalogue: <文件列表或 null> }`，不连接目标主机或 Nacos。页面进入时有可用配置快照则直接展示并标注采集时间；无快照时首次采集。手动刷新重新采集；历史快照不证明进程仍在运行。
- 同接口 `{ id, action: "read", file: <file-id> }` 返回 `{ id, content, observedAt, lines, truncated, redacted }`。配置快照额外返回 `passwordsVisible: true` 和 `redactedContent`：`content` 明文显示密码，仍遮盖常见令牌和私钥；`redactedContent` 遮盖密码和其他常见凭证，保留以兼容现有接口客户端。配置列表刷新时先复核远端进程身份，再分批采集配置原文，单文件最多 2 MiB、本机配置总量最多 128 MiB；超限或读取失败的文件保留列表条目并标注失败。展开时从本次配置快照读取前 256 KiB，不重新连接目标主机或 Nacos；`observedAt` 是文件采集时间，旧列表没有快照时要求刷新。刷新失败保留上一次完整列表和快照；新列表成功写入后清理不再引用的上一代快照。预览不实时验证进程是否仍在运行。当前日志仍实时读取末尾 100 行（最多 256 KiB）；历史日志不支持文本预览，需打包下载。旧列表中的无关文件、已排除目录内日志及压缩日志也不能继续预览；ignorelist 在读取快照时仍生效。配置/日志文本不写入报告或文件列表元数据。
- 操作使用文件会话或原检测任务绑定的版本、资产和进程，实时复核 `startedAt` / `startTicks`；独立会话首次探针成功后持久化 `startTicks`，后续操作必须一致。客户端不能指定任意路径。目录符号链接在列目录时解析，内容读取拒绝路径重定向到列表外。
- `{ id, action: "archive", group: "history" }` 打包全部符合规则的历史日志，排除当前日志，`cutoff = 0`（不限制最近 30 天）。省略 `group` 或传 `all` 兼容原 API，按修改时间打包最近 30 天的当前及历史日志；其他范围拒绝。`{ id, action: "cancel-archive" }` 请求取消，在打包结束后的分块传输阶段生效。
- `GET /api/settings/application-check/logs?id=<task-id>` 返回 `{ status, logGroup?: all | history, phase, startedAt, finishedAt?, transferred, total, size?, fileCount?, cutoff?, sha256?, warnings? }`；`cutoff` 为修改时间下限：历史打包为 `0`，兼容模式为服务器当前时刻减 30×86400 秒。范围从启动阶段即持久化，完成后历史 Tab 仅展示历史范围下载链接。
- `GET /api/settings/application-check/logs/download?id=<task-id>` 下载 gzip tar 压缩包。包内目录相对 `/` 保存，无绝对路径，不跟随目录内符号链接；共享目录仅打包 `logScopes` 指定的文件，列表与打包共用文件名及目录排除规则（进程目录深度最多 6 层，按文件名限定的共享目录仅当前层），文件列表去重；最多 10000 个文件、512 MiB 原始文件，超限失败，不生成不完整下载。
- 元数据持久化为 `checks/<id>/context.json`（独立会话的版本/资产/PID）、`identity.json`（独立会话实时启动计数）、`files-config.json` / `files-log.json`（分类型列表；旧接口未传 kind 时仍为 `files.json`）、`archive.json`；配置原文保存在 `checks/<id>/config-snapshots/<snapshot-id>/files/`，Nacos 原文保存在同一代 `nacos/` 目录；最终压缩包为 `logs.tar.gz`，均在数据卷中，文件权限 `0600`。配置原文可能含凭据，需保护数据卷及备份。文件原文不写入元数据。临时分块文件 `logs.part` 在失败/重启时清理。远端私有临时目录在传输结束后清理。文件读取与下载任务均与检测、采集、版本切换互斥。

## 部署管理目录（MySQL，独立于采集快照）

### 应用配置手动同步

应用配置查看入口使用数据卷 `application-config` 中的已保存清单，而非最近任务状态：部署单元中有实际文件的应用显示入口，失败后保留的旧快照仍可查看。`GET /api/catalog/application-config` 返回有文件且身份唯一的应用 ID；带 `appId` 返回清单元数据，带 `appId` 和不透明 `file` ID 返回该清单中对应文件的预览。预览最多 256 KiB，沿用 JumpServer 配置页的密码与令牌遮盖规则；响应不缓存。不接受客户端文件路径，忽略目录外符号链接及无效或重复应用目录。详情标明保存时间、来源快照和分支，不证明运行配置已生效。

仓库资源中 `mapper` / `mappers` 目录及其子目录不枚举；其他 MyBatis mapper XML 按 `*Mapper.xml` 文件名或 XML 中明确的 mapper DTD / namespace 识别并排除，其他 XML 配置保留。旧清单在读取展示时过滤 mapper XML，旧文件在该应用成功重采后随旧快照替换，失败或跳过仍保留旧文件。配置页可通过 `POST /api/catalog/application-config/refresh` 按当前快照和 PRESENT 目录应用 ID 刷新单个应用，`GET` 同一路径查询状态；单应用任务保存为 `application-config-single-job.json`，与全量和其他单应用任务互斥，不覆盖全量任务。容器重启将未完成的单应用任务标为失败。

仓库资源目录内的 `static`、`template`、`templates` 按完整目录名不区分大小写跳过整个目录；Maven 显式资源根位于这些目录下时也不枚举。旧快照不原地修改，成功重新同步时由新结果替换。

Settings 手动任务以当前目录中 PRESENT 的 DevOps 应用及启动时固定的快照为范围，不参与每日采集；同步通过 Codeup 绑定租户的 AccessKey 与云效企业 ID 签名调用云效 OpenAPI，以当前凭据的响应确认仓库权限。非 WAR/JAR 候选及 Codeup 明确判定无权限的仓库标记 `skipped`，无权限跳过项的 `skipReason` 为 `REPOSITORY_FORBIDDEN`。未找到或不可见的仓库、缺失地址及未能唯一定位的 Maven 模块分别报告，不能当作无权限或不存在的确定结论。数据卷 `application-config/<安全化应用名>-<ID>/{dev,test,uat,prod,other}/` 保存仓库原文和 Nacos 原文，文件权限 0600；任务进度及各应用结果保存在 `application-config-job.json`。原文可包含凭据，应保护卷及备份。

同步先按环境解析部署仓库及分支，再在选中的同一分支上读取根 POM、模块 POM、资源目录和文件。测试使用部署实例配置分支，生产优先使用明确的部署分支；当部署记录只含约定的 `master` 时，生产可使用线上版本号内与同仓库已声明分支一致的分支。冲突或无法确认的环境单独报告。没有部署记录的应用继续按应用声明分支同步，缺少声明时沿用默认分支。相同仓库和分支合并读取；不同来源的文件独立保存，清单记录各环境的分支、模块和文件适用环境。巡检按清单的环境范围读取配置，旧清单沿用原分组规则。

按 POM 的 `finalName`、应用名加 `-exec`，以及仅由本 POM 直接声明的 artifactId / parent artifactId 可解析的表达式匹配，无 `finalName` 匹配时回退为含 POM 的模块目录名与应用名精确匹配，可去除末尾的 `（废弃）`、`(废弃)` 或 `-废弃` 标记；匹配依据记录在 `moduleMatchBasis`，打包类型及唯一性仍需成立。模块显式 `build.resources` 的目录和可解析 include/exclude 优先于 Maven 默认资源目录，构建期 filtering 未执行并在 `notes` 留证。Spring Nacos 配置使用相应 profile 文档中的应用名和明确声明的 Data ID，不跨 profile 合并配置；自动推导的 Data ID 返回 404 记录在 `missingCandidates`，同 profile 有其他推导配置成功时不单独构成 `partial`。明确声明的 Data ID 读取失败、全部推导候选均未找到、无法解析和连接失败仍保留警告。仓库文件和 Nacos 文件不证明当前运行实例的实际生效配置。

旧版 Spring `shared-dataids` 的各项作为显式 Data ID，使用所属 profile 明确声明的 Nacos 地址、命名空间和 `DEFAULT_GROUP` 下载；`refreshable-dataids` 不单独构成下载声明。共享项成功时，该 profile 的推导候选全部 404 不单独构成部分完成，显式项失败仍保留警告。运行任务的 `current` 包含应用 ID、名称、阶段及当前阶段可确定的完成数与总数；仅是进度，不代表应用完成。单任务内 POM 和目录响应使用有大小及时间上限的内存缓存，Nacos 内容不缓存。

properties 文件中的 `nacos.config.ext-config[n].data-id` 等索引扩展项从同一文件读取；以扩展项声明的连接和 Group 为准，缺少连接时使用本文件的主连接，缺少 Group 时为 `DEFAULT_GROUP`，重复或未解析的值不猜测。中断的同步仅可在快照不变、原完成结果与当前目录可验证时手动续传；续传保留前面每个结果并从未完成应用继续，单项重新处理时替换该项结果，已保存文件不因中断而删除。

`POST /api/settings/application-config-sync` 的 `retryFailed: true` 以原任务范围为边界保留 `ready` 结果，重试 `partial`、`failed`、`skipped` 和未处理项，并保留用户排除的应用为 `skipped` / `USER_EXCLUDED`；重试使用启动时当前快照，保留项的 `snapshotVersion` 不变。原范围无法安全还原时拒绝，不扩大范围。`application-config-exclusions.json` 是卷内用户管理的应用 ID 清单，`GET/POST /api/settings/application-config-exclusions` 查询、按旧结果的仓库未找到或不可见、非 Codeup HTTPS、仓库匹配数量为 0、仓库地址缺失和已跳过类别标记或撤销；每次批量任务启动固定排除 ID，运行中修改仅影响后续任务，不覆盖单应用手动刷新。`USER_EXCLUDED` 是用户选择而非仓库不存在或无权限的证据。

全量配置同步的详细日志在数据卷 `application-config-job.log`（轮转文件 `.1`），以有限长度 JSON 行保存阶段、请求开始及结束、应用 ID、可安全显示的仓库相对路径、条目数和耗时；不保存访问凭据、URL、配置原文或 Nacos 连接参数。单文件最多 1 MiB，仅保留一个轮转文件，`GET /api/settings/application-config-sync/log` 仅读取当前日志尾部最多 250 条并标明截断。新全量任务重置日志，续传保留；日志写入失败不应中断同步，并在任务状态中报告。

入口为「部署单元」菜单（`/deployment-units`）。数据来自当前已完成版本 `versions/<id>/snapshot.json`，不改变该文件的任何定义。MySQL 8.4 库默认 `envscope`；迁移文件为 `environment-web/runtime/migrations/001_deployment_catalog.sql`，使用 `catalog_schema_migration` 记录迁移校验和。MySQL 数据保存在独立的 `envscope-mysql` 卷。

| 表 | 语义与身份 |
|---|---|
| `business_domain` | 业务领域，平台 UUID，唯一 code；可从 Codeup 组织下的第一级代码组建立 |
| `business_system` | 业务系统，平台 UUID，唯一 code，`domain_id` 外键；可从领域下的第二级代码组建立 |
| `deployment_unit` | 部署单元，平台 UUID 与唯一 code；`system_id` 可空；单元类型 APPLICATION / DATABASE / MIDDLEWARE / OTHER，无必填应用 ID |
| `deployment_unit_environment` | 唯一 `unit_id + environment`，TEST / SIMULATION / PRODUCT / UNIDENTIFIED；配置状态与本次观察完整性分开 |
| `deployment_instance` | 分环境部署成员，平台 UUID；IP、声明端口、身份质量、来源可见性及最近观察引用；同 IP 可有多实例 |
| `deployment_unit_source` | 唯一来源实例 + 对象种类 + 原生键哈希；应用 ID 在 JSON 原生键中；本期一个单元只允许一个 DevOps 应用主绑定 |
| `deployment_instance_source` | 单元环境内的部署成员来源别名；不把 deploy 或 IP 当作全局身份，保留匹配依据与证据 |
| `catalog_import_run` | 来源版本路径、原始内容 SHA-256、规则版本、范围、完整性、采集/导入时间；来源内只允许一个当前批次 |
| `catalog_observation` | 不可变的应用、环境、实例或待解析观察，来源定位、原始字段、采集时间及置信度 |
| `catalog_change` | 创建、来源更新、未再观察到等管理变更；关联导入批次，保留前后内容 |

所有业务记录在一个事务中导入成功后才切换当前批次。同一来源、快照内容哈希及映射规则版本幂等；更旧或无法排序的旧快照不会覆盖已有可确定时间的新目录。迁移是单独的可重试建表过程，不属于导入事务。失败任务状态保存在 `envscope-data` 的 `catalog-job.json`，不会留下半成品业务批次。

### 创建与更新约定

- 单元名称和业务领域 / 系统可人工编辑；名称改为 `MANUAL` 后不随 DevOps 覆盖，领域允许不指定系统。实例的环境与角色以 `catalog_instance_manual` 单独保存，目录查询和汇总使用人工环境，原始环境、来源绑定和观察不变；人工角色不代表运行时角色观察。人工编辑记录在 `catalog_change`，再次导入按原来源身份匹配。应用实例的人工环境与来源环境不一致时，暂不允许执行该单元的环境巡检或 DevOps JVM 配置调整。业务分类从已有领域和系统选择，不在编辑时新建。
- 应用 ID 在来源命名空间内绑定部署单元 UUID；后续没有应用 ID 的中间件可使用其他来源种类。
- 实例在单元 + 环境内按已绑定 deploy/IP/端口匹配；唯一 deploy/IP 可延续端口变化；新旧均为唯一成员的 deploy 可延续 IP 变化。多旧成员无法唯一定位时保留 `AMBIGUOUS`。实例连续性为 `INFERRED`，直接应用绑定为 `EXACT`。
- 无环境配置、无部署实例只生成环境记录。空数组、缺环境字段为 `UNKNOWN`；缺 IP、非法 IP、冲突成员只保留待解析观察。未知协议、规格、主机归属保持空。
- 部署记录的显式端口（含空值）优先；仅字段缺失时取应用默认端口，观察中保存 `portBasis`。端口是声明值，不是实测监听。
- 完整且 `scope=all` 的快照才能标记缺失应用；完整且无冲突的环境才能标记缺失实例。`NOT_OBSERVED` 只表示未再观察到，不是删除、停机或真实发布事件。不完整环境保留旧记录，结合 lastSeenAt 和 coverageState 判断陈旧程度。
- 配置状态为 UNCONFIGURED / CONFIGURED_EMPTY / HAS_DEPLOYMENTS / UNKNOWN；覆盖状态为 COMPLETE / PARTIAL / UNKNOWN。管理启停状态独立于来源可见性。
- 名称默认 FOLLOW_SOURCE，可预留 MANUAL 策略；领域/系统、说明、管理状态不随采集覆盖。原始部署、配置 ID、分支、发布时间、发布状态等来源属性保存在观察 JSON。
- `runtime/business_catalog.py` 默认预览，`--apply` 按当前完整 Codeup 及 DevOps 快照建立领域和系统：组织下第一级组为领域、第二级组为系统，更深组仍属于该系统。仅当 Codeup 清单中仓库路径及仓库关联的应用与 DevOps 应用声明的仓库地址一致时，绑定对应应用部署单元；没有可靠匹配的不归属。代码组路径、快照版本和绑定证据保存在分类描述及目录变更中；已有归属不覆盖，导入幂等。本操作是一次性导入，不随采集自动更新。
- 当前目录不随应用历史快照切换而回滚。来源时间不一致时页面明确说明；本期无人工编辑、进程识别或完整历史目录回放 API。

### Zookeeper 单节点核查导入

- `runtime/zookeeper_catalog.py` 读取数据卷 `checks/zookeeper-review/latest.json` 与 `listener-checks.json`，默认仅预览；`--apply` 仅导入版本一致、两小时内的核查。证据按内容哈希复制到数据卷 `checks/zookeeper-review/evidence/`，权限 0600。输入报告由服务器端核查生成，不接受浏览器任意文件路径。
- 来源命名空间为 DevOps 来源加 `:zookeeper`；`ZOOKEEPER_STANDALONE` 的原生身份为资产 ID 和配置路径，端口、PID 与启动计数只作为观察证据。当前只创建确认的单节点；关联不明、动态配置、应用候选、采样截断、监听归属冲突或 quorum 连接保留待核实。短时 TCP 采样不能证明无历史连接。
- `002_component_catalog.sql` 增加 `UNIDENTIFIED`（界面为「待识别」）、组件观察和按类型持久化的命名计数器。名称 `Zookeeper_cluster_序号`，变更和观察事务记录，重复导入不重复创建；本期不自动归并、拆分、删除或更新已有单元，配置路径或实例身份变化需人工复核。
- 目录查询汇总 DevOps 及 Zookeeper 来源；页面顶部的快照一致性信息仍只代表 DevOps 应用来源。组件实例端口为核查时实测 TCP 监听，观察时间、配置字段和文件路径保存在证据；目录 `coverageState=PARTIAL` 不表示完整盘点或实时健康。

### Nacos 单机核查导入

- `runtime/nacos_catalog.py` 读取数据卷 `checks/nacos-review/latest.json` 和 `listener-mappings.json`，默认预览，`--apply` 只导入当前版本、两小时内且核查无冲突的单机服务；证据按哈希保存到数据卷，文件权限 `0600`。采样只反映观察窗口，不代表完整连接历史。
- 按资产、Nacos home 和可确认的容器名称保留来源身份；运行时要求明确 `nacos.standalone=true`、配置可读、进程身份一致、客户端端口 PID 唯一、应用关联无候选。容器通过进程树及网络命名空间确认归属，并复核 Docker 发布端口；宿主机 IP 使用宿主机发布端口，证据保留容器端口 8848，不把 Docker 映射当作直接监听。
- 未确认单机模式、节点关系、应用归属或发生进程变更时保持待核实，不自动归并、拆分或删除。`Nacos_cluster_序号` 按类型在数据库计数，环境为 `UNIDENTIFIED`，来源使用 DevOps 来源加 `:nacos`。Zookeeper 及 DevOps 查询保持兼容。

### Nginx 核查导入

- `runtime/nginx_catalog.py` 读取数据卷 `checks/nginx-review/latest.json` 和 `trees.json`，默认预览，`--apply` 仅处理当前版本且两小时内的报告；原始配置不入库，脱敏核查证据按哈希保存到数据卷。来源命名空间为 DevOps 来源加 `:nginx`。
- 排除现有 DevOps Nginx 关联和明确 Kong 前缀；OpenResty、容器、配置引用不完整、Kong 线索、身份变化、采样警告或应用候选保留待核实。主机进程按资产 ID 与配置路径留存来源身份，不把 PID 当作长期身份。
- 按用户指定的当前规则，每个核查通过的 Nginx 实例暂定一个 `Nginx_cluster_序号` 单元；`groupingBasis=USER_PER_INSTANCE_POLICY`，置信度 `INFERRED`，不声称已证实不存在跨主机编组。环境为 `UNIDENTIFIED`；保留多条实测监听 Endpoint，绝不从通配地址推断成资产 IP。当前不自动合并、拆分或删除。

### Kong 核查导入

- `runtime/kong_catalog.py` 读取数据卷 `checks/kong-review/latest.json`、`workers.json`、`listeners.json`，默认预览；`--apply` 仅处理当前版本且两小时内的核查报告。证据按内容哈希保存在数据卷，权限 `0600`，不保存管理接口的原始响应或数据库密码。
- 明确 Kong master 前缀后，分别校验运行配置、管理接口节点 ID 和角色、master/worker TCP 采样、监听归属、容器与应用候选。以资产 ID 和 Kong node ID 记录节点来源；已有资产或节点出现不同绑定时停止，避免重复创建。
- 按用户本次明确选择，暂按每个节点一个 `Kong_cluster_序号`，`groupingState=PENDING`、`groupingBasis=USER_PER_NODE_PENDING`。这不是已确认的集群边界；同一数据库或未观察到节点间连接均不足以证明编组。环境仍为 `UNIDENTIFIED`，不按数据库名称推断。单元和实例证据分别保留观察、端口及编组状态；页面显示「编组待确认」。

### 查询与触发 API

- `GET /api/catalog/application-domains`：返回 DevOps 应用 ID 与当前目录业务领域的关联，以及目录与当前快照是否一致。应用列表依据该关联展示地中海度假集团、商旅和其它三个分类；没有部署单元关联的应用保持未确定，不视为未分类。
- `GET /api/catalog/server-business`：返回当前可见部署实例的 IP、环境、业务领域和单元类型及目录快照一致性；覆盖全部环境，排除无主机 IP 的托管服务。服务器资源页仅在 IP 唯一映射到 ECS 时关联，无法唯一匹配的证据保留待确认；ECS 实例名包含“商旅”时也关联商旅。未识别的实例若有可解析的项目名称，以该名称作为业务分类；“未指定项目”和“默认资源组”除外。其余分类为集团、商旅、其它（无领域或未分类的应用和组件）和未识别；一台关联多个分类时，按集团 → 商旅 → 其它顺序统计一次并展示全部分类。ECS 台数、CPU、内存及有公网 IP 的实例数均使用同一分配规则；这不证明业务所有权或服务器独占。
- 该接口的 DevOps 应用证据另含 `appId`。ECS 关联应用仅统计目录中当前实例的 IP 可唯一映射至 ECS，且同 IP 的 JumpServer 已采集进程按应用名规则唯一匹配到该应用的结果；同一服务器同一应用去重，多候选保留待确认。结果仅代表已观察部署，进程不可采集或未匹配不证明没有部署；目录或 ECS 快照不一致时显示待核实。应用列表的“未在服务器清单中”仅表示 IP 不在 ECS 或本地机房清单，不能证明服务器不存在。本地清单包含位于确认网段的 DevOps 候选 IP，因此清单收录也不独立证明服务器存在。
- 服务器详细资源页在汇总指标下展示业务资源分布；清单默认仅按业务分类分组，可选继续按标签细分。项目名称按实例所属租户及资源组在明细中显示，不作为默认分组层级。
- `GET /api/catalog/deployment-units`：`q` 搜索名称/编码/应用 ID，`page`、`pageSize`（1–100），`presence=present|all`，`category`（应用为 `APPLICATION`，组件为技术类型），可选 `business=group|travel|other` 按业务领域分类：商旅归 travel，未分类或无领域归 other，其余归 group。返回 `source`、`units`、`summary`、`categories`、`categorySummary`、`pagination`、`activeSnapshot`、`job`。`categories` 按业务分类及来源状态分别缓存最多 30 秒，不受搜索和类型筛选影响；目录导入发生变更时立即清除本进程缓存。`categorySummary` 跨分页按当前筛选统计单元和各环境当前观察实例，服务器按各环境内非空 IP 去重；历史筛选仅扩展单元范围，不将未再观察到的实例计入。
- 同接口传 `unitId`、可选 `environment`，返回 `source`、`instances`、`activeSnapshot`、`job`；实例当前属性、最近时间和来源可见性分开返回。
- `source` 含原始快照版本、哈希、采集/导入时间；`activeSnapshot.matchesCatalog` 表示当前页面快照是否与该目录来源相同。
- `POST /api/catalog/deployment-units/import`：同源 JSON 空对象，返回 202 和任务状态；异步读取当前完整快照，无客户端文件路径参数。
- 配置 MySQL 后容器独立线程每 30 秒检查。数据库故障只影响目录功能，不改变采集任务或快照激活状态。

## 阿里云 DMS 数据库实例（`dms-snapshot.json`）

数据源：Cookie 模式使用控制台内部接口 `POST https://dms.aliyun.com/dms/metastore/instances/list`（`export_dms.py`）；AccessKey 模式使用 DMS Enterprise OpenAPI `ListInstances`（`aliyun_openapi.py`）。多租户编排对 AK 模式明确传入配置或查询得到的 Tid。容器内随全量同步或「单独同步 DMS」写入版本目录，经 `OPTIONAL_FILES` 激活后由 `/aliyun/dms` 页面展示。

### 根对象

| 字段 | 类型 | 说明 |
|---|---|---|
| `available` | `boolean` | 本次是否成功采集；缺文件时 `SERVICE.EMPTY_DMS` 兜底为 `false` |
| `source` | `string` | 接口地址，用于回溯 |
| `collectedAt` | `string` | 采集时间（UTC ISO） |
| `tenantId` | `number?` | DMS 租户 ID |
| `rawRecordCount` | `number` | 接口原始记录条数（去重前） |
| `totalCount` | `number` | 合并重复记录后的实例数 |
| `instances` | `DmsInstance[]` | 实例清单 |

### `DmsInstance`

| 字段 | 类型 | 说明 |
|---|---|---|
| `实例名称` | `string` | DMS 实例别名，如 `Prod-UserCenter` |
| `实例ID` | `string` | 云产品实例 ID，如 `rm-uf6od1a9f4zc7oes4` |
| `dmsInstanceIds` | `string[]` | 合并前各条 DMS 记录 ID；未合并时为单元素 |
| `实例地址` | `string` | `host:port`，端口缺失时只有 host |
| `host` / `port` | `string` / `number?` | 地址拆分，供后续解析使用 |
| `类型` / `dbType` | `string` | 展示名与接口原值（`MySQL` / `mysql`） |
| `实例地区` / `regionId` | `string` | 中文地区名与 `cn-*` 代码 |
| `实例IP` | `string` | 由 `host` 经 AliDNS DoH（`https://223.5.5.5/resolve`）解析；解析不到为空串 |
| `登录状态` | `string` | `免登录` / `未登录`，口径见下 |
| `controlMode` | `string` | `COMMON` / `STABLE` / `NONE_CONTROL`，由 `sellCommon`、`sellStable` 推导 |
| `sellTrust` | `boolean` | 是否启用信任登录 |
| `实例来源` / `环境` / `实例状态` / `登录方式` / `版本` | `string` | 接口原始 `instanceSource` / `envType` / `instanceStatus` / `loginType` / `version` |
| `重复记录` | `number` | 同地址被合并掉的记录条数 |

### 判定口径

- 当前采集器在同一租户 / DMS Tid 的一次采集中按实例地址聚合展示，`dmsInstanceIds` 保留全部记录 ID，地址不同的副本集成员各自保留。不同 AppAtlas 租户分别采集再汇总，不跨租户按地址去重；该地址聚合不证明多个登记记录是同一个物理云实例。
- `登录状态` 按 DMS 控制台实例列表逻辑还原：`controlMode = COMMON`（安全模式）或 `sellTrust = true` 时为 `免登录`；其余实例在采集会话没有登录凭据，记为 `未登录`。采集过程不执行任何数据库登录。
- `实例IP` 只做 DNS 解析：本机 DNS 若处于代理 fake-IP 模式会返回 `198.18.0.0/15` 假地址，因此统一走 AliDNS DoH；解析为空表示该地址仅在 VPC 私网解析或实例已不存在。
- 该快照目前不参与 `/resources` 宽表与拓扑构建，仅用于 DMS 资源页面。

### 样本

```json
{
  "available": true,
  "source": "https://dms.aliyun.com/dms/metastore/instances/list",
  "collectedAt": "2026-10-20T09:39:24Z",
  "rawRecordCount": 68,
  "totalCount": 65,
  "instances": [
    {
      "实例名称": "Prod-UserCenter",
      "实例ID": "rm-uf6od1a9f4zc7oes4",
      "dmsInstanceIds": ["1308342"],
      "实例地址": "rm-uf6od1a9f4zc7oes4641.mysql.rds.aliyuncs.com:3306",
      "host": "rm-uf6od1a9f4zc7oes4641.mysql.rds.aliyuncs.com",
      "port": 3306,
      "类型": "MySQL",
      "dbType": "mysql",
      "实例地区": "华东2（上海）",
      "regionId": "cn-shanghai",
      "实例IP": "10.179.0.182",
      "登录状态": "免登录",
      "controlMode": "COMMON",
      "sellTrust": true,
      "envType": "product",
      "重复记录": 0
    }
  ]
}
```


### Redis 人工核查导入

Redis 专项核查以当前快照和容器卷内 `checks/redis-review/` 的只读运行证据为来源。只有各节点的 Cluster 成员视图相互一致，或主节点公布的副本端点与副本的主节点状态、TCP 连接及容器映射相互印证，才将数据节点编入同一部署单元。环境暂记 `UNIDENTIFIED`，容器实例的展示端口标记为 `DOCKER_PUBLISHED`，证据保留容器内端口；Sentinel 不作为 Redis 数据实例。认证失败、应用关联不清或成员关系不完整的候选保持待核查，当前副本数为零本身不证明独立部署。导入记录保留证据文件哈希，节点已归属其他单元时禁止自动合并或重复创建。

对于认证受限的 Redis Cluster，如进程实际持有的节点文件仅含本节点、进程身份及集群总线监听已确认、多次 TCP 采样没有集群总线连接、且应用关联已排除，可依据节点文件和 TCP 证据以 `INFERRED` 创建单节点单元。节点文件证据与运行时管理接口 `NOAUTH` 的限制分别保留；不将这等同于已读取实时管理视图或确认集群健康。节点 ID 已绑定其他单元时禁止重复创建。

对于只监听本机回环地址的 Redis，可在服务启动链关联的配置、实际运行状态、完整 TCP 采样、本机 Redis/Sentinel 进程及应用关联均核实后，以 `INFERRED` 创建单节点；保留未观察到的历史或失联副本这一限制。实例主机 IP 仅标识所属资产，`declared_port_raw` 留空，真实端点以 `observedEndpoints` 保存为 `127.0.0.1:端口`，避免误称宿主机 IP 端口对外可访问。

Redis 使用宿主机网络的容器，如果已核对容器进程、启动脚本所加载的配置、当前复制状态与所有已发现 Sentinel 的监控视图，且相应 Sentinel 未记录任何副本，可依据这些观察以 `INFERRED` 建立单数据节点单元。必须保留 Sentinel 覆盖不完整、历史失联副本以及仲裁能力的限制；Sentinel 本身不计入数据实例。宿主机网络的端口必须与直接监听证据对应，不能按普通 Docker 发布映射处理。

对绑定宿主机地址的 Redis 主节点，可在启动脚本和 PID 文件确认配置归属、实际复制状态及客户端列表无在线副本、已发现 Sentinel 视图无关联、现存完整 Redis 日志可读且近期仍更新并未记录复制事件时，以 `INFERRED` 建立单数据节点。现存日志与已发现 Sentinel 的范围不等于全量历史或全网覆盖；日志过旧、截断、不可读，或者存在历史副本线索时不得套用此规则。直接监听端点保留实际资产 IP、端口和协议。

对再次专项复核的 Redis 单节点，可结合当前版本的进程与启动配置、`INFO replication`、完整 `CLIENT LIST` 副本标志、已发现 Sentinel 视图、较长时间上下游采样及无 DevOps 应用关联，以 `INFERRED` 创建；历史日志缺失或过旧时必须保留历史失联副本未知的限制。容器未使用配置文件时必须核实入口脚本和参数、进程网络空间、实际容器监听及 Docker 发布映射，不能虚构配置文件。上下游报告达到连接数上限时，不得将其“零下游”单独当作全量连接证明；需独立核对 Redis 复制状态和客户端列表，并保留截断警示。上游与下游方向仍为检测工具基于监听端口的推断，采样无法证明历史或未来状态。

对于进程的实际启动配置文件尚未定位的情况，若 Redis 运行时配置及复制状态可读取、应用关联已排除、长时 TCP 采样和客户端列表均未发现在线副本、已发现 Sentinel 无冲突，可基于当前观测以 `INFERRED` 创建单数据节点；配置文件路径标记 `UNIDENTIFIED`，保留候选文件与运行参数不一致、历史失联副本未覆盖等限制，不宣称无配置文件或复制关系已被永久排除。

对于日志中存在历史副本的 Redis，若用户明确确认该历史副本 IP 已退役，应将原始用户确认、确认时间、历史端点及退役时间未知分别保留为来源证据；结合当前运行状态、TCP、配置、应用关联和已发现 Sentinel 的观察，可按当前单数据节点以 `INFERRED` 建档。不得将已退役端点创建为当前实例，也不能将用户对一个地址的确认扩大为对其他未识别历史事件的确认。

### Elasticsearch 多节点核查导入

- `runtime/elasticsearch_catalog.py` 从数据卷 `checks/elasticsearch-review/latest.json` 预览，`--apply` 要求当前来源版本和两小时内的核查；脱敏报告按内容哈希保存到 `checks/elasticsearch-review/evidence/`，权限为 0600。来源命名空间为 DevOps 来源加 `:elasticsearch`。
- 多节点单元须各节点的进程身份、网络与监听、三环境应用候选、集群 UUID、节点 ID 和完整节点视图交叉一致，节点查询无失败；相同集群名称不足以归并。单节点须有同一节点返回的 `discovery.type=single-node` 生效设置；或按用户明确的当前观察口径，结合完整节点视图、上下游采样及独立 socket 采样，在未发现其他已知 ES 节点或 transport 连接且无未解析非 HTTP 连接时，以 `INFERRED` 建档，保留观察窗口和历史失联成员未知的限制。仅有单节点视图、接口认证失败或成员缺失保持待核实；文件描述符警告须由独立监听与连接枚举补充验证。`Elasticsearch_cluster_序号` 在数据库按类型分配，环境为 `UNIDENTIFIED`，成员变化、节点已绑定其他单元时不自动合并或拆分。
- 实例保存实测 `observedEndpoints`、HTTP/transport 发布地址、节点角色、版本和证据引用。通配监听不冒充资产 IP 的直接监听，声明端口留空；`coverageState=PARTIAL` 和 `INFERRED` 保留观察范围限制。

### Kibana 归入 Elasticsearch 单元

- `runtime/kibana_catalog.py` 使用当前版本的 Kibana 只读核查、进程持有的 TCP 连接、已建档 Elasticsearch 节点的身份及实时 PID/启动计数和监听交叉验证。所有配置目标必须唯一映射到同一既有 ES 单元，且观察到 Kibana 进程或经前后校验的子进程实际连接；目标未建档、跨单元、身份变化或应用关联冲突时保持待核实。关联为 `INFERRED`，不是 ES 集群成员或数据节点关系。
- 以独立 `:kibana` 来源将 `componentRole=KIBANA`、`relationship=ELASTICSEARCH_CLIENT` 的服务实例添加到 ES 单元的 `UNIDENTIFIED` 环境；实例观察保留监听、配置端点、实际连接目标、ES 节点身份及配置路径依据，页面标注“Kibana（配套服务）”。一个资产上的 Kibana 身份已绑定其他单元时停止而不自动迁移；重复导入幂等，ES 原生节点来源与成员检查保持独立。配置路径有多个候选时，仅在候选均可读、目标一致且当前连接与已验证 ES 匹配时关联，路径仍记为未知。证据位于数据卷，不包含认证信息。

### RabbitMQ 当前单节点核查导入

- `runtime/rabbitmq_catalog.py` 基于当前版本的 DevOps 和 JumpServer 快照及 `checks/rabbitmq-review/` 中本轮四份只读报告生成预览；`--apply` 在事务内导入，检查快照未切换并要求实时证据在两小时内。报告组合按内容哈希保存到数据卷 `checks/rabbitmq-review/evidence/`，不含 Erlang cookie 或认证信息。本轮输入文件名与核查版本绑定；后续版本须重新核查并更新输入，旧报告不能直接用于新版本。
- 当前规则要求 RabbitMQ 管理节点 PID 与目标进程启动计数相符、所有已知及运行中成员均只有本节点、静态 `cluster_nodes` 为空、PID 监听可核实；容器还需进程树、容器状态与发布端口一致。同机 DevOps 应用端口缺失或与服务端口冲突时保留待核实；用户明确确认不负责管理 RabbitMQ 的缺端口应用可按来源版本、资产 ID、环境、应用 ID 和声明类型精确排除，确认本身纳入不可变证据，不能据此忽略其他应用或端口冲突。单节点归组为 `INFERRED`，仅覆盖当前视图，不排除历史成员或未来变化。
- 来源使用 DevOps 来源加 `:rabbitmq`，节点来源身份包含资产 ID、节点名和容器名；同一节点名在不同资产可重复，同一资产的已有节点身份变化或多实例不自动合并。`RabbitMQ_cluster_序号` 按类型事务分配，环境为 `UNIDENTIFIED`，覆盖为 `PARTIAL`。通配监听的声明端口留空，容器发布端口标记 `DOCKER_PUBLISHED`，原始监听按宿主机或容器网络空间保留。

### Canal 本地独立 Server 核查导入

- `runtime/canal_catalog.py` 从当前版本快照及数据卷 `checks/canal-review/` 的定向只读报告生成预览；`--apply` 要求版本一致、实时证据不超过两小时，事务写入并将组合证据按哈希存入数据卷 `checks/canal-review/evidence/`。本轮规则仅覆盖经专项复核的 Canal 1.1.6 本地配置模式，不将 Admin 管理或 ZooKeeper 协调的候选当作单机。
- `canal-local-single-v1` 要求 Server 启动类和进程身份一致，本地配置文件可读、早于进程启动，ZooKeeper 为空、无 Admin、无其他 Canal JVM/环境覆盖；核对宿主机命名空间、实际 Spring 文件实例类和导入、destination 目录、PID 回环监听及无同机 DevOps 部署。相同 destination 不构成归组依据。
- 来源为 DevOps 来源加 `:canal`，实例身份使用资产 ID 与实际启动配置路径；同资产的身份变化或多实例需人工复核。`Canal_cluster_序号` 在事务内按类型分配，环境 `UNIDENTIFIED`，覆盖 `PARTIAL`，单节点结论为 `INFERRED`。实际监听保存在 `observedEndpoints`，回环和通配地址不冒充资产 IP，声明端口留空。历史、未来状态与未采集成员不由本轮观察推断。

### Canal Admin 和 ZooKeeper 核查导入

- `runtime/canal_admin_catalog.py` 根据可用的 Admin 分页清单、实际主配置、destination 详情及 Server 进程监听，仅处理 Admin 明确登记为单机、主配置无 ZooKeeper 且各 destination 无协调覆盖的 Server。`runtime/canal_admin_zk_catalog.py` 处理 Admin 明确登记为集群、当前仅一个 Server 且与 ZooKeeper Server 注册、运行中 destination 成员及选主地址相互一致的编组；对于共享命名空间的 Admin 单机，还须核实全部注册节点可对应、各自 destination 的成员和名称没有重叠。两者均需当前来源版本、有限时效及可排除的 DevOps 关联；用户明确确认的应用排除须按来源版本、资产、环境和应用 ID 保存，不以相同 ZooKeeper 命名空间或 destination 名称单独归组。
- 两种规则共享 `:canal` 来源、持久序号和事务锁；同一资产配置路径已有不同 Admin、节点或编组依据时停止并要求复核。组合证据保存至配置数据卷，包含 Admin 观察与 ZooKeeper 脱敏视图，不保存认证信息或完整配置。Admin 未运行的 destination 与 ZooKeeper 未观察到运行成员的状态单独保留；当前单个 Server 注册不能证明历史或未来成员关系。

### Canal 用户指定节点、编组待确认

`runtime/canal_pending_catalog.py` 只在用户针对当前来源版本、资产 ID 与 IP 明确要求单独建档，且 Server 进程、启动配置和监听可核实、应用关联已排除、Admin 不可达证据仍有效时导入。节点记录保留 `groupingState=PENDING`、`groupingConfidence=UNKNOWN`、`groupingBasis=USER_PER_NODE_PENDING`；单节点仅为目录展示，不表示已证明独立部署或不存在其他成员。用户确认、来源及访问限制随不可变组合证据保存在数据卷，不自动合并或拆分。

### MongoDB 部署目录与 DMS 托管实例

- MongoDB 进程和用户确认的 DMS 托管服务均使用独立平台 UUID、`MongoDB_cluster_序号` 与 `UNIDENTIFIED` 环境；来源观察及用户确认保存在数据卷的不可变证据中。进程监听、容器发布端口、服务与集群归组分别保留证据；用户确认归组为 `INFERRED`，不能替代无法读取的运行配置。
- DMS 托管服务以用户确认的云实例 ID 建一个 `MANAGED_SERVICE` 实例；`attributes.serviceEndpoints[]` 保留各 DMS 地址、host 和 port，`portBasis=DMS_RECORD`，来源记录及观察时间保留在实例观察中。多个地址不表示多个物理节点；主机 IP 未知时保持空值，不能将采集租户等同于云资源实际所有者，也不由 DMS 登记推断可达性或健康。该目录建档不改变 DMS 快照、资源宽表或拓扑。

### PostgreSQL 用户确认建档

- `runtime/postgresql_catalog.py` 仅处理当前来源版本中用户明确确认分别建档的两套内嵌进程和两个 DMS 云实例；验证来源未变、进程观察、DMS 切片及证据时效，事务写入并按类型分配持久序号。环境为 `UNIDENTIFIED`，覆盖为 `PARTIAL`，归组依据为用户确认，置信度 `INFERRED`；重复导入按来源身份保持幂等。
- GitLab 进程提权受限、监听和有效配置未知；EventLog 进程的回环监听有直接证据，但管理查询需要认证，复制状态均保留 `UNKNOWN`。托管实例保留 DMS 登记端点与来源记录，不推断物理节点、可达性、健康或资源所有权；用户确认、核查限制及脱敏证据保存在配置数据卷。

### Jenkins 用户确认建档

- `runtime/jenkins_catalog.py` 仅处理当前版本中用户明确确认独立编组的 3 个 controller；校验进程、Jenkins home、同机 DevOps 候选、网络空间、监听及容器映射后事务导入。以资产、home 与容器身份匹配并分配 `Jenkins_cluster_序号`；环境为 `UNIDENTIFIED`、覆盖 `PARTIAL`，归组为 `INFERRED`。用户确认和脱敏只读核查按内容哈希保存在数据卷。
- 容器内部监听与宿主机发布端口分开记录，通配监听不冒充资产 IP 的直接监听；agent 关联未核实，不能将 agent 当作 controller 成员或由当前观察推断完整部署清单、历史及未来状态。

### MySQL DMS 用户确认建档

- `runtime/mysql_managed_catalog.py` 按用户明确确认的 50 个云实例 ID 事务创建托管服务单元，以内容摘要绑定原始 DMS 记录、来源版本和确认范围；不含云实例 ID 的记录保持待核实。环境 `UNIDENTIFIED`，覆盖 `PARTIAL`，用户确认归组为 `INFERRED`，重复导入保持幂等。
- 同一云实例在不同 DMS 采集租户重复登记且地址一致时，所有租户、DMS Tid、来源键及各自观察时间均保留在 `sourceRecords[]`，服务端点去重；地址冲突、重复来源键或采集切片不完整时停止导入。每个云实例一个 `MANAGED_SERVICE`，不虚构物理节点或主机 IP；DMS 注册不证明实际所有权、可达性、健康或不同云实例之间不存在复制关系。

### MySQL / MariaDB 进程用户指定建档

- `runtime/mysql_process_catalog.py` 仅处理当前版本中用户明确指定分别建档的 17 个进程；确认绑定资产、进程观察及同机 DevOps 部署范围。经实际版本检查的 16 个 MySQL 使用 `MySQL_cluster_序号`，MariaDB 使用独立技术类型及 `MariaDB_cluster_序号`。环境为 `UNIDENTIFIED`，覆盖 `PARTIAL`，逐进程归组依据为用户指令、置信度 `INFERRED`；复制及应用管理关系保留 `UNKNOWN`，不以用户指定归组推断复制状态。
- 宿主机监听端点保留直接观察；Podman 的容器监听另存在 `containerObservedEndpoints`，未验证宿主机数据库端口映射时不显示为宿主机端点。提权失败的 MariaDB 保留监听未知，不能把快照的模糊端口当成直接监听。证据及用户确认按内容哈希保存数据卷，来源与 DMS 目录分离，重复导入保持幂等。

### 请求路径中的 Kong 查询时证据

`PRODUCT` 另有两台已核实的生产 Kong 网关 `10.58.16.5`、`10.58.6.145`。到达其 `IP:8000` 时，通过对应 JumpServer 资产只读查询网关本机的 `127.0.0.1:8001`，因为容器无法直接访问这两个 Admin 地址。导出使用来源快照中的唯一资产和 Kong 监听证据，失败保留原因。

请求链路识别已核实的 Kong Admin 地址：`PRODUCT` 的 `10.179.4.220:8001`、`10.179.4.73:8001`，以及 `TEST` 的 `10.179.2.144:8001`。只有链路实际到达对应环境的 `IP:8000` 才只读查询该节点的 Admin API。同环境的多个网关各自查询，观察按代理端点区分。查询时从 route、service、upstream 和正权重 IP target 获取证据并附观察时间；结果不写入拓扑快照，健康状态和插件行为未核实。仅唯一可能匹配且无需未知请求条件、正则或其他未支持路由条件的 route 可继续；接口失败、路由不唯一或无法识别时保留未解析。target 按 IP 和端口与部署关联；不得将 Admin 端口当成请求路径的后端端口。Nginx 转发 URI 基于已采集的 `proxy_pass` 推导，未采集的 rewrite 和 Host 覆盖可能改变结果，路径置信度保留推断与警告。未指定环境或 `SIMULATION` 不自动选择 Kong。

请求查询到达有 Kong 证据的代理端点后，由 Kong 解析器承接，查询失败时保留该网关的未解析路径。页面在入口路径相同且观察到的转发配置、Target 集合、应用与仓库一致时，合并显示 Kong 网关、Target 和部署实例。配置差异与未解析候选保留，各代理端点的原始查询证据仍分别记录。

同一环境中多个 DevOps 部署声明了相同 IP 和端口时，请求解析可使用该端点的 JumpServer `appPorts` Java 进程观察收窄候选：必须有 PID、所有端口观察一致且运行时应用名精确匹配唯一候选应用。应用名与部署的关联为 `INFERRED`，保留观察时间和原始证据；观察缺失、冲突或无法唯一匹配时仍保留全部歧义候选，不修改原始部署声明。

### Kubernetes 进程采集

服务器巡检的 `inspection.kubernetes` 是独立的只读采集结果：`status` 为 `complete`、`partial`、`failed` 或 `not_collected`，旧快照缺失不代表没有 Kubernetes；`warnings` 保留不完整原因。最多检查 512 个非系统进程、其中最多对 64 个 Pod 进程检查 TCP 监听。`processes[]` 保留宿主机 PID、启动时钟 tick、Pod UID、容器 ID（可能为空）和网络命名空间，关系来自 `/proc/PID/cgroup`，并对照原进程启动时间及采集前后启动 tick；身份不一致时丢弃。可用时从 CRI 运行中容器和 Pod 清单取名称、命名空间、容器名及镜像，仅在容器 ID 和 Pod UID 同时匹配时补充，不读取环境变量或完整 inspect。缺少 CRI、Python、权限或工具时保留已有 cgroup 证据，名称等字段留空。

Pod 监听保存在 `processes[].listeners[]`，包含地址、端口、TCP 和直接 PID 所有权证据；通过 `nsenter` 查询该进程的网络命名空间并在前后复核 PID 与网络空间。`listenerStatus` 为 `observed`、`unknown` 或 `not_collected`，空记录不能证明无监听。它独立于宿主机 `processes[].ports`，不证明宿主机端口发布、网络可达、业务归属或应用部署关系。该采集不使用 kubeconfig，也不会推断未验证的集群、Service 或部署单元。

### API 监测环境标签

`GET /api/api-monitoring/environments?version=<导出来源版本>` 在请求版本为当前激活版本或当前选中的回退导出版本且已就绪时，从该版本 DevOps 快照返回去重的 `ip`、`port`、`appId`、`environment` 部署声明；部署端口为空时使用应用声明端口，无效地址或端口不返回。页面匹配导出中的最终服务 IP 和端口，已匹配应用还要求应用 ID 一致；无应用 ID 的匹配只作为端点环境候选。多个环境保留为待确认，无匹配为未知。该标签是快照声明，不是实时运行环境确认，也不修改导出和拓扑。

API 监测的 `GET /api/api-monitoring/processes?version=<导出来源版本>` 在相同版本约束下从导出来源版本 JumpServer 快照生成有直接监听 PID 支持的端点进程类型，区分 Java/Tomcat 与明确的非 Java 类型；资产重复、类型未知或冲突、推断 PID、绑定地址不匹配或进程采集不可用时不输出分类。页面仅将有效后端中最终端点确认非 Java 的记录显示在前端；前端 URL 沿用原导出 URL，部署目录未知留空。分类是快照口径而非实时探测或部署目录确认，不改写导出或拓扑。

### Docker 进程监听观察

JumpServer 采集在具备提权且 Docker 清单可用时，针对与唯一容器 init 进程有父子关系的非系统进程，最多检查 32 个（Nginx 优先）。探针使用 `/proc` 的完整容器 ID、进程启动时间和启动 tick、容器 init PID 以及前后网络空间和 cgroup 核对身份；仅在独立容器网络空间通过 `nsenter` 和 `ss` 观察到该 PID 直接持有的 TCP 监听才记录。宿主机网络或身份不完整、监听查询失败的观察不冒充空监听，汇总 `dockerProcessListeners` 标记 `partial`；超过上限标记 `truncated`。Docker 不可用或未提权时标记 `not_collected`。

进程可选 `dockerListeners` 保存 `containerId`、`networkNamespace`、`startTicks`、`listenerStatus=observed`、`listeners[] = {address, port, protocol: tcp, confidence: EXACT}`，以及与这些监听端口对应的 Docker `publishedPorts[] = {containerPort, hostIp, hostPort}` 配置。端口映射不证明转发成功或网络可达。该字段独立于宿主机 `ports`、`inferredPorts` 和 `appPorts`，不将容器监听当成宿主机端点，也不自动加入拓扑或应用匹配；旧快照缺字段表示未采集。

API 监测优先展示激活版本的可用 Nginx 导出；缺失或损坏时使用创建时间早于当前版本的最近可用旧导出，显示来源版本、生成时间和过期提示。环境标签及进程分类使用导出来源版本，不能混用新快照；无可用导出时保留缺失状态。

### Kong 配置缓存

环境巡检在数据卷 `kong-admin-cache/<环境>/<网关IP>.json` 按网关保存完整 Upstream、Service、Route、Target 的最小匹配字段，权限 0700/0600，配置可能包含内部路由信息。首次未命中时实时读取，完整成功后原子替换；分页或任一查询失败不覆盖旧缓存。容器启动后及每半小时自动逐台刷新已配置的生产和测试网关，状态位于数据卷 `kong-config-schedule/`；网络异常、HTTP 429 或 5xx 每页最多尝试三次并退避。Upstream 清单取得后其他查询失败标记部分完成，继续其余查询，保留上次完整缓存，最近 100 条部分完成或失败记录含逐项错误；无法取得 Upstream 清单标记失败。重启后补跑一次。巡检优先使用缓存，页面和报告标注观察时间及配置可能已变化，不能将缓存当成实时状态或健康证据。Kong 部署单元按当前实例 IP 与已配置网关唯一匹配后，可只读查看和搜索这些精简缓存字段；Route 条件仅保留存在与否，不包含条件值。API 流量分析保留同一缓存时效限制；请求链路的独立实时查询不使用此缓存。

用户指定 `10.179.4.73` 和 `10.58.16.5` 分别以 Kong 节点建档，先通过 JumpServer 实时核对 Admin node ID 和主进程，并对照当前快照的进程监听；依据及用户逐节点要求保存在 `checks/kong-review/evidence/`。两者环境为 UNIDENTIFIED，编组为 PENDING / INFERRED，不代表已确定集群边界；未复核完整 worker TCP 或历史成员。

### API 流量分析时间范围

环境巡检的 `apiTrafficDays` 接受 1、2、3、7、14、21、30，默认 1。范围以巡检分析时北京时间自然日计算，包含当天，1 个月按 30 天；任务与报告保留请求日期范围。仅读取该范围内已提交的日分片和活动日志，活动日志逐行按时间过滤；尚未分片的原始归档不扫描并报告覆盖缺口，未命中不能证明无流量。日分片按来源摘要隔离，同名归档身份变化时同步停止并保留既有分片；现有 1 或 2 个月保留期仍适用。

### 环境巡检报告与历史

Excel 下载名使用 `<应用名>-YYYY-MM-DD-HH-mm-ss.xlsx`，时间取任务完成时的北京时间。历史任务缺少来源应用名时使用任务保存的部署单元名称。

Excel 的 `Nginx` 表同时展示快照路由和由 API 监测后端导出匹配到当前端点的入口。同一入口的多个导出后端汇为一行，原始匹配明细仍可在 `API监测入口` 表查阅。旧导出版本与时间、Kong 配置缓存观察时间分别保留在对应的核查限制表。Kong 巡检说明列出已完整查询的网关 IP 和匹配的 Upstream Target 数。

Dubbo 说明依据已分析的应用配置，只有同时识别到注册中心配置和显式 Provider 或 Consumer 声明时才展示对应角色、名称与已解析的注册中心端点，否则将该配置核查标记为「已完成」，说明与巡检日志显示「非Dubbo 服务」，并跳过注册中心查询。未取得可分析的配置时保留未知原因。配置声明与 ZooKeeper 注册查询结果分别记录，配置中的名称不作为运行时注册证据。

`GET /api/catalog/environment-check?history=1&unitId=<部署单元>&environment=<正式环境>&before=<可选任务ID>` 按相同单元和环境倒序读取数据卷 `checks/<任务ID>/environment-job.json`，每页最多 20 条，以 `nextCursor` 继续；历史可跨来源快照版本。列表只返回任务摘要和 Excel 是否可下载，不读取原始日志或 TCP 报告。缺少或损坏的记录跳过，失败、中断及未生成报告的任务仍保留状态；旧任务缺少 `selectedItems` 时从巡检项状态还原。查看详情和下载复用既有按 ID 接口，历史数据不因新巡检而覆盖。历史列表和详情按当前规则显示有明确完成证据的旧任务状态，已归档的 Excel 和运行日志保留原始结果。


### WAF 2.0 每日采集

`waf-snapshot.json` 为版本化云资源快照，存放于容器数据卷；全量同步和单独同步均按启用的 AccessKey 租户采集，Cookie 租户跳过并保留旧切片及原观察时间。当前覆盖中国内地默认资源组内 WAF 2.0 CNAME 域名配置，不覆盖 WAF 3.0、境外区域或其他资源组；`complete` 仅表示所标明范围内采集完成。`tenants[]` 保留采集账号、凭据版本、观察时间、实例状态、API 版本和 `coverage`，未购买实例须有 API 明确返回才记为空。`instances[]` 每条为域名配置，保留 `domain`、`instanceId`、`AccessType`、`Cname`、`SourceIps`、`HttpPort`、`HttpsPort`、`HttpToUserIp`、`HttpsRedirect`、`Version`、`ResourceGroupId` 及租户身份；不会保存任意请求头或证书信息。分页、详情或清单一致性检查失败时不发布新版本。源站是配置而非健康或可达性证据，未指定回源端口不得自行假定。


历史版本统计中的 `wafDomains` 是该版本 WAF 快照的域名配置条数，不表示本次任务一定刷新了所有租户；不可用或损坏的快照显示为未采集，空清单显示为 0。旧版本的统计在读取时按其自身快照补算，不修改历史文件。

### WAF 拓扑及请求路径

拓扑生成读取来源版本的 `waf-snapshot.json`；旧版本缺少该文件时保持兼容。每条 WAF 2.0 CNAME 配置创建租户隔离的 `WAF` 节点，并以 `WAF_ORIGIN` 保留配置的源站地址与 WAF 观察时间。只有启用的 DNS CNAME 记录同时匹配受保护域名和 WAF CNAME 时，才建立到 WAF 的边；共同使用同一 CNAME 的不同域名使通用图关联标为 `AMBIGUOUS`。请求路径还要求前一跳 DNS 的域名与当前请求 Host 完全一致，并核对当前协议、监听端口及 HTTP 强制跳转状态。多个配置保留全部候选。

WAF 源站 IP 与唯一 JumpServer 资产关联、云账号不冲突且满足 WAF 2.0 的 HTTP 80 标准条件时，可按阿里云默认规则推断 HTTP 80 回源并检查该资产的同端口 Nginx 路由；标记 `INFERRED`，并提示回源端口未单独采集及连通性未知。其他协议、端口或资产不唯一时保持未解析，不按 IP 猜测 NAT、CLB 或应用。已采集的 Nginx upstream 主机名和端口可继续到现有 DNS 记录，保留运行时 DNS 视图、Host 覆盖和 URI rewrite 未核实的提示。WAF 记录的是配置，不证明当前流量、源站健康或可达性。Nginx 转发后的 Host 与 URI 如依赖未采集的覆盖或 rewrite，沿用既有推断和警告。


WAF 源站按请求协议和配置推断的端口，与同一 JumpServer 资产有 PID、匹配绑定地址的 Nginx `appPorts` 观察一致时，优先展示该进程监听证据；它不证明 WAF 实际回源端口或网络可达。进程观察缺失、PID 不明或仅绑定不同地址时保留原有推断与警告，不能把同机其他监听端口替换为回源端口。多个后端路径保留，页面在同等路径长度下优先展示带 PID 监听证据的路径并列出其他候选；进程种类或端口相同不代表唯一应用归属。


### Tomcat 监听进程与部署候选

拓扑可为 TCP 监听端点保留 JumpServer 的 Tomcat 进程证据。同一 IP 必须只有一个资产，端口必须只有一条含唯一 PID 且绑定地址匹配的监听记录，且该 PID 对应的 Tomcat 进程直接持有该端口。进程采集必须完整。`-Dcatalina.base` 的 Tomcat 实例名须与 `-Danchor.domainName` 一致，或在该应用名之后带下划线和纯数字实例编号。证据包括 PID、端口、观察时间及名称匹配依据，省略完整启动命令。

请求解析优先匹配 DevOps 中声明的 IP 和端口。同环境的同端口部署有多个候选时，可用上述证据收窄到唯一同名部署。IP 和端口没有声明匹配时，可用同一证据关联请求环境内同 IP、同名且端口为 `unknown` 的部署。唯一关联标记为 `INFERRED`，多候选保留 `AMBIGUOUS`。原始 DevOps 部署端口保持其采集值。

### 阿里云账单按需采集

在项目根目录执行 `docker --context lenovo exec -i -w /app/runtime envscope-local python3 - legacy-aliyun 2026-12 --collect < environment-web/runtime/aliyun_billing.py`。仅支持 AccessKey。将 --collect 换成 --ecs-only 仅回采指定月份 ECS 明细，换成 --ip 加地址查询当前清单对应实例（查询可用 YYYY）。--dms 仅检查登记云 ID，--link-rds 用已采集前十中的 RDS 实例实时查询网络地址和端口并生成候选。无自动调度。

数据卷 billing/<tenant>/<YYYY-MM>/top.json 或 ecs.json 按文件原子替换，包含 overview、按 ProductName 合计的 top、codes、rows、differences（明细减概览）、account、collectedAt。仅 CNY，PretaxAmount 含负数，不代表摊销成本。ECS 使用较新文件，按租户唯一当前 IP、账号 OwnerID 与 InstanceID 精确匹配，未匹配为未知。年度按当前实例追溯，无历史 IP 归属推断。rds-links.json 记录账单采集时间 billTime、端点、DMS resourceKey 候选和按实例去重的金额，更新 top 后需重新生成。当前端点匹配仅 INFERRED，不证明历史归属。文件含敏感信息，不纳入仓库或公共静态目录。
