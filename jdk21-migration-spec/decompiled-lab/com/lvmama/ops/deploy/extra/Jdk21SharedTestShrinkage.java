/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.google.common.base.Joiner;
import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.extra.GeneralJdk21;
import com.lvmama.ops.deploy.extra.Jdk21TestDeployment;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.ops.instance.service.OpsAppInstanceConfigService;
import com.lvmama.plugin.dubboflow.entity.DeployStep;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;

public final class Jdk21SharedTestShrinkage {
    private static final String CONFIG_JOIN = "ops_app_deploy d JOIN ops_app_instance_config c ON c.id=d.config_id AND c.app_id=d.app_id LEFT JOIN to_vm v ON v.id=d.vm_id AND v.ip=d.ip AND v.vm_group='TEST' ";
    private static final String DEPLOYMENT = "d.id=? AND d.config_id=? AND d.app_id=? AND d.vm_id=? AND d.scene_resource_id=? AND d.app_env='TEST' AND LOWER(d.deploy_type)='war8' AND LOWER(c.app_type)='app' AND UPPER(TRIM(c.jdk_version)) IN ('JDK21','21')";

    private Jdk21SharedTestShrinkage() {
    }

    public static void validate(OpsAppDeployEntity opsAppDeployEntity) {
        if (Jdk21SharedTestShrinkage.eligible(opsAppDeployEntity)) {
            Jdk21SharedTestShrinkage.sharedConfig(Jdk21TestDeployment.db(), opsAppDeployEntity);
        }
    }

    public static boolean record(OpsAppDeployEntity opsAppDeployEntity) {
        return Jdk21SharedTestShrinkage.eligible(opsAppDeployEntity) && Jdk21SharedTestShrinkage.record(Jdk21TestDeployment.db(), opsAppDeployEntity);
    }

    public static OpsAppInstanceConfig findConfigForCard(OpsAppInstanceConfigService opsAppInstanceConfigService, Serializable serializable) {
        return serializable == null ? null : (OpsAppInstanceConfig)opsAppInstanceConfigService.findOne((Serializable)((Long)serializable));
    }

    static boolean record(JdbcTemplate jdbcTemplate, OpsAppDeployEntity opsAppDeployEntity) {
        Scope scope = Jdk21SharedTestShrinkage.sharedConfig(jdbcTemplate, opsAppDeployEntity);
        if (scope == null) {
            return false;
        }
        int n = opsAppDeployEntity.getStep();
        Integer n2 = opsAppDeployEntity.getBuildSeq();
        if (n2 == null || n2 <= 0 || n != DeployStep.SHRINKAGE.getV() && n != DeployStep.SHRINKAGE_FORCE.getV()) {
            throw new IllegalStateException("\u672a\u53d6\u5f97\u6709\u6548\u7684 TEST \u7f29\u5bb9\u6267\u884c\u8bb0\u5f55");
        }
        int n3 = jdbcTemplate.update("UPDATE ops_app_deploy d JOIN ops_app_instance_config c ON c.id=d.config_id AND c.app_id=d.app_id LEFT JOIN to_vm v ON v.id=d.vm_id AND v.ip=d.ip AND v.vm_group='TEST' SET d.config_id=NULL,d.step=?,d.buid_seq=?,c.ips=?,c.vm_id=? WHERE d.id=? AND d.config_id=? AND d.app_id=? AND d.vm_id=? AND d.scene_resource_id=? AND d.app_env='TEST' AND LOWER(d.deploy_type)='war8' AND LOWER(c.app_type)='app' AND UPPER(TRIM(c.jdk_version)) IN ('JDK21','21') AND v.id IS NOT NULL AND d.step <=> ? AND d.buid_seq <=> ? AND BINARY c.ips <=> BINARY ? AND BINARY c.vm_id <=> BINARY ?", new Object[]{n, n2, scope.remainingIps, scope.remainingVms, opsAppDeployEntity.getId(), opsAppDeployEntity.getConfigId(), opsAppDeployEntity.getAppId(), opsAppDeployEntity.getVmId(), opsAppDeployEntity.getSeceneResourceId(), scope.step, scope.build, scope.ips, scope.vms});
        if (n3 == 0) {
            throw new IllegalStateException("\u6d4b\u8bd5\u914d\u7f6e\u6216\u90e8\u7f72\u72b6\u6001\u5df2\u53d8\u66f4\uff0c\u8bf7\u5237\u65b0\u540e\u6838\u5bf9\u7f29\u5bb9\u72b6\u6001");
        }
        opsAppDeployEntity.setConfigId(null);
        return true;
    }

