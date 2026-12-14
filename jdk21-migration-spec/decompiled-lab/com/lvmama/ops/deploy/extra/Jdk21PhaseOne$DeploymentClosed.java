/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

@ResponseStatus(value=HttpStatus.CONFLICT, reason="JDK21 lab deployment is disabled while route is in preview")
public static final class Jdk21PhaseOne.DeploymentClosed
extends IllegalStateException {
}
