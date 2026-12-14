package com.lvmama.ops.jdk21;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;

/**
 * JDK21 构建记录：落库到 ops_jdk21_build，替代 lab 的文件式回执。
 */
public class Jdk21BuildRecordService {

    private static final Logger log = LoggerFactory.getLogger(Jdk21BuildRecordService.class);
    private static volatile boolean tableReady = false;

    private void ensureTable() {
        if (tableReady) {
            return;
        }
        synchronized (Jdk21BuildRecordService.class) {
            if (tableReady) {
                return;
            }
            Jdk21Support.jdbc().execute(
                    "CREATE TABLE IF NOT EXISTS ops_jdk21_build ("
                            + "id BIGINT NOT NULL AUTO_INCREMENT,"
                            + "app_id BIGINT NOT NULL,"
                            + "config_id BIGINT NULL,"
                            + "deploy_id BIGINT NULL,"
                            + "app_env VARCHAR(32) NOT NULL,"
                            + "jenkins_job VARCHAR(128) NOT NULL,"
                            + "queue_id VARCHAR(64) NULL,"
                            + "build_number BIGINT NULL,"
                            + "git_url VARCHAR(1000) NULL,"
                            + "git_ref VARCHAR(512) NULL,"
                            + "git_commit CHAR(40) NULL,"
                            + "package_version VARCHAR(32) NULL,"
                            + "artifact_dir VARCHAR(512) NULL,"
                            + "result VARCHAR(32) NOT NULL DEFAULT 'PENDING',"
                            + "message VARCHAR(2000) NULL,"
                            + "create_time DATETIME NOT NULL,"
                            + "update_time DATETIME NULL,"
                            + "PRIMARY KEY (id),"
                            + "KEY idx_jdk21_build_app_env (app_id, app_env, id)"
                            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8");
            tableReady = true;
        }
    }

    public Long create(Long appId, Long configId, Long deployId, String env, String job,
                       String gitUrl, String gitRef, String commit) {
        ensureTable();
        Jdk21Support.jdbc().update(
                "INSERT INTO ops_jdk21_build(app_id,config_id,deploy_id,app_env,jenkins_job,"
                        + "git_url,git_ref,git_commit,result,create_time) VALUES(?,?,?,?,?,?,?,?,'PENDING',NOW())",
                appId, configId, deployId, env, job, gitUrl, gitRef, commit);
        Long id = Jdk21Support.jdbc().queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        log.info("JDK21 构建记录已创建 id=" + id + " appId=" + appId + " env=" + env + " job=" + job);
        return id;
    }

    public void submitted(Long id, String queueId) {
        ensureTable();
        Jdk21Support.jdbc().update(
                "UPDATE ops_jdk21_build SET queue_id=?,update_time=NOW() WHERE id=?", queueId, id);
    }

    public void building(Long id, Long buildNumber) {
        ensureTable();
        Jdk21Support.jdbc().update(
                "UPDATE ops_jdk21_build SET build_number=?,update_time=NOW() WHERE id=?", buildNumber, id);
    }

    public void success(Long id, String packageVersion, String artifactDir) {
        ensureTable();
        Jdk21Support.jdbc().update(
                "UPDATE ops_jdk21_build SET result='SUCCESS',package_version=?,artifact_dir=?,update_time=NOW() WHERE id=?",
                packageVersion, artifactDir, id);
    }

    public void fail(Long id, String message) {
        ensureTable();
        try {
            Jdk21Support.jdbc().update(
                    "UPDATE ops_jdk21_build SET result='FAILURE',message=?,update_time=NOW() WHERE id=?",
                    message == null ? "构建失败" : (message.length() > 1900 ? message.substring(0, 1900) : message), id);
        } catch (DataAccessException e) {
            log.warn("记录 JDK21 构建失败信息异常", e);
        }
    }

    /** 指定应用/环境下最近一次成功构建。 */
    public Map<String, Object> latestSuccess(Long appId, String env) {
        ensureTable();
        java.util.List<Map<String, Object>> rows = Jdk21Support.jdbc().queryForList(
                "SELECT id,app_id,config_id,deploy_id,jenkins_job,build_number,git_ref,git_commit,"
                        + "package_version,artifact_dir,update_time FROM ops_jdk21_build "
                        + "WHERE app_id=? AND app_env=? AND result='SUCCESS' ORDER BY id DESC LIMIT 1",
                appId, env);
        return rows.isEmpty() ? null : rows.get(0);
    }
}
