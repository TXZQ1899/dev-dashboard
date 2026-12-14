/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.deploy.delegator.OpsNoteJsTheoneDelegator;
import com.lvmama.ops.deploy.entity.DpParamsProps;
import com.lvmama.ops.deploy.entity.NoteJsProps;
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

public class DeployNoteJs
extends AbstractOpsManageAppExecutor {
    private OpsNoteJsTheoneDelegator opsNoteJsTheoneDelegator;

    public DeployNoteJs(OpsAppDeployEntity deploy) {
        super(deploy);
        super.init();
        this.opsNoteJsTheoneDelegator = (OpsNoteJsTheoneDelegator)SpringUtil.getBean(OpsNoteJsTheoneDelegator.class);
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
    public void rsyncCenter() {
        this.actions.add(ActionType.RsyncCenter.getV().toString());
        this.deploy.setStep(DeployStep.DEPLOY_ENV.getV());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void createSceneResource() {
        super.createSceneResource(this.deploy.getAppEnv() + "-" + this.app.getAppName() + "-NoteJs-" + this.deploy.getId());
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
        dpprops.setDomainName(this.app.getDomainName());
        dpprops.setWebName(this.app.getWebName());
        dpprops.setDpJobname(AbstractOpsManageAppExecutor.getDpJobName(this.app.getAppName(), this.app.getAppType(), this.deploy.getAppEnv(), this.app.getDefaultContrVersionType(), null, (Long)this.deploy.getId()));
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
            dpprops.setSceneResourceId(this.deploy.getSeceneResourceId());
            dpprops.setLastUpdateTime(this.deploy.getAppLastDeployTime());
            dpprops.setVersionControlName(this.app.getDefaultContrVersionMasterName());
            dpprops.setVersionControlType(this.app.getDefaultContrVersionType());
            dpprops.setVersionControlUrl(this.app.getDefaultContrVersionUrlMaster());
            dpprops.setOrder(Long.valueOf(1L));
            dpprops.setCheckVersion(this.app.getCheckVersionLink());
            dpprops.setHttpPort(this.app.getHttpPort());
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
            dpprops.setProjectCode((Long)this.toScene.getId());
            dpprops.setProjectName(this.toScene.getSceneName());
            dpprops.setSceneResourceId((Long)this.toSceneResource.getId());
            dpprops.setLastUpdateTime(this.deploy.getAppLastDeployTime());
            dpprops.setVersionControlName(this.config.getVersionControlName());
            dpprops.setVersionControlType(this.config.getVersionControlType());
            dpprops.setVersionControlUrl(this.config.getVersionControlUrl());
            dpprops.setCheckVersion(this.app.getCheckVersionLink());
            dpprops.setHttpPort(this.app.getHttpPort());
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
            dpprops.setHttpPort(this.app.getHttpPort());
        }
        this.theoneDelegator.updateNodeDpParamsProps(dpprops);
        this.deploy.setStep(DeployStep.PROPS_ENV.getV());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void setProp() {
        NoteJsProps props = new NoteJsProps();
        props.setDpJobname(AbstractOpsManageAppExecutor.getDpJobName(this.app.getAppName(), this.app.getAppType(), this.deploy.getAppEnv(), this.app.getDefaultContrVersionType(), null, (Long)this.deploy.getId()));
        props.setGoalOptions(this.getGoalOptions(this.deploy.getAppEnv()));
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
        props.setSourcedir(this.getSourceDir(this.deploy.getAppEnv()));
        if (this.deploy.getAppVersionId() != null) {
            OpsAppVersionEntity entity = (OpsAppVersionEntity)this.opsAppVersionService.findOne((Serializable)this.deploy.getAppVersionId());
            props.setVersionCode(entity.getAppVersionCode());
        }
        props.setSetPath(this.getPathui(this.deploy.getAppEnv()));
        props.setProjectCode(this.deploy.getSceneId() + "");
        props.setProjectName(this.toScene.getSceneName());
        props.setVersionControlName(this.getVersionContrName(this.deploy.getAppEnv()));
        props.setVersionControlType(this.getVersionControlType(this.deploy.getAppEnv()));
        props.setVersionControlUrl(this.getVersionContrUrl(this.deploy.getAppEnv()));
        this.opsNoteJsTheoneDelegator.initProjectEnvProps(props);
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
        return this.opsNoteJsTheoneDelegator.batchActionAppend(this.deploy.getSeceneResourceId(), this.actions, plan, Boolean.valueOf(true));
    }

    private String getSourceDir(String envType) {
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv()) || EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            return this.app.getSourceDir();
        }
        if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            return this.config.getSourceDir();
        }
        return "";
    }

    private String getVersionControlType(String envType) {
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv()) || EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            return this.app.getDefaultContrVersionType();
        }
        if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            return this.config.getVersionControlType();
        }
        return "";
    }

    private String getVersionContrName(String envType) {
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv()) || EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            return this.app.getDefaultContrVersionMasterName();
        }
        if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            return this.config.getVersionControlName();
        }
        return "";
    }

    private String getVersionContrUrl(String envType) {
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv()) || EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            return this.app.getDefaultContrVersionUrlMaster();
        }
        if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            return this.config.getVersionControlUrl();
        }
        return "";
    }

    private String getGoalOptions(String envType) {
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv()) || EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            return this.app.getGoalOptions();
        }
        if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            return this.config.getGoalOptions();
        }
        return "";
    }

    private String getPathui(String envType) {
        if (EnvTypes.SIMULATION.name().equals(this.deploy.getAppEnv()) || EnvTypes.PRODUCT.name().equals(this.deploy.getAppEnv())) {
            return this.app.getRootPom();
        }
        if (EnvTypes.TEST.name().equals(this.deploy.getAppEnv())) {
            return this.config.getRootPom();
        }
        return "";
    }
}
