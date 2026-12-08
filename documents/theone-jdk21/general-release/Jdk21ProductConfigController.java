package com.lvmama.ops.deploy.controller;

import com.lvmama.ops.deploy.extra.Jdk21Product;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import java.io.IOException;
import java.util.UUID;

@Controller
@RequestMapping("/ops/jdk21/product/config")
public final class Jdk21ProductConfigController {
    private static final String CSRF = "jdk21ProductConfigCsrf";

    @RequestMapping(method = RequestMethod.GET)
    public void page(@RequestParam("appId") Long app, @RequestParam("deployId") Long deploy,
                     HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            Long resource = Jdk21Product.configuration(app, deploy, false);
            if (resource != null) {
                openProperties(request, response, resource);
                return;
            }
            HttpSession session = request.getSession();
            String token = (String) session.getAttribute(CSRF);
            if (token == null) {
                token = UUID.randomUUID().toString();
                session.setAttribute(CSRF, token);
            }
            response.setHeader("Cache-Control", "no-store");
            String nonce = UUID.randomUUID().toString();
            response.setHeader("Content-Security-Policy", "default-src 'none'; script-src 'nonce-" + nonce
                    + "'; form-action 'self'; base-uri 'none'; frame-ancestors 'self'");
            response.setContentType("text/html;charset=UTF-8");
            response.getWriter().print("<!doctype html><html lang='zh-CN'><meta charset='UTF-8'>"
                    + "<title>JDK 21 生产参数</title><h1>生产实例 " + deploy + "</h1>"
                    + "<p role='status'>正在准备 JDK 21 参数…</p>"
                    + "<form id='jdk21-parameters' method='post' action='" + request.getContextPath() + "/ops/jdk21/product/config'>"
                    + "<input type='hidden' name='appId' value='" + app
                    + "'><input type='hidden' name='deployId' value='" + deploy
                    + "'><input type='hidden' name='csrf' value='" + token
                    + "'></form><script nonce='" + nonce
                    + "'>document.getElementById('jdk21-parameters').submit();</script></html>");
        } catch (IllegalArgumentException error) {
            response.sendError(409, error.getMessage());
        }
    }

    @RequestMapping(method = RequestMethod.POST)
    public void initialize(@RequestParam("appId") Long app, @RequestParam("deployId") Long deploy,
                           @RequestParam("csrf") String csrf, HttpServletRequest request,
                           HttpServletResponse response) throws IOException {
        HttpSession session = request.getSession(false);
        if (session == null || !csrf.equals(session.getAttribute(CSRF))) {
            response.sendError(403);
            return;
        }
        try {
            openProperties(request, response, Jdk21Product.configuration(app, deploy, true));
        } catch (IllegalArgumentException error) {
            response.sendError(409, error.getMessage());
        }
    }

    private static void openProperties(HttpServletRequest request, HttpServletResponse response, Long resource) throws IOException {
        response.sendRedirect(request.getContextPath() + "/sceneResourceProp/listConfigValue?sceneResourceId=" + resource);
    }
}
