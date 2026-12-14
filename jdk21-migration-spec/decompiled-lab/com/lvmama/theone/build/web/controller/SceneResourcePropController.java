/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.theone.build.web.controller;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.deploy.extra.Jdk21ResourceProperties;
import com.lvmama.prism.common.entity.AbstractEntity;
import com.lvmama.prism.common.entity.search.SearchRequest;
import com.lvmama.prism.common.entity.search.Searchable;
import com.lvmama.prism.common.inject.annotation.BaseComponent;
import com.lvmama.prism.common.web.bind.annotation.PageableDefaults;
import com.lvmama.prism.common.web.controller.BaseCRUDController;
import com.lvmama.prism.sys.user.entity.User;
import com.lvmama.theone.build.constant.YesNo;
import com.lvmama.theone.build.entity.ToScene;
import com.lvmama.theone.build.entity.ToSceneResource;
import com.lvmama.theone.build.entity.ToSceneResourceProp;
import com.lvmama.theone.build.service.ResourcePropService;
import com.lvmama.theone.build.service.ResourcetypeService;
import com.lvmama.theone.build.service.SceneResourcePropService;
import com.lvmama.theone.build.service.SceneResourceService;
import com.lvmama.theone.build.service.SceneService;
import com.lvmama.theone.build.service.VMService;
import com.lvmama.theone.build.vo.ScenePropConfig;
import com.lvmama.theone.build.web.util.NameValueUtil;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import javax.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping(value={"/sceneResourceProp"})
public class SceneResourcePropController
extends BaseCRUDController<ToSceneResourceProp, Long> {
    @Autowired
    @BaseComponent
    private SceneResourcePropService sceneResourcePropService;
    @Autowired
    private SceneResourceService sceneResourceService;
    @Autowired
    private ResourcePropService resourcePropService;
    @Autowired
    private SceneService sceneService;
    @Autowired
    private ResourcetypeService resourceTypeService;
    @Autowired
    private VMService vmService;

    protected void setCommonData(Model model) {
        model.addAttribute("yesNoList", (Object)YesNo.list());
        HashMap<String, String> validParam = new HashMap<String, String>();
        validParam.put("isValid_eq", "Y");
        model.addAttribute("resourceList", (Object)NameValueUtil.fromResourceList((List)this.sceneResourceService.findAll((Searchable)new SearchRequest(validParam, new Sort(new Sort.Order[]{new Sort.Order(Sort.Direction.ASC, "RESOURCE_NAME")}))).getContent()));
        model.addAttribute("resourcePropList", (Object)NameValueUtil.fromResourcePropList((List)this.resourcePropService.findAll((Searchable)new SearchRequest(validParam, new Sort(new Sort.Order[]{new Sort.Order(Sort.Direction.ASC, "PROP_NAME")}))).getContent()));
    }

    @RequestMapping(method={RequestMethod.GET})
    @PageableDefaults(sort={"id=desc"})
    public String list(Searchable searchable, Model model) {
        if (this.permissionList != null) {
            this.permissionList.assertHasViewPermission();
        }
        model.addAttribute("page", (Object)this.baseService.findAll(searchable));
        this.setCommonData(model);
        return this.viewName("list");
    }

    @RequestMapping(value={"create"}, method={RequestMethod.POST})
    public String create(Model model, @Valid @ModelAttribute(value="m") ToSceneResourceProp m, BindingResult result, RedirectAttributes redirectAttributes) {
        Object user = RequestContextHolder.currentRequestAttributes().getAttribute("user", 0);
        if (user != null && user instanceof User) {
            m.setCreatorId((Long)((User)user).getId());
        }
        return super.create(model, (AbstractEntity)m, result, redirectAttributes);
    }

    @RequestMapping(value={"{id}/update"}, method={RequestMethod.POST})
    public String update(Model model, @Valid @ModelAttribute(value="m") ToSceneResourceProp m, BindingResult result, @RequestParam(value="BackURL", required=false) String backURL, RedirectAttributes redirectAttributes) {
        Object user = RequestContextHolder.currentRequestAttributes().getAttribute("user", 0);
        if (user != null && user instanceof User) {
            m.setUpdaterId((Long)((User)user).getId());
        }
        return super.update(model, (AbstractEntity)m, result, backURL, redirectAttributes);
    }

    @ResponseBody
    @RequestMapping(value={"getPropsBySceneResourceId"}, method={RequestMethod.GET})
    public Object getPropsBySceneResourceId(Long parentId) {
        ToSceneResource toSceneResource = (ToSceneResource)this.sceneResourceService.findOne((Serializable)parentId);
        if (toSceneResource == null) {
            return Collections.EMPTY_LIST;
        }
        Long resourceTypeId = toSceneResource.getResourceTypeId();
        HashMap<String, Object> param = new HashMap<String, Object>();
        param.put("isValid_eq", "Y");
        param.put("resourceTypeId_eq", resourceTypeId);
        List resourcePropList = this.resourcePropService.findAll((Searchable)new SearchRequest(param, new Sort(new Sort.Order[]{new Sort.Order(Sort.Direction.ASC, "PROP_NAME")}))).getContent();
        return NameValueUtil.fromResourcePropList((List)resourcePropList);
    }

    @ResponseBody
    @RequestMapping(value={"getPropsByResourceTypeId"}, method={RequestMethod.GET})
    public Object getPropsByResourceTypeId(Long parentId) {
        if (parentId == null) {
            return Collections.EMPTY_LIST;
        }
        HashMap<String, Object> param = new HashMap<String, Object>();
        param.put("isValid_eq", "Y");
        param.put("resourceTypeId_eq", parentId);
        List resourcePropList = this.resourcePropService.findAll((Searchable)new SearchRequest(param, new Sort(new Sort.Order[]{new Sort.Order(Sort.Direction.ASC, "PROP_NAME")}))).getContent();
        return NameValueUtil.fromResourcePropList((List)resourcePropList);
    }

    /*
     * WARNING - void declaration
     */
    @RequestMapping(value={"listConfigValue"}, method={RequestMethod.GET})
    public String listConfigValue(Model model, Long sceneResourceId) {
        void var1_1;
        void var2_2;
        if (this.permissionList != null) {
            this.permissionList.assertHasViewPermission();
        }
        model.addAttribute("scenePropConfigList", (Object)this.sceneResourcePropService.findConfigedPropList(sceneResourceId));
        ToSceneResource toSceneResource = (ToSceneResource)this.sceneResourceService.findOne((Serializable)sceneResourceId);
        if (toSceneResource != null) {
            model.addAttribute("sceneResourceName", (Object)toSceneResource.getResourceName());
            ToScene toScene = (ToScene)this.sceneService.findOne((Serializable)toSceneResource.getSceneId());
            if (toScene != null) {
                model.addAttribute("sceneName", (Object)toScene.getSceneName());
            }
        }
        model.addAttribute("sceneResourceId", (Object)sceneResourceId);
        this.setCommonData(model);
        String string = this.viewName("listConfigValue");
        void var9_6 = var2_2;
        void var8_7 = var1_1;
        Object var7_8 = null;
        Jdk21ResourceProperties.applyManagedParameterView((Model)var8_7, (Long)var9_6);
        return string;
    }

    @RequestMapping(value={"listSceneResourceAndProp"}, method={RequestMethod.GET})
    public String listSceneResourceAndProp(Model model, Long resourceId, Long propId, Long sceneId, Long sceneResourceId, Long vmId, String sceneResourceName) {
        if (this.permissionList != null) {
            this.permissionList.assertHasViewPermission();
        }
        if (resourceId != null && propId != null) {
            model.addAttribute("scenePropConfigList", (Object)this.sceneResourcePropService.findConfigedPropList(resourceId, propId, sceneId, sceneResourceId, vmId, sceneResourceName));
        } else {
            model.addAttribute("scenePropConfigList", new ArrayList());
        }
        model.addAttribute("resourceId", (Object)resourceId);
        model.addAttribute("propId", (Object)propId);
        model.addAttribute("sceneId", (Object)sceneId);
        model.addAttribute("sceneResourceId", (Object)sceneResourceId);
        model.addAttribute("yesNoList", (Object)YesNo.list());
        HashMap<String, String> param = new HashMap<String, String>();
        param.put("isValid_eq", "Y");
        model.addAttribute("resourceTypeList", (Object)NameValueUtil.fromResourceTypeList((List)this.resourceTypeService.findAll((Searchable)new SearchRequest(param)).getContent()));
        model.addAttribute("resourcePropList", (Object)NameValueUtil.fromResourcePropList((List)this.resourcePropService.findAll((Searchable)new SearchRequest(param)).getContent()));
        model.addAttribute("sceneList", (Object)NameValueUtil.fromSceneList((List)this.sceneService.findAll((Searchable)new SearchRequest(param)).getContent()));
        model.addAttribute("sceneResourceList", (Object)NameValueUtil.fromResourceList((List)this.sceneResourceService.findAll((Searchable)new SearchRequest(param)).getContent()));
        model.addAttribute("vmList", (Object)NameValueUtil.fromVmList((List)this.vmService.findAll((Searchable)new SearchRequest(param)).getContent()));
        return this.viewName("batchUpdatePropValue");
    }

    @RequestMapping(value={"updatePropValues"}, method={RequestMethod.POST})
    public String updatePropValues(Model model, @RequestBody List<JSONObject> scenePropConfigs) {
        if (this.permissionList != null) {
            this.permissionList.assertHasViewPermission();
        }
        Object user = RequestContextHolder.currentRequestAttributes().getAttribute("user", 0);
        ArrayList<ScenePropConfig> scenePropConfigList = new ArrayList<ScenePropConfig>();
        for (JSONObject jsonObject : scenePropConfigs) {
            ScenePropConfig scenePropConfig = (ScenePropConfig)JSONObject.toJavaObject((JSON)jsonObject, ScenePropConfig.class);
            if (user != null && user instanceof User) {
                if (scenePropConfig.getSceneResourcePropId() != null) {
                    scenePropConfig.setUpdaterId((Long)((User)user).getId());
                } else {
                    scenePropConfig.setCreatorId((Long)((User)user).getId());
                }
            }
            scenePropConfigList.add(scenePropConfig);
        }
        this.sceneResourcePropService.updatePropValues(scenePropConfigList);
        this.setCommonData(model);
        return "";
    }

    @RequestMapping(value={"batchUpdateSceneResource"}, method={RequestMethod.POST})
    public String batchUpdateSceneResource(Model model, @RequestBody List<JSONObject> scenePropConfigs) {
        if (this.permissionList != null) {
            this.permissionList.assertHasViewPermission();
        }
        Object user = RequestContextHolder.currentRequestAttributes().getAttribute("user", 0);
        ArrayList<ScenePropConfig> scenePropConfigList = new ArrayList<ScenePropConfig>();
        for (JSONObject jsonObject : scenePropConfigs) {
            ScenePropConfig scenePropConfig = (ScenePropConfig)JSONObject.toJavaObject((JSON)jsonObject, ScenePropConfig.class);
            if (user != null && user instanceof User) {
                if (scenePropConfig.getSceneResourcePropId() != null) {
                    scenePropConfig.setUpdaterId((Long)((User)user).getId());
                } else {
                    scenePropConfig.setCreatorId((Long)((User)user).getId());
                }
            }
            scenePropConfigList.add(scenePropConfig);
        }
        this.sceneResourcePropService.updatePropValues(scenePropConfigList);
        for (ScenePropConfig scenePropConfig : scenePropConfigList) {
            ToSceneResource toSceneResource = (ToSceneResource)this.sceneResourceService.findOne((Serializable)scenePropConfig.getSceneResourceId());
            if (toSceneResource == null) continue;
            toSceneResource.setVmId(scenePropConfig.getVmId());
            toSceneResource.setResourceName(scenePropConfig.getSceneResourceName());
            this.sceneResourceService.update((AbstractEntity)toSceneResource);
        }
        this.setCommonData(model);
        return "";
    }
}
