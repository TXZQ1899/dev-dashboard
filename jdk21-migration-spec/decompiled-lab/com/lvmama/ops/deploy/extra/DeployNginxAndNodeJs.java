/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.extra.AbstractOpsManageAppExecutor;
import com.lvmama.ops.deploy.extra.DeployNginx;
import com.lvmama.ops.deploy.extra.DeployNoteJs;

public class DeployNginxAndNodeJs
extends AbstractOpsManageAppExecutor {
    AbstractOpsManageAppExecutor nginxManageExecutor;
    AbstractOpsManageAppExecutor noteJsManageExecutor;

    public DeployNginxAndNodeJs(OpsAppDeployEntity deploy) {
        super(deploy);
        this.nginxManageExecutor = new DeployNginx(deploy);
        this.noteJsManageExecutor = new DeployNoteJs(deploy);
    }

    @Override
    public void deploy() {
        this.noteJsManageExecutor.deploy();
    }

    @Override
    public void createScene() {
        this.nginxManageExecutor.createScene();
        this.noteJsManageExecutor.createScene();
    }

    @Override
    public void createVm() {
        this.nginxManageExecutor.createVm();
        this.noteJsManageExecutor.createVm();
    }

    @Override
    public void createSceneResource() {
        this.nginxManageExecutor.createSceneResource();
        this.noteJsManageExecutor.createSceneResource();
    }

    @Override
    public void createSceneResource(String resourceName) {
        this.nginxManageExecutor.createSceneResource(resourceName);
        this.noteJsManageExecutor.createSceneResource(resourceName);
    }

    @Override
    public void installEnv() {
        this.nginxManageExecutor.installEnv();
        this.noteJsManageExecutor.installEnv();
    }
}
