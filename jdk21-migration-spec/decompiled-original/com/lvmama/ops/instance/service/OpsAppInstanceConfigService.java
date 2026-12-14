/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  com.lvmama.prism.common.inject.annotation.BaseComponent
 *  com.lvmama.prism.common.service.BaseService
 *  org.springframework.beans.factory.annotation.Autowired
 *  org.springframework.stereotype.Service
 */
package com.lvmama.ops.instance.service;

import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.ops.instance.repository.OpsAppInstanceConfigRepository;
import com.lvmama.prism.common.inject.annotation.BaseComponent;
import com.lvmama.prism.common.service.BaseService;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class OpsAppInstanceConfigService
extends BaseService<OpsAppInstanceConfig, Long> {
    @Autowired
    @BaseComponent
    OpsAppInstanceConfigRepository opsAppInstanceConfigRepository;

    public List<OpsAppInstanceConfig> findByProjectId(Long projectId) {
        return this.opsAppInstanceConfigRepository.findByProjectId(projectId);
    }

    public List<OpsAppInstanceConfig> findByProjectIdAndAppType(Long projectId, String appType) {
        return this.opsAppInstanceConfigRepository.findByProjectIdAndAppType(projectId, appType);
    }

    public List<OpsAppInstanceConfig> findByProjectIdAndAppTypeInOrderByBuidSeqAsc(Long projectId, List<String> appTypes) {
        return this.opsAppInstanceConfigRepository.findByProjectIdAndAppTypeInOrderByBuidSeqAsc(projectId, appTypes);
    }

    public List<OpsAppInstanceConfig> findByAppId(Long appId) {
        return this.opsAppInstanceConfigRepository.findByAppId(appId);
    }
}
