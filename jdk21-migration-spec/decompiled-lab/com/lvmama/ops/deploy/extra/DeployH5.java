/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.deploy.delegator.OpsH5TheoneDelegator;
import com.lvmama.ops.deploy.entity.DpParamsProps;
import com.lvmama.ops.deploy.entity.H5Props;
import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.extra.AbstractOpsManageAppExecutor;
import com.lvmama.ops.instance.properties.EnvTypes;
import com.lvmama.ops.utils.SpringUtil;
import com.lvmama.ops.version.entity.OpsAppVersionEntity;
import com.lvmama.plugin.dubboflow.entity.ActionType;
import com.lvmama.plugin.dubboflow.entity.AppType;
import com.lvmama.plugin.dubboflow.entity.DeployStep;
import com.lvmama.prism.common.entity.AbstractEntity;
import java.io.Serializable;
import java.util.Date;
import org.apache.commons.lang3.StringUtils;

public class DeployH5
extends AbstractOpsManageAppExecutor {
    private OpsH5TheoneDelegator opsH5TheoneDelegator;

    public DeployH5(OpsAppDeployEntity deploy) {
        super(deploy);
        super.init();
        this.opsH5TheoneDelegator = (OpsH5TheoneDelegator)SpringUtil.getBean(OpsH5TheoneDelegator.class);
    }

    @Override
    public void deploy() {
        if (StringUtils.isNotEmpty((CharSequence)this.rsyncScenceSourceIds) && this.deploy.getAppVersionId() != null) {
            OpsAppVersionEntity entity = (OpsAppVersionEntity)this.opsAppVersionService.findOne((Serializable)this.deploy.getAppVersionId());
            this.theoneDelegator.rsyncNodeVersionCodeProp(entity.getAppVersionCode(), this.rsyncScenceSourceIds, this.resourceActionId);
        }
        this.actions.add(ActionType.Deploy.getV().toString());
        this.deploy.setStep(DeployStep.DEPLOY_ENV.getV());
        this.deploy.setAppLastDeployTime(new Date());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void initConfigProp() {
        this.createScene();
        this.createSceneResource();
        this.createVm();
        if (!"1".equals(this.deploy.getIsImport())) {
            this.setProp();
        }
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

    @Override
    public void rsync() {
        this.actions.add(ActionType.Rsync.getV().toString());
        this.deploy.setStep(DeployStep.DEPLOY_ENV.getV());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void createSceneResource() {
        super.createSceneResource(this.deploy.getAppEnv() + "-" + this.app.getAppName() + "-H5-" + this.deploy.getId());
    }

    @Override
    public void updateConfig() {
        this.resourceActionId = this.getResourceActionIdByEnvAndAppType(EnvTypes.getEnvTypes((String)this.deploy.getAppEnv()), AppType.getAppType((String)this.app.getAppType()));
        DpParamsProps dpprops = new DpParamsProps();
        dpprops.setResourceActionId(this.resourceActionId);
        dpprops.setDeployId((Long)this.deploy.getId());
        dpprops.setEnvtype(this.deploy.getAppEnv());
        dpprops.setServiceGroup(this.deploy.getServiceGroup());
        if (this.deploy.getAppVersionId() != null) {
            OpsAppVersionEntity entity = (OpsAppVersionEntity)this.opsAppVersionService.findOne((Serializable)this.deploy.getAppVersionId());
            dpprops.setVersionCode(entity.getAppVersionCode());
        }
        dpprops.setDpJobname(AbstractOpsManageAppExecutor.getDpJobName(this.app.getAppName(), this.app.getAppType(), this.deploy.getAppEnv(), this.app.getDefaultContrVersionType(), null, (Long)this.deploy.getId()));
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv())) {
            dpprops.setAppId(Integer.valueOf(this.app.getId() + ""));
            dpprops.setAppName(this.app.getAppName());
            dpprops.setCurAppName(this.app.getAppName());
            dpprops.setIp(this.vm.getIp());
            dpprops.setProjectCode((Long)this.toScene.getId());
            dpprops.setProjectName(this.toScene.getSceneName());
            dpprops.setSceneResourceId(this.deploy.getSeceneResourceId());
            dpprops.setLastUpdateTime(this.deploy.getAppLastDeployTime());
            dpprops.setVersionControlName(this.app.getDefaultContrVersionMasterName());
            dpprops.setVersionControlType(this.app.getDefaultContrVersionType());
            dpprops.setVersionControlUrl(this.app.getDefaultContrVersionUrlMaster());
            dpprops.setOrder(Long.valueOf(1L));
            dpprops.setCheckVersion(this.app.getCheckVersionLink());
            dpprops.setHttpPort(this.app.getHttpPort());
            dpprops.setPathUi(this.app.getRootPom());
            dpprops.setTargetDir(this.app.getGoalOptions());
        } else if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            if (this.config == null) {
                return;
            }
            dpprops.setAppId(Integer.valueOf(this.app.getId() + ""));
            dpprops.setAppName(this.app.getAppName());
            dpprops.setCurAppName(this.app.getAppName());
            dpprops.setIp(this.vm.getIp());
            dpprops.setProjectCode((Long)this.toScene.getId());
            dpprops.setProjectName(this.toScene.getSceneName());
            dpprops.setSceneResourceId((Long)this.toSceneResource.getId());
            dpprops.setLastUpdateTime(this.deploy.getAppLastDeployTime());
            dpprops.setVersionControlName(this.config.getVersionControlName());
            dpprops.setVersionControlType(this.config.getVersionControlType());
            dpprops.setVersionControlUrl(this.config.getVersionControlUrl());
            dpprops.setCheckVersion(this.app.getCheckVersionLink());
            dpprops.setHttpPort(this.app.getHttpPort());
            dpprops.setPathUi(this.app.getRootPom());
            dpprops.setTargetDir(this.app.getGoalOptions());
        } else if (EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            dpprops.setAppId(Integer.valueOf(this.app.getId() + ""));
            dpprops.setAppName(this.app.getAppName());
            dpprops.setCurAppName(this.app.getAppName());
            dpprops.setIp(this.vm.getIp());
            dpprops.setProjectCode((Long)this.toScene.getId());
            dpprops.setProjectName(this.toScene.getSceneName());
            dpprops.setSceneResourceId(this.deploy.getSeceneResourceId());
            dpprops.setLastUpdateTime(this.deploy.getAppLastDeployTime());
            dpprops.setVersionControlName(this.app.getDefaultContrVersionMasterName());
            dpprops.setVersionControlType(this.app.getDefaultContrVersionType());
            dpprops.setVersionControlUrl(this.app.getDefaultContrVersionUrlMaster());
            dpprops.setCheckVersion(this.app.getCheckVersionLink());
            dpprops.setHttpPort(this.app.getHttpPort());
            dpprops.setPathUi(this.app.getRootPom());
            dpprops.setTargetDir(this.app.getGoalOptions());
        }
        this.theoneDelegator.updateH5DpParamsProps(dpprops);
        this.deploy.setStep(DeployStep.PROPS_ENV.getV());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void setProp() {
        H5Props props = new H5Props();
        props.setDpJobname(AbstractOpsManageAppExecutor.getDpJobName(this.app.getAppName(), this.app.getAppType(), this.deploy.getAppEnv(), this.app.getDefaultContrVersionType(), null, (Long)this.deploy.getId()));
        props.setAppId((Long)this.app.getId());
        props.setAppName(this.app.getAppName());
        props.setCheckVersion(this.app.getCheckVersionLink());
        props.setCurAppName(this.app.getAppName());
        props.setDeployId((Long)this.deploy.getId());
        props.setEnvtype(this.deploy.getAppEnv());
        props.setHttpInstallUrl(this.getHttpDownLoadUrl(this.deploy.getAppEnv()));
        props.setIp(this.vm.getIp());
        props.setResourceActionId(this.resourceActionId);
        props.setSceneResourceId(this.deploy.getSeceneResourceId());
        if (this.deploy.getAppVersionId() != null) {
            OpsAppVersionEntity entity = (OpsAppVersionEntity)this.opsAppVersionService.findOne((Serializable)this.deploy.getAppVersionId());
            props.setVersionCode(entity.getAppVersionCode());
        }
        props.setProjectCode(this.deploy.getSceneId() + "");
        props.setProjectName(this.toScene.getSceneName());
        props.setVersionControlName(this.getVersionContrName());
        props.setVersionControlType(this.getVersionControlType());
        props.setVersionControlUrl(this.getVersionContrUrl());
        props.setPathUi(this.getPathui());
        props.setTargetDir(this.getGoalOptions());
        this.opsH5TheoneDelegator.initProjectEnvProps(props);
        this.deploy.setStep(DeployStep.PROPS_ENV.getV());
        this.deploy.setIsImport("1");
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public String execTriggerStr(String plan) {
        if (this.actions.size() <= 0) {
            return "";
        }
        return this.opsH5TheoneDelegator.batchActionAppend(this.deploy.getSeceneResourceId(), this.actions, plan, Boolean.valueOf(true));
    }

    private String getGoalOptions() {
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv()) || EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            return this.app.getGoalOptions();
        }
        if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            return this.config.getGoalOptions();
        }
        return "";
    }

    private String getVersionControlType() {
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv()) || EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            return this.app.getDefaultContrVersionType();
        }
        if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            return this.config.getVersionControlType();
        }
        return "";
    }

    private String getVersionContrName() {
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv()) || EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            return this.app.getDefaultContrVersionMasterName();
        }
        if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            return this.config.getVersionControlName();
        }
        return "";
    }

    private String getVersionContrUrl() {
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv()) || EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            return this.app.getDefaultContrVersionUrlMaster();
        }
        if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            return this.config.getVersionControlUrl();
        }
        return "";
    }

    private String getPathui() {
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv()) || EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            return this.app.getRootPom();
        }
        if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            return this.config.getRootPom();
        }
        return "";
    }
}
