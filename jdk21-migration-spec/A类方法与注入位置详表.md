# A 类 13 个类：方法清单与注入位置详表

> 基于 CFR 反编译源码（[decompiled-lab/](decompiled-lab/)）逐类提取。每个 A 类列出对外 public 方法，并标注它在被改写的原生类里**具体被哪个方法的哪一行调用**。
>
> 用途：在干净副本（10.58.1.41）重实现时，知道每个类要实现哪些方法、以及这些方法要挂回原流程的哪个节点。

---

## 注入全景（一张图看懂挂哪）

```
[保存应用]  OpsApplicationController.create/update
              → GeneralJdk21.enabled/selected/allowed/applicationError/failure
              → Jdk21PhaseOne.checkApplication          ← "改应用名报400"就在这
              → Jdk21Simulation.save

[保存实例]  OpsAppInstanceConfigController.create/update
              → GeneralJdk21.instanceError/failure/requiresInstanceValidation/findConfig
              → Jdk21PhaseOne.checkInstance/checkInstanceRoute/unbound
              → Jdk21ResourceProperties.testSave/saved/prepareTest/lockTestConfig/transactions
              → Jdk21TestDeployment.retainRemovedBeforeSave

[发起/重试部署] OpsAppDeployController
              → Jdk21TestDeployment.submitLifecycle / submit / retry
              → Jdk21Simulation.submit / retry / lifecycle
              → Jdk21Product.retry / lifecycle / route / batchGuard

[部署执行]  DeployJarApp / AbstractOpsManageAppExecutor
              → Jdk21Routing.resourceType / forbidExecution / jenkins / artifact
              → (命中) DeployJarAppWithJDK21 编排

[缩容]      OpsApplicationShrinkageService
              → Jdk21TestDeployment.guardShrinkage / deleteConfig
              → Jdk21SharedTestShrinkage.validate / record

[日志路径]  SceneResourceActionLogFileAppender
              → Jdk21TestDeployment / Simulation / Product.actionLogPath

[资源参数视图] SceneResourcePropController
              → Jdk21ResourceProperties.applyManagedParameterView

[应用详情卡片] OpsApplicationController.listApp
              → Jdk21EnvironmentStatus.enrich / Jdk21Simulation.enrich / Jdk21Product.enrich
```

---

## 1. `GeneralJdk21`（总开关 + 权限/校验门面）

| public 方法 | 作用 |
|---|---|
| `enabled()` | 判断 `catalina.base == /opt/devops-jdk21-lab/theone`，lab 环境恒 true |
| `selected(jdkVersion)` | 判断版本字段是否为 JDK21/"21" |
| `allowed(appId, boolean)` / `allowed(appId, "PRODUCT", facade)` | 保存权限校验 |
| `applicationError(app, oldApp)` / `instanceError(config, oldConfig)` | 返回错误文案（null=通过） |
| `failure(msg)` | 统一失败返回 |
| `findApp(id)` / `findConfig(id)` | 取实体 |
| `check(repo, ref, pom[, appId])` | 校验仓库/分支/POM 是否走 JDK21，返回 JSONObject |
| `validationError(json)` | 从 check 结果取错误 |
| `requiresInstanceValidation(new, old)` | 实例是否需要校验 |
| `retainWarDeployment(deployEntity)` | 是否保留旧 war 部署 |
| `retainWarDeployment` / `buildOnly` | 其它场景判断 |

**注入位置**：`OpsApplicationController.create(L124/132/136)`、`update(L316/317/318/321/326/327/328/331)`；`OpsAppInstanceConfigController.create(L73/80/83)`、`update(L154/155/157/159/165/168/213/231/241/273/297)`。

---

## 2. `Jdk21Routing`（部署路由决策）

| public 方法 | 作用 |
|---|---|
| `resourceType(appEnv, appType, appId, configId, jdkVersion)` | 返回该部署是否走 JDK21 的资源类型（null=不走）——核心分流 |
| `forbidExecution(configId, appId)` | 对禁止的部署直接抛异常 |
| `existingAppPreview(appId, configId)` / `phoenix(...)` / `scoped(...)` | 边界判断 |
| `artifact(appId, configId)` / `jenkins()` / `ref(...)` | 制品名/Jenkins 地址/git ref |
| `existingWarTestResource(...)` | 旧 war 测试资源兼容 |
| 常量 | `ARTIFACT="app-api-exec.jar"`、`JOB="JDK_21_Jar"`、`RESOURCE_CODE="spring-boot-jdk21-test"` |

**注入位置**：`DeployJarApp`（执行前 `forbidExecution`；JDK 版本/Jenkins 作业名决策）、`AbstractOpsManageAppExecutor`、`OpsAppDeployFacade`、`Jdk21PhaseOne`（`checkInstanceRoute` 内部）。

