/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.extra;

import com.google.common.collect.Lists;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.app.service.OpsAppService;
import com.lvmama.ops.app.service.OpsAppStatusService;
import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.enums.OpsEnums;
import com.lvmama.ops.deploy.extra.AbstractOpsManageAppExecutor;
import com.lvmama.ops.deploy.extra.Jdk21PhaseOne;
import com.lvmama.ops.deploy.extra.Jdk21Product;
import com.lvmama.ops.deploy.extra.Jdk21Routing;
import com.lvmama.ops.deploy.extra.Jdk21SharedTestShrinkage;
import com.lvmama.ops.deploy.extra.Jdk21Simulation;
import com.lvmama.ops.deploy.extra.Jdk21TestDeployment;
import com.lvmama.ops.deploy.factory.AbstractOpsManageAppServiceFactory;
import com.lvmama.ops.deploy.factory.VmServiceFactory;
import com.lvmama.ops.deploy.service.OpsAppDeployService;
import com.lvmama.ops.deploy.service.RemoteService;
import com.lvmama.ops.instance.entity.DeployInfo;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.ops.instance.properties.EnvTypes;
import com.lvmama.ops.instance.service.OpsAppInstanceConfigService;
import com.lvmama.ops.project.entity.OpsProjectEntity;
import com.lvmama.ops.project.service.OpsProjectService;
import com.lvmama.ops.version.entity.OpsAppVersionEntity;
import com.lvmama.ops.version.entity.OpsPublishVersionEntity;
import com.lvmama.ops.version.service.OpsAppVersionService;
import com.lvmama.ops.version.service.OpsPublishVersionService;
import com.lvmama.ops.version.utils.OpsDubboAdminAppStatusUtils;
import com.lvmama.plugin.dubboflow.entity.ActionType;
import com.lvmama.plugin.dubboflow.entity.AppType;
import com.lvmama.plugin.dubboflow.entity.DeployStep;
import com.lvmama.plugin.dubboflow.property.DeployStatus;
import com.lvmama.prism.common.entity.AbstractEntity;
import com.lvmama.prism.common.entity.http.ResponseObject;
import com.lvmama.prism.common.entity.search.SearchOperator;
import com.lvmama.prism.common.entity.search.Searchable;
import com.lvmama.theone.build.entity.ToVm;
import com.lvmama.theone.build.service.SceneMemberService;
import com.lvmama.theone.build.service.VMService;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class OpsAppDeployFacade {
    private static final Logger log = LoggerFactory.getLogger(OpsAppDeployFacade.class);
    @Autowired
    public OpsAppDeployService opsAppDeployService;
    @Autowired
    private OpsAppService opsAppService;
    @Autowired
    private OpsAppInstanceConfigService opsAppInstanceConfigService;
    @Autowired
    private OpsProjectService opsProjectService;
    @Autowired
    private OpsAppVersionService opsAppVersionService;
    @Autowired
    private OpsPublishVersionService opsPublishVersionService;
    @Autowired
    private VMService vmCfgService;
    @Autowired
    private RemoteService remoteService;
    @Autowired
    private OpsAppStatusService opsAppStatusService;
    @Autowired
    private VMService vMService;

    public ResponseObject startBySimple(Long deployId) {
        ResponseObject responseObject = Jdk21Product.lifecycle(this, deployId, true);
        if (responseObject != null) {
            return responseObject;
        }
        responseObject = Jdk21Simulation.lifecycle(this, deployId, true);
        if (responseObject != null) {
            return responseObject;
        }
        Long l = deployId;
        Object var7_4 = null;
        Object var9_5 = null;
        var9_5 = null;
        responseObject = var9_5;
        if (responseObject != null) {
            return responseObject;
        }
        ResponseObject obj = new ResponseObject();
        String execStr = "";
        OpsAppDeployEntity deploy = (OpsAppDeployEntity)this.opsAppDeployService.findOne((Serializable)deployId);
        if (deploy != null) {
            ResponseObject checkPermitted = this.checkPermitted(deploy, (Boolean)false);
            if (checkPermitted != null) {
                return checkPermitted;
            }
            ArrayList<OpsAppDeployEntity> deployEntityList = new ArrayList<OpsAppDeployEntity>();
            deployEntityList.add(deploy);
            execStr = this.generateStartPlan(deployEntityList);
            deploy.setAppstatus(OpsEnums.APP_STATUS.RUNNING.getNum());
            deploy.setUpdateTime(new Date());
            this.opsAppDeployService.update((AbstractEntity)deploy);
            deploy.setPlanName("\u91cd\u542f");
            this.deployExec(deploy, execStr, deployId, OpsEnums.PLANT_OBJECT_TYPE.DEPLOY_TYPE.getValue());
        } else {
            obj.setCode(Integer.valueOf(-1));
            obj.setMassage("\u8bf7\u5148\u90e8\u7f72");
        }
        return obj;
    }

    public ResponseObject startApp(String deployIds) {
        ResponseObject obj = new ResponseObject();
        String[] deploys = deployIds.split(",");
        String execStr = "";
        OpsAppDeployEntity firstDeploy = null;
        ArrayList<OpsAppDeployEntity> deployEntityList = new ArrayList<OpsAppDeployEntity>();
        for (int i = 0; i < deploys.length; ++i) {
            ResponseObject checkPermitted;
            Long deployId = Long.parseLong(deploys[i]);
            OpsAppDeployEntity deploy = (OpsAppDeployEntity)this.opsAppDeployService.findOne((Serializable)deployId);
            if (deploy == null) {
                HashMap<String, String> map = new HashMap<String, String>();
                map.put("startFail", "\u5e94\u7528\u672a\u90e8\u7f72(deployId=" + deployId + ")\uff0c\u8bf7\u5148\u90e8\u7f72");
                obj.setObj(map);
                return obj;
            }
            if (firstDeploy == null) {
                firstDeploy = deploy;
            }
            if ((checkPermitted = this.checkPermitted(deploy, (Boolean)false)) != null) {
                return checkPermitted;
            }
            deployEntityList.add(deploy);
        }
        execStr = this.generateStartPlan(deployEntityList);
        if (firstDeploy != null) {
            firstDeploy.setPlanName("\u91cd\u542f");
            this.deployExec(firstDeploy, execStr, firstDeploy.getAppId(), OpsEnums.PLANT_OBJECT_TYPE.APP_TYPE.getValue());
        }
        return obj;
    }

    public String generateStartPlan(List<OpsAppDeployEntity> deploys) {
        return this.generateStartPlan(deploys, true, true);
    }

    public String generateStartPlan(List<OpsAppDeployEntity> deploys, Boolean needStart, Boolean needStop) {
        int i;
        if (deploys == null) {
            return null;
        }
        String execStr = "";
        OpsAppDeployEntity firstDeploy = null;
        ArrayList<OpsAppDeployEntity> toRemoveDeploys = new ArrayList<OpsAppDeployEntity>();
        for (int i2 = 0; i2 < deploys.size(); ++i2) {
            OpsAppDeployEntity deploy = deploys.get(i2);
            if (AppType.isApplication((String)deploy.getDeployType()) || AppType.isMiddleWare((String)((OpsAppEntity)this.opsAppService.findOne((Serializable)deploy.getAppId())).getDefaultContrVersionType())) continue;
            toRemoveDeploys.add(deploy);
        }
        if (toRemoveDeploys.size() > 0) {
            deploys.removeAll(toRemoveDeploys);
            if (deploys.size() == 0) {
                return "";
            }
        }
        Comparator<OpsAppDeployEntity> c = new Comparator<OpsAppDeployEntity>(){

            @Override
            public int compare(OpsAppDeployEntity o1, OpsAppDeployEntity o2) {
                if (o1 == null && o2 == null) {
                    return 0;
                }
                if (o1 == null) {
                    return -1;
                }
                if (o2 == null) {
                    return 1;
                }
                if (o1.getServiceGroup() == null && o2.getServiceGroup() == null) {
                    return 0;
                }
                if (o1.getServiceGroup() == null) {
                    return -1;
                }
                if (o2.getServiceGroup() == null) {
                    return 1;
                }
                return o1.getServiceGroup().compareTo(o2.getServiceGroup());
            }
        };
        Collections.sort(deploys, c);
        int groupCount = 1;
        int deploySize = deploys.size();
        boolean isProduct = false;
        if (deploySize > 1 && deploySize <= 3) {
            groupCount = 2;
        } else if (deploySize > 3 && deploySize <= 9) {
            groupCount = 3;
        } else if (deploySize > 9) {
            groupCount = 4;
        }
        ArrayList pullOutActionList = new ArrayList();
        ArrayList stopActionList = new ArrayList();
        ArrayList startActionList = new ArrayList();
        ArrayList statusActionList = new ArrayList();
        ArrayList pushInActionList = new ArrayList();
        for (i = 0; i < deploys.size(); ++i) {
            ArrayList<String> pushInActions;
            OpsAppDeployEntity deploy = deploys.get(i);
            if (firstDeploy == null) {
                firstDeploy = deploy;
                if (EnvTypes.PRODUCT.name().equalsIgnoreCase(deploy.getAppEnv())) {
                    isProduct = true;
                }
            }
            int groupIndex = i % groupCount;
            ArrayList<String> pullOutActions = pullOutActionList.size() > groupIndex ? (ArrayList<String>)pullOutActionList.get(groupIndex) : null;
            ArrayList<String> stopActions = stopActionList.size() > groupIndex ? (ArrayList<String>)stopActionList.get(groupIndex) : null;
            ArrayList<String> startActions = startActionList.size() > groupIndex ? (ArrayList<String>)startActionList.get(groupIndex) : null;
            ArrayList<String> statusActions = statusActionList.size() > groupIndex ? (ArrayList<String>)statusActionList.get(groupIndex) : null;
            ArrayList<String> arrayList = pushInActions = pushInActionList.size() > groupIndex ? (ArrayList<String>)pushInActionList.get(groupIndex) : null;
            if (stopActions == null) {
                pullOutActions = new ArrayList<String>();
                stopActions = new ArrayList<String>();
                startActions = new ArrayList<String>();
                statusActions = new ArrayList<String>();
                pushInActions = new ArrayList<String>();
                pullOutActionList.add(groupIndex, pullOutActions);
                stopActionList.add(groupIndex, stopActions);
                startActionList.add(groupIndex, startActions);
                statusActionList.add(groupIndex, statusActions);
                pushInActionList.add(groupIndex, pushInActions);
            }
            if (needStop.booleanValue()) {
                pullOutActions.add(deploy.getSeceneResourceId() + "|" + ActionType.PullOut.getV().toString());
                stopActions.add(deploy.getSeceneResourceId() + "|" + ActionType.Stop.getV().toString());
            }
            if (needStart.booleanValue()) {
                startActions.add(deploy.getSeceneResourceId() + "|" + ActionType.Start.getV().toString());
                if (isProduct) {
                    statusActions.add(deploy.getSeceneResourceId() + "|" + ActionType.Status.getV().toString());
                }
                pushInActions.add(deploy.getSeceneResourceId() + "|" + ActionType.PushIn.getV().toString());
                continue;
            }
            if (needStop.booleanValue() && needStart.booleanValue()) continue;
        }
        for (i = 0; i < groupCount && i < pullOutActionList.size(); ++i) {
            List pullOutActions = (List)pullOutActionList.get(i);
            List stopActions = (List)stopActionList.get(i);
            List startActions = (List)startActionList.get(i);
            List statusActions = (List)statusActionList.get(i);
            List pushInActions = (List)pushInActionList.get(i);
            ArrayList<List> groupActionList = new ArrayList<List>();
            groupActionList.add(pullOutActions);
            groupActionList.add(stopActions);
            groupActionList.add(startActions);
            groupActionList.add(statusActions);
            groupActionList.add(pushInActions);
            for (List actionList : groupActionList) {
                String actions = StringUtils.join((Iterable)actionList, (String)",");
                if (actions.length() <= 0) continue;
                if (execStr.length() > 0) {
                    execStr = execStr + ",JOIN,";
                }
                execStr = execStr + actions;
            }
        }
        return execStr;
    }

    public ResponseObject checkPermitted(OpsAppDeployEntity deploy, Boolean isDelete) {
        ArrayList<OpsAppDeployEntity> deployList = new ArrayList<OpsAppDeployEntity>();
        deployList.add(deploy);
        return this.checkPermitted(deployList, isDelete);
    }

    public ResponseObject checkPermitted(List<OpsAppDeployEntity> deployList, Boolean isDelete) {
        for (OpsAppDeployEntity deploy : deployList) {
            if (this.isPermitted(deploy, isDelete)) continue;
            ResponseObject obj = new ResponseObject();
            HashMap map = new HashMap();
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
            OpsAppEntity opsAppEntity = (OpsAppEntity)this.opsAppService.findOne((Serializable)deploy.getAppId());
            obj.setMassage("\u4f60\u7684\u6743\u9650\u4e0d\u591f\uff0c\u8bf7\u8054\u7cfb\u7ba1\u7406\u5458\u6388\u6743\uff1aapp=" + opsAppEntity.getAppName() + ", env=" + deploy.getAppEnv());
            obj.setObj(map);
            return obj;
        }
        return null;
    }

    public boolean isPermitted(OpsAppDeployEntity deploy, Boolean isDelete) {
        boolean hasPermision = true;
        if (AppType.isApplication((String)deploy.getDeployType()) || AppType.isMiddleWare((String)((OpsAppEntity)this.opsAppService.findOne((Serializable)deploy.getAppId())).getDefaultContrVersionType())) {
            if (EnvTypes.PRODUCT.name().equalsIgnoreCase(deploy.getAppEnv())) {
                hasPermision = SceneMemberService.isPermitted((Long)deploy.getAppId(), (String)"apps", (String)"app", (String)(isDelete == false ? "create" : "delete"));
                if (!hasPermision) {
                    hasPermision = SceneMemberService.isPermitted(null, (String)"ark", (String)"app", (String)(isDelete == false ? "create" : "delete"));
                }
            } else if (EnvTypes.SIMULATION.name().equalsIgnoreCase(deploy.getAppEnv()) && !(hasPermision = SceneMemberService.isPermitted((Long)deploy.getAppId(), (String)"apps", (String)"app", (String)(isDelete == false ? "update" : "delete")))) {
                hasPermision = SceneMemberService.isPermitted(null, (String)"ark", (String)"app", (String)(isDelete == false ? "update" : "delete"));
            }
        }
        return hasPermision;
    }

    public ResponseObject startAllApp(String deployIds, String publishCode) {
        List list;
        ResponseObject obj = new ResponseObject();
        Long objectId = 0L;
        if (StringUtils.isNotEmpty((CharSequence)publishCode) && (list = this.opsPublishVersionService.findByPublishCode(publishCode)) != null && list.size() > 0) {
            objectId = (Long)((OpsPublishVersionEntity)list.get(0)).getId();
        }
        String[] deploys = deployIds.split(",");
        String execStr = "";
        OpsAppDeployEntity firstDeploy = null;
        for (String deployId : deploys) {
            HashMap<String, String> map = new HashMap<String, String>();
            OpsAppDeployEntity deploy = (OpsAppDeployEntity)this.opsAppDeployService.findOne((Serializable)Long.valueOf(Long.parseLong(deployId)));
            ResponseObject checkPermitted = this.checkPermitted(deploy, (Boolean)false);
            if (checkPermitted != null) {
                return checkPermitted;
            }
            if (deploy != null) {
                firstDeploy = deploy;
                AbstractOpsManageAppExecutor manage = AbstractOpsManageAppServiceFactory.getAbstractManageAppService((OpsAppDeployEntity)deploy);
                manage.setOpsAppDeployService(this.opsAppDeployService);
                manage.stop();
                manage.start();
                if (EnvTypes.PRODUCT.name().equalsIgnoreCase(deploy.getAppEnv())) {
                    manage.checkStatus();
                }
                execStr = manage.execTriggerStr(execStr);
                deploy.setAppstatus(OpsEnums.APP_STATUS.RUNNING.getNum());
                deploy.setUpdateTime(new Date());
                this.opsAppDeployService.update((AbstractEntity)deploy);
            } else {
                map.put("startFail", "\u8bf7\u5148\u90e8\u7f72");
            }
            obj.setObj(map);
        }
        String objectType = OpsEnums.PLANT_OBJECT_TYPE.SIM_ALL_TYPE.getValue();
        if (firstDeploy != null) {
            if (objectId == 0L) {
                objectId = firstDeploy.getAppId();
                objectType = OpsEnums.PLANT_OBJECT_TYPE.APP_TYPE.getValue();
            }
            firstDeploy.setPlanName("\u4e00\u952e\u91cd\u542f");
            this.deployExec(firstDeploy, execStr, objectId, objectType);
        } else {
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
            obj.setMassage("vm\u4fe1\u606f\u4e3a\u7a7a");
        }
        return obj;
    }

    public ResponseObject stopBySimple(Long deployId) {
        ResponseObject responseObject = Jdk21Product.lifecycle(this, deployId, false);
        if (responseObject != null) {
            return responseObject;
        }
        responseObject = Jdk21Simulation.lifecycle(this, deployId, false);
        if (responseObject != null) {
            return responseObject;
        }
        Long l = deployId;
        Object var8_4 = null;
        Object var10_5 = null;
        var10_5 = null;
        responseObject = var10_5;
        if (responseObject != null) {
            return responseObject;
        }
        ResponseObject obj = new ResponseObject();
        String execStr = "";
        OpsAppDeployEntity firstDeploy = null;
        OpsAppDeployEntity deploy = (OpsAppDeployEntity)this.opsAppDeployService.findOne((Serializable)deployId);
        if (deploy != null) {
            ResponseObject checkPermitted = this.checkPermitted(deploy, (Boolean)false);
            if (checkPermitted != null) {
                return checkPermitted;
            }
            firstDeploy = deploy;
            ArrayList<OpsAppDeployEntity> deployEntityList = new ArrayList<OpsAppDeployEntity>();
            deployEntityList.add(deploy);
            execStr = this.generateStartPlan(deployEntityList, false, true);
            deploy.setAppstatus(OpsEnums.APP_STATUS.RUNNING.getNum());
            deploy.setUpdateTime(new Date());
            this.opsAppDeployService.update((AbstractEntity)deploy);
            firstDeploy.setPlanName("\u505c\u6b62");
            this.deployExec(firstDeploy, execStr, (Long)firstDeploy.getId(), OpsEnums.PLANT_OBJECT_TYPE.DEPLOY_TYPE.getValue());
        } else {
            obj.setCode(Integer.valueOf(-1));
            obj.setMassage("\u8bf7\u5148\u90e8\u7f72");
        }
        return obj;
    }

    public void uninstall(OpsAppDeployEntity deploy) {
        AbstractOpsManageAppExecutor manage = AbstractOpsManageAppServiceFactory.getAbstractManageAppService((OpsAppDeployEntity)deploy);
        manage.setOpsAppDeployService(this.opsAppDeployService);
        manage.uninstall();
    }

    public void rsync(Long appId, String envType) {
        List list = this.opsAppDeployService.findByAppEnvAndAppIdOrderByBuildSeqAsc(envType, appId);
        String exeStr = "";
        exeStr = this.rsync(list, exeStr);
        OpsAppDeployEntity deploy = (OpsAppDeployEntity)list.get(0);
        deploy.setPlanName("\u540c\u6b65");
        this.deployExec(deploy, exeStr, deploy.getAppId(), OpsEnums.PLANT_OBJECT_TYPE.APP_TYPE.getValue());
    }

    private String rsync(List<OpsAppDeployEntity> list, String exeStr) {
        for (OpsAppDeployEntity deploy : list) {
            AbstractOpsManageAppExecutor manage = AbstractOpsManageAppServiceFactory.getAbstractManageAppService((OpsAppDeployEntity)deploy);
            manage.setOpsAppDeployService(this.opsAppDeployService);
            manage.rsync();
            exeStr = manage.execTriggerStr(exeStr);
        }
        return exeStr;
    }

    public void deployExec(OpsAppDeployEntity deploy, String execStr, Long objectId, String objectType) {
        AbstractOpsManageAppExecutor manage = AbstractOpsManageAppServiceFactory.getAbstractManageAppService((OpsAppDeployEntity)deploy);
        manage.setOpsAppDeployService(this.opsAppDeployService);
        manage.execStr(execStr, objectId, objectType);
    }

    public ResponseObject rollback(Long appId, String envType, String appVersionCode) {
        ResponseObject obj = new ResponseObject();
        List list = this.opsAppDeployService.findByAppEnvAndAppIdOrderByBuildSeqAsc(envType, appId);
        String exeStr = "";
        if (list != null && list.size() > 0) {
            OpsAppDeployEntity deploy2;
            for (OpsAppDeployEntity deploy2 : list) {
                ResponseObject checkPermitted = this.checkPermitted(deploy2, (Boolean)false);
                if (checkPermitted != null) {
                    return checkPermitted;
                }
                AbstractOpsManageAppExecutor manage = AbstractOpsManageAppServiceFactory.getAbstractManageAppService((OpsAppDeployEntity)deploy2);
                manage.setRsyncScenceSourceIds(deploy2.getSeceneResourceId() + "");
                manage.setOpsAppDeployService(this.opsAppDeployService);
                manage.rollback(appVersionCode);
                exeStr = exeStr + manage.execTriggerStr("") + ",";
            }
            if (StringUtils.isNotEmpty((CharSequence)exeStr)) {
                exeStr = exeStr.substring(0, exeStr.length() - 1);
            }
            String exec = this.generateStartPlan(list);
            exeStr = OpsAppDeployFacade.appendJoin(exeStr, exec);
            deploy2 = (OpsAppDeployEntity)list.get(0);
            deploy2.setPlanName("\u56de\u9000");
            this.deployExec(deploy2, exeStr, deploy2.getAppId(), OpsEnums.PLANT_OBJECT_TYPE.APP_TYPE.getValue());
        }
        obj.setMassage("\u5f00\u59cb\u56de\u9000\u5230\uff1a" + appVersionCode);
        return obj;
    }

    public ResponseObject deployAll(Long appId, EnvTypes env, String publishCode, String gitVersion, Long optId, String optName) {
        ResponseObject obj = new ResponseObject();
        try {
            ResponseObject checkPermitted;
            OpsAppEntity app = (OpsAppEntity)this.opsAppService.findOne((Serializable)appId);
            List deploys = this.opsAppDeployService.findByAppEnvAndAppIdOrderByBuildSeqAsc(env.name(), appId);
            VmServiceFactory vmFactory = new VmServiceFactory(this.remoteService);
            List vmlist = vmFactory.getVmListByAppTypeAndEnv(AppType.getAppType((String)app.getAppType()), env, app.getAppName());
            if (vmlist == null || vmlist.size() <= 0) {
                obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
                obj.setMassage("vm\u4fe1\u606f\u4e3a\u7a7a");
                return obj;
            }
            OpsAppVersionEntity version = null;
            if (StringUtils.isNotEmpty((CharSequence)publishCode)) {
                publishCode = "simclick";
            }
            version = this.opsAppDeployService.createAppVersion((Long)app.getId(), publishCode, gitVersion, optId, optName);
            Long versionId = null;
            if (version != null) {
                versionId = (Long)version.getId();
            }
            List<ToVm> newInstallList = new ArrayList();
            ArrayList<OpsAppDeployEntity> deployList = new ArrayList<OpsAppDeployEntity>();
            String execStr = "";
            if (deploys != null && deploys.size() > 0) {
                this.deployDiffVmList(deploys, vmlist, newInstallList, deployList);
            } else {
                newInstallList = vmlist;
            }
            if (newInstallList.size() > 0) {
                List<OpsAppDeployEntity> newDeploys = this.deployCreateByVmList(newInstallList, versionId, app, env, "0");
                for (OpsAppDeployEntity deploy : newDeploys) {
                    deployList.add(deploy);
                }
            }
            if ((checkPermitted = this.checkPermitted(deployList, (Boolean)false)) != null) {
                return checkPermitted;
            }
            OpsAppDeployEntity firstDeploy = (OpsAppDeployEntity)deployList.get(0);
            firstDeploy.setAppVersionId(versionId);
            this.opsAppDeployService.update((AbstractEntity)firstDeploy);
            execStr = this.deployInstallAll(deployList);
            String exec = this.deployUpdateSVNConfig(deployList, false);
            execStr = OpsAppDeployFacade.appendJoin(execStr, exec);
            exec = this.deployAll(deployList, false);
            execStr = OpsAppDeployFacade.appendJoin(execStr, exec);
            exec = this.rsyncAll(deployList, false);
            execStr = OpsAppDeployFacade.appendJoin(execStr, exec);
            exec = this.generateStartPlan(deployList);
            execStr = OpsAppDeployFacade.appendJoin(execStr, exec);
            if (firstDeploy != null) {
                firstDeploy.setPlanName("\u90e8\u7f72");
                this.deployExec(firstDeploy, execStr, firstDeploy.getAppId(), OpsEnums.PLANT_OBJECT_TYPE.APP_TYPE.getValue());
            }
        }
        catch (Exception e) {
            log.error("==OpsAppDeployService==deployAll===error==", (Throwable)e);
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL500.getValue());
            obj.setMassage(ResponseObject.RESPONSE_CODE.FAIL500.getMessage());
            return obj;
        }
        return obj;
    }

    public ResponseObject deployAllSimByPlan(List<Long> appIds, EnvTypes env, String publishCode) {
        ResponseObject obj = new ResponseObject();
        try {
            Long objectId = 0L;
            objectId = this.getObjectId(appIds, publishCode);
            String execStr = "";
            String exec = "";
            ArrayList<OpsAppDeployEntity> deployList = new ArrayList<OpsAppDeployEntity>();
            this.deployMakeInfo(appIds, env, null, deployList);
            if (deployList.size() < 0) {
                obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
                obj.setMassage("\u6240\u6709vm\u4fe1\u606f\u4e3a\u7a7a");
                return obj;
            }
            ResponseObject checkPermitted = this.checkPermitted(deployList, (Boolean)false);
            if (checkPermitted != null) {
                return checkPermitted;
            }
            execStr = this.deployInstallAll(deployList);
            exec = this.deployUpdateSVNConfig(deployList, true);
            execStr = OpsAppDeployFacade.appendJoin(execStr, exec);
            exec = this.deployAll(deployList, false);
            execStr = OpsAppDeployFacade.appendJoin(execStr, exec);
            exec = this.rsyncAll(deployList, false);
            execStr = OpsAppDeployFacade.appendJoin(execStr, exec);
            exec = this.generateStartPlan(deployList);
            execStr = OpsAppDeployFacade.appendJoin(execStr, exec);
            OpsAppDeployEntity firstDeploy = (OpsAppDeployEntity)deployList.get(0);
            if (firstDeploy != null) {
                firstDeploy.setPlanName("\u4e00\u952e\u90e8\u7f72");
                this.deployExec(firstDeploy, execStr, objectId, OpsEnums.PLANT_OBJECT_TYPE.SIM_ALL_TYPE.getValue());
            } else {
                obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
                obj.setMassage("vm\u4fe1\u606f\u4e3a\u7a7a");
            }
        }
        catch (Exception e) {
            log.error("==OpsAppDeployService==deployAll===error==", (Throwable)e);
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL500.getValue());
            obj.setMassage(ResponseObject.RESPONSE_CODE.FAIL500.getMessage());
            return obj;
        }
        return obj;
    }

    public static String appendJoin(String plan, String actions) {
        if (StringUtils.isNotEmpty((CharSequence)plan) && StringUtils.isNotEmpty((CharSequence)actions)) {
            return plan + "," + "JOIN" + "," + actions;
        }
        if (StringUtils.isNotEmpty((CharSequence)plan) && StringUtils.isEmpty((CharSequence)actions)) {
            return plan;
        }
        if (StringUtils.isEmpty((CharSequence)plan) && StringUtils.isNotEmpty((CharSequence)actions)) {
            return actions;
        }
        return "";
    }

    private String deployUpdateSVNConfig(List<OpsAppDeployEntity> list, boolean flag) {
        String execStr = "";
        HashMap<Long, AbstractOpsManageAppExecutor> map = new HashMap<Long, AbstractOpsManageAppExecutor>();
        for (OpsAppDeployEntity opsAppDeploy : list) {
            if (map.containsKey(opsAppDeploy.getAppId())) {
                String sceneResourceIds = ((AbstractOpsManageAppExecutor)map.get(opsAppDeploy.getAppId())).getRsyncScenceSourceIds() + "," + opsAppDeploy.getSeceneResourceId();
                ((AbstractOpsManageAppExecutor)map.get(opsAppDeploy.getAppId())).setRsyncScenceSourceIds(sceneResourceIds);
                continue;
            }
            AbstractOpsManageAppExecutor manage = AbstractOpsManageAppServiceFactory.getAbstractManageAppService((OpsAppDeployEntity)opsAppDeploy);
            map.put(opsAppDeploy.getAppId(), manage);
        }
        if (map.size() > 0) {
            for (AbstractOpsManageAppExecutor manage : map.values()) {
                manage.rsyncCenter();
                if (flag) {
                    execStr = manage.execTriggerStr(execStr);
                    continue;
                }
                String exec = manage.execTriggerStr("");
                if ("null".equals(exec) || !StringUtils.isNotEmpty((CharSequence)exec)) continue;
                execStr = execStr + exec + ",";
            }
            if (!flag && StringUtils.isNotEmpty((CharSequence)execStr)) {
                execStr = execStr.substring(0, execStr.length() - 1);
            }
        }
        return execStr;
    }

    private String rsyncAll(List<OpsAppDeployEntity> list, boolean flag) {
        String execStr = "";
        for (OpsAppDeployEntity opsAppDeploy : list) {
            AbstractOpsManageAppExecutor manage = AbstractOpsManageAppServiceFactory.getAbstractManageAppService((OpsAppDeployEntity)opsAppDeploy);
            manage.rsync();
            if (flag) {
                execStr = manage.execTriggerStr(execStr);
                continue;
            }
            String exec = manage.execTriggerStr("");
            if ("null".equals(exec) || !StringUtils.isNotEmpty((CharSequence)exec)) continue;
            execStr = execStr + exec + ",";
        }
        if (!flag && StringUtils.isNotEmpty((CharSequence)execStr)) {
            execStr = execStr.substring(0, execStr.length() - 1);
        }
        return execStr;
    }

    private String deployAll(List<OpsAppDeployEntity> list, boolean flag) {
        String exeStr = "";
        HashMap<Long, AbstractOpsManageAppExecutor> map = new HashMap<Long, AbstractOpsManageAppExecutor>();
        for (OpsAppDeployEntity opsAppDeploy : list) {
            if (map.containsKey(opsAppDeploy.getAppId())) {
                String sceneResourceIds = ((AbstractOpsManageAppExecutor)map.get(opsAppDeploy.getAppId())).getRsyncScenceSourceIds() + "," + opsAppDeploy.getSeceneResourceId();
                ((AbstractOpsManageAppExecutor)map.get(opsAppDeploy.getAppId())).setRsyncScenceSourceIds(sceneResourceIds);
                continue;
            }
            AbstractOpsManageAppExecutor manage = AbstractOpsManageAppServiceFactory.getAbstractManageAppService((OpsAppDeployEntity)opsAppDeploy);
            manage.setRsyncScenceSourceIds(opsAppDeploy.getSeceneResourceId() + "");
            map.put(opsAppDeploy.getAppId(), manage);
        }
        if (map.size() > 0) {
            for (AbstractOpsManageAppExecutor manage : map.values()) {
                manage.deploy();
                if (flag) {
                    exeStr = manage.execTriggerStr(exeStr);
                    continue;
                }
                String exec = manage.execTriggerStr("");
                if ("null".equals(exec) || !StringUtils.isNotEmpty((CharSequence)exec)) continue;
                exeStr = exeStr + exec + ",";
            }
            if (!flag && StringUtils.isNotEmpty((CharSequence)exeStr)) {
                exeStr = exeStr.substring(0, exeStr.length() - 1);
            }
        }
        return exeStr;
    }

    private String deployInstallAll(List<OpsAppDeployEntity> list) {
        String execStr = "";
        for (OpsAppDeployEntity opsAppDeploy : list) {
            if (opsAppDeploy.getNeedInstall() == null || opsAppDeploy.getNeedInstall() != 1L) continue;
            execStr = execStr + this.deployExecInstallStr(opsAppDeploy, "") + ",";
        }
        if (StringUtils.isNotEmpty((CharSequence)execStr)) {
            execStr = execStr.substring(0, execStr.length() - 1);
        }
        return execStr;
    }

    private Long getObjectId(List<Long> appIds, String publishCode) {
        Long objectId = 0L;
        if (StringUtils.isNotEmpty((CharSequence)publishCode)) {
            List list = this.opsPublishVersionService.findByPublishCode(publishCode);
            if (list != null && list.size() > 0) {
                objectId = (Long)((OpsPublishVersionEntity)list.get(0)).getId();
            }
        } else {
            objectId = appIds.get(0);
        }
        return objectId;
    }

    public String deploy(OpsAppDeployEntity deploy, String rsyncResourceIds, boolean newDeploy, boolean install, String str) {
        if (deploy != null) {
            Jdk21Routing.forbidExecution(deploy.getConfigId(), deploy.getAppId());
        }
        AbstractOpsManageAppExecutor manage = AbstractOpsManageAppServiceFactory.getAbstractManageAppService((OpsAppDeployEntity)deploy);
        manage.setRsyncScenceSourceIds(rsyncResourceIds);
        manage.setOpsAppDeployService(this.opsAppDeployService);
        if (deploy.getStatus().equals(DeployStatus.RUNNING.getValue())) {
            if (deploy.getUpdateTime().getTime() >= deploy.getAppLastDeployTime().getTime()) {
                if (install) {
                    manage.createScene();
                    manage.createVm();
                    manage.createSceneResource();
                    if (!"1".equals(deploy.getIsImport())) {
                        manage.setProp();
                        manage.updateConfig();
                    }
                    manage.installEnv();
                    manage.configEnv();
                }
                if (newDeploy) {
                    manage.deploy();
                }
            }
            str = manage.execTriggerStr(str);
        }
        return str;
    }

    public OpsAppDeployEntity deployCreateByConfigInfo(Long vmId, Long appVersionId, OpsAppInstanceConfig config, String env, Long appId) {
        OpsAppDeployEntity m = new OpsAppDeployEntity();
        m.setConfigId((Long)config.getId());
        m.setAppEnv(env);
        m.setAppLastDeployTime(new Date());
        m.setAppVersionId(appVersionId);
        m.setDeployType(config.getAppType());
        m.setStep(DeployStep.INIT.getV());
        m.setVmId(vmId);
        ToVm toVm = (ToVm)this.vmCfgService.findOne((Serializable)vmId);
        if (toVm != null) {
            m.setIp(toVm.getIp());
        }
        m.setAppId(appId);
        m.setUpdateTime(new Date());
        m.setBuildSeq(config.getBuidSeq());
        m.setStatus(Integer.valueOf(DeployStatus.RUNNING.getValue()));
        m.setAppEnv(env);
        this.opsAppDeployService.save((AbstractEntity)m);
        return m;
    }

    public ResponseObject deployTest(String deployIds, Long configId) {
        ResponseObject responseObject = Jdk21TestDeployment.submit(deployIds, configId);
        if (responseObject != null) {
            return responseObject;
        }
        if (configId != null && (responseObject = (OpsAppInstanceConfig)this.opsAppInstanceConfigService.findOne((Serializable)configId)) != null) {
            Jdk21Routing.forbidExecution(responseObject.getId(), responseObject.getAppId());
        }
        if (deployIds != null && deployIds.length() > 0) {
            String[] stringArray = deployIds.split(",");
            for (int i = 0; i < stringArray.length; ++i) {
                OpsAppDeployEntity opsAppDeployEntity = (OpsAppDeployEntity)this.opsAppDeployService.findOne((Serializable)Long.valueOf(stringArray[i]));
                if (opsAppDeployEntity == null) continue;
                Jdk21Routing.forbidExecution(opsAppDeployEntity.getConfigId(), opsAppDeployEntity.getAppId());
            }
        }
        ResponseObject obj = new ResponseObject();
        OpsAppDeployEntity deploy = null;
        String strs = "";
        ArrayList<OpsAppDeployEntity> deployEntityList = new ArrayList<OpsAppDeployEntity>();
        if (deployIds != null && deployIds.length() > 0) {
            String[] deployidStr;
            for (String deployId : deployidStr = deployIds.split(",")) {
                deploy = (OpsAppDeployEntity)this.opsAppDeployService.findOne((Serializable)Long.valueOf(Long.parseLong(deployId)));
                deploy.setStatus(Integer.valueOf(DeployStatus.RUNNING.getValue()));
                strs = this.deploy(deploy, null, true, false, strs);
                deployEntityList.add(deploy);
            }
        } else {
            String[] vmids;
            OpsAppInstanceConfig config = (OpsAppInstanceConfig)this.opsAppInstanceConfigService.findOne((Serializable)configId);
            if (config == null) {
                obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
                obj.setMassage("\u5b9e\u4f8b\u4fe1\u606f\u4e3a\u7a7a");
                return obj;
            }
            List list = this.opsAppDeployService.findByAppEnvAndConfigIdOrderByBuildSeqAsc(EnvTypes.TEST.name(), configId);
            HashMap<String, String> vmMap = new HashMap<String, String>();
            if (!StringUtils.isNotEmpty((CharSequence)config.getVmIds())) {
                obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
                obj.setMassage("vm\u4fe1\u606f\u4e3a\u7a7a");
                return obj;
            }
            for (String str : vmids = config.getVmIds().split(",")) {
                vmMap.put(str, str);
            }
            if (list != null && list.size() > 0) {
                for (OpsAppDeployEntity deployEntity : list) {
                    if (AppType.isLink((String)deployEntity.getDeployType()) && (deployEntity = this.opsAppDeployService.getLinkedDeploy(deployEntity)) == null) continue;
                    deploy = deployEntity;
                    if (vmMap.containsKey(deployEntity.getVmId() + "")) {
                        strs = this.deploy(deployEntity, null, true, false, strs);
                        vmMap.remove(deployEntity.getVmId() + "");
                        deployEntityList.add(deploy);
                        continue;
                    }
                    this.opsAppDeployService.delete(deployEntity.getId());
                }
            }
            for (String str : vmMap.keySet()) {
                Long vmId = Long.parseLong(str);
                OpsAppDeployEntity installedDeploy = null;
                List installedDeploys = this.opsAppDeployService.findByDeployTypeAndAppIdAndAppEnvAndVmId(config.getAppType(), config.getAppId(), EnvTypes.TEST.name(), vmId);
                if (installedDeploys != null && installedDeploys.size() > 0) {
                    installedDeploy = (OpsAppDeployEntity)installedDeploys.get(0);
                }
                deploy = this.deployCreateByConfigInfo(vmId, null, config, EnvTypes.TEST.name(), config.getAppId());
                if (installedDeploy != null) {
                    deploy.setDeployType(AppType.deployLink.name());
                    deploy.setSeceneResourceId((Long)installedDeploy.getId());
                    this.opsAppDeployService.save((AbstractEntity)deploy);
                    deploy = installedDeploy;
                    strs = this.deploy(deploy, null, true, false, strs);
                    deployEntityList.add(deploy);
                    continue;
                }
                strs = this.deploy(deploy, null, true, true, strs);
                deployEntityList.add(deploy);
            }
        }
        String exec = this.generateStartPlan(deployEntityList);
        strs = OpsAppDeployFacade.appendJoin(strs, exec);
        deploy.setPlanName("\u6d4b\u8bd5\u90e8\u7f72");
        this.deployExec(deploy, strs, (Long)deploy.getId(), OpsEnums.PLANT_OBJECT_TYPE.DEPLOY_TYPE.getValue());
        return obj;
    }

    public ResponseObject deployProject(Long projectId, String planName, List<AppType> appTypes, Boolean ifRestart, Boolean ifDeploy, boolean isSyncRepository) {
        log.info("isSyncRepository " + isSyncRepository);
        ResponseObject responseObject = new ResponseObject();
        OpsAppDeployEntity firstDeploy = null;
        ArrayList<OpsAppDeployEntity> installDeployEntityList = new ArrayList<OpsAppDeployEntity>();
        ArrayList<OpsAppDeployEntity> deployDeployEntityList = new ArrayList<OpsAppDeployEntity>();
        ArrayList<OpsAppDeployEntity> restartDeployEntityList = new ArrayList<OpsAppDeployEntity>();
        ArrayList<OpsAppDeployEntity> libInstallDeployEntityList = new ArrayList<OpsAppDeployEntity>();
        ArrayList<OpsAppDeployEntity> libDeployDeployEntityList = new ArrayList<OpsAppDeployEntity>();
        ArrayList<String> appTypeList = new ArrayList<String>();
        for (AppType appType : appTypes) {
            appTypeList.add(appType.name());
        }
        List opsAppInstanceConfigs = this.opsAppInstanceConfigService.findByProjectIdAndAppTypeInOrderByBuidSeqAsc(projectId, appTypeList);
        for (OpsAppInstanceConfig opsAppInstanceConfig : opsAppInstanceConfigs) {
            String[] vmids;
            List deployEntityListOfConfig = this.opsAppDeployService.findByAppEnvAndConfigIdOrderByBuildSeqAsc(EnvTypes.TEST.name(), (Long)opsAppInstanceConfig.getId());
            HashMap<String, String> vmMap = new HashMap<String, String>();
            for (String str : vmids = opsAppInstanceConfig.getVmIds().split(",")) {
                vmMap.put(str, str);
            }
            for (OpsAppDeployEntity deployEntity : deployEntityListOfConfig) {
                if (vmMap.containsKey(deployEntity.getVmId() + "")) {
                    this.deploy(deployEntity, null, true, false, "");
                    vmMap.remove(deployEntity.getVmId() + "");
                    firstDeploy = deployEntity;
                    if (!opsAppInstanceConfig.getAppType().equalsIgnoreCase(AppType.Lib.name())) {
                        if (ifDeploy.booleanValue()) {
                            deployDeployEntityList.add(deployEntity);
                        }
                        if (!ifRestart.booleanValue()) continue;
                        restartDeployEntityList.add(deployEntity);
                        continue;
                    }
                    if (!ifDeploy.booleanValue()) continue;
                    libDeployDeployEntityList.add(deployEntity);
                    continue;
                }
                this.opsAppDeployService.delete(deployEntity.getId());
            }
            for (String str : vmMap.keySet()) {
                OpsAppDeployEntity deployEntity = this.deployCreateByConfigInfo(Long.parseLong(str), null, opsAppInstanceConfig, EnvTypes.TEST.name(), opsAppInstanceConfig.getAppId());
                this.deploy(deployEntity, null, true, true, "");
                firstDeploy = deployEntity;
                if (!opsAppInstanceConfig.getAppType().equalsIgnoreCase(AppType.Lib.name())) {
                    installDeployEntityList.add(deployEntity);
                    if (ifDeploy.booleanValue()) {
                        deployDeployEntityList.add(deployEntity);
                    }
                    if (!ifRestart.booleanValue()) continue;
                    if (!deployDeployEntityList.contains(deployEntity)) {
                        deployDeployEntityList.add(deployEntity);
                    }
                    restartDeployEntityList.add(deployEntity);
                    continue;
                }
                libInstallDeployEntityList.add(deployEntity);
                if (!ifDeploy.booleanValue()) continue;
                libDeployDeployEntityList.add(deployEntity);
            }
        }
        String planStr = this.generatePlanForDeploys(installDeployEntityList, deployDeployEntityList, restartDeployEntityList, isSyncRepository);
        String libPlanStr = "";
        if (!isSyncRepository) {
            log.info("libPlan init");
            libPlanStr = this.generatePlanForDeploys(libInstallDeployEntityList, true, libDeployDeployEntityList, false, null, true, false);
        } else {
            log.info("libPlan done");
        }
        planStr = OpsAppDeployFacade.appendJoin(libPlanStr, planStr);
        firstDeploy.setPlanName(planName);
        this.deployExec(firstDeploy, planStr, projectId, OpsEnums.PLANT_OBJECT_TYPE.PROJECT_TYPE.getValue());
        return responseObject;
    }

    public String generatePlanForDeploys(List<OpsAppDeployEntity> installDeploys, List<OpsAppDeployEntity> deployDeploys, List<OpsAppDeployEntity> restartDeploys, boolean isSyncRepository) {
        return this.generatePlanForDeploys(installDeploys, true, deployDeploys, true, restartDeploys, true, isSyncRepository);
    }

    public String generatePlanForDeploys(List<OpsAppDeployEntity> installDeploys, Boolean isJoinInsall, List<OpsAppDeployEntity> deployDeploys, Boolean isJoinDeploy, List<OpsAppDeployEntity> restartDeploys, Boolean isJoinRestart, boolean isSyncRepository) {
        String planStr = "";
        String restartExec = this.generateStartPlan(restartDeploys);
        ArrayList<String> installActions = new ArrayList<String>();
        ArrayList<String> installFlumeActions = new ArrayList<String>();
        ArrayList<String> updateConfigActions = new ArrayList<String>();
        ArrayList<String> configAnchorActions = new ArrayList<String>();
        for (OpsAppDeployEntity deploy : installDeploys) {
            installActions.add(deploy.getSeceneResourceId() + "|" + ActionType.Install.getV().toString());
            installFlumeActions.add(deploy.getSeceneResourceId() + "|" + ActionType.InstallFlume.getV().toString());
            updateConfigActions.add(deploy.getSeceneResourceId() + "|" + ActionType.Update.getV().toString());
            configAnchorActions.add(deploy.getSeceneResourceId() + "|" + ActionType.ConfigAnchor.getV().toString());
        }
        ArrayList<List<String>> groupActionList = new ArrayList<List<String>>();
        groupActionList.add(installActions);
        groupActionList.add(installFlumeActions);
        groupActionList.add(updateConfigActions);
        groupActionList.add(configAnchorActions);
        String installExec = this.generatePlanForGroupAction(groupActionList, isJoinInsall);
        ArrayList<String> deployActions = new ArrayList<String>();
        for (OpsAppDeployEntity deploy : deployDeploys) {
            if (isSyncRepository) {
                log.info(" isSyncRepository " + isSyncRepository + " add " + ActionType.SyncRepository.getV().toString());
                deployActions.add(deploy.getSeceneResourceId() + "|" + ActionType.SyncRepository.getV().toString());
                continue;
            }
            log.info(" isSyncRepository " + isSyncRepository + " add " + ActionType.Deploy.getV().toString());
            deployActions.add(deploy.getSeceneResourceId() + "|" + ActionType.Deploy.getV().toString());
        }
        groupActionList = new ArrayList();
        groupActionList.add(deployActions);
        String deployExec = this.generatePlanForGroupAction(groupActionList, isJoinDeploy);
        planStr = OpsAppDeployFacade.appendJoin(planStr, installExec);
        planStr = OpsAppDeployFacade.appendJoin(planStr, deployExec);
        planStr = OpsAppDeployFacade.appendJoin(planStr, restartExec);
        return planStr;
    }

    public String generatePlanForGroupAction(List<List<String>> groupActionList, Boolean isJoin) {
        String planStr = "";
        for (List<String> actionList : groupActionList) {
            String actions = StringUtils.join(actionList, (String)(isJoin != false ? "," : ",JOIN,"));
            planStr = OpsAppDeployFacade.appendJoin(planStr, actions);
        }
        return planStr;
    }

    public ResponseObject deployProduct(Long appId, EnvTypes env, String appVersionCode) {
        ResponseObject responseObject = Jdk21Product.route(this, appId, env, appVersionCode, null);
        if (responseObject != null) {
            return responseObject;
        }
        Jdk21PhaseOne.closeDeployment(appId);
        ResponseObject obj = new ResponseObject();
        try {
            ResponseObject checkPermitted;
            OpsAppEntity app = (OpsAppEntity)this.opsAppService.findOne((Serializable)appId);
            List deploys = this.opsAppDeployService.findByAppEnvAndAppIdOrderByBuildSeqAsc(env.name(), appId);
            VmServiceFactory vmFactory = new VmServiceFactory(this.remoteService);
            List vmlist = vmFactory.getVmListByAppTypeAndEnv(AppType.getAppType((String)app.getAppType()), env, app.getAppName());
            if (vmlist == null || vmlist.size() <= 0) {
                obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
                obj.setMassage("vm\u4fe1\u606f\u4e3a\u7a7a");
                return obj;
            }
            OpsAppVersionEntity version = null;
            if (StringUtils.isNotEmpty((CharSequence)appVersionCode)) {
                version = this.opsAppVersionService.findByAppVersionCode(appVersionCode);
            }
            Long versionId = null;
            if (version != null) {
                versionId = (Long)version.getId();
            }
            ArrayList<ToVm> newInstallList = new ArrayList();
            ArrayList<OpsAppDeployEntity> deployList = new ArrayList<OpsAppDeployEntity>();
            String execStr = "";
            String resourceIds = "";
            if (deploys != null && deploys.size() > 0) {
                this.deployDiffVmList(deploys, vmlist, newInstallList, deployList);
            } else {
                newInstallList = vmlist;
            }
            String installExecStr = this.deployInstallAll(deployList);
            if (StringUtils.isNotEmpty((CharSequence)installExecStr)) {
                execStr = execStr + installExecStr;
            }
            if (newInstallList.size() > 0) {
                List<OpsAppDeployEntity> newDeploys = this.deployCreateByVmList(newInstallList, versionId, app, env, "0");
                for (OpsAppDeployEntity deploy : newDeploys) {
                    execStr = this.deployExecInstallStr(deploy, deploy.getSeceneResourceId() + "", execStr);
                    deployList.add(deploy);
                }
            }
            if ((checkPermitted = this.checkPermitted(deployList, (Boolean)false)) != null) {
                return checkPermitted;
            }
            OpsAppDeployEntity firstDeploy = (OpsAppDeployEntity)deployList.get(0);
            execStr = this.deployExecRsyncStrBySim(firstDeploy, execStr);
            for (OpsAppDeployEntity opsAppDeployEntity : deployList) {
                resourceIds = resourceIds + opsAppDeployEntity.getSeceneResourceId() + ",";
                execStr = this.deployRsyncExec(opsAppDeployEntity, resourceIds, appVersionCode, execStr);
            }
            String exec = this.generateStartPlan(deployList);
            execStr = OpsAppDeployFacade.appendJoin(execStr, exec);
            if (firstDeploy != null) {
                firstDeploy.setPlanName("\u751f\u4ea7\u90e8\u7f72-\u5e94\u7528");
                this.deployExec(firstDeploy, execStr, firstDeploy.getAppId(), OpsEnums.PLANT_OBJECT_TYPE.APP_TYPE.getValue());
            }
        }
        catch (Exception e) {
            log.error("==OpsAppDeployService==deployAll===error==", (Throwable)e);
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL500.getValue());
            obj.setMassage(ResponseObject.RESPONSE_CODE.FAIL500.getMessage());
            return obj;
        }
        return obj;
    }

    /*
     * WARNING - Removed try catching itself - possible behaviour change.
     */
    public ResponseObject deployAllProduct(List<Long> appIds, EnvTypes env, String appVersionCode, String publishCode) {
        ArrayList<OpsAppDeployEntity> deployList;
        OpsAppDeployEntity firstDeploy;
        String exec;
        String execStr;
        Long objectId;
        ResponseObject obj;
        block6: {
            ResponseObject responseObject = Jdk21Product.batchGuard(appIds, env, appVersionCode, publishCode);
            if (responseObject != null) {
                return responseObject;
            }
            obj = new ResponseObject();
            objectId = 0L;
            objectId = this.getObjectId(appIds, publishCode);
            execStr = "";
            exec = "";
            firstDeploy = null;
            deployList = new ArrayList<OpsAppDeployEntity>();
            this.deployMakeInfo(appIds, env, appVersionCode, deployList);
            ResponseObject checkPermitted = this.checkPermitted(deployList, (Boolean)false);
            if (checkPermitted == null) break block6;
            ResponseObject responseObject2 = checkPermitted;
            return responseObject2;
        }
        execStr = this.deployInstallAll(deployList);
        exec = this.deployUpdateSVNConfig(deployList, true);
        execStr = OpsAppDeployFacade.appendJoin(execStr, exec);
        exec = this.rsyncAll(deployList, false);
        execStr = OpsAppDeployFacade.appendJoin(execStr, exec);
        exec = this.generateStartPlan(deployList);
        execStr = OpsAppDeployFacade.appendJoin(execStr, exec);
        firstDeploy = (OpsAppDeployEntity)deployList.get(0);
        if (firstDeploy != null) {
            firstDeploy.setPlanName("\u7ebf\u4e0a\u4e00\u952e\u90e8\u7f72");
            this.deployExec(firstDeploy, execStr, objectId, OpsEnums.PLANT_OBJECT_TYPE.ONLINE_ALL_TYPE.getValue());
        } else {
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
            obj.setMassage("vm\u4fe1\u606f\u4e3a\u7a7a");
        }
        return obj;
    }

    private void deployMakeInfo(List<Long> appIds, EnvTypes env, String appVersionCode, List<OpsAppDeployEntity> deployList) {
        for (Long appId : appIds) {
            OpsAppVersionEntity version = null;
            Long versionId = null;
            OpsAppEntity app = (OpsAppEntity)this.opsAppService.findOne((Serializable)appId);
            if (StringUtils.isEmpty((CharSequence)appVersionCode)) {
                version = this.opsAppVersionService.getOpsAppVersionByAppIdDesc(appId);
                if (version == null) continue;
                versionId = (Long)version.getId();
            }
            List deploys = this.opsAppDeployService.findByAppEnvAndAppIdOrderByBuildSeqAsc(env.name(), appId);
            VmServiceFactory vmFactory = new VmServiceFactory(this.remoteService);
            List vmlist = vmFactory.getVmListByAppTypeAndEnv(AppType.getAppType((String)app.getAppType()), env, app.getAppName());
            if (vmlist == null || vmlist.size() <= 0) continue;
            List<ToVm> newInstallList = new ArrayList();
            if (deploys != null && deploys.size() > 0) {
                if (versionId != null) {
                    for (OpsAppDeployEntity deploy : deploys) {
                        AbstractOpsManageAppExecutor manage = AbstractOpsManageAppServiceFactory.getAbstractManageAppService((OpsAppDeployEntity)deploy);
                        manage.updateVersion(versionId);
                        manage.updateConfig();
                    }
                }
                this.deployDiffVmList(deploys, vmlist, newInstallList, deployList);
            } else {
                newInstallList = vmlist;
            }
            if (newInstallList.size() <= 0) continue;
            List<OpsAppDeployEntity> newDeploys = this.deployCreateByVmList(newInstallList, versionId, app, env, "0");
            deployList.addAll(newDeploys);
        }
    }

    public void deployExec(OpsAppDeployEntity deploy, String rsyncResourceIds, String execStr) {
        AbstractOpsManageAppExecutor manage = AbstractOpsManageAppServiceFactory.getAbstractManageAppService((OpsAppDeployEntity)deploy);
        if (!StringUtils.isNotEmpty((CharSequence)rsyncResourceIds)) {
            rsyncResourceIds = deploy.getSeceneResourceId() + "";
        }
        manage.setRsyncScenceSourceIds(rsyncResourceIds);
        manage.setOpsAppDeployService(this.opsAppDeployService);
        manage.deploy();
        execStr = manage.execTriggerStr(execStr);
        this.deployExec(deploy, execStr, deploy.getAppId(), OpsEnums.PLANT_OBJECT_TYPE.APP_TYPE.getValue());
    }

    public String deployRsyncExec(OpsAppDeployEntity deploy, String rsyncResourceIds, String versionCode, String execStr) {
        AbstractOpsManageAppExecutor manage = AbstractOpsManageAppServiceFactory.getAbstractManageAppService((OpsAppDeployEntity)deploy);
        if (!StringUtils.isNotEmpty((CharSequence)rsyncResourceIds)) {
            rsyncResourceIds = deploy.getSeceneResourceId() + "";
        }
        manage.setRsyncScenceSourceIds(rsyncResourceIds);
        manage.setOpsAppDeployService(this.opsAppDeployService);
        manage.rsyncByVersionCode(versionCode);
        manage.rsync();
        execStr = manage.execTriggerStr(execStr);
        return execStr;
    }

    public String pullOutLog(OpsAppDeployEntity deploy, String execStr, String logDate) {
        AbstractOpsManageAppExecutor manage = AbstractOpsManageAppServiceFactory.getAbstractManageAppService((OpsAppDeployEntity)deploy);
        manage.setOpsAppDeployService(this.opsAppDeployService);
        manage.pullOutLog();
        manage.updateLogDate(logDate);
        execStr = manage.execTriggerStr(execStr);
        return execStr;
    }

    public String deployExecInstallStrBySim(OpsAppDeployEntity deploy, String rsyncResourceIds, Boolean isDeploy, String execStr) {
        AbstractOpsManageAppExecutor manage = AbstractOpsManageAppServiceFactory.getAbstractManageAppService((OpsAppDeployEntity)deploy);
        manage.setRsyncScenceSourceIds(rsyncResourceIds);
        manage.setOpsAppDeployService(this.opsAppDeployService);
        if (deploy.getSeceneResourceId() != null && !isDeploy.booleanValue()) {
            return "";
        }
        if (deploy.getSeceneResourceId() == null) {
            manage.createScene();
            manage.createVm();
            manage.createSceneResource();
            if (!"1".equals(deploy.getIsImport())) {
                manage.setProp();
                manage.updateConfig();
            }
            manage.installEnv();
            manage.configEnv();
        }
        if (isDeploy.booleanValue()) {
            manage.deploy();
        }
        return manage.execTriggerStr(execStr);
    }

    public String deployExecInstallStr(OpsAppDeployEntity deploy, String execStr) {
        AbstractOpsManageAppExecutor manage = AbstractOpsManageAppServiceFactory.getAbstractManageAppService((OpsAppDeployEntity)deploy);
        manage.setOpsAppDeployService(this.opsAppDeployService);
        manage.initConfigProp();
        manage.updateConfig();
        manage.installEnv();
        manage.configEnv();
        return manage.execTriggerStr(execStr);
    }

    public String deployExecRsyncStrBySim(OpsAppDeployEntity deploy, String execStr) {
        AbstractOpsManageAppExecutor manage = AbstractOpsManageAppServiceFactory.getAbstractManageAppService((OpsAppDeployEntity)deploy);
        manage.setOpsAppDeployService(this.opsAppDeployService);
        if (deploy.getSeceneResourceId() == null) {
            return "";
        }
        manage.rsyncCenter();
        return manage.execTriggerStr(execStr);
    }

    public String deployExecInstallStr(OpsAppDeployEntity deploy, String rsyncResourceIds, String execStr) {
        AbstractOpsManageAppExecutor manage = AbstractOpsManageAppServiceFactory.getAbstractManageAppService((OpsAppDeployEntity)deploy);
        manage.setRsyncScenceSourceIds(rsyncResourceIds);
        manage.setOpsAppDeployService(this.opsAppDeployService);
        manage.createScene();
        manage.createVm();
        manage.createSceneResource();
        if (!"1".equals(deploy.getIsImport())) {
            manage.setProp();
            manage.updateConfig();
        }
        manage.installEnv();
        manage.configEnv();
        return manage.execTriggerStr(execStr);
    }

    private void deployDiffVmList(List<OpsAppDeployEntity> deploys, List<ToVm> vmlist, List<ToVm> newInstallList, List<OpsAppDeployEntity> deployList) {
        HashMap<Long, OpsAppDeployEntity> deployMap = new HashMap<Long, OpsAppDeployEntity>();
        for (OpsAppDeployEntity deploy : deploys) {
            deployMap.put(deploy.getVmId(), deploy);
        }
        for (ToVm vm : vmlist) {
            if (!deployMap.containsKey(vm.getId())) {
                newInstallList.add(vm);
                continue;
            }
            deployList.add((OpsAppDeployEntity)deployMap.get(vm.getId()));
        }
    }

    /*
     * WARNING - void declaration
     */
    public List<OpsAppDeployEntity> deployCreateByVmList(List<ToVm> list, Long appVersionId, OpsAppEntity app, EnvTypes env, String isImport) {
        void var4_4;
        void var3_3;
        ArrayList<OpsAppDeployEntity> deploylist = new ArrayList<OpsAppDeployEntity>();
        for (ToVm toVm : list) {
            OpsAppDeployEntity deploy = this.deployCreateDeployByInfo((Long)toVm.getId(), appVersionId, app.getAppType(), env.name(), (Long)app.getId(), isImport);
            deploylist.add(deploy);
        }
        ArrayList<OpsAppDeployEntity> arrayList = deploylist;
        Jdk21Product.initializeScaledNodes(arrayList, (OpsAppEntity)var3_3, (EnvTypes)var4_4);
        return arrayList;
    }

    /*
     * WARNING - void declaration
     */
    public List<OpsAppDeployEntity> deployCreateByVmListByImport(List<ToVm> list, Long appVersionId, OpsAppEntity app, EnvTypes env) {
        void var4_4;
        void var3_3;
        ArrayList<OpsAppDeployEntity> deploylist = new ArrayList<OpsAppDeployEntity>();
        if (AppType.Lib.name().equalsIgnoreCase(app.getAppType())) {
            Searchable searchable = Searchable.newSearchable();
            searchable.addSearchFilter("ip", SearchOperator.in, (Object)"10.200.4.55");
            List vmlist = this.vmCfgService.findAllWithNoPageNoSort(searchable);
            if (vmlist != null && vmlist.size() > 0) {
                OpsAppDeployEntity deploy = this.deployCreateByInfoByImport((Long)((ToVm)vmlist.get(0)).getId(), appVersionId, app.getAppType(), env.name(), (Long)app.getId());
                deploylist.add(deploy);
            }
        } else {
            for (ToVm toVm : list) {
                OpsAppDeployEntity deploy = this.deployCreateByInfoByImport((Long)toVm.getId(), appVersionId, app.getAppType(), env.name(), (Long)app.getId());
                deploylist.add(deploy);
            }
        }
        ArrayList<OpsAppDeployEntity> arrayList = deploylist;
        Jdk21Product.initializeScaledNodes(arrayList, (OpsAppEntity)var3_3, (EnvTypes)var4_4);
        return arrayList;
    }

    private OpsAppDeployEntity deployCreateDeployByInfo(Long vmId, Long appVersionId, String appType, String env, Long appId, String isImport) {
        OpsAppDeployEntity m = new OpsAppDeployEntity();
        m.setConfigId(null);
        m.setAppEnv(env);
        m.setAppLastDeployTime(new Date());
        m.setAppVersionId(appVersionId);
        m.setDeployType(appType);
        m.setStep(DeployStep.CREATE_ENV.getV());
        m.setNeedInstall(Long.valueOf(1L));
        m.setIsImport(isImport);
        m.setVmId(vmId);
        ToVm toVm = (ToVm)this.vmCfgService.findOne((Serializable)vmId);
        if (toVm != null) {
            m.setIp(toVm.getIp());
        }
        m.setAppId(appId);
        m.setUpdateTime(new Date());
        m.setBuildSeq(Integer.valueOf(1));
        m.setStatus(Integer.valueOf(DeployStatus.RUNNING.getValue()));
        m.setAppEnv(env);
        return (OpsAppDeployEntity)this.opsAppDeployService.save((AbstractEntity)m);
    }

    private OpsAppDeployEntity deployCreateByInfoByImport(Long vmId, Long appVersionId, String appType, String env, Long appId) {
        OpsAppDeployEntity m = new OpsAppDeployEntity();
        m.setConfigId(null);
        m.setAppEnv(env);
        m.setAppLastDeployTime(new Date());
        m.setAppVersionId(appVersionId);
        m.setDeployType(appType);
        m.setStep(DeployStep.CREATE_ENV.getV());
        m.setNeedInstall(Long.valueOf(0L));
        m.setIsImport("0");
        m.setVmId(vmId);
        ToVm toVm = (ToVm)this.vmCfgService.findOne((Serializable)vmId);
        if (toVm != null) {
            m.setIp(toVm.getIp());
        }
        m.setAppId(appId);
        m.setUpdateTime(new Date());
        m.setBuildSeq(Integer.valueOf(1));
        m.setStatus(Integer.valueOf(DeployStatus.RUNNING.getValue()));
        m.setAppEnv(env);
        return (OpsAppDeployEntity)this.opsAppDeployService.save((AbstractEntity)m);
    }

    public ResponseObject deploySimulationByDeployId(Long deployId, Long appId, EnvTypes env, String gitVersion, Long optId, String optName) {
        Jdk21PhaseOne.closeDeployment(appId);
        ResponseObject obj = new ResponseObject();
        try {
            OpsAppEntity app = (OpsAppEntity)this.opsAppService.findOne((Serializable)appId);
            OpsAppDeployEntity opsApp = (OpsAppDeployEntity)this.opsAppDeployService.findOne((Serializable)deployId);
            OpsAppVersionEntity version = null;
            version = this.opsAppDeployService.createAppVersion((Long)app.getId(), "simclick", gitVersion, optId, optName);
            Long versionId = (Long)version.getId();
            ArrayList vmlist = Lists.newArrayList((Object[])new ToVm[]{(ToVm)this.vmCfgService.findOne((Serializable)opsApp.getVmId())});
            ArrayList newInstallList = new ArrayList();
            ArrayList<OpsAppDeployEntity> deployList = new ArrayList<OpsAppDeployEntity>();
            String execStr = "";
            ArrayList deploys = Lists.newArrayList((Object[])new OpsAppDeployEntity[]{opsApp});
            if (opsApp.getNeedInstall() != null && opsApp.getNeedInstall() != 1L) {
                this.deployDiffVmList(deploys, vmlist, newInstallList, deployList);
            } else {
                newInstallList = vmlist;
            }
            if (newInstallList.size() > 0) {
                this.opsAppDeployService.updateDeployByVmList((List)newInstallList, app, env, opsApp, null, gitVersion, optId, optName);
                deployList.add(opsApp);
            }
            OpsAppDeployEntity firstDeploy = (OpsAppDeployEntity)deployList.get(0);
            firstDeploy.setAppVersionId(versionId);
            this.opsAppDeployService.update((AbstractEntity)firstDeploy);
            execStr = this.deployInstallAll(deployList);
            String exec = this.deployUpdateSVNConfig(deployList, false);
            execStr = OpsAppDeployFacade.appendJoin(execStr, exec);
            exec = this.deployAll(deployList, false);
            execStr = OpsAppDeployFacade.appendJoin(execStr, exec);
            exec = this.rsyncAll(deployList, false);
            execStr = OpsAppDeployFacade.appendJoin(execStr, exec);
            ResponseObject checkPermitted = this.checkPermitted(deployList, (Boolean)false);
            if (checkPermitted != null) {
                return checkPermitted;
            }
            exec = this.generateStartPlan(deployList);
            execStr = OpsAppDeployFacade.appendJoin(execStr, exec);
            firstDeploy.setPlanName("\u90e8\u7f72");
            this.deployExec(firstDeploy, execStr, deployId, OpsEnums.PLANT_OBJECT_TYPE.DEPLOY_TYPE.getValue());
        }
        catch (Exception e) {
            log.error("==OpsAppDeployService==deployAll===error==", (Throwable)e);
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL500.getValue());
            obj.setMassage(ResponseObject.RESPONSE_CODE.FAIL500.getMessage());
            return obj;
        }
        return obj;
    }

    public ResponseObject logAppByIp(String logDate, Long deployId) {
        ResponseObject obj = new ResponseObject();
        OpsAppDeployEntity opsAppDeployEntity = (OpsAppDeployEntity)this.opsAppDeployService.findOne((Serializable)deployId);
        String execStr = "";
        execStr = this.pullOutLog(opsAppDeployEntity, execStr, logDate);
        opsAppDeployEntity.setPlanName("\u62c9\u53d6\u65e5\u5fd7");
        this.deployExec(opsAppDeployEntity, execStr, deployId, OpsEnums.PLANT_OBJECT_TYPE.DEPLOY_TYPE.getValue());
        return obj;
    }

    public ResponseObject deployProductByDeployId(Long appId, EnvTypes env, String appVersionCode, Long deployId, String gitVersion, Long optId, String optName) {
        ResponseObject responseObject = Jdk21Product.route(this, appId, env, appVersionCode, deployId);
        if (responseObject != null) {
            return responseObject;
        }
        ResponseObject obj = new ResponseObject();
        try {
            OpsAppEntity app = (OpsAppEntity)this.opsAppService.findOne((Serializable)appId);
            OpsAppDeployEntity opsApp = (OpsAppDeployEntity)this.opsAppDeployService.findOne((Serializable)deployId);
            ResponseObject checkPermitted = this.checkPermitted(opsApp, (Boolean)false);
            if (checkPermitted != null) {
                return checkPermitted;
            }
            ArrayList vmlist = Lists.newArrayList((Object[])new ToVm[]{(ToVm)this.vmCfgService.findOne((Serializable)opsApp.getVmId())});
            ArrayList newInstallList = new ArrayList();
            ArrayList<OpsAppDeployEntity> deployList = new ArrayList<OpsAppDeployEntity>();
            String execStr = "";
            String resourceIds = "";
            ArrayList deploys = Lists.newArrayList((Object[])new OpsAppDeployEntity[]{opsApp});
            if (opsApp.getNeedInstall() != null && opsApp.getNeedInstall() != 1L) {
                this.deployDiffVmList(deploys, vmlist, newInstallList, deployList);
            } else {
                newInstallList = vmlist;
            }
            if (newInstallList.size() > 0) {
                this.opsAppDeployService.updateDeployByVmList((List)newInstallList, app, env, opsApp, appVersionCode, gitVersion, optId, optName);
                deployList.add(opsApp);
                execStr = this.deployExecInstallStr(opsApp, opsApp.getSeceneResourceId() + "", execStr);
            }
            OpsAppDeployEntity firstDeploy = (OpsAppDeployEntity)deployList.get(0);
            this.opsAppDeployService.save((AbstractEntity)firstDeploy);
            String exec = this.deployUpdateSVNConfig(deployList, true);
            execStr = OpsAppDeployFacade.appendJoin(execStr, exec);
            for (OpsAppDeployEntity opsAppDeployEntity : deployList) {
                resourceIds = resourceIds + opsAppDeployEntity.getSeceneResourceId() + ",";
                execStr = this.deployRsyncExec(opsAppDeployEntity, resourceIds, appVersionCode, execStr);
            }
            exec = this.generateStartPlan(deployList);
            execStr = OpsAppDeployFacade.appendJoin(execStr, exec);
            firstDeploy.setPlanName("\u751f\u4ea7\u90e8\u7f72-\u5355\u53f0");
            this.deployExec(firstDeploy, execStr, deployId, OpsEnums.PLANT_OBJECT_TYPE.DEPLOY_TYPE.getValue());
        }
        catch (Exception e) {
            log.error("==OpsAppDeployService==deployAll===error==", (Throwable)e);
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL500.getValue());
            obj.setMassage(ResponseObject.RESPONSE_CODE.FAIL500.getMessage());
            return obj;
        }
        return obj;
    }

    public List<DeployInfo> convertAppDeployToFrontInfo(String envType, OpsAppEntity app, List<OpsAppDeployEntity> deploys, Boolean needProjectInfo) {
        ArrayList<DeployInfo> deployInfos = new ArrayList<DeployInfo>();
        if (deploys != null && deploys.size() > 0) {
            for (OpsAppDeployEntity opsAppDeploy : deploys) {
                DeployInfo info = new DeployInfo();
                OpsAppDeployEntity opsAppDeploySrc = opsAppDeploy;
                if (AppType.isLink((String)opsAppDeploy.getDeployType())) {
                    OpsAppDeployEntity opsAppDeployLink = this.opsAppDeployService.getLinkedDeploy(opsAppDeploy);
                    if (opsAppDeployLink == null) continue;
                    opsAppDeploySrc = opsAppDeployLink;
                    info.setDeployLink(Boolean.valueOf(true));
                }
                info.setDeploySrcId((Long)opsAppDeploy.getId());
                info.setDeployId((Long)opsAppDeploySrc.getId());
                info.setAppVersion(opsAppDeploySrc.getAppVersionId() + "");
                info.setConfigId(opsAppDeploySrc.getConfigId());
                info.setSceneId(opsAppDeploySrc.getSceneId());
                info.setServiceGroup(opsAppDeploySrc.getServiceGroup());
                if (opsAppDeploySrc.getVmId() != null) {
                    ToVm tovm = (ToVm)this.vMService.findOne((Serializable)opsAppDeploySrc.getVmId());
                    info.setIp(tovm.getIp());
                    opsAppDeploySrc.setIp(tovm.getIp());
                }
                if (needProjectInfo.booleanValue() || info.getDeployLink().booleanValue()) {
                    OpsProjectEntity opsProject;
                    Long l = needProjectInfo != false ? opsAppDeploy.getConfigId() : opsAppDeploySrc.getConfigId();
                    OpsAppInstanceConfigService opsAppInstanceConfigService = this.opsAppInstanceConfigService;
                    OpsAppInstanceConfig opsAppInstanceConfig = null;
                    opsAppInstanceConfig = Jdk21SharedTestShrinkage.findConfigForCard(opsAppInstanceConfigService, l);
                    OpsAppInstanceConfig opsAppInstanceConfig2 = opsAppInstanceConfig;
                    if (opsAppInstanceConfig2 != null && (opsProject = (OpsProjectEntity)this.opsProjectService.findOne((Serializable)opsAppInstanceConfig2.getProjectId())) != null) {
                        info.setProjectId((Long)opsProject.getId());
                        info.setProjectName((info.getDeployLink() != false ? "L-" : "") + opsProject.getProjectName());
                    }
                }
                Integer appStatus = 0;
                if (!AppType.MiddleWare.name().equalsIgnoreCase(app.getDefaultContrVersionType())) {
                    appStatus = OpsDubboAdminAppStatusUtils.getAppStatus((String)envType, (String)app.getDubboName(), (String)info.getIp());
                    info.setAppStatus(appStatus);
                }
                info.setAppStatus(appStatus);
                Integer appHttpStatus = this.opsAppStatusService.getAppHttpStatus(envType, (Long)app.getId(), info.getIp());
                info.setAppHttpStatus(appHttpStatus);
                info.setViewFrameColor(this.opsAppStatusService.getViewFrameColor(appStatus, appHttpStatus));
                this.opsAppDeployService.getStatus(opsAppDeploySrc, info);
                deployInfos.add(info);
            }
        }
        return deployInfos;
    }

    public static void main(String[] args) {
        for (int i = 0; i < 15; ++i) {
            System.out.println(i % 4);
        }
    }
}
