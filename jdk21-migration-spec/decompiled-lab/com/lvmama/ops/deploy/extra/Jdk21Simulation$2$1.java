/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import org.springframework.jdbc.core.PreparedStatementCreator;

class Jdk21Simulation.1
implements PreparedStatementCreator {
    Jdk21Simulation.1() {
    }

    public PreparedStatement createPreparedStatement(Connection connection) throws SQLException {
        PreparedStatement preparedStatement = connection.prepareStatement("INSERT INTO ops_app_version (app_id,publish_code,app_version_code,compile_status,create_time,create_by,update_time,update_by,is_valid,is_online,is_simulation) VALUES (?,'simclick',?,'N',NOW(),?,NOW(),?,'Y',NULL,1)", 1);
        preparedStatement.setLong(1, val$appId);
        preparedStatement.setString(2, val$code);
        preparedStatement.setString(3, val$operator);
        preparedStatement.setString(4, val$operator);
        return preparedStatement;
    }
}
