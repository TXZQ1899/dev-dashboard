/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  com.alibaba.fastjson.JSONObject
 *  com.lvmama.prism.common.entity.AbstractEntity
 *  org.apache.commons.lang3.StringUtils
 */
package com.lvmama.ops.deploy.extra;

import com.alibaba.fastjson.JSONObject;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.app.service.OpsAppService;
import com.lvmama.ops.deploy.delegator.OpsTheoneDelegator;
import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.enums.OpsEnums;
import com.lvmama.ops.deploy.service.OpsAppDeployService;
import com.lvmama.ops.deploy.service.RemoteService;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.ops.instance.properties.EnvTypes;
import com.lvmama.ops.instance.service.OpsAppInstanceConfigService;
import com.lvmama.ops.utils.SpringUtil;
import com.lvmama.ops.version.entity.OpsAppVersionEntity;
import com.lvmama.ops.version.service.OpsAppVersionService;
import com.lvmama.plugin.dubboflow.entity.ActionType;
import com.lvmama.plugin.dubboflow.entity.AppType;
import com.lvmama.plugin.dubboflow.entity.DeployStep;
import com.lvmama.prism.common.entity.AbstractEntity;
import com.lvmama.theone.build.constant.BuildStatus;
import com.lvmama.theone.build.constant.SceneType;
import com.lvmama.theone.build.entity.ToPlan;
import com.lvmama.theone.build.entity.ToScene;
import com.lvmama.theone.build.entity.ToSceneResource;
import com.lvmama.theone.build.entity.ToVm;
import com.lvmama.theone.build.extra.PlanExecutor;
import com.lvmama.theone.build.service.SceneResourceService;
import com.lvmama.theone.build.service.SceneService;
import com.lvmama.theone.build.service.ToPlanService;
import com.lvmama.theone.build.service.VMService;
import com.lvmama.theone.build.util.DBPropertyUtil;
import com.lvmama.theone.build.util.UserUtil;
import com.lvmama.theone.build.vo.ResourceAndActionId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import org.apache.commons.lang3.StringUtils;

public abstract class AbstractOpsManageAppExecutor {
    protected ToPlanService toPlanService;
    protected PlanExecutor planExecutor;
    protected Long resourceActionId;
    protected String rsyncScenceSourceIds;
    protected OpsAppDeployEntity deploy;
    protected OpsAppEntity app;
    protected OpsAppInstanceConfig config;
    protected OpsTheoneDelegator theoneDelegator;
    protected ToSceneResource toSceneResource;
    protected ToScene toScene;
    protected ToVm vm;
    protected RemoteService remote;
    protected SceneResourceService sceneResourceService;
    protected OpsAppInstanceConfigService opsAppInstanceConfigService;
    protected SceneService sceneService;
    protected OpsAppService opsAppService;
    protected VMService vmCfgService;
    protected OpsAppDeployService opsAppDeployService;
    protected OpsAppVersionService opsAppVersionService;
    protected List<String> actions = new ArrayList<String>();

    public AbstractOpsManageAppExecutor(OpsAppDeployEntity deploy) {
        this.deploy = deploy;
        this.opsAppDeployService = SpringUtil.getBean(OpsAppDeployService.class);
        this.theoneDelegator = SpringUtil.getBean(OpsTheoneDelegator.class);
        this.sceneService = SpringUtil.getBean(SceneService.class);
        this.opsAppService = SpringUtil.getBean(OpsAppService.class);
        this.planExecutor = SpringUtil.getBean(PlanExecutor.class);
        this.toPlanService = SpringUtil.getBean(ToPlanService.class);
        this.opsAppInstanceConfigService = SpringUtil.getBean(OpsAppInstanceConfigService.class);
        if (deploy.getConfigId() != null) {
            this.config = (OpsAppInstanceConfig)this.opsAppInstanceConfigService.findOne(deploy.getConfigId());
        }
        if (deploy.getAppId() != null) {
            this.app = (OpsAppEntity)this.opsAppService.findOne(deploy.getAppId());
        }
        this.sceneResourceService = SpringUtil.getBean(SceneResourceService.class);
        this.vmCfgService = SpringUtil.getBean(VMService.class);
        this.remote = SpringUtil.getBean(RemoteService.class);
        this.opsAppVersionService = SpringUtil.getBean(OpsAppVersionService.class);
        if (this.app != null) {
            this.resourceActionId = this.getResourceActionIdByEnvAndAppType(EnvTypes.getEnvTypes(deploy.getAppEnv()), AppType.getAppType(this.app.getAppType()));
        }
    }

