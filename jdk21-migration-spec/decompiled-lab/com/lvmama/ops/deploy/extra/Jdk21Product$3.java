/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.deploy.extra.Jdk21Product;
import com.lvmama.ops.deploy.extra.Jdk21TestDeployment;
import com.lvmama.ops.utils.SpringUtil;
import com.lvmama.ops.version.service.OpsAppVersionService;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;

static final class Jdk21Product.3
implements TransactionCallback<Void> {
    final /* synthetic */ Map val$release;
    final /* synthetic */ JdbcTemplate val$db;
    final /* synthetic */ Long val$vm;

    Jdk21Product.3(Map map, JdbcTemplate jdbcTemplate, Long l) {
        this.val$release = map;
        this.val$db = jdbcTemplate;
        this.val$vm = l;
    }

    public Void doInTransaction(TransactionStatus transactionStatus) {
        Long l = Jdk21Product.number(this.val$release, "id");
        Long l2 = Jdk21Product.number(this.val$release, "version_id");
        Jdk21TestDeployment.require(this.val$db.queryForObject("SELECT id FROM ops_jdk21_product_release WHERE id=? FOR UPDATE", Long.class, new Object[]{l}) != null, "\u751f\u4ea7\u53d1\u5e03\u8bb0\u5f55\u5df2\u53d8\u66f4");
        Jdk21TestDeployment.require(this.val$db.update("UPDATE ops_app_deploy SET app_version_id=?,app_last_deploy_time=NOW() WHERE id=? AND app_id=? AND vm_id=? AND app_env='PRODUCT'", new Object[]{l2, Jdk21Product.number(this.val$release, "deploy_id"), Jdk21Product.number(this.val$release, "app_id"), this.val$vm}) == 1, "\u751f\u4ea7\u5b9e\u4f8b\u7248\u672c\u8bb0\u5f55\u66f4\u65b0\u5931\u8d25");
        this.val$db.update("UPDATE ops_jdk21_product_release_target SET published_at=COALESCE(published_at,NOW()) WHERE release_id=? AND deploy_id=?", new Object[]{l, Jdk21Product.number(this.val$release, "deploy_id")});
        if ((Integer)this.val$db.queryForObject("SELECT COUNT(*) FROM ops_jdk21_product_release_target WHERE release_id=? AND published_at IS NULL", Integer.class, new Object[]{l}) == 0) {
            ((OpsAppVersionService)SpringUtil.getBean(OpsAppVersionService.class)).changeVersionStatus(l2, "product");
        }
        return null;
    }
}
