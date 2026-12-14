/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  com.lvmama.prism.common.entity.AbstractEntity
 *  com.lvmama.prism.common.entity.OpsBaseEntity
 *  com.lvmama.prism.common.entity.http.ResponseModel
 *  com.lvmama.prism.common.entity.http.ResponseModel$RESPONSE_CODE
 *  com.lvmama.prism.common.entity.http.ResponseObject
 *  com.lvmama.prism.common.entity.http.ResponseObject$RESPONSE_CODE
 *  com.lvmama.prism.common.entity.search.SearchOperator
 *  com.lvmama.prism.common.entity.search.Searchable
 *  com.lvmama.prism.common.inject.annotation.BaseComponent
 *  com.lvmama.prism.common.web.controller.BaseRestResCRUDController
 *  javax.servlet.http.HttpServletRequest
 *  javax.validation.Valid
 *  org.apache.commons.lang3.StringUtils
 *  org.apache.commons.logging.Log
 *  org.apache.commons.logging.LogFactory
 *  org.springframework.beans.factory.annotation.Autowired
 *  org.springframework.stereotype.Controller
 *  org.springframework.ui.Model
 *  org.springframework.web.bind.annotation.ModelAttribute
 *  org.springframework.web.bind.annotation.PathVariable
 *  org.springframework.web.bind.annotation.RequestMapping
 *  org.springframework.web.bind.annotation.RequestMethod
 *  org.springframework.web.bind.annotation.RequestParam
 *  org.springframework.web.bind.annotation.ResponseBody
 *  org.springframework.web.multipart.MultipartFile
 */
package com.lvmama.ops.deploy.controller;

import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.app.service.OpsAppService;
import com.lvmama.ops.deploy.entity.DeploysInfoParam;
import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.entity.OpsAppUploadModel;
import com.lvmama.ops.deploy.extra.AbstractOpsManageAppExecutor;
import com.lvmama.ops.deploy.extra.OpsAppDeployFacade;
import com.lvmama.ops.deploy.factory.AbstractOpsManageAppServiceFactory;
import com.lvmama.ops.deploy.service.OpsAppDeployListService;
import com.lvmama.ops.deploy.service.OpsAppDeployService;
import com.lvmama.ops.deploy.service.RemoteService;
import com.lvmama.ops.instance.properties.EnvTypes;
import com.lvmama.ops.utils.ExcelUtils;
import com.lvmama.ops.version.entity.OpsAppVersionEntity;
import com.lvmama.ops.version.service.OpsAppVersionService;
import com.lvmama.plugin.dubboflow.entity.AppStatus;
import com.lvmama.plugin.dubboflow.entity.AppType;
import com.lvmama.prism.common.entity.AbstractEntity;
import com.lvmama.prism.common.entity.OpsBaseEntity;
import com.lvmama.prism.common.entity.http.ResponseModel;
import com.lvmama.prism.common.entity.http.ResponseObject;
import com.lvmama.prism.common.entity.search.SearchOperator;
import com.lvmama.prism.common.entity.search.Searchable;
import com.lvmama.prism.common.inject.annotation.BaseComponent;
import com.lvmama.prism.common.web.controller.BaseRestResCRUDController;
import com.lvmama.prism.sys.user.entity.User;
import com.lvmama.prism.sys.user.web.bind.annotation.CurrentUser;
import com.lvmama.theone.build.entity.ToBuild;
import com.lvmama.theone.build.entity.ToPlan;
import com.lvmama.theone.build.entity.ToSceneResource;
import com.lvmama.theone.build.entity.ToVm;
import com.lvmama.theone.build.extra.PlanExecutor;
import com.lvmama.theone.build.extra.ResourceActionExecutor;
import com.lvmama.theone.build.service.SceneResourceService;
import com.lvmama.theone.build.service.ToPlanService;
import com.lvmama.theone.build.service.log.BuildLogService;
import com.lvmama.theone.build.util.StringUtil;
import com.lvmama.theone.build.util.UserUtil;
import com.lvmama.theone.build.vo.ResourceAndActionId;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import javax.validation.Valid;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.multipart.MultipartFile;

