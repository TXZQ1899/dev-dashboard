/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.deploy.entity.DpParamsProps;
import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.extra.AbstractOpsManageAppExecutor;
import com.lvmama.ops.deploy.extra.Jdk21Routing;
import com.lvmama.ops.instance.properties.EnvTypes;
import com.lvmama.ops.version.entity.OpsAppVersionEntity;
import com.lvmama.plugin.dubboflow.entity.ActionType;
import com.lvmama.plugin.dubboflow.entity.AppType;
import com.lvmama.plugin.dubboflow.entity.DeployStep;
import com.lvmama.prism.common.entity.AbstractEntity;
import com.lvmama.theone.build.util.DBPropertyUtil;
import java.io.Serializable;
import java.util.Date;
import org.apache.commons.lang3.StringUtils;

public class DeployJarApp
extends AbstractOpsManageAppExecutor {
    public DeployJarApp(OpsAppDeployEntity deploy) {
        super(deploy);
        super.init();
    }

    @Override
    public void deployAll() {
        this.createScene();
        this.createVm();
        this.createSceneResource();
        if (!"1".equals(this.deploy.getIsImport())) {
            this.setProp();
        }
        this.installApp();
        this.start();
    }

    @Override
    public void initConfigProp() {
        this.createScene();
        this.createVm();
        this.createSceneResource();
        if (!"1".equals(this.deploy.getIsImport())) {
            this.setProp();
        }
    }

    @Override
    public void createSceneResource() {
        super.createSceneResource(this.deploy.getAppEnv() + "-" + this.app.getAppName() + "-APP-" + this.deploy.getId());
    }

    @Override
    public void rsync() {
        this.actions.add(ActionType.Rsync.getV().toString());
        this.deploy.setStep(DeployStep.DEPLOY_ENV.getV());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void rsyncCenter() {
        this.actions.add(ActionType.RsyncCenter.getV().toString());
        this.deploy.setStep(DeployStep.DEPLOY_ENV.getV());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void updateConfig() {
        OpsAppVersionEntity entity;
        if (this.deploy != null) {
            Jdk21Routing.forbidExecution(this.deploy.getConfigId(), this.deploy.getAppId());
        }
        this.resourceActionId = this.getResourceActionIdByEnvAndAppType(EnvTypes.getEnvTypes((String)this.deploy.getAppEnv()), AppType.getAppType((String)this.app.getAppType()));
        DpParamsProps dpprops = new DpParamsProps();
        dpprops.setResourceActionId(this.resourceActionId);
        dpprops.setDeployId((Long)this.deploy.getId());
        dpprops.setEnvtype(this.deploy.getAppEnv());
        dpprops.setServiceGroup(this.deploy.getServiceGroup());
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv())) {
            dpprops.setHttpInstallUrl(DBPropertyUtil.getProperty((String)"SIMULATION"));
        } else if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            dpprops.setHttpInstallUrl(DBPropertyUtil.getProperty((String)"TEST"));
        } else if (EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            dpprops.setHttpInstallUrl(DBPropertyUtil.getProperty((String)"PRODUCT"));
        }
        if (this.deploy.getAppVersionId() != null && (entity = (OpsAppVersionEntity)this.opsAppVersionService.findOne((Serializable)this.deploy.getAppVersionId())) != null) {
            dpprops.setVersionCode(entity.getAppVersionCode());
        }
        OpsAppEntity opsAppEntity = this.app;
        String string = null;
        string = this.app != null && this.config != null && Jdk21Routing.resourceType(this.deploy.getAppEnv(), this.app.getAppType(), this.app.getId(), this.config.getId(), this.config.getJdkVersion()) != null ? "JDK21" : opsAppEntity.getJdkVersion();
        Long l = (Long)this.deploy.getId();
        String string2 = string;
        String string3 = this.app.getDefaultContrVersionType();
        String string4 = this.deploy.getAppEnv();
        String string5 = this.app.getAppType();
        string = this.app.getAppName();
        opsAppEntity = null;
        String string6 = null;
        string6 = this.app != null && this.config != null && Jdk21Routing.resourceType(this.deploy.getAppEnv(), this.app.getAppType(), this.app.getId(), this.config.getId(), this.config.getJdkVersion()) != null ? "JDK_21_Jar" : AbstractOpsManageAppExecutor.getDpJobName(string, string5, string4, string3, string2, l);
        dpprops.setDpJobname(string6);
        opsAppEntity = this.app;
        string = null;
        string = this.app != null && this.config != null && Jdk21Routing.resourceType(this.deploy.getAppEnv(), this.app.getAppType(), this.app.getId(), this.config.getId(), this.config.getJdkVersion()) != null ? "JDK21" : opsAppEntity.getJdkVersion();
        dpprops.setJdkVersion(string);
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv())) {
            dpprops.setAppId(Integer.valueOf(this.app.getId() + ""));
            dpprops.setAppName(this.app.getAppName());
            dpprops.setCurAppName(this.app.getAppName());
            dpprops.setGoalOptions(this.app.getGoalOptions());
            dpprops.setIp(this.vm.getIp());
            dpprops.setRootPom(this.app.getRootPom());
            dpprops.setProjectCode((Long)this.toScene.getId());
            dpprops.setProjectName(this.toScene.getSceneName());
            dpprops.setSceneResourceId(this.deploy.getSeceneResourceId());
            dpprops.setLastUpdateTime(this.deploy.getAppLastDeployTime());
            dpprops.setVersionControlName(this.app.getDefaultContrVersionMasterName());
            dpprops.setVersionControlType(this.app.getDefaultContrVersionType());
            dpprops.setVersionControlUrl(this.app.getDefaultContrVersionUrlMaster());
            dpprops.setOrder(Long.valueOf(1L));
            dpprops.setCheckVersion(this.app.getCheckVersionLink());
            dpprops.setWebName(this.app.getWebName());
            dpprops.setHttpPort(this.app.getHttpPort());
            dpprops.setHttpsPort(this.app.getHttpsPort());
            dpprops.setDubboPort(this.app.getDubboPort());
            dpprops.setJvm(this.app.getJvm());
            dpprops.setDubboName(this.app.getDubboName());
        } else if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            if (this.config == null) {
                return;
            }
            dpprops.setAppId(Integer.valueOf(this.app.getId() + ""));
            dpprops.setAppName(this.app.getAppName());
            dpprops.setCurAppName(this.app.getAppName());
            dpprops.setGoalOptions(this.config.getGoalOptions());
            dpprops.setIp(this.vm.getIp());
            dpprops.setRootPom(this.config.getRootPom());
            dpprops.setProjectCode(this.config.getProjectId());
            dpprops.setProjectName(this.toScene.getSceneName());
            dpprops.setSceneResourceId((Long)this.toSceneResource.getId());
            dpprops.setLastUpdateTime(this.deploy.getAppLastDeployTime());
            dpprops.setVersionControlName(this.config.getVersionControlName());
            dpprops.setVersionControlType(this.config.getVersionControlType());
            dpprops.setVersionControlUrl(this.config.getVersionControlUrl());
            dpprops.setCheckVersion(this.app.getCheckVersionLink());
            dpprops.setWebName(this.app.getWebName());
            dpprops.setHttpPort(this.app.getHttpPort());
            dpprops.setHttpsPort(this.app.getHttpsPort());
            dpprops.setDubboPort(this.app.getDubboPort());
            dpprops.setJvm(this.app.getJvm());
            dpprops.setDubboName(this.app.getDubboName());
        } else if (EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            dpprops.setAppId(Integer.valueOf(this.app.getId() + ""));
            dpprops.setAppName(this.app.getAppName());
            dpprops.setCurAppName(this.app.getAppName());
            dpprops.setGoalOptions(this.app.getGoalOptions());
            dpprops.setIp(this.vm.getIp());
            dpprops.setRootPom(this.app.getRootPom());
            dpprops.setProjectCode((Long)this.toScene.getId());
            dpprops.setProjectName(this.toScene.getSceneName());
            dpprops.setSceneResourceId(this.deploy.getSeceneResourceId());
            dpprops.setLastUpdateTime(this.deploy.getAppLastDeployTime());
            dpprops.setVersionControlName(this.app.getDefaultContrVersionMasterName());
            dpprops.setVersionControlType(this.app.getDefaultContrVersionType());
            dpprops.setVersionControlUrl(this.app.getDefaultContrVersionUrlMaster());
            dpprops.setCheckVersion(this.app.getCheckVersionLink());
            dpprops.setWebName(this.app.getWebName());
            dpprops.setHttpPort(this.app.getHttpPort());
            dpprops.setHttpsPort(this.app.getHttpsPort());
            dpprops.setDubboPort(this.app.getDubboPort());
            dpprops.setJvm(this.app.getJvm());
            dpprops.setDubboName(this.app.getDubboName());
        }
        this.theoneDelegator.updateAppEnvProps(dpprops);
        this.deploy.setStep(DeployStep.PROPS_ENV.getV());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void setProp() {
        if (this.deploy != null) {
            Jdk21Routing.forbidExecution(this.deploy.getConfigId(), this.deploy.getAppId());
        }
        this.resourceActionId = this.getResourceActionIdByEnvAndAppType(EnvTypes.getEnvTypes((String)this.deploy.getAppEnv()), AppType.getAppType((String)this.app.getAppType()));
        DpParamsProps dpprops = new DpParamsProps();
        dpprops.setResourceActionId(this.resourceActionId);
        dpprops.setDeployId((Long)this.deploy.getId());
        dpprops.setEnvtype(this.deploy.getAppEnv());
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv())) {
            dpprops.setHttpInstallUrl(DBPropertyUtil.getProperty((String)"SIMULATION"));
        } else if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            dpprops.setHttpInstallUrl(DBPropertyUtil.getProperty((String)"TEST"));
        } else if (EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            dpprops.setHttpInstallUrl(DBPropertyUtil.getProperty((String)"PRODUCT"));
        }
        dpprops.setSnapshot("-exec");
        if (this.deploy.getAppVersionId() != null) {
            OpsAppVersionEntity entity = (OpsAppVersionEntity)this.opsAppVersionService.findOne((Serializable)this.deploy.getAppVersionId());
            dpprops.setVersionCode(entity.getAppVersionCode());
        }
        if (StringUtils.isNotEmpty((CharSequence)this.deploy.getHttpPort())) {
            dpprops.setHttpPort(this.deploy.getHttpPort());
        }
        OpsAppEntity opsAppEntity = this.app;
        String string = null;
        string = this.app != null && this.config != null && Jdk21Routing.resourceType(this.deploy.getAppEnv(), this.app.getAppType(), this.app.getId(), this.config.getId(), this.config.getJdkVersion()) != null ? "JDK21" : opsAppEntity.getJdkVersion();
        Long l = (Long)this.deploy.getId();
        String string2 = string;
        String string3 = this.app.getDefaultContrVersionType();
        String string4 = this.deploy.getAppEnv();
        String string5 = this.app.getAppType();
        string = this.app.getAppName();
        opsAppEntity = null;
        String string6 = null;
        string6 = this.app != null && this.config != null && Jdk21Routing.resourceType(this.deploy.getAppEnv(), this.app.getAppType(), this.app.getId(), this.config.getId(), this.config.getJdkVersion()) != null ? "JDK_21_Jar" : AbstractOpsManageAppExecutor.getDpJobName(string, string5, string4, string3, string2, l);
        dpprops.setDpJobname(string6);
        opsAppEntity = this.app;
        string = null;
        string = this.app != null && this.config != null && Jdk21Routing.resourceType(this.deploy.getAppEnv(), this.app.getAppType(), this.app.getId(), this.config.getId(), this.config.getJdkVersion()) != null ? "JDK21" : opsAppEntity.getJdkVersion();
        dpprops.setJdkVersion(string);
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv())) {
            dpprops.setAppId(Integer.valueOf(this.app.getId() + ""));
            dpprops.setAppName(this.app.getAppName());
            dpprops.setCurAppName(this.app.getAppName());
            dpprops.setGoalOptions(this.app.getGoalOptions());
            dpprops.setIp(this.vm.getIp());
            dpprops.setRootPom(this.app.getRootPom());
            dpprops.setProjectCode((Long)this.toScene.getId());
            dpprops.setProjectName(this.toScene.getSceneName());
            dpprops.setSceneResourceId((Long)this.toSceneResource.getId());
            dpprops.setLastUpdateTime(this.deploy.getAppLastDeployTime());
            dpprops.setVersionControlName(this.app.getDefaultContrVersionMasterName());
            dpprops.setVersionControlType(this.app.getDefaultContrVersionType());
            dpprops.setVersionControlUrl(this.app.getDefaultContrVersionUrlMaster());
            dpprops.setOrder(Long.valueOf(1L));
            dpprops.setCheckVersion(this.app.getCheckVersionLink());
        } else if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            dpprops.setAppId(Integer.valueOf(this.app.getId() + ""));
            dpprops.setAppName(this.app.getAppName());
            dpprops.setCurAppName(this.app.getAppName());
            dpprops.setGoalOptions(this.config.getGoalOptions());
            dpprops.setIp(this.vm.getIp());
            dpprops.setRootPom(this.config.getRootPom());
            dpprops.setProjectCode(this.config.getProjectId());
            dpprops.setProjectName(this.toScene.getSceneName());
            dpprops.setSceneResourceId((Long)this.toSceneResource.getId());
            dpprops.setLastUpdateTime(this.deploy.getAppLastDeployTime());
            dpprops.setVersionControlName(this.config.getVersionControlName());
            dpprops.setVersionControlType(this.config.getVersionControlType());
            dpprops.setVersionControlUrl(this.config.getVersionControlUrl());
            dpprops.setCheckVersion(this.app.getCheckVersionLink());
            dpprops.setHttpPort(this.app.getHttpPort());
            dpprops.setHttpsPort(this.app.getHttpsPort());
        } else if (EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            dpprops.setAppId(Integer.valueOf(this.app.getId() + ""));
            dpprops.setAppName(this.app.getAppName());
            if (StringUtils.isNotEmpty((CharSequence)this.deploy.getWebName())) {
                dpprops.setAppName(this.deploy.getWebName());
            }
            dpprops.setCurAppName(this.app.getAppName());
            dpprops.setGoalOptions(this.app.getGoalOptions());
            dpprops.setIp(this.vm.getIp());
            dpprops.setRootPom(this.app.getRootPom());
            dpprops.setProjectCode((Long)this.toScene.getId());
            dpprops.setProjectName(this.toScene.getSceneName());
            dpprops.setSceneResourceId((Long)this.toSceneResource.getId());
            dpprops.setLastUpdateTime(this.deploy.getAppLastDeployTime());
            dpprops.setVersionControlName(this.app.getDefaultContrVersionMasterName());
            dpprops.setVersionControlType(this.app.getDefaultContrVersionType());
            dpprops.setVersionControlUrl(this.app.getDefaultContrVersionUrlMaster());
            dpprops.setCheckVersion(this.app.getCheckVersionLink());
        }
        this.theoneDelegator.initAppEnvProps(dpprops, Boolean.valueOf(true));
        this.deploy.setStep(DeployStep.PROPS_ENV.getV());
        this.deploy.setIsImport("1");
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void installEnv() {
        this.actions.add(ActionType.Install.getV().toString());
        this.actions.add(ActionType.InstallFlume.getV().toString());
        this.actions.add(ActionType.ConfigAnchor.getV().toString());
        this.deploy.setStep(DeployStep.INSTALL_ENV.getV());
        this.deploy.setAppLastDeployTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void configEnv() {
        this.actions.add(ActionType.Update.getV().toString());
        this.deploy.setStep(DeployStep.CONFIG_ENV.getV());
        this.deploy.setAppLastDeployTime(new Date());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void deploy() {
        if (StringUtils.isNotEmpty((CharSequence)this.rsyncScenceSourceIds) && this.deploy.getAppVersionId() != null) {
            OpsAppVersionEntity entity = (OpsAppVersionEntity)this.opsAppVersionService.findOne((Serializable)this.deploy.getAppVersionId());
            this.theoneDelegator.rsyncVersionCodeProp(entity.getAppVersionCode(), this.rsyncScenceSourceIds, this.resourceActionId);
        }
        this.actions.add(ActionType.Deploy.getV().toString());
        this.deploy.setStep(DeployStep.DEPLOY_ENV.getV());
        this.deploy.setAppLastDeployTime(new Date());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    public void installApp() {
        this.actions.add(ActionType.Install.getV().toString());
        this.actions.add(ActionType.Update.getV().toString());
        this.actions.add(ActionType.Deploy.getV().toString());
        this.actions.add(ActionType.Start.getV().toString());
        this.deploy.setStep(DeployStep.DEPLOY_ENV.getV());
        this.deploy.setAppLastDeployTime(new Date());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void pullOutLog() {
        this.actions.add(ActionType.PullOutLog.getV().toString());
        this.actions.add(ActionType.PullLogStatus.getV().toString());
    }

    @Override
    public void updateLogDate(String logDate) {
        this.resourceActionId = this.getResourceActionIdByEnvAndAppType(EnvTypes.getEnvTypes((String)this.deploy.getAppEnv()), AppType.getAppType((String)this.app.getAppType()));
        DpParamsProps dpprops = new DpParamsProps();
        dpprops.setDeployId((Long)this.deploy.getId());
        dpprops.setEnvtype(this.deploy.getAppEnv());
        dpprops.setSceneResourceId((Long)this.toSceneResource.getId());
        dpprops.setResourceActionId(this.resourceActionId);
        dpprops.setLogDate(logDate);
        this.theoneDelegator.updateLogDate(dpprops);
    }
}
