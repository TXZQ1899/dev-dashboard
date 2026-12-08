---
name: salt-minion-ecs
description: 通过 Application Atlas 容器和 JumpServer 核查 Alibaba Cloud Linux 4 x86_64 ECS 的 Salt Minion，安装 Salt 3002.6、验钥接入指定 Master、设置开机启动并从 Master 验证。适用于复用现有 3002.6 Salt 集群接入流程。
---

# 在阿里云 ECS 上接入 Salt Minion 3002.6

从任务中取得目标 ECS 和 Master 的管理 IPv4。ECS 的管理 IP 也作为 Minion ID。每个 IP 必须在 Application Atlas 当前 JumpServer 快照中有唯一记录。以实时登录结果为准，沿用 Atlas 配置的提权方式。配置为 `su` 的资产使用数据卷保存的映射，脚本以远端 UID `0` 确认提权。

这套安装脚本基于 Alibaba Cloud Linux 4 x86_64 和 Salt Master 3002.6 的实际接入流程。该系统采用独立 Python 部署，安装目录为 `/opt/salt-minion`，Master 配置在 `/etc/salt/minion.d/master.conf`，服务由 systemd 管理。遇到其他发行版时，在 JumpServer 会话中先确认其支持的软件包路径。 [阿里云兼容性说明](https://help.aliyun.com/en/alinux/product-overview/features-and-advantages)

## 执行

从 Skill 目录调用 [scripts/run.sh](scripts/run.sh)。示例地址使用文档保留网段，执行时替换为用户指定的地址。可重复传入 `--minion`，脚本逐台执行并报告结果。

```bash
scripts/run.sh check  --master 192.0.2.10 --minion 192.0.2.21 --minion 192.0.2.22
scripts/run.sh apply  --master 192.0.2.10 --minion 192.0.2.21 --minion 192.0.2.22
scripts/run.sh verify --master 192.0.2.10 --minion 192.0.2.21 --minion 192.0.2.22
```

- `check` 读取系统、Salt 版本、服务、Master 公钥及目标 ID 的密钥状态，并从 Minion 检查 TCP `4505` 和 `4506`。未知发行版、现有包管理器安装或残留目录会在报告中标明。
- `apply` 用于已获授权的安装与接入。脚本先检查冲突并校验安装文件的 SHA-256。创建 Minion 的独立 Python 环境后，使用该解释器检查 `Thread.isAlive()`。缺少旧接口时校验 Salt 3002.6 的模块源码，并将两处调用改为 `rt.is_alive()` 后离线安装。安装结果显示实际 Python 版本和补丁状态 `applied` 或 `not_required`。通过本地版本检查和带超时的 `cmd.run_all` 后才配置并启动 Minion。Master 按指纹接收精确 Minion ID，通过 `test.ping`、`test.version` 和带超时的 `cmd.run_all` 后启用开机启动。 [Salt 公钥核验说明](https://docs.saltproject.io/en/latest/ref/configuration/index.html#key-identity)
- `verify` 核对运行版本、身份、已缓存的 Master 公钥、开机启动及三项 Master 测试回包。带超时的命令必须返回预期的 stdout、空 stderr 和退出码 0。

`run.sh` 将脚本以 stdin 交给 `docker --context lenovo exec -i envscope-local`。[atlas_salt.py](scripts/atlas_salt.py) 复用 `application_check.open_terminal()` 和 JumpServer 分段脚本传输。[salt_host.py](scripts/salt_host.py) 包含目标机安装、配置、Master 验钥和双向验证。[artifacts.json](scripts/artifacts.json) 记录便携 Python 3.9.25、Salt 3002.6 源码和 15 个实际使用的依赖 wheel 的来源及发布校验值。

## 重试与结果判定

- 安装使用远端临时 systemd 服务。记录调用输出中的 `invocation`，经同一路径登录后可用 `journalctl --no-pager _SYSTEMD_INVOCATION_ID=<invocation>` 查看该次有限日志。下载失败可重跑 `apply`，仍使用锁定的 SHA-256 及镜像备用地址。
- 已安装且配置匹配时，`apply` 复用现有运行环境和公钥。发现非本流程管理的安装、配置冲突、不同的 Master 指纹或已有同名但不同指纹的密钥时，报告冲突并停在该节点。由操作者确认原归属后再决定如何迁移。
- 以 `verified` 输出为完成凭据，检查版本 `3002.6`、`ping: true`、`timedCommand: true`、`active: active` 和 `enabled: enabled`。单台失败会标明 IP，其他目标继续处理，整体返回非零。
