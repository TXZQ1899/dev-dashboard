/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.deploy.extra.GeneralJdk21;
import com.lvmama.ops.deploy.extra.Jdk21Product;
import com.lvmama.ops.deploy.extra.Jdk21ResourceProperties;
import com.lvmama.ops.deploy.extra.Jdk21Simulation;
import com.lvmama.ops.deploy.extra.Jdk21TestDeployment;
import com.lvmama.ops.deploy.extra.Jdk21TestKong;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.ops.utils.SpringUtil;
import com.lvmama.theone.build.entity.ToVm;
import com.lvmama.theone.build.extra.SaltExecScriptExecutor;
import com.lvmama.theone.build.service.log.SceneResourceActionLogFileAppender;
import com.lvmama.theone.build.vo.ScriptResult;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileAttribute;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.bind.DatatypeConverter;
import org.springframework.jdbc.core.JdbcTemplate;

public final class DeployJarAppWithJDK21 {
    static final String TEST_JOB = "JDK_21_Jar_TEST";
    static final String SIMULATION_JOB = "JDK_21_Jar_SIMULATION";
    private static final Path ROOT = Paths.get("/opt/devops-jdk21-lab", new String[0]);
    private static final Path STATE = ROOT.resolve("phase-three-state");
    private static final Path LOGS = ROOT.resolve("phase-four/build-logs");
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String SIMULATION_PUBLISHER = "/usr/local/libexec/theone-jdk21/publish-simulation-artifact.py";
    private static final String PRODUCT_PUBLISHER = "/usr/local/libexec/theone-jdk21/promote-product-artifact.py";
    private static final String SIMULATION_TAGGER = "/etc/jenkins/theone-jdk21-simulation-tag.py";

    private DeployJarAppWithJDK21() {
    }

    public static ScriptResult executeTest(Map<String, String> map, ToVm toVm, SceneResourceActionLogFileAppender sceneResourceActionLogFileAppender) {
        return DeployJarAppWithJDK21.execute(map, toVm, sceneResourceActionLogFileAppender, "TEST");
    }

    public static ScriptResult executeSimulation(Map<String, String> map, ToVm toVm, SceneResourceActionLogFileAppender sceneResourceActionLogFileAppender) {
        return DeployJarAppWithJDK21.execute(map, toVm, sceneResourceActionLogFileAppender, "SIMULATION");
    }

    public static ScriptResult executeProduct(Map<String, String> map, ToVm toVm, SceneResourceActionLogFileAppender sceneResourceActionLogFileAppender) {
        return DeployJarAppWithJDK21.execute(map, toVm, sceneResourceActionLogFileAppender, "PRODUCT");
    }

    private static ScriptResult execute(Map<String, String> map, ToVm toVm, SceneResourceActionLogFileAppender sceneResourceActionLogFileAppender, String string) {
        ScriptResult scriptResult = new ScriptResult();
        scriptResult.setExitStatus(1);
        try {
            String string2;
            switch (string) {
                case "PRODUCT": {
                    string2 = DeployJarAppWithJDK21.deployProduct(map, toVm, sceneResourceActionLogFileAppender);
                    break;
                }
                case "SIMULATION": {
                    string2 = DeployJarAppWithJDK21.deploySimulation(map, toVm, sceneResourceActionLogFileAppender);
                    break;
                }
                default: {
                    string2 = DeployJarAppWithJDK21.deploy(map, toVm, sceneResourceActionLogFileAppender);
                }
            }
            scriptResult.setExitStatus(0);
            scriptResult.setResultMsg(string2);
            sceneResourceActionLogFileAppender.appendStrongFont(string2);
        }
        catch (InterruptedException interruptedException) {
            Thread.currentThread().interrupt();
            scriptResult.setErrorMsg("JDK 21 \u53d1\u5e03\u7b49\u5f85\u88ab\u4e2d\u65ad\uff0c\u8bf7\u6838\u5bf9\u76ee\u6807\u673a\u8fd0\u884c\u72b6\u6001");
        }
        catch (IllegalArgumentException illegalArgumentException) {
            scriptResult.setErrorMsg(illegalArgumentException.getMessage());
        }
        catch (Exception exception) {
            scriptResult.setErrorMsg("JDK 21 \u53d1\u5e03\u5931\u8d25\uff1a" + exception.getClass().getSimpleName());
        }
        return scriptResult;
    }

