---
name: pkgserver-missing-package-restore
description: 当 DevOps 部署 rsync 报 `change_dir ".../buildpkg/prod/<app><时间戳>..._zoom/<app>" failed: No such file or directory`（code 23，total size is 0），即 pkgserver(10.179.2.153) 上某次构建的制品目录丢失时，从正在运行该应用的目标服务器上把在线版本回灌还原到 pkgserver 缺失路径，使部署流程可重跑。覆盖两种应用形态：解压 war（tomcat docBase 目录）与 Spring Boot 可执行 jar（-exec.jar）。需在用户确认后执行写操作。
---

# pkgserver 丢失制品目录还原（从在线运行实例回灌）

## 适用场景

DevOps 平台部署时 rsync 报错：

```
rsync: change_dir "/data/devops/buildpkg/prod/<app><时间戳>-<构建号>-<分支>-<人>_zoom/<app>" failed: No such file or directory (2)
rsync error: ... (code 23) ... sender=3.1.2
total size is 0 speedup is 0.00
```

含义：pkgserver `10.179.2.153`（rsync 模块 `Jenkins_package`，根 `/data/devops`，认证用户 `devops`）上，该次构建对应的制品目录整层不存在。需要把目标服务器上**当前在线运行的版本**原样铺回该缺失路径。

## 固定事实（已核实）

| 项 | 值 |
|---|---|
| pkgserver | `10.179.2.153`（主机名 `*_DevopsHttp`） |
| rsync 模块 | `Jenkins_package`，path=`/data/devops`，auth user=`devops` |
| 制品根 | `/data/devops/buildpkg/prod/` |
| 目录层级（jvlp 标准） | `<app><时间戳>-<构建号>-<分支>-<人>_zoom/` （外层构建目录） └─ `<app>/` （内层同名子目录 = 应用本体） |
| 目标服务器凭据 | 在线实例的 `/etc/rsyncd.passwd`（用户 `devops`）对 `153::Jenkins_package` 有读+写权限 |
| 访问通道 | 必须走 JumpServer（见 jumpserver-server-access skill），禁止宿主机直连 |

## 两种应用形态

### A. 解压 war / tomcat docBase 型（如 openapi-schedule）
- 进程命令行含 `-Dcatalina.base=/opt/apache-tomcat_<app>` 且 `-Danchor.domainName=<app>`。
- 真实应用路径看 `conf/server.xml` 里 `<Context docBase="...">`，通常是 `/var/www/webapps/<app>`。
- 内层 `<app>/` 内容 = `index.jsp + META-INF/(MANIFEST.MF + maven/...) + WEB-INF/(web.xml + classes/ + lib/*.jar)`。
- **不含** tomcat 容器（bin/conf/logs/webapps 的 docs/examples/manager/ROOT 默认页都不要）。

### B. Spring Boot 可执行 jar 型（如 short-links-web）
- 进程命令行含 `-jar /var/www/webapps/<app>/<app>-exec.jar --spring.profiles.active=prod`。
- 内层 `<app>/` 内容 = `<app>-exec.jar` + `<app>-exec.out`(0字节) + `resources/`(空) + `WEB-INF/classes/`(空壳)。

## 执行步骤（严格按序，先只读后写）

### 1. 从 rsync 报错解析出关键参数
- 外层目录：`/data/devops/buildpkg/prod/` 后面那一整段 = `<app><时间戳>-..._zoom`
- 内层子目录 = `<app>`（报错路径最后一段）
- 例：`openapi-schedule20221103-163839-1451-master-caojl1_zoom/openapi-schedule` → app=`openapi-schedule`

### 2. 定位在线运行实例（目标服务器 IP 用户已提供）
```
hostname
ps -eo pid,user,etimes,args | grep -i <app> | grep -v grep
```
确认进程存在、记录 etimes（判断是否刚被部署重启）。

### 3. 定位应用本体部署路径
- war 型：`grep -i 'docBase\|Context' /opt/apache-tomcat_<app>/conf/server.xml | grep -v '<!--'`
- jar 型：从进程命令行直接读 `-jar` 后的路径。
确认该目录存在、`du -sh`、`find -type f | wc -l`、列顶层条目。

### 4. 在 pkgserver 153 确认缺失并建目录
```
# 确认缺失（应 No such file or directory）
ls -la /data/devops/buildpkg/prod/<外层目录>/ 2>&1

# 建两层缺失目录
mkdir -p /data/devops/buildpkg/prod/<外层目录>/<app>
touch /data/devops/buildpkg/prod/<外层目录>/<app>/.write_test && echo WRITE_OK && rm -f .../.write_test
```

### 5. 找同类制品结构参照（对齐层级，可选但推荐）
```
# war 型参照 phoenix-open-web；jar 型参照 active-marketing-offline（*-exec.jar 模式）
find /data/devops/buildpkg/prod/<参照app>*/ -maxdepth 2 | head
ls -la /data/devops/buildpkg/prod/<参照>/<app>/
```

### 6. 从在线实例 rsync 回灌（用实例本地的 /etc/rsyncd.passwd）
```
rsync -a --stats /var/www/webapps/<app>/ \
  devops@10.179.2.153::Jenkins_package/buildpkg/prod/<外层目录>/<app>/ \
  --password-file=/etc/rsyncd.passwd
```
注意源路径末尾带 `/`（同步目录内容而非目录本身）。

### 7. 落盘核对（在 153 上）
```
ls -la /data/devops/buildpkg/prod/<外层目录>/<app>/
du -sh /data/devops/buildpkg/prod/<外层目录>
find /data/devops/buildpkg/prod/<外层目录> -type f | wc -l
```
对比源端的文件数、大小、顶层条目是否一致。

### 8. 幂等 dry-run 校验（在在线实例上）
```
rsync -a --dry-run --stats /var/www/webapps/<app>/ \
  devops@10.179.2.153::Jenkins_package/buildpkg/prod/<外层目录>/<app>/ \
  --password-file=/etc/rsyncd.passwd
```
期望 `Number of created files: 0`、`transferred: 0`、`change_dir` 不再报错。

## 判读与约束

- **只读源、只写 pkgserver**：绝不改动/重启在线运行实例；源端只 `rsync -a` 读取。
- 目录内容按 jvlp 结构对齐，不含 tomcat 容器/日志/临时文件。
- rsync `speedup` 大不代表成功；以 dry-run 的 `created files: 0` 为最终判据。
- 回灌完成后提示用户去 DevOps 平台重跑该部署计划验证。
- status 阶段若 curl 返回 `000` 而非应用错误，先区分是"应用没起来"（看 catalina.out）还是"健康检查端口配错"（比对 server.xml Connector 实际监听端口 vs 平台 http1.1_port）。

## 已知成功案例

| 应用 | 形态 | 在线实例 | 缺失外层目录 | 回灌结果 |
|---|---|---|---|---|
| openapi-schedule | war(docBase) | 10.58.6.134 / 10.179.4.24 | openapi-schedule20221103-163839-1451-master-caojl1_zoom | 807 文件/78.5MB，dry-run 0 差异 |
| short-links-web | jar(-exec.jar) | 10.179.4.238 | short-links-web20221205-134250-1666-prod-chenglei_zoom | 6 条目/50MB，dry-run 0 差异 |
