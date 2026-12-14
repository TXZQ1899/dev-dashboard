/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.deploy.extra.Jdk21TestDeployment;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;

static final class Jdk21Product.2
implements TransactionCallback<Long> {
    final /* synthetic */ JdbcTemplate val$db;
    final /* synthetic */ Long val$app;
    final /* synthetic */ Long val$version;
    final /* synthetic */ String val$code;
    final /* synthetic */ Long val$user;
    final /* synthetic */ List val$targets;
    final /* synthetic */ List val$resources;

    Jdk21Product.2(JdbcTemplate jdbcTemplate, Long l, Long l2, String string, Long l3, List list, List list2) {
        this.val$db = jdbcTemplate;
        this.val$app = l;
        this.val$version = l2;
        this.val$code = string;
        this.val$user = l3;
        this.val$targets = list;
        this.val$resources = list2;
    }

    public Long doInTransaction(TransactionStatus transactionStatus) {
        GeneratedKeyHolder generatedKeyHolder = new GeneratedKeyHolder();
        this.val$db.update(new PreparedStatementCreator(){

            public PreparedStatement createPreparedStatement(Connection connection) throws SQLException {
                PreparedStatement preparedStatement = connection.prepareStatement("INSERT INTO ops_jdk21_product_release (app_id,version_id,code_version,user_id) VALUES (?,?,?,?)", 1);
                preparedStatement.setLong(1, val$app);
                preparedStatement.setLong(2, val$version);
                preparedStatement.setString(3, val$code);
                preparedStatement.setLong(4, val$user);
                return preparedStatement;
            }
        }, (KeyHolder)generatedKeyHolder);
        Jdk21TestDeployment.require(generatedKeyHolder.getKey() != null, "\u65e0\u6cd5\u767b\u8bb0\u751f\u4ea7\u53d1\u5e03\u8bf7\u6c42");
        Long l = generatedKeyHolder.getKey().longValue();
        for (int i = 0; i < this.val$targets.size(); ++i) {
            Map map = (Map)this.val$targets.get(i);
            this.val$db.update("INSERT INTO ops_jdk21_product_release_target (release_id,deploy_id,resource_id,port,kong_upstreams) VALUES (?,?,?,?,?)", new Object[]{l, map.get("id"), this.val$resources.get(i), map.get("port"), map.get("kong_upstreams")});
        }
        return l;
    }
}
