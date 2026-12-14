/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.instance.controller;

import com.alibaba.dubbo.common.utils.StringUtils;
import com.lvmama.ops.app.entity.OpsAppEntity;
import com.lvmama.ops.app.service.OpsAppService;
import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.ops.deploy.extra.GeneralJdk21;
import com.lvmama.ops.deploy.extra.Jdk21PhaseOne;
import com.lvmama.ops.deploy.extra.Jdk21ResourceProperties;
import com.lvmama.ops.deploy.extra.Jdk21TestDeployment;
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
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import javax.servlet.http.HttpServletRequest;
import org.apache.shiro.authz.AuthorizationException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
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
        if (GeneralJdk21.enabled() && GeneralJdk21.selected(m.getJdkVersion())) {
            String string;
            if (this.permissionList != null) {
                try {
                    this.permissionList.assertHasUpdatePermission();
                }
                catch (AuthorizationException authorizationException) {
                    return GeneralJdk21.failure("\u65e0\u6d4b\u8bd5\u5b9e\u4f8b\u7f16\u8f91\u6743\u9650");
                }
            }
            if ((string = GeneralJdk21.instanceError(m, null)) != null) {
                return GeneralJdk21.failure(string);
            }
        }
        m.setJdkVersion(Jdk21PhaseOne.checkInstance(m.getAppId(), m.getAppId(), m.getAppType(), m.getJdkVersion()));
        if (StringUtil.isEmpty((String)m.getJdkVersion())) {
            m.setJdkVersion(JdkVersionType.JDK17.name());
        }
        m.setAppType(((OpsAppEntity)this.opsAppService.findOne((Serializable)m.getAppId())).getAppType());
        this.saveVminfo(m);
        return super.create(model, (OpsBaseEntity)m, result, redirectAttributes, request);
    }

    @RequestMapping(value={"queryVm"}, method={RequestMethod.GET})
    @ResponseBody
    public String queryVminfo(String env, String appName) {
        ResponseObject respone = new ResponseObject();
        List vmlist = this.remoteService.queryRemoteVmList(env, appName);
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
        if (Jdk21PhaseOne.pilot(m.getAppId())) {
            m.setVmIds("");
            return;
        }
        String vmids = "";
        if (AppType.Lib.name().equalsIgnoreCase(m.getAppType())) {
            Searchable searchable = Searchable.newSearchable();
            searchable.addSearchFilter("ip", SearchOperator.in, (Object)"10.200.4.55");
            List vmlist = this.vmCfgService.findAllWithNoPageNoSort(searchable);
            if (vmlist != null && vmlist.size() > 0) {
                m.setIps(((ToVm)vmlist.get(0)).getIp());
                m.setVmIds(((ToVm)vmlist.get(0)).getId() + "");
            }
        } else {
            if (StringUtils.isEmpty((String)m.getIps())) {
                return;
            }
            List list = this.remoteService.queryRemoteVmList(m.getIps());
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
        List list = this.opsAppDeployService.findByAppEnvAndConfigIdOrderByBuildSeqAsc(EnvTypes.TEST.name(), (Long)m.getId());
        if (list != null) {
            for (OpsAppDeployEntity opsAppDeploy : list) {
                this.opsAppDeployFacade.uninstall(opsAppDeploy);
            }
        }
        return super.delete((OpsBaseEntity)m, request);
    }

    /*
     * Unable to fully structure code
     */
    public String update(Model model, OpsAppInstanceConfig m) {
        if (GeneralJdk21.enabled() && (GeneralJdk21.selected(m.getJdkVersion()) || "app".equalsIgnoreCase(m.getAppType()))) {
            var3_3 = GeneralJdk21.findConfig(m.getId());
            if (var3_3 == null) {
                return GeneralJdk21.failure("\u6d4b\u8bd5\u5b9e\u4f8b\u4e0d\u5b58\u5728");
            }
            if (GeneralJdk21.requiresInstanceValidation(m, var3_3)) {
                if (this.permissionList != null) {
                    try {
                        this.permissionList.assertHasUpdatePermission();
                    }
                    catch (AuthorizationException var4_4) {
                        return GeneralJdk21.failure("\u65e0\u6d4b\u8bd5\u5b9e\u4f8b\u7f16\u8f91\u6743\u9650");
                    }
                }
                if ((var5_6 = GeneralJdk21.instanceError(m, var3_3)) != null) {
                    return GeneralJdk21.failure(var5_6);
                }
            }
        }
        if ((var3_3 = (OpsAppInstanceConfig)this.opsAppInstanceConfigService.findOne(m.getId())) != null) {
            m.setJdkVersion(Jdk21PhaseOne.checkInstanceRoute(var3_3.getId(), var3_3.getAppId(), m.getAppId(), m.getAppType(), m.getJdkVersion()));
            if (Jdk21PhaseOne.unbound(var3_3.getId(), var3_3.getAppId())) {
                m.setAppId(var3_3.getAppId());
                m.setAppType(var3_3.getAppType());
            }
        } else {
            Jdk21PhaseOne.checkInstance(null, m.getAppId(), m.getAppType(), m.getJdkVersion());
        }
        response = new ResponseModel();
        if (StringUtils.isNotEmpty((String)m.getIps())) {
            ips = m.getIps().split(",");
            searchable = Searchable.newSearchable();
            searchable.addSearchFilter("ip", SearchOperator.in, (Object)ips);
            list = this.vmCfgService.findAllWithNoPageNoSort(searchable);
            if (list != null && list.size() > 0) {
                vmids = "";
                for (ToVm toVm : list) {
                    vmids = vmids + toVm.getId() + ",";
                }
                m.setVmIds(vmids);
            }
        }
        var12_11 = m;
        var11_12 = model;
        var10_13 = this;
        var13_14 = null;
        var14_15 = var12_11;
        if (Jdk21PhaseOne.unbound(var14_15.getId(), var14_15.getAppId())) {
            var14_15.setVmIds("");
        }
        var20_16 = var12_11;
        var19_17 = var11_12;
        var18_18 = var10_13;
        var21_19 = null;
        if (!Jdk21ResourceProperties.testSave(var20_16)) {
            var31_20 = var20_16;
            var30_22 = var19_17;
            var29_24 = var18_18;
            var32_26 = null;
            if (GeneralJdk21.enabled() && GeneralJdk21.selected(var31_20.getJdkVersion())) {
                var33_28 = Jdk21TestDeployment.class;
                synchronized (Jdk21TestDeployment.class) {
                    try {
                        Jdk21TestDeployment.retainRemovedBeforeSave(var31_20);
                    }
                    catch (DataAccessException var34_30) {
                        // ** MonitorExit[var33_28] (shouldn't be in output)
                        return GeneralJdk21.failure("\u4fdd\u5b58\u79fb\u51fa IP \u7684\u6d4b\u8bd5\u5b9e\u4f8b\u5361\u7247\u5931\u8d25\uff0c\u8bf7\u91cd\u8bd5");
                    }
                    var32_26 = super.update(var30_22, (OpsBaseEntity)var31_20);
                    // ** MonitorExit[var33_28] (shouldn't be in output)
                }
            }
            var32_26 = super.update(var30_22, (OpsBaseEntity)var31_20);
        } else {
            var22_32 = var20_16;
            var23_33 = Jdk21TestDeployment.class;
            synchronized (Jdk21TestDeployment.class) {
                var24_34 = Jdk21ResourceProperties.transactions();
                var25_35 = var24_34.getTransaction(null);
                try {
                    try {
                        var26_36 = Jdk21ResourceProperties.lockTestConfig(var22_32);
                        var31_21 = var20_16;
                        var30_23 = var19_17;
                        var29_25 = var18_18;
                        var32_27 = null;
                        if (GeneralJdk21.enabled() && GeneralJdk21.selected(var31_21.getJdkVersion())) {
                            var33_29 = Jdk21TestDeployment.class;
                            synchronized (Jdk21TestDeployment.class) {
                                try {
                                    Jdk21TestDeployment.retainRemovedBeforeSave(var31_21);
                                }
                                catch (DataAccessException var34_31) {
                                    // ** MonitorExit[var33_29] (shouldn't be in output)
                                    return GeneralJdk21.failure("\u4fdd\u5b58\u79fb\u51fa IP \u7684\u6d4b\u8bd5\u5b9e\u4f8b\u5361\u7247\u5931\u8d25\uff0c\u8bf7\u91cd\u8bd5");
                                }
                                var32_27 = super.update(var30_23, (OpsBaseEntity)var31_21);
                                // ** MonitorExit[var33_29] (shouldn't be in output)
                            }
                        }
                        var32_27 = super.update(var30_23, (OpsBaseEntity)var31_21);
                        {
                            var21_19 = var32_27;
                            if (!Jdk21ResourceProperties.saved(var21_19)) {
                                var27_37 = var21_19;
lbl102:
                                // 2 sources

                                return var27_37;
                            }
                            Jdk21ResourceProperties.prepareTest(var22_32, var26_36);
                            var24_34.commit(var25_35);
                            var27_38 = var21_19;
                            // ** MonitorExit[var23_33] (shouldn't be in output)
                            return var27_38;
                        }
                    }
                    catch (IllegalArgumentException var28_40) {
                        var27_39 = GeneralJdk21.failure(var28_40.getMessage());
                        // ** MonitorExit[var23_33] (shouldn't be in output)
                        return var27_39;
                    }
                }
                finally {
                    if (!var25_35.isCompleted()) {
                        var24_34.rollback(var25_35);
                    }
                    ** continue;
                }
            }
        }
        {
            var21_19 = var32_26;
            var13_14 = var21_19;
            searchable = Searchable.newSearchable();
            searchable.addSearchFilter("configId", SearchOperator.eq, (Object)m.getId());
            list = this.opsAppDeployService.findAllWithSort(searchable);
            if (list != null && list.size() > 0) {
                i$ = list.iterator();
                while (i$.hasNext()) {
                    var16_43 = opsAppDeploy = (OpsAppDeployEntity)i$.next();
                    var15_42 = this.opsAppDeployService;
                    if (GeneralJdk21.retainWarDeployment(var16_43)) continue;
                    var15_42.updateConfigurationProp(var16_43);
                }
            }
            return ResponseModel.tojson((ResponseModel)response);
        }
    }
}
