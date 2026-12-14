# TheOne 副本 DevOps 平台改造与在线补丁指南

本文面向维护 TheOne 副本的 Agent 和工程师。按实际请求链路定位改造点，基于副本正在运行的版本构建补丁，在独立发布目录核验后切换文件，再分别验收平台服务、共享数据库中的配置和业务进程。2026-12-10 的 JDK 21 参数修复贯穿下文。

## 副本边界与在线修复原理

| 组件 | 副本中的位置与职责 |
| --- | --- |
| Nginx | `10.179.2.152:18090` 是副本入口。SPA 从 `/opt/devops-jdk21-lab/apps/ops-admin/` 提供，`/theone-web/` 代理到回环端口 `18091`，`/cmdb-web/` 代理到 `18080`。副本入口返回 `X-DevOps-Instance: jdk21-lab`。 |
| TheOne | `devops-jdk21-lab-theone.service` 使用 `/opt/jdk1.7.0_79`，独立的 `CATALINA_BASE` 为 `/opt/devops-jdk21-lab/theone`。Web 应用目录是 `/opt/devops-jdk21-lab/apps/theone-web/`，平台 Java 类和随类加载的资源位于 `WEB-INF/classes/`，应用依赖位于 `WEB-INF/lib/`。 |
| CMDB 与后台任务 | CMDB 有独立副本服务。Tomcat 副本有独立日志、临时目录和会话 Cookie。副本禁用了自动部署及相关定时任务和消息监听器，RPC 使用已配置的副本边界。 |
| 数据库 | TheOne 副本沿用共享数据库。通过副本页面保存的参数，以及通过 SQL 写入的模板定义和资源记录，都可能影响共享数据。 |
| 业务构建及运行 | TheOne 发起 Jenkins 构建，通过已登记的制品和原生计划调度业务节点。平台自身用 Java 7，JDK 21 业务 JAR 由 Jenkins 构建并在业务节点用 Java 21 启动。 |

“在线修复”是对已运行的副本实施一次小范围发布。Java 补丁先离线生成，停副本 TheOne 后逐个原子替换目标文件，再启动该服务。新 Web 应用类加载器读取新的 `.class` 和资源文件。逐文件重命名只能保证单个文件完整，停止服务使整组相互依赖的文件在下一次启动时同时生效。仅改静态文件、JSP 或数据库时，按实际加载和缓存行为决定涉及的服务。

