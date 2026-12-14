/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  com.alibaba.dubbo.common.utils.StringUtils
 *  com.lvmama.prism.common.entity.OpsBaseEntity
 *  com.lvmama.prism.common.entity.http.ResponseModel
 *  com.lvmama.prism.common.entity.http.ResponseObject
 *  com.lvmama.prism.common.entity.search.SearchOperator
 *  com.lvmama.prism.common.entity.search.Searchable
 *  com.lvmama.prism.common.inject.annotation.BaseComponent
 *  com.lvmama.prism.common.web.controller.BaseRestResCRUDController
 *  javax.servlet.http.HttpServletRequest
 *  org.springframework.beans.factory.annotation.Autowired
 *  org.springframework.stereotype.Controller
 *  org.springframework.ui.Model
 *  org.springframework.validation.BindingResult
 *  org.springframework.web.bind.annotation.RequestMapping
 *  org.springframework.web.bind.annotation.RequestMethod
 *  org.springframework.web.bind.annotation.ResponseBody
 *  org.springframework.web.servlet.mvc.support.RedirectAttributes
 */
package com.lvmama.ops.instance.controller;

import com.alibaba.dubbo.common.utils.StringUtils;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.app.service.OpsAppService;
import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.extra.OpsAppDeployFacade;
import com.lvmama.ops.deploy.service.OpsAppDeployService;
import com.lvmama.ops.deploy.service.RemoteService;
import com.lvmama.ops.instance.entity.OpsAppInstanceConfig;
import com.lvmama.ops.instance.entity.VmInfo;
import com.lvmama.ops.instance.properties.EnvTypes;
import com.lvmama.ops.instance.service.OpsAppInstanceConfigService;
import com.lvmama.plugin.dubboflow.entity.AppType;
import com.lvmama.plugin.dubboflow.property.JdkVersionType;
import com.lvmama.prism.common.entity.OpsBaseEntity;
import com.lvmama.prism.common.entity.http.ResponseModel;
import com.lvmama.prism.common.entity.http.ResponseObject;
import com.lvmama.prism.common.entity.search.SearchOperator;
import com.lvmama.prism.common.entity.search.Searchable;
import com.lvmama.prism.common.inject.annotation.BaseComponent;
import com.lvmama.prism.common.web.controller.BaseRestResCRUDController;
import com.lvmama.theone.build.entity.ToVm;
import com.lvmama.theone.build.service.VMService;
import com.lvmama.theone.build.util.StringUtil;
import java.util.ArrayList;
import java.util.List;
import javax.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller(value="opsAppInstanceConfigController")
@RequestMapping(value={"/ops/instance/config"})
public class OpsAppInstanceConfigController
extends BaseRestResCRUDController<OpsAppInstanceConfig, Long> {
    @Autowired
    @BaseComponent
    OpsAppInstanceConfigService opsAppInstanceConfigService;
    @Autowired
    private OpsAppDeployFacade opsAppDeployFacade;
    @Autowired
    private RemoteService remoteService;
    @Autowired
    OpsAppDeployService opsAppDeployService;
    @Autowired
    VMService vmCfgService;
    @Autowired
    OpsAppService opsAppService;

    public OpsAppInstanceConfigController() {
        this.setResourceIdentity("devops:OpsProjects:application");
    }

    @RequestMapping(value={"create"}, method={RequestMethod.POST})
    @ResponseBody
    public String create(Model model, OpsAppInstanceConfig m, BindingResult result, RedirectAttributes redirectAttributes, HttpServletRequest request) {
        if (StringUtil.isEmpty(m.getJdkVersion())) {
            m.setJdkVersion(JdkVersionType.JDK17.name());
        }
        m.setAppType(((OpsAppEntity)this.opsAppService.findOne(m.getAppId())).getAppType());
        this.saveVminfo(m);
        String ret = super.create(model, m, result, redirectAttributes, request);
        com.lvmama.ops.jdk21.Jdk21Lifecycle.onInstanceConfigSaved(m.getId());
        return ret;
    }

    @RequestMapping(value={"queryVm"}, method={RequestMethod.GET})
    @ResponseBody
    public String queryVminfo(String env, String appName) {
        ResponseObject respone = new ResponseObject();
        List<ToVm> vmlist = this.remoteService.queryRemoteVmList(env, appName);
        ArrayList vminfoList = new ArrayList();
        for (ToVm toVm : vmlist) {
            VmInfo vm = new VmInfo();
            vm.setIp(toVm.getIp());
            vm.setVmId((Long)toVm.getId());
        }
        respone.setObj(vminfoList);
        return ResponseObject.tojson((ResponseObject)respone);
    }

    private void saveVminfo(OpsAppInstanceConfig m) {
        String vmids = "";
        if (AppType.Lib.name().equalsIgnoreCase(m.getAppType())) {
            Searchable searchable = Searchable.newSearchable();
            searchable.addSearchFilter("ip", SearchOperator.in, (Object)"10.200.4.55");
            List vmlist = this.vmCfgService.findAllWithNoPageNoSort(searchable);
            if (vmlist != null && vmlist.size() > 0) {
                m.setIps(((ToVm)((Object)vmlist.get(0))).getIp());
                m.setVmIds(((ToVm)((Object)vmlist.get(0))).getId() + "");
            }
        } else {
            if (StringUtils.isEmpty((String)m.getIps())) {
                return;
            }
            List<ToVm> list = this.remoteService.queryRemoteVmList(m.getIps());
            if (list.size() > 0) {
                for (ToVm info : list) {
                    vmids = vmids + info.getId() + ",";
                }
                vmids = vmids.substring(0, vmids.length() - 1);
                m.setVmIds(vmids);
            }
        }
    }

    public String delete(OpsAppInstanceConfig m, HttpServletRequest request) {
        List<OpsAppDeployEntity> list = this.opsAppDeployService.findByAppEnvAndConfigIdOrderByBuildSeqAsc(EnvTypes.TEST.name(), (Long)m.getId());
        if (list != null) {
            for (OpsAppDeployEntity opsAppDeploy : list) {
                this.opsAppDeployFacade.uninstall(opsAppDeploy);
            }
        }
        return super.delete(m, request);
    }

    public String update(Model model, OpsAppInstanceConfig m) {
        ResponseModel response = new ResponseModel();
        if (StringUtils.isNotEmpty((String)m.getIps())) {
            String[] ips = m.getIps().split(",");
            Searchable searchable = Searchable.newSearchable();
            searchable.addSearchFilter("ip", SearchOperator.in, (Object)ips);
            List list = this.vmCfgService.findAllWithNoPageNoSort(searchable);
            if (list != null && list.size() > 0) {
                String vmids = "";
                for (Object item : list) {
                    ToVm toVm = (ToVm) item;
                    vmids = vmids + toVm.getId() + ",";
                }
                m.setVmIds(vmids);
            }
        }
        super.update(model, m);
        Searchable searchable = Searchable.newSearchable();
        searchable.addSearchFilter("configId", SearchOperator.eq, (Object)m.getId());
        List list = this.opsAppDeployService.findAllWithSort(searchable);
        if (list != null && list.size() > 0) {
            for (Object item : list) {
                OpsAppDeployEntity opsAppDeploy = (OpsAppDeployEntity) item;
                this.opsAppDeployService.updateConfigurationProp(opsAppDeploy);
            }
        }
        com.lvmama.ops.jdk21.Jdk21Lifecycle.onInstanceConfigSaved(m.getId());
        return ResponseModel.tojson((ResponseModel)response);
    }
}