---

## 3. `Jdk21PhaseOne`（试点范围围栏）

| public 方法 | 作用 |
|---|---|
| `pilot(appId)` | 是否为试点应用（appId == 系统属性 phase1.appId） |
| `checkApplication(appId, appName, appType, jdkVersion, isCreate)` | 保存应用时归一化 JDK 版本；超范围抛 `InvalidScope`(400) |
| `checkInstance(appId, appId2, appType, jdkVersion)` | 保存实例时校验 |
| `checkInstanceRoute(configId, appId, appId2, appType, jdkVersion)` | 路由保存时校验 |
| `unbound(configId, appId)` | 是否为未绑定的新 JDK21 部署 |
| `closeDeployment(appId)` | 试点应用关闭部署时抛 `DeploymentClosed`(409) |
| 常量 | `APP_NAME="app-api-jdk21-lab"`；`APP_ID=System.getProperty("theone.jdk21.phase1.appId")` |

**注入位置**：`OpsApplicationController.create(L140)`、`update(L336)`；`OpsAppInstanceConfigController.create(L87)`、`update(L112/174/175/180/201)`。

> **重实现重点**：常量 `APP_NAME`/`APP_ID` 硬编码 → 改成数据库 scope 配置表，否则"改不了应用名"问题会重现。

---

## 4. `Jdk21TestDeployment`（TEST 环境状态/计划）

| public 方法 | 作用 |
|---|---|
| `submit(deployId, configId)` | 提交 TEST 部署 |
| `submitLifecycle(deployId, isStart)` | 提交启停 |
| `retry(planId, buildId, resourceId, actionTypeId, isStart)` | 重试某动作 |
| `guardShrinkage(deployIds)` | 缩容守卫 |
| `deleteConfig(configId)` | 删除配置 |
| `actionLogPath(buildId, sceneResourceId, actionTypeId)` | TEST 日志路径 |
| `retainRemovedBeforeSave(config)` | 保存前保留已移出 IP |

**注入位置**：`OpsAppDeployController.startBySimple(L262)`、`stopAppBySimple(L292)`；`OpsApplicationShrinkageService.guardShrinkage/deleteConfig`；`SceneResourceActionLogFileAppender`；`OpsAppInstanceConfigController.update(L214/215/230/242)`。

---

## 5. `Jdk21Simulation`（SIMULATION 环境）

| public 方法 | 作用 |
|---|---|
| `save(app, facade)` | 保存应用时联动仿真 |
| `submit(deployId, appId, gitVersion, facade)` | 提交仿真部署 |
| `retry(...)` / `lifecycle(facade, deployId, isStart)` | 重试/启停 |
| `enrich(responseObject, appId, envtype)` | 应用详情卡片补仿真数据 |
| `actionLogPath(...)` | 仿真日志路径 |

**注入位置**：`OpsApplicationController.update(L312)`、`listApp(L491)`；`OpsAppDeployController.deploySimulationByDeployId(L651)`、`trigger`；`SceneResourceActionLogFileAppender`。

---

## 6. `Jdk21Product`（PRODUCT 环境）

| public 方法 | 作用 |
|---|---|
| `retry(...)` / `lifecycle(facade, deployId, isStart)` | 生产重试/启停 |
| `route(facade, deployId, envTypes, planType, resourceId)` | 生产路由（Kong 切换） |
| `batchGuard(appIds, envTypes, ...)` | 批量发布守卫 |
| `configuration(...)` / `legacyLifecycle(deployId)` / `initializeScaledNodes(...)` | 生产配置/生命周期/扩缩容 |
| `enrich(responseObject, appId, envtype)` | 应用详情卡片补生产数据 |
| `actionLogPath(...)` | 生产日志路径 |

**注入位置**：`OpsApplicationController.listApp(L492)`；`OpsAppDeployController.trigger(L725)`；`SceneResourceActionLogFileAppender`。

---

## 7. `Jdk21TestKong`（Kong 托管）

被 `DeployJarAppWithJDK21.productKong/kong` 与 `Jdk21Product.route` 调用。核心动作：`push-in`（挂流量）、`pull-out`（摘流量）、`check`（预检）、`updateManagedProduction/updateProduction`。

---

## 8. `Jdk21ResourceProperties`（运行时资源参数）

| public 方法 | 作用 |
|---|---|
| `testSave(config)` | 测试实例保存时资源参数校验 |
| `saved(json/config)` / `prepareTest(config, map)` | 保存后处理/准备测试参数（Xms/Xmx/端口） |
| `lockTestConfig(config)` | 加锁读测试配置 |
| `transactions()` | 事务管理器 |
| `applyManagedParameterView(model, resourceId)` | 给资源参数页注入托管参数视图 |