JDK 21 扩展在代码中保留副本和业务范围判断。比如 `GeneralJdk21.enabled()` 检查副本的 `catalina.base`。现有入口还会判定应用、环境、资源、VM、计划和权限，继续按原有规则处理其他请求。系统级副本隔离和这些代码判断各有作用。 [副本配置归档](source_code/config/platform/) · [副本准备与改造历史](../TheOne新DevOps平台JDK21Jar构建改造历史.md#2-副本准备与发布方式) · [副本判断源码](general-release/GeneralJdk21.java)

## 确认目标与调用链

1. 从 Application Atlas 容器经 JumpServer 核对主机、服务、入口端口和应用目录。以系统服务当前配置和活动资源为准，历史发布目录用于比对。服务器侧操作遵循仓库的 JumpServer 约定。 [项目操作规则](../../PROJECT_GUIDE.md#21-服务器登录与远程命令仅限-jumpserver)
2. 从实际页面或接口定位入口。先记录请求路径、关键输入 ID、当前响应和出错条件，再追到 Controller、业务类、数据库和执行端。涉及启动参数时一直追到 `java` 的实际参数列表，页面保存成功只证明配置层的结果。
3. 把 `appId`、TEST 配置 ID、部署 ID、`sceneResourceId`、场景、资源类型和 VM ID 分开核对。涉及原生动作时，再记录计划 ID、TheOne 运行号和动作 ID。Jenkins 构建号用来定位制品，TheOne 运行号用来定位部署步骤。
4. 明确此次变更涉及哪些类、资源文件、共享库记录和服务。记录已有后台任务及当前进行中的计划。Java 服务切换安排在受影响的计划可安全中断或已经结束时。

从仓库根目录执行下面的只读检查。远端命令的结果看脚本打印的 `rc`，封装脚本进程的退出码主要反映连接和调用是否完成。

```bash
docker --context lenovo exec -i envscope-local python3 - \
  --ip 10.179.2.152 \
  --cmd 'hostname; systemctl show devops-jdk21-lab-theone -p MainPID -p ActiveState -p FragmentPath -p WorkingDirectory' \
  < .trae/skills/jumpserver-server-access/scripts/remote_exec.py
```

查资源身份时，可通过副本现有的服务端数据库连接执行定向查询。下例按用户提供的页面 ID 查场景、资源类型和 VM。根据结果继续连接对应的部署或 TEST 配置记录。

```sql
SELECT r.id, s.scene_type, r.resource_name, t.resource_type_code, r.vm_id
FROM to_scene_resource r
JOIN to_scene s ON s.id = r.scene_id
JOIN to_resource_type t ON t.id = r.resource_type_id
WHERE r.id = 38653 AND r.is_valid = 'Y'
  AND s.is_valid = 'Y' AND t.is_valid = 'Y';
```

本次结果为 `SIMULATION`、`JDK21-SIM-deploy-19267-2905`、`jdk21-managed-jar-simulation`。再由部署 `19267` 确认应用为 `phoenix-preprocess`，VM 为 `2905`。命令行里的 `test` 是 Spring profile，场景以资源记录为准。

## 选择补丁方式

| 改造点 | 实施方式 | 重点检查 |
| --- | --- | --- |
| 已有完整源码的扩展类 | 用副本 Java 7 和依赖编译该类，按包路径发布产物。 | 校验类名、签名、字节码主版本和内部类。联动修改的调用方、被调用方与资源一起发布。 |
| 已部署的旧平台类，需要改变调用点 | 用 Javassist 和准确的已部署类在隔离目录生成新字节码。业务逻辑放在有源码的扩展类中。 | 用完整方法签名选重载；核对插入位置、调用次数、权限、返回值、异常和旧分支。 |
| Java 类加载的脚本或 JSP | 查清类资源名或视图的真实路径，再发布对应文件。 | Java 资源路径、脚本语法、JSP 渲染及实际请求是否读取了新版本。 |
| OPS-ADMIN 静态资源 | 从当前 `index.html` 找入口 JS 和活跃 chunk，于暂存目录改写内容并重新计算摘要。 | 更新 chunk、入口 JS 的加载映射和 `index.html`；先发布新资源再切换入口，旧资源随入口备份留存。 |
| 资源模板、计划或动作数据 | 共享库用范围明确的迁移，实例参数走有权限的 TheOne 原生接口。 | 写入前后按主键回查，分开保存模板定义、实例值和计划绑定的证据。 |

可直接参考仓库中的 JSP 和前端补丁。前端发布工具要求匹配位置唯一，产出新的静态文件名及入口映射。复核实际浏览器请求的 chunk，同时验证成功和失败回调。 [JSP 参数视图补丁](general-release/patch_jdk21_parameter_view.py) · [OPS-ADMIN 发布逻辑](general-release/publish_front.py) · [环境页发布逻辑](general-release/publish_environment_front.py)

## 构建 Java 补丁

### 准备可比对的基线

在副本服务器的 `/opt/devops-jdk21-lab/releases/` 下创建当次私有发布目录。将源文件、补丁工具和小范围测试输入传到该目录。经 JumpServer 传包时可用压缩包分块传输，完整重组后先核对 SHA-256 再解包。每段终端命令检查远端返回码，传输中断时先核对远端暂存文件再续传。源码包及日志中仅保留用于构建和复核的文件，认证信息留在授权环境。

对涉及的线上文件记录路径、属主、权限和 SHA-256。已有源码的扩展类可以把上一版源码和本次源码分别编译，再用 `javap -p -c` 对照线上类与上一版的签名、调用与指令。对于没有源码的类，以本次确认的实际部署文件或已证明等价的备份为输入。基线不符时先追查其他发布，避免拿旧源码覆盖其新增逻辑。

### 扩展类重新编译

以下命令在副本服务器的当次发布目录执行。示例构建本次两个扩展类及配套的类路径资源。Servlet API 来自该副本实际使用的 Tomcat。

```bash
web=/opt/devops-jdk21-lab/apps/theone-web/WEB-INF
jdk7=/opt/jdk1.7.0_79/bin
servlet_api=/opt/apache-tomcat-theone/lib/servlet-api.jar
package=com/lvmama/ops/deploy/extra
classpath="$web/classes:$web/lib/*:$servlet_api"

test -r "$servlet_api" || exit 1
mkdir -p compiled
"$jdk7/javac" -encoding UTF-8 -source 7 -target 7 \
  -cp "$classpath" -d compiled \
  Jdk21ResourceProperties.java DeployJarAppWithJDK21.java
bash -n target.sh
cp target.sh "compiled/$package/jdk21-test-target.sh"

"$jdk7/javap" -classpath compiled -verbose \
  com.lvmama.ops.deploy.extra.Jdk21ResourceProperties | grep 'major version:'
find "compiled/$package" -maxdepth 1 -type f -print
```

对每个新增或重编的 Java 7 扩展类确认 `major version: 51`。检查产物清单也包含如 `Jdk21ResourceProperties$1.class` 的匿名内部类。核对 `DeployJarAppWithJDK21.targetScript()` 使用相对类资源名 `jdk21-test-target.sh` 读取脚本，因此发布时脚本文件名和包目录必须与类一致。 [部署执行器源码](general-release/DeployJarAppWithJDK21.java) · [目标机脚本](general-release/target.sh)

### 用 Javassist 修改旧平台类

Javassist 由一次性补丁程序运行。程序通过 `ClassPool` 加载原类、平台依赖和辅助类，用 `CtClass.getDeclaredMethod(name, argTypes)` 选择目标方法，修改方法体后通过 `writeFile(outputDir)` 生成类文件。补丁工具和 Javassist 依赖留在构建阶段，服务发布清单只包含运行需要的类和资源。

| Javassist 操作 | 用途 | 本仓库示例 |
| --- | --- | --- |
| `insertBefore` | 在原方法执行前校验、路由或短路返回。 | 应用及实例保存前检查副本范围、原有权限和 Maven 配置。 [PatchGeneralJdk21.java](general-release/PatchGeneralJdk21.java) |
| `insertAfter` | 原方法执行后补充模型、替换返回值或注册绑定。 | 给 `listConfigValue(Model, Long)` 渲染后的模型补充托管参数视图。 [PatchJdk21Product.java](general-release/PatchJdk21Product.java) |
| `ExprEditor` 与 `MethodCall.replace` | 替换单个调用点。通过 `$proceed($$)` 保留原调用，按需用 `$_` 接收返回值。 | 包装 TEST 实例保存调用，在同一事务中同步托管资源，失败时回滚。 [PatchJdk21ResourceProperties.java](general-release/PatchJdk21ResourceProperties.java) |

具体步骤如下。

1. 用 `javap -p -s -c` 查看类的实际签名和方法体，确认目标包、方法重载、参数类型、返回类型及原本的权限检查。通过 `javap -verbose` 记录原类主版本。浏览器行为和反编译结果共同用于确认调用点。
2. 在补丁程序中精确匹配类名、方法名、参数类型。替换方法调用时，再匹配被调用类及预期次数。插入前扫描目标方法已有的辅助类调用。已插一次且行为一致时保留，匹配异常或有多个调用时停止。仓库中的补丁程序各自有输入前提，例如 `PatchGeneralJdk21` 每次运行都会插入保存校验，应从对应阶段的原始基线生成。
3. 编译辅助类和补丁工具后，从暂存目录运行。类路径前面的目录决定同名类的加载优先级，因此基线目录、辅助类目录和线上依赖目录应各自明确。下面以 `PatchJdk21ResourceProperties` 为例，`baseline-classes` 保存已核验的输入类的完整包路径，`helper-classes` 保存本次需要的新增辅助类。

```bash
test -d baseline-classes && test -d helper-classes || exit 1
mkdir -p patch-tools patched-classes
patch_cp="$PWD/baseline-classes:$PWD/helper-classes:$classpath"
"$jdk7/javac" -encoding UTF-8 -source 7 -target 7 \
  -cp "$patch_cp" -d patch-tools PatchJdk21ResourceProperties.java
"$jdk7/java" -cp "$PWD/patch-tools:$patch_cp" \
  PatchJdk21ResourceProperties "$PWD/patched-classes"
```

4. 核对输出清单与旧类主版本、修改前后签名和目标方法中的调用次数。验证新路由命中时返回正确结果、旧路径仍按原实现执行，以及权限不足、参数错误和事务失败时的行为。具备幂等判断的工具再次处理输出类时，未生成文件也可能表示已有一次正确插桩，应结合调用点证据判断。
5. 仅把本次修改的类及依赖产物加入发布清单，保留前一版逐文件备份。只有既有入口本身需要改动时才重新运行对应的 Javassist 补丁。2026-12-10 的参数修复复用了已有的参数页插桩，仅重编扩展类并更换随类加载的脚本。

## 处理数据库迁移与参数回读

TheOne 的模板定义在 `to_resource_prop`，资源实例在 `to_scene_resource`，实例值在 `to_scene_resource_prop`。用资源类型、定义 ID 和资源 ID 连接，才能确认表单行和实例值属于同一模板。同一字段在三种环境中的定义 ID 可以不同。实例尚未保存时，页面可能已经显示字段，而 `sceneResourcePropId` 仍为空。

1. 在线新增字段时编写单独的迁移 SQL，明确资源类型、有效状态和字段谓词。同步更新新环境的初始化定义。历史全量初始化脚本可能包含类型、计划及属性的改动，在线发布只执行本次需要的增量。发布前导出受影响的定义 ID、字段名、原有描述和状态，以便逐行回退。
2. 迁移运行在同一个数据库连接中。使用相应命名锁防止同类迁移并发，事务中按定义是否存在决定插入，避免重复字段。记录命名锁结果、实际受影响范围和最终验证结果。锁获取失败时检查阻塞原因。零行更新时需用定义 ID、字段值与状态判定目标是否已达成。
3. 通过原生参数页保存实例值。按目标 `sceneResourceId` 读取实际表单，确认 `propId`、资源归属及可用状态。首填字段可用空 `sceneResourcePropId` 提交，由原生接口写入新的实例值记录。提交时只带发生变更的字段，`version_code` 等只读字段留由服务端管理。
4. 保存遇到超时、传输截断、空响应或不符合预期的响应时，重新读取同一资源，并按字段比对预期内容。若仍有差异，查看实例值和授权范围后只处理剩余差异。响应截断后重发整个请求可能重复创建记录。

本次迁移只登记三个托管 JDK 21 类型的 `extraJvmOpts` 并调整相关字段说明。线上变更使用窄范围 SQL，参数值用 `jdk21_fill_params.py` 保存。 [在线迁移 SQL](general-release/runtime-parameter-fields.sql) · [生产模板](general-release/product.sql) · [TEST 与 SIMULATION 模板同步](general-release/parameter-template.sql) · [填充脚本](../../environment-web/runtime/jdk21_fill_params.py)

## 切换副本服务

1. **保存发布清单。** 在当次发布目录保存输入源码、编译输出、变更路径、线上文件摘要、数据库受影响记录、检查命令和回退步骤。逐个记录目标文件的绝对路径，发布目录中的子路径与最终部署路径对应。
2. **重验基线。** 切换前重新检查在线文件的 SHA-256、进程和在途计划。本次用 `sha256sum -c before.sha256` 检查四个文件，并定向查询是否有未结束的 JDK 21 计划。若有其他发布改变了基线，基于新状态重新生成产物。
3. **备份并替换。** 将目标文件按原权限和路径备份到当次目录下的 `previous/`。停对应副本服务，把每个新文件写到目标目录的临时文件，设置核验过的属主和权限，再在同一文件系统用 `mv -fT` 替换目标文件。类和伴随资源作为一组切换。
4. **启动并验收基础服务。** 启动对应副本服务，轮询 `systemctl` 和本地登录页。Java 7 类加载、依赖和 JSP 如有故障，检查对应副本的启动日志。核对本次所有线上文件与暂存产物一致。
5. **应用并验收配套数据。** 对本次这种向后兼容的字段新增，先确认新代码启动正常，再迁移模板定义，随后保存实例值。其他迁移按代码对新旧结构的实际兼容性安排顺序。登录页返回 200 后还要从副本入口登录、读取功能页面并验证关键场景。

下面给出当次发布目录中的文件清单和切换命令示例。执行前已经完成编译、测试和在途计划检查。示例使用 2026-12-10 核验的文件属主和权限，其他批次以现场记录为准。将切换和恢复命令放入同一份发布脚本，切换失败时执行下文的回退流程。

```bash
set -euo pipefail
web=/opt/devops-jdk21-lab/apps/theone-web/WEB-INF
package=com/lvmama/ops/deploy/extra
live="$web/classes/$package"
service=devops-jdk21-lab-theone.service
files=(DeployJarAppWithJDK21.class Jdk21ResourceProperties.class
       'Jdk21ResourceProperties$1.class' jdk21-test-target.sh)

# 在本次的新发布目录执行。已有 previous/ 时保留已有备份并重新核对。
sha256sum -c before.sha256
for file in "${files[@]}"; do
  test -r "compiled/$package/$file"
done
mkdir -m 0700 previous
for file in "${files[@]}"; do
  cp -a "$live/$file" "previous/$file"
done

systemctl stop "$service"
for file in "${files[@]}"; do
  install -o root -g root -m 0644 "compiled/$package/$file" "$live/.$file.next"
  mv -fT "$live/.$file.next" "$live/$file"
done
systemctl start "$service"
```

启动后对照回环服务和副本入口。轮询至服务 active 且回环登录页返回 200，并设置有界超时。切换批次中使用同一组探针检查回退后的服务。

```bash
systemctl show devops-jdk21-lab-theone -p MainPID -p ActiveState
curl --max-time 5 -fsS -o /dev/null -w '%{http_code}\n' \
  http://127.0.0.1:18091/theone-web/login
curl --max-time 5 -fsS -D - -o /dev/null http://10.179.2.152:18090/ \
  | grep -i '^X-DevOps-Instance:'
```

本次仅切换 `devops-jdk21-lab-theone.service`。JDK 21 业务节点在后续平台部署或启停动作实际调用新执行器时取得新启动逻辑。

## 验收和回退

按实际改动逐层收集证据。验证记录应能看出每一步验证的对象。

| 层次 | 验收证据 |
| --- | --- |
| 补丁产物 | 输入 SHA-256、类主版本、方法签名与调用次数、脚本语法、线上文件和本次产物逐个一致。 |
| 平台可用性 | 副本服务 active、回环登录页成功、副本入口标识正确、登录用户能进入对应功能。 |
| 接口和数据 | 指定资源的表单和模板定义正确，改动字段提交后读回一致。重复执行同一输入时差异为零。验证一条适用的旧路径或异常输入。 |
| 启动参数 | 先用隔离测试截取实际生成的 argv，比较每个 token 及其位于 `-jar` 前后的位置。可用目标 Java 的 `-XshowSettings:properties -version` 检查 JVM 对属性的解析。 |
| 业务运行 | 若此次也获授权执行真实业务部署，记录准确的 TheOne 运行号，在目标节点核对新 PID、实际 Java、版本、启动参数和应用健康。涉及上下线流量时，验证相应动作和入口健康。 |

从仓库根目录运行本次相关的 Python 参数页测试。Linux 运行时测试需要 root 所有的隔离夹具，可用 `lenovo` 的 `envscope-local` 容器执行。将脚本和夹具传入临时目录，完成后只清理该目录。 [参数填充测试](../../environment-web/runtime/test_jdk21_fill_params.py) · [现有 JVM 表单测试](../../environment-web/runtime/test_devops_jvm.py) · [三环境安装与 argv 测试](general-release/test_simulation_install.py)

```bash
PYTHONPATH=environment-web/runtime python3 -m unittest discover \
  -s environment-web/runtime -p test_jdk21_fill_params.py
PYTHONPATH=environment-web/runtime python3 -m unittest discover \
  -s environment-web/runtime -p test_devops_jvm.py

COPYFILE_DISABLE=1 tar -cf - -C documents/theone-jdk21/general-release \
  target.sh runtime-template test_simulation_install.py \
  test_product_legacy_handoff.py test_target_stop.py \
  | docker --context lenovo exec -i -u 0 envscope-local bash -c '
      set -e
      work=$(mktemp -d)
      trap '\''rm -rf "$work"'\'' EXIT
      tar -xf - -C "$work"
      cd "$work"
      bash -n target.sh
      python3 -m unittest test_simulation_install test_product_legacy_handoff test_target_stop
  '
```

**服务启动或功能验证失败时**，记录失败的探针和时间。停止受影响的副本服务，以当次 `previous/` 清单为准恢复匹配的类与资源，恢复原属主和权限后启动同一副本服务。对本次新增且没有旧版副本的文件，只按发布清单撤回。前端同时恢复入口和匹配的静态映射。回退后复验服务健康、目标功能和原有路径。

**共享库已经提交时**，文件回退之外还要判断数据库处在哪个阶段。未提交的事务回滚即可。已提交的迁移以变更前导出和实际新记录 ID 为依据，先检查是否有后续写入，再按主键在事务中恢复描述、状态或值。新增定义已有实例值引用时，先核对保留值并恢复原应用版本后是否可用，再决定如何收敛定义，避免丢失其他操作人后续写入的数据。实例值和业务进程也各有回退边界，回滚 TheOne 服务文件不会撤回已经执行的业务发布。

## 实例记录 2026-12-10 JDK 21 参数修复

原改动把 `extraJvmOpts` 接到了 PRODUCT 安装分支，指定页面却属于 SIMULATION。目标脚本把额外 JVM 参数写入 Bash 数组，再按标量展开，只会传出首项。另外，TheOne 对尚未保存的字段返回空实例值 ID，原填充脚本拒绝解析该表单。

```text
Java 命令行 → 填充脚本 → TheOne 实例参数
  → Jdk21ResourceProperties 校验并生成选项
  → DeployJarAppWithJDK21 调用目标脚本
  → target.sh 组装 JVM argv 与应用 argv
  → java … -Dname=value … -jar <平台解析的制品> --name=value …
```

- 三种环境共用模板字段和 Java 选项校验。TEST 与 SIMULATION 经 `THEONE_JDK21_RUNTIME_OPTIONS` 传递非堆选项，采用逐行编码并在脚本内恢复数组，同时纳入配置摘要。PRODUCT 将参数写入该次发布的 `runtime.env` 配置快照。Bash 以数组展开 `EXTRA_JVM_ARGS`，每个元素在 `-jar` 之前成为一个 JVM 参数。
- 本次为仿真资源 `38653` 保存了 `Xmx=384m`、`activeEnv=test`、六项 Nacos 参数、Heap Dump 路径和 `extraJvmOpts`，共 10 个字段。额外字段保存 `LOG_HOME`、`spring.cloud.inetutils.preferred-networks`、`anchor.domainName`、`catalina.base`、`catalina.home` 和 `java.io.tmpdir`。编码、时区和随机源使用运行时固定值。系统属性采用白名单，Java Agent 由目标机受保护的配置管理。
- 副本发布目录为 `/opt/devops-jdk21-lab/releases/jdk21-runtime-parameters.fC3llVOE/`，其中包含 `stage.sh`、`compiled/`、`before.sha256`、`previous/` 和 `parameter-definitions.before.tsv`。发布清单为 `DeployJarAppWithJDK21.class`、`Jdk21ResourceProperties.class`、`Jdk21ResourceProperties$1.class` 和 `jdk21-test-target.sh`。
- 副本重启成功，TEST、SIMULATION 和 PRODUCT 各抽查一个页面，字段名称集合相同，均为 30 个。首次 POST 响应截断，重新 GET 确认 10 项已保存，第二次执行 `--apply` 的待更新项为 0。
- 77 项针对性测试通过。仿真目标机的 `/opt/jdk-21/bin/java` 属性探针确认 JVM 识别九项 `-D`。当次变更验证到平台、配置回读和 JVM 参数，业务进程验收待该资源下次部署。

以后填写同类资源时，使用该环境对应的 `sceneResourceId` 和命令行。TEST 使用 `test`，PRODUCT 使用 `prod`，SIMULATION 可显式选择 `uat` 或 `test`，留空时按既有仿真逻辑选择。脚本读取已有登录态，默认预览。将下例的输入路径和资源 ID 替换为本次明确指定的对象，仅在允许保存时加 `--apply`。

```bash
python3 environment-web/runtime/jdk21_fill_params.py \
  --resource 38653 /path/to/java-command.txt
```

参考资料见 [本次仿真参数页](http://10.179.2.152:18090/theone-web/sceneResourceProp/listConfigValue?sceneResourceId=38653) · [Java 源码与部署配置归档](source_code/README.md) · [JDK 21 构建部署试跑实录](../TheOne-JDK21构建部署试跑实录与改造清单.md)。
