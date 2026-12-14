/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.deploy.extra.Jdk21Product;
import com.lvmama.ops.deploy.extra.Jdk21ResourceProperties;
import com.lvmama.ops.deploy.extra.Jdk21TestDeployment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;

static final class Jdk21Product.1
implements TransactionCallback<Long> {
    final /* synthetic */ JdbcTemplate val$db;
    final /* synthetic */ Long val$deploy;
    final /* synthetic */ Long val$app;
    final /* synthetic */ Long val$vm;
    final /* synthetic */ Long val$scene;
    final /* synthetic */ Long val$type;
    final /* synthetic */ Long val$user;

    Jdk21Product.1(JdbcTemplate jdbcTemplate, Long l, Long l2, Long l3, Long l4, Long l5, Long l6) {
        this.val$db = jdbcTemplate;
        this.val$deploy = l;
        this.val$app = l2;
        this.val$vm = l3;
        this.val$scene = l4;
        this.val$type = l5;
        this.val$user = l6;
    }

    public Long doInTransaction(TransactionStatus transactionStatus) {
        Jdk21TestDeployment.require(this.val$db.queryForList("SELECT id FROM ops_app_deploy WHERE id=? AND app_id=? AND vm_id=? AND app_env='PRODUCT' FOR UPDATE", Long.class, new Object[]{this.val$deploy, this.val$app, this.val$vm}).size() == 1, "\u751f\u4ea7\u5b9e\u4f8b\u7ed1\u5b9a\u5df2\u53d8\u5316");
        Long l = Jdk21Product.findResource(this.val$db, this.val$scene, this.val$type, this.val$deploy, this.val$vm);
        if (l == null) {
            l = Jdk21Product.createResource(this.val$scene, this.val$type, this.val$deploy, this.val$vm, this.val$user);
        }
        Jdk21ResourceProperties.inheritProduct(this.val$db, l, this.val$scene, this.val$deploy, this.val$vm, this.val$app, this.val$user);
        return l;
    }
}
