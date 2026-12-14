/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.app.controller;

import com.alibaba.fastjson.JSON;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.app.entity.OpsAppResultRespone;
import com.lvmama.ops.app.service.OpsAppService;
import com.lvmama.ops.collection.enums.CollectionType;
import com.lvmama.ops.collection.service.OpsCollectionService;
import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.extra.GeneralJdk21;
import com.lvmama.ops.deploy.extra.Jdk21EnvironmentStatus;
import com.lvmama.ops.deploy.extra.Jdk21PhaseOne;
import com.lvmama.ops.deploy.extra.Jdk21Product;
import com.lvmama.ops.deploy.extra.Jdk21Simulation;
import com.lvmama.ops.deploy.extra.OpsAppDeployFacade;
import com.lvmama.ops.deploy.service.OpsAppDeployService;
import com.lvmama.ops.exception.DataFormatException;
import com.lvmama.ops.instance.properties.EnvTypes;
import com.lvmama.ops.utils.ExcelUtils;
import com.lvmama.plugin.dubboflow.entity.AppStatus;
import com.lvmama.plugin.dubboflow.entity.AppType;
import com.lvmama.prism.common.devops.entity.ResponseStatus;
import com.lvmama.prism.common.devops.service.ApplicationService;
import com.lvmama.prism.common.devops.service.CmdbLogService;
import com.lvmama.prism.common.entity.AbstractEntity;
import com.lvmama.prism.common.entity.OpsBaseEntity;
import com.lvmama.prism.common.entity.http.ResponseModel;
import com.lvmama.prism.common.entity.http.ResponseObject;
import com.lvmama.prism.common.entity.search.SearchOperator;
import com.lvmama.prism.common.entity.search.Searchable;
import com.lvmama.prism.common.inject.annotation.BaseComponent;
import com.lvmama.prism.common.web.bind.annotation.PageableDefaults;
import com.lvmama.prism.common.web.controller.BaseRestResCRUDController;
import com.lvmama.theone.build.entity.ToScene;
import com.lvmama.theone.build.service.SceneService;
import com.lvmama.theone.build.util.DBPropertyUtil;
import com.lvmama.theone.build.util.StringUtil;
import java.io.IOException;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.servlet.ServletInputStream;
import javax.servlet.http.HttpServletRequest;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.apache.shiro.authz.UnauthorizedException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller(value="opsApplicationController")
@RequestMapping(value={"/ops/app"})
public class OpsApplicationController
extends BaseRestResCRUDController<OpsAppEntity, Long> {
    private static final String ERRORMESSAGE_1 = "\u5fc5\u4f20\u5b57\u6bb5\u4e3a \u7a7a";
    private static final String MESSAGE_1 = "\u4e0d\u5141\u8bb8\u5220\u9664\uff0c\u5e94\u7528\u6302\u9760\u9879\u76ee\u5e94\u7528\u5b9e\u4f8b\uff0c\u8bf7\u5148\u5220\u9664\u9879\u76ee\u5e94\u7528\u5b9e\u4f8b";
    private static final Log logger = LogFactory.getLog(BaseRestResCRUDController.class);
    @Autowired
    @BaseComponent
    OpsAppService opsAppService;
    @Autowired
    SceneService sceneService;
    @Autowired
    private CmdbLogService cmdbLogService;
    @Autowired
    private ApplicationService applicationClientService;
    @Autowired
    private OpsAppDeployFacade opsAppDeployFacade;
    @Autowired
    private OpsAppDeployService opsAppDeployService;
    @Autowired
    private OpsCollectionService opsCollectionService;

    public OpsApplicationController() {
        this.setResourceIdentity("devops:OpsProjects:application");
    }

    @RequestMapping(value={"list"}, method={RequestMethod.GET})
    @PageableDefaults(sort={"id=desc"})
    @ResponseBody
    public String list(Searchable searchable, Model model) {
        String userName = super.getLoginUserName();
        ResponseObject response = new ResponseObject();
        searchable.addSearchFilter("appStatus", SearchOperator.eq, (Object)AppStatus.NORMAL.name());
        Page opsAppPage = this.baseService.findAll(searchable);
        for (OpsAppEntity ops : opsAppPage.getContent()) {
            boolean iscoll = this.opsCollectionService.isCollection(userName, (Long)ops.getId(), CollectionType.APP.name());
            ops.setIsCollection(iscoll);
        }
        response.setObj((Object)opsAppPage);
        return ResponseObject.tojson((ResponseObject)response);
    }

    @RequestMapping(value={"listWithoutCollection"}, method={RequestMethod.GET})
    @PageableDefaults(sort={"id=desc"})
    @ResponseBody
    public String listWithoutCollection(Searchable searchable, Model model) {
        ResponseObject response = new ResponseObject();
        searchable.addSearchFilter("appStatus", SearchOperator.eq, (Object)AppStatus.NORMAL.name());
        Page opsAppPage = this.baseService.findAll(searchable);
        response.setObj((Object)opsAppPage);
        return ResponseObject.tojson((ResponseObject)response);
    }

    @RequestMapping(value={"create"}, method={RequestMethod.POST})
    @ResponseBody
    public String create(Model model, OpsAppEntity m, BindingResult result, RedirectAttributes redirectAttributes, HttpServletRequest request) {
        String string;
        if (GeneralJdk21.enabled() && GeneralJdk21.selected(m.getJdkVersion())) {
            if (this.permissionList != null) {
                this.permissionList.assertHasCreatePermission();
            }
            if ((string = GeneralJdk21.applicationError(m, null)) != null) {
                return GeneralJdk21.failure(string);
            }
        }
        if (GeneralJdk21.enabled() && GeneralJdk21.selected(m.getJdkVersion())) {
            if (this.permissionList != null) {
                this.permissionList.assertHasCreatePermission();
            }
            if ((string = GeneralJdk21.applicationError(m, null)) != null) {
                return GeneralJdk21.failure(string);
            }
        }
        m.setJdkVersion(Jdk21PhaseOne.checkApplication(null, m.getAppName(), m.getAppType(), m.getJdkVersion(), true));
        ResponseModel response = new ResponseModel();
        try {
            if (this.permissionList != null) {
                this.permissionList.assertHasCreatePermission();
            }
            if (this.hasError((AbstractEntity)m, result)) {
                response.setCode(ResponseModel.RESPONSE_CODE.FAIL.getValue());
                response.setIsSucess(Boolean.valueOf(false));
                response.setMassage(ERRORMESSAGE_1);
                return ResponseModel.tojson((ResponseModel)response);
            }
            Searchable sc = Searchable.newSearchable();
            sc.addSearchFilter("appName", SearchOperator.eq, (Object)m.getAppName());
            List appEntities = this.baseService.findAllWithNoPageNoSort(sc);
            if (appEntities != null && appEntities.size() > 0) {
                throw new IllegalArgumentException();
            }
            if (StringUtil.isEmpty((String)m.getGoalOptions())) {
                if (AppType.node.name().equalsIgnoreCase(m.getAppType())) {
                    m.setGoalOptions("npm run build");
                } else if (AppType.H5.name().equalsIgnoreCase(m.getAppType())) {
                    m.setGoalOptions("/var/www/webapps/" + m.getAppName());
                } else {
                    m.setGoalOptions("clean install -Dmaven.test.skip=true");
                }
            }
            if (StringUtil.isEmpty((String)m.getRootPom()) && !AppType.node.name().equalsIgnoreCase(m.getAppType()) && !AppType.H5.name().equalsIgnoreCase(m.getAppType())) {
                m.setRootPom("pom.xml");
            }
            if (StringUtil.isEmpty((String)m.getJdkVersion())) {
                m.setJdkVersion("JDK17");
            }
            if (AppType.node.name().equalsIgnoreCase(m.getAppType()) || AppType.H5.name().equalsIgnoreCase(m.getAppType())) {
                if (StringUtil.isEmpty((String)m.getRootPom())) {
                    m.setRootPom("");
                } else if (m.getRootPom().endsWith("/")) {
                    m.setRootPom(m.getRootPom());
                } else {
                    m.setRootPom(m.getRootPom() + "/");
                }
            }
            m.setCreateTime(new Date());
            m.setCreateBy(this.getLoginUserName());
            m.setAppStatus(AppStatus.NORMAL.name());
            this.baseService.save((AbstractEntity)m);
            if (AppType.isApplication((String)m.getAppType()) || AppType.isMiddleWare((String)m.getDefaultContrVersionType())) {
                this.applicationClientService.addApplication(m.getAppName(), m.getCreateBy(), null);
            }
            try {
                this.cmdbLogService.logInfo(m.getId() + "", "app_type", m.getAppName() + "\u65b0\u589e", super.getLoginUserName());
            }
            catch (Exception e) {
                logger.error((Object)("====appId:" + m.getId()), (Throwable)e);
            }
        }
        catch (UnauthorizedException e) {
            response.setIsSucess(Boolean.valueOf(false));
            response.setMassage("\u60a8\u6ca1\u6709\u6743\u9650\u521b\u5efa\u5e94\u7528\uff0c\u8bf7\u8054\u7cfb\u9879\u76ee\u8d1f\u8d23\u4eba\uff01");
            response.setCode(ResponseModel.RESPONSE_CODE.FAIL401.getValue());
            response.setException(e.getMessage());
        }
        catch (IllegalArgumentException e) {
            response.setIsSucess(Boolean.valueOf(false));
            response.setException(e.getMessage());
            response.setCode(Integer.valueOf(510));
            response.setMassage("\u8be5\u5e94\u7528\u5df2\u5b58\u5728\uff0c\u65e0\u6cd5\u91cd\u65b0\u521b\u5efa\uff01");
        }
        catch (Exception e) {
            response.setIsSucess(Boolean.valueOf(false));
            response.setException(e.getMessage());
            response.setCode(ResponseModel.RESPONSE_CODE.FAIL500.getValue());
            response.setMassage(ResponseModel.RESPONSE_CODE.FAIL500.getMessage());
        }
        return ResponseModel.tojson((ResponseModel)response);
    }

    @RequestMapping(value={"createMiddleware"}, method={RequestMethod.POST})
    @ResponseBody
    public String createMiddleware(Model model, OpsAppEntity m, BindingResult result, RedirectAttributes redirectAttributes, HttpServletRequest request) {
        ResponseModel response = new ResponseModel();
        try {
            if (this.permissionList != null) {
                this.permissionList.assertHasCreatePermission();
            }
            Searchable sc = Searchable.newSearchable();
            sc.addSearchFilter("appName", SearchOperator.eq, (Object)m.getAppName());
            List appEntities = this.baseService.findAllWithNoPageNoSort(sc);
            if (appEntities != null && appEntities.size() > 0) {
                throw new IllegalArgumentException();
            }
            if (m.getAppMode() == null) {
                throw new DataFormatException();
            }
            m.setCreateTime(new Date());
            m.setCreateBy(this.getLoginUserName());
            m.setAppStatus(AppStatus.NORMAL.name());
            this.baseService.save((AbstractEntity)m);
            try {
                this.applicationClientService.addApplication(m.getAppName(), m.getCreateBy(), null);
                this.cmdbLogService.logInfo(m.getId() + "", "app_type", m.getAppName() + "\u65b0\u589e\u4e2d\u95f4\u4ef6", super.getLoginUserName());
            }
            catch (Exception e) {
                logger.error((Object)("====appId:" + m.getId()), (Throwable)e);
            }
        }
        catch (DataFormatException e) {
            response.setIsSucess(Boolean.valueOf(false));
            response.setMassage("\u683c\u5f0f\u5316\u4e0d\u5bf9\uff0c\u6216\u6709\u5fc5\u8981\u5b57\u6bb5\u4e3a\u7a7a\uff01");
            response.setCode(ResponseModel.RESPONSE_CODE.FAIL511.getValue());
            response.setException(e.getMessage());
        }
        catch (UnauthorizedException e) {
            response.setIsSucess(Boolean.valueOf(false));
            response.setMassage("\u60a8\u6ca1\u6709\u6743\u9650\u521b\u5efa\u4e2d\u95f4\u4ef6\uff0c\u8bf7\u8054\u7cfb\u9879\u76ee\u8d1f\u8d23\u4eba\uff01");
            response.setCode(ResponseModel.RESPONSE_CODE.FAIL401.getValue());
            response.setException(e.getMessage());
        }
        catch (IllegalArgumentException e) {
            response.setIsSucess(Boolean.valueOf(false));
            response.setException(e.getMessage());
            response.setCode(Integer.valueOf(510));
            response.setMassage("\u8be5\u4e2d\u95f4\u4ef6\u5df2\u5b58\u5728\uff0c\u65e0\u6cd5\u91cd\u65b0\u521b\u5efa\uff01");
        }
        catch (Exception e) {
            response.setIsSucess(Boolean.valueOf(false));
            response.setException(e.getMessage());
            response.setCode(ResponseModel.RESPONSE_CODE.FAIL500.getValue());
            response.setMassage(ResponseModel.RESPONSE_CODE.FAIL500.getMessage());
        }
        return ResponseModel.tojson((ResponseModel)response);
    }

    @RequestMapping(value={"{id}/delete"}, method={RequestMethod.POST})
    @ResponseBody
    public String delete(OpsAppEntity m, HttpServletRequest request) {
        ResponseModel response = new ResponseModel();
        try {
            String userName = super.getLoginUserName();
            if (!userName.equals("haofeifei") && !userName.equals("admin")) {
                response.setIsSucess(Boolean.valueOf(false));
                response.setMassage(ResponseModel.RESPONSE_CODE.FAIL401.getMessage());
                response.setCode(ResponseModel.RESPONSE_CODE.FAIL401.getValue());
                return ResponseModel.tojson((ResponseModel)response);
            }
            m = (OpsAppEntity)this.baseService.findOne(m.getId());
            try {
                this.cmdbLogService.logInfo(m.getId() + "", "app_type", m.getAppName() + "\u903b\u8f91\u5220\u9664", super.getLoginUserName());
            }
            catch (Exception e) {
                logger.error((Object)("====appId:" + m.getId()), (Throwable)e);
            }
            m.setAppStatus(AppStatus.DEL.name());
            this.baseService.update((AbstractEntity)m);
        }
        catch (UnauthorizedException e) {
            response.setIsSucess(Boolean.valueOf(false));
            response.setMassage(ResponseModel.RESPONSE_CODE.FAIL401.getMessage());
            response.setCode(ResponseModel.RESPONSE_CODE.FAIL401.getValue());
            response.setException(e.getMessage());
        }
        catch (Exception e) {
            response.setIsSucess(Boolean.valueOf(false));
            response.setException(e.getMessage());
            response.setCode(ResponseModel.RESPONSE_CODE.FAIL500.getValue());
            response.setMassage(ResponseModel.RESPONSE_CODE.FAIL500.getMessage());
        }
        return ResponseModel.tojson((ResponseModel)response);
    }

    public String update(Model model, OpsAppEntity m) {
        String string;
        String string2 = Jdk21Simulation.save(m, this.opsAppDeployFacade);
        if (string2 != null) {
            return string2;
        }
        if (GeneralJdk21.enabled() && GeneralJdk21.selected(m.getJdkVersion())) {
            string2 = GeneralJdk21.findApp(m.getId());
            if (string2 == null || !GeneralJdk21.allowed(m.getId(), true)) {
                return GeneralJdk21.failure("\u65e0\u5e94\u7528\u4fdd\u5b58\u6743\u9650");
            }
            string = GeneralJdk21.applicationError(m, (OpsAppEntity)string2);
            if (string != null) {
                return GeneralJdk21.failure(string);
            }
        }
        if (GeneralJdk21.enabled() && GeneralJdk21.selected(m.getJdkVersion())) {
            string2 = GeneralJdk21.findApp(m.getId());
            if (string2 == null || !GeneralJdk21.allowed((Object)m.getId(), (String)"PRODUCT", (OpsAppDeployFacade)this.opsAppDeployFacade)) {
                return GeneralJdk21.failure("\u65e0\u5e94\u7528\u4fdd\u5b58\u6743\u9650");
            }
            string = GeneralJdk21.applicationError(m, (OpsAppEntity)string2);
            if (string != null) {
                return GeneralJdk21.failure(string);
            }
        }
        m.setJdkVersion(Jdk21PhaseOne.checkApplication(m.getId(), m.getAppName(), m.getAppType(), m.getJdkVersion(), false));
        ResponseModel response = new ResponseModel();
        OpsAppEntity app = (OpsAppEntity)this.baseService.findOne(m.getId());
        OpsAppDeployEntity opsDeploy = new OpsAppDeployEntity();
        opsDeploy.setAppId((Long)app.getId());
        opsDeploy.setAppEnv("PRODUCT");
        if (!this.opsAppDeployFacade.isPermitted(opsDeploy, false)) {
            return "\u4f60\u6ca1\u6709 " + app.getAppName() + " \u7ba1\u7406\u6743\u9650";
        }
        if (AppType.isApplication((String)app.getAppType()) || AppType.isMiddleWare((String)app.getDefaultContrVersionType())) {
            String string3 = null;
            String string4 = this.getLoginUserName();
            String string5 = m.getAppName();
            String string6 = app.getAppName();
            ApplicationService applicationService = this.applicationClientService;
            ResponseStatus responseStatus = null;
            responseStatus = "app-api-jdk21-lab".equals(string6) ? null : applicationService.updateApplication(string6, string5, string4, string3);
        }
        if (AppType.MiddleWare.name().equalsIgnoreCase(app.getDefaultContrVersionType())) {
            Searchable sb = Searchable.newSearchable();
            sb.addSearchFilter("appId", SearchOperator.eq, (Object)m.getId());
            List opsAppDeployEntitylist = this.opsAppDeployService.findAllWithSort(sb);
            if (opsAppDeployEntitylist != null && opsAppDeployEntitylist.size() > 0) {
                if (!app.getAppMode().equals(m.getAppMode())) {
                    response.setIsSucess(Boolean.valueOf(false));
                    response.setMassage(app.getAppName() + "\u5f53\u524d\u5df2\u5b89\u88c5\u4e2d\u95f4\u4ef6\uff0c\u9700\u8981\u7f29\u5bb9\u624d\u53ef\u4ee5\u4fee\u6539\u6a21\u5f0f\uff01");
                    response.setCode(ResponseModel.RESPONSE_CODE.FAIL511.getValue());
                    logger.info((Object)(app.getAppName() + "\u5f53\u524d\u5df2\u5b89\u88c5\u4e2d\u95f4\u4ef6\uff0c\u9700\u8981\u7f29\u5bb9\u624d\u53ef\u4ee5\u4fee\u6539\u6a21\u5f0f\uff01"));
                    return ResponseModel.tojson((ResponseModel)response);
                }
                if (!app.getAppType().equals(m.getAppType())) {
                    response.setIsSucess(Boolean.valueOf(false));
                    response.setMassage(app.getAppName() + "\u5f53\u524d\u5df2\u5b89\u88c5\u4e2d\u95f4\u4ef6\uff0c\u9700\u8981\u7f29\u5bb9\u624d\u53ef\u4ee5\u4fee\u6539\u7c7b\u578b\uff01");
                    response.setCode(ResponseModel.RESPONSE_CODE.FAIL511.getValue());
                    logger.info((Object)(app.getAppName() + "\u5f53\u524d\u5df2\u5b89\u88c5\u4e2d\u95f4\u4ef6\uff0c\u9700\u8981\u7f29\u5bb9\u624d\u53ef\u4ee5\u4fee\u6539\u7c7b\u578b\uff01"));
                    return ResponseModel.tojson((ResponseModel)response);
                }
            }
        }
        super.update(model, (OpsBaseEntity)m);
        Searchable searchable = Searchable.newSearchable();
        searchable.addSearchFilter("appId", SearchOperator.eq, (Object)m.getId());
        List list = this.opsAppDeployService.findAllWithSort(searchable);
        if (list != null && list.size() > 0) {
            for (OpsAppDeployEntity opsAppDeploy : list) {
                if (EnvTypes.TEST.name().equalsIgnoreCase(opsAppDeploy.getAppEnv())) continue;
                this.opsAppDeployService.updateConfigurationProp(opsAppDeploy);
                if (Boolean.TRUE.equals(m.getNeedInstallPrd()) && EnvTypes.PRODUCT.name().equalsIgnoreCase(opsAppDeploy.getAppEnv())) {
                    opsAppDeploy.setNeedInstall(Long.valueOf(1L));
                    this.opsAppDeployService.save((AbstractEntity)opsAppDeploy);
                }
                if (!Boolean.TRUE.equals(m.getNeedInstallSim()) || !EnvTypes.SIMULATION.name().equalsIgnoreCase(opsAppDeploy.getAppEnv())) continue;
                opsAppDeploy.setNeedInstall(Long.valueOf(1L));
                this.opsAppDeployService.save((AbstractEntity)opsAppDeploy);
            }
        }
        try {
            this.cmdbLogService.logInfo(m.getId() + "", "app_type", app.getAppName() + "\u4fee\u6539\u524d:" + JSON.toJSONString((Object)app) + ",\u4fee\u6539\u540e:" + JSON.toJSONString((Object)m), super.getLoginUserName());
        }
        catch (Exception e) {
            logger.error((Object)("====appId:" + m.getId()), (Throwable)e);
        }
        return ResponseModel.tojson((ResponseModel)response);
    }

    /*
     * WARNING - Removed try catching itself - possible behaviour change.
     */
    @RequestMapping(value={"upload"}, method={RequestMethod.POST})
    @ResponseBody
    public String uploadFile(HttpServletRequest request, @RequestParam(value="file", required=false) MultipartFile file) {
        ResponseModel response = new ResponseModel();
        if (!file.isEmpty()) {
            try {
                List strs = ExcelUtils.readExcel((MultipartFile)file);
                ArrayList<String> appName = new ArrayList<String>();
                HashMap<String, OpsAppEntity> map = new HashMap<String, OpsAppEntity>();
                for (String[] str : strs) {
                    appName.add(str[0]);
                    OpsAppEntity app = new OpsAppEntity();
                    app.setAppName(str[0]);
                    app.setCheckVersionLink(str[1]);
                    app.setDefaultContrVersionUrlMaster(str[2]);
                    map.put(str[0], app);
                }
                Searchable searchable = Searchable.newSearchable();
                searchable.addSearchFilter("appName", SearchOperator.in, appName);
                List list = this.opsAppService.findAllWithNoPageNoSort(searchable);
                for (OpsAppEntity opsAppEntity : list) {
                    if (!map.containsKey(opsAppEntity.getAppName())) continue;
                    OpsAppEntity app = (OpsAppEntity)map.get(opsAppEntity.getAppName());
                    app.setId(opsAppEntity.getId());
                    app.setUpdateTime(new Date());
                }
                for (OpsAppEntity opsAppEntity : map.values()) {
                    if (opsAppEntity.getId() == null) {
                        opsAppEntity.setCreateTime(new Date());
                    }
                    this.baseService.update((AbstractEntity)opsAppEntity);
                }
            }
            catch (IOException e) {
                e.printStackTrace();
            }
            finally {
                try {
                    ServletInputStream input = request.getInputStream();
                    if (input != null) {
                        input.close();
                    }
                }
                catch (IOException e) {
                    e.printStackTrace();
                }
            }
        }
        return ResponseModel.tojson((ResponseModel)response);
    }

    /*
     * WARNING - void declaration
     */
    @RequestMapping(value={"list/app"}, method={RequestMethod.GET})
    @ResponseBody
    public ResponseObject listApp(Long appId, String envtype, Model model) {
        void var2_2;
        void var1_1;
        ResponseObject response = new ResponseObject();
        OpsAppResultRespone result = new OpsAppResultRespone();
        Searchable searchable = Searchable.newSearchable();
        searchable.addSearchFilter("sceneName", SearchOperator.eq, (Object)envtype);
        List list = this.sceneService.findAllWithNoPageNoSort(searchable);
        Long scenceId = 0L;
        if (list != null && list.size() > 0) {
            scenceId = (Long)((ToScene)list.get(0)).getId();
        }
        OpsAppEntity app = (OpsAppEntity)this.opsAppService.findOne((Serializable)appId);
        result.setAppEnv(envtype);
        result.setAppId(appId);
        result.setAppName(app.getAppName());
        result.setAppType(app.getAppType());
        result.setScenceId(scenceId);
        result.setVersionType(app.getDefaultContrVersionType());
        boolean iscoll = this.opsCollectionService.isCollection(super.getLoginUserName(), appId, CollectionType.APP.name());
        result.setCollection(iscoll);
        List deploys = this.opsAppDeployService.findByAppEnvAndAppIdOrderByBuildSeqAsc(envtype, appId);
        if (deploys != null && deploys.size() > 0) {
            List<Object> deployInfoList = new ArrayList();
            deployInfoList = this.opsAppDeployFacade.convertAppDeployToFrontInfo(envtype, app, deploys, true);
            result.setDeployList(deployInfoList);
            result.setSimFrozen(Boolean.valueOf(("Y".equals(DBPropertyUtil.getProperty((String)"deploy_task_sim_frozen", (String)"N")) || "Y".equals(DBPropertyUtil.getProperty((String)"deploy_task_submit_frozen", (String)"N"))) && ("," + DBPropertyUtil.getProperty((String)"deploy_task_ignore_apps", (String)"") + ",").indexOf("," + appId + ",") == -1));
            response.setObj((Object)result);
        }
        ResponseObject responseObject = response;
        ResponseObject responseObject2 = responseObject = Jdk21EnvironmentStatus.enrich(responseObject, (Long)var1_1, (String)var2_2);
        ResponseObject responseObject3 = responseObject2 = Jdk21Simulation.enrich(responseObject2, (Long)var1_1, (String)var2_2);
        responseObject3 = Jdk21Product.enrich(responseObject3, (Long)var1_1, (String)var2_2);
        return responseObject3;
    }

    @RequestMapping(value={"appVersion"}, method={RequestMethod.GET})
    @ResponseBody
    public String appVersion(Long appId) {
        ResponseObject response = new ResponseObject();
        OpsAppEntity opsAppEntity = (OpsAppEntity)this.opsAppService.findOne((Serializable)appId);
        if (opsAppEntity == null) {
            response.setIsSucess(Boolean.valueOf(false));
        } else {
            response.setObj((Object)opsAppEntity.getDefaultContrVersionMasterName());
        }
        return ResponseObject.tojson((ResponseObject)response);
    }

    @RequestMapping(value={"ajax/autocomplete"})
    @PageableDefaults(value=30)
    @ResponseBody
    public Set<Map<String, Object>> autocomplete(Searchable searchable, @RequestParam(value="term") String term) {
        return this.opsAppService.findIdAndNames(searchable, term);
    }
}
