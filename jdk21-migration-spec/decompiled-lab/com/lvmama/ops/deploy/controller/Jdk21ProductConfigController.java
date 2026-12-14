/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.ops.deploy.controller;

import com.lvmama.ops.deploy.extra.Jdk21Product;
import java.io.IOException;
import java.util.UUID;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
@RequestMapping(value={"/ops/jdk21/product/config"})
public final class Jdk21ProductConfigController {
    private static final String CSRF = "jdk21ProductConfigCsrf";

    @RequestMapping(method={RequestMethod.GET})
    public void page(@RequestParam(value="appId") Long l, @RequestParam(value="deployId") Long l2, HttpServletRequest httpServletRequest, HttpServletResponse httpServletResponse) throws IOException {
        try {
            Long l3 = Jdk21Product.configuration(l, l2, false);
            if (l3 != null) {
                Jdk21ProductConfigController.openProperties(httpServletRequest, httpServletResponse, l3);
                return;
            }
            HttpSession httpSession = httpServletRequest.getSession();
            String string = (String)httpSession.getAttribute(CSRF);
            if (string == null) {
                string = UUID.randomUUID().toString();
                httpSession.setAttribute(CSRF, (Object)string);
            }
            httpServletResponse.setHeader("Cache-Control", "no-store");
            String string2 = UUID.randomUUID().toString();
            httpServletResponse.setHeader("Content-Security-Policy", "default-src 'none'; script-src 'nonce-" + string2 + "'; form-action 'self'; base-uri 'none'; frame-ancestors 'self'");
            httpServletResponse.setContentType("text/html;charset=UTF-8");
            httpServletResponse.getWriter().print("<!doctype html><html lang='zh-CN'><meta charset='UTF-8'><title>JDK 21 \u751f\u4ea7\u53c2\u6570</title><h1>\u751f\u4ea7\u5b9e\u4f8b " + l2 + "</h1>" + "<p role='status'>\u6b63\u5728\u51c6\u5907 JDK 21 \u53c2\u6570\u2026</p>" + "<form id='jdk21-parameters' method='post' action='" + httpServletRequest.getContextPath() + "/ops/jdk21/product/config'>" + "<input type='hidden' name='appId' value='" + l + "'><input type='hidden' name='deployId' value='" + l2 + "'><input type='hidden' name='csrf' value='" + string + "'></form><script nonce='" + string2 + "'>document.getElementById('jdk21-parameters').submit();</script></html>");
        }
        catch (IllegalArgumentException illegalArgumentException) {
            httpServletResponse.sendError(409, illegalArgumentException.getMessage());
        }
    }

    @RequestMapping(method={RequestMethod.POST})
    public void initialize(@RequestParam(value="appId") Long l, @RequestParam(value="deployId") Long l2, @RequestParam(value="csrf") String string, HttpServletRequest httpServletRequest, HttpServletResponse httpServletResponse) throws IOException {
        HttpSession httpSession = httpServletRequest.getSession(false);
        if (httpSession == null || !string.equals(httpSession.getAttribute(CSRF))) {
            httpServletResponse.sendError(403);
            return;
        }
        try {
            Jdk21ProductConfigController.openProperties(httpServletRequest, httpServletResponse, Jdk21Product.configuration(l, l2, true));
        }
        catch (IllegalArgumentException illegalArgumentException) {
            httpServletResponse.sendError(409, illegalArgumentException.getMessage());
        }
    }

    private static void openProperties(HttpServletRequest httpServletRequest, HttpServletResponse httpServletResponse, Long l) throws IOException {
        httpServletResponse.sendRedirect(httpServletRequest.getContextPath() + "/sceneResourceProp/listConfigValue?sceneResourceId=" + l);
    }
}
