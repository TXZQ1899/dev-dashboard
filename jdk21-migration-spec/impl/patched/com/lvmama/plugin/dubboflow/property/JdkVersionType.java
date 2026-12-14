/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.plugin.dubboflow.property;

public enum JdkVersionType {
    JDK15("15", -1),
    JDK16("16", 0),
    JDK17("17", 1),
    JDK18("18", 2),
    JDK19("19", 3),
    JDK21("21", 4);

    private String name;
    private int code;

    private JdkVersionType(String name, int code) {
        this.name = name;
        this.code = code;
    }

    public String getName() {
        return this.name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public int getCode() {
        return this.code;
    }

    public void setCode(int code) {
        this.code = code;
    }

    public static JdkVersionType getJdkVersionTypeByName(String name) {
        for (JdkVersionType jdkVersionType : JdkVersionType.values()) {
            if (!name.equals(jdkVersionType.name())) continue;
            return jdkVersionType;
        }
        return null;
    }

    public static JdkVersionType getJdkVersionTypeByCode(int code) {
        for (JdkVersionType jdkVersionType : JdkVersionType.values()) {
            if (code != jdkVersionType.getCode()) continue;
            return jdkVersionType;
        }
        return null;
    }
}
