/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSONObject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import org.springframework.jdbc.core.PreparedStatementCreator;

static final class Jdk21Simulation.3
implements PreparedStatementCreator {
    final /* synthetic */ Long val$deployId;
    final /* synthetic */ Long val$appId;
    final /* synthetic */ Long val$resourceId;
    final /* synthetic */ String val$repository;
    final /* synthetic */ String val$pom;
    final /* synthetic */ JSONObject val$source;

    Jdk21Simulation.3(Long l, Long l2, Long l3, String string, String string2, JSONObject jSONObject) {
        this.val$deployId = l;
        this.val$appId = l2;
        this.val$resourceId = l3;
        this.val$repository = string;
        this.val$pom = string2;
        this.val$source = jSONObject;
    }

    public PreparedStatement createPreparedStatement(Connection connection) throws SQLException {
        PreparedStatement preparedStatement = connection.prepareStatement("INSERT INTO ops_simulation_release_request (deploy_id,app_id,resource_id,repository,pom,validated_source) VALUES (?,?,?,?,?,?)", 1);
        preparedStatement.setLong(1, this.val$deployId);
        preparedStatement.setLong(2, this.val$appId);
        preparedStatement.setLong(3, this.val$resourceId);
        preparedStatement.setString(4, this.val$repository);
        preparedStatement.setString(5, this.val$pom);
        preparedStatement.setString(6, this.val$source.toJSONString());
        return preparedStatement;
    }
}
