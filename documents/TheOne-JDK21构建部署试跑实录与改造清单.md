# TheOne JDK 21 构建部署试跑实录与改造清单

记录于 2026-12-01（北京时间）

## 1. 阶段结论

- **新构建链已经跑通。** 新 Jenkins `10.58.9.227:8080` 使用 JDK 21 和 Maven 3.9.16。现有试跑 Job 已原地改名为 `JDK_21_Jar`，支持按应用 ID、Git 仓库和分支构建，并按应用上传一个可执行 JAR。三个 Phoenix 应用均已实测。 [新 Jenkins Job](http://10.58.9.227:8080/job/JDK_21_Jar/)
- **JDK 21 单机部署已经跑通。** TheOne 独立 TEST 资源 `38517` 触发 Jenkins 构建，目标机从 `10.179.2.153` 拉包并校验，使用 systemd 启动 `phoenix-product`。TheOne 运行 `1494928` 成功，目标机实际运行 JDK 21，健康检查为 `UP`。 [TEST 部署资源](http://devops.folidaymall.com/theone-web/sceneResource?search.resourceName_like=TEST-phoenix-product-JDK21-DEPLOY-1508)
- **旧原生流程已逐步核实。** `app-api` 仿真部署 `19316` 的运行 `1494935` 有 11 个成功步骤。旧 Install 包携带 JDK 8 和脚本，业务应用 JAR 携带 Spring Boot。迁移需要覆盖 Install、外部配置、启停、健康检查和流量回切。 [原生仿真运行详情](http://devops.folidaymall.com/theone-web/ops/app/deploy/searchPlandetail?sceneId=285&objectId=19316&objectType=deploy_type)

首轮试跑的验收边界是 **Phoenix JDK 21 单机运行至健康检查**。订单试点的原生流程与回退结果见第 8、9 节。

## 2. 新 Jenkins、JDK 和构建工具

| 组件 | 配置与核实结果 |
|---|---|
| TheOne | 原平台部署在 `10.179.2.152`，沿用 TEST 场景的资源和动作机制调用新构建。 |
| 旧 Jenkins | `10.179.1.226`，原模板使用 JDK 8。历史配置中的 `JDK18` 和 Job 后缀 `_jdk18` 表示 JDK 1.8。 |
| 新 Jenkins | `10.58.9.227:8080`，Jenkins `2.580.3 LTS` 已完成初始化。systemd unit 为 `/etc/systemd/system/jenkins.service`，以 `jenkins` 账号运行。 |
| JDK 21 | Amazon Corretto `21.0.13.1`，安装在 `/opt/jdk-21`。核实了 Jenkins 构建日志中的 `java`、`javac` 和 Maven 实际使用的 JDK。 |
| Maven | 固定使用 `/opt/apache-maven-3.9.16/bin/mvn`。Phoenix 使用 `/etc/jenkins/phoenix-maven-settings.xml` 解析私服依赖。流水线用 `sh` 调用 Maven，因此 Maven Integration 插件无需作为前置。 |
| Codeup | 用新 Jenkins 上的 SSH Key 和固定的 `known_hosts` 检出。`phoenix.git` 已实际检出并构建，`app-server.git` 已用同一 Key 做过只读 `ls-remote`。 |
| 制品库 | `10.179.2.153` 是旧、新流程共用的 rsync 服务端。旧模块 `Jenkins_package` 的根目录是 `/data/devops`。 |
| 核查路径 | 通过 Docker context `lenovo` 的 `envscope-local` 容器查询 Atlas 数据和 TheOne，并按项目约定经 JumpServer 登录相关服务器、在需要时提权。 |

Phoenix 命令使用 `clean package`，并在此次私服访问环境下使用 `-Dmaven.resolver.transport=wagon`、`-Dmaven.wagon.http.pool=false`、`-Dmaven.wagon.rto=30000`。这些是已验证的 Phoenix 构建参数，后续项目可独立验证 Maven 配置及网络参数。

## 3. 从固定 Job 到按应用发布

### 首轮构建与 TheOne 触发

1. 创建 `phoenix-jdk21-smoke`，固定检出 `phoenix.git` 的 `release-test-jdk21`。构建 `#5` 跑通，核实了 22 个 Maven 模块、24 个测试及 17 个 Jenkins 归档文件。归档包括可执行 JAR 和普通模块产物。
2. 给 TheOne 创建 `theone-phoenix-trigger` 服务账号。全局权限为 `Overall/Read`，给试跑 Job 授予 `Job/Read` 和 `Job/Build`。在 Jenkins 用户安全页生成 API Token，由 TheOne 的试跑动作从服务端受限文件读取。动作以 `POST buildWithParameters` 入队，记录 TheOne 运行 ID 和 Jenkins 队列号。
3. TheOne TEST 构建资源 `38516` 的运行 `1494826` 对应 Jenkins `#6`，验证了从 TheOne 触发新 Jenkins。加上 rsync 后，TheOne 运行 `1494866` 对应 Jenkins `#8`，验证一次构建上传 3 个可执行 JAR。
4. 将同一个 Job 原地重命名为 `JDK_21_Jar`，保留构建历史和 Job 权限，更新 TheOne 动作调用路径。随后把固定 Git 检出和三包上传改成参数化、单应用发布。 [首轮成功 #5](http://10.58.9.227:8080/job/JDK_21_Jar/5/console) · [TheOne 触发 #6](http://10.58.9.227:8080/job/JDK_21_Jar/6/console) · [三包入库 #8](http://10.58.9.227:8080/job/JDK_21_Jar/8/console)

### Job 参数与应用映射

| 参数 | 用途 |
|---|---|
| `APP_ID` | TheOne 应用 ID。用它解析应用名、批准仓库与分支、SSH Key、制品路径和入库子目录。 |
| `GIT_URL` | TheOne 应用基本信息中的仓库地址，或者调用端传入的同一地址。Jenkins 与应用映射校验一致后，使用批准的 SSH 地址检出。 |
| `GIT_REF` | 已批准的 Git ref。当前三个 Phoenix 应用均使用 `refs/heads/release-test-jdk21`。 |
| `res_id` | TheOne 场景资源 ID，用于关联 Jenkins 与 TheOne。直接调用 Jenkins 做试跑时可留空。 |

应用映射在新 Jenkins 的 `/etc/jenkins/jdk21-jar-apps.conf`，校验、检出和上传在 `/etc/jenkins/jdk21-jar.sh`。流水线先校验，再清理工作区后检出，构建沿用全量 Maven `package`。rsync 阶段按应用的固定路径只选一个 JAR。已验证未知应用 ID、仓库不匹配和未批准分支均会被拒绝。

| 应用 | ID | 上传文件 | 验证入口与结果 |
|---|---:|---|---|
| `phoenix-order` | `1532` | `phoenix-order-web-exec.jar` | TheOne `38516`，运行 `1494902`，Jenkins [#9 成功](http://10.58.9.227:8080/job/JDK_21_Jar/9/console) |
| `phoenix-product` | `1508` | `phoenix-product-web-exec.jar` | Jenkins 参数化 API，[#10 成功](http://10.58.9.227:8080/job/JDK_21_Jar/10/console)，后来通过 TheOne 部署入口完成 #13 |
| `phoenix-preprocess` | `1566` | `phoenix-preprocess-web-exec.jar` | Jenkins 参数化 API，[#11 成功](http://10.58.9.227:8080/job/JDK_21_Jar/11/console) |

TheOne 资源 `38516` 从 `phoenix-order` 的应用基本信息读取仓库，再传给 Jenkins。`phoenix-product` 已有独立 TEST 部署入口 `38517`。`phoenix-preprocess` 目前验证了 Jenkins 参数化调用。`APP_ID` 和 `res_id` 属于不同的标识。

### 旧流程的按应用选包证据

- `app-api`（`1433`）和 `app-admin`（`1434`）共用 `backend-common/app-server.git`。此前检查的两条 TEST 记录均用 `release-test`。 `app-api` 的旧 Jenkins `lv_app_test_git_1_jdk18 #13372` 同次生成并归档了两个可执行 JAR，发布则按 `jar_name=app-api` 只筛出 `app-api-exec.jar`。旧模板使用 `**/target/${jar_name}*.jar`。`153` 的接收日志、文件和目标机拉取日志互相印证。 [app-api TEST 运行详情](http://devops.folidaymall.com/theone-web/ops/app/deploy/searchPlandetail?sceneId=283&objectId=19453&objectType=deploy_type)
- `app-admin` 对应 `lv_app_test_git_2_jdk18 #9942`，该 Job 使用同样的筛选规则。TheOne 部署成功，目标机可见 `app-admin-exec.jar`。该次旧 Jenkins 完整日志及 `153` 历史制品未找到，无法独立复核那次上传的文件清单。 [app-admin TEST 运行详情](http://devops.folidaymall.com/theone-web/ops/app/deploy/searchPlandetail?sceneId=283&objectId=19385&objectType=deploy_type)
- 新 Jenkins 的 SSH Key 已验证可以读取 `app-server.git` 的 `release-test` ref。该仓库还没有纳入当前 JDK 21 Job 的应用映射，实际 JDK 21 构建分支与构建结果仍待验收。

## 4. rsync 适配与 JDK 21 部署实测

### 制品库配置和验证

先从旧日志确认了两个方向。旧 Jenkins 构建后向 `153` 上传，部署时由目标机从 `153` 拉取。最初的旧链路样例是 `phoenix-online-order` TEST 的 TheOne 运行 `1494829`，对应旧 Jenkins `tcc_war8_test_git_0_jdk18 #4012`。该例上传的是展开后的 WAR 目录，后续 `app-api` 样例验证了可执行 JAR 的旧路径。 [旧 WAR 部署样例](http://devops.folidaymall.com/theone-web/ops/app/deploy/searchPlandetail?sceneId=283&objectId=18801&objectType=deploy_type)

| 模块 | 用途与权限 |
|---|---|
| `Jenkins_package` | 旧发布模块，路径如 `buildpkg/test`、`buildpkg/sim`。旧链路的上传和拉取均已核实。 |
| `Jenkins_jdk21_smoke` | 为新 Jenkins 增加的独立上传模块，根目录为 `/data/devops/buildpkg/jdk21-smoke`。仅允许 `10.58.9.227` 使用独立账号上传，拒绝读取和 `--delete`。上传密码文件由 `jenkins` 账号读取，文件权限为 `0600`。 |
| `Jenkins_jdk21_product_test` | 为部署目标增加的只读模块，范围为 `phoenix/phoenix-product`。仅允许 `10.58.9.227` 使用独立账号拉包，部署密码文件由 root 读取。 |

审核时确认，新主机上旧的 `/etc/rsyncd.passwd` 是 root 专用，Jenkins 进程无法直接读取。独立模块和凭据解决了这一点，同时将试跑写入限制在单独目录。用 `jenkins` 账号做过认证上传 dry-run，并验证上传模块拒绝读取。`#8` 的实际上传有三个 JAR，`#9` 至 `#11` 的实际上传各有一个 JAR。已在 `153` 核验 `READY` 和 `sha256sum -c SHA256SUMS`。

参数化后的制品使用以下目录结构。

```text
/data/devops/buildpkg/jdk21-smoke/phoenix/<应用名>/jenkins-<构建号>-<提交SHA前12位>/
    <应用名对应的可执行 JAR>
    SHA256SUMS
    READY
```

发布器先传 JAR 和校验清单，最后写入 `READY`。标记记录应用 ID、分支、完整提交、Jenkins 构建号和 TheOne 资源 ID。部署器按本次 Jenkins 构建号找版本，并复核这些字段和校验和。

### `phoenix-product` 单机部署

1. TheOne 原应用页的 TEST 实例 `18798`（资源 `37943`）在复核时仍指向 `10.58.9.217`，应用设置为 `war8 / JDK18`。在 TEST 场景 `283` 建独立资源 `38517`，绑定 `10.58.9.227` 的 VM `2969`，部署动作 ID `41`。通过只读探针确认 TheOne Salt 能以 root 在 `227` 执行。 [原 TEST 实例](http://devops.folidaymall.com/theone-web/ops/app/deploy/searchPlandetail?sceneId=283&objectId=18798&objectType=deploy_type) · [独立 TEST 资源](http://devops.folidaymall.com/theone-web/sceneResource?search.resourceName_like=TEST-phoenix-product-JDK21-DEPLOY-1508)
2. TheOne 提交 `APP_ID=1508`、应用仓库、批准分支和资源 ID，根据 Jenkins 队列号等待指定构建成功并核验参数。随后用 Salt 启动目标机的受控部署脚本，轮询目标机阶段状态。
3. `227` 从 `153` 的只读模块拉取这个构建的制品，核验 `READY`、JAR 名称和 SHA-256。部署脚本为 `/usr/local/sbin/theone-phoenix-product-jdk21-deploy`，应用版本存放在 `/opt/theone-test/phoenix-product-jdk21/releases/`，通过 `current` 链接激活。脚本有单实例锁和失败恢复逻辑。
4. `phoenix-product-jdk21-test.service` 以 `phoenixproduct` 运行，用 `/opt/jdk-21/bin/java` 启动 executable JAR。采用 `test` profile、TEST Nacos 配置和独立可写日志目录。应用 HTTP 监听 `127.0.0.1:6001`。本轮关闭应用服务注册和 XXL-Job 管理端注册，Kong 摘挂流量留待验收。
5. 第一轮 TheOne `1494921`、Jenkins `#12` 完成构建、上传、取包和 SHA-256 校验，启动失败。定位到 systemd 环境变量的 JSON 引号格式问题，修正后又发现 Logback 默认写旧 Tomcat 目录。改为应用专用日志目录后，用同一 JAR 验证启动和健康，再发起整链重跑。
6. 重跑 TheOne `1494928` 对应 Jenkins 队列 `25`、构建 `#13`，最终 `SUCCESS`。激活版本为 `jenkins-13-fbef138716dd`，我在制品库和目标机分别重验 SHA-256，并从进程确认 Java 路径为 `/opt/jdk-21/bin/java`，本机 `/phoenix/admin/actuator/health` 返回 `UP`。 [成功构建 #13](http://10.58.9.227:8080/job/JDK_21_Jar/13/console)

### 配置定位

| 位置 | 关键配置 |
|---|---|
| TheOne `10.179.2.152` | 构建资源 `38516`、动作 `40`、脚本 `1985`。部署资源 `38517`、动作 `41`、脚本 `1986`。Jenkins Token 文件为 `/etc/theone-ci/phoenix-jenkins.token`，由 root 以 `0600` 权限管理。 |
| 新 Jenkins `10.58.9.227` | `/etc/jenkins/jdk21-jar-apps.conf`、`/etc/jenkins/jdk21-jar.sh`、`/etc/jenkins/phoenix-maven-settings.xml`。测试运行服务为 `/etc/systemd/system/phoenix-product-jdk21-test.service`，应用日志目录为 `/var/lib/phoenix-product-jdk21-test/logs/`。 |
| 制品库 `10.179.2.153` | `/etc/rsyncd.conf` 中的旧模块、JDK 21 上传模块和 product TEST 拉取模块。两个试跑模块分别使用独立凭据文件。 |

## 5. 有效尝试和未跑通的路径

| 尝试 | 观察与结论 |
|---|---|
| 新 Jenkins 独立于旧 JDK 8 构建机 | JDK 21 构建和旧 Jenkins 模板可并行。试跑期间可追溯到具体 Job、版本和应用。 |
| 初次 Git checkout、构建 #1 | 克隆 `origin` 失败，达到了 checkout 重试上限。后续使用已配置的 SSH Key、固定 `known_hosts` 和 CLI Git 成功检出，这条路径已用于实际构建。 [#1](http://10.58.9.227:8080/job/JDK_21_Jar/1/console) |
| Maven 3.3.9 且未指定项目私服设置、#2 | 私有父 POM `com.fosun:fosun-framework-parent:1.0.0-SNAPSHOT` 无法解析。增加项目 Maven settings 后能够访问私服。 [#2](http://10.58.9.227:8080/job/JDK_21_Jar/2/console) |
| 仅补 Maven settings、#3 | `maven-clean-plugin:3.5.0` 要求 Maven 至少 `3.6.3`，原 Maven 3.3.9 仍失败。固定 Maven 3.9.16 后解决工具版本限制。 [#3](http://10.58.9.227:8080/job/JDK_21_Jar/3/console) |
| 更换 Maven 后的早期构建、#4 | 日志显示已在下载依赖，最后返回退出码 `143`。现存片段无法单独确定终止原因。后续固定工具链、项目 settings 和上述传输参数，构建 #5 成功。 [#4](http://10.58.9.227:8080/job/JDK_21_Jar/4/console) |
| 用旧 rsync 密码文件给新 Jenkins | root 的认证 dry-run 可以连通旧模块，但 Jenkins 服务账号不能读取旧密码文件。独立上传账号、模块和目录才成为实际配置。 |
| 一次上传 Phoenix 的三个 JAR | #8 有效验证了传输和校验链路。后续按应用上传采用 #9 至 #11 验证的单 JAR 规则。 |
| 直接用应用原生 `war8 / JDK18` 部署按钮 | 旧页面字段、旧 Jenkins 路由和原生模板是一套关联配置。修改目标 IP 无法同时切换构建 Job、制品格式和目标机脚本。使用独立 TEST 资源完成了 JDK 21 验证。 |
| JDK 21 首次部署的启动配置 | #12 证明取包成功，启动阶段暴露 JSON 格式和旧 Tomcat 日志目录问题。修正两项后，#13 从 TheOne 重跑全链成功。 |
| 旧脚本仅替换 `JAVA_HOME` | 实测 JDK 21 对 `-XX:PermSize=128m` 返回 `Unrecognized VM option` 并退出。启停模板和 JVM 参数必须一起迁移。 |

## 6. 最后一轮原生 11 步核查

样本为 `app-api` 仿真环境，`sceneId=285`、部署 ID `19316`、资源 `38518`，目标机 `10.58.9.62`。TheOne 运行 `1494935` 从 21:47:04 至 21:55:38，11 个步骤均报告 `SUCCESS`。通过 TheOne 动作日志、资源类型 `120`（`spring-boot-fangzhen`）的脚本、旧 Jenkins 构建日志、`153` 的 rsync 记录和目标机文件交叉核对。 [TheOne 原生运行详情](http://devops.folidaymall.com/theone-web/ops/app/deploy/searchPlandetail?sceneId=285&objectId=19316&objectType=deploy_type) · [旧 Jenkins #4014](http://10.179.1.226:8080/job/lv_app_simulation_git_2_jdk18/4014/console)

**Install 涉及两种不同的版本。** 在目标机列出 `/opt/38518/spring-boot.tar.gz` 实际内容，确认它含 `startup.sh`、`stop.sh` 和 Oracle JDK `1.8.0_101`，Spring Boot 框架 JAR 数量为 0。旧 Jenkins 构建的 `app-api-exec.jar` 含 Spring Boot `2.0.2.RELEASE` 和嵌入式 Tomcat `8.5.31`，Manifest 中 `Build-Jdk` 为 `1.8.0_312`。目标机运行的 Java 是 `/opt/jdk1.8.0_101/bin/java`。对照 Phoenix #13，业务 JAR 的 `Build-Jdk-Spec=21`、`Spring-Boot-Version=4.0.7`，内含嵌入式 Tomcat `11.0.22`。目标机要升级的是 JDK 和部署运行模板。框架版本随业务 JAR 发布。 [Spring Boot 可执行 JAR 结构](https://docs.spring.io/spring-boot/specification/executable-jar/nested-jars.html)

| 阶段 | 核实到的旧行为 | JDK 21 改造点 |
|---|---|---|
| **Install** | 从安装包库下载 `spring-boot.tar.gz`。解压后写入 `APPDIR`、`LOGDIR`、JAR 名称、profile、端口和 `JDKVERSION='1.8'`。模板还包含 JDK 8 安全策略文件和宿主机日志任务配置。 | 新建独立 JDK 21 Install。校验目标机 JDK，准备非 root 账号、配置／日志／版本目录和服务定义。若仍从包库安装，发布独立且带版本和校验和的运行模板包。 |
| **InstallFlume** | 下载 Flume 包，生成日志采集配置及脚本。 | 核验采集路径、文件权限和独立采集进程的 Java 版本。按所选日志方案验收。 |
| **Configure Anchor** | 下载和配置 Anchor，实际 `app-api` Java 进程的命令行带有 `-javaagent:…/anchor-agent-0.0.1-SNAPSHOT.jar`。 | 对 Agent 独立验证 JDK 21、Spring Boot 4 和应用启动行为，再决定是否启用。 |
| **Update Configuration** | 此资源类型对应模板只输出 `Update Configuration`。步骤状态为成功。 | 实际校验环境 profile、配置中心、应用和管理端口、日志路径、必需配置项及权限。 |
| **rsync center** | 模板根据 `pkg_repository_server_ip` 选择制品中心服务器并执行配置的文件动作。 | 明确制品中心侧动作的输入、目标库和是否需要跨中心同步。 |
| **Deploy** | 调用旧 Jenkins `lv_app_simulation_git_2_jdk18 #4014`，构建 `release-test` 并上传 `app-api-exec.jar`。`153` 日志记录发送方为 `10.179.1.226`。 | 调用 `JDK_21_Jar` 并等待终态，按应用选包，把 Jenkins 构建号和提交固化为待部署版本。 |
| **Sync Status** | 旧仿真通过 `rsync` 从 `Jenkins_package/buildpkg/sim` 拉取指定版本，从 `fz_configs/configs_git/sim` 同步仿真配置，再按 `version_code` 调用 `AppVersionStatusTrigger.batchTrigger`。 | 通过 HTTP 读取仿真兼容归档，核对版本记录、`READY`、JAR 的 SHA-256 和 JDK 21 Manifest，再放入目标机的独立版本目录。版本登记在 `Deploy`，当前运行版本在 `PushIn` 后更新。 |
| **PullOut** | 通过 Kong upstream 管理接口摘除目标实例。 | 只在对应环境和目标实例上摘流，确认摘流后执行 Stop。 |
| **Stop** | 调用 `/opt/38518/spring-boot/stop.sh`，按 JAR 路径匹配 Java 进程并执行 `kill -9`。 | 改为按 systemd unit 停止服务，验证进程退出和端口释放。设置优雅退出超时。 |
| **Start** | 调用 `/opt/38518/spring-boot/startup.sh`。脚本指定 JDK 8、`uat` profile、端口 `8001`，以 `nohup java -jar` 启动。包含 `PermSize`／`MaxPermSize`。 | 通过固定 JDK 21 路径启动服务，按环境注入配置和日志路径，核验 PID、端口和健康接口。清理旧 JVM 参数。 |
| **PushIn** | 通过 Kong 更新路由与 upstream target，日志记录加入 `10.58.9.62:8001`。 | 将应用健康 `UP` 和目标版本匹配设为回切条件。启动失败时按发布策略恢复上一版本并重新验健康。 |

在 TheOne 资源类型 `120` 下可按这些脚本 ID 复查关键模板。`872` 对应 Install 的运行环境处理，`958` 对应 Update Configuration，`901` 对应 rsync center，`869` 和 `870` 分别调用启动、停止脚本，`1497` 和 `1487` 分别对应 PullOut 和 PushIn。

## 7. 下一轮改造与验收顺序

1. **先复制一套独立 JDK 21 JAR 资源和动作模板。** 现有平台的原生 Job 名由应用类型、环境、版本控制类型、分片和 JDK 配置组合，也支持应用／环境级固定 Job 名映射。Job 名映射负责选择 Jenkins 入口。制品布局、启动命令和运行状态由对应模板处理。当前已有 `38517` 可作为验证入口。
2. **从一台未部署过该应用的 TEST 节点验收 Install。** 分别检查 `/opt/jdk-21/bin/java`、权限、日志目录、配置中心和服务定义。重复 Install 一次，确认可重入。需要模板包时为 JDK 21 单独版本化，应用 Spring Boot 版本仍从业务制品记录。
3. **将构建、取包和启停分成可单独执行的动作。** 复用 `APP_ID`、`GIT_URL`、`GIT_REF` 和 Jenkins 构建号，用不可变版本目录保存 JAR。在 TheOne 分别测试 Stop、Start、部署新版本和重启已有版本。
4. **验收故障路径。** 模拟校验失败、启动失败和健康超时，验证不会把失败版本标记成可接流量，上一版本能恢复并通过健康检查。现有部署脚本含恢复逻辑，完整的 JDK 21 失败回滚演练仍待完成。
5. **最后验收流量和可观测性。** 在隔离 TEST 目标验证 Kong `PullOut → Stop → Start → 健康检查 → PushIn`。同步核验日志采集、Anchor 兼容性和版本状态记录，再评估扩展到仿真与生产。

本实录记录操作结果和核查证据。凭据值、私钥、认证请求头和原始日志未写入文档。

## 8. 第四批 phoenix-order TEST 部署

- 应用 `1532`，JDK 21 TEST 配置 `18557`，独立资源类型 `167`，资源 `38519`，原生计划 `16998`。目标 VM `2969`（`10.58.9.227`）。原 WAR 实例 `18797` 仍在 `10.58.9.217`。 [TheOne 副本部署页](http://10.179.2.152:18090/theone-web/ops/jdk21/phoenix-order/deploy)
- Jenkins `JDK_21_Jar #14`，版本 `jenkins-14-fbef138716dd`。`10.179.2.153` 就地验证发布制品，`227` 使用已有 Jenkins 归档，复制前后均校验 SHA-256。归档与制品库摘要为 `ab7b5290b68ffcd44e2ba27ab7d06397b3df213f49cca89b1b1b78f979e99456`。 [Jenkins #14](http://10.58.9.227:8080/job/JDK_21_Jar/14/)
- Install 校验 Corretto 21.0.13.1 和运行模板 1.0.0。订单以专用账号运行，应用日志写入 `/var/lib/phoenix-order-jdk21-test/logs`，systemd 输出写入 journald。TEST Nacos 配置是 `phoenix-order-test.yaml`。业务包使用旧 WAR 的注册 Bean，隔离测试通过外置启动兼容类关闭它，业务 JAR 保持已核验的内容。兼容类要求 `test` profile 和回环监听。 [Spring Boot PropertiesLauncher](https://docs.spring.io/spring-boot/4.0/specification/executable-jar/property-launcher.html)
- PullOut 和 PushIn 在回环模式显式跳过 Kong，PushIn 仍复验健康。Flume 与 Anchor 在本轮试点跳过。现有 `phoenix-product-jdk21-test.service` 已按要求停止，Jenkins 保持运行。
- 原生执行首次被共享动作日志目录阻断，副本为 `38519` 建独立日志目录。随后确认旧 Dubbo 客户端会重写回环地址，副本针对本地 `IApiSaltService` 保留 `127.0.0.1:28082`。相关源码位于 [第四批脚本](theone-jdk21/phase-four/)。
- 最终原生记录 `1495082` 于 01:36:10 至 01:36:47 执行，11 个原生步骤均返回 `SUCCESS`。目标侧 7 步执行、4 步有显式跳过记录（Flume、Anchor、PullOut、PushIn）。Start 启动新 PID `16243`。`127.0.0.1:6003/phoenix/order/actuator/health` 返回 HTTP 200、`UP`。PushIn 再验健康并保留回环绑定。 [原生执行 1495082](http://10.179.2.152:18090/theone-web/ops/jdk21/phoenix-order/deploy?build=1495082)

## 9. 第五批故障与回退验收

2026-12-02 在 `10.58.9.227` 用 `jenkins-14-fbef138716dd` 作为健康基线，重新构建 `JDK_21_Jar #15` 作为候选。两个版本使用同一次 Git 提交，构建号、归档和 SHA-256 各自独立。`#15` 的 SHA-256 为 `be4155d2714648a5756ea2aac9c46df28c73f6eccac483babaaddf033139b89b`。制品库继续就地验包，部署使用目标机已有 Jenkins 归档。 [候选构建与验包记录](http://10.179.2.152:18090/theone-web/ops/jdk21/phoenix-order?run=53b6350f-2898-4bc3-9413-375bbab9564d)

部署脚本按尝试 ID 保存待切换配置。Stop 前校验候选和上一版本，并保存当时生效的环境文件。启动命令失败、健康超时或 PushIn 前健康检查失败时，恢复上一版本和配置，重新启动并以健康 `UP` 确认恢复。失败尝试保留失败状态，后续步骤被阻断。演练使用独立的根用户脚本，TheOne 计划仍绑定基线构建 `#14`。 [部署脚本](theone-jdk21/phase-four/target.py) · [演练脚本](theone-jdk21/phase-five/rehearse.py)

旧 JDK18 路径以只读方式复核。`app-api` TEST 配置 `18421` 仍映射资源类型 `70` 和 Jenkins Job `lv_app_test_git_1_jdk18`，目标 `10.58.9.61` 实际运行 Java 8。`phoenix-order` 原 WAR 配置 `18472` 保持资源类型 `124`，目标 `10.58.9.217` 实际运行 Java 8。副本的 JDK 21 路由预览现显示 VM `2969`、资源 `38519`、原生计划 `16998` 和有效动作。 [旧 JAR 路由预览](http://10.179.2.152:18090/theone-web/ops/jdk21/preview?configId=18421) · [JDK 21 路由预览](http://10.179.2.152:18090/theone-web/ops/jdk21/preview?configId=18557)

| 场景 | 尝试 ID | 结果 |
|---|---|---|
| JAR 内容损坏 | `e282a03f-1760-4411-9d49-37345182fee2` | 临时副本改动 1 字节。Deploy 拦截，Sync Status 被阻断，`#14` PID 保持 `16243`。 |
| systemd 启动失败 | `d6a4234e-65d7-4783-b26e-139efe94fc22` | 候选的临时 ExecStartPre 失败。Start 记录失败，PushIn 被阻断，自动恢复 `#14` 和原环境文件，健康 `UP`。 |
| 健康超时 | `98026309-ffd1-4679-8497-ce23e88832cd` | 候选正常启动，临时健康端点返回 `UP`。标准探针收到 HTTP 200 且响应体无 `UP`，50 秒窗口到达后自动回退，`#14` 健康 `UP`。 |
| 手动回退 | `f19bbdad-2eed-486f-ab76-855587928654` | `#15` 启动并通过标准健康检查，执行回退后 `#14` 启动为 PID `22996`，健康 `UP`，原环境文件摘要一致。 |

第一次健康探针演练错误地要求 HTTP 404，导致脚本判定中断。隔离回退已恢复基线，原记录保留，尝试状态记为 `ABORTED`。重试使用实际的 `UP` 判据。四项完成后，目标机清除了临时故障注入和切换锁。`phoenix-order` 继续监听 `127.0.0.1:6003`，`phoenix-product` 保持停止，Jenkins 继续运行。本轮覆盖回环 TEST，Kong 真实摘挂、Flume 和 Anchor 的联调仍待单独验证。

恢复后从 TheOne 副本复跑基线计划，执行 `1495095` 成功，11 个原生动作均返回 `SUCCESS`，其中原定 4 项继续显式跳过。复跑复用已完成的步骤并重新检查实时健康。目标机仍运行 `#14`，PID 保持 `22996`。 [第五批原生回归记录](http://10.179.2.152:18090/theone-web/ops/jdk21/phoenix-order/deploy?build=1495095)

## 10. 测试环境页接入四项操作

副本应用详情的「测试环境」新增 `phoenix-order JDK 21` 实例卡片。卡片绑定 TEST 场景 `283`、实例配置 `18557`、资源 `38519`、VM `2969` 和 `10.58.9.227`。重启和停止直接操作独立 systemd 服务。部署沿用已验包的 Jenkins `#14` 和原生执行器，按顺序执行并记录 11 个步骤。部署前若处于停止状态，失败回退保留原先的停止状态和运行配置。 [副本测试环境](http://10.179.2.152:18090/#/project/application/info?id=1532)

| 操作 | TheOne 执行号 | 验收 |
|---|---:|---|
| 停止 | `1495104` | 服务 `inactive`、PID `0`、6003 无监听。 |
| 部署 | `1495105` | 从停止状态完成 11 步，4 步按隔离策略跳过。新 PID `26670`，健康 `UP`。 |
| 重启 | `1495108` | Stop 和 Start 均完成，PID `27053`，健康 `UP`，版本仍是 `#14`。 |

操作人沿用试点的既有账号授权。首次接入曾提供独立详情页，现统一到 TheOne 原生运行详情，见下文。旧 WAR 卡片保留在同一测试环境页。 [运行详情](http://10.179.2.152:18090/theone-web/ops/jdk21/phoenix-order/environment/runs) · [实现源码](theone-jdk21/environment-controls/)

停止入口补齐 `PullOut → Stop`。执行 `1495116` 的详情依次记录回环 TEST 的 `SKIPPED_KONG` 和 systemd 停止成功，目标 PID 为 `0`。模拟 Kong 测试覆盖摘流失败阻断 Stop、确认摘流后才执行 Stop，以及应用健康通过后才执行 PushIn。共享库中的旧 WAR 资源 `37942` 有 Kong 配置，JDK 21 试点资源 `38519` 尚未配置独立的 Kong TEST upstream。 [停止执行记录](http://10.179.2.152:18090/theone-web/ops/jdk21/phoenix-order/environment/runs?build=1495116)

### TEST Kong 配置核对

TheOne 全局配置键 `kongApi_url_test` 为 `http://devops.folidaymall.com/kong_api_test`，`kongApi_url_prod` 为 `http://devops.folidaymall.com/kong_api_prod`。当前库中的 `kongApi_url_uat` 也指向 TEST 管理入口。TEST 入口实测为 Kong `2.4.1`。本轮仅对 TEST API 执行只读查询。

旧 WAR 资源 `37942` 通过 `#{kongApi_url_test}` 解析管理地址，当前路由为 `/test-phoenix-order/phoenix/order`，服务使用 upstream `test-phoenix-order-upstream`，目标是 `10.58.9.217:6003`（权重 100）。按约定名称查询的 JDK 21 专用 upstream 尚不存在，`10.58.9.227` 在此轮仍为回环试点。已准备支持 `/kong_api_test` 前缀的客户端，现有管理入口与隔离 upstream 的绑定分别校验。 [Kong 2.4 Admin API](https://docs.konghq.com/gateway-oss/2.4.x/admin-api/#target-object)

### 统一运行详情入口

副本上 JDK 21 与 JDK 8 的「运行详情」均在新标签页打开 `searchPlandetail`，由同一套 TheOne 原生 `planRunDetail.jsp` 渲染。JDK 21 试点借助 `pilotConfigId=18557` 区分独立资源 `38519` 和普通部署 ID，默认展示该卡片最近一次执行。先前的 `/environment/runs` 链接跳转到原生入口，并保留指定的执行号。浏览器已验证 JDK 21 停止记录 `1495116`、JDK 8 测试记录 `1494815`，以及旧分享链接转到 JDK 21 部署记录 `1495105`。 [JDK 21 原生详情](http://10.179.2.152:18090/theone-web/ops/app/deploy/searchPlandetail?sceneId=283&objectId=38519&objectType=deploy_type&pilotConfigId=18557)

卡片上的蓝色信息图标打开「部署详情」弹窗，显示实例 IP、应用状态和实例可用链接。JDK 21 测试卡已恢复该行为，弹窗状态和卡片使用同一健康检查结果。测试和仿真卡均已验证弹窗和「运行详情」按钮的点击行为。 [前端补丁](theone-jdk21/general-release/publish_environment_front.py)

旧卡片的查看项是 `Jenkins`、`JksJob`、`Log`、`Port`、`Status`、`r` 和 `p`。JDK 21 的托管资源使用独立的资源编号，卡片现在按实例绑定补齐这些入口。`Jenkins` 使用该实例已确认的构建号，无 Jenkins 回执时显示对应的 Deploy 步骤日志。`Log` 指向该环境 JAR 运行目录的标准输出，`Status` 指向应用登记端口和路径下的健康检查。没有生成资源前不显示对应的资源入口。用应用 `1508` 的两个测试目标和一个仿真目标验证了实际链接及前端渲染。 [链接绑定](theone-jdk21/general-release/Jdk21DeploymentLinks.java)

2026 年 12 月 8 日，生产 JDK 21 卡片按实例已发布的资源和制品补齐上述查看入口，保留「JDK 21 参数」。副本重启后，用 `fosun-legacy-adapter` 的生产实例 `19572` 和 `19573` 验证两个弹窗及 `p`、`r` 的资源绑定。Log 打开实例的标准输出查看器，`.156` 的 Status 返回 `UP`。资源列表响应曾因副本 Nginx 的 `proxy_temp` 所有者与 worker 不一致而中断，修复目录所有者后复测通过。类文件的回退备份位于副本 `/opt/devops-jdk21-lab/releases/jdk21-prod-view-links.zcrvmQTl/previous/`。

`p` 入口沿用 TheOne 原生资源属性表单。JDK 21 的测试和仿真资源类型都登记了旧版 `springboot` 的 41 个有效字段。新增兼容字段定义的默认值为空，实例保存后的有效值可供自定义步骤引用。内置部署动作从当前资源的 `propNameValues` 读取 `Xms` 和 `Xmx`。`Start` 和重启使用堆大小，留空时使用 JDK 默认初始堆或目标机原有配置。运行校验拒绝 `Xms > Xmx`，配置摘要包含非空堆大小覆盖项。 [属性登记](theone-jdk21/general-release/resource-properties.sql) · [执行器](theone-jdk21/general-release/target.sh)

旧 App 资源 `38421` 使用 `springboot`（类型 `70`）的 41 个共用属性定义。`app-api`、`app-admin` 和 `fotour-sync` 的旧测试资源均复用这一定义，端口和 JVM 堆大小按部署资源保存。旧仿真 `spring-boot-fangzhen`（类型 `120`）有 40 个属性，其中 39 个与类型 `70` 同名。JDK 21 测试和仿真属性页复用了 `Xms`、`Xmx` 的名称与语义。端口、context 和 profile 由目标机启动配置提供，Jenkins 作业由 JDK 21 构建服务提供。随附清单记录旧测试定义的属性 ID、名称及各类型中的同名登记情况。 [App 属性定义清单](theone-jdk21/general-release/legacy-app-property-definitions.tsv) · [原属性页](http://devops.folidaymall.com/theone-web/sceneResourceProp/listConfigValue?sceneResourceId=38421)

`phoenix-product` 的 JDK 21 测试资源 `38521`、`38523` 以同应用的旧 `springboot` 资源 `35378` 为值来源，各填入 36 项。仿真资源 `38526` 以旧 `spring-boot-fangzhen` 资源 `35488` 为来源，填入 34 项。三个属性页均已复核。Jenkins 地址和作业名填入当前 JDK 21 配置，构建凭据、旧任务参数串和历史版本号留空。`MIDDLEWARE_HOST` 在旧资源中没有同义字段，仿真源也没有 `kongApiTC` 和 `tencentVPC_LogstashServer`。三个资源继承 `Xms=1G`、`Xmx=2G`，后续启动时读入。本次只保存属性值。 [测试资源 38521](http://10.179.2.152:18090/theone-web/sceneResourceProp/listConfigValue?sceneResourceId=38521) · [测试资源 38523](http://10.179.2.152:18090/theone-web/sceneResourceProp/listConfigValue?sceneResourceId=38523) · [仿真资源 38526](http://10.179.2.152:18090/theone-web/sceneResourceProp/listConfigValue?sceneResourceId=38526)

测试和仿真的 `app / JDK21` 实例保存时，按绑定目标创建或复用 JDK 21 资源。由 `JDK18` 升级时优先继承已关联的同实例旧 Spring Boot 资源。历史资源须核对应用名、环境和旧 JDK 18 作业，多个同优先级资源只继承一致的值。现有值、已停用的属性、旧凭据和构建动态字段保留原状态。JDK、资源和参数在同一事务保存。测试保存沿用 POM 校验，仿真保存校验实例和字段，POM 在选分支并提交部署时校验。 [保存入口补丁](theone-jdk21/general-release/PatchJdk21ResourceProperties.java) · [继承逻辑](theone-jdk21/general-release/Jdk21ResourceProperties.java)

### 原生四步重启

旧 JDK 8 参照执行 `1495133` 的计划内容依次为 `25 PullOut → 4 Stop → 3 Start → 24 PushIn`。JDK 21 的独立重启资源 `38520` 和计划 `17002` 复用这四个原生动作类型，由 TheOne 逐条记录并串行执行。新计划按重启前的已验包 JAR 和运行配置启动，保留上次发布的回退记录。历史重启计划 `17000` 的链接仍可查阅。

实测执行 `1495140` 在同一原生详情页显示四条动作。PID 由 `31500` 变为 `1575`，健康检查返回 `UP`，活跃切换锁已释放。`PullOut` 与 `PushIn` 分别记录回环 TEST 跳过原因，保留实际步骤时间与可查看日志。 [原生重启记录 1495140](http://10.179.2.152:18090/theone-web/ops/app/deploy/searchPlandetail?sceneId=283&objectId=38519&objectType=deploy_type&pilotConfigId=18557&build=1495140)

## 11. 仿真 JDK 21 JAR 和公共运行模板

TheOne 副本的仿真卡片按实例配置路由。保存时记录应用类型和 JDK。选择部署分支后校验 POM 的 Java 版本、JAR 包型及 Jenkins 制品登记。匹配 `app / JDK21` 的提交使用场景 `285` 的独立仿真计划和 `JDK_21_Jar_SIMULATION` 作业。同一实例和资源首次发布执行 11 步。有成功发布记录后执行 7 步。 [仿真入口与计划](theone-jdk21/general-release/Jdk21Simulation.java)

测试与仿真资源动作通过 `DeployJarAppWithJDK21` 执行。测试资源类型 `169`（`jdk21-managed-jar-test`）提交 `JDK_21_Jar_TEST`，仿真资源类型 `170`（`jdk21-managed-jar-simulation`）提交 `JDK_21_Jar_SIMULATION`。两个作业使用同一 Jenkins 构建脚本，校验 TheOne 传入的提交 SHA。构建回执和 `READY` 带上 Jenkins 作业名，目标机的本地版本名也区分作业。旧 `JDK_21_Jar` 作业继续提供历史控制台和试点构建，旧回执仍可重试。 [发布处理器](theone-jdk21/general-release/DeployJarAppWithJDK21.java) · [作业生成脚本](theone-jdk21/general-release/prepare_jenkins_jobs.py)

编辑 TEST 实例并保存 JDK 21 配置时，TheOne 在保存事务内完成 Jenkins 制品登记。已登记的应用和仓库可以为通过 JDK 21、JAR 包型及可执行 JAR 路径校验的新分支复用制品配置。写入使用文件锁和原子替换，重复保存复用已有条目。自动登记由测试构建读取。缺少可复用配置、制品路径无法确认或登记冲突时，保存返回对应原因。 [实例保存入口](theone-jdk21/general-release/Jdk21ResourceProperties.java) · [登记校验](theone-jdk21/general-release/validate_pom.py)

2026 年 12 月 2 日，使用 `phoenix-product` 的同一已校验提交分别运行两个环境作业。测试 `#1` 的制品目录版本为 `20261202224331`，仿真 `#1` 为 `20261202224530`。已核对两份 `READY` 的作业名、JAR 的 SHA-256 和 Java 21 Manifest，并用真实仿真 JAR 在隔离目录验证旧格式归档与重试。此次验证未触发应用启停、Codeup 打 Tag 或挂流。 [测试构建](http://10.58.9.227:8080/job/JDK_21_Jar_TEST/1/console) · [仿真构建](http://10.58.9.227:8080/job/JDK_21_Jar_SIMULATION/1/console)

`phoenix-product` 的旧专属试点资源 `38517` 和动作记录 `1986` 已停用。三次试点运行保留供查阅。应用页使用当前两个测试资源 `38521`、`38523` 和仿真资源 `38526`，资源动作均已切换到 `DeployJarAppWithJDK21`。在应用页选对应环境的实例并提交部署，打开运行详情检查 `Deploy` 的入口和 Jenkins 作业名。 [副本应用页](http://10.179.2.152:18090/#/project/application/info?id=1508)

测试运行 `1496044` 使用 `JDK_21_Jar_TEST #2` 制品。`Stop` 遇到同一应用同时保留两种启动链接的情况。目标机运行的 JVM 使用 `current.jar`，对应 `5339276-32.jar`，先前的 `.active-release` 仍指向 `jenkins-22-67a7cfc33741.jar`。执行器现在由 JVM 的 `-jar` 参数选择版本链接，校验 PID 和 Java 路径后再停止，并记录实际旧版本供回滚使用。已在 `.55` 对真实进程做只读校验，并用独立 JVM 验证 Stop 和按原版本重启。 [执行器](theone-jdk21/general-release/target.sh)

运行详情页的 `继续...` 和 `重新执行` 曾因副本缺少 jQuery UI 弹窗脚本，在发出请求前中断。页面现用内联状态通知，收到服务端返回的运行编号后才显示提交成功，提交被拒绝时显示原因。已验证请求去重、拒绝提示和步骤状态刷新。 [详情页补丁](theone-jdk21/general-release/patch_plan_run_detail.py)

从原运行的 `Stop` 续跑，复用已完成的 `Deploy` 和 `PullOut`。`Stop → Start → PushIn` 均成功，运行在 23:21:54 结束。目标机 `10.58.140.55` 已用 JDK 21 运行 `jenkins-test-2-c2e45f231fac.jar`，健康状态为 `UP`，Kong 目标 `10.58.140.55:6001` 的权重恢复至 `100`。回滚记录对应 `5339276-32.jar`。 [运行详情 1496044](http://10.179.2.152:18090/theone-web/build/17003/1496044/planRunDetail)

| 位置 | 配置与用途 |
|---|---|
| 制品服务器 `10.179.2.153` | 公共模板版本 `1.0.0` 存放在 `/data/devops/install_packages/theone-jdk21/jar-runtime/1.0.0/`，包含 `startup.sh`、`runtime.defaults` 和 `SHA256SUMS`。 |
| 仿真目标机 | `Install` 将校验通过的模板发布到 `/opt/jdk-21/scripts/1.0.0/`。后续安装会重新校验缓存。同一主机上的应用共用缓存。 |
| 应用配置 | 每个应用在 `/etc/theone-jdk21/simulation/<应用>/` 单独保存 `runtime.env`、`port` 和 `context`。模板默认 JDK 路径为 `/opt/jdk-21`，可以在 `runtime.env` 覆盖，并按应用配置 JVM 参数、中间件探测主机和启动参数。 |
| 应用运行目录 | 首次部署复制模板和应用配置到 `/opt/theone-jdk21/simulation/<应用>/bin/`。执行器加载 `uat` profile。再次安装时保留应用的现有配置和发布记录。 |

TheOne 执行器固定 `SHA256SUMS` 的摘要，再用清单校验两个模板文件。目标机以 root 所有的版本目录保存缓存，目录只在校验通过后一次性发布。应用 `runtime.env` 以 `0600` 保存。配置摘要包含复制后的公共默认值和应用配置。 [执行器](theone-jdk21/general-release/target.sh) · [公共模板](theone-jdk21/general-release/runtime-template/)

在 `10.58.9.62` 用隔离实例验证了首次下载、另一应用复用缓存、重复安装、配置检查和启动前检查。容器内定向测试覆盖并行安装、损坏缓存、损坏下载及旧 TEST 模板兼容。目标机可读取 `phoenix-product` 的 Jenkins `#22` 制品及 `READY` 记录。已核对 `uat-phoenix-product-upstream` 及现有路由。已知 Nacos 服务中查到了该应用的 TEST 配置，所查询的 UAT 配置未找到。业务卡片 `19283` 的端到端启动和 Kong 挂流待确认应用的 UAT 配置后验收。 [仿真应用页](http://10.179.2.152:18090/#/project/application/info?id=1508&selEnv=SIM)

### 兼容旧仿真版本与归档

以 `fotour-sync` 执行 `1495904` 为参照。重复部署依次执行 `rsync center → Deploy → Sync Status → PullOut → Stop → Start → PushIn`。首次成功发布前，计划还包含安装、日志采集、Agent 和配置准备四步。

`Deploy` 从指定的 JDK 21 Jenkins 构建回执取发布时间、Git ref 和操作人，生成 `yyyyMMdd-HHmmss-<appId>-<分支或标签>-<操作人>` 格式的 `code_version`。分支中的斜杠统一写为下划线。Salt 调用 `10.179.2.153` 上的发布器，检验 Jenkins 的 `READY`、构建提交、JAR 摘要和 Java 21 Manifest 后，将制品原子发布到 `/data/devops/buildpkg/sim/<应用名><code_version>_zoom/<应用名>/<应用名>-exec.jar`。目录根保存含 `CODE_VERSION` 的 `READY` 和 `SHA256SUMS`。

归档和 Codeup Tag 均确认后，在同一数据库事务中创建 `ops_app_version` 记录和请求映射。使用旧仿真记录的 `publish_code=simclick`、`is_simulation=1` 以及空线上标记。同请求重试复用原编号和版本记录。`Sync Status` 从兼容路径取包并验码验包，`PushIn` 通过后更新仿真实例的当前版本指针。已通过真实 `#22` JAR 的隔离归档、登记事务回滚、幂等重试及 TEST 和仿真取包路径核验。 [发布器](theone-jdk21/general-release/publish_simulation_artifact.py) · [版本登记](theone-jdk21/general-release/Jdk21Simulation.java)

### Codeup 发布 Tag

旧版 `fotour-sync` 仿真使用 `10.179.1.226` 的 Jenkins 作业 `tcc_app_simulation_git_2_jdk18`。第 `71` 次构建在该 Jenkins 的本地 workspace 检出提交 `477548e99238206dac3f2b1d98beafdc8aefc77a`，构建并归档后由 Git Publisher 创建同名 `code_version` 的附注 Tag，注解为 `devops tag`。随后用作业配置的 HTTPS 凭据推送到 `origin`。 [旧 Jenkins #71 日志](http://10.179.1.226:8080/job/tcc_app_simulation_git_2_jdk18/71/console)

JDK 21 仿真的 `Deploy` 在制品归档通过后，通过 Salt 在新 Jenkins `10.58.9.227` 上以 `jenkins` 用户运行 Git，同样以 `code_version` 命名并使用 `devops tag` 注解。脚本从应用登记配置读取 Codeup 仓库与 SSH 密钥，对 JAR 构建回执中的确切 Git 提交打 Tag。推送后核对远端提交，再登记版本。重试时复用指向同一提交的 Tag，同名 Tag 指向其他提交时停止部署。已用 `phoenix-product` 的 Jenkins `#22` 提交验证现有密钥的 Codeup 推送权限，演练未写入远端 Tag。 [Tag 发布脚本](theone-jdk21/general-release/tag_simulation_release.py) · [Deploy 动作](theone-jdk21/general-release/Jdk21TestAction.java)

2026 年 12 月 2 日，TheOne 副本已启用新动作，重启后应用入口返回 HTTP 200。新旧类的发布记录位于 `10.179.2.152` 上的 `/opt/devops-jdk21-lab/releases/sim-tag-20261202-205054/`。已完成 Salt 到 Jenkins 的推送演练，真实仿真部署仍待端到端验收。

### 修复仿真部署提交返回 HTTP 500

`deploySimulationByDeployId` 的 Java 参数顺序是 `deployId` 在 `appId` 前。接入仿真处理时按反序解释了这两个参数，导致实例 `19283` 的 `app / JDK21` 配置未被命中，请求落入旧流程并触发 TEST 资源映射异常。已统一入口和处理方法的参数顺序。在 Java 7 下编译并核对线上控制器到实例配置查询的参数绑定。修复发布到 TheOne 副本后，入口返回 HTTP 200。 [仿真提交处理](theone-jdk21/general-release/Jdk21Simulation.java)

### 修复首次部署的 Install

运行 `1495965` 的 Install 在执行目标机脚本前失败。MySQL 5.7 拒绝在子查询的 `JOIN ON` 中引用外层别名 `p`。已将关联条件移入子查询的 `WHERE`，并核验 11 个合法步骤都返回该发布请求，错误的目标和步骤以及已被更新部署替代的运行均被拒绝。修复已发布到 TheOne 副本。 [运行详情](http://10.179.2.152:18090/theone-web/build/17007/1495965/planRunDetail)

补齐了 `10.58.9.62` 上 `phoenix-product` 的仿真应用配置目录。端口 `6001` 和访问路径 `/phoenix/admin` 已和现有仿真 Kong 配置、JAR 默认配置核对。使用与 TheOne 一致的脚本连续执行了两次 Install，并通过启动前检查。`Configuration` 所需的仿真中间件地址仍待确认。本次验证未重跑整条流水线。

仿真运行 `1496079` 的 `Update Configuration` 曾在构建前因 `Missing SIMULATION middleware host` 退出。旧版 Spring Boot 测试和仿真资源都没有 `MIDDLEWARE_HOST`，旧仿真脚本 `958` 只输出 `Update Configuration`。JDK 21 已停用该属性，移除对同一主机上的 Nacos 和 Elasticsearch 的固定探测。`Configuration` 校验运行配置、端口和内存，`Sync Status` 继续验包，`Start` 和 `PushIn` 仍检查应用自身健康状态。历史空探测地址对应的配置摘要格式保持兼容。 [运行详情](http://10.179.2.152:18090/theone-web/build/17008/1496079/planRunDetail) · [执行器](theone-jdk21/general-release/target.sh)

已在副本测试资源 `38521` 和仿真资源 `38526` 的页面验证 41 个有效属性。使用 `10.58.9.62` 上同一应用的实际模板和 `Xms=1G`、`Xmx=2G`，在隔离目录验证 `Update Configuration` 成功。定向测试另覆盖低内存、非法堆大小和旧配置摘要。 [仿真参数页](http://10.179.2.152:18090/theone-web/sceneResourceProp/listConfigValue?sceneResourceId=38526)

在 `1496079` 单独重跑 `Update Configuration` 成功后，TheOne 将运行总状态写成 `SUCCESS`，但 `rsync center` 和后续步骤均无执行记录。仿真续跑入口现在按原计划逐步核对最新动作记录。部分完成的运行可从第一个未完成步骤续跑，全部完成的运行会显示对应提示。保留原发布操作人、部署权限和较新运行校验。定向测试覆盖单步重跑、重复动作记录、首次及重复部署计划。 [续跑入口](theone-jdk21/general-release/Jdk21Simulation.java)

`1496079` 的 `rsync center` 和 Jenkins 仿真构建 `#2` 成功。制品归档、Codeup Tag 和版本登记完成后，`Sync Status` 被 `10.58.9.62` 的 systemd 219 拒绝启动，错误为 `Unknown assignment RuntimeMaxSec=540`。后台步骤改用 `/usr/bin/timeout` 限时，同时沿用 systemd 的执行单元和日志。目标脚本用无格式字符串的 Base64 传输，修复了该主机上脚本解码失败的问题。已在该主机验证单元启动和脚本解码。 [动作执行器](theone-jdk21/general-release/DeployJarAppWithJDK21.java)

同一原运行从 `Sync Status` 续跑后，`Sync Status`、`PullOut`、`Stop` 均成功。Jenkins 仿真 `#2` 制品已保存在目标机的候选版本目录。`Start` 启动 `uat` 时，应用报 `No spring.config.import property has been defined`，执行器恢复切换前的停止状态，`PushIn` 未执行。 [运行详情](http://10.179.2.152:18090/theone-web/build/17008/1496079/planRunDetail)

仿真启动优先使用 `uat`。如果应用没有 `uat` profile 且存在 `test`，执行器启动时选择 `test`。如果 `uat` 启动进程已经退出，并且本次日志明确报告缺少 `spring.config.import`，执行器用同一制品的 `test` profile 重试一次。健康检查和流量切换仍按仿真运行处理。测试覆盖打包和外置 `uat`、缺省 profile、缺少导入、连接失败及历史日志。 [启动逻辑](theone-jdk21/general-release/target.sh)

运行 `1496079` 复用已验包的 `JDK_21_Jar_SIMULATION #2`。`phoenix-product` 在 `10.58.9.62` 以 `test` profile 启动，并成功读取 `phoenix-product-test.yaml`。`Start` 和 `PushIn` 均通过，应用健康 `UP`，仿真 Kong upstream 的目标 `10.58.9.62:6001` 权重为 `100`，当前仿真版本记录为 `80921`。 [运行详情](http://10.179.2.152:18090/theone-web/build/17008/1496079/planRunDetail)

JDK 21 仿真卡片按实例最近一次部署计划中每个步骤的最新执行记录刷新。单步成功且仍有步骤待执行时显示「待继续」。对照旧版 `fotour-sync` 仿真卡片，状态标签和文案复用原版转换，当前步骤按「安装环境」「配置环境」「部署环境」显示。全部步骤成功后，卡片显示「初始状态：执行成功」和「当前步骤：部署环境」，运行详情保留 `PushIn` 等动作名称。定向测试覆盖单步、重试、初始化、运行、失败、中断和全部成功。 [旧版参照](http://devops.folidaymall.com/#/project/application/info?id=1403) · [JDK 21 运行详情](http://10.179.2.152:18090/theone-web/build/17009/1496124/planRunDetail)

`phoenix-product` 的 `master` 通过 JDK 21 和 JAR 的 POM 校验。已在 Jenkins 为该应用登记同一仓库下的 `master` 和 `release-test-jdk21`，并让构建脚本按应用、仓库和 ref 精确匹配。仿真打 Tag 按同应用的唯一 ref 选择登记。两条分支的实际 Jenkins 参数校验通过，`master` 的 Codeup Tag 演练通过。 [Jenkins 配置](theone-jdk21/source_code/config/jenkins/jdk21-jar-apps.conf)

仿真卡片空闲时可提交重启和停止。启停计划绑定实例当前已部署的 JDK 21 版本。重启使用 `PullOut → Stop → Start → PushIn`，停止使用 `PullOut → Stop`。运行详情和卡片状态随启停步骤更新。隔离实例验证了重启后换 PID、健康检查成功、停止后释放端口。仿真目标机同时通过当前版本启动前检查。 [仿真启停路由](theone-jdk21/general-release/Jdk21Simulation.java)

`phoenix-product` 的 `master` 运行 `1496446` 已完成构建、归档、打 Tag 和版本登记。目标机在 `Sync Status` 的 260 秒限时内收到 127,233,413 / 156,455,616 字节。同步支持 HTTP 续传并复用同一运行的部分文件。单次下载限时为 600 秒，连续 60 秒低于最低速率时退出。同步单元限时为 660 秒，涵盖获取元数据和验包。完整 JAR 通过 SHA-256 校验后才移入发布目录。副本 Nginx 的 `proxy_temp` 目录已改为实际 worker 用户所有。浏览器已验证原始长日志可以完整显示。 [同步脚本](theone-jdk21/general-release/target.sh) · [同步日志](http://10.179.2.152:18090/theone-web/build/1496446/38526/18/viewLog)

原运行的 `Sync Status` 单步重试从 127,233,413 字节处续传，最终通过 JAR Manifest 和 SHA-256 校验。动作 `3763781` 于 09:16:42 成功。该次验证完成制品同步，原计划从 `PullOut` 起的步骤待执行。 [运行详情](http://10.179.2.152:18090/theone-web/build/17011/1496446/planRunDetail)

## 12. JDK 21 JAR 生产部署

副本的应用级「生产部署」、线上卡片「部署」和「选版本部署」在 `OpsAppDeployFacade` 解析版本后进入同一套判断。已登记且完成仿真 `PushIn` 的 JDK 21 JAR 使用生产资源类型 `jdk21-managed-jar-product`。旧制品继续通过原执行器。跨应用批量发布遇到 JDK 21 制品时，按应用单独选择生产版本。

生产计划先执行一次 `rsync center`，将选中的归档从 `sim` 提升到 `prod`，校验归档身份、Manifest 和 SHA-256。之后在所有目标机依次执行 `Install → Sync Status`。所有目标机准备完成后，逐台执行 `PullOut → Stop → Start → Status → PushIn`。生产流水线复用已归档 JAR，并按实例配置执行 Kong 操作。每台通过 PushIn 后记录实例版本，所有选中实例通过后登记线上版本。

生产动作日志使用新版站点的专用构建日志目录。路由按生产计划、运行编号、资源和动作核对绑定，确保执行器在创建第一步日志时使用站点服务账号可写的目录。

生产实例在 `ops_jdk21_product_config` 按 `deploy_id` 设置 `kong_upstreams`。已有网关绑定填 upstream 名称，多个名称用逗号分隔。无需接入的实例只填 `kong_upstreams=NONE`，部署、重启和停止均跳过 Kong 操作。`port` 是独立的监听端口覆盖项，留空时使用应用登记的 HTTP 端口。首次接入并采用路径路由的实例填 `CREATE:/入口路径`。显式路径须经确认，同一应用的选中实例使用相同的入口路径。发布在实例通过健康检查后的 PushIn 步骤补齐 `prod-<应用>-upstream`、`prod-<应用>` Service、实例 IP 和端口对应的 Target，以及 `prod-<应用>-route`，并核对已有资源的绑定和路径。未提供 Kong 实例配置时，发布核对 `prod-<应用>` 绑定已有的 `prod-<应用>-upstream`。

2026 年 12 月 8 日，Kong 配置补丁发布到副本。应用 `1917`（`fosun-legacy-adapter`）的生产实例 `19572` 和 `19573` 均配置端口 `7001` 和 `kong_upstreams=NONE`，由生产提交从实例配置表读取。副本使用实际 Java 7 和应用依赖完成编译、模拟网关回归，并在重启后核对登录入口及实例配置。发布和回退文件保存在副本 `/opt/devops-jdk21-lab/releases/jdk21-prod-kong.wg5mDlmn/`。本次验证未提交生产部署。

同日将实例端口覆盖改为可选，并清空上述两条 `NONE` 配置的 `port`。重启后使用生产提交的目标查询及配置解析逻辑复核，两个实例只配置 `NONE` 即可跳过 Kong，应用启动端口仍从应用信息解析为 `7001`。更新及回退文件位于副本 `/opt/devops-jdk21-lab/releases/jdk21-kong-port.2fxyn1pd/`。

生产卡片的「JDK 21 参数」可在发布前初始化独立的 TheOne 参数页。按同一生产部署的旧资源显示原属性说明，并将可继承的值和实例说明填入系统生成的空行，保留新页已编辑的内容。旧密码及含凭据的内容留在原资源。执行器读取 `Xms`、`Xmx` 和显式设置的 Nacos 配置中心及服务注册参数，Nacos 参数由生产配置确认后填写。

生产资源 `38527` 的 28 个字段由 `general-release/product.sql` 定义。`general-release/parameter-template.sql` 在其后执行，为测试和仿真注册同一组字段。`log_level`、`ch1_topic`、`jdk_version` 和 `rsyncPassWord` 的定义已停用，历史值可供追溯。四个参数页已回读确认字段顺序一致，Jenkins 地址为 `http:\/\/10.58.9.227:8080\/`，测试使用 `JDK_21_Jar_TEST`，仿真和生产使用 `JDK_21_Jar_SIMULATION`。

生产的 `Xss` 和 `AddOpens` 在 Install 写入运行配置，随配置副本生效。测试和仿真的内置执行器从参数页读取 `Xms`、`Xmx`，并沿用目标机运行配置。端口、路径、profile、制品位置和网关由应用信息及发布流程提供。

生产模板的 `other-app-params` 接受 `name=value`，例如 `dubbo.registry.address=zookeeper://10.179.4.245:2181，parameter2=aaa`。`other-jvm-params` 接受 GC、内存比例和 Heap Dump 的 `-XX` 选项内容，例如 `HeapDumpPath=/opt/theone-jdk21/product/19572/fosun-legacy-adapter/logs，MaxRAMPercentage=50.0，+UseG1GC`。两个字段均以半角或全角逗号分隔。Install 将应用参数放在 `-jar` 后，将 JVM 参数放在 `-jar` 前，并把两组参数保存到当次配置副本。参数页的新值随下一次完整发布生效，实例重启继续使用已发布的配置副本。显式选择 GC 时替换默认 G1。已显式配置 `Xmx` 时，最大堆大小由 `Xmx` 决定。

应用切换到 JDK 21 后，测试和仿真实例在保存迁移配置时按共享模板生成参数页，生产实例通过「JDK 21 参数」从同一份模板生成参数页。`other-app-params` 和 `other-jvm-params` 的初值为空，由各实例独立填写。生产发布读取这两个字段，测试和仿真发布沿用目标机运行配置。模板更新保留已存在的实例值。

2026 年 12 月 8 日，参数处理类和目标脚本发布到 TheOne 副本，三种环境登记了两个模板字段。经实例绑定核验后，将当前已生效的生产 Dubbo 地址登记到资源 `38598`、`38599` 的 `other-app-params`。两页的 `other-jvm-params` 均为空。生产 Install 参数生成器从两个资源实际读出生产 Dubbo 覆盖值。隔离测试验证完整部署生成新配置副本，重启在下一次发布完成前仍读取原有生效副本。副本的回退备份位于 `/opt/devops-jdk21-lab/releases/jdk21-extra-parameters.icadAhr6/previous/`。

本次补丁让 JDK 21 Jar 实例默认按生产模板顺序展示参数，切换到 JDK 21 时从同应用同环境的旧资源继承匹配字段。参数页的 `version_code` 根据该应用最近的生产部署记录读取，在生产 PushIn 成功后同步到该应用的 JDK 21 资源。缺少可确认版本或最近的记录有分歧时留空。`phoenix-product` 的四个现有资源已回填 `20261203-090410-1508-master-tangwei1`。自动回填和通用模板已在副本的独立目录完成 Java 7 编译与只读版本校验，等待加载补丁。

生产选版本部署要求 TheOne 当前会话已通过登录认证，并校验实例发布权限。仅从「下次自动登录」恢复身份时，页面提供「去登录」入口；登录完成后需重新选择版本并提交。

Install 根据参数页、已选端口和应用访问路径在目标机生成 `/etc/theone-jdk21/product/<deployId>/<应用>/{runtime.env,port,context}`，提交部署时允许目标目录尚未存在。运行使用该次 Install 保存的启动配置副本。同一次动作重试复用该副本，恢复旧版本时使用上次成功发布的配置。首次安装复用制品库公共运行模板，默认 `JAVA21_HOME=/opt/jdk-21`，启动时固定 `prod` profile。端口已被旧 Tomcat 或旧 JVM 占用时会在摘流前停止，需先完成旧运行时交接。

生产启动 JAR 写入 `/var/www/webapps/<运行名>/<运行名>-exec.jar`，Java 的 `-jar` 参数也使用该路径。运行名默认使用应用登记名。应用 `fosun-legacy-adapter` 的生产运行名为 `fosun-legacy-adapter-service`，按应用统一解析。制品和发布记录仍以应用 ID `1917` 关联。实例在自身发布目录保存制品和回退状态。切换前按启动路径、监听 PID 和健康状态识别旧进程，标准目录绑定到唯一生产部署 ID。

已完成 JDK 21 发布的生产实例可从卡片重启或停止。重启复用该实例已发布的制品和启动配置，依次执行摘流、停止、启动和健康检查后挂流。停止执行摘流和停止，保留已发布版本和配置，便于随后重启。卡片在已有操作运行时禁用重复操作。

隔离验收使用真实 JDK 21，确认启动参数为 `prod`、健康检查返回 `UP`，并覆盖端口冲突、错误校验和、旧 profile 混入、多 upstream 挂流和部分失败恢复。Java 7 下完成类编译、计划测试和字节码补丁幂等检查。副本已发布，生产资源类型 ID 为 `171`，生效的版本目录为 `/opt/devops-jdk21-lab/releases/jdk21-product-20261203-021503/`。已在 `phoenix-product` 线上卡片读取版本选择列表，确认 JDK 21 仿真归档 `80922` 可选。生产实例配置表当前为空，真实生产实例需要登记运行配置和流量绑定后安排验收。 [生产路由](theone-jdk21/general-release/Jdk21Product.java) · [执行器](theone-jdk21/general-release/DeployJarAppWithJDK21.java) · [资源登记](theone-jdk21/general-release/product.sql)

`10.179.5.155:6001` 和 `10.179.5.156:6001` 的 `phoenix-product` 进程均使用 `prod` profile 和 Alibaba Dragonwell Extended `21.0.11.0.11+21`，归属 Alibaba Cloud Linux 4 RPM。CentOS 7 节点 `10.179.5.145` 在 `/opt/jdk-21` 并行安装同一 Java 版本的官方通用 x86_64 包，运行时构建号为 `+10-GA`。安装包通过官方 SHA-256 校验，`javac --release 21` 编译和运行通过，JDK 8 的二进制摘要与默认 `java` 的解析结果经前后核对一致。实例 `17959` 的生产运行参数和 Kong upstream 尚待配置。 [官方发行包](https://github.com/dragonwell-project/dragonwell21/releases/tag/dragonwell-extended-21.0.11.0.11%2B10_jdk-21.0.11-ga)
