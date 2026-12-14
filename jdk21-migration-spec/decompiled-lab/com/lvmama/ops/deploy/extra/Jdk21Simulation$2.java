/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.deploy.extra.Jdk21Simulation;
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

static final class Jdk21Simulation.2
implements TransactionCallback<Long> {
    final /* synthetic */ JdbcTemplate val$db;
    final /* synthetic */ Long val$requestId;
    final /* synthetic */ Long val$appId;
    final /* synthetic */ String val$code;
    final /* synthetic */ String val$operator;

    Jdk21Simulation.2(JdbcTemplate jdbcTemplate, Long l, Long l2, String string, String string2) {
        this.val$db = jdbcTemplate;
        this.val$requestId = l;
        this.val$appId = l2;
        this.val$code = string;
        this.val$operator = string2;
    }

    public Long doInTransaction(TransactionStatus transactionStatus) {
        Jdk21Simulation.unique(this.val$db, "SELECT id FROM ops_simulation_release_request WHERE id=? AND app_id=? FOR UPDATE", "\u5f53\u524d\u4eff\u771f\u53d1\u5e03\u8bf7\u6c42\u5df2\u53d8\u66f4", new Object[]{this.val$requestId, this.val$appId});
        List list = this.val$db.queryForList("SELECT r.code_version,r.app_version_id,v.app_id,v.app_version_code FROM ops_simulation_release_version r JOIN ops_app_version v ON v.id=r.app_version_id WHERE r.request_id=?", new Object[]{this.val$requestId});
        if (!list.isEmpty()) {
            Map map = (Map)list.get(0);
            Jdk21TestDeployment.require(this.val$code.equals(map.get("code_version")) && this.val$code.equals(map.get("app_version_code")) && this.val$appId.equals(((Number)map.get("app_id")).longValue()), "\u5df2\u767b\u8bb0\u7684\u4eff\u771f\u7248\u672c\u4fe1\u606f\u4e0d\u4e00\u81f4");
            return ((Number)map.get("app_version_id")).longValue();
        }
        Jdk21TestDeployment.require(this.val$db.queryForList("SELECT id FROM ops_app_version WHERE app_id=? AND app_version_code=?", Long.class, new Object[]{this.val$appId, this.val$code}).isEmpty(), "\u65e7\u7248\u672c\u76ee\u5f55\u7f16\u53f7\u5df2\u88ab\u5176\u5b83\u53d1\u5e03\u5360\u7528");
        GeneratedKeyHolder generatedKeyHolder = new GeneratedKeyHolder();
        this.val$db.update(new PreparedStatementCreator(){

            public PreparedStatement createPreparedStatement(Connection connection) throws SQLException {
                PreparedStatement preparedStatement = connection.prepareStatement("INSERT INTO ops_app_version (app_id,publish_code,app_version_code,compile_status,create_time,create_by,update_time,update_by,is_valid,is_online,is_simulation) VALUES (?,'simclick',?,'N',NOW(),?,NOW(),?,'Y',NULL,1)", 1);
                preparedStatement.setLong(1, val$appId);
                preparedStatement.setString(2, val$code);
                preparedStatement.setString(3, val$operator);
                preparedStatement.setString(4, val$operator);
                return preparedStatement;
            }
        }, (KeyHolder)generatedKeyHolder);
        Jdk21TestDeployment.require(generatedKeyHolder.getKey() != null, "\u65e0\u6cd5\u767b\u8bb0\u4eff\u771f\u5236\u54c1\u7248\u672c");
        Long l = generatedKeyHolder.getKey().longValue();
        this.val$db.update("INSERT INTO ops_simulation_release_version (request_id,app_version_id,code_version) VALUES (?,?,?)", new Object[]{this.val$requestId, l, this.val$code});
        return l;
    }
}
