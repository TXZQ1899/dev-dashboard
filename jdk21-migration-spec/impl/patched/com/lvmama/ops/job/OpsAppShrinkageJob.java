package com.lvmama.ops.job;

import com.google.common.collect.Lists;
import com.lvmama.comm.TaskServiceInterface;
import com.lvmama.comm.pet.po.pub.TaskResult;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.app.service.OpsAppService;
import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.repository.OpsAppDeployRepository;
import com.lvmama.ops.deploy.service.OpsAppDeployService;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.ops.instance.service.OpsAppInstanceConfigService;
import com.lvmama.plugin.dubboflow.entity.DeployStep;
import com.lvmama.prism.common.devops.service.ApplicationService;
import com.lvmama.prism.common.entity.AbstractEntity;
import com.lvmama.prism.common.entity.search.SearchOperator;
import com.lvmama.prism.common.entity.search.Searchable;
import com.lvmama.prism.common.entity.search.filter.SearchFilterHelper;
import com.lvmama.theone.build.entity.ToBuild;
import com.lvmama.theone.build.entity.ToVm;
import com.lvmama.theone.build.service.VMService;
import com.lvmama.theone.build.service.log.BuildLogService;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component(value="OpsAppShrinkageJob")
public class OpsAppShrinkageJob
implements TaskServiceInterface {
    private static final Logger log = LoggerFactory.getLogger(OpsAppShrinkageJob.class);
    @Autowired
    private OpsAppInstanceConfigService opsAppInstanceConfigService;
    @Autowired
    private OpsAppDeployRepository opsAppDeployRepository;
    @Autowired
    private ApplicationService applicationService;
    @Autowired
    private OpsAppDeployService opsAppDeployService;
    @Autowired
    OpsAppService opsAppService;
    @Autowired
    private VMService vmCfgService;
    @Autowired
    private BuildLogService buildLogService;

    public TaskResult execute(Long aLong, String s) throws Exception {
        TaskResult result = new TaskResult();
        this.work();
        result.setRunStatus(TaskResult.RUN_STATUS.SUCCESS);
        return result;
    }

    private void work() {
        Searchable searchable = Searchable.newSearchable();
        searchable.addSearchFilter(SearchFilterHelper.newCondition((String)"step", (SearchOperator)SearchOperator.eq, (Object)DeployStep.SHRINKAGE.getV()));
        List opsApps = this.opsAppDeployService.findAllWithNoPageNoSort(searchable);
        if (opsApps == null || opsApps.size() < 1) {
            return;
        }
        for (Object opsAppObj : opsApps) {
            OpsAppDeployEntity opsApp = (OpsAppDeployEntity)opsAppObj;
            Integer buildId = opsApp.getBuildSeq();
            ToBuild build = this.buildLogService.findBuildLog(buildId.longValue());
            if (build == null || build.getStatus() == null || !build.getStatus().contains("SUCCESS")) continue;
            this.shrinkage(opsApp);
        }
        this.forceShrinkage();
    }

    private void forceShrinkage() {
        Searchable searchable = Searchable.newSearchable();
        searchable.addSearchFilter(SearchFilterHelper.newCondition((String)"step", (SearchOperator)SearchOperator.eq, (Object)DeployStep.SHRINKAGE_FORCE.getV()));
        List opsAppDeployEntityList = this.opsAppDeployService.findAllWithNoPageNoSort(searchable);
        if (opsAppDeployEntityList == null || opsAppDeployEntityList.size() < 1) {
            return;
        }
        for (Object opsAppObj : opsAppDeployEntityList) {
            OpsAppDeployEntity opsApp = (OpsAppDeployEntity)opsAppObj;
            this.shrinkage(opsApp);
        }
    }

    private void shrinkage(OpsAppDeployEntity deploy) {
        try {
            ArrayList ips = Lists.newArrayList();
            ToVm toVm = (ToVm)this.vmCfgService.findOne(deploy.getVmId());
            ips.add(toVm.getIp());
            OpsAppEntity opsAppEntity = (OpsAppEntity)this.opsAppService.findOne(deploy.getAppId());
            String appName = opsAppEntity.getAppName();
            this.shrinkNodeFromConfig(deploy);
            this.opsAppDeployService.delete(deploy);
            this.applicationService.upperOrDoneApplicationServer(appName, (List)ips, true);
        }
        catch (Exception ex) {
            log.error(String.format("\u7f29\u5bb9\u5f02\u5e38:%s", ex));
        }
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
