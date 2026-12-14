package com.lvmama.ops.app.service;

import com.google.common.collect.Lists;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.app.repository.OpsAppRepository;
import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.enums.OpsEnums;
import com.lvmama.ops.deploy.extra.AbstractOpsManageAppExecutor;
import com.lvmama.ops.deploy.extra.OpsAppDeployFacade;
import com.lvmama.ops.deploy.factory.AbstractOpsManageAppServiceFactory;
import com.lvmama.ops.deploy.repository.OpsAppDeployRepository;
import com.lvmama.ops.deploy.service.OpsAppDeployService;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.ops.instance.service.OpsAppInstanceConfigService;
import com.lvmama.plugin.dubboflow.entity.AppType;
import com.lvmama.plugin.dubboflow.entity.DeployStep;
import com.lvmama.prism.common.devops.service.ApplicationService;
import com.lvmama.prism.common.entity.AbstractEntity;
import com.lvmama.prism.common.entity.http.ResponseObject;
import com.lvmama.prism.common.entity.search.SearchOperator;
import com.lvmama.prism.common.entity.search.Searchable;
import com.lvmama.prism.common.entity.search.filter.SearchFilterHelper;
import com.lvmama.prism.common.inject.annotation.BaseComponent;
import com.lvmama.prism.common.service.BaseService;
import com.lvmama.theone.build.constant.YesNo;
import com.lvmama.theone.build.entity.ToBuild;
import com.lvmama.theone.build.entity.ToVm;
import com.lvmama.theone.build.service.VMService;
import com.lvmama.theone.build.service.log.BuildLogService;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class OpsApplicationShrinkageService
extends BaseService<OpsAppDeployEntity, Long> {
    private static final Logger log = LoggerFactory.getLogger(OpsApplicationShrinkageService.class);
    @Autowired
    @BaseComponent
    private OpsAppDeployRepository opsAppDeployRepository;
    @Autowired
    private OpsAppDeployFacade opsAppDeployFacade;
    @Autowired
    private OpsAppRepository opsAppRepository;
    @Autowired
    private VMService vmCfgService;
    @Autowired
    private ApplicationService applicationService;
    @Autowired
    private OpsAppDeployService opsAppDeployService;
    @Autowired
    private OpsAppInstanceConfigService opsAppInstanceConfigService;
    @Autowired
    private OpsAppService opsAppService;
    @Autowired
    private BuildLogService buildLogService;

    public ResponseObject expansionSimulation(Long appId, String ips) {
        return this.expansion(appId, ips, "SIMULATION");
    }

    public ResponseObject expansionProduct(Long appId, String ips) {
        return this.expansion(appId, ips, "PRODUCT");
    }

    public ResponseObject expansion(Long appId, String ips, String env) {
        ResponseObject obj = new ResponseObject();
        try {
            if (!StringUtils.isNotEmpty((CharSequence)ips)) {
                throw new Exception("\u6269\u5bb9\u7684ip\u5217\u8868\u4e3a\u7a7a\uff01\uff01");
            }
            String[] ipArr = (ips = ips.replaceAll("\uff0c", ",")).split(",");
            if (ipArr.length < 1) {
                throw new Exception("\u6269\u5bb9\u7684ip\u5217\u8868\u4e3a\u7a7a\uff01\uff01");
            }
            OpsAppEntity opsAppEntity = (OpsAppEntity)this.opsAppRepository.findOne(appId);
            this.validate(opsAppEntity, ipArr);
            ArrayList vmIdList = Lists.newArrayList();
            for (String ip : ipArr) {
                Searchable searchable = Searchable.newSearchable();
                searchable.addSearchFilter(SearchFilterHelper.newCondition((String)"ip", (SearchOperator)SearchOperator.eq, (Object)ip.trim()));
                List vmList = this.vmCfgService.findAllWithNoPageNoSort(searchable);
                if (vmList != null && vmList.size() > 0) {
                    vmIdList.add(((ToVm)((Object)vmList.get(0))).getId());
                    continue;
                }
                ToVm toVm = new ToVm();
                toVm.setIp(ip);
                toVm.setChmodPath("/opt");
                toVm.setSudo(YesNo.Yes.getValue());
                toVm.setIsValid(YesNo.Yes.getValue());
                toVm.setVmName(toVm.getIp());
                toVm.setDescription("expansion vm");
                toVm = this.vmCfgService.save(toVm);
                vmIdList.add(toVm.getId());
            }
            for (Long vmId : (List<Long>)vmIdList) {
                OpsAppDeployEntity opsAppDeployEntity = new OpsAppDeployEntity();
                opsAppDeployEntity.setNeedInstall(1L);
                opsAppDeployEntity.setStep(1);
                opsAppDeployEntity.setDeployType(opsAppEntity.getAppType());
                opsAppDeployEntity.setAppId(appId);
                opsAppDeployEntity.setAppEnv(env);
                opsAppDeployEntity.setVmId(vmId);
                ToVm toVm = (ToVm)this.vmCfgService.findOne(vmId);
                if (toVm != null) {
                    opsAppDeployEntity.setIp(toVm.getIp());
                }
                opsAppDeployEntity.setAppLastDeployTime(new Date());
                opsAppDeployEntity.setUpdateTime(new Date());
                this.opsAppDeployRepository.save(opsAppDeployEntity);
            }
            this.applicationService.upperOrDoneApplicationServer(opsAppEntity.getAppName(), Arrays.asList(ipArr), false);
        }
        catch (IllegalArgumentException e) {
            obj.setIsSucess(Boolean.valueOf(false));
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
            obj.setMassage(e.getMessage());
            return obj;
        }
        catch (Exception ex) {
            log.error("\u6269\u5bb9\u5f02\u5e38", (Throwable)ex);
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
            obj.setMassage("\u6269\u5bb9\u5f02\u5e38" + ex.getMessage());
            return obj;
        }
        return obj;
    }

    public ResponseObject shrinkage(String deployIds, boolean isForceShrinkage) {
        ResponseObject obj = new ResponseObject();
        try {
            String[] deploys;
            for (String deployId : deploys = deployIds.split(",")) {
                OpsAppDeployEntity deploy = (OpsAppDeployEntity)this.opsAppDeployService.findOne(Long.valueOf(Long.parseLong(deployId)));
                String exeStr = "";
                if (deploy == null) continue;
                ResponseObject checkPermitted = this.opsAppDeployFacade.checkPermitted(deploy, (Boolean)true);
                if (checkPermitted != null) {
                    return checkPermitted;
                }
                if (AppType.isLink(deploy.getDeployType())) {
                    this.shrinkNodeFromConfig(deploy);
                    this.opsAppDeployService.delete(deploy);
                    continue;
                }
                if (deploy.getSeceneResourceId() == null) {
                    ToVm toVm = (ToVm)this.vmCfgService.findOne(deploy.getVmId());
                    ArrayList ips = Lists.newArrayList();
                    ips.add(toVm.getIp());
                    OpsAppEntity opsAppEntity = (OpsAppEntity)this.opsAppService.findOne(deploy.getAppId());
                    String appName = opsAppEntity.getAppName();
                    this.applicationService.upperOrDoneApplicationServer(appName, (List)ips, true);
                    this.shrinkNodeFromConfig(deploy);
                    this.opsAppDeployService.delete(deploy);
                    continue;
                }
                AbstractOpsManageAppExecutor manage = AbstractOpsManageAppServiceFactory.getAbstractManageAppService(deploy);
                manage.setOpsAppDeployService(this.opsAppDeployService);
                manage.shrinkageEvn();
                deploy.setPlanName("\u7f29\u5bb9");
                exeStr = manage.execTriggerStr(exeStr);
                Long buildId = manage.execStr(exeStr, Long.parseLong(deployId), OpsEnums.PLANT_OBJECT_TYPE.DEPLOY_TYPE.getValue());
                if (isForceShrinkage) {
                    deploy.setStep(DeployStep.SHRINKAGE_FORCE.getV());
                } else {
                    deploy.setStep(DeployStep.SHRINKAGE.getV());
                }
                deploy.setBuildSeq(buildId.intValue());
                this.opsAppDeployService.update(deploy);
            }
        }
        catch (Exception ex) {
            log.error("\u7f29\u5bb9\u5f02\u5e38", (Throwable)ex);
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
            obj.setMassage("\u7f29\u5bb9\u5f02\u5e38" + ex.getMessage());
        }
        return obj;
    }

    void validate(OpsAppEntity opsAppEntity, String[] ipArr) {
        ResponseObject obj = new ResponseObject();
        if (OpsEnums.MiddleWareType.containsAppType(opsAppEntity.getAppType()) && OpsEnums.MiddleWareType.redis.name().equalsIgnoreCase(opsAppEntity.getAppType())) {
            if (OpsEnums.MiddleWareMode.getAppMode(opsAppEntity.getAppMode()) == OpsEnums.MiddleWareMode.STAND_ALONE && ipArr.length > 1) {
                throw new IllegalArgumentException("\u5355\u673aRedis, \u8bf7\u9009\u62e9\u4e00\u53f0\u673a\u5668");
            }
            if (OpsEnums.MiddleWareMode.getAppMode(opsAppEntity.getAppMode()) == OpsEnums.MiddleWareMode.CLUSTER && ipArr.length < 3) {
                throw new IllegalArgumentException("Redis Cluster, \u8bf7\u9009\u62e9\u4e00\u53f0\u4ee5\u4e0a\u673a\u5668");
            }
        } else if (OpsEnums.MiddleWareType.containsAppType(opsAppEntity.getAppType()) && OpsEnums.MiddleWareType.activemq.name().equalsIgnoreCase(opsAppEntity.getAppType())) {
            if (OpsEnums.MiddleWareMode.getAppMode(opsAppEntity.getAppMode()) == OpsEnums.MiddleWareMode.STAND_ALONE && ipArr.length > 1) {
                throw new IllegalArgumentException("\u5355\u673aActivemq, \u8bf7\u9009\u62e9\u4e00\u53f0\u673a\u5668");
            }
            if (OpsEnums.MiddleWareMode.getAppMode(opsAppEntity.getAppMode()) == OpsEnums.MiddleWareMode.MASTER_SLAVE && ipArr.length != 2) {
                throw new IllegalArgumentException("\u4e3b\u5907Activemq, \u8bf7\u9009\u62e92\u53f0\u673a\u5668");
            }
        } else if (OpsEnums.MiddleWareType.containsAppType(opsAppEntity.getAppType()) && OpsEnums.MiddleWareType.NTCrawl.name().equalsIgnoreCase(opsAppEntity.getAppType())) {
            if (OpsEnums.MiddleWareMode.getAppMode(opsAppEntity.getAppMode()) == OpsEnums.MiddleWareMode.STAND_ALONE && ipArr.length > 1) {
                throw new IllegalArgumentException("\u5355\u673aNTCrawl, \u8bf7\u9009\u62e9\u4e00\u53f0\u673a\u5668");
            }
        } else if (OpsEnums.MiddleWareType.containsAppType(opsAppEntity.getAppType()) && OpsEnums.MiddleWareType.URLCrawl.name().equalsIgnoreCase(opsAppEntity.getAppType()) && OpsEnums.MiddleWareMode.getAppMode(opsAppEntity.getAppMode()) == OpsEnums.MiddleWareMode.STAND_ALONE && ipArr.length > 1) {
            throw new IllegalArgumentException("\u5355\u673aURLCrawl, \u8bf7\u9009\u62e9\u4e00\u53f0\u673a\u5668");
        }
    }

    public ResponseObject delInstanceConfig(String configId) {
        ResponseObject obj = new ResponseObject();
        obj.setCode(ResponseObject.RESPONSE_CODE.SUCESS200.getValue());
        try {
            long instanceId = Long.valueOf(configId);
            this.opsAppInstanceConfigService.delete(Long.valueOf(instanceId));
        }
        catch (Exception ex) {
            log.error("\u7f29\u5bb9\u5f02\u5e38", (Throwable)ex);
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
            obj.setMassage(ex.getMessage());
        }
        return obj;
    }

    public ResponseObject judgeShrinkageStatus(String deployIds) {
        ResponseObject obj = new ResponseObject();
        obj.setCode(ResponseObject.RESPONSE_CODE.SUCESS200.getValue());
        try {
            String[] deploys;
            for (String deployId : deploys = deployIds.split(",")) {
                ToBuild build;
                OpsAppDeployEntity deploy = (OpsAppDeployEntity)this.opsAppDeployService.findOne(Long.valueOf(deployId));
                Integer buildId = deploy.getBuildSeq();
                if (buildId == null || buildId == 0 || (build = this.buildLogService.findBuildLog(buildId.longValue())) == null || build.getStatus() == null || !build.getStatus().contains("SUCCESS")) continue;
                obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
                if (build.getBuildException() == null || "".equals(build.getBuildException())) {
                    build.setBuildException("\u672a\u77e5\u5f02\u5e38");
                }
                obj.setMassage(build.getBuildException());
                return obj;
            }
        }
        catch (Exception ex) {
            log.error("\u7f29\u5bb9\u5f02\u5e38", (Throwable)ex);
            obj.setCode(ResponseObject.RESPONSE_CODE.FAIL.getValue());
            obj.setMassage(ex.getMessage());
        }
        return obj;
    }

    /** 缩容修复：仅从实例配置摘除当前节点（vm/ips 清单），配置已无任何节点时才删除整行。 */
    private void shrinkNodeFromConfig(OpsAppDeployEntity deploy) {
        if (deploy.getConfigId() == null) {
            return;
        }
        OpsAppInstanceConfig config = (OpsAppInstanceConfig)this.opsAppInstanceConfigService.findOne(deploy.getConfigId());
        if (config == null) {
            return;
        }
        String vmId = deploy.getVmId() == null ? "" : String.valueOf(deploy.getVmId());
        String ip = deploy.getIp() == null ? "" : deploy.getIp().trim();
        List<String> vmIds = new ArrayList<String>();
        for (String part : (config.getVmIds() == null ? "" : config.getVmIds()).split(",")) {
            if (part.trim().isEmpty()) continue;
            vmIds.add(part.trim());
        }
        List<String> ips = new ArrayList<String>();
        for (String part : (config.getIps() == null ? "" : config.getIps()).split(",")) {
            if (part.trim().isEmpty()) continue;
            ips.add(part.trim());
        }
        boolean changed = vmIds.remove(vmId);
        changed |= ips.remove(ip);
        if (vmIds.isEmpty() && ips.isEmpty()) {
            this.opsAppInstanceConfigService.delete(config.getId());
            return;
        }
        if (!changed) {
            return;
        }
        StringBuilder vmBuf = new StringBuilder();
        for (String one : vmIds) {
            vmBuf.append(one).append(',');
        }
        config.setVmIds(vmBuf.toString());
        StringBuilder ipBuf = new StringBuilder();
        for (String one : ips) {
            if (ipBuf.length() > 0) {
                ipBuf.append(',');
            }
            ipBuf.append(one);
        }
        config.setIps(ipBuf.toString());
        this.opsAppInstanceConfigService.update(config);
    }
}
