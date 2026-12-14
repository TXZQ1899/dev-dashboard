/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.deploy.entity.DpParamsProps;
import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.entity.TomcatIntanllProps;
import com.lvmama.ops.deploy.extra.AbstractOpsManageAppExecutor;
import com.lvmama.ops.instance.properties.EnvTypes;
import com.lvmama.ops.version.entity.OpsAppVersionEntity;
import com.lvmama.plugin.dubboflow.entity.ActionType;
import com.lvmama.plugin.dubboflow.entity.AppType;
import com.lvmama.plugin.dubboflow.entity.DeployStep;
import com.lvmama.plugin.dubboflow.entity.TomcatProperty;
import com.lvmama.prism.common.entity.AbstractEntity;
import com.lvmama.theone.build.util.DBPropertyUtil;
import java.io.Serializable;
import java.util.Date;
import org.apache.commons.lang3.StringUtils;

public class DeployWarApp
extends AbstractOpsManageAppExecutor {
    public DeployWarApp(OpsAppDeployEntity deploy) {
        super(deploy);
        super.init();
    }

    @Override
    public void init() {
        this.deploy.setStep(DeployStep.CREATE_ENV.getV());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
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
    public void createSceneResource() {
        super.createSceneResource(this.deploy.getAppEnv() + "-" + this.app.getAppName() + "-War" + this.deploy.getId());
    }

    @Override
    public void setProp() {
        this.resourceActionId = this.getResourceActionIdByEnvAndAppType(EnvTypes.getEnvTypes((String)this.deploy.getAppEnv()), AppType.getAppType((String)this.app.getAppType()));
        TomcatIntanllProps props = new TomcatIntanllProps();
        props.setResourceActionId(this.resourceActionId);
        props.setAppName(this.app.getAppName());
        props.setDelegateName(this.app.getAppName());
        props.setDubboPort(Integer.valueOf(this.deploy.getId() + ""));
        props.setInstallPath("");
        props.setSceneResourceId((Long)this.toSceneResource.getId());
        props.setPort(Integer.valueOf(this.toSceneResource.getId() + ""));
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv())) {
            props.setInstallDirName(TomcatProperty.INSTALL_DIR_NAME.getValue() + props.getAppName());
            props.setHttpInstallUrl(DBPropertyUtil.getProperty((String)"SIMULATION"));
            if (StringUtils.isNotEmpty((CharSequence)this.deploy.getHttpPort())) {
                props.setPort(Integer.valueOf(this.deploy.getHttpPort()));
            }
            if (StringUtils.isNotEmpty((CharSequence)this.deploy.getWebName())) {
                props.setDelegateName(this.deploy.getWebName());
            }
        } else if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            props.setHttpInstallUrl(DBPropertyUtil.getProperty((String)"TEST"));
            props.setInstallDirName(String.valueOf(TomcatProperty.INSTALL_DIR_NAME.getValue() + props.getAppName() + "_" + props.getSceneResourceId()));
        } else if (EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            props.setHttpInstallUrl(DBPropertyUtil.getProperty((String)"PRODUCT"));
            props.setInstallDirName(TomcatProperty.INSTALL_DIR_NAME.getValue() + props.getAppName());
            if (StringUtils.isNotEmpty((CharSequence)this.deploy.getHttpPort())) {
                props.setPort(Integer.valueOf(this.deploy.getHttpPort()));
            }
            if (StringUtils.isNotEmpty((CharSequence)this.deploy.getWebName())) {
                props.setDelegateName(this.deploy.getWebName());
            }
        }
        this.theoneDelegator.replaceTomcatIntanllProps(props, Boolean.valueOf(true));
        DpParamsProps dpprops = new DpParamsProps();
        dpprops.setDeployId((Long)this.deploy.getId());
        dpprops.setEnvtype(this.deploy.getAppEnv());
        if (this.deploy.getAppVersionId() != null) {
            OpsAppVersionEntity entity = (OpsAppVersionEntity)this.opsAppVersionService.findOne((Serializable)this.deploy.getAppVersionId());
            dpprops.setVersionCode(entity.getAppVersionCode());
        }
        dpprops.setDpJobname(AbstractOpsManageAppExecutor.getDpJobName(this.app.getAppName(), this.app.getAppType(), this.deploy.getAppEnv(), this.app.getDefaultContrVersionType(), this.app.getJdkVersion(), (Long)this.deploy.getId()));
        dpprops.setResourceActionId(this.resourceActionId);
        dpprops.setJdkVersion(this.app.getJdkVersion());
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
            dpprops.setCheckVersion(this.app.getCheckVersionLink());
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
        } else if (EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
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
            dpprops.setCheckVersion(this.app.getCheckVersionLink());
        }
        this.theoneDelegator.initWarEnvParamsProps(dpprops);
        this.deploy.setIsImport("1");
        this.deploy.setStep(DeployStep.INSTALL_ENV.getV());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void installEnv() {
        this.actions.add(ActionType.Install.getV().toString());
        this.actions.add(ActionType.InstallFlume.getV().toString());
        this.deploy.setStep(DeployStep.INSTALL_ENV.getV());
        this.deploy.setAppLastDeployTime(new Date());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void configEnv() {
        this.actions.add(ActionType.Update.getV().toString());
        this.actions.add(ActionType.ConfigAnchor.getV().toString());
        this.deploy.setStep(DeployStep.CONFIG_ENV.getV());
        this.deploy.setAppLastDeployTime(new Date());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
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
    public void deploy() {
        if (StringUtils.isNotEmpty((CharSequence)this.rsyncScenceSourceIds) && this.deploy.getAppVersionId() != null) {
            OpsAppVersionEntity entity = (OpsAppVersionEntity)this.opsAppVersionService.findOne((Serializable)this.deploy.getAppVersionId());
            this.theoneDelegator.rsyncVersionCodeProp(entity.getAppVersionCode(), this.rsyncScenceSourceIds, this.resourceActionId);
        }
        this.actions.add(ActionType.Deploy.getV().toString());
        this.deploy.setStep(DeployStep.DEPLOY_ENV.getV());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    public void installApp() {
        this.actions.add(ActionType.Install.getV().toString());
        this.actions.add(ActionType.Update.getV().toString());
        this.actions.add(ActionType.InstallFlume.getV().toString());
        this.actions.add(ActionType.Deploy.getV().toString());
        this.actions.add(ActionType.Start.getV().toString());
        this.theoneDelegator.installEvnBatch(this.deploy.getSceneId(), this.deploy.getSeceneResourceId(), this.actions);
        this.deploy.setStep(DeployStep.DEPLOY_ENV.getV());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void updateConfig() {
        this.resourceActionId = this.getResourceActionIdByEnvAndAppType(EnvTypes.getEnvTypes((String)this.deploy.getAppEnv()), AppType.getAppType((String)this.app.getAppType()));
        DpParamsProps dpprops = new DpParamsProps();
        dpprops.setDeployId((Long)this.deploy.getId());
        dpprops.setEnvtype(this.deploy.getAppEnv());
        dpprops.setResourceActionId(this.resourceActionId);
        dpprops.setServiceGroup(this.deploy.getServiceGroup());
        if (this.deploy.getAppVersionId() != null) {
            OpsAppVersionEntity entity = (OpsAppVersionEntity)this.opsAppVersionService.findOne((Serializable)this.deploy.getAppVersionId());
            dpprops.setVersionCode(entity.getAppVersionCode());
        }
        dpprops.setDpJobname(AbstractOpsManageAppExecutor.getDpJobName(this.app.getAppName(), this.app.getAppType(), this.deploy.getAppEnv(), this.app.getDefaultContrVersionType(), this.app.getJdkVersion(), (Long)this.deploy.getId()));
        dpprops.setJdkVersion(this.app.getJdkVersion());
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
            dpprops.setSceneResourceId((Long)this.toSceneResource.getId());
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
        this.theoneDelegator.updateWarEnvParamsProps(dpprops);
        this.deploy.setStep(DeployStep.INSTALL_ENV.getV());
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
