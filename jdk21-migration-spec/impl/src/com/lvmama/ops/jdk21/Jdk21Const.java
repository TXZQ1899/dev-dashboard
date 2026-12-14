package com.lvmama.ops.jdk21;

/**
 * JDK21 能力常量。环境/资源类型/动作编号与目标机脚本契约保持一致。
 */
public final class Jdk21Const {

    public static final String ENV_TEST = "TEST";
    public static final String ENV_SIMULATION = "SIMULATION";
    public static final String ENV_PRODUCT = "PRODUCT";

    public static final String TYPE_TEST = "jdk21-managed-jar-test";
    public static final String TYPE_SIMULATION = "jdk21-managed-jar-simulation";
    public static final String TYPE_PRODUCT = "jdk21-managed-jar-product";

    public static final String JOB_TEST = "JDK_21_Jar_TEST";
    public static final String JOB_SIMULATION = "JDK_21_Jar_SIMULATION";

    public static final String JDK21 = "JDK21";

    public static final String RESOURCE_NAME_TEST_PREFIX = "JDK21-TEST-config-";
    public static final String RESOURCE_NAME_SIM_PREFIX = "JDK21-SIM-deploy-";
    public static final String RESOURCE_NAME_PRODUCT_PREFIX = "JDK21-PRODUCT-deploy-";

    public static final String MARK_SUCCESS = "JDK21_TARGET_SUCCESS";
    public static final String MARK_FAILED = "JDK21_TARGET_FAILED";
    public static final String MARK_VERIFIED = "JDK21_TARGET_VERIFIED";
    public static final String MARK_KONG = "JDK21_KONG_ENDPOINT";

    /** TheOne 去安装/配置/启动/停止/校验等动作编号（与 to_resource_action.action_type_id 对齐）。 */
    public static final long ACTION_INSTALL = 1L;
    public static final long ACTION_START = 3L;
    public static final long ACTION_STOP = 4L;
    public static final long ACTION_CONFIGURATION = 5L;
    public static final long ACTION_STATUS = 6L;
    public static final long ACTION_FLUME = 8L;
    public static final long ACTION_PREFLIGHT = 11L;
    public static final long ACTION_SYNC = 18L;
    public static final long ACTION_ANCHOR = 19L;
    public static final long ACTION_CENTER = 20L;
    public static final long ACTION_PUSHIN = 24L;
    public static final long ACTION_PULLOUT = 25L;

    public static final String PROP_JENKINS_URL = "jdk21_jenkins_url";
    public static final String PROP_JENKINS_USER = "jdk21_jenkins_user";
    public static final String PROP_JENKINS_TOKEN = "jdk21_jenkins_token";
    public static final String PROP_JOB_TEST = "jdk21_jenkins_job_test";
    public static final String PROP_JOB_SIMULATION = "jdk21_jenkins_job_simulation";
    public static final String PROP_XMS_DEFAULT = "jdk21_xms_default";
    public static final String PROP_XMX_DEFAULT = "jdk21_xmx_default";
    public static final String PROP_STATE_DIR = "jdk21_state_dir";

    public static final String DEFAULT_JENKINS_URL = "http://10.58.9.227:8080";
    public static final String DEFAULT_XMS = "512m";
    public static final String DEFAULT_XMX = "1024m";
    public static final String DEFAULT_STATE_DIR = "/opt/theone-jdk21-state";

    private Jdk21Const() {
    }
}