**注入位置**：`OpsAppInstanceConfigController.update(L208/232/236/258/265)`；`SceneResourcePropController`。

---

## 9. `Jdk21SharedTestShrinkage`（共享 TEST 缩容）

| public 方法 | 作用 |
|---|---|
| `validate(deployEntity)` | 缩容前校验 |
| `record(deployEntity)` | 记录缩容 |
| `findConfigForCard(service, id)` | 卡片查询配置 |

**注入位置**：`OpsApplicationShrinkageService`（替代原 `opsAppDeployService.update`）。

---

## 10. `Jdk21EnvironmentStatus`（环境状态卡片）

| public 方法 | 作用 |
|---|---|
| `enrich(responseObject, appId, envtype)` | 应用详情卡片补 JDK21 环境状态 |

**注入位置**：`OpsApplicationController.listApp(L490)`。

---

## 11. `Jdk21DeploymentLinks`（部署链接）

被 `Jdk21Product/Simulation/EnvironmentStatus` 调用，生成卡片用部署链接。间接由应用详情页驱动。

---

## 12. `Jdk21TestAction`（测试动作辅助）

| public 方法 | 作用 |
|---|---|
| `execute(props, vm, log)` / `executeSimulation(...)` | 被 `DeployJarAppWithJDK21` 按动作类型分发调用的单点执行入口 |

---

## 13. `DeployJarAppWithJDK21`（部署总编排引擎）

对外三个入口：`executeTest` / `executeSimulation` / `executeProduct`，内部统一走 `execute(..., env)`。按 `actionTypeId` 分发（1=install、3=start、4=stop、5=configuration、8=flume、11=build、18=sync、19=anchor、20=center/verify、24=finish/push-in、25=pre-cutover）。
- 提交 Jenkins（`JDK_21_Jar_TEST` / `JDK_21_Jar_SIMULATION`）→ 等构建 → 拉制品 → 校验 SHA-256 → 下发 salt 脚本（`jdk21-test-target.sh`）→ 切 Kong。
- 被 `Jdk21Routing.resourceType` 判定为 JDK21 部署后，由原 `DeployJarApp` 间接驱动。

> **重实现建议**：参照原 `DeployJarApp`（312 行）的骨架，新增 `DeployJDK21JarApp` 继承 `AbstractOpsManageAppExecutor`，不要直接复制这 600 行。

---

## 重实现映射表（原方法 → 新能力挂点）

| 原 DevOps 节点 | 原生方法 | JDK21 分支要挂的新能力 |
|---|---|---|
| 保存应用 | `OpsApplicationController.create/update` | `GeneralJdk21` 校验 + `Jdk21PhaseOne.checkApplication` + `Jdk21Simulation.save` |
| 保存实例 | `OpsAppInstanceConfigController.create/update` | `Jdk21PhaseOne.checkInstance(Route)` + `Jdk21ResourceProperties` + `Jdk21TestDeployment.retain` |
| 发起部署 | `OpsAppDeployController.deploy*/start*/stop*/trigger` | `Jdk21TestDeployment/Simulation/Product.submit|submitLifecycle|retry` |
| 部署执行 | `DeployJarApp` / `AbstractOpsManageAppExecutor` | `Jdk21Routing.resourceType` 分流 → `DeployJDK21JarApp` |
| 缩容 | `OpsApplicationShrinkageService` | `Jdk21TestDeployment.guardShrinkage` + `Jdk21SharedTestShrinkage` |
| 日志 | `SceneResourceActionLogFileAppender` | 三环境 `actionLogPath` |
| 资源参数页 | `SceneResourcePropController` | `Jdk21ResourceProperties.applyManagedParameterView` |
| 应用详情 | `OpsApplicationController.listApp` | 三环境 `enrich` |

---

## 重构红线（用户明确，强制执行）

### 红线 1：不再有"应用白名单"
- **不 hardcode 任何 appId / webName / appType / configId**；
- JDK21 是**对所有应用开放的通用能力**——任何应用只要在保存时选了 `jdkVersion=JDK21`，就自动走 JDK21 部署流程，不需要事先把它登记到某个名单里；
- 删除 `Jdk21PhaseOne` 的硬编码 `APP_NAME="app-api-jdk21-lab"`、`APP_ID=System.getProperty("theone.jdk21.phase1.appId")`；
- 删除 `Jdk21Routing` 里所有硬编码特例：`"1532"`（phoenix appId）、`"1433"`、`"18555"`、`"18421"`（configId）、`INSTANCE_ID`、`PHOENIX_CONFIG` 系统属性；
- 删除 `Jdk21RoutePreviewController` 里 `18421L` / `1433` / `1532` 的特例判断；
- 删除 `Jdk21ResourceProperties` 里 `"JDK21-TEST-config-"`、`"spring-boot-jdk21-test"` 这类硬编码前缀/资源码（这些是按"哪个实验应用"写死的，应改成按环境通用派生）。

