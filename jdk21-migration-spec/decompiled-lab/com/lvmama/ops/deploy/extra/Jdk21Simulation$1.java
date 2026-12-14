/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.deploy.extra.GeneralJdk21;
import com.lvmama.ops.deploy.extra.Jdk21ResourceProperties;
import com.lvmama.ops.deploy.extra.Jdk21Simulation;
import com.lvmama.ops.deploy.extra.Jdk21TestDeployment;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallbackWithoutResult;

static final class Jdk21Simulation.1
extends TransactionCallbackWithoutResult {
    final /* synthetic */ JdbcTemplate val$db;
    final /* synthetic */ Long val$deployId;
    final /* synthetic */ Long val$appId;
    final /* synthetic */ String val$type;
    final /* synthetic */ String val$jdk;
    final /* synthetic */ String val$vcs;
    final /* synthetic */ String val$repository;
    final /* synthetic */ String val$pom;
    final /* synthetic */ String val$goals;
    final /* synthetic */ Long val$userId;

    Jdk21Simulation.1(JdbcTemplate jdbcTemplate, Long l, Long l2, String string, String string2, String string3, String string4, String string5, String string6, Long l3) {
        this.val$db = jdbcTemplate;
        this.val$deployId = l;
        this.val$appId = l2;
        this.val$type = string;
        this.val$jdk = string2;
        this.val$vcs = string3;
        this.val$repository = string4;
        this.val$pom = string5;
        this.val$goals = string6;
        this.val$userId = l3;
    }

    protected void doInTransactionWithoutResult(TransactionStatus transactionStatus) {
        List list = this.val$db.queryForList("SELECT vm_id,ip FROM ops_app_deploy WHERE id=? AND app_id=? AND app_env='SIMULATION' FOR UPDATE", new Object[]{this.val$deployId, this.val$appId});
        Jdk21TestDeployment.require(list.size() == 1, "\u4eff\u771f\u5b9e\u4f8b\u4e0d\u5b58\u5728");
        Jdk21Simulation.requireIdle(this.val$db, this.val$deployId);
        Map map = Jdk21Simulation.config(this.val$db, this.val$appId, this.val$deployId);
        this.val$db.update("INSERT INTO ops_simulation_instance_config (deploy_id,app_id,app_type,jdk_version,vcs,repository,pom,goals,updated_by) VALUES (?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE app_type=VALUES(app_type),jdk_version=VALUES(jdk_version),vcs=VALUES(vcs),repository=VALUES(repository),pom=VALUES(pom),goals=VALUES(goals),updated_by=VALUES(updated_by)", new Object[]{this.val$deployId, this.val$appId, this.val$type, this.val$jdk, this.val$vcs, this.val$repository, this.val$pom, this.val$goals, this.val$userId});
        if ("app".equals(this.val$type) && "JDK21".equals(this.val$jdk)) {
            String string;
            Map map2 = (Map)list.get(0);
            Number number = (Number)map2.get("vm_id");
            Long l = Jdk21Simulation.requireHost(this.val$db, number == null ? null : Long.valueOf(number.longValue()), (String)map2.get("ip"));
            Long l2 = Jdk21ResourceProperties.scene(this.val$db, Jdk21Simulation.ENV);
            Long l3 = Jdk21Simulation.resource(this.val$db, l2, Jdk21ResourceProperties.type(this.val$db, Jdk21Simulation.TYPE), this.val$deployId, l, this.val$userId);
            OpsAppEntity opsAppEntity = GeneralJdk21.findApp(this.val$appId);
            Jdk21TestDeployment.require(opsAppEntity != null, "\u672a\u627e\u5230\u4eff\u771f\u5b9e\u4f8b\u6240\u5c5e\u5e94\u7528");
            String string2 = string = map == null ? opsAppEntity.getJdkVersion() : Jdk21Simulation.string(map, "jdk_version");
            if (Jdk21ResourceProperties.legacy18(string)) {
                Jdk21ResourceProperties.inherit(this.val$db, l3, l2, this.val$deployId, l, this.val$appId, opsAppEntity.getAppName(), true, this.val$userId);
            }
        }
    }
}
