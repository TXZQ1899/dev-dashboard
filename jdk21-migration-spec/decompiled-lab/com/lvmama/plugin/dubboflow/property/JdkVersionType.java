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

    private JdkVersionType(String string2, int n2) {
        this.name = string2;
        this.code = n2;
    }

    public String getName() {
        return this.name;
    }

    public void setName(String string) {
        this.name = string;
    }

    public int getCode() {
        return this.code;
    }

    public void setCode(int n) {
        this.code = n;
    }

    public static JdkVersionType getJdkVersionTypeByName(String string) {
        for (JdkVersionType jdkVersionType : JdkVersionType.values()) {
            if (!string.equals(jdkVersionType.name())) continue;
            return jdkVersionType;
        }
        return null;
    }

    public static JdkVersionType getJdkVersionTypeByCode(int n) {
        for (JdkVersionType jdkVersionType : JdkVersionType.values()) {
            if (n != jdkVersionType.getCode()) continue;
            return jdkVersionType;
        }
        return null;
    }
}
