/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  com.google.common.base.Function
 *  com.google.common.collect.Lists
 *  com.google.common.collect.Maps
 *  com.google.common.collect.Sets
 *  com.lvmama.prism.common.entity.search.SearchOperator
 *  com.lvmama.prism.common.entity.search.Searchable
 *  com.lvmama.prism.common.inject.annotation.BaseComponent
 *  com.lvmama.prism.common.service.BaseService
 *  org.springframework.beans.factory.annotation.Autowired
 *  org.springframework.stereotype.Service
 */
package com.lvmama.ops.app.service;

import com.google.common.base.Function;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.collect.Sets;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.app.repository.OpsAppRepository;
import com.lvmama.plugin.dubboflow.entity.AppType;
import com.lvmama.prism.common.entity.search.SearchOperator;
import com.lvmama.prism.common.entity.search.Searchable;
import com.lvmama.prism.common.inject.annotation.BaseComponent;
import com.lvmama.prism.common.service.BaseService;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class OpsAppService
extends BaseService<OpsAppEntity, Long> {
    @Autowired
    @BaseComponent
    OpsAppRepository opsAppRepository;

    public Set<Map<String, Object>> findIdAndNames(Searchable searchable, String usernme) {
        searchable.addSearchFilter("appName", SearchOperator.like, (Object)usernme);
        List<String> appTypes = AppType.getListForAppType();
        searchable.addSearchFilter("appType", SearchOperator.in, appTypes);
        return Sets.newHashSet((Iterable)Lists.transform((List)this.findAll(searchable).getContent(), (Function)new Function<OpsAppEntity, Map<String, Object>>(){

            public Map<String, Object> apply(OpsAppEntity input) {
                HashMap data = Maps.newHashMap();
                data.put("label", input.getAppName());
                data.put("value", input.getId());
                return data;
            }
        }));
    }

    public OpsAppEntity findByName(String appName) {
        return this.opsAppRepository.findByName(appName);
    }

    public List<OpsAppEntity> findByNameList(List<String> appNameList) {
        return this.opsAppRepository.findByNameList(appNameList);
    }
}
