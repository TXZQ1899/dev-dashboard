package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class TestJdk21TestCardLifecycle {
    private static final long CONFIG = 80L;
    private static final String RETAINED = "192.0.2.10";
    private static final String OTHER = "192.0.2.11";

    public static void main(String[] args) {
        Cards db = new Cards();
        Jdk21TestDeployment.retainRemoved(db, CONFIG, 400L, RETAINED + "," + OTHER + ",192.0.2.12", "");
        Set<String> configured = Jdk21TestDeployment.configuredTargets(null);
        JSONArray rows = list(db);
        check(rows.size() == 2, "Removing the last configured IP must preserve both cards");
        JSONObject card = rows.getJSONObject(0).getJSONObject("jdk21");
        check(card.getBooleanValue("removedFromConfig") && card.getLongValue("buildId") == 9,
                "The removed target keeps its original build and state");
        check(Jdk21TestDeployment.detachedStop(db, CONFIG, configured, RETAINED, Jdk21TestDeployment.STOP_TYPE),
                "Stop must accept the detached IP");
        check(!Jdk21TestDeployment.detachedStop(db, CONFIG, configured, OTHER, Jdk21TestDeployment.PLAN_TYPE),
                "Deploy must not accept a detached IP");
        check(!Jdk21TestDeployment.detachedStop(db, CONFIG, configured, "192.0.2.99", Jdk21TestDeployment.STOP_TYPE),
                "Stop must reject an unbound IP");
        rejectDelete(db);
        check(list(db).size() == 2, "A failed deletion must retain both cards");

        db.run.put("object_type", Jdk21TestDeployment.STOP_TYPE);
        db.rejectUpdate = true;
        rejectDelete(db);
        check(list(db).size() == 2, "A conflicting update must retain the card");
        db.rejectUpdate = false;
        Jdk21TestDeployment.deleteDetached(db, CONFIG, RETAINED);
        rows = list(db);
        check(rows.size() == 1 && OTHER.equals(rows.getJSONObject(0).getString("ip")),
                "A successful deletion removes only the selected card");
        check(!Jdk21TestDeployment.detachedStop(db, CONFIG, configured, RETAINED, Jdk21TestDeployment.STOP_TYPE),
                "A deleted card must no longer accept stop requests");
        System.out.println("TEST card retention, targeted stop, failed deletion, and successful per-card deletion passed");
    }

    private static JSONArray list(Cards db) {
        JSONArray rows = new JSONArray();
        Map<String,Object> config = new HashMap<String,Object>();
        config.put("id", CONFIG);
        config.put("ips", "");
        OpsAppEntity app = new OpsAppEntity();
        app.setAppName("test-app");
        Jdk21EnvironmentStatus.mergeConfiguredTargets(db, app, rows, Collections.singletonList(config));
        return rows;
    }

    private static void rejectDelete(Cards db) {
        try {
            Jdk21TestDeployment.deleteDetached(db, CONFIG, RETAINED);
            throw new AssertionError("Expected deletion to fail");
        } catch (IllegalArgumentException expected) {
            // The database update must not remove the card on failure.
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static final class Cards extends JdbcTemplate {
        final List<String> ips = new ArrayList<String>();
        final Map<String,Object> run = new HashMap<String,Object>();
        boolean rejectUpdate;

        Cards() {
            run.put("plan_id", 8L);
            run.put("build_id", 9L);
            run.put("resource_id", 10L);
            run.put("object_type", Jdk21TestDeployment.PLAN_TYPE);
            run.put("status", "SUCCESS");
            run.put("description", "10|24");
        }

        @Override
        public List<Map<String,Object>> queryForList(String sql, Object... params) {
            if (sql.contains("AS build_id") && RETAINED.equals(params[0])) return Collections.singletonList(run);
            return Collections.emptyList();
        }

        @Override
        public <T> List<T> queryForList(String sql, Class<T> type, Object... params) {
            if (sql.contains("SELECT ip FROM ops_app_deploy")) {
                return Collections.singletonList(type.cast("192.0.2.12"));
            }
            if (!sql.contains("ops_jdk21_test_detached_card")) return Collections.emptyList();
            List<T> rows = new ArrayList<T>();
            for (String ip : ips) rows.add(type.cast(ip));
            return rows;
        }

        @Override
        public int update(String sql, Object... params) {
            check(Long.valueOf(CONFIG).equals(params[0]), "Update exact config and IP");
            if (sql.startsWith("INSERT INTO ops_jdk21_test_detached_card")) {
                String ip = (String) params[1];
                if (!ips.contains(ip)) ips.add(ip);
                return 1;
            }
            check(sql.contains("SET card.deleted=1"), "Only delete the selected card");
            return !rejectUpdate && ips.remove(params[1]) ? 1 : 0;
        }
    }
}
