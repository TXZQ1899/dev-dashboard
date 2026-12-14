/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import java.util.Comparator;

class OpsAppDeployFacade.1
implements Comparator<OpsAppDeployEntity> {
    OpsAppDeployFacade.1() {
    }

    @Override
    public int compare(OpsAppDeployEntity o1, OpsAppDeployEntity o2) {
        if (o1 == null && o2 == null) {
            return 0;
        }
        if (o1 == null) {
            return -1;
        }
        if (o2 == null) {
            return 1;
        }
        if (o1.getServiceGroup() == null && o2.getServiceGroup() == null) {
            return 0;
        }
        if (o1.getServiceGroup() == null) {
            return -1;
        }
        if (o2.getServiceGroup() == null) {
            return 1;
        }
        return o1.getServiceGroup().compareTo(o2.getServiceGroup());
    }
}
