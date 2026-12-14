/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

@ResponseStatus(value=HttpStatus.BAD_REQUEST, reason="JDK21 is restricted to the lab JAR application and its TEST configuration")
public static final class Jdk21PhaseOne.InvalidScope
extends IllegalArgumentException {
}
