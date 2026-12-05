package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.ops.instance.service.OpsAppInstanceConfigService;
import com.lvmama.plugin.dubboflow.entity.DeployStep;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class Jdk21SharedTestShrinkage {
    private static final String CONFIG_JOIN = "ops_app_deploy d JOIN ops_app_instance_config c "
            + "ON c.id=d.config_id AND c.app_id=d.app_id "
            + "LEFT JOIN to_vm v ON v.id=d.vm_id AND v.ip=d.ip AND v.vm_group='TEST' ";
    private static final String DEPLOYMENT = "d.id=? AND d.config_id=? AND d.app_id=? AND d.vm_id=? "
            + "AND d.scene_resource_id=? AND d.app_env='TEST' AND LOWER(d.deploy_type)='war8' "
            + "AND LOWER(c.app_type)='app' AND UPPER(TRIM(c.jdk_version)) IN ('JDK21','21')";

    private Jdk21SharedTestShrinkage() {}

    public static void validate(OpsAppDeployEntity deploy) {
        if (eligible(deploy)) sharedConfig(Jdk21TestDeployment.db(), deploy);
    }

    public static boolean record(OpsAppDeployEntity deploy) {
        return eligible(deploy) && record(Jdk21TestDeployment.db(), deploy);
    }

    public static OpsAppInstanceConfig findConfigForCard(OpsAppInstanceConfigService configs, Serializable id) {
        return id == null ? null : configs.findOne((Long) id);
    }

    static boolean record(JdbcTemplate db, OpsAppDeployEntity deploy) {
        Scope scope = sharedConfig(db, deploy);
        if (scope == null) return false;
        int step = deploy.getStep();
        Integer build = deploy.getBuildSeq();
        if (build == null || build <= 0
                || (step != DeployStep.SHRINKAGE.getV() && step != DeployStep.SHRINKAGE_FORCE.getV())) {
            throw new IllegalStateException("未取得有效的 TEST 缩容执行记录");
        }

        // The native worker may run on another TheOne instance. Make ownership and the pending step visible together.
        int changed = db.update("UPDATE " + CONFIG_JOIN + "SET d.config_id=NULL,d.step=?,d.buid_seq=?,c.ips=?,c.vm_id=? "
                        + "WHERE " + DEPLOYMENT + " AND v.id IS NOT NULL AND d.step <=> ? AND d.buid_seq <=> ? "
                        + "AND BINARY c.ips <=> BINARY ? AND BINARY c.vm_id <=> BINARY ?",
                step, build, scope.remainingIps, scope.remainingVms, deploy.getId(), deploy.getConfigId(),
                deploy.getAppId(), deploy.getVmId(), deploy.getSeceneResourceId(), scope.step, scope.build,
                scope.ips, scope.vms);
        if (changed == 0) throw new IllegalStateException("测试配置或部署状态已变更，请刷新后核对缩容状态");
        deploy.setConfigId(null);
        return true;
    }

    private static boolean eligible(OpsAppDeployEntity deploy) {
        return GeneralJdk21.enabled() && deploy != null && "TEST".equalsIgnoreCase(deploy.getAppEnv())
                && "war8".equalsIgnoreCase(deploy.getDeployType()) && deploy.getConfigId() != null
                && deploy.getSeceneResourceId() != null;
    }

    private static Scope sharedConfig(JdbcTemplate db, OpsAppDeployEntity deploy) {
        List<Map<String,Object>> rows = db.queryForList("SELECT d.ip,d.step,d.buid_seq,c.ips,c.vm_id,v.id AS matched_vm FROM "
                        + CONFIG_JOIN + "WHERE " + DEPLOYMENT,
                deploy.getId(), deploy.getConfigId(), deploy.getAppId(), deploy.getVmId(), deploy.getSeceneResourceId());
        if (rows.isEmpty()) return null;
        Map<String,Object> row = rows.get(0);
        String ips = (String) row.get("ips");
        if (ips == null || ips.trim().isEmpty()) return null;
        Set<String> remaining = Jdk21TestDeployment.savedTargets(ips);
        remaining.remove(row.get("ip"));
        if (remaining.isEmpty()) return null;
        if (row.get("matched_vm") == null) throw new IllegalArgumentException("无法核对待缩容主机的 TEST 虚拟机绑定");
        String vms = (String) row.get("vm_id");
        return new Scope(row.get("step"), row.get("buid_seq"), ips, vms, join(remaining),
                remainingVmIds(vms, deploy.getVmId()));
    }

    private static String remainingVmIds(String saved, Long removed) {
        if (saved == null || saved.trim().isEmpty()) return saved;
        List<String> remaining = new ArrayList<String>();
        String[] ids = saved.split(",");
        for (String id : ids) {
            String vm = id.trim();
            if (!vm.matches("[1-9][0-9]{0,17}")) throw new IllegalArgumentException("测试实例保存的虚拟机编号无效");
            if (!vm.equals(removed.toString())) remaining.add(vm);
        }
        if (remaining.size() == ids.length) return saved;
        return remaining.isEmpty() ? "" : join(remaining) + (saved.endsWith(",") ? "," : "");
    }

    private static String join(Iterable<String> values) {
        return com.google.common.base.Joiner.on(',').join(values);
    }

    private static final class Scope {
        final Object step, build;
        final String ips, vms, remainingIps, remainingVms;

        Scope(Object step, Object build, String ips, String vms, String remainingIps, String remainingVms) {
            this.step = step;
            this.build = build;
            this.ips = ips;
            this.vms = vms;
            this.remainingIps = remainingIps;
            this.remainingVms = remainingVms;
        }
    }
}