    public void init() {
        if (this.deploy.getSceneId() != null) {
            this.toScene = (ToScene)this.sceneService.findOne(this.deploy.getSceneId());
        }
        if (this.deploy.getVmId() != null) {
            this.vm = (ToVm)this.vmCfgService.findOne(this.deploy.getVmId());
        }
        if (this.deploy.getSeceneResourceId() != null) {
            this.toSceneResource = (ToSceneResource)this.sceneResourceService.findOne(this.deploy.getSeceneResourceId());
        }
    }

    public void initConfigProp() {
    }

    public void start() {
        this.actions.add(ActionType.Start.getV().toString());
    }

    public void stop() {
        this.actions.add(ActionType.Stop.getV().toString());
    }

    public void deploy() {
    }

    public void deployAll() {
    }

    public void createScene() {
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv())) {
            this.toScene = this.remote.queryScene(EnvTypes.SIMULATION.name(), SceneType.SIMULATION.name());
        } else if (EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            this.toScene = this.remote.queryScene(EnvTypes.PRODUCT.name(), SceneType.PRODUCT.name());
        } else if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            this.toScene = this.remote.queryScene(EnvTypes.TEST.name(), SceneType.TEST.name());
        }
        if (this.toScene == null) {
            this.toScene = new ToScene();
            this.toScene.setCreateTime(new Date());
            this.toScene.setIsValid("Y");
            this.toScene.setSceneName(this.deploy.getAppEnv());
            if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv())) {
                this.toScene.setSceneType(SceneType.SIMULATION.name());
            } else if (EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
                this.toScene.setSceneType(SceneType.PRODUCT.name());
            } else if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
                this.toScene.setSceneType(SceneType.TEST.name());
            }
            this.sceneService.update((AbstractEntity)this.toScene);
        }
        this.deploy.setSceneId((Long)this.toScene.getId());
    }

    public void createVm() {
        this.vm = (ToVm)this.vmCfgService.findOne(this.deploy.getVmId());
        if (this.vm == null) {
            this.vm = new ToVm();
        }
    }

    public Long getResourceActionIdByEnvAndAppType(EnvTypes env, AppType appType) {
        if (AppType.War.name().equalsIgnoreCase(appType.name())) {
            return OpsEnums.WAR_ACTION_ID.getActionIdByEnv(env.name());
        }
        if (AppType.Lib.name().equalsIgnoreCase(appType.name())) {
            return OpsEnums.Lib_ACTION_ID.getActionIdByEnv(env.name());
        }
        if (AppType.App.name().equalsIgnoreCase(appType.name())) {
            return OpsEnums.APP_ACTION_ID.getActionIdByEnv(env.name());
        }
        if (AppType.node.name().equalsIgnoreCase(appType.name())) {
            return OpsEnums.NODEJS_ACTION_ID.getActionIdByEnv(env.name());
        }
        if (AppType.War8.name().equalsIgnoreCase(appType.name())) {
            return OpsEnums.WAR8_ACTION_ID.getActionIdByEnv(env.name());
        }
        if (AppType.H5.name().equalsIgnoreCase(appType.name())) {
            return OpsEnums.H5_ACTION_ID.getActionIdByEnv(env.name());
        }
        String idMapping = DBPropertyUtil.getProperty("RESOURCE_ID_MAPPING_" + appType.name() + "_" + env.name());
        return idMapping != null ? Long.valueOf(Long.parseLong(idMapping)) : null;
    }

    public void updateConfig() {
    }

    public void createSceneResource() {
    }

    public void createSceneResource(String resourceName) {
        if (this.app == null || this.app.getAppType() == null) {
            this.app = new OpsAppEntity();
            this.app.setAppType(this.deploy.getDeployType());
        }
        this.resourceActionId = this.getResourceActionIdByEnvAndAppType(EnvTypes.getEnvTypes(this.deploy.getAppEnv()), AppType.getAppType(this.app.getAppType()));
        this.toSceneResource = (ToSceneResource)this.sceneResourceService.findOne(this.deploy.getSeceneResourceId());
        if (this.toSceneResource == null) {
            this.toSceneResource = new ToSceneResource();
            this.toSceneResource.setResourceName(resourceName);
            this.toSceneResource.setSceneId((Long)this.toScene.getId());
            this.toSceneResource.setVmId((Long)this.vm.getId());
            this.toSceneResource.setResourceTypeId(this.resourceActionId);
            this.toSceneResource.setDescription("description");
            this.toSceneResource.setIsValid("Y");
            this.toSceneResource.setUpdateTime(new Date());
            this.toSceneResource.setCreateTime(new Date());
            this.toSceneResource = this.sceneResourceService.save(this.toSceneResource);
            this.deploy.setSeceneResourceId((Long)this.toSceneResource.getId());
        }
        this.deploy.setStep(DeployStep.CREATE_ENV.getV());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    public void checkStatus() {
        if (null != this.app.getCheckVersionLink() && !"".equals(this.app.getCheckVersionLink()) && !"\u65e0".equals(this.app.getCheckVersionLink())) {
            this.actions.add(ActionType.Status.getV().toString());
        }
    }

    public void setProp() {
    }

    public void installEnv() {
    }

    public void configEnv() {
    }

    public void uninstall() {
        this.theoneDelegator.uninstallEvn(this.deploy.getSceneId(), this.deploy.getSeceneResourceId());
        this.deploy.setStep(DeployStep.UNINSTALLED.getV());
        this.deploy.setAppLastDeployTime(new Date());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    public void shrinkageEvn() {
        this.actions.add(ActionType.PullOut.getV().toString());
        this.actions.add(ActionType.Stop.getV().toString());
        this.actions.add(ActionType.Uninstall.getV().toString());
    }

    public void updateVersion(Long versionId) {
        this.deploy.setAppVersionId(versionId);
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    public void rsync() {
    }

    public void rsyncCenter() {
    }

    public void install() {
    }

    public void pullOutLog() {
    }

    public void updateLogDate(String date) {
    }

    public void rollback(String appVersionCode) {
        if (!StringUtils.isNotEmpty((CharSequence)appVersionCode)) {
            return;
        }
        this.theoneDelegator.rsyncVersionCodeProp(appVersionCode, this.rsyncScenceSourceIds, this.resourceActionId);
        OpsAppVersionEntity entity = this.opsAppVersionService.findByAppVersionCode(appVersionCode);
        this.actions.add(ActionType.RsyncCenter.getV().toString());
        this.actions.add(ActionType.Rsync.getV().toString());
        this.deploy.setAppVersionId((Long)entity.getId());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    public void rsyncByVersionCode(String appVersionCode) {
        if (!StringUtils.isNotEmpty((CharSequence)appVersionCode)) {
            return;
        }
        this.theoneDelegator.rsyncVersionCodeProp(appVersionCode, this.rsyncScenceSourceIds, this.resourceActionId);
    }

    public void exec() {
        this.theoneDelegator.installEvnBatch(this.deploy.getSceneId(), this.deploy.getSeceneResourceId(), this.actions);
    }

    public String execTriggerStr(String plan) {
        if (this.actions.size() <= 0) {
            return null;
        }
        return this.theoneDelegator.batchActionAppend(this.deploy.getSeceneResourceId(), this.actions, plan, true);
    }

    public Long execStr(String execStr, Long objectId, String objectType) {
        return this.execStrByPlan(execStr, objectId, objectType, UserUtil.getCurrentRequestUserId());
    }

    public Long execStrByPlan(String execStr, Long objectId, String objectType, long userId) {
        ToPlan m = this.createUpdatePlan(execStr, objectId, objectType, this.deploy);
        Long exeBuildId = this.planExecutor.buildPlan((Long)m.getId(), userId);
        if ("app_type".equals(objectType) || "online_all_type".equals(objectType) || "project_type".equals(objectType)) {
            ArrayList<Long> resouceIdList = new ArrayList<Long>();
            List<ResourceAndActionId> resourceAndActionIdList = this.toPlanService.convertFromPlanContent(m.getPlanContent());
            for (ResourceAndActionId resourceAndActionId : resourceAndActionIdList) {
                if (resouceIdList.contains(resourceAndActionId.getSceneResourceId())) continue;
                resouceIdList.add(resourceAndActionId.getSceneResourceId());
            }
            for (Long resouceId : resouceIdList) {
                ToPlan resourcePlan;
                OpsAppDeployEntity opsAppDeployEntity = this.opsAppDeployService.findBySeceneResourceId(resouceId);
                if (opsAppDeployEntity == null || (resourcePlan = this.createUpdatePlan(execStr, (Long)opsAppDeployEntity.getId(), "deploy_type", opsAppDeployEntity)) == null) continue;
                this.planExecutor.createBuildLog((Long)resourcePlan.getId(), resourcePlan.getSceneId(), exeBuildId, BuildStatus.LINK);
            }
        }
        return exeBuildId;
    }

    public void execDeployStr(String execStr, Long objectId, String objectType) {
        this.execDeployStrPlan(execStr, objectId, objectType, 1L);
    }

    public void execDeployStrPlan(String execStr, Long objectId, String objectType, long userId) {
        ToPlan m = this.createUpdatePlan(execStr, objectId, objectType, this.deploy);
        this.planExecutor.buildPlan((Long)m.getId(), userId);
    }

    private ToPlan createUpdatePlan(String execStr, Long objectId, String objectType, OpsAppDeployEntity opsAppDeployEntity) {
        ToPlan m = this.toPlanService.findBySceneIdAndObjectIdAndObjectType(this.deploy.getSceneId(), objectId, objectType);
        if (m == null) {
            m = new ToPlan();
            m.setPlanContent(execStr);
            m.setPlanName(opsAppDeployEntity.getPlanName());
            m.setObjectId(objectId);
            m.setObjectType(objectType);
            m.setSceneId(opsAppDeployEntity.getSceneId());
            m.setCreateTime(new Date());
            m.setUpdateTime(new Date());
            this.toPlanService.save(m);
        } else {
            m.setPlanContent(execStr);
            m.setPlanName(opsAppDeployEntity.getPlanName());
            m.setObjectId(objectId);
            m.setSceneId(opsAppDeployEntity.getSceneId());
            m.setObjectType(objectType);
            m.setCreateTime(new Date());
            m.setUpdateTime(new Date());
            this.toPlanService.update((AbstractEntity)m);
        }
        return m;
    }

    public void callBack() {
        this.deploy.setStep(DeployStep.OK.getV());
        this.deploy.setAppstatus(OpsEnums.APP_STATUS.SUCCESS.getNum());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    public String sceneResourceStatus() {
        ToSceneResource toSceneResource = (ToSceneResource)this.sceneResourceService.findOne(this.deploy.getSeceneResourceId());
        if (toSceneResource != null) {
            return toSceneResource.getStatus();
        }
        return null;
    }

    public String getHttpDownLoadUrl(String envType) {
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv())) {
            return DBPropertyUtil.getProperty("SIMULATION");
        }
        if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            return DBPropertyUtil.getProperty("TEST");
        }
        if (EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            return DBPropertyUtil.getProperty("PRODUCT");
        }
        return "";
    }

    public OpsAppDeployService getOpsAppDeployService() {
        return this.opsAppDeployService;
    }

    public void setOpsAppDeployService(OpsAppDeployService opsAppDeployService) {
        this.opsAppDeployService = opsAppDeployService;
    }

    public OpsAppDeployEntity getDeploy() {
        return this.deploy;
    }

    public void setDeploy(OpsAppDeployEntity deploy) {
        this.deploy = deploy;
    }

    public OpsAppEntity getApp() {
        return this.app;
    }

    public void setApp(OpsAppEntity app) {
        this.app = app;
    }

    public OpsAppInstanceConfig getConfig() {
        return this.config;
    }

    public void setConfig(OpsAppInstanceConfig config) {
        this.config = config;
    }

    public String getRsyncScenceSourceIds() {
        return this.rsyncScenceSourceIds;
    }

    public void setRsyncScenceSourceIds(String rsyncScenceSourceIds) {
        this.rsyncScenceSourceIds = rsyncScenceSourceIds;
    }

    public static String getDpJobName(String appName, String env, String defaultJob) {
        String jenkinsJobKey;
        String jenkinsJobNameMappingStr = DBPropertyUtil.getProperty("jenkins_job_name_mapping", "{}");
        JSONObject jenkinsJobNameMapping = JSONObject.parseObject((String)jenkinsJobNameMappingStr);
        return jenkinsJobNameMapping.getString(jenkinsJobKey = appName + "_" + env) != null ? jenkinsJobNameMapping.getString(jenkinsJobKey) : defaultJob;
    }

    public static String getDpJobName(String appName, String appType, String env, String vcsType, String jdkType, Long deployId) {
        String fixNameKey;
        String jenkinsJobNameMappingStr = DBPropertyUtil.getProperty("jenkins_job_name_mapping", "{}");
        JSONObject jenkinsJobNameMapping = JSONObject.parseObject((String)jenkinsJobNameMappingStr);
        String jenkinsJobNameFixMappingStr = DBPropertyUtil.getProperty("jenkins_job_name_fix_mapping", "{}");
        JSONObject jenkinsJobNameFixMapping = JSONObject.parseObject((String)jenkinsJobNameFixMappingStr);
        if (jenkinsJobNameFixMapping.getString(fixNameKey = appName + "_" + env) != null) {
            return jenkinsJobNameFixMapping.getString(fixNameKey);
        }
        String jobName = DBPropertyUtil.getProperty("jenkins_job_name_prefix", "lv");
        if (jenkinsJobNameMapping.getString(appName) != null) {
            jobName = jenkinsJobNameMapping.getString(appName);
        }
        String jenkinsJobThread = DBPropertyUtil.getProperty("jenkins_job_thread", "3");
        if (DBPropertyUtil.getProperty("jenkins_job_thread_" + appType) != null) {
            jenkinsJobThread = DBPropertyUtil.getProperty("jenkins_job_thread_" + appType);
        }
        Long templeteIndex = deployId % (long)Integer.parseInt(jenkinsJobThread);
        jobName = jobName + "_" + appType + "_" + env + "_" + vcsType + "_" + templeteIndex + (jdkType != null ? "_" + jdkType : "");
        return jobName.toLowerCase();
    }
}
