/*
 * Decompiled with CFR 0.152.
 */
package com.lvmama.theone.build.service.log;

import com.lvmama.ops.deploy.extra.Jdk21Product;
import com.lvmama.ops.deploy.extra.Jdk21Simulation;
import com.lvmama.ops.deploy.extra.Jdk21TestDeployment;
import com.lvmama.theone.build.util.DBPropertyUtil;
import com.lvmama.theone.build.util.StringUtil;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

public class SceneResourceActionLogFileAppender {
    private static final Log log = LogFactory.getLog(SceneResourceActionLogFileAppender.class);
    private final Long buildId;
    private final Long sceneResourceId;
    private final Long actionTypeId;
    private final PrintWriter writer;
    public static final String B_START = "<b>";
    public static final String B_END = "</b>";

    public SceneResourceActionLogFileAppender(Long buildId, Long sceneResourceId, Long actionTypeId) {
        try {
            this.buildId = buildId;
            this.sceneResourceId = sceneResourceId;
            this.actionTypeId = actionTypeId;
            File filePath = new File(SceneResourceActionLogFileAppender.getLogFilePath(buildId, sceneResourceId, actionTypeId));
            if (!filePath.exists()) {
                filePath.mkdirs();
            }
            File logFile = new File(SceneResourceActionLogFileAppender.getLogFileName(buildId, sceneResourceId, actionTypeId));
            OutputStreamWriter opw = new OutputStreamWriter((OutputStream)new FileOutputStream(logFile), "UTF-8");
            this.writer = new PrintWriter(opw);
        }
        catch (Exception e) {
            log.error((Object)("error when create SceneResourceActionLogFileAppender. buildId=" + buildId + " sceneResourceId=" + sceneResourceId + " actionTypeId=" + actionTypeId), (Throwable)e);
            throw new RuntimeException("error when create SceneResourceActionLogFileAppender. buildId=" + buildId + " sceneResourceId=" + sceneResourceId + " actionTypeId=" + actionTypeId, e);
        }
    }

    public static String getLogFilePath(Long buildId, Long sceneResourceId, Long actionTypeId) {
        String string = Jdk21Product.actionLogPath(buildId, sceneResourceId, actionTypeId);
        if (string != null) {
            return string;
        }
        string = Jdk21Simulation.actionLogPath(buildId, sceneResourceId, actionTypeId);
        if (string != null) {
            return string;
        }
        string = Jdk21TestDeployment.actionLogPath(buildId, sceneResourceId, actionTypeId);
        if (string != null) {
            return string;
        }
        if (sceneResourceId != null && (sceneResourceId == 38519L || sceneResourceId == 38520L)) {
            return new StringBuffer().append("/opt/devops-jdk21-lab/phase-four/build-logs/").append(buildId.toString()).append("/").append(sceneResourceId.toString()).append("/").append(actionTypeId.toString()).toString();
        }
        String logFilePath = DBPropertyUtil.getProperty((String)"buildLogRootPath") + File.separator + buildId + File.separator + sceneResourceId + File.separator + actionTypeId;
        return logFilePath;
    }

    public static String getLogFileName(Long buildId, Long sceneResourceId, Long actionTypeId) {
        return SceneResourceActionLogFileAppender.getLogFilePath(buildId, sceneResourceId, actionTypeId) + File.separator + "log.out";
    }

    public Long getBuildId() {
        return this.buildId;
    }

    public Long getSceneResourceId() {
        return this.sceneResourceId;
    }

    public Long getActionTypeId() {
        return this.actionTypeId;
    }

    public void append(String s) {
        try {
            if (s == null) {
                return;
            }
            this.writer.write(s);
            this.writer.write(StringUtil.getLineSeparator());
            this.writer.flush();
        }
        catch (Exception e) {
            log.error((Object)"error when append log to file", (Throwable)e);
        }
    }

    public void appendStrongFont(String s) {
        try {
            if (s == null) {
                return;
            }
            this.writer.write(B_START);
            this.writer.write(StringUtil.getLineSeparator());
            this.writer.write(s);
            this.writer.write(StringUtil.getLineSeparator());
            this.writer.write(B_END);
            this.writer.write(StringUtil.getLineSeparator());
            this.writer.flush();
        }
        catch (Exception e) {
            log.error((Object)"error when append log to file", (Throwable)e);
        }
    }

    public void close() {
        if (this.writer != null) {
            this.writer.close();
        }
    }

    public void printHeader() {
        this.appendStrongFont("-----START-----");
    }

    public void printFooter() {
        this.appendStrongFont("-----END-----");
    }
}
