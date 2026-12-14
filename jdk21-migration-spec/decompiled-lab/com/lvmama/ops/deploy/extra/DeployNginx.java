/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.deploy.delegator.OpsNginxTheoneDelegator;
import com.lvmama.ops.deploy.entity.NginxProps;
import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.extra.AbstractOpsManageAppExecutor;
import com.lvmama.ops.utils.SpringUtil;
import com.lvmama.plugin.dubboflow.entity.ActionType;
import com.lvmama.plugin.dubboflow.entity.DeployStep;
import com.lvmama.prism.common.entity.AbstractEntity;
import com.lvmama.theone.build.entity.ToScene;
import com.lvmama.theone.build.entity.ToSceneResource;
import com.lvmama.theone.build.entity.ToVm;
import java.io.Serializable;
import java.util.Date;

public class DeployNginx
extends AbstractOpsManageAppExecutor {
    private OpsNginxTheoneDelegator opsNginxTheoneDelegator;

    public DeployNginx(OpsAppDeployEntity deploy) {
        super(deploy);
        super.init();
        this.opsNginxTheoneDelegator = (OpsNginxTheoneDelegator)SpringUtil.getBean(OpsNginxTheoneDelegator.class);
    }

    @Override
    public void init() {
        if (this.deploy.getSceneId() != null) {
            this.toScene = (ToScene)this.sceneService.findOne((Serializable)this.deploy.getSceneId());
        }
        if (this.deploy.getVmId() != null) {
            this.vm = (ToVm)this.vmCfgService.findOne((Serializable)this.deploy.getVmId());
        }
        if (this.deploy.getSeceneResourceId() != null) {
            this.toSceneResource = (ToSceneResource)this.sceneResourceService.findOne((Serializable)this.deploy.getSeceneResourceId());
        }
    }

    @Override
    public void initConfigProp() {
        this.createScene();
        this.createSceneResource();
        this.createVm();
        this.setProp();
    }

    @Override
    public void createSceneResource() {
        super.createSceneResource(this.deploy.getAppEnv() + "-" + this.app.getAppName() + "-Nginx-" + this.deploy.getId());
    }

    @Override
    public void setProp() {
        NginxProps props = new NginxProps();
        props.setAppId((Long)this.app.getId());
        props.setAppName(this.app.getAppName());
        props.setDeployId((Long)this.deploy.getId());
        props.setEnvtype(this.deploy.getAppEnv());
        props.setHttpInstallUrl(this.getHttpDownLoadUrl(this.deploy.getAppEnv()));
        props.setResourceActionId(this.resourceActionId);
        props.setSceneResourceId(this.deploy.getSeceneResourceId());
        props.setNewPath("/var/www/webapps/" + this.app.getAppName());
        this.opsNginxTheoneDelegator.initProjectEnvProps(props);
        this.deploy.setStep(DeployStep.PROPS_ENV.getV());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }

    @Override
    public void installEnv() {
        this.actions.add(ActionType.Install.getV().toString());
        this.actions.add(ActionType.Update.getV().toString());
        this.deploy.setStep(DeployStep.INSTALL_ENV.getV());
        this.deploy.setAppLastDeployTime(new Date());
        this.deploy.setUpdateTime(new Date());
        this.opsAppDeployService.update((AbstractEntity)this.deploy);
    }
}
