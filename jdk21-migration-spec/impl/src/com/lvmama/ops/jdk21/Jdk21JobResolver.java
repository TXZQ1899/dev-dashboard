package com.lvmama.ops.jdk21;

/**
 * 按环境解析 JDK21 固定 Jenkins 作业；PRODUCT 不构建。
 */
public class Jdk21JobResolver {

    public String resolve(String env) {
        if (Jdk21Const.ENV_TEST.equalsIgnoreCase(env)) {
            return Jdk21Support.property(Jdk21Const.PROP_JOB_TEST, Jdk21Const.JOB_TEST);
        }
        if (Jdk21Const.ENV_SIMULATION.equalsIgnoreCase(env)) {
            return Jdk21Support.property(Jdk21Const.PROP_JOB_SIMULATION, Jdk21Const.JOB_SIMULATION);
        }
        return null;
    }

    public boolean builds(String env) {
        return resolve(env) != null;
    }
}