### 红线 2：唯一允许 hardcode 的 = "JDK21 参数配置模板"
- 运行时技术参数模板（Xms/Xmx/端口格式/启动命令模板/Jenkins 作业名 `JDK_21_Jar*`/制品路径基座）这类**技术规格常量**可以保留为常量类；
- 但"哪个应用能用这个模板"不能写死——模板是公共的，应用按需选用。

### 红线 3：不再有"PhaseOne/PhaseTwo/PhaseThree"这种阶段类
- `Jdk21PhaseOne`、`Jdk21PhaseTwo`、`Jdk21PhaseThree` 这类按时间阶段命名的类，在重构后**全部消失**；
- 能力按"职责"命名（Scope/Validation/Routing/Deployment），不按"第几批试点"命名。

---

## `Jdk21PhaseOne` 6 个方法的目标归位（重构后）

现状：6 个方法全部被引用（无死方法），但塞进了一个误导性的阶段类。重构后按职责拆到 3 个落点：

| 原方法（Jdk21PhaseOne） | 被谁用 | 重构后归属 | 新职责 |
|---|---|---|---|
| `pilot(appId)` | `Jdk21Routing`、`OpsAppInstanceConfigController` | **`Jdk21ScopeService`（新）** | 重构后此方法**语义消失**——不再判断"是不是试点"；改为通用判断"该应用是否已启用 JDK21"（读 `ops_app_entity.jdk_version == JDK21`） |
| `unbound(configId, appId)` | `OpsAppInstanceConfigController` | **`Jdk21ScopeService`（新）** | 判断"该实例配置是否为新建、尚未绑定部署计划"——通用逻辑，与试点无关 |
| `checkApplication(appId, appName, appType, jdkVersion, isCreate)` | `OpsApplicationController` | **`OpsAppEntityService.validateJdk21(...)`**（并入现有 service） | 保存应用时：归一化 `jdkVersion` 字段 + 校验应用名格式。**删除"超范围抛 InvalidScope"逻辑**——只要选了 JDK21 就允许保存 |
| `checkInstance(appId, appId2, appType, jdkVersion)` | `OpsAppInstanceConfigController` | **`OpsAppInstanceConfigService.validateJdk21(...)`** | 同上，实例保存时的归一化与校验 |
| `checkInstanceRoute(configId, appId, appId2, appType, jdkVersion)` | `OpsAppInstanceConfigController` | **`Jdk21Routing.validateRoute(...)`** | 路由保存时的 JDK21 一致性校验（原 `phoenix/existingAppPreview` 特例删除） |
| `closeDeployment(appId)` | `Jdk21Routing`、`OpsAppDeployFacade` | **`Jdk21Routing.ensureDeployable(...)`** | 部署前闸门。重构后**不再因"是试点应用"而关闭部署**；改为通用校验"该应用的 JDK21 制品/配置是否就绪" |

### 重构后的包结构建议

```
com.lvmama.ops.deploy.jdk21/
├── Jdk21ScopeService            # 替代 pilot/unbound/白名单判断（读数据库，不 hardcode）
├── Jdk21Routing                 # 替代 resourceType/forbidExecution/jenkins/artifact/closeDeployment
├── Jdk21DeploymentEngine       # 替代 DeployJarAppWithJDK21（继承 AbstractOpsManageAppExecutor）
├── Jdk21TestDeploymentService  # 替代 TEST 环境的 submit/retry/lifecycle/actionLogPath
├── Jdk21SimulationService       # 替代 SIMULATION
├── Jdk21ProductService          # 替代 PRODUCT
├── Jdk21KongGateway            # 替代 Jdk21TestKong
├── Jdk21RuntimeTemplate        # 唯一允许 hardcode 的地方：Xms/Xmx/端口模板/Jenkins作业名/制品路径
└── Jdk21ResourceProperties     # 保留，但删除 "JDK21-TEST-config-" 等硬编码前缀
```

被改写的 10 个原生类，注入点从 `if (GeneralJdk21.enabled() && ...)` 散写，改为**注册策略**：原 controller 调 `Jdk21ScopeService.isJdk21(app)` 一个判断，命中则委托给上面的 service，不再每个方法散写 if。
