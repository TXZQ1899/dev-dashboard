# TheOne 新 DevOps 平台 JDK 21 JAR 构建与部署改造历史

截至 2026-12-02（北京时间）

新 DevOps 平台在 `10.179.2.152:18090` 发布了 `JDK_21_Jar` 构建入口。现有 `app` 类型可以选择 JDK 21，保存时校验指定分支的 Maven 配置，发起构建还需要匹配 Jenkins 制品登记。TEST 旧实例从 `war8` 改成 `app` 时，按新填报的 POM 校验包型。通用构建已用 `phoenix-order` 完成端到端验收。完整的部署、重启、停止和运行详情联调覆盖该应用的独立 TEST 试点。 [新 DevOps 平台](http://10.179.2.152:18090/) · [原始试跑实录](TheOne-JDK21构建部署试跑实录与改造清单.md)

| 阶段 | 主要交付 | 验收范围 |
|---|---|---|
| 首轮试跑 | 新 Jenkins、参数化构建、制品库和 `phoenix-product` 单机运行 | 三个 Phoenix JAR 构建成功，product 独立 TEST 部署健康为 `UP` |
| 副本准备 | 复制 TheOne、OPS-ADMIN、CMDB，拆分端口和后台任务 | 副本登录、查询、TEST 实例编辑及 IP 保存 |
| 第一批 | JDK 21 枚举、表单、持久化及试点隔离 | 独立试点配置可保存，原生部署入口受限 |
| 第二批 | JDK 21 路由映射及只读预览 | 解析 Jenkins、制品、资源类型及 11 个预览动作 |
| 第三批 | `phoenix-order` 构建、验包回执、运行模板 | Jenkins #14 与制品库本地验包 |
| 第四批 | 独立 TEST 资源及 11 步部署 | TheOne `1495082`，应用启动并达 `UP` |
| 第五批 | 失败阻断、自动恢复和手动回退 | 4 类演练及原生回归 `1495095` |
| 环境页增强 | 停止、部署、四步重启、原生详情和 Kong 配置 | 停止 `1495116`、部署 `1495105`、四步重启 `1495140` |
| 正式发布及修复 | 通用入口、POM 校验、WAR 转 JAR、保存反馈和权限修复 | `phoenix-order` #16，JDK 8 与包型错误回归 |

## 1. 首轮试跑与旧链路核查

### Jenkins 和制品库

- 在 `10.58.9.227:8080` 部署 Jenkins `2.580.3 LTS`，通过 `jenkins.service` 运行。固定 Amazon Corretto `21.0.13.1`（`/opt/jdk-21`）及 Maven `3.9.16`（`/opt/apache-maven-3.9.16`）。`/etc/jenkins/phoenix-maven-settings.xml` 解析私服父 POM 和依赖。流水线执行 `clean package`，使用已验证的 Wagon 传输及时限参数。Git 检出复用 Codeup SSH 身份和固定主机指纹。
- 建立固定分支试跑任务 `phoenix-jdk21-smoke`，原地重命名为 `JDK_21_Jar`，保留历史与 Job 权限。#5 跑通全量 Maven 构建，#6 验证 TheOne 触发，#8 验证三个可执行 JAR 入库。随后改成按应用发布单个 JAR。
- 新增 `/etc/jenkins/jdk21-jar-apps.conf` 和 `/etc/jenkins/jdk21-jar.sh`。映射按应用 ID 约束应用名、仓库、批准分支、JAR 路径、入库目录和已有 Git 身份。参数是 `APP_ID`、`GIT_URL`、`GIT_REF`、`res_id`，最后一项用于关联 TheOne 场景资源。无登记应用、仓库不匹配或分支不匹配会在构建前拒绝。
- 设置 TheOne 触发身份 `theone-phoenix-trigger` 的 `Overall/Read` 及任务级 `Job/Read`、`Job/Build`。Token 由服务端受限文件管理，页面和构建记录仅显示任务及队列信息。
- 在制品库 `10.179.2.153` 增加 `Jenkins_jdk21_smoke` 独立上传模块，限制写入专用目录并拒绝读取和 `--delete`。首轮 product 单机部署另有既存的 `Jenkins_jdk21_product_test` 只读模块。原 `Jenkins_package` 继续承载旧链路。新制品目录为 `/data/devops/buildpkg/jdk21-smoke/phoenix/<应用名>/jenkins-<构建号>-<提交前12位>/`，先发布 JAR、`SHA256SUMS`，最后写 `READY`，记录应用、分支、提交、构建号及 TheOne 资源。
- 试跑修正了 Maven 版本不足、私有父 POM 解析和新 Jenkins 服务账号无法读取旧 rsync 凭据等问题。#4 曾以退出码 `143` 结束，现存日志不足以确定终止原因。 [构建历史](http://10.58.9.227:8080/job/JDK_21_Jar/) · [试跑技术细节](TheOne-JDK21构建部署试跑实录与改造清单.md#5-有效尝试和未跑通的路径)

| 应用 | ID | 批准分支 | 归档文件 | 早期验证 |
|---|---:|---|---|---|
| `phoenix-order` | 1532 | `release-test-jdk21` | `phoenix-order-web-exec.jar` | Jenkins #9，TheOne `1494902` |
| `phoenix-product` | 1508 | `release-test-jdk21` | `phoenix-product-web-exec.jar` | Jenkins #10，独立 TEST 部署 #13 |
| `phoenix-preprocess` | 1566 | `release-test-jdk21` | `phoenix-preprocess-web-exec.jar` | Jenkins #11 |

### 首轮新增的 TheOne 资源和 product 脚本

- 构建试跑使用 TEST 资源 `38516`、动作 `40`、脚本 `1985`。product 独立部署使用 TEST 资源 `38517`、动作 `41`、脚本 `1986`，目标是 VM `2969`（`10.58.9.227`）。两条链路按 Jenkins 队列号定位实际构建并校验参数。
- 增加 `/usr/local/sbin/theone-phoenix-product-jdk21-deploy` 和 `phoenix-product-jdk21-test.service`。脚本从受限模块拉取制品，验证 `READY` 和 SHA-256，写入 `/opt/theone-test/phoenix-product-jdk21/releases/`，用 `current` 链接激活版本并保留失败恢复能力。服务以 `phoenixproduct` 运行，独立日志目录是 `/var/lib/phoenix-product-jdk21-test/logs/`，HTTP 绑定 `127.0.0.1:6001`。TEST profile 关闭服务注册及 XXL-Job 管理端注册。
- Jenkins #12 验证了取包，启动暴露 systemd JSON 引号及 Logback 旧日志目录问题。修正后 `1494928` 对应 Jenkins #13，制品库和目标机复核摘要一致，实际进程使用 JDK 21，健康为 `UP`。 [Jenkins #13](http://10.58.9.227:8080/job/JDK_21_Jar/13/console)

### 旧链路给出的改造边界

使用 `app-api` 仿真运行 `1494935` 核实原生 11 步。旧 Job 名由应用类型、环境、版本控制类型、分片和 JDK 组成，也支持数据库中的固定 Job 映射。旧 `JDK18` 意为 Java 1.8。Deploy 决定构建 Job，资源类型和动作脚本决定取包、运行环境与生命周期。Install 用的旧 `spring-boot.tar.gz` 包含脚本及 JDK 8。Spring Boot 框架和嵌入式容器随业务 JAR 发布，例如 product #13 的业务包使用 Spring Boot `4.0.7`。JDK 21 的独立运行模板提供安装、配置、健康和启停能力。旧 JVM 参数 `PermSize`、`MaxPermSize` 不适用于业务 JDK 21。 [旧原生运行详情](http://devops.folidaymall.com/theone-web/ops/app/deploy/searchPlandetail?sceneId=285&objectId=19316&objectType=deploy_type)

## 2. 副本准备与发布方式

后续在线补丁的定位、Javassist 构建、发布验收及回退流程见 [TheOne 副本 DevOps 平台改造与在线补丁指南](theone-jdk21/TheOne副本平台改造与在线补丁指南.md)。

| 项目 | 实施 |
|---|---|
| 应用树 | 从 `/var/www/webapps` 复制 `theone-web`、`ops-admin`、`cmdb-web` 到 `/opt/devops-jdk21-lab/apps/`，排除应用类目录内的运行日志。 |
| 服务与端口 | 新增 `devops-jdk21-lab-nginx.service`（对外 `18090`）、`devops-jdk21-lab-theone.service`（回环 `18091`）、`devops-jdk21-lab-cmdb.service`（回环 `18080`）。Nginx 分发 SPA、`/theone-web/` 和 `/cmdb-web/`。 |
| Tomcat | 使用原 Tomcat 运行时，副本有独立 `CATALINA_BASE`、配置、日志、临时目录和 work 目录。禁用自动部署和 shutdown 端口，使用独立的 `JSESSIONID_JDK21_THEONE` 与 `JSESSIONID_JDK21_CMDB`。 |
| JDK 边界 | TheOne 和 CMDB 副本继续运行在 `/opt/jdk1.7.0_79`。新增 Java 类按 Java 7 编译为 class major `51`，插桩类沿用与副本兼容的旧字节码版本。Jenkins 编译应用及业务 JAR 运行使用 Java 21。 |
| 数据源和后台任务 | 沿用共享数据库。修改副本 `spring-config-quartz*.xml`、`spring-config-shiro.xml` 和 CMDB 的 `spring-config-jms-processor.xml`，关闭 Quartz、Shiro session 定时检查和五个消息监听器。`resources.properties` 的 `shiro.uid.cookie.domain` 设为空。副本 `dubbo.properties` 使用独立应用名及端口 `28081`、`28082`，provider 的注册设置为 `register=false`。 |
| CMDB RPC | 副本必要的 CMDB 服务通过本机 `dubbo://127.0.0.1:28082` 引用，限在副本端口。第四批再补 Salt 回环连接的字节码适配。 |
| 发布和回退 | 依据已部署类及反编译结果，用 Javassist 对具体方法插入逻辑。先在隔离发布目录编译，核验 class major、调用点和 SPA chunk 摘要映射，再备份目标文件并原子替换。重启限于相关副本服务，检查回环登录页，启动失败时恢复备份。 |

副本先验证登录、应用查询和 TEST 配置保存，再逐批发布。应用配置及新增资源记录写入共享数据库，应用类型、实例 ID、场景、资源 ID 和 VM ID 用来区分不同路径。服务器核查从 `lenovo` Docker context 的 `envscope-local` 容器经 JumpServer 进行。

## 3. 第一批 项目和测试实例支持 JDK 21 字段

| 类型 | 类、配置或脚本 | 改造 |
|---|---|---|
| 修改枚举 | `com.lvmama.plugin.dubboflow.property.JdkVersionType` | 增加 `JDK21("21", 4)`，原枚举值及映射顺序保留。页面展示 `JDK 21`，保存值统一为 `JDK21`。 |
| 新增 Java 类 | `com.lvmama.ops.deploy.extra.Jdk21PhaseOne` | 实现试点范围检查、值归一化、独立配置保护和部署禁用异常。 |
| 修改已有类 | `OpsApplicationController` | 在 `create`、`update` 进入持久化前验证试点类型及版本。试点别名更新跳过对该别名调用 CMDB 应用更新。 |
| 修改已有类 | `OpsAppInstanceConfigController` | 在 `create`、`update` 校验所属应用和 JDK。试点 `saveVminfo` 与更新保护阻止把配置绑定到既有 VM 部署。 |
| 修改已有类 | `OpsAppDeployFacade` | 在 TEST、仿真及生产相关入口限制第一批试点进入原部署流程。 |
| 构建与发布脚本 | `PatchPhaseOne.java`、`PhaseOneProbe.java`、`build-remote.py`、`publish.py` | 生成并验证 Java 7 补丁，编译输出发布到副本的 `WEB-INF/classes`，同步更新前端静态资源映射。 |
| 前端 | OPS-ADMIN 应用新建、编辑及实例新建、编辑表单 | 通过试点别名和 ID 控制下拉选项。按活跃 chunk 内容重新计算文件摘要，并同步更新 SPA 入口。 |
| JVM 参数 | `theone/bin/setenv.sh` | 增加 `-Dtheone.jdk21.phase1.appId=1916`。 |

从 `app-api`（应用 `1433`，旧 TEST 配置 `18421`）派生隔离试点 `app-api-jdk21-lab`（`1916`）及独立配置 `18555`，写入 `ops_app`、`ops_app_instance_config`。这一批的验收点是 JDK 下拉、保存和回显，以及原生部署入口的试点拦截。后续实际构建试点换到已升级源码的 Phoenix。

## 4. 第二批 资源路由与只读预览

- 新增 `Jdk21Routing`，把隔离 TEST 配置映射到资源类型、Jenkins Job 和 JAR。新增 `Jdk21RoutePreviewController`，提供 `/ops/jdk21/preview?configId=...`，展示解析出的仓库、ref、JDK、Job、制品、资源类型和动作。前端在相关实例增加「预览已保存路由」。
- `PatchPhaseTwo.java` 扩充既有控制器和执行器。更新 `OpsApplicationController`、`OpsAppInstanceConfigController` 的试点检查调用。修改 `OpsAppDeployFacade.deployTest` 及通用 `deploy` 的防误执行检查。修改 `AbstractOpsManageAppExecutor.getResourceActionIdByEnvAndAppType` 和 `createSceneResource`，将命中试点的资源解析与执行保护放在创建资源之前。修改 `DeployJarApp.setProp` 与 `updateConfig`，为试点解析 `JDK_21_Jar` 和 `JDK21`，保留原有的执行保护。
- 共享库新增 `app-api-jdk21-preview`（配置 `18556`）和资源类型 `166`（`spring-boot-jdk21-test`）。`to_resource_prop` 增加预览属性，`to_resource_action` 增加 11 个禁用占位动作，`is_valid='N'`。配置不绑定 VM，原 `app-api` TEST 配置 `18421` 可用于 JDK 8 对照。
- `migrate.py` 按试点标识检查、登记和核对记录。`publish.py` 发布补丁，`StageTwoProbe.java` 核对 JDK 21 与旧路由行为。`ip-editor.py` 处理试点表单的空 IP 值。

| 位置 | 配置及值 |
|---|---|
| 副本 JVM | `theone.jdk21.phase2.configId=18556`、`theone.jdk21.phase2.resourceTypeId=166`、`theone.jdk21.phase2.jenkins=http://10.58.9.227:8080` |
| 资源类型 `166` | `jdk_version=JDK21`、`runtime_java=/opt/jdk-21/bin/java`、`dp_jobname=JDK_21_Jar`、`dp_jenkins_url=http://10.58.9.227:8080` |
| 资源类型 `166` | `PROP_NAME_FILE_NAME=spring-boot-jdk21-runtime-<version>.tar.gz`、`pkg_repository_server_ip=10.179.2.153`、`artifact_name=app-api-exec.jar` |
| 资源类型 `166` | `http1.1_port`、`health_url` 为空，`deploy_enabled=false` |

[旧 JDK 8 路由预览](http://10.179.2.152:18090/theone-web/ops/jdk21/preview?configId=18421) · [第二批 JDK 21 预览](http://10.179.2.152:18090/theone-web/ops/jdk21/preview?configId=18556)

## 5. 第三批 phoenix-order 构建和制品验收

- 试点改为 `phoenix-order`（`1532`）。新增独立 TEST 配置 `18557`，名称为 `phoenix-order-jdk21-build`，类型 `app`、`JDK21`、`release-test-jdk21`、`rootPom=pom.xml`。第三批仅配置构建，VM 留空。旧应用默认仍为 `war8/JDK18`，旧 TEST 配置 `18472` 继续保留。
- 共享库新增资源类型 `167`（`spring-boot-jdk21-test-phoenix-order`）。以类型 `166` 为起点，设置 `artifact_name=phoenix-order-web-exec.jar`、`PROP_NAME_FILE_NAME=spring-boot-jdk21-runtime-1.0.0.tar.gz` 及 `http_install_url`。延续禁用生命周期占位记录。副本 JVM 增加 `theone.jdk21.phase3.configId=18557` 和 `theone.jdk21.phase3.resourceTypeId=167`。
- 新增 `PhoenixOrderBuildController`，提供 `/ops/jdk21/phoenix-order`。校验会话、试点范围和提交令牌，显示队列、构建和验包状态。调整 `Jdk21PhaseOne`、`Jdk21Routing` 和 `Jdk21RoutePreviewController`，增加订单配置的路由、产物和预览。OPS-ADMIN 应用详情新增入口，实例表单认出独立 JDK 21 配置。
- 新增构建代理服务 `devops-jdk21-lab-phoenix-build.service`，通过 `phase-three-ipc/submit.sock` 接收副本 Web 进程的请求。`submit.py` 提交，`broker.py` 用 Unix socket 对端凭据核验请求 UID 及试点范围，工作进程使用 `theone-jdk21-ci`，`build.py` 提交 Jenkins 并按精确队列号、构建号、请求参数和归档路径核对结果。状态原子写入 `/opt/devops-jdk21-lab/phase-three-state/`，构建用锁串行化。Jenkins 凭据沿用已登记服务身份。
- 用户选择在制品库 `10.179.2.153` **本地验包**。这一批未给副本添加制品读取权限。`verify-repository.py` 核对版本目录、`READY`、`SHA256SUMS`、Manifest 和主类字节码，`attach-receipt.py` 将回执关联到同一次构建。副本记录在验包后由 `BUILT` 转为 `READY`，`repositoryVerification=VERIFIED_LOCAL`。#14 的基线版本是 `jenkins-14-fbef138716dd`。 [Jenkins #14](http://10.58.9.227:8080/job/JDK_21_Jar/14/) · [试点构建页](http://10.179.2.152:18090/theone-web/ops/jdk21/phoenix-order)

### 安装包库新增文件

| 文件 | 用途 |
|---|---|
| `spring-boot-jdk21-runtime-1.0.0.tar.gz` 及 SHA-256 清单 | 版本化运行模板。目录包含 `install.sh`、`configure.sh`、`health.sh`、`start.sh`、`stop.sh`、`runtime.properties` 和初版 systemd unit。 |
| `amazon-corretto-21.0.13.1-theone-linux-x64.tar.gz` 及 SHA-256 清单 | Linux x86_64 的 JDK 安装包。模板可校验版本、厂商及 SHA-256，目标存在同版本时复用。 |
| `publish-runtime.py` | 在 `/data/devops/install_packages/theone-jdk21/phoenix-order/1.0.0/` 发布模板、JDK 和各自的校验清单。相同版本已存在时复核摘要。 |

TEST 第四批的实际执行以部署脚本和专属 systemd unit 为准。它复核已安装的 Corretto 21 并下载验证模板，目标机应用配置、发布切换和运行由后续脚本处理。 [运行模板目录](http://devopspkg.folidaymall.com/install_packages/theone-jdk21/phoenix-order/1.0.0/)

## 6. 第四批 phoenix-order TEST 部署

场景 `283`、应用 `1532`、配置 `18557`、资源类型 `167`、部署资源 `38519`、计划 `16998`，目标 VM `2969`（`10.58.9.227`）。绑定原生动作的共享库记录由 `register.py` 增量登记。它用数据库锁、事务及明确的作用域检查，新增 `to_scene_resource`、11 条有效 `to_resource_action` 和 `to_plan`，并复核写入的 Groovy 脚本摘要。旧订单 WAR 实例 `18797` 在 `10.58.9.217`。按当时授权停止 `227` 上的 product JDK 21 服务，将该节点用于订单联调，Jenkins 继续运行。

### Java 及目标机文件

| 文件 | 改造 |
|---|---|
| `PhoenixOrderDeployController.java` | 新增部署及详情入口 `/ops/jdk21/phoenix-order/deploy`。验证应用、配置、用户、目标资源和 #14 验包回执，调用原生计划。 |
| `PhoenixOrderBuildController.java` | 增加从构建页跳转到独立 TEST 部署的入口。 |
| `PatchPilotActionLog.java` | 修改已有 `SceneResourceActionLogFileAppender.getLogFilePath`。试点资源的动作日志写入副本 `phase-four/build-logs/<执行号>/<资源ID>/<动作记录ID>`，解开共享日志目录阻塞。后续四步重启时纳入 `38520`。 |
| `PatchPilotSaltLoopback.java` | 修改已有 Dubbo `AbstractClient.getConnectAddress`。仅副本的 `IApiSaltService` 连接 `127.0.0.1:28082` 时保留回环地址，解决旧客户端重写连接地址的问题。 |
| `action.groovy`、`register.py`、`release.py` | Groovy 模板校验场景、资源、VM 等绑定并经 Salt 执行固定脚本。`register.py` 写入资源与计划。`release.py` 固化应用、配置、动作顺序及回执约束。 |
| `target.py`、`kong.py` | 目标机执行 11 步，校验归档、生成配置、管理版本路径及服务，处理回环跳过与健康检查。`kong.py` 负责隔离 TEST upstream 的目标权重核对和更新。 |
| `DisableWarRegistration.java`、`build-compat.sh` | 构建外置 `phoenix-order-test-compat.jar`，在 `test` profile 和回环绑定下关闭旧 WAR 的服务注册 Bean。业务 JAR 保持原验包摘要。 |
| `phoenix-order-jdk21-test.service` | 由 `phoenixorder` 运行，用固定 JDK 21 的 Spring Boot `PropertiesLauncher` 加载业务 JAR 和兼容类。读 `/opt/theone-test/phoenix-order-jdk21/runtime.env`，日志写入 journald 和 `/var/lib/phoenix-order-jdk21-test/logs/`。 |

运行目录为 `/opt/theone-test/phoenix-order-jdk21`，含 `releases/`、`current` 和受保护的配置文件。目标机的 `/opt/theone-jdk21/phoenix-order/` 保存脚本、`scope.json`、`receipt.json`、`runs/` 和候选回执目录 `approved/`。TEST 配置使用 `test` profile、Nacos namespace `phoenix`、group `test`、data ID `phoenix-order-test.yaml`，回环绑定 `127.0.0.1:6003`，健康端点为 `/phoenix/order/actuator/health`。使用 `227` 的既有 Jenkins 归档部署，复制前后复核 SHA-256，`153` 继续就地验包。 [第四批脚本](theone-jdk21/phase-four/) · [部署运行 1495082](http://10.179.2.152:18090/theone-web/ops/jdk21/phoenix-order/deploy?build=1495082)

### 11 个原生动作如何落地

| 动作类型 ID | 脚本记录 ID | 动作 | 第四批行为 |
|---:|---:|---|---|
| 1 | 2017 | Install | 校验 Corretto 版本、模板 SHA-256、账号和目录，安装或复用 systemd unit。 |
| 8 | 2018 | InstallFlume | 确认试点使用 journald，记录 `SKIPPED_FLUME`。 |
| 19 | 2019 | Configure Anchor | 确认服务命令未启用 Java Agent，记录 `SKIPPED_ANCHOR`。 |
| 5 | 2020 | Update Configuration | 暂存 TEST profile、Nacos 配置、绑定地址、端口和日志设置。 |
| 20 | 2021 | rsync center | 核验 `153` 的本地验包回执，记录 `VERIFIED_LOCAL`。 |
| 11 | 2022 | Deploy | 核对回执所指的精确 Jenkins #14 归档和摘要。 |
| 18 | 2023 | Sync Status | 将归档放入独立版本目录并复查完整性。 |
| 25 | 2024 | PullOut | 回环试点记录 `SKIPPED_KONG`。配置了合格目标时，按目标权重摘流。 |
| 4 | 2025 | Stop | 通过 systemd 停止服务，检查 PID 和端口。 |
| 3 | 2026 | Start | 原子切换版本及环境文件，启动并验证 PID、版本、监听地址和健康。 |
| 24 | 2027 | PushIn | 再次验证健康。回环试点记录 `SKIPPED_KONG`，具备目标绑定时方可恢复权重。 |

`1495082` 的 11 个原生动作均返回 `SUCCESS`。其中 7 步实际执行，Flume、Anchor、PullOut、PushIn 共 4 步有明确的跳过记录。Start 的新 PID 为 `16243`，健康检查 HTTP 200、`UP`。

## 7. 第五批 故障阻断和回退

- 在 `target.py` 中按尝试 ID 保存各动作状态、候选版本、上一版本、生效环境文件及当前切换锁。Stop 前复核制品、旧进程及可恢复状态。Start 或 PushIn 健康检查失败会恢复旧版本链接及环境文件，按原运行状态恢复服务。失败尝试阻断后续动作。已完成的幂等步骤可以复用，关键健康检查重新执行。
- 新增 `phase-five/rehearse.py` 做隔离故障演练，使用 #14 为基线、#15 为候选。两次构建来自同一 Git 提交，各自有独立的 Jenkins 归档与 SHA-256。计划 `16998` 仍绑定已验包的 #14。
- 更新 `Jdk21RoutePreviewController` 及预览显示，能看到目标 VM、资源 `38519`、计划 `16998` 和当前有效动作。`phase-five/route-preview.patch` 保留对应预览修改。对照验证 `app-api` 旧 JAR 资源类型 `70`、旧 Job `lv_app_test_git_1_jdk18`，以及订单旧 WAR 资源类型 `124`。两条旧运行实际使用 Java 8。 [第五批脚本](theone-jdk21/phase-five/) · [订单 JDK 21 路由预览](http://10.179.2.152:18090/theone-web/ops/jdk21/preview?configId=18557)

| 演练 | 结果 |
|---|---|
| 临时 JAR 改动 1 字节 | Deploy 拒绝，Sync Status 阻断，基线进程保持运行。 |
| 候选启动失败 | Start 记录失败，PushIn 阻断，自动恢复 #14 及原环境文件，健康为 `UP`。 |
| 候选健康超时 | 临时端点能证明候选启动，标准探针未收到 `UP`，超时后恢复 #14。首次演练使用了错误的 HTTP 判据，记录为 `ABORTED`，重试改用有效的健康判据。 |
| 手动回退 | #15 标准健康检查通过，执行回退后 #14 重新启动，原环境文件摘要一致。 |

清理故障注入后，TheOne 原生计划 `1495095` 复跑成功，基线 #14 和实时健康均通过复核。 [第五批原生回归](http://10.179.2.152:18090/theone-web/ops/jdk21/phoenix-order/deploy?build=1495095)

## 8. TEST 环境页、Kong 和原生运行详情

### 环境操作入口与脚本

- 新增 `PhoenixOrderEnvironmentController.java`、`environment-controls/publish_front.py`，在应用详情的「测试环境」为订单 `18557` 增加独立实例卡片。展示运行状态、当前版本和 PID，提供停止、重启、部署、运行详情。控制器校验场景、资源、计划、目标和现有试点操作权限，检查并发未结束的执行。
- `register_environment.py` 增加专属 `to_action_type`、`to_plan` 和 `to_resource_action`，目标为 `38519`。由 `environment-controls/action.groovy` 调用 `environment.py`，使用 TheOne 执行号派生唯一尝试 ID，并输出结构化日志。停止补齐 `PullOut → Stop`。部署复用 11 步和 #14，原先停止的实例在失败回退时保留停止状态。
- `register_restart.py` 新增专属重启资源类型 `168`（`spring-boot-jdk21-test-order-restart`），复用类型 `167` 的有效属性，新增资源 `38520` 及计划 `17002`。复用原生动作类型 `25 → 4 → 3 → 24`，通过 `restart.py` 分步执行 `PullOut → Stop → Start → PushIn`。按重启前已验包版本及运行配置启动，保留上一发布的回退记录。旧重启计划 `17000` 继续可查。
- 运行详情统一进入 `/ops/app/deploy/searchPlandetail` 和原生 `planRunDetail.jsp`。订单 JDK 21 用 `sceneId=283&objectId=38519&objectType=deploy_type&pilotConfigId=18557` 区分试点资源，支持附加 `build` 查看指定运行。旧 `/environment/runs` 跳转仍保留运行号。四步重启的独立资源日志纳入同一详情。 [环境页源码](theone-jdk21/environment-controls/) · [订单测试环境页](http://10.179.2.152:18090/#/project/application/info?id=1532)

### Kong 配置和验证范围

共享库的全局配置键 `kongApi_url_test` 指向 `http://devops.folidaymall.com/kong_api_test`，`kongApi_url_prod` 指向 `http://devops.folidaymall.com/kong_api_prod`，`kongApi_url_uat` 指向 TEST 管理入口。旧订单 WAR 资源 `37942` 使用 TEST upstream `test-phoenix-order-upstream`，已核对其目标 `10.58.9.217:6003`。客户端支持带 `/kong_api_test` 前缀的 Admin API。JDK 21 试点 `38519` 使用回环监听，当时未配独立可接流量的 TEST upstream。模拟联调覆盖摘流失败阻断 Stop、确认摘流后再停、健康通过才回切。

| 验收 | 证据 |
|---|---|
| 停止 | `1495116` 记录 `SKIPPED_KONG` 及 Stop 成功，最终 PID 为 `0`。 [停止记录](http://10.179.2.152:18090/theone-web/ops/jdk21/phoenix-order/environment/runs?build=1495116) |
| 部署 | `1495105` 从停止状态完成 11 步，4 步显式跳过，新 PID `26670`，健康 `UP`。 [部署记录](http://10.179.2.152:18090/theone-web/ops/jdk21/phoenix-order/environment/runs?build=1495105) |
| 原生四步重启 | `1495140` 在标准页面显示四条动作，PID 从 `31500` 变为 `1575`，健康 `UP`，切换锁释放。 [重启记录](http://10.179.2.152:18090/theone-web/ops/app/deploy/searchPlandetail?sceneId=283&objectId=38519&objectType=deploy_type&pilotConfigId=18557&build=1495140) |
| 详情兼容 | 已验证 JDK 8 的 `1494815`、JDK 21 的 `1495116` 和旧分享链接跳转到 `1495105`。 |

| 环境操作 | 资源 ID | 计划 ID | 动作类型 ID | 脚本记录 ID |
|---|---:|---:|---|---|
| 环境页部署 | 38519 | 16999 | 42 | 2028 |
| 初版环境页重启 | 38519 | 17000 | 43 | 2029 |
| 环境页停止 | 38519 | 17001 | 44 | 2030 |
| 四步原生重启 | 38520 | 17002 | 25、4、3、24 | 2031、2032、2033、2034 |

## 9. 通用构建正式发布

### 新增及修改清单

| 类型 | 文件或类 | 实施 |
|---|---|---|
| 新增 Java 业务辅助类 | `GeneralJdk21` | 判断副本范围和 JDK 值，取数据库配置，调用只读 POM 校验，区分错误并将结果转换为表单响应。 |
| 新增 Java 控制器 | `GeneralJdk21BuildController` | 提供 `/ops/jdk21/build?appId=...`。读取应用默认配置及符合条件的 TEST 实例，校验操作人、会话令牌和应用归属，发起构建前重验 POM 和制品映射。页面显示运行状态、构建号、分支、制品及验包状态。构建跟踪文件记录精确队列号。订单已有试点可传 `configId=18557`。 |
| 修改既有 Java 类 | `OpsApplicationController`、`OpsAppInstanceConfigController` | 注入保存前校验。应用新建、编辑和 TEST 实例新建、编辑按入口处理，校验不通过在写入之前返回。 |
| 更新新增的映射类 | `Jdk21PhaseOne`、`Jdk21Routing` | 扩展 `app` 范围，保留历史试点识别，并保护旧原生部署路由不误用 JDK 21 或已转换的测试配置。 |
| 构建工具 | `PatchGeneralJdk21.java` | 从原阶段控制器基线生成补丁。后续修复检查插桩次数，避免同一回调被重复套入。 |
| 前端 | `general-release/publish_front.py` | 更新 OPS-ADMIN 的应用和实例表单、项目快捷新建、应用详情构建入口。重算变更的 JS chunk 摘要，更新 webpack 映射与 `index.html`。 |
| 仓库校验 | `validate_pom.py` | 新 Jenkins 以 `/etc/jenkins/theone-validate-pom.py` 部署，由副本通过既有 Salt 调度以 `jenkins` 身份调用。只浅取指定 Git ref 并读取 POM 文件，使用既有 SSH 身份，校验主机指纹。 |
| 构建代理 | `broker.py`、`submit.py`、`build.py` | 在第三批代理上增加通用请求，复用已有 Jenkins 任务与凭据。按应用跟踪运行状态，验证队列、构建参数和精确 JAR 归档，继续保留订单旧构建入口与验包流程。 |

### 保存、发起构建与验收

1. 表单提交仓库、分支、`rootPom` 和 JDK。留空的 POM 路径使用 `pom.xml`。静态校验读取所选 ref 的 Maven 文件，解析编译插件的 `release`、`source/target` 和 Java 属性，处理仓库内的父 POM、Jenkins 已有 Maven 缓存中的父 POM及多模块。配置不可确认时提示核对输入，保存失败停留在原表单。POM 读取无需执行仓库中的 Maven 构建或插件。
2. 发起构建时，控制器读取已保存的配置并重验分支，只有应用 ID、仓库、ref 和产物路径与 Jenkins 登记匹配才提交。现有 Jenkins 任务再次校验这组参数。Jenkins 成功且找到归档后显示 `BUILT`。制品库本地核验回执登记后显示 `READY / VERIFIED_LOCAL`。通用入口覆盖应用级类型为 `app` 的应用，并单独支持已有订单试点 `1532 / 18557`。旧应用下的 TEST 实例转为 `app` 后，通用构建仍按应用级类型和登记范围判断。Phoenix 的现行 Jenkins 登记使用仓库根 `pom.xml` 构建并按固定路径选包。
3. `app-api`（配置 `18421`）以实际 `release-test` 的 JDK 8 POM 选择 JDK 21，提示「JDK版本选择错误」，数据库仍为 `JDK18`。
4. `phoenix-order` 从通用入口提交队列 `31`、构建 `#16`。归档 `phoenix-order-web-exec.jar`，制品库本地复核提交 `fbef138716dd2ad16cb3d05f57fb7bcebe448eb0`、SHA-256 `907b85a9901fcc1c364767a2d75665e4456fe73dea6cb7d89690cfb77a1fd4db`、`Build-Jdk-Spec=21`、主类 major `65` 和 Spring Boot `4.0.7`。回执已挂到同一次构建，版本 `jenkins-16-fbef138716dd`。 [通用构建 #16](http://10.179.2.152:18090/theone-web/ops/jdk21/build?appId=1532&configId=18557&run=2082b662-2fe3-4ce2-8224-7459b80e5350)

## 10. 发布后的问题与修复

| 问题 | 处理与验证 |
|---|---|
| 表单把 HTTP 200 的业务失败当成保存成功 | 实例与应用表单检查返回的业务码 `511`，显示后端 `massage` 并留在原页面。实测旧 JDK 8 分支提示「JDK版本选择错误」。 |
| 保存失败后按钮持续转圈 | OPS-ADMIN 将 `isSubmiting` 的复位移到共同退出路径。分别复测 `phoenix-product` 被拦截和 `app-api` JDK 8 失败，按钮恢复可点击。 |
| 构建页自动刷新覆盖另一标签页的 CSRF | `GeneralJdk21BuildController` 复用当前会话的令牌，保持会话校验。多标签页实测普通应用的旧试点配置仍能进入 POM 校验并得到预期错误。 |
| 历史 `war8` 类型误报「JDK版本选择错误」 | 先把错误拆成应用类型提示和版本提示。核对 product 旧部署 `18798`、配置 `18473`、资源 `37943`。旧节点 `10.58.9.217` 的展开包含 `WEB-INF`、制品内 POM 声明 WAR，Manifest 标记 `WarLauncher` 及 Java 1.8。当前 `test` 和 `release-test-jdk21` 分支的 product Web 模块 POM 均声明 JAR。JDK 21 的 Jenkins #10 和 #13 实际归档均为 JAR。 |
| TEST 实例从 `war8` 改为 `app` 时，须按新分支包型判定 | 修改 `validate_pom.py`、`GeneralJdk21` 和实例保存插桩。遍历指定 Maven 聚合 POM 的模块。WAR 或与 JAR 类型不符时返回「应用类型错误」。可确认 JAR 后再按所选 JDK 校验 Java 版本，保留独立的「无法确认」反馈。包型检查在从 WAR 改为 JAR 时也覆盖未选择 JDK 21 的场景。旧实例类型用于识别变更，旧 WAR 部署记录仍通过既有资源管理。 |
| 实例提示「无测试实例保存权限」 | 新校验初版误复用了应用级 `SceneMemberService` 的 `create/update`。修复后，实例新建和更新沿用 `BaseRestResCRUDController` 对应的 `PermissionList.assertHasUpdatePermission()`，权限资源为 `devops:OpsProjects:application:update`，在 POM 校验前执行。应用级保存和构建授权仍按各自入口检查。用真实 Shiro 权限类模拟仅有实例编辑权限的账号，验证原生权限能通过，并检查两处实例入口各调用一次校验。 |

迁移校验用真实 `phoenix-product` 的 `release-test-jdk21`、`phoenix-product/pom.xml` 通过 JAR 和 JDK 21 两项检查。另验证了 WAR、多模块夹带 WAR、默认 JAR、缺失 POM 和 JDK 8 等场景。浏览器用测试实例 `18473` 的缺失 POM 复测了校验错误和按钮恢复。该次验证没有代保存用户的迁移配置。实例保存后，旧 `war8` 部署资源及计划仍按原记录管理，JAR 部署要关联对应的运行模板和计划。 [实例编辑页](http://10.179.2.152:18090/#/project/application/instance/edit?id=18473&appId=1508) · [正式发布与修复源码](theone-jdk21/general-release/)

## 11. 共享库与运行文件索引

| 记录或位置 | 用途 |
|---|---|
| `ops_app`、`ops_app_instance_config`、`ops_app_deploy` | 分别记录应用默认配置、TEST 实例和实际部署。应用 ID、配置 ID 和部署 ID 各有独立含义。 |
| `to_resource_type`、`to_resource_prop`、`to_scene_resource` | 路由到资源模板与参数，绑定场景和 VM。第二批类型 `166` 为预览，第三及第四批类型 `167` 用于订单 JDK 21。 |
| `to_action_type`、`to_resource_action`、`to_plan` | 原生动作定义、资源类型绑定的 Groovy 实现和串行计划。部署计划 `16998`，四步重启计划 `17002`。 |
| `to_build`、`to_action_run` | TheOne 运行编号、动作时序和原生详情。Jenkins build number 用于定位制品，TheOne 运行号用于定位部署动作。 |
| `/opt/devops-jdk21-lab/releases/` | 副本各阶段的编译输出、安装脚本、配置及替换前备份。第一至第三批早期补丁以各阶段发布目录留存，仓库脚本目录主要覆盖第四批及之后。 |
| `phase-three-state/`、`phase-four/native.json`、`phase-four/build-logs/`、`environment-controls/scope.json` | 副本的构建与验包回执、原生部署绑定、动作日志和环境按钮计划映射。 |
| `/opt/theone-test/phoenix-order-jdk21/`、`/var/lib/phoenix-order-jdk21-test/` | 目标机的业务版本目录、运行配置、尝试状态、应用数据和日志。 |

通用构建、已保存的实例配置和实际部署是三个验收点。通用构建仍依据 Jenkins 制品登记，订单独立 TEST 路径已验证部署和回退。真实 Kong 摘挂流量、Flume、Anchor，以及 JDK 21 向仿真和生产的扩展仍需各自环境的联调验收。