    private static boolean eligible(OpsAppDeployEntity opsAppDeployEntity) {
        return GeneralJdk21.enabled() && opsAppDeployEntity != null && "TEST".equalsIgnoreCase(opsAppDeployEntity.getAppEnv()) && "war8".equalsIgnoreCase(opsAppDeployEntity.getDeployType()) && opsAppDeployEntity.getConfigId() != null && opsAppDeployEntity.getSeceneResourceId() != null;
    }

    private static Scope sharedConfig(JdbcTemplate jdbcTemplate, OpsAppDeployEntity opsAppDeployEntity) {
        List list = jdbcTemplate.queryForList("SELECT d.ip,d.step,d.buid_seq,c.ips,c.vm_id,v.id AS matched_vm FROM ops_app_deploy d JOIN ops_app_instance_config c ON c.id=d.config_id AND c.app_id=d.app_id LEFT JOIN to_vm v ON v.id=d.vm_id AND v.ip=d.ip AND v.vm_group='TEST' WHERE d.id=? AND d.config_id=? AND d.app_id=? AND d.vm_id=? AND d.scene_resource_id=? AND d.app_env='TEST' AND LOWER(d.deploy_type)='war8' AND LOWER(c.app_type)='app' AND UPPER(TRIM(c.jdk_version)) IN ('JDK21','21')", new Object[]{opsAppDeployEntity.getId(), opsAppDeployEntity.getConfigId(), opsAppDeployEntity.getAppId(), opsAppDeployEntity.getVmId(), opsAppDeployEntity.getSeceneResourceId()});
        if (list.isEmpty()) {
            return null;
        }
        Map map = (Map)list.get(0);
        String string = (String)map.get("ips");
        if (string == null || string.trim().isEmpty()) {
            return null;
        }
        Set<String> set = Jdk21TestDeployment.savedTargets(string);
        set.remove(map.get("ip"));
        if (set.isEmpty()) {
            return null;
        }
        if (map.get("matched_vm") == null) {
            throw new IllegalArgumentException("\u65e0\u6cd5\u6838\u5bf9\u5f85\u7f29\u5bb9\u4e3b\u673a\u7684 TEST \u865a\u62df\u673a\u7ed1\u5b9a");
        }
        String string2 = (String)map.get("vm_id");
        return new Scope(map.get("step"), map.get("buid_seq"), string, string2, Jdk21SharedTestShrinkage.join(set), Jdk21SharedTestShrinkage.remainingVmIds(string2, opsAppDeployEntity.getVmId()));
    }

    private static String remainingVmIds(String string, Long l) {
        String[] stringArray;
        if (string == null || string.trim().isEmpty()) {
            return string;
        }
        ArrayList<String> arrayList = new ArrayList<String>();
        for (String string2 : stringArray = string.split(",")) {
            String string3 = string2.trim();
            if (!string3.matches("[1-9][0-9]{0,17}")) {
                throw new IllegalArgumentException("\u6d4b\u8bd5\u5b9e\u4f8b\u4fdd\u5b58\u7684\u865a\u62df\u673a\u7f16\u53f7\u65e0\u6548");
            }
            if (string3.equals(l.toString())) continue;
            arrayList.add(string3);
        }
        if (arrayList.size() == stringArray.length) {
            return string;
        }
        return arrayList.isEmpty() ? "" : Jdk21SharedTestShrinkage.join(arrayList) + (string.endsWith(",") ? "," : "");
    }

    private static String join(Iterable<String> iterable) {
        return Joiner.on((char)',').join(iterable);
    }

    private static final class Scope {
        final Object step;
        final Object build;
        final String ips;
        final String vms;
        final String remainingIps;
        final String remainingVms;

        Scope(Object object, Object object2, String string, String string2, String string3, String string4) {
            this.step = object;
            this.build = object2;
            this.ips = string;
            this.vms = string2;
            this.remainingIps = string3;
            this.remainingVms = string4;
        }
    }
}
