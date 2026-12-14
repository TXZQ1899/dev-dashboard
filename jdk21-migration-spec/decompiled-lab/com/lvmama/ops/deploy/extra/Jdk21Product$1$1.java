/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import org.springframework.jdbc.core.PreparedStatementCreator;

class Jdk21Product.1
implements PreparedStatementCreator {
    Jdk21Product.1() {
    }

    public PreparedStatement createPreparedStatement(Connection connection) throws SQLException {
        PreparedStatement preparedStatement = connection.prepareStatement("INSERT INTO ops_jdk21_product_release (app_id,version_id,code_version,user_id) VALUES (?,?,?,?)", 1);
        preparedStatement.setLong(1, val$app);
        preparedStatement.setLong(2, val$version);
        preparedStatement.setString(3, val$code);
        preparedStatement.setLong(4, val$user);
        return preparedStatement;
    }
}
