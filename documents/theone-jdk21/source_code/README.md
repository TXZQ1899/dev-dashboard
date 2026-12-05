# TheOne JDK 21 JAR Java 源码与配置归档

归档于 2026-12-02。这里保存新 DevOps 平台所用新增 Java 类、编译期补丁工具、历史阶段源码及相关配置。平台入口为 `10.179.2.152:18090`。TheOne 平台类运行在 Java 7 兼容环境中。Jenkins 构建、业务 JAR 和订单试点的外置兼容类使用 JDK 21。 [改造历史](../../TheOne新DevOps平台JDK21Jar构建改造历史.md)

## Java 源码

| 目录 | 内容 |
|---|---|
| [java/current](java/current/) | 现行源码。包含 JDK 21 保存和路由、路由预览、订单构建与部署、测试环境操作、通用构建及通用 TEST 部署。也保留增加了 `JDK21` 的既有枚举 `JdkVersionType`。 |
| [java/history/phase-one](java/history/phase-one/) | 第一批 `JdkVersionType` 和独立试点范围检查的初版。 |
| [java/history/phase-two](java/history/phase-two/) | 第二批 `Jdk21PhaseOne`、`Jdk21Routing`、`Jdk21RoutePreviewController`。 |
| [java/history/phase-three](java/history/phase-three/) | 第三批切换到 `phoenix-order` 后的路由与预览源码，以及初版 `PhoenixOrderBuildController`。 |
| [java/history/phase-five](java/history/phase-five/) | 第五批扩展后的路由预览源码。 |
| [java/history/managed-test-initial](java/history/managed-test-initial/) | 本次归档开始时保留的通用 TEST 部署类工作区快照。归档期间校验确认的已发布源码保存在 `java/current/`。 |
| [java/tools](java/tools/) | Javassist 编译期补丁与专用探针。按批次收录 `PatchPhaseOne`、`PatchPhaseTwo`、`PatchPilotActionLog`、`PatchPilotSaltLoopback`、`PatchGeneralJdk21`、`PatchJdk21TestDeployment`、`PhaseOneProbe`、`StageTwoProbe` 和 `RouteProbe`。 |

| Java 类 | 用途 |
|---|---|
| `Jdk21PhaseOne`、`Jdk21Routing` | 版本字段规范化、历史试点映射及部署路由判断。 |
| `Jdk21RoutePreviewController` | 查询指定配置解析出的 Jenkins、资源、制品路径及计划动作。 |
| `PhoenixOrderBuildController`、`PhoenixOrderDeployController` | 订单专属构建、验包与原生 TEST 部署入口。现行构建类以第三批源码和第四批记录的部署链接替换恢复。 |
| `PhoenixOrderEnvironmentController` | 订单 TEST 环境的停止、重启、部署及原生详情入口。 |
| `DisableWarRegistration` | 订单回环 TEST 的外置启动兼容类，以业务 JAR 的 JDK 21 运行时编译。 |
| `GeneralJdk21`、`GeneralJdk21BuildController` | Maven 校验、权限判定及通用 Jenkins 构建入口。 |
| `Jdk21TestDeployment`、`Jdk21TestAction` | 通用 TEST 发布的目标校验、原生计划提交和目标机动作处理。 |
| `JdkVersionType` | 原有枚举，第一批新增 `JDK21("21", 4)`。 |

各批次含同名类。查阅现行实现时使用 `java/current/`。补丁重建还需要原 TheOne 部署的类、依赖和对应阶段的基线。编译期工具引用的既有类，如 `OpsAppInstanceConfigController` 和 `OpsAppDeployFacade`，通过 Javassist 按方法插桩。 [Java 来源及 SHA-256](java-sources.tsv) · [副本发布目录源码摘要](config/theone/java-release-sha256.tsv)

## 配置内容

| 目录 | 内容及实际位置 |
|---|---|
| [config/platform](config/platform/) | 新副本的 Nginx、systemd、Tomcat Connector 与 Context、Spring 调度和 Shiro、Dubbo 以及 `theone.jdk21.phase*` JVM 参数。实际服务目录在 `10.179.2.152:/opt/devops-jdk21-lab`。 |
| [config/theone](config/theone/) | 第三批构建 scope、第四批部署计划绑定、环境页操作与重启计划映射，以及通用 TEST 发布组件的存在性核对。 |
| [config/database](config/database/) | 从共享库按范围只读导出的全局配置、资源类型与属性、实例、场景资源、计划及动作。脚本记录通过 `resource-actions.tsv` 的 ID、类型和 SHA-256 对照 `actions/` 内的 Groovy 内容，目录中也保留首轮试跑脚本 `1985`、`1986`。 |
| [config/jenkins](config/jenkins/) | `10.58.9.227` 的 JAR 制品登记、Job 参数、构建工具链字段和 Maven settings 的非敏感内容。 |
| [config/repository](config/repository/) | `10.179.2.153` 上相关 rsync 模块、JDK 21 模板清单和 `runtime.properties`。 |
| [config/target](config/target/) | `10.58.9.227` 上订单、产品的 systemd 服务选定字段，订单目标 scope 和现行运行参数。 |

配置来自指定服务和资源记录。JSON 与 TSV 只导出本次相关字段。systemd 文件是选定字段的摘录。Maven 配置中如有凭据字段会脱敏。归档保留 Git 身份、凭据文件的路径引用和已发布制品的摘要，凭据值留在原服务端。JSON 中 Jenkins Job 的 `defaultValue: null` 表示 XML 未提供默认值或值为空。 [配置导出索引与 SHA-256](config-sources.tsv)

## 关键运行绑定

| 场景 | 关联标识 |
|---|---|
| 第二批 App API 预览 | 配置 `18556`，资源类型 `166` |
| 订单构建与部署试点 | 应用 `1532`，配置 `18557`，构建资源 `38516`，部署资源 `38519`，资源类型 `167`，部署计划 `16998` |
| 订单环境页操作 | 部署计划 `16999`，停止计划 `17001`，历史重启计划 `17000` |
| 订单四步重启 | 资源类型 `168`，资源 `38520`，计划 `17002` |
| 通用 TEST 发布 | 资源类型 `169`（`jdk21-managed-jar-test`），动作类型 `41`，计划对象类型 `jdk21_test_deploy` |

订单试点及通用 TEST 发布分别按自身的资源类型和计划运行。操作细节可对照相应源码和原始脚本。 [第四批部署脚本](../phase-four/) · [订单环境操作脚本](../environment-controls/) · [通用构建及 TEST 发布脚本](../general-release/)