@Controller(value="opsAppDeployController")
@RequestMapping(value={"/ops/app/deploy"})
public class OpsAppDeployController
extends BaseRestResCRUDController<OpsAppDeployEntity, Long> {
    private static final Log logger = LogFactory.getLog(OpsAppDeployController.class);
    @Autowired
    @BaseComponent
    private OpsAppDeployService opsAppDeployService;
    @Autowired
    private OpsAppDeployFacade opsAppDeployFacade;
    @Autowired
    private OpsAppVersionService opsAppVersionService;
    @Autowired
    private RemoteService RemoteService;
    @Autowired
    private OpsAppService opsAppService;
    @Autowired
    private SceneResourceService sceneResourceService;
    @Autowired
    private ToPlanService toPlanService;
    @Autowired
    private BuildLogService buildLogService;
    @Autowired
    private OpsAppDeployListService opsAppDeployListService;
    @Autowired
    private PlanExecutor planExecutor;
    @Autowired
    private ResourceActionExecutor resourceActionExecutor;

    public OpsAppDeployController() {
        this.setResourceIdentity("devops:OpsProjects:deploy");
    }

    @RequestMapping(value={"deploy"}, method={RequestMethod.POST})
    @ResponseBody
    public String startDeploy(String deployIds, Long configId, Model model) {
        ResponseObject jdk21 = com.lvmama.ops.jdk21.Jdk21TestPlans.submit(deployIds, configId);
        if (jdk21 != null) {
            return ResponseObject.tojson((ResponseObject)jdk21);
        }
        ResponseObject obj = new ResponseObject();
        obj = this.opsAppDeployFacade.deployTest(deployIds, configId);
        return ResponseObject.tojson((ResponseObject)obj);
    }

    @RequestMapping(value={"deployTestAll"}, method={RequestMethod.POST})
    @ResponseBody
    public String deployTestAll(String configIds, Model model) {
        String[] configids;
        ResponseObject obj = new ResponseObject();
        if (StringUtil.isEmpty(configIds)) {
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
            obj.setMassage("\u53c2\u6570\u4e3a\u7a7a");
            return ResponseObject.tojson((ResponseObject)obj);
        }
        for (String configId : configids = configIds.split(",")) {
            obj = this.opsAppDeployFacade.deployTest(null, Long.parseLong(configId));
        }
        return ResponseObject.tojson((ResponseObject)obj);
    }

    @RequestMapping(value={"deployAllForProject"}, method={RequestMethod.POST})
    @ResponseBody
    public String deployAllForProject(Long projectId, String planName, String appTypes, Boolean ifRestart, Boolean ifDeploy, Model model) {
        ResponseObject obj = null;
        String[] typeAry = appTypes.split(",");
        ArrayList<AppType> appTypeList = new ArrayList<AppType>();
        for (String typeStr : typeAry) {
            appTypeList.add(AppType.getAppType(typeStr));
        }
        obj = this.opsAppDeployFacade.deployProject(projectId, planName, appTypeList, ifRestart, ifDeploy, false);
        return ResponseObject.tojson((ResponseObject)obj);
    }

    @RequestMapping(value={"deploySimulation"}, method={RequestMethod.POST})
    @ResponseBody
    public String deploySimulation(@CurrentUser User user, Long appId, Model model, String publishCode, String gitVersion) {
        ResponseObject obj = new ResponseObject();
        if (!this.isNullOrEmpty(gitVersion)) {
            this.updateGitVersion(appId, gitVersion.trim());
        }
        if ((obj = this.opsAppDeployFacade.deployAll(appId, EnvTypes.SIMULATION, publishCode, gitVersion, (Long)user.getId(), user.getUsername())).getCode() != null && !ResponseObject.RESPONSE_CODE.FAIL.getValue().equals(obj.getCode())) {
            this.opsAppDeployListService.deployListRecord(String.valueOf(appId), publishCode, gitVersion, super.getLoginUserName(), EnvTypes.SIMULATION.name());
        }
        return ResponseObject.tojson((ResponseObject)obj);
    }

    private void updateGitVersion(Long appId, String gitVersion) {
        OpsAppEntity app = (OpsAppEntity)this.opsAppService.findOne(appId);
        app.setDefaultContrVersionMasterName(gitVersion);
        this.opsAppService.update(app);
        Searchable searchable = Searchable.newSearchable();
        searchable.addSearchFilter("appId", SearchOperator.eq, (Object)appId);
        List<OpsAppDeployEntity> list = this.opsAppDeployService.findAllWithSort(searchable);
        if (list != null && list.size() > 0) {
            for (OpsAppDeployEntity opsAppDeploy : list) {
                this.opsAppDeployService.updateConfigurationProp(opsAppDeploy);
            }
        }
    }

    @RequestMapping(value={"{id}/update"}, method={RequestMethod.POST})
    @ResponseBody
    public String update(Model model, @Valid @ModelAttribute(value="m") OpsAppDeployEntity m) {
        String returnJson = super.update(model, m);
        m = (OpsAppDeployEntity)this.opsAppDeployService.findOne(m.getId());
        this.opsAppDeployService.updateConfigurationProp(m);
        return returnJson;
    }

    @RequestMapping(value={"deployAllSimulation"}, method={RequestMethod.POST})
    @ResponseBody
    public String deployAllSimulation(DeploysInfoParam param, Model model) {
        ResponseObject obj = new ResponseObject();
        if (param == null || param.getAppIds() == null) {
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
            obj.setMassage("\u53c2\u6570\u4e3a\u7a7a");
            return ResponseObject.tojson((ResponseObject)obj);
        }
        obj = this.opsAppDeployFacade.deployAllSimByPlan(param.getAppIds(), EnvTypes.SIMULATION, param.getPublishCode());
        String appids = "";
        for (Long appId : param.getAppIds()) {
            appids = appId + ",";
        }
        if (obj.getCode() != null && !ResponseObject.RESPONSE_CODE.FAIL.getValue().equals(obj.getCode())) {
            this.opsAppDeployListService.deployListRecord(appids, param.getPublishCode(), null, super.getLoginUserName(), EnvTypes.SIMULATION.name());
        }
        return ResponseObject.tojson((ResponseObject)obj);
    }

    @RequestMapping(value={"logAppByIp"}, method={RequestMethod.POST, RequestMethod.GET})
    @ResponseBody
    public String logAppByIp(Model model, String logDate, Long deployId) {
        ResponseObject obj = new ResponseObject();
        logger.info((Object)("logDate = " + logDate + ": deployId = " + deployId));
        obj = this.opsAppDeployFacade.logAppByIp(logDate, deployId);
        return ResponseObject.tojson((ResponseObject)obj);
    }

    @RequestMapping(value={"deployProduct"}, method={RequestMethod.POST})
    @ResponseBody
    public String deployProduct(Long appId, Model model, String appVersionCode) {
        ResponseObject obj = new ResponseObject();
        String publishCode = "";
        if (!StringUtils.isNotEmpty((CharSequence)appVersionCode)) {
            OpsAppVersionEntity version = this.opsAppVersionService.getOpsAppVersionByAppIdDesc(appId);
            if (version == null) {
                obj.setObj(null);
                obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
                obj.setMassage("\u4e0d\u5b58\u5728\u7248\u672c\u4fe1\u606f");
                return ResponseObject.tojson((ResponseObject)obj);
            }
            appVersionCode = version.getAppVersionCode();
            publishCode = version.getPublishCode();
        }
        if ((obj = this.opsAppDeployFacade.deployProduct(appId, EnvTypes.PRODUCT, appVersionCode)).getCode() != null && !ResponseObject.RESPONSE_CODE.FAIL.getValue().equals(obj.getCode())) {
            this.opsAppDeployListService.deployListRecord(String.valueOf(appId), publishCode, appVersionCode, super.getLoginUserName(), EnvTypes.PRODUCT.name());
        }
        return ResponseObject.tojson((ResponseObject)obj);
    }

    @RequestMapping(value={"deployAllProduct"}, method={RequestMethod.POST})
    @ResponseBody
    public String deployAllProduct(String appIds, Model model, String appVersionCode, String publishCode) {
        ResponseObject obj = new ResponseObject();
        if (StringUtil.isEmpty(appIds)) {
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
            obj.setMassage("\u53c2\u6570\u4e3a\u7a7a");
            return ResponseObject.tojson((ResponseObject)obj);
        }
        String[] appids = appIds.split(",");
        ArrayList<Long> appIdlist = new ArrayList<Long>();
        for (String appId : appids) {
            appIdlist.add(Long.parseLong(appId));
        }
        obj = this.opsAppDeployFacade.deployAllProduct(appIdlist, EnvTypes.PRODUCT, appVersionCode, publishCode);
        if (obj.getCode() != null && !ResponseObject.RESPONSE_CODE.FAIL.getValue().equals(obj.getCode())) {
            this.opsAppDeployListService.deployListRecord(appIds, publishCode, appVersionCode, super.getLoginUserName(), EnvTypes.PRODUCT.name());
        }
        return ResponseObject.tojson((ResponseObject)obj);
    }

    @RequestMapping(value={"start"}, method={RequestMethod.POST})
    @ResponseBody
    public String startApp(@RequestParam(value="deployIds") String deployIds, Model model) {
        ResponseObject obj = new ResponseObject();
        if (StringUtil.isEmpty(deployIds)) {
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
            obj.setMassage("\u53c2\u6570\u4e3a\u7a7a");
            return ResponseObject.tojson((ResponseObject)obj);
        }
        obj = this.opsAppDeployFacade.startApp(deployIds);
        return ResponseObject.tojson((ResponseObject)obj);
    }

    @RequestMapping(value={"startBySimple"}, method={RequestMethod.POST})
    @ResponseBody
    public String startBySimple(@RequestParam(value="deployId", required=false) String deployId, Model model) {
        String jdk21 = com.lvmama.ops.jdk21.Jdk21TestPlans.lifecycle(deployId, true);
        if (jdk21 != null) {
            return jdk21;
        }
        ResponseObject obj = new ResponseObject();
        Long singleDeployId = parseSingleDeployId(deployId);
        if (singleDeployId == null) {
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
            obj.setMassage((String)(StringUtil.isEmpty(deployId) ? "\u53c2\u6570\u4e3a\u7a7a" : "\u6240\u9009\u90e8\u7f72\u8bb0\u5f55\u65e0\u6548"));
            return ResponseObject.tojson((ResponseObject)obj);
        }
        obj = this.opsAppDeployFacade.startBySimple(singleDeployId);
        return ResponseObject.tojson((ResponseObject)obj);
    }

    private static Long parseSingleDeployId(String deployId) {
        if (StringUtil.isEmpty(deployId)) {
            return null;
        }
        String value = deployId.trim();
        return value.matches("[1-9][0-9]{0,17}") ? Long.valueOf(value) : null;
    }

    @RequestMapping(value={"startAll"}, method={RequestMethod.POST})
    @ResponseBody
    public String startAppAll(@RequestParam(value="deployIds") String deployIds, String publishCode, Model model) {
        ResponseObject obj = new ResponseObject();
        if (StringUtil.isEmpty(deployIds)) {
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
            obj.setMassage("\u53c2\u6570\u4e3a\u7a7a");
            return ResponseObject.tojson((ResponseObject)obj);
        }
        obj = this.opsAppDeployFacade.startAllApp(deployIds, publishCode);
        return ResponseObject.tojson((ResponseObject)obj);
    }

    @RequestMapping(value={"stopBySimple"}, method={RequestMethod.POST})
    @ResponseBody
    public String stopAppBySimple(@RequestParam(value="deployId", required=false) String deployId, Model model) {
        String jdk21 = com.lvmama.ops.jdk21.Jdk21TestPlans.lifecycle(deployId, false);
        if (jdk21 != null) {
            return jdk21;
        }
        ResponseObject obj = new ResponseObject();
        Long singleDeployId = parseSingleDeployId(deployId);
        if (singleDeployId == null) {
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
            obj.setMassage((String)(StringUtil.isEmpty(deployId) ? "\u53c2\u6570\u4e3a\u7a7a" : "\u6240\u9009\u90e8\u7f72\u8bb0\u5f55\u65e0\u6548"));
            return ResponseObject.tojson((ResponseObject)obj);
        }
        obj = this.opsAppDeployFacade.stopBySimple(singleDeployId);
        return ResponseObject.tojson((ResponseObject)obj);
    }

    @RequestMapping(value={"stop"}, method={RequestMethod.POST})
    @ResponseBody
    public String stopApp(@RequestParam(value="deployIds") String deployIds, Model model) {
        ResponseObject obj = new ResponseObject();
        obj = this.opsAppDeployFacade.opsAppDeployService.stopApp(deployIds, this.opsAppDeployFacade);
        return ResponseObject.tojson((ResponseObject)obj);
    }

    @RequestMapping(value={"deployStatus"}, method={RequestMethod.GET})
    @ResponseBody
    public String queryDeployStatus(@RequestParam(value="deployId") Long deployId, Model model) {
        ResponseObject response = new ResponseObject();
        OpsAppDeployEntity deploy = (OpsAppDeployEntity)this.opsAppDeployService.findOne(deployId);
        response.setObj((Object)deploy);
        return ResponseObject.tojson((ResponseObject)response);
    }

    @RequestMapping(value={"rsync"}, method={RequestMethod.POST})
    @ResponseBody
    public String rsync(Long appId, String envType, Model model) {
        ResponseObject response = new ResponseObject();
        this.opsAppDeployFacade.rsync(appId, envType);
        response.setObj(null);
        return ResponseObject.tojson((ResponseObject)response);
    }

    @RequestMapping(value={"rollback"}, method={RequestMethod.POST})
    @ResponseBody
    public String rollback(Long appId, String appVersionCode, String envType, Model model) {
        ResponseObject response = new ResponseObject();
        if (!StringUtils.isNotEmpty((CharSequence)appVersionCode)) {
            OpsAppVersionEntity version = this.opsAppVersionService.findSecondByAppIdOrderByCreateTimeDesc(appId);
            if (version == null) {
                response.setObj(null);
                response.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
                response.setMassage("\u4e0d\u5b58\u5728\u7248\u672c\u4fe1\u606f");
                return ResponseObject.tojson((ResponseObject)response);
            }
            appVersionCode = version.getAppVersionCode();
        }
        if ((response = this.opsAppDeployFacade.rollback(appId, envType, appVersionCode)).getCode() != null && !ResponseObject.RESPONSE_CODE.FAIL.getValue().equals(response.getCode())) {
            this.opsAppDeployListService.deployByApp(String.valueOf(appId), appVersionCode, super.getLoginUserName(), "ROLLBACK", envType, null);
        }
        return ResponseObject.tojson((ResponseObject)response);
    }

    @RequestMapping(value={"lastRollback"}, method={RequestMethod.POST})
    @ResponseBody
    public String lastRollback(Long appId, String appVersionCode, String envType, Model model) {
        ResponseObject response = new ResponseObject();
        if (!StringUtils.isNotEmpty((CharSequence)appVersionCode)) {
            response.setObj(null);
            response.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
            response.setMassage("\u4e0d\u5b58\u5728\u7248\u672c\u4fe1\u606f");
            return ResponseObject.tojson((ResponseObject)response);
        }
        OpsAppVersionEntity version = this.opsAppVersionService.findLastVersionByAppIdAndCode(appVersionCode);
        response = this.opsAppDeployFacade.rollback(appId, envType, appVersionCode = version.getAppVersionCode());
        if (response.getCode() != null && !ResponseObject.RESPONSE_CODE.FAIL.getValue().equals(response.getCode())) {
            this.opsAppDeployListService.deployByApp(String.valueOf(appId), appVersionCode, super.getLoginUserName(), "ROLLBACK", envType, null);
        }
        response.setObj(null);
        return ResponseObject.tojson((ResponseObject)response);
    }

    @RequestMapping(value={"uploadsim"}, method={RequestMethod.POST})
    @ResponseBody
    public String uploadsim(HttpServletRequest request, @RequestParam(value="isdeploy") String isdeploy, @RequestParam(value="file", required=false) MultipartFile file) {
        ResponseModel response = new ResponseModel();
        if (!file.isEmpty()) {
            try {
                List<String[]> strs = ExcelUtils.readExcel(file);
                HashMap<String, OpsAppUploadModel> map = new HashMap<String, OpsAppUploadModel>();
                ArrayList<String> appNamelist = new ArrayList<String>();
                this.convertUploadModel(map, appNamelist, strs);
                HashMap updatemap = new HashMap();
                HashMap<Serializable, OpsAppEntity> appMap = new HashMap<Serializable, OpsAppEntity>();
                ArrayList<Long> appIds = new ArrayList<Long>();
                List<OpsAppEntity> listapp = this.opsAppService.findByNameList(appNamelist);
                if (listapp != null && listapp.size() > 0) {
                    for (OpsAppEntity opsAppEntity : listapp) {
                        appIds.add((Long)opsAppEntity.getId());
                        appMap.put(opsAppEntity.getId(), opsAppEntity);
                        if (!map.containsKey(opsAppEntity.getAppName())) continue;
                        updatemap.put(opsAppEntity.getId(), map.get(opsAppEntity.getAppName()));
                        map.remove(opsAppEntity.getAppName());
                    }
                }
                for (OpsAppUploadModel m : map.values()) {
                    OpsAppEntity app = new OpsAppEntity();
                    app.setAppName(m.getAppName());
                    app.setAppType(this.checkContainer(m.getContainer()));
                    app.setCheckVersionLink(m.getCheckversionUrl());
                    app.setDefaultContrVersionMasterName("master");
                    app.setDefaultContrVersionType(m.getCodeType());
                    app.setDefaultContrVersionUrlMaster(m.getCodeUrl());
                    app.setDubboName(m.getDubboName());
                    app.setGoalOptions("clean install -Dmaven.test.skip=true");
                    app.setPu(m.getAppScope());
                    app.setJdkVersion(this.checkJdk(m.getJdkVersion()));
                    app.setRootPom(m.getRootPom());
                    app.setWebName(m.getWebName());
                    app.setIsSimInstallApp(m.getIsSimInstallApp());
                    app.setIsOnlineInstallApp(m.getIsOnlineInstallApp());
                    app.setHttpPort(m.getHttpPort());
                    app.setAppStatus(AppStatus.NORMAL.name());
                    app = this.opsAppService.save(app);
                    appIds.add((Long)app.getId());
                    appMap.put(app.getId(), app);
                }
                for (Object updatemapKey : updatemap.keySet()) {
                    Long appId = (Long)updatemapKey;
                    OpsAppUploadModel m = (OpsAppUploadModel)updatemap.get(appId);
                    OpsAppEntity app = new OpsAppEntity();
                    app.setId(appId);
                    app.setAppName(m.getAppName());
                    app.setAppType(this.checkContainer(m.getContainer()));
                    app.setCheckVersionLink(m.getCheckversionUrl());
                    app.setDefaultContrVersionMasterName("master");
                    app.setDefaultContrVersionType(m.getCodeType());
                    app.setDefaultContrVersionUrlMaster(m.getCodeUrl());
                    app.setDubboName(m.getDubboName());
                    app.setGoalOptions("clean install -Dmaven.test.skip=true");
                    app.setPu(m.getAppScope());
                    app.setJdkVersion(this.checkJdk(m.getJdkVersion()));
                    app.setRootPom(m.getRootPom());
                    app.setWebName(m.getWebName());
                    app.setIsSimInstallApp(m.getIsSimInstallApp());
                    app.setIsOnlineInstallApp(m.getIsOnlineInstallApp());
                    app.setHttpPort(m.getHttpPort());
                    app.setAppStatus(AppStatus.NORMAL.name());
                    this.opsAppService.update(app);
                    appIds.add((Long)app.getId());
                    appMap.put(app.getId(), app);
                }
                this.deleteSceneResource(appIds, EnvTypes.SIMULATION);
                logger.info((Object)("appMap size:" + appMap.size()));
                for (OpsAppEntity app : appMap.values()) {
                    logger.info((Object)("app is:" + app.getAppName()));
                    EnvTypes envType = EnvTypes.SIMULATION;
                    List<ToVm> vmList = this.RemoteService.queryRemoteVmList(EnvTypes.SIMULATION.name(), app.getAppName());
                    OpsAppVersionEntity version = null;
                    logger.info((Object)("vmList=:" + vmList + "app is:" + app.getAppName() + "-----"));
                    if (vmList == null || vmList.size() <= 0) continue;
                    logger.info((Object)("vmList size:" + vmList.size() + "app is:" + app.getAppName()));
                    version = this.opsAppDeployService.createAppVersion((Long)app.getId(), "", null, null, null);
                    List<OpsAppDeployEntity> deploys = new ArrayList<OpsAppDeployEntity>();
                    deploys = "true".equalsIgnoreCase(app.getIsSimInstallApp()) ? this.opsAppDeployFacade.deployCreateByVmList(vmList, (Long)version.getId(), app, envType, "1") : this.opsAppDeployFacade.deployCreateByVmListByImport(vmList, (Long)version.getId(), app, envType);
                    this.manageDeploy(deploys, app);
                }
            }
            catch (Exception e) {
                response.setCode(ResponseModel.RESPONSE_CODE.FAIL500.getValue());
                response.setIsSucess(Boolean.valueOf(false));
                response.setMassage(e.getLocalizedMessage());
            }
        }
        return ResponseModel.tojson((ResponseModel)response);
    }

    @RequestMapping(value={"uploadProduct"}, method={RequestMethod.POST})
    @ResponseBody
    public String uploadProduct(HttpServletRequest request, @RequestParam(value="isdeploy") String isdeploy, @RequestParam(value="file", required=false) MultipartFile file) {
        ResponseModel response = new ResponseModel();
        if (!file.isEmpty()) {
            try {
                List<String[]> strs = ExcelUtils.readExcel(file);
                HashMap<String, OpsAppUploadModel> map = new HashMap<String, OpsAppUploadModel>();
                ArrayList<String> appNamelist = new ArrayList<String>();
                this.convertUploadModel(map, appNamelist, strs);
                HashMap updatemap = new HashMap();
                HashMap<Serializable, OpsAppEntity> appMap = new HashMap<Serializable, OpsAppEntity>();
                ArrayList<Long> appIds = new ArrayList<Long>();
                List<OpsAppEntity> listapp = this.opsAppService.findByNameList(appNamelist);
                if (listapp != null && listapp.size() > 0) {
                    for (OpsAppEntity opsAppEntity : listapp) {
                        appIds.add((Long)opsAppEntity.getId());
                        appMap.put(opsAppEntity.getId(), opsAppEntity);
                        if (!map.containsKey(opsAppEntity.getAppName())) continue;
                        updatemap.put(opsAppEntity.getId(), map.get(opsAppEntity.getAppName()));
                        map.remove(opsAppEntity.getAppName());
                    }
                }
                for (OpsAppUploadModel m : map.values()) {
                    OpsAppEntity app = new OpsAppEntity();
                    app.setAppName(m.getAppName());
                    app.setAppType(this.checkContainer(m.getContainer()));
                    app.setCheckVersionLink(m.getCheckversionUrl());
                    app.setDefaultContrVersionMasterName("master");
                    app.setDefaultContrVersionType(m.getCodeType());
                    app.setDefaultContrVersionUrlMaster(m.getCodeUrl());
                    app.setDubboName(m.getDubboName());
                    app.setGoalOptions("clean install -Dmaven.test.skip=true");
                    app.setPu(m.getAppScope());
                    app.setJdkVersion(this.checkJdk(m.getJdkVersion()));
                    app.setRootPom(m.getRootPom());
                    app.setWebName(m.getWebName());
                    app.setIsSimInstallApp(m.getIsSimInstallApp());
                    app.setIsOnlineInstallApp(m.getIsOnlineInstallApp());
                    app.setHttpPort(m.getHttpPort());
                    app.setAppStatus(AppStatus.NORMAL.name());
                    app = this.opsAppService.save(app);
                    appIds.add((Long)app.getId());
                    appMap.put(app.getId(), app);
                }
                for (Object updatemapKey : updatemap.keySet()) {
                    Long appId = (Long)updatemapKey;
                    OpsAppUploadModel m = (OpsAppUploadModel)updatemap.get(appId);
                    OpsAppEntity app = new OpsAppEntity();
                    app.setId(appId);
                    app.setAppName(m.getAppName());
                    app.setAppType(this.checkContainer(m.getContainer()));
                    app.setCheckVersionLink(m.getCheckversionUrl());
                    app.setDefaultContrVersionMasterName("master");
                    app.setDefaultContrVersionType(m.getCodeType());
                    app.setDefaultContrVersionUrlMaster(m.getCodeUrl());
                    app.setDubboName(m.getDubboName());
                    app.setGoalOptions("clean install -Dmaven.test.skip=true");
                    app.setPu(m.getAppScope());
                    app.setJdkVersion(this.checkJdk(m.getJdkVersion()));
                    app.setRootPom(m.getRootPom());
                    app.setWebName(m.getWebName());
                    app.setIsSimInstallApp(m.getIsSimInstallApp());
                    app.setIsOnlineInstallApp(m.getIsOnlineInstallApp());
                    app.setHttpPort(m.getHttpPort());
                    app.setAppStatus(AppStatus.NORMAL.name());
                    this.opsAppService.update(app);
                    appIds.add((Long)app.getId());
                    appMap.put(app.getId(), app);
                }
                this.deleteSceneResource(appIds, EnvTypes.PRODUCT);
                logger.info((Object)("appMap size:" + appMap.size()));
                for (OpsAppEntity app : appMap.values()) {
                    logger.info((Object)("app is:" + app.getAppName()));
                    OpsAppVersionEntity version = this.opsAppVersionService.getOpsAppVersionByAppIdDesc((Long)app.getId());
                    Long versionId = null;
                    if (version != null) {
                        versionId = (Long)version.getId();
                    }
                    EnvTypes envType = EnvTypes.PRODUCT;
                    List<ToVm> vmList = this.RemoteService.queryRemoteVmList(envType.name(), app.getAppName());
                    logger.info((Object)("vmList=:" + vmList + "app is:" + app.getAppName() + "-----"));
                    if (vmList == null || vmList.size() <= 0) continue;
                    logger.info((Object)("vmList size:" + vmList.size() + "app is:" + app.getAppName()));
                    if (version == null) {
                        version = this.opsAppDeployService.createAppVersion((Long)app.getId(), "", null, null, null);
                    }
                    List<OpsAppDeployEntity> deploysProduct = new ArrayList<OpsAppDeployEntity>();
                    deploysProduct = "true".equalsIgnoreCase(app.getIsOnlineInstallApp()) ? this.opsAppDeployFacade.deployCreateByVmList(vmList, versionId, app, envType, "1") : this.opsAppDeployFacade.deployCreateByVmListByImport(vmList, versionId, app, envType);
                    this.manageDeploy(deploysProduct, app);
                }
            }
            catch (Exception e) {
                response.setCode(ResponseModel.RESPONSE_CODE.FAIL500.getValue());
                response.setIsSucess(Boolean.valueOf(false));
                response.setMassage(e.getLocalizedMessage());
            }
        }
        return ResponseModel.tojson((ResponseModel)response);
    }

    private void deleteSceneResource(List<Long> appIds, EnvTypes envType) {
        Searchable searchable = Searchable.newSearchable();
        searchable.addSearchFilter("appId", SearchOperator.in, appIds);
        searchable.addSearchFilter("appEnv", SearchOperator.eq, (Object)envType.name());
        List<OpsAppDeployEntity> deploylist = this.opsAppDeployService.findAllWithNoPageNoSort(searchable);
        for (OpsAppDeployEntity opsAppDeployEntity : deploylist) {
            ToSceneResource sceneResource = (ToSceneResource)this.sceneResourceService.findOne(opsAppDeployEntity.getSeceneResourceId());
            if (sceneResource != null) {
                this.sceneResourceService.delete(sceneResource);
            }
            this.opsAppDeployService.delete(opsAppDeployEntity);
        }
    }

    private void convertUploadModel(Map<String, OpsAppUploadModel> map, List<String> appNamelist, List<String[]> strs) {
        OpsAppUploadModel model = null;
        for (String[] strings : strs) {
            model = new OpsAppUploadModel();
            model.setAppScope(strings[1]);
            model.setAppName(strings[2]);
            model.setDubboName(strings[3]);
            model.setWebName(strings[4]);
            model.setPuType(strings[5]);
            model.setLeader(strings[6]);
            model.setJdkVersion(strings[8]);
            model.setContainer(strings[9]);
            model.setCodeUrl(strings[10]);
            model.setRootPom(strings[11]);
            model.setCheckversionUrl(strings[12]);
            model.setHttpPort(strings[13]);
            model.setIsSimInstallApp(strings[14]);
            model.setIsOnlineInstallApp(strings[15]);
            if (model.getCodeUrl().contains("git")) {
                model.setCodeType("git");
            } else {
                model.setCodeType("svn");
            }
            map.put(model.getAppName(), model);
            appNamelist.add(model.getAppName());
        }
    }

    private void manageDeploy(List<OpsAppDeployEntity> deploysProduct, OpsAppEntity app) {
        for (OpsAppDeployEntity deploy : deploysProduct) {
            deploy.setHttpPort(app.getHttpPort());
            deploy.setWebName(app.getWebName());
            deploy.setIsOnlineInstallApp(Boolean.valueOf(app.getIsOnlineInstallApp()));
            deploy.setIsSimInstallApp(Boolean.valueOf(app.getIsSimInstallApp()));
            AbstractOpsManageAppExecutor manage = AbstractOpsManageAppServiceFactory.getAbstractManageAppService(deploy);
            manage.setRsyncScenceSourceIds("");
            manage.setOpsAppDeployService(this.opsAppDeployService);
            manage.createScene();
            manage.createVm();
            manage.createSceneResource();
            manage.setProp();
            manage.updateConfig();
        }
    }

    private String checkContainer(String container) {
        if ("spring-boot".equalsIgnoreCase(container)) {
            return "app";
        }
        if ("tomcat".equalsIgnoreCase(container)) {
            return "war";
        }
        if ("tomcat8".equalsIgnoreCase(container)) {
            return "war8";
        }
        return "\u65e0";
    }

    private String checkJdk(String jdkversion) {
        if (!StringUtils.isNotEmpty((CharSequence)jdkversion)) {
            return "JDK17";
        }
        if (jdkversion.contains("1.7")) {
            return "JDK17";
        }
        if (jdkversion.contains("1.8")) {
            return "JDK18";
        }
        if (jdkversion.contains("1.6")) {
            return "JDK16";
        }
        return "JDK17";
    }

    @RequestMapping(value={"deploySimulationByDeployId"}, method={RequestMethod.POST})
    @ResponseBody
    public String deploySimulationByDeployId(@CurrentUser User user, Long deployId, Long appId, String gitVersion) {
        ResponseObject obj = new ResponseObject();
        if (!this.isNullOrEmpty(gitVersion)) {
            this.updateGitVersion(appId, gitVersion.trim());
        }
        if ((obj = this.opsAppDeployFacade.deploySimulationByDeployId(deployId, appId, EnvTypes.SIMULATION, gitVersion, (Long)user.getId(), user.getUsername())).getCode() != null && !ResponseObject.RESPONSE_CODE.FAIL.getValue().equals(obj.getCode())) {
            this.opsAppDeployListService.deployByApp(String.valueOf(appId), gitVersion, user.getUsername(), "APP_DEPLOY", EnvTypes.SIMULATION.name(), deployId);
        }
        return ResponseObject.tojson((ResponseObject)obj);
    }

    @RequestMapping(value={"deployProductByDeployId"}, method={RequestMethod.POST})
    @ResponseBody
    public String deployProductByDeployId(@CurrentUser User user, Long appId, Long deployId, String appVersionCode) {
        ResponseObject obj = new ResponseObject();
        OpsAppVersionEntity version = null;
        version = StringUtils.isNotEmpty((CharSequence)appVersionCode) ? this.opsAppVersionService.findByAppVersionCode(appVersionCode) : this.opsAppVersionService.getOpsAppVersionByAppIdDesc(appId);
        if (version == null) {
            obj.setObj(null);
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
            obj.setMassage("\u4e0d\u5b58\u5728\u7248\u672c\u4fe1\u606f");
            return ResponseObject.tojson((ResponseObject)obj);
        }
        appVersionCode = version.getAppVersionCode();
        obj = this.opsAppDeployFacade.deployProductByDeployId(appId, EnvTypes.PRODUCT, appVersionCode, deployId, "product", (Long)user.getId(), user.getUsername());
        if (obj.getCode() != null && !ResponseObject.RESPONSE_CODE.FAIL.getValue().equals(obj.getCode())) {
            this.opsAppDeployListService.deployByApp(String.valueOf(appId), appVersionCode, user.getUsername(), "APP_DEPLOY", EnvTypes.PRODUCT.name(), deployId);
        }
        return ResponseObject.tojson((ResponseObject)obj);
    }

    @RequestMapping(value={"searchPlan"}, method={RequestMethod.GET})
    public String searchLog(Long sceneId, Long objectId, String objectType, Model model) {
        ToPlan toplan = this.toPlanService.findBySceneIdAndObjectIdAndObjectType(sceneId, objectId, objectType);
        if (toplan == null) {
            return "/build/null";
        }
        List<ToBuild> buildList = this.buildLogService.findBuildListByPlanIdOrderByIdDesc((Long)toplan.getId());
        if (buildList == null || buildList.size() == 0) {
            return "/build/null";
        }
        model.addAttribute("planId", (Object)toplan.getId());
        model.addAttribute("planName", (Object)toplan.getPlanName());
        model.addAttribute("buildList", buildList);
        return "/build/planRunHistory";
    }

    @RequestMapping(value={"searchPlandetail"}, method={RequestMethod.GET})
    public String searchDetailLog(Long sceneId, Long objectId, String objectType, Model model) {
        ToPlan toplan = this.toPlanService.findBySceneIdAndObjectIdAndObjectType(sceneId, objectId, objectType);
        if (toplan == null) {
            return "/build/null";
        }
        List<ToBuild> buildList = this.buildLogService.findBuildListByPlanIdOrderByIdDesc((Long)toplan.getId());
        model.addAttribute("planId", (Object)toplan.getId());
        model.addAttribute("planName", (Object)toplan.getPlanName());
        model.addAttribute("buildList", buildList);
        if (buildList != null && buildList.size() > 0) {
            String url = "forward:/build/" + toplan.getId() + "/" + buildList.get(0).getId() + "/planRunDetail";
            return url;
        }
        return "/build/null";
    }

    private boolean isNullOrEmpty(String str) {
        return str == null || "".equals(str.trim());
    }

    @RequestMapping(value={"plan/{planId}/trigger"})
    @ResponseBody
    public String trigger(@PathVariable(value="planId") Long planId, @RequestParam(value="buildId", required=false) Long buildId, @RequestParam(value="resourceId", required=false) Long resourceId, @RequestParam(value="actionTypeId", required=false) Long actionTypeId) {
        ToBuild toBuild = this.buildLogService.findBuildLog(buildId);
        List<ResourceAndActionId> resourceAndActionIdList = this.toPlanService.convertFromPlanContent(toBuild.getDescription());
        for (ResourceAndActionId resourceAndActionId : resourceAndActionIdList) {
            if (resourceAndActionId.getSceneResourceId() != null && resourceAndActionId.getSceneResourceId() == -99L) continue;
            OpsAppDeployEntity opsAppDeploy = this.opsAppDeployService.findBySeceneResourceId(resourceAndActionId.getSceneResourceId());
            if (opsAppDeploy == null) {
                opsAppDeploy = com.lvmama.ops.jdk21.Jdk21TestPlans.findDeployForJdk21Resource(resourceAndActionId.getSceneResourceId());
            }
            if (opsAppDeploy == null) {
                return "\u8d44\u6e90\u672a\u627e\u5230 scene resource Id=" + resourceAndActionId.getSceneResourceId();
            }
            if (this.opsAppDeployFacade.isPermitted(opsAppDeploy, false)) continue;
            OpsAppEntity opsAppEntity = (OpsAppEntity)this.opsAppService.findOne(opsAppDeploy.getAppId());
            return "\u4f60\u7684\u6743\u9650\u4e0d\u591f\uff0c\u8bf7\u8054\u7cfb\u7ba1\u7406\u5458\u6388\u6743\uff1aapp=" + opsAppEntity.getAppName() + ", env=" + opsAppDeploy.getAppEnv();
        }
        if (this.buildLogService.isPlanPending(planId)) {
            return "There is same plan running. Please don't submit duplicate action.";
        }
        if (buildId == null || resourceId == null || actionTypeId == null) {
            buildId = this.planExecutor.buildPlan(planId, UserUtil.getCurrentRequestUserId());
        } else {
            this.planExecutor.resumePlan(planId, UserUtil.getCurrentRequestUserId(), buildId, resourceId, actionTypeId);
        }
        return "Plan is triggered. Build ID is:" + String.valueOf(buildId);
    }

    @RequestMapping(value={"resource/{id}/trigger/{actionTypeId}"})
    @ResponseBody
    public String trigger(@PathVariable(value="id") Long id, @PathVariable(value="actionTypeId") Long actionTypeId, @RequestParam(value="buildId", required=false) Long buildId) {
        OpsAppDeployEntity opsAppDeploy = this.opsAppDeployService.findBySeceneResourceId(id);
        if (opsAppDeploy == null) {
            opsAppDeploy = com.lvmama.ops.jdk21.Jdk21TestPlans.findDeployForJdk21Resource(id);
        }
        if (opsAppDeploy == null) {
            return "\u8d44\u6e90\u672a\u627e\u5230 scene resource Id=" + id;
        }
        if (!this.opsAppDeployFacade.isPermitted(opsAppDeploy, false)) {
            OpsAppEntity opsAppEntity = (OpsAppEntity)this.opsAppService.findOne(opsAppDeploy.getAppId());
            return "\u4f60\u7684\u6743\u9650\u4e0d\u591f\uff0c\u8bf7\u8054\u7cfb\u7ba1\u7406\u5458\u6388\u6743\uff1aapp=" + opsAppEntity.getAppName() + ", env=" + opsAppDeploy.getAppEnv();
        }
        if (this.buildLogService.isResourceActionRunning(id, actionTypeId)) {
            return "There is same action running for this resource. Please don't submit duplicate action.";
        }
        if (buildId == null) {
            buildId = this.resourceActionExecutor.buildResource(id, actionTypeId, UserUtil.getCurrentRequestUserId());
        } else {
            this.resourceActionExecutor.buildResource(id, actionTypeId, UserUtil.getCurrentRequestUserId(), buildId);
        }
        return String.valueOf(buildId);
    }
}
