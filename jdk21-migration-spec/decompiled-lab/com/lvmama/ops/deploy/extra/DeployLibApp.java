/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.deploy.entity.DpParamsProps;
import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.extra.AbstractOpsManageAppExecutor;
import com.lvmama.ops.instance.properties.EnvTypes;
import com.lvmama.plugin.dubboflow.entity.ActionType;
import com.lvmama.plugin.dubboflow.entity.AppType;
import com.lvmama.plugin.dubboflow.entity.DeployStep;
import com.lvmama.prism.common.entity.AbstractEntity;
import com.lvmama.theone.build.util.DBPropertyUtil;
import java.util.Date;

public class DeployLibApp
extends AbstractOpsManageAppExecutor {
    public DeployLibApp(OpsAppDeployEntity deploy) {
        super(deploy);
        super.init();
    }

    @Override
    public void init() {
        this.deploy.setStep(DeployStep.CREATE_ENV.getV());
        this.deploy.setUpdateTime(new Date());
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
    public void deploy() {
        this.actions.add(ActionType.Deploy.getV().toString());
        this.deploy.setStep(DeployStep.DEPLOY_ENV.getV());
        this.deploy.setAppLastDeployTime(new Date());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void createSceneResource() {
        super.createSceneResource(this.deploy.getAppEnv() + "-" + this.app.getAppName() + "-Lib" + this.deploy.getId());
    }

    @Override
    public void setProp() {
        this.resourceActionId = this.getResourceActionIdByEnvAndAppType(EnvTypes.getEnvTypes((String)this.deploy.getAppEnv()), AppType.getAppType((String)this.app.getAppType()));
        DpParamsProps dpprops = new DpParamsProps();
        dpprops.setResourceActionId(this.resourceActionId);
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv())) {
            dpprops.setHttpInstallUrl(DBPropertyUtil.getProperty((String)"SIMULATION"));
        } else if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            dpprops.setHttpInstallUrl(DBPropertyUtil.getProperty((String)"TEST"));
        } else if (EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            dpprops.setHttpInstallUrl(DBPropertyUtil.getProperty((String)"PRODUCT"));
        }
        dpprops.setDpJobname(AbstractOpsManageAppExecutor.getDpJobName(this.app.getAppName(), this.app.getAppType(), this.deploy.getAppEnv(), this.app.getDefaultContrVersionType(), this.app.getJdkVersion(), (Long)this.deploy.getId()));
        dpprops.setJdkVersion(this.app.getJdkVersion());
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv())) {
            dpprops.setDeployId((Long)this.deploy.getId());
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
        } else if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            if (this.config == null) {
                return;
            }
            dpprops.setDeployId((Long)this.deploy.getId());
            dpprops.setAppName(this.config.getName());
            dpprops.setCurAppName(this.config.getName());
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
            dpprops.setOrder(Long.valueOf(Long.parseLong(this.config.getBuidSeq() + "")));
        } else if (EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            return;
        }
        this.theoneDelegator.initLibEnvProps(dpprops);
        this.deploy.setStep(DeployStep.PROPS_ENV.getV());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void installEnv() {
        this.actions.add(ActionType.Install.getV().toString());
        this.deploy.setStep(DeployStep.INSTALL_ENV.getV());
        this.deploy.setNeedInstall(Long.valueOf(0L));
        this.deploy.setAppLastDeployTime(new Date());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    public void installApp() {
        this.actions.add(ActionType.Install.getV().toString());
        this.deploy.setStep(DeployStep.DEPLOY_ENV.getV());
        this.deploy.setAppLastDeployTime(new Date());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void updateConfig() {
        this.resourceActionId = this.getResourceActionIdByEnvAndAppType(EnvTypes.getEnvTypes((String)this.deploy.getAppEnv()), AppType.getAppType((String)this.app.getAppType()));
        DpParamsProps dpprops = new DpParamsProps();
        dpprops.setResourceActionId(this.resourceActionId);
        dpprops.setServiceGroup(this.deploy.getServiceGroup());
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv())) {
            dpprops.setHttpInstallUrl(DBPropertyUtil.getProperty((String)"SIMULATION"));
        } else if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            dpprops.setHttpInstallUrl(DBPropertyUtil.getProperty((String)"TEST"));
        } else if (EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            dpprops.setHttpInstallUrl(DBPropertyUtil.getProperty((String)"PRODUCT"));
        }
        dpprops.setDpJobname(AbstractOpsManageAppExecutor.getDpJobName(this.app.getAppName(), this.app.getAppType(), this.deploy.getAppEnv(), this.app.getDefaultContrVersionType(), this.app.getJdkVersion(), (Long)this.deploy.getId()));
        dpprops.setJdkVersion(this.app.getJdkVersion());
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv())) {
            dpprops.setDeployId((Long)this.deploy.getId());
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
            dpprops.setOrder(Long.valueOf(0L));
        } else if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            if (this.config == null) {
                return;
            }
            dpprops.setDeployId((Long)this.deploy.getId());
            dpprops.setAppName(this.config.getName());
            dpprops.setCurAppName(this.config.getName());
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
            dpprops.setOrder(Long.valueOf(Long.parseLong(this.config.getBuidSeq() + "")));
        } else if (EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            // empty if block
        }
        this.theoneDelegator.updateLibConfigProps(dpprops);
        this.deploy.setStep(DeployStep.PROPS_ENV.getV());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }
}
