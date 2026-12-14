/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.lvmama.theone.build.util.PropertyUtil;
import com.lvmama.theone.build.util.ZookeeperUtils;
import org.I0Itec.zkclient.exception.ZkNoNodeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class ServiceManageFacade {
    private static final Logger log = LoggerFactory.getLogger(ServiceManageFacade.class);
    ZookeeperUtils zookeeperUtils;

    public ServiceManageFacade() {
        String zkAddress = PropertyUtil.getProperty((String)"zookeeper.manager.address");
        this.zookeeperUtils = ZookeeperUtils.getInstance((String)zkAddress);
    }

    public void pullOut(String service, String ip) throws Exception {
        try {
            String key = "/dubbo/CommonConfiguration/SWITCH_OFFLINE_" + ip + "@" + service + "=true";
            boolean isSwitchOn = this.zookeeperUtils.exists(key);
            if (!isSwitchOn) {
                this.zookeeperUtils.create(key);
            }
        }
        catch (ZkNoNodeException e) {
            log.error(e.getMessage(), (Throwable)e);
            throw e;
        }
    }

    public void pushIn(String service, String ip) throws Exception {
        try {
            String key = "/dubbo/CommonConfiguration/SWITCH_OFFLINE_" + ip + "@" + service + "=true";
            boolean isSwitchOn = this.zookeeperUtils.exists(key);
            if (isSwitchOn) {
                this.zookeeperUtils.delete(key);
            }
        }
        catch (ZkNoNodeException e) {
            log.error(e.getMessage(), (Throwable)e);
            throw e;
        }
    }

    public static void main(String[] args) {
        for (int i = 0; i < 15; ++i) {
            System.out.println(i % 4);
        }
    }
}
