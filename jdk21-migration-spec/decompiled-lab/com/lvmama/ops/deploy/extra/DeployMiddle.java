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
import java.util.Date;

public class DeployMiddle
extends AbstractOpsManageAppExecutor {
    public DeployMiddle(OpsAppDeployEntity deploy) {
        super(deploy);
    }

    @Override
    public void init() {
        this.deploy.setStep(DeployStep.CREATE_ENV.getV());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void createSceneResource() {
        super.createSceneResource(this.deploy.getAppEnv() + "-" + this.app.getAppType() + "-" + this.deploy.getId());
    }

    @Override
    public void initConfigProp() {
        this.createVm();
        this.createScene();
        this.createSceneResource();
        if (!"1".equals(this.deploy.getIsImport())) {
            this.setProp();
        }
    }

    @Override
    public void installEnv() {
        this.actions.add(ActionType.Install.getV().toString());
        this.theoneDelegator.installEvnBatch(this.deploy.getSceneId(), this.deploy.getSeceneResourceId(), this.actions);
        this.deploy.setStep(DeployStep.INSTALL_ENV.getV());
        this.deploy.setAppLastDeployTime(new Date());
        this.deploy.setUpdateTime(new Date());
        this.deploy.setNeedInstall(Long.valueOf(0L));
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void deploy() {
        if (this.deploy.getNeedInstall() == 1L) {
            this.actions.add(ActionType.Install.getV().toString());
            this.deploy.setNeedInstall(Long.valueOf(0L));
            this.opsAppDeployService.update((AbstractEntity)this.deploy);
        }
        this.deploy.setStep(DeployStep.DEPLOY_ENV.getV());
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
    public void updateConfig() {
        this.resourceActionId = this.getResourceActionIdByEnvAndAppType(EnvTypes.getEnvTypes((String)this.deploy.getAppEnv()), AppType.getAppType((String)this.app.getAppType()));
        DpParamsProps dpprops = new DpParamsProps();
        dpprops.setResourceActionId(this.resourceActionId);
        dpprops.setDeployId((Long)this.deploy.getId());
        dpprops.setEnvtype(this.deploy.getAppEnv());
        dpprops.setServiceGroup(this.deploy.getServiceGroup());
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv())) {
            dpprops.setAppId(Integer.valueOf(this.app.getId() + ""));
            dpprops.setAppName(this.app.getAppName());
            dpprops.setCurAppName(this.app.getAppName());
            dpprops.setProjectCode((Long)this.toScene.getId());
            dpprops.setProjectName(this.toScene.getSceneName());
            dpprops.setSceneResourceId(this.deploy.getSeceneResourceId());
        } else if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            if (this.config == null) {
                return;
            }
            dpprops.setAppId(Integer.valueOf(this.app.getId() + ""));
            dpprops.setAppName(this.app.getAppName());
            dpprops.setCurAppName(this.app.getAppName());
            dpprops.setProjectCode((Long)this.toScene.getId());
            dpprops.setProjectName(this.toScene.getSceneName());
            dpprops.setSceneResourceId((Long)this.toSceneResource.getId());
            dpprops.setLastUpdateTime(this.deploy.getAppLastDeployTime());
        } else if (EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            dpprops.setAppId(Integer.valueOf(this.app.getId() + ""));
            dpprops.setAppName(this.app.getAppName());
            dpprops.setCurAppName(this.app.getAppName());
            dpprops.setProjectCode((Long)this.toScene.getId());
            dpprops.setProjectName(this.toScene.getSceneName());
            dpprops.setSceneResourceId(this.deploy.getSeceneResourceId());
        }
        this.theoneDelegator.updateMiddleWareDpParamsProps(dpprops);
        this.deploy.setStep(DeployStep.PROPS_ENV.getV());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }
}
