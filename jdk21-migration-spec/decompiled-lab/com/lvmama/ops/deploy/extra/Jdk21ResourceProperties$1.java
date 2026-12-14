/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.deploy.extra.Jdk21ResourceProperties;
import com.lvmama.theone.build.vo.ScenePropConfig;
import java.util.Comparator;
import java.util.Map;

static final class Jdk21ResourceProperties.1
implements Comparator<ScenePropConfig> {
    final /* synthetic */ Map val$templateOrder;

    Jdk21ResourceProperties.1(Map map) {
        this.val$templateOrder = map;
    }

    @Override
    public int compare(ScenePropConfig scenePropConfig, ScenePropConfig scenePropConfig2) {
        return Integer.compare((Integer)this.val$templateOrder.get(Jdk21ResourceProperties.propertyKey(scenePropConfig.getPropName())), (Integer)this.val$templateOrder.get(Jdk21ResourceProperties.propertyKey(scenePropConfig2.getPropName())));
    }
}