    private static String deployProduct(Map<String, String> map, ToVm toVm, SceneResourceActionLogFileAppender sceneResourceActionLogFileAppender) throws IOException, InterruptedException {
        Jdk21TestDeployment.require(GeneralJdk21.enabled() && toVm != null, "\u65e0\u6cd5\u786e\u8ba4 JDK 21 \u751f\u4ea7\u76ee\u6807");
        long l = sceneResourceActionLogFileAppender.getActionTypeId();
        long l2 = DeployJarAppWithJDK21.number(map.get("_buildId"), "\u65e0\u6548\u7684 TheOne \u6267\u884c\u7f16\u53f7");
        long l3 = DeployJarAppWithJDK21.number(map.get("_sceneResourceId"), "\u65e0\u6548\u7684 TheOne \u53d1\u5e03\u8d44\u6e90");
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        Map<String, Object> map2 = Jdk21Product.action(jdbcTemplate, l2, l3, (Long)toVm.getId(), l);
        Long l4 = Jdk21Product.number(map2, "app_id");
        Long l5 = Jdk21Product.number(map2, "id");
        String string = Jdk21Simulation.string(map2, "code_version");
        OpsAppEntity opsAppEntity = GeneralJdk21.findApp(l4);
        String string2 = opsAppEntity == null ? null : opsAppEntity.getAppName();
        Jdk21TestDeployment.require(string2 != null && string2.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,79}") && Jdk21Product.validCode(string, l4), "\u751f\u4ea7\u5e94\u7528\u6216\u5236\u54c1\u7f16\u53f7\u65e0\u6548");
        SaltExecScriptExecutor saltExecScriptExecutor = (SaltExecScriptExecutor)SpringUtil.getBean(SaltExecScriptExecutor.class);
        String string3 = Jdk21Simulation.string(map2, "plan_type");
        boolean bl = !"jdk21_prod_deploy".equals(string3);
        String string4 = "/bin/echo " + DeployJarAppWithJDK21.quote(DeployJarAppWithJDK21.targetScript()) + " | base64 -d | THEONE_DEPLOY_ENV=PRODUCT " + "THEONE_JDK21_PRODUCT_DEPLOY_ID=" + Jdk21Product.number(map2, "deploy_id") + (bl ? " THEONE_JDK21_PRODUCT_LIFECYCLE=1" : "") + " /bin/bash -s -- ";
        String string5 = DeployJarAppWithJDK21.quote(string2) + " " + l2;
        Long l6 = Jdk21Product.number(map2, "port");
        String string6 = Jdk21Simulation.string(map2, "sha256");
        if (bl) {
            return DeployJarAppWithJDK21.productLifecycle(string3, l, map2, saltExecScriptExecutor, string4, string5, l2, l3, map, toVm, sceneResourceActionLogFileAppender, opsAppEntity);
        }
        switch ((int)l) {
            case 20: {
                List list = jdbcTemplate.queryForList("SELECT DISTINCT sha256 FROM ops_jdk21_product_release WHERE app_id=? AND version_id=? AND sha256 IS NOT NULL", String.class, new Object[]{l4, map2.get("version_id")});
                Jdk21TestDeployment.require(list.size() <= 1 && (list.isEmpty() || ((String)list.get(0)).matches("[a-f0-9]{64}")), "\u8fd9\u4e2a\u751f\u4ea7\u7248\u672c\u7684\u5df2\u767b\u8bb0 SHA-256 \u4e0d\u4e00\u81f4");
                String string7 = list.isEmpty() ? "" : " " + DeployJarAppWithJDK21.quote((String)list.get(0));
                String string8 = DeployJarAppWithJDK21.background(saltExecScriptExecutor, "", "/usr/bin/python3 /usr/local/libexec/theone-jdk21/promote-product-artifact.py promote-product " + l4 + " " + DeployJarAppWithJDK21.quote(string2) + " " + DeployJarAppWithJDK21.quote(string) + string7 + " && echo JDK21_TARGET_SUCCESS", l2, l3, "product-package", map, Jdk21Simulation.artifactRepository(jdbcTemplate), sceneResourceActionLogFileAppender);
                Matcher matcher = Pattern.compile("(?m)^JDK21_PRODUCT_ARTIFACT ([a-f0-9]{64})$").matcher(string8);
                Jdk21TestDeployment.require(matcher.find(), "\u5236\u54c1\u670d\u52a1\u5668\u672a\u786e\u8ba4\u751f\u4ea7\u5f52\u6863");
                String string9 = matcher.group(1);
                jdbcTemplate.update("UPDATE ops_jdk21_product_release SET sha256=? WHERE id=? AND sha256 IS NULL", new Object[]{string9, l5});
                Jdk21TestDeployment.require(string9.equals(jdbcTemplate.queryForObject("SELECT sha256 FROM ops_jdk21_product_release WHERE id=?", String.class, new Object[]{l5})), "\u751f\u4ea7\u5f52\u6863 SHA-256 \u4e0e\u672c\u6b21\u53d1\u5e03\u4e0d\u4e00\u81f4");
                return "\u751f\u4ea7\u5f52\u6863\u5df2\u6821\u9a8c\uff0c\u53ef\u590d\u7528\u5236\u54c1 " + string;
            }
            case 1: {
                return DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string4, DeployJarAppWithJDK21.productInstallArguments(string5, l6, opsAppEntity.getWebName(), Jdk21ResourceProperties.productRuntime(jdbcTemplate, l3)), map, toVm, sceneResourceActionLogFileAppender);
            }
            case 18: {
                Jdk21TestDeployment.require(string6.matches("[a-f0-9]{64}"), "\u751f\u4ea7\u5236\u54c1\u5c1a\u672a\u5b8c\u6210\u5f52\u6863\u6821\u9a8c");
                DeployJarAppWithJDK21.background(saltExecScriptExecutor, string4, "product-sync " + string5 + " " + l4 + " " + Jdk21Product.number(map2, "version_id") + " " + DeployJarAppWithJDK21.quote(string) + " " + DeployJarAppWithJDK21.quote(string6) + " " + l6, l2, l3, "product-sync", map, toVm, sceneResourceActionLogFileAppender);
                DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string4, "pre-cutover " + string5, map, toVm, sceneResourceActionLogFileAppender);
                return DeployJarAppWithJDK21.productKong(map2, toVm, opsAppEntity, "check", true) + "\uff0c\u751f\u4ea7\u5236\u54c1\u548c prod \u542f\u52a8\u914d\u7f6e\u5df2\u5c31\u7eea";
            }
            case 25: {
                DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string4, "pre-cutover " + string5, map, toVm, sceneResourceActionLogFileAppender);
                return DeployJarAppWithJDK21.productKong(map2, toVm, opsAppEntity, "pull-out", true);
            }
            case 4: {
                return DeployJarAppWithJDK21.background(saltExecScriptExecutor, string4, "stop " + string5, l2, l3, "stop", map, toVm, sceneResourceActionLogFileAppender);
            }
            case 3: {
                try {
                    return DeployJarAppWithJDK21.background(saltExecScriptExecutor, string4, "start " + string5, l2, l3, "start", map, toVm, sceneResourceActionLogFileAppender);
                }
                catch (IllegalArgumentException illegalArgumentException) {
                    try {
                        Jdk21TestDeployment.require(DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string4, "product-rollback-verified " + string5, map, toVm, sceneResourceActionLogFileAppender).contains("JDK21_TARGET_VERIFIED"), "\u56de\u6eda\u7248\u672c\u5065\u5eb7\u68c0\u67e5\u672a\u901a\u8fc7");
                        sceneResourceActionLogFileAppender.appendStrongFont(DeployJarAppWithJDK21.productKong(map2, toVm, opsAppEntity, "push-in", false) + "\uff0c\u5df2\u6062\u590d\u539f JDK 21 \u751f\u4ea7\u7248\u672c\u3002\u8bf7\u91cd\u65b0\u63d0\u4ea4\u53d1\u5e03");
                    }
                    catch (RuntimeException runtimeException) {
                        throw new IllegalArgumentException(illegalArgumentException.getMessage() + "\u3002\u672a\u786e\u8ba4\u65e7\u7248\u672c\u6062\u590d\uff0c\u8bf7\u68c0\u67e5\u8282\u70b9\u72b6\u6001", illegalArgumentException);
                    }
                    throw illegalArgumentException;
                }
            }
            case 6: {
                return DeployJarAppWithJDK21.verifyProduct(saltExecScriptExecutor, string4, string5, map, toVm, sceneResourceActionLogFileAppender);
            }
            case 24: {
                DeployJarAppWithJDK21.verifyProduct(saltExecScriptExecutor, string4, string5, map, toVm, sceneResourceActionLogFileAppender);
                String string10 = DeployJarAppWithJDK21.productKong(map2, toVm, opsAppEntity, "push-in", true);
                Jdk21TestDeployment.require(DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string4, "finish " + string5, map, toVm, sceneResourceActionLogFileAppender).contains("JDK21_TARGET_VERIFIED"), "\u751f\u4ea7\u53d1\u5e03\u5b8c\u6210\u524d\u7684\u5065\u5eb7\u68c0\u67e5\u672a\u901a\u8fc7");
                Jdk21Product.published(jdbcTemplate, map2, (Long)toVm.getId());
                return string10 + "\uff1bJDK 21 / prod " + string + " \u53d1\u5e03\u5b8c\u6210";
            }
        }
        throw new IllegalArgumentException("\u65e0\u6548\u7684 JDK 21 \u751f\u4ea7\u52a8\u4f5c");
    }

    static String productInstallArguments(String string, Long l, String string2, List<String> list) {
        StringBuilder stringBuilder = new StringBuilder("install ").append(string).append(' ').append(l).append(' ').append(DeployJarAppWithJDK21.quote(DeployJarAppWithJDK21.productContext(string2)));
        for (String string3 : list) {
            stringBuilder.append(' ').append(DeployJarAppWithJDK21.quote(string3));
        }
        return stringBuilder.toString();
    }

    private static String productContext(String string) {
        String string2 = GeneralJdk21.value(string, "").trim().replaceFirst("/$", "");
        Jdk21TestDeployment.require(string2.matches("(?:/[A-Za-z0-9_.-]+)*"), "\u751f\u4ea7\u5e94\u7528\u7684\u8bbf\u95ee\u8def\u5f84\u65e0\u6548");
        return string2;
    }

    private static String productLifecycle(String string, long l, Map<String, Object> map, SaltExecScriptExecutor saltExecScriptExecutor, String string2, String string3, long l2, long l3, Map<String, String> map2, ToVm toVm, SceneResourceActionLogFileAppender sceneResourceActionLogFileAppender, OpsAppEntity opsAppEntity) throws InterruptedException {
        boolean bl = "jdk21_prod_restart".equals(string);
        Jdk21TestDeployment.require(bl || "jdk21_prod_stop".equals(string), "\u65e0\u6548\u7684\u751f\u4ea7\u542f\u505c\u8ba1\u5212");
        String string4 = Jdk21Simulation.string(map, "sha256");
        Jdk21TestDeployment.require(string4.matches("[a-f0-9]{64}"), "\u751f\u4ea7\u7248\u672c\u7f3a\u5c11\u5df2\u767b\u8bb0\u7684\u5236\u54c1\u6821\u9a8c\u548c");
        DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string2, "product-lifecycle-preflight " + string3 + " " + Jdk21Product.number(map, "version_id") + " " + string4 + " " + Jdk21Product.number(map, "port") + (bl ? " restart" : " stop"), map2, toVm, sceneResourceActionLogFileAppender);
        switch ((int)l) {
            case 25: {
                return DeployJarAppWithJDK21.productKong(map, toVm, opsAppEntity, "pull-out", false);
            }
            case 4: {
                return DeployJarAppWithJDK21.background(saltExecScriptExecutor, string2, (bl ? "restart-stop " : "stop-current ") + string3, l2, l3, "stop", map2, toVm, sceneResourceActionLogFileAppender);
            }
            case 3: {
                Jdk21TestDeployment.require(bl, "\u5f53\u524d\u8ba1\u5212\u4e0d\u80fd\u542f\u52a8\u751f\u4ea7\u5b9e\u4f8b");
                return DeployJarAppWithJDK21.background(saltExecScriptExecutor, string2, "restart-start " + string3, l2, l3, "start", map2, toVm, sceneResourceActionLogFileAppender);
            }
            case 24: {
                Jdk21TestDeployment.require(bl, "\u5f53\u524d\u8ba1\u5212\u4e0d\u80fd\u6302\u56de\u751f\u4ea7\u6d41\u91cf");
                Jdk21TestDeployment.require(DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string2, "restart-verify " + string3, map2, toVm, sceneResourceActionLogFileAppender).contains("JDK21_TARGET_VERIFIED"), "\u751f\u4ea7\u5b9e\u4f8b\u91cd\u542f\u540e\u7684\u5065\u5eb7\u68c0\u67e5\u672a\u901a\u8fc7");
                String string5 = DeployJarAppWithJDK21.productKong(map, toVm, opsAppEntity, "push-in", false);
                Jdk21TestDeployment.require(DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string2, "restart-finish " + string3, map2, toVm, sceneResourceActionLogFileAppender).contains("JDK21_TARGET_VERIFIED"), "\u751f\u4ea7\u5b9e\u4f8b\u91cd\u542f\u5b8c\u6210\u524d\u7684\u5065\u5eb7\u68c0\u67e5\u672a\u901a\u8fc7");
                return string5 + "\uff1b\u5f53\u524d JDK 21 \u7248\u672c\u5df2\u91cd\u542f";
            }
        }
        throw new IllegalArgumentException("\u65e0\u6548\u7684 JDK 21 \u751f\u4ea7\u542f\u505c\u52a8\u4f5c");
    }

    private static String verifyProduct(SaltExecScriptExecutor saltExecScriptExecutor, String string, String string2, Map<String, String> map, ToVm toVm, SceneResourceActionLogFileAppender sceneResourceActionLogFileAppender) {
        Jdk21TestDeployment.require(DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string, "verify-release " + string2, map, toVm, sceneResourceActionLogFileAppender).contains("JDK21_TARGET_VERIFIED"), "\u751f\u4ea7\u5b9e\u4f8b\u7684 JDK\u3001\u5236\u54c1\u6216\u5065\u5eb7\u68c0\u67e5\u672a\u901a\u8fc7");
        return "\u751f\u4ea7\u5b9e\u4f8b JDK 21\u3001\u5236\u54c1\u548c\u5065\u5eb7\u68c0\u67e5\u5747\u5df2\u901a\u8fc7";
    }

    private static String productKong(Map<String, Object> map, ToVm toVm, OpsAppEntity opsAppEntity, String string, boolean bl) {
        String string2 = Jdk21Simulation.string(map, "kong_upstreams");
        if ("NONE".equals(string2)) {
            return "\u751f\u4ea7\u5b9e\u4f8b\u5df2\u914d\u7f6e\u4e3a\u8df3\u8fc7 Kong";
        }
        Jdk21TestKong jdk21TestKong = Jdk21TestKong.production();
        int n = Jdk21Product.number(map, "port").intValue();
        if (string2.startsWith("CREATE:")) {
            String string3 = DeployJarAppWithJDK21.productContext(opsAppEntity.getWebName());
            return jdk21TestKong.updateManagedProduction(opsAppEntity.getAppName(), string3.isEmpty() ? "/" : string3, Jdk21Product.kongRoutePath(string2), toVm.getIp(), n, string, bl);
        }
        return jdk21TestKong.updateProduction(Jdk21Product.upstreams(string2), toVm.getIp(), n, string);
    }

    private static String deploy(Map<String, String> map, ToVm toVm, SceneResourceActionLogFileAppender sceneResourceActionLogFileAppender) throws IOException, InterruptedException {
        Jdk21TestDeployment.require(GeneralJdk21.enabled() && toVm != null, "\u65e0\u6cd5\u786e\u8ba4 JDK 21 \u53d1\u5e03\u76ee\u6807");
        long l = sceneResourceActionLogFileAppender.getActionTypeId();
        long l2 = DeployJarAppWithJDK21.number(map.get("_buildId"), "\u65e0\u6548\u7684 TheOne \u6267\u884c\u7f16\u53f7");
        long l3 = DeployJarAppWithJDK21.number(map.get("_sceneResourceId"), "\u65e0\u6548\u7684 TheOne \u53d1\u5e03\u8d44\u6e90");
        Jdk21TestDeployment.require("TEST".equalsIgnoreCase(toVm.getGroup()), "JDK 21 TEST \u53d1\u5e03\u76ee\u6807\u4e0d\u5c5e\u4e8e TEST");
        List list = Jdk21TestDeployment.db().queryForList("SELECT p.object_id AS config_id,p.object_type AS plan_type,b.creator_id AS user_id,b.description AS steps FROM to_build b JOIN to_plan p ON p.id=b.plan_id AND p.scene_id=b.scene_id JOIN to_scene_resource r ON r.id=? AND r.scene_id=p.scene_id AND r.vm_id=? AND r.is_valid='Y' JOIN to_resource_type t ON t.id=r.resource_type_id AND t.resource_type_code=? AND t.is_valid='Y' WHERE b.id=? AND p.object_type IN (?,?,?) AND FIND_IN_SET(?, b.description)>0 AND r.resource_name=CONCAT(?,p.object_id,'-',r.vm_id)", new Object[]{l3, toVm.getId(), "jdk21-managed-jar-test", l2, "jdk21_test_deploy", "jdk21_test_restart", "jdk21_test_stop", l3 + "|" + l, "JDK21-TEST-config-"});
        Jdk21TestDeployment.require(list.size() == 1, "\u6b64\u52a8\u4f5c\u5fc5\u987b\u7531\u5f53\u524d\u6d4b\u8bd5\u5b9e\u4f8b\u7684 JDK 21 \u90e8\u7f72\u8ba1\u5212\u6267\u884c");
        Map map2 = (Map)list.get(0);
        Long l4 = ((Number)map2.get("config_id")).longValue();
        OpsAppInstanceConfig opsAppInstanceConfig = GeneralJdk21.findConfig(l4);
        Jdk21TestDeployment.require(DeployJarAppWithJDK21.matchesTarget(opsAppInstanceConfig, toVm), "\u53d1\u5e03\u76ee\u6807\u5df2\u53d8\u5316\uff0c\u8bf7\u6309\u65b0\u914d\u7f6e\u91cd\u65b0\u90e8\u7f72");
        Long l5 = opsAppInstanceConfig.getAppId();
        OpsAppEntity opsAppEntity = GeneralJdk21.findApp(l5);
        String string = opsAppEntity == null ? "" : opsAppEntity.getAppName();
        Jdk21TestDeployment.require(string != null && string.matches("[a-zA-Z0-9][a-zA-Z0-9_-]{0,79}"), "\u5e94\u7528\u540d\u4e0d\u80fd\u6620\u5c04\u5230\u76ee\u6807\u673a\u7684\u53d1\u5e03\u76ee\u5f55");
        String string2 = DeployJarAppWithJDK21.targetScript();
        SaltExecScriptExecutor saltExecScriptExecutor = (SaltExecScriptExecutor)SpringUtil.getBean(SaltExecScriptExecutor.class);
        String string3 = "/bin/echo " + DeployJarAppWithJDK21.quote(string2) + " | base64 -d | " + DeployJarAppWithJDK21.nonProductionRuntimeProperties(map, Jdk21TestDeployment.db(), l3, false) + "/bin/bash -s -- ";
        String string4 = DeployJarAppWithJDK21.quote(string);
        String string5 = string4 + " " + l2;
        String string6 = String.valueOf(map2.get("plan_type"));
        if (!"jdk21_test_deploy".equals(string6)) {
            return DeployJarAppWithJDK21.lifecycle(string6, l, string, saltExecScriptExecutor, string3, string5, l2, l3, map, toVm, sceneResourceActionLogFileAppender);
        }
        Path path = LOGS.resolve(Long.toString(l2)).resolve(Long.toString(l3)).resolve("jdk21-artifact.json");
        switch ((int)l) {
            case 1: {
                return DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string3, DeployJarAppWithJDK21.nonProductionInstallArguments(opsAppEntity, "", ""), map, toVm, sceneResourceActionLogFileAppender);
            }
            case 8: {
                return DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string3, "flume " + string5, map, toVm, sceneResourceActionLogFileAppender);
            }
            case 19: {
                return DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string3, "anchor " + string5, map, toVm, sceneResourceActionLogFileAppender);
            }
            case 5: {
                return DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string3, "configuration " + string5, map, toVm, sceneResourceActionLogFileAppender);
            }
            case 20: {
                return DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string3, "center " + string5, map, toVm, sceneResourceActionLogFileAppender);
            }
            case 11: {
                JSONObject jSONObject;
                if (Files.isRegularFile(path, new LinkOption[0])) {
                    jSONObject = DeployJarAppWithJDK21.readReceipt(path, opsAppInstanceConfig);
                } else {
                    DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string3, "preflight " + string4, map, toVm, sceneResourceActionLogFileAppender);
                    jSONObject = DeployJarAppWithJDK21.build(map2, opsAppInstanceConfig, l4, l5, toVm, sceneResourceActionLogFileAppender);
                    DeployJarAppWithJDK21.saveReceipt(path, jSONObject);
                }
                if (!DeployJarAppWithJDK21.hasAction(String.valueOf(map2.get("steps")), l3, 18L)) {
                    DeployJarAppWithJDK21.sync(saltExecScriptExecutor, string3, string5, jSONObject, l2, l3, map, toVm, sceneResourceActionLogFileAppender);
                }
                String string7 = jSONObject.getString("packageVersion");
                return DeployJarAppWithJDK21.receiptJob(jSONObject) + " #" + jSONObject.getLongValue("build") + " \u6784\u5efa\u6210\u529f\uff0cGit " + jSONObject.getString("commit") + (string7 == null ? "" : "\uff0c\u5236\u54c1\u76ee\u5f55 " + jSONObject.getString("directory") + "/" + string7);
            }
            case 18: {
                JSONObject jSONObject = DeployJarAppWithJDK21.readReceipt(path, opsAppInstanceConfig);
                DeployJarAppWithJDK21.sync(saltExecScriptExecutor, string3, string5, jSONObject, l2, l3, map, toVm, sceneResourceActionLogFileAppender);
                return "\u5df2\u62c9\u53d6\u5e76\u6838\u9a8c Jenkins #" + jSONObject.getLongValue("build") + " \u7684\u5236\u54c1";
            }
            case 25: {
                DeployJarAppWithJDK21.readReceipt(path, opsAppInstanceConfig);
                return DeployJarAppWithJDK21.kong(string, false, saltExecScriptExecutor, string3, map, toVm, sceneResourceActionLogFileAppender);
            }
            case 4: {
                DeployJarAppWithJDK21.readReceipt(path, opsAppInstanceConfig);
                return DeployJarAppWithJDK21.background(saltExecScriptExecutor, string3, "stop " + string5, l2, l3, "stop", map, toVm, sceneResourceActionLogFileAppender);
            }
            case 3: {
                DeployJarAppWithJDK21.readReceipt(path, opsAppInstanceConfig);
                return DeployJarAppWithJDK21.background(saltExecScriptExecutor, string3, "start " + string5, l2, l3, "start", map, toVm, sceneResourceActionLogFileAppender);
            }
            case 24: {
                JSONObject jSONObject = DeployJarAppWithJDK21.readReceipt(path, opsAppInstanceConfig);
                String string8 = DeployJarAppWithJDK21.releaseName(jSONObject);
                Jdk21TestDeployment.require(DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string3, "verify-release " + string5, map, toVm, sceneResourceActionLogFileAppender).contains("JDK21_TARGET_VERIFIED"), "\u53d1\u5e03\u4efb\u52a1\u9000\u51fa\u540e\u7684\u5065\u5eb7\u68c0\u67e5\u672a\u901a\u8fc7");
                String string9 = DeployJarAppWithJDK21.kong(string, true, saltExecScriptExecutor, string3, map, toVm, sceneResourceActionLogFileAppender);
                String string10 = DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string3, "finish " + string5, map, toVm, sceneResourceActionLogFileAppender);
                Jdk21TestDeployment.require(string10.contains("JDK21_TARGET_VERIFIED"), "\u53d1\u5e03\u4efb\u52a1\u9000\u51fa\u540e\u7684\u5065\u5eb7\u68c0\u67e5\u672a\u901a\u8fc7");
                return string9 + "\uff1bJDK 21 TEST " + string8 + " \u5065\u5eb7\u68c0\u67e5 UP";
            }
        }
        throw new IllegalArgumentException("\u65e0\u6548\u7684 JDK 21 \u539f\u751f\u53d1\u5e03\u52a8\u4f5c\uff1a" + l);
    }

    private static String deploySimulation(Map<String, String> map, ToVm toVm, SceneResourceActionLogFileAppender sceneResourceActionLogFileAppender) throws IOException, InterruptedException {
        Jdk21TestDeployment.require(GeneralJdk21.enabled() && toVm != null, "\u65e0\u6cd5\u786e\u8ba4 JDK 21 \u4eff\u771f\u76ee\u6807");
        long l = sceneResourceActionLogFileAppender.getActionTypeId();
        long l2 = DeployJarAppWithJDK21.number(map.get("_buildId"), "\u65e0\u6548\u7684 TheOne \u6267\u884c\u7f16\u53f7");
        long l3 = DeployJarAppWithJDK21.number(map.get("_sceneResourceId"), "\u65e0\u6548\u7684 TheOne \u53d1\u5e03\u8d44\u6e90");
        JdbcTemplate jdbcTemplate = Jdk21TestDeployment.db();
        Map<String, Object> map2 = Jdk21Simulation.action(jdbcTemplate, l2, l3, (Long)toVm.getId(), l);
        Jdk21TestDeployment.require(map2 != null, "\u6b64\u52a8\u4f5c\u5fc5\u987b\u7531\u7ed1\u5b9a\u8be5\u76ee\u6807\u7684 JDK 21 \u4eff\u771f\u8ba1\u5212\u6267\u884c");
        JSONObject jSONObject = JSON.parseObject((String)Jdk21Simulation.string(map2, "validated_source"));
        DeployJarAppWithJDK21.requireArtifactMapping(jSONObject);
        Long l4 = ((Number)map2.get("app_id")).longValue();
        Long l5 = ((Number)map2.get("deploy_id")).longValue();
        OpsAppEntity opsAppEntity = GeneralJdk21.findApp(l4);
        String string = opsAppEntity == null ? "" : opsAppEntity.getAppName();
        Jdk21TestDeployment.require(string != null && string.matches("[a-zA-Z0-9][a-zA-Z0-9_-]{0,79}"), "\u4eff\u771f\u5e94\u7528\u540d\u65e0\u6548");
        SaltExecScriptExecutor saltExecScriptExecutor = (SaltExecScriptExecutor)SpringUtil.getBean(SaltExecScriptExecutor.class);
        String string2 = "/bin/echo " + DeployJarAppWithJDK21.quote(DeployJarAppWithJDK21.targetScript()) + " | base64 -d | THEONE_DEPLOY_ENV=SIMULATION " + DeployJarAppWithJDK21.nonProductionRuntimeProperties(map, jdbcTemplate, l3, true) + "/bin/bash -s -- ";
        String string3 = DeployJarAppWithJDK21.quote(string) + " " + l2;
        String string4 = Jdk21Simulation.string(map2, "plan_type");
        if (!"jdk21_sim_deploy".equals(string4)) {
            return DeployJarAppWithJDK21.lifecycle(string4, l, string, saltExecScriptExecutor, string2, string3, l2, l3, map, toVm, sceneResourceActionLogFileAppender);
        }
        Path path = LOGS.resolve(Long.toString(l2)).resolve(Long.toString(l3)).resolve("jdk21-artifact.json");
        String string5 = Jdk21Simulation.string(map2, "repository");
        String string6 = Jdk21Simulation.string(map2, "pom");
        String string7 = jSONObject.getString("ref");
        switch ((int)l) {
            case 1: {
                return DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string2, DeployJarAppWithJDK21.simulationInstallArguments(jdbcTemplate, opsAppEntity, l4), map, toVm, sceneResourceActionLogFileAppender);
            }
            case 8: {
                return DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string2, "flume " + string3, map, toVm, sceneResourceActionLogFileAppender);
            }
            case 19: {
                return DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string2, "anchor " + string3, map, toVm, sceneResourceActionLogFileAppender);
            }
            case 5: {
                return DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string2, "configuration " + string3, map, toVm, sceneResourceActionLogFileAppender);
            }
            case 20: {
                return DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string2, "center " + string3, map, toVm, sceneResourceActionLogFileAppender);
            }
            case 11: {
                JSONObject jSONObject2;
                if (!Files.isRegularFile(path, new LinkOption[0])) {
                    DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string2, "preflight " + DeployJarAppWithJDK21.quote(string), map, toVm, sceneResourceActionLogFileAppender);
                    jSONObject2 = DeployJarAppWithJDK21.build(jSONObject, map2, l5, l4, toVm, sceneResourceActionLogFileAppender, string5, string7, string6, "SIMULATION");
                    Jdk21TestDeployment.require(Jdk21Simulation.action(jdbcTemplate, l2, l3, (Long)toVm.getId(), l) != null, "\u6784\u5efa\u671f\u95f4\u4eff\u771f\u76ee\u6807\u5df2\u53d8\u5316");
                    DeployJarAppWithJDK21.saveReceipt(path, jSONObject2);
                }
                jSONObject2 = DeployJarAppWithJDK21.readReceipt(path, l4, string5, string7, string6, true);
                Jdk21TestDeployment.require(jSONObject.getString("commit").equals(jSONObject2.getString("commit")), "\u4eff\u771f\u5236\u54c1\u63d0\u4ea4\u4e0e\u672c\u6b21\u6821\u9a8c\u4e0d\u4e00\u81f4");
                String string8 = jSONObject2.getString("codeVersion");
                String string9 = jSONObject2.getString("operator");
                if (string8 == null) {
                    string9 = Jdk21Simulation.releaseOperator(jdbcTemplate, map2);
                    string8 = Jdk21Simulation.legacyCodeVersion(string, l4, jSONObject2.getString("packageVersion"), string7, string9);
                    jSONObject2.put("codeVersion", (Object)string8);
                    jSONObject2.put("operator", (Object)string9);
                    DeployJarAppWithJDK21.saveReceipt(path, jSONObject2);
                }
                jSONObject2.put("appName", (Object)string);
                String string10 = DatatypeConverter.printBase64Binary(jSONObject2.toJSONString().getBytes(UTF8)).replace('+', '-').replace('/', '_');
                String string11 = DeployJarAppWithJDK21.remote(saltExecScriptExecutor, "", "/usr/bin/python3 /usr/local/libexec/theone-jdk21/publish-simulation-artifact.py " + DeployJarAppWithJDK21.quote(string10), map, Jdk21Simulation.artifactRepository(jdbcTemplate), sceneResourceActionLogFileAppender);
                String string12 = "/data/devops/buildpkg/sim/" + string + string8 + "_zoom";
                Jdk21TestDeployment.require(string11.contains("JDK21_SIMULATION_ARTIFACT " + string12), "\u5236\u54c1\u670d\u52a1\u5668\u672a\u786e\u8ba4\u4eff\u771f\u5f52\u6863");
                DeployJarAppWithJDK21.publishTag(jdbcTemplate, saltExecScriptExecutor, map, sceneResourceActionLogFileAppender, l2, l3, l4, string7, string8, jSONObject2.getString("commit"));
                Long l6 = Jdk21Simulation.registerVersion(jdbcTemplate, map2, string8, string9);
                return DeployJarAppWithJDK21.receiptJob(jSONObject2) + " #" + jSONObject2.getLongValue("build") + " code_version=" + string8 + " Codeup tag \u5df2\u786e\u8ba4\uff0c\u7248\u672c\u8bb0\u5f55 " + l6 + " \u5236\u54c1 " + string12 + "/" + string + "/" + string + "-exec.jar";
            }
            case 18: {
                JSONObject jSONObject3 = DeployJarAppWithJDK21.readReceipt(path, l4, string5, string7, string6, true);
                Jdk21Simulation.versionId(jdbcTemplate, map2, jSONObject3.getString("codeVersion"));
                DeployJarAppWithJDK21.sync(saltExecScriptExecutor, string2, string3, jSONObject3, l2, l3, map, toVm, sceneResourceActionLogFileAppender);
                return "\u5df2\u62c9\u53d6\u5e76\u6838\u9a8c Jenkins #" + jSONObject3.getLongValue("build") + " \u7684\u4eff\u771f\u5236\u54c1";
            }
            case 25: {
                DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string2, "pre-cutover " + string3, map, toVm, sceneResourceActionLogFileAppender);
                return DeployJarAppWithJDK21.kong(string, false, saltExecScriptExecutor, string2, map, toVm, sceneResourceActionLogFileAppender, true);
            }
            case 4: {
                return DeployJarAppWithJDK21.background(saltExecScriptExecutor, string2, "stop " + string3, l2, l3, "stop", map, toVm, sceneResourceActionLogFileAppender);
            }
            case 3: {
                return DeployJarAppWithJDK21.background(saltExecScriptExecutor, string2, "start " + string3, l2, l3, "start", map, toVm, sceneResourceActionLogFileAppender);
            }
            case 24: {
                JSONObject jSONObject4 = DeployJarAppWithJDK21.readReceipt(path, l4, string5, string7, string6, true);
                Long l7 = Jdk21Simulation.versionId(jdbcTemplate, map2, jSONObject4.getString("codeVersion"));
                Jdk21TestDeployment.require(DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string2, "verify-release " + string3, map, toVm, sceneResourceActionLogFileAppender).contains("JDK21_TARGET_VERIFIED"), "\u4eff\u771f\u53d1\u5e03\u5065\u5eb7\u68c0\u67e5\u672a\u901a\u8fc7");
                String string13 = DeployJarAppWithJDK21.kong(string, true, saltExecScriptExecutor, string2, map, toVm, sceneResourceActionLogFileAppender, true);
                Jdk21TestDeployment.require(DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string2, "finish " + string3, map, toVm, sceneResourceActionLogFileAppender).contains("JDK21_TARGET_VERIFIED"), "\u4eff\u771f\u53d1\u5e03\u5065\u5eb7\u68c0\u67e5\u672a\u901a\u8fc7");
                jdbcTemplate.update("UPDATE ops_app_deploy SET app_version_id=? WHERE id=? AND app_id=? AND app_env='SIMULATION' AND vm_id=?", new Object[]{l7, l5, l4, toVm.getId()});
                return string13 + "\uff1bJDK 21 \u4eff\u771f\u5065\u5eb7\u68c0\u67e5 UP";
            }
        }
        throw new IllegalArgumentException("\u65e0\u6548\u7684 JDK 21 \u4eff\u771f\u53d1\u5e03\u52a8\u4f5c");
    }

    private static String simulationInstallArguments(JdbcTemplate jdbcTemplate, OpsAppEntity opsAppEntity, Long l) {
        List list = jdbcTemplate.queryForList("SELECT p.prop_name,LOWER(TRIM(v.config_value)) AS heap FROM ops_app_instance_config c JOIN to_scene_resource r ON r.resource_name=CONCAT(?,c.id,'-',r.vm_id) AND r.is_valid='Y' AND FIND_IN_SET(CAST(r.vm_id AS CHAR),c.vm_id)>0 JOIN to_scene s ON s.id=r.scene_id AND s.scene_type='TEST' AND s.is_valid='Y' JOIN to_resource_type t ON t.id=r.resource_type_id AND t.resource_type_code=? AND t.is_valid='Y' JOIN to_resource_prop p ON p.resource_type_id=t.id AND p.is_valid='Y' AND p.prop_name IN ('Xms','Xmx') JOIN to_scene_resource_prop v ON v.resource_id=r.id AND v.prop_id=p.id AND v.is_valid='Y' WHERE c.app_id=? AND c.app_type='app' AND c.jdk_version IN ('JDK21','21') AND TRIM(v.config_value)<>'' GROUP BY p.prop_name,LOWER(TRIM(v.config_value))", new Object[]{"JDK21-TEST-config-", "jdk21-managed-jar-test", l});
        return DeployJarAppWithJDK21.nonProductionInstallArguments(opsAppEntity, DeployJarAppWithJDK21.sharedTestHeap(list, "Xms"), DeployJarAppWithJDK21.sharedTestHeap(list, "Xmx"));
    }

    private static String nonProductionInstallArguments(OpsAppEntity opsAppEntity, String string, String string2) {
        String string3 = GeneralJdk21.value(opsAppEntity.getHttpPort(), "");
        String string4 = GeneralJdk21.value(opsAppEntity.getWebName(), "").replaceFirst("/$", "");
        return "install " + DeployJarAppWithJDK21.quote(opsAppEntity.getAppName()) + " " + DeployJarAppWithJDK21.quote(string3) + " " + DeployJarAppWithJDK21.quote(string4) + " " + DeployJarAppWithJDK21.quote(string) + " " + DeployJarAppWithJDK21.quote(string2);
    }

    private static String sharedTestHeap(List<Map<String, Object>> list, String string) {
        String string2 = "";
        for (Map<String, Object> map : list) {
            if (!string.equalsIgnoreCase((String)map.get("prop_name"))) continue;
            String string3 = Jdk21Simulation.string(map, "heap");
            if (!string3.matches("[1-9][0-9]{0,8}[kmg]") || !string2.isEmpty() && !string2.equals(string3)) {
                return "";
            }
            string2 = string3;
        }
        return string2;
    }

    private static void publishTag(JdbcTemplate jdbcTemplate, SaltExecScriptExecutor saltExecScriptExecutor, Map<String, String> map, SceneResourceActionLogFileAppender sceneResourceActionLogFileAppender, long l, long l2, Long l3, String string, String string2, String string3) throws InterruptedException {
        JSONObject jSONObject = new JSONObject();
        jSONObject.put("appId", (Object)l3);
        jSONObject.put("ref", (Object)string);
        jSONObject.put("codeVersion", (Object)string2);
        jSONObject.put("commit", (Object)string3);
        String string4 = DatatypeConverter.printBase64Binary(jSONObject.toJSONString().getBytes(UTF8)).replace('+', '-').replace('/', '_');
        String string5 = DeployJarAppWithJDK21.background(saltExecScriptExecutor, "", "/sbin/runuser -u jenkins -- /usr/bin/python3 /etc/jenkins/theone-jdk21-simulation-tag.py " + DeployJarAppWithJDK21.quote(string4) + " && echo JDK21_TARGET_SUCCESS", l, l2, "tag", map, Jdk21Simulation.tagHost(jdbcTemplate), sceneResourceActionLogFileAppender);
        Jdk21TestDeployment.require(string5.contains("JDK21_SIMULATION_TAG " + string2 + " " + string3 + " "), "Jenkins \u672a\u786e\u8ba4 Codeup \u4eff\u771f\u53d1\u5e03 tag");
    }

    private static String lifecycle(String string, long l, String string2, SaltExecScriptExecutor saltExecScriptExecutor, String string3, String string4, long l2, long l3, Map<String, String> map, ToVm toVm, SceneResourceActionLogFileAppender sceneResourceActionLogFileAppender) throws InterruptedException {
        boolean bl = "jdk21_test_restart".equals(string) || "jdk21_sim_restart".equals(string);
        boolean bl2 = "jdk21_sim_restart".equals(string) || "jdk21_sim_stop".equals(string);
        switch ((int)l) {
            case 25: {
                if (bl2) {
                    DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string3, "lifecycle-preflight " + DeployJarAppWithJDK21.quote(string2), map, toVm, sceneResourceActionLogFileAppender);
                }
                return DeployJarAppWithJDK21.kong(string2, false, saltExecScriptExecutor, string3, map, toVm, sceneResourceActionLogFileAppender, bl2);
            }
            case 4: {
                return DeployJarAppWithJDK21.background(saltExecScriptExecutor, string3, (bl ? "restart-stop " : "stop-current ") + string4, l2, l3, "stop", map, toVm, sceneResourceActionLogFileAppender);
            }
            case 3: {
                Jdk21TestDeployment.require(bl, "\u5f53\u524d\u8ba1\u5212\u4e0d\u80fd\u542f\u52a8\u5e94\u7528");
                return DeployJarAppWithJDK21.background(saltExecScriptExecutor, string3, "restart-start " + string4, l2, l3, "start", map, toVm, sceneResourceActionLogFileAppender);
            }
            case 24: {
                Jdk21TestDeployment.require(bl, "\u5f53\u524d\u8ba1\u5212\u4e0d\u80fd\u6267\u884c PushIn");
                Jdk21TestDeployment.require(DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string3, "restart-verify " + string4, map, toVm, sceneResourceActionLogFileAppender).contains("JDK21_TARGET_VERIFIED"), "\u91cd\u542f\u4efb\u52a1\u9000\u51fa\u540e\u7684\u5065\u5eb7\u68c0\u67e5\u672a\u901a\u8fc7");
                String string5 = DeployJarAppWithJDK21.kong(string2, true, saltExecScriptExecutor, string3, map, toVm, sceneResourceActionLogFileAppender, bl2);
                String string6 = DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string3, "restart-finish " + string4, map, toVm, sceneResourceActionLogFileAppender);
                Jdk21TestDeployment.require(string6.contains("JDK21_TARGET_VERIFIED"), "\u91cd\u542f\u4efb\u52a1\u9000\u51fa\u540e\u7684\u5065\u5eb7\u68c0\u67e5\u672a\u901a\u8fc7");
                return string5 + "\uff1b\u5f53\u524d JDK 21 \u7248\u672c\u5065\u5eb7\u68c0\u67e5 UP";
            }
        }
        throw new IllegalArgumentException("\u65e0\u6548\u7684 JDK 21 \u542f\u505c\u52a8\u4f5c\uff1a" + l);
    }

    private static boolean hasAction(String string, long l, long l2) {
        return ("," + string + ",").contains("," + l + "|" + l2 + ",");
    }

    private static JSONObject build(Map<String, Object> map, OpsAppInstanceConfig opsAppInstanceConfig, Long l, Long l2, ToVm toVm, SceneResourceActionLogFileAppender sceneResourceActionLogFileAppender) throws IOException, InterruptedException {
        String string;
        String string2;
        String string3 = opsAppInstanceConfig.getVersionControlUrl();
        JSONObject jSONObject = GeneralJdk21.testDeploymentCheck(string3, string2 = opsAppInstanceConfig.getVersionControlName(), string = opsAppInstanceConfig.getRootPom(), l2);
        String string4 = GeneralJdk21.validationError(jSONObject);
        Jdk21TestDeployment.require(string4 == null, string4);
        JSONObject jSONObject2 = DeployJarAppWithJDK21.build(jSONObject, map, l, l2, toVm, sceneResourceActionLogFileAppender, string3, string2, string, "TEST");
        OpsAppInstanceConfig opsAppInstanceConfig2 = GeneralJdk21.findConfig(l);
        Jdk21TestDeployment.require(DeployJarAppWithJDK21.matchesTarget(opsAppInstanceConfig2, toVm) && l2.equals(opsAppInstanceConfig2.getAppId()) && DeployJarAppWithJDK21.same(string3, opsAppInstanceConfig2.getVersionControlUrl()) && DeployJarAppWithJDK21.same(string2, opsAppInstanceConfig2.getVersionControlName()) && DeployJarAppWithJDK21.same(string, opsAppInstanceConfig2.getRootPom()), "\u6784\u5efa\u671f\u95f4\u6d4b\u8bd5\u5b9e\u4f8b\u914d\u7f6e\u5df2\u53d8\u66f4\uff0c\u8bf7\u6309\u65b0\u914d\u7f6e\u91cd\u65b0\u90e8\u7f72");
        Jdk21TestDeployment.requireTestHost(toVm.getIp());
        return jSONObject2;
    }

    static void requireArtifactMapping(JSONObject jSONObject) {
        Jdk21TestDeployment.require(jSONObject != null, "\u7f3a\u5c11\u5df2\u6821\u9a8c\u7684\u6784\u5efa\u914d\u7f6e");
        String string = jSONObject.getString("artifact");
        String string2 = jSONObject.getString("artifactDirectory");
        Jdk21TestDeployment.require(DeployJarAppWithJDK21.safePath(string) && string.endsWith(".jar") && DeployJarAppWithJDK21.safePath(string2), "\u8be5\u5e94\u7528\u3001\u4ed3\u5e93\u548c\u5206\u652f\u5c1a\u672a\u767b\u8bb0 JDK 21 Jenkins \u5236\u54c1");
        String string3 = jSONObject.getString("commit");
        String string4 = jSONObject.getString("ref");
        Jdk21TestDeployment.require(string3 != null && string3.matches("[0-9a-f]{40}") && string4 != null && string4.matches("refs/(heads|tags)/[A-Za-z0-9][A-Za-z0-9._/-]{0,210}"), "\u65e0\u6cd5\u786e\u8ba4 Jenkins \u6784\u5efa\u6240\u7528\u7684 Git \u63d0\u4ea4");
    }

    private static JSONObject build(JSONObject jSONObject, Map<String, Object> map, Long l, Long l2, ToVm toVm, SceneResourceActionLogFileAppender sceneResourceActionLogFileAppender, String string, String string2, String string3, String string4) throws IOException, InterruptedException {
        DeployJarAppWithJDK21.requireArtifactMapping(jSONObject);
        String string5 = jSONObject.getString("artifact");
        String string6 = jSONObject.getString("artifactDirectory");
        String string7 = jSONObject.getString("commit");
        String string8 = jSONObject.getString("ref");
        JSONObject jSONObject2 = new JSONObject();
        boolean bl = "SIMULATION".equals(string4);
        String string9 = DeployJarAppWithJDK21.jobFor(bl);
        jSONObject2.put("operator", (Object)("theone-" + string4.toLowerCase(Locale.ROOT) + "-" + DeployJarAppWithJDK21.number(String.valueOf(map.get("user_id")), "\u65e0\u6548\u7684\u53d1\u5e03\u7528\u6237")));
        jSONObject2.put("appId", (Object)l2);
        long l3 = bl ? 0L : l;
        jSONObject2.put("configId", (Object)l3);
        jSONObject2.put("environment", (Object)string4);
        jSONObject2.put("artifact", (Object)string5);
        jSONObject2.put("repository", (Object)jSONObject.getString("repository"));
        jSONObject2.put("ref", (Object)string8);
        jSONObject2.put("validatedCommit", (Object)string7);
        String string10 = DeployJarAppWithJDK21.submitBuild(jSONObject2);
        sceneResourceActionLogFileAppender.appendStrongFont("Jenkins " + string9 + " \u6784\u5efa\u63d0\u4ea4 " + string10 + "\uff0c\u76ee\u6807 " + toVm.getIp());
        JSONObject jSONObject3 = DeployJarAppWithJDK21.waitForBuild(string10, l2, l3, string5, string8, string9);
        long l4 = DeployJarAppWithJDK21.number(jSONObject3.getString("buildNumber"), "\u65e0\u6548\u7684 Jenkins \u6784\u5efa\u7f16\u53f7");
        String string11 = jSONObject3.getString("resourceId");
        Jdk21TestDeployment.require(string11 != null && string11.matches("[0-9]{0,18}"), "\u65e0\u6548\u7684 Jenkins \u6784\u5efa\u8d44\u6e90\u6807\u8bc6");
        String string12 = jSONObject3.getString("packageVersion");
        Jdk21TestDeployment.require(string12 != null && string12.matches("[0-9]{14}"), "Jenkins \u672a\u8fd4\u56de\u672c\u6b21\u6784\u5efa\u7684\u5236\u54c1\u65f6\u95f4\u76ee\u5f55");
        JSONObject jSONObject4 = new JSONObject();
        jSONObject4.put("appId", (Object)l2);
        jSONObject4.put("jenkinsJob", (Object)string9);
        jSONObject4.put("build", (Object)l4);
        jSONObject4.put("commit", (Object)string7);
        jSONObject4.put("branch", (Object)string8);
        jSONObject4.put("directory", (Object)string6);
        jSONObject4.put("packageVersion", (Object)string12);
        jSONObject4.put("jar", (Object)string5.substring(string5.lastIndexOf(47) + 1));
        jSONObject4.put("resource", (Object)string11);
        jSONObject4.put("sourceRepository", (Object)string);
        jSONObject4.put("sourceRef", (Object)string2);
        jSONObject4.put("sourcePom", (Object)string3);
        return jSONObject4;
    }

    static String jobFor(boolean bl) {
        return bl ? SIMULATION_JOB : TEST_JOB;
    }

    static String receiptJob(JSONObject jSONObject) {
        String string = jSONObject.getString("jenkinsJob");
        Jdk21TestDeployment.require(string == null || "JDK_21_Jar".equals(string) || TEST_JOB.equals(string) || SIMULATION_JOB.equals(string), "\u65e0\u6cd5\u786e\u8ba4 Jenkins \u6784\u5efa\u4f5c\u4e1a");
        return string == null ? "JDK_21_Jar" : string;
    }

    static String releaseName(JSONObject jSONObject) {
        String string = DeployJarAppWithJDK21.receiptJob(jSONObject);
        String string2 = TEST_JOB.equals(string) ? "test-" : (SIMULATION_JOB.equals(string) ? "simulation-" : "");
        return "jenkins-" + string2 + jSONObject.getLongValue("build") + "-" + jSONObject.getString("commit").substring(0, 12);
    }

    private static JSONObject readReceipt(Path path, OpsAppInstanceConfig opsAppInstanceConfig) throws IOException {
        return DeployJarAppWithJDK21.readReceipt(path, opsAppInstanceConfig.getAppId(), opsAppInstanceConfig.getVersionControlUrl(), opsAppInstanceConfig.getVersionControlName(), opsAppInstanceConfig.getRootPom(), false);
    }

    private static JSONObject readReceipt(Path path, Long l, String string, String string2, String string3, boolean bl) throws IOException {
        Jdk21TestDeployment.require(Files.isRegularFile(path, new LinkOption[0]) && Files.size(path) <= 32768L, "\u5f53\u524d\u8fd0\u884c\u7f3a\u5c11\u5df2\u9a8c\u8bc1\u7684 Jenkins \u6784\u5efa\u8bb0\u5f55");
        JSONObject jSONObject = JSON.parseObject((String)new String(Files.readAllBytes(path), UTF8));
        String string4 = DeployJarAppWithJDK21.receiptJob(jSONObject);
        Jdk21TestDeployment.require("JDK_21_Jar".equals(string4) || DeployJarAppWithJDK21.jobFor(bl).equals(string4), "\u6784\u5efa\u4f5c\u4e1a\u4e0e\u90e8\u7f72\u73af\u5883\u4e0d\u4e00\u81f4");
        Jdk21TestDeployment.require(l.equals(jSONObject.getLong("appId")) && DeployJarAppWithJDK21.same(string, jSONObject.getString("sourceRepository")) && DeployJarAppWithJDK21.same(string2, jSONObject.getString("sourceRef")) && DeployJarAppWithJDK21.same(string3, jSONObject.getString("sourcePom")), "\u90e8\u7f72\u671f\u95f4\u5e94\u7528\u914d\u7f6e\u5df2\u6539\u53d8");
        return jSONObject;
    }

    /*
     * WARNING - Removed try catching itself - possible behaviour change.
     */
    private static void saveReceipt(Path path, JSONObject jSONObject) throws IOException {
        Path path2 = Files.createTempFile(path.getParent(), "jdk21-", ".json", new FileAttribute[0]);
        try {
            Files.write(path2, jSONObject.toJSONString().getBytes(UTF8), new OpenOption[0]);
            Files.move(path2, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
        finally {
            Files.deleteIfExists(path2);
        }
    }

    private static void sync(SaltExecScriptExecutor saltExecScriptExecutor, String string, String string2, JSONObject jSONObject, long l, long l2, Map<String, String> map, ToVm toVm, SceneResourceActionLogFileAppender sceneResourceActionLogFileAppender) throws InterruptedException {
        String string3 = jSONObject.getString("packageVersion");
        String string4 = "sync " + string2 + " " + jSONObject.getLongValue("appId") + " " + jSONObject.getLongValue("build") + " " + DeployJarAppWithJDK21.quote(jSONObject.getString("commit")) + " " + DeployJarAppWithJDK21.quote(jSONObject.getString("branch")) + " " + DeployJarAppWithJDK21.quote(jSONObject.getString("resource")) + " " + DeployJarAppWithJDK21.quote(jSONObject.getString("directory")) + " " + DeployJarAppWithJDK21.quote(jSONObject.getString("jar")) + " " + DeployJarAppWithJDK21.quote(string3 == null ? "" : string3);
        String string5 = jSONObject.getString("codeVersion");
        String string6 = DeployJarAppWithJDK21.receiptJob(jSONObject);
        string4 = string4 + " " + DeployJarAppWithJDK21.quote(string5 == null ? "" : string5) + " " + DeployJarAppWithJDK21.quote("JDK_21_Jar".equals(string6) ? "" : string6);
        DeployJarAppWithJDK21.background(saltExecScriptExecutor, string, string4, l, l2, "sync", map, toVm, sceneResourceActionLogFileAppender);
    }

    private static String remote(SaltExecScriptExecutor saltExecScriptExecutor, String string, String string2, Map<String, String> map, ToVm toVm, SceneResourceActionLogFileAppender sceneResourceActionLogFileAppender) {
        ScriptResult scriptResult = saltExecScriptExecutor.doExecute("set -o pipefail; " + string + string2, map, toVm, sceneResourceActionLogFileAppender);
        Jdk21TestDeployment.require(Integer.valueOf(0).equals(scriptResult.getExitStatus()), "\u76ee\u6807\u673a\u52a8\u4f5c\u5931\u8d25\uff0c\u8be6\u89c1\u5f53\u524d\u52a8\u4f5c\u65e5\u5fd7");
        String string3 = scriptResult.getResultMsg();
        return string3 == null ? "" : string3.trim();
    }

    private static String background(SaltExecScriptExecutor saltExecScriptExecutor, String string, String string2, long l, long l2, String string3, Map<String, String> map, ToVm toVm, SceneResourceActionLogFileAppender sceneResourceActionLogFileAppender) throws InterruptedException {
        String string4 = "theone-jdk21-" + l + "-" + l2 + "-" + string3 + "-" + UUID.randomUUID();
        String string5 = "set -o pipefail; " + string + string2;
        int n = string3.endsWith("sync") ? 660 : ("start".equals(string3) ? 840 : 540);
        ScriptResult scriptResult = saltExecScriptExecutor.doExecute("/usr/bin/systemd-run --unit=" + string4 + " --property=KillMode=process /usr/bin/timeout --kill-after=10s " + n + "s" + " /bin/bash -c " + DeployJarAppWithJDK21.quote(string5), map, toVm, sceneResourceActionLogFileAppender);
        Jdk21TestDeployment.require(Integer.valueOf(0).equals(scriptResult.getExitStatus()), "Salt \u672a\u80fd\u542f\u52a8\u76ee\u6807\u673a\u52a8\u4f5c " + string3);
        return DeployJarAppWithJDK21.awaitTarget(saltExecScriptExecutor, string4, n + 60, map, toVm, sceneResourceActionLogFileAppender);
    }

    private static String kong(String string, boolean bl, SaltExecScriptExecutor saltExecScriptExecutor, String string2, Map<String, String> map, ToVm toVm, SceneResourceActionLogFileAppender sceneResourceActionLogFileAppender) {
        return DeployJarAppWithJDK21.kong(string, bl, saltExecScriptExecutor, string2, map, toVm, sceneResourceActionLogFileAppender, false);
    }

    private static String kong(String string, boolean bl, SaltExecScriptExecutor saltExecScriptExecutor, String string2, Map<String, String> map, ToVm toVm, SceneResourceActionLogFileAppender sceneResourceActionLogFileAppender, boolean bl2) {
        String string3 = DeployJarAppWithJDK21.remote(saltExecScriptExecutor, string2, "kong-info " + DeployJarAppWithJDK21.quote(string), map, toVm, sceneResourceActionLogFileAppender);
        Matcher matcher = Pattern.compile("(?m)^JDK21_KONG_ENDPOINT ([0-9]{1,5}) (/[A-Za-z0-9_./-]*)$").matcher(string3);
        Jdk21TestDeployment.require(matcher.find(), "\u65e0\u6cd5\u786e\u8ba4\u76ee\u6807\u673a\u7684 Kong \u7aef\u53e3\u548c context");
        return new Jdk21TestKong("http://devops.folidaymall.com/kong_api_test", bl2 ? "uat-" : "test-").update(string, toVm.getIp(), Integer.parseInt(matcher.group(1)), matcher.group(2), bl);
    }

    private static boolean matchesTarget(OpsAppInstanceConfig opsAppInstanceConfig, ToVm toVm) {
        return Jdk21TestDeployment.isJar21(opsAppInstanceConfig) && Jdk21TestDeployment.savedTargets(opsAppInstanceConfig.getIps()).contains(toVm.getIp());
    }

    private static boolean same(String string, String string2) {
        return string == null ? string2 == null : string.equals(string2);
    }

    private static long number(String string, String string2) {
        Jdk21TestDeployment.require(string != null && string.matches("[1-9][0-9]{0,17}"), string2);
        return Long.parseLong(string);
    }

    private static boolean safePath(String string) {
        return string != null && string.matches("[A-Za-z0-9_][A-Za-z0-9_.-]*(/[A-Za-z0-9_][A-Za-z0-9_.-]*)*");
    }

    private static String quote(String string) {
        return "'" + string.replace("'", "'\"'\"'") + "'";
    }

    static String runtimeProperties(Map<String, String> map) {
        StringBuilder stringBuilder = new StringBuilder();
        for (String string : new String[]{"Xms", "Xmx"}) {
            String string2 = GeneralJdk21.value(map.get(string), "");
            if (string2.isEmpty()) continue;
            Jdk21TestDeployment.require(string2.matches("[1-9][0-9]{0,8}[kKmMgG]"), string + " \u5fc5\u987b\u662f\u5e26 k\u3001m \u6216 g \u7684\u6b63\u6574\u6570\uff0c\u4f8b\u5982 256m");
            stringBuilder.append("THEONE_JDK21_").append(string.toUpperCase(Locale.ROOT)).append('=').append(DeployJarAppWithJDK21.quote(string2)).append(' ');
        }
        return stringBuilder.toString();
    }

    private static String nonProductionRuntimeProperties(Map<String, String> map, JdbcTemplate jdbcTemplate, long l, boolean bl) {
        String string = DeployJarAppWithJDK21.runtimeProperties(map);
        List<String> list = Jdk21ResourceProperties.nonProductionRuntime(jdbcTemplate, l, bl);
        if (list.isEmpty()) {
            return string;
        }
        StringBuilder stringBuilder = new StringBuilder();
        for (String string2 : list) {
            stringBuilder.append(string2).append('\n');
        }
        String string3 = DatatypeConverter.printBase64Binary(stringBuilder.toString().getBytes(UTF8));
        return string + "THEONE_JDK21_RUNTIME_OPTIONS=" + DeployJarAppWithJDK21.quote(string3) + " ";
    }

    private static String targetScript() throws IOException {
        try (InputStream inputStream = DeployJarAppWithJDK21.class.getResourceAsStream("jdk21-test-target.sh");){
            int n;
            if (inputStream == null) {
                throw new IOException("JDK 21 target script is missing from the application");
            }
            ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream();
            byte[] byArray = new byte[4096];
            while ((n = inputStream.read(byArray)) >= 0) {
                byteArrayOutputStream.write(byArray, 0, n);
            }
            String string = DatatypeConverter.printBase64Binary(byteArrayOutputStream.toByteArray());
            return string;
        }
    }

    /*
     * Loose catch block
     */
    private static String submitBuild(JSONObject jSONObject) throws IOException, InterruptedException {
        Process process = new ProcessBuilder("/bin/python3", ROOT.resolve("phase-three/submit.py").toString(), "--general", jSONObject.toJSONString()).redirectErrorStream(true).start();
        try {
            try (BufferedReader bufferedReader = new BufferedReader(new InputStreamReader(process.getInputStream(), UTF8));){
                String string = bufferedReader.readLine();
                Jdk21TestDeployment.require(process.waitFor() == 0 && string != null && string.matches("[0-9a-f-]{36}"), "Jenkins \u6784\u5efa\u63d0\u4ea4\u670d\u52a1\u6682\u4e0d\u53ef\u7528");
                String string2 = string;
                return string2;
            }
            {
                catch (Throwable throwable) {
                    throw throwable;
                }
            }
        }
        finally {
            process.destroy();
        }
    }

    private static JSONObject waitForBuild(String string, Long l, Long l2, String string2, String string3, String string4) throws IOException, InterruptedException {
        Path path = STATE.resolve(string).resolve("status.json");
        long l3 = System.nanoTime() + TimeUnit.MINUTES.toNanos(16L);
        while (System.nanoTime() < l3) {
            if (Files.isRegularFile(path, new LinkOption[0]) && Files.size(path) <= 32768L) {
                JSONObject jSONObject = JSON.parseObject((String)new String(Files.readAllBytes(path), UTF8));
                String string5 = jSONObject.getString("status");
                if ("BUILT".equals(string5)) {
                    Jdk21TestDeployment.require(l.equals(jSONObject.getLong("appId")) && l2.equals(jSONObject.getLong("configId")) && string3.equals(jSONObject.getString("gitRef")) && string2.equals(jSONObject.getString("jenkinsArchive")) && string4.equals(jSONObject.getString("job")) && "SUCCESS".equals(jSONObject.getString("buildResult")), "Jenkins \u6784\u5efa\u8bb0\u5f55\u4e0e\u5f53\u524d\u90e8\u7f72\u5b9e\u4f8b\u4e0d\u4e00\u81f4");
                    return jSONObject;
                }
                Jdk21TestDeployment.require(!"FAILED".equals(string5) && !"BUSY".equals(string5), "Jenkins \u6784\u5efa\u672a\u5b8c\u6210\uff1a" + jSONObject.getString("error"));
            }
            Thread.sleep(4000L);
        }
        throw new IllegalArgumentException("\u7b49\u5f85 " + string4 + " \u6784\u5efa\u8d85\u65f6");
    }

    private static String awaitTarget(SaltExecScriptExecutor saltExecScriptExecutor, String string, int n, Map<String, String> map, ToVm toVm, SceneResourceActionLogFileAppender sceneResourceActionLogFileAppender) throws InterruptedException {
        long l = System.nanoTime() + TimeUnit.SECONDS.toNanos(n);
        while (System.nanoTime() < l) {
            Thread.sleep(5000L);
            String string2 = "systemctl show " + string + " -p ActiveState -p Result; journalctl -q -u " + string + " -o cat --no-pager | grep -vE '^Started (/bin/bash|/usr/bin/timeout)' | tail -12";
            ScriptResult scriptResult = saltExecScriptExecutor.doExecute(string2, map, toVm, sceneResourceActionLogFileAppender);
            String string3 = scriptResult.getResultMsg();
            if (string3 == null) continue;
            if (string3.contains("JDK21_TARGET_FAILED") || string3.contains("ActiveState=failed")) {
                Matcher matcher = Pattern.compile("(?m)^(curl: \\(\\d{1,3}\\) [^\\r\\n]{1,240})$").matcher(string3);
                throw new IllegalArgumentException((matcher.find() ? matcher.group(1) : "\u76ee\u6807\u673a\u90e8\u7f72\u5931\u8d25") + "\uff0c\u53d1\u5e03\u5355\u5143 " + string);
            }
            if (!string3.contains("JDK21_TARGET_SUCCESS") || !string3.contains("ActiveState=inactive")) continue;
            return string3.trim();
        }
        throw new IllegalArgumentException("\u7b49\u5f85\u76ee\u6807\u673a\u90e8\u7f72\u7ed3\u679c\u8d85\u65f6\uff1a" + string);
    }
}
