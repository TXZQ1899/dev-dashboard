/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  com.lvmama.prism.common.entity.AbstractEntity
 *  com.lvmama.prism.common.entity.http.ResponseObject
 *  com.lvmama.prism.common.entity.search.Searchable
 *  com.lvmama.prism.common.inject.annotation.BaseComponent
 *  com.lvmama.prism.common.web.bind.annotation.PageableDefaults
 *  com.lvmama.prism.common.web.controller.BaseCRUDController
 *  javax.validation.Valid
 *  org.apache.commons.logging.Log
 *  org.apache.commons.logging.LogFactory
 *  org.springframework.beans.factory.annotation.Autowired
 *  org.springframework.stereotype.Controller
 *  org.springframework.ui.Model
 *  org.springframework.validation.BindingResult
 *  org.springframework.web.bind.annotation.ModelAttribute
 *  org.springframework.web.bind.annotation.RequestMapping
 *  org.springframework.web.bind.annotation.RequestMethod
 *  org.springframework.web.bind.annotation.ResponseBody
 *  org.springframework.web.servlet.mvc.support.RedirectAttributes
 */
package com.lvmama.ops.app.controller;

import com.lvmama.ops.app.entity.OpsVersion;
import com.lvmama.ops.app.service.OpsVersionService;
import com.lvmama.prism.common.entity.AbstractEntity;
import com.lvmama.prism.common.entity.http.ResponseObject;
import com.lvmama.prism.common.entity.search.Searchable;
import com.lvmama.prism.common.inject.annotation.BaseComponent;
import com.lvmama.prism.common.web.bind.annotation.PageableDefaults;
import com.lvmama.prism.common.web.controller.BaseCRUDController;
import java.text.ParseException;
import java.util.Date;
import javax.validation.Valid;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller(value="opsVersionController")
@RequestMapping(value={"/ops/version"})
public class OpsVersionController
extends BaseCRUDController<OpsVersion, Long> {
    private static final Log log = LogFactory.getLog(BaseCRUDController.class);
    @Autowired
    @BaseComponent
    OpsVersionService opsVersionService;

    @RequestMapping(method={RequestMethod.GET, RequestMethod.POST})
    @PageableDefaults(sort={"id=desc"})
    public String list(Searchable searchable, Model model) {
        if (this.permissionList != null) {
            this.permissionList.assertHasViewPermission();
        }
        model.addAttribute("page", (Object)this.baseService.findAll(searchable));
        this.setCommonData(model);
        return this.viewName("list");
    }

    @RequestMapping(value={"frontList"}, method={RequestMethod.GET})
    @PageableDefaults(sort={"id=desc"})
    @ResponseBody
    public String ownlist(Searchable searchable, Model model) throws ParseException {
        ResponseObject response = new ResponseObject();
        response.setObj((Object)this.baseService.findAll(searchable));
        return ResponseObject.tojson((ResponseObject)response);
    }

    @RequestMapping(value={"create"}, method={RequestMethod.POST})
    public String create(Model model, @Valid @ModelAttribute(value="m") OpsVersion m, BindingResult result, RedirectAttributes redirectAttributes) {
        m.setCreateTime(new Date());
        return super.create(model, (AbstractEntity)m, result, redirectAttributes);
    }
}
