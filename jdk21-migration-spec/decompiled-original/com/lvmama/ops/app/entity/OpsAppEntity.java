/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  com.lvmama.prism.common.entity.OpsBaseEntity
 *  javax.persistence.Column
 *  javax.persistence.Entity
 *  javax.persistence.Table
 *  javax.persistence.Transient
 */
package com.lvmama.ops.app.entity;

import com.lvmama.prism.common.entity.OpsBaseEntity;
import java.io.Serializable;
import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.Table;
import javax.persistence.Transient;

@Entity
@Table(name="ops_app")
public class OpsAppEntity
extends OpsBaseEntity<Long>
implements Serializable {
    private static final long serialVersionUID = 1L;
    @Column(name="app_name")
    private String appName;
    @Column(name="dubbo_name")
    private String dubboName;
    @Column(name="app_type")
    private String appType;
    @Column(name="pu")
    private String pu;
    @Column(name="default_contr_version_url")
    private String defaultContrVersionUrlMaster;
    @Column(name="default_contr_version_master_name")
    private String defaultContrVersionMasterName;
    @Column(name="default_contr_version_type")
    private String defaultContrVersionType;
    @Column(name="root_pom")
    private String rootPom;
    @Column(name="goal_options")
    private String goalOptions;
    @Column(name="check_version_link")
    private String checkVersionLink;
    @Column(name="jdk_version")
    private String jdkVersion;
    @Transient
    private String sourceDir = "dist";
    @Column(name="httpPort")
    private String httpPort;
    @Column(name="httpsPort")
    private String httpsPort;
    @Column(name="dubboPort")
    private String dubboPort;
    @Column(name="jvm")
    private String jvm;
    @Column(name="webName")
    private String webName;
    @Column(name="app_status")
    private String appStatus;
    @Transient
    private String isSimInstallApp;
    @Transient
    private String isOnlineInstallApp;
    @Transient
    private Boolean needInstallSim;
    @Transient
    private Boolean needInstallPrd;
    @Column(name="app_mode")
    private String appMode;
    @Column(name="mq_queues_name")
    private String mqQueuesName;
    @Column(name="domain_name")
    private String domainName;
    @Transient
    private boolean isCollection;

    public String getMqQueuesName() {
        return this.mqQueuesName;
    }

    public void setMqQueuesName(String mqQueuesName) {
        this.mqQueuesName = mqQueuesName;
    }

    public boolean getIsCollection() {
        return this.isCollection;
    }

    public void setIsCollection(boolean isCollection) {
        this.isCollection = isCollection;
    }

    public String getAppName() {
        return this.appName;
    }

    public void setAppName(String appName) {
        this.appName = appName;
    }

    public String getCheckVersionLink() {
        return this.checkVersionLink;
    }

    public void setCheckVersionLink(String checkVersionLink) {
        this.checkVersionLink = checkVersionLink;
    }

    public String getDefaultContrVersionUrlMaster() {
        return this.defaultContrVersionUrlMaster;
    }

    public void setDefaultContrVersionUrlMaster(String defaultContrVersionUrlMaster) {
        this.defaultContrVersionUrlMaster = defaultContrVersionUrlMaster;
    }

    public String getPu() {
        return this.pu;
    }

    public void setPu(String pu) {
        this.pu = pu;
    }

    public String getDefaultContrVersionMasterName() {
        return this.defaultContrVersionMasterName;
    }

    public void setDefaultContrVersionMasterName(String defaultContrVersionMasterName) {
        this.defaultContrVersionMasterName = defaultContrVersionMasterName;
    }

    public String getDefaultContrVersionType() {
        return this.defaultContrVersionType;
    }

    public void setDefaultContrVersionType(String defaultContrVersionType) {
        this.defaultContrVersionType = defaultContrVersionType;
    }

    public String getAppType() {
        return this.appType;
    }

    public void setAppType(String appType) {
        this.appType = appType;
    }

    public String getRootPom() {
        return this.rootPom;
    }

    public void setRootPom(String rootPom) {
        this.rootPom = rootPom;
    }

    public String getGoalOptions() {
        return this.goalOptions;
    }

    public void setGoalOptions(String goalOptions) {
        this.goalOptions = goalOptions;
    }

    public String getJdkVersion() {
        return this.jdkVersion;
    }

    public void setJdkVersion(String jdkVersion) {
        this.jdkVersion = jdkVersion;
    }

    public String getDubboName() {
        return this.dubboName;
    }

    public void setDubboName(String dubboName) {
        this.dubboName = dubboName;
    }

    public String getSourceDir() {
        return this.sourceDir;
    }

    public void setSourceDir(String sourceDir) {
        this.sourceDir = sourceDir;
    }

    public String getHttpPort() {
        return this.httpPort;
    }

    public void setHttpPort(String httpPort) {
        this.httpPort = httpPort;
    }

    public String getWebName() {
        return this.webName;
    }

    public void setWebName(String webName) {
        this.webName = webName;
    }

    public String getIsSimInstallApp() {
        return this.isSimInstallApp;
    }

    public void setIsSimInstallApp(String isSimInstallApp) {
        this.isSimInstallApp = isSimInstallApp;
    }

    public String getIsOnlineInstallApp() {
        return this.isOnlineInstallApp;
    }

    public void setIsOnlineInstallApp(String isOnlineInstallApp) {
        this.isOnlineInstallApp = isOnlineInstallApp;
    }

    public String getHttpsPort() {
        return this.httpsPort;
    }

    public void setHttpsPort(String httpsPort) {
        this.httpsPort = httpsPort;
    }

    public String getDubboPort() {
        return this.dubboPort;
    }

    public void setDubboPort(String dubboPort) {
        this.dubboPort = dubboPort;
    }

    public String getJvm() {
        return this.jvm;
    }

    public void setJvm(String jvm) {
        this.jvm = jvm;
    }

    public Boolean getNeedInstallSim() {
        return this.needInstallSim;
    }

    public void setNeedInstallSim(Boolean needInstallSim) {
        this.needInstallSim = needInstallSim;
    }

    public Boolean getNeedInstallPrd() {
        return this.needInstallPrd;
    }

    public void setNeedInstallPrd(Boolean needInstallPrd) {
        this.needInstallPrd = needInstallPrd;
    }

    public String getAppStatus() {
        return this.appStatus;
    }

    public void setAppStatus(String appStatus) {
        this.appStatus = appStatus;
    }

    public String getAppMode() {
        return this.appMode;
    }

    public void setAppMode(String appMode) {
        this.appMode = appMode;
    }

    public String getDomainName() {
        return this.domainName;
    }

    public void setDomainName(String domainName) {
        this.domainName = domainName;
    }
}
