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
package com.lvmama.ops.instance.entity;

import com.lvmama.ops.deploy.entity.OpsAppDeployEntity;
import com.lvmama.prism.common.entity.OpsBaseEntity;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.Table;
import javax.persistence.Transient;

@Entity
@Table(name="ops_app_instance_config")
public class OpsAppInstanceConfig
extends OpsBaseEntity<Long>
implements Serializable {
    private static final long serialVersionUID = 1L;
    @Column(name="app_id")
    private Long appId;
    @Column(name="app_type")
    private String appType;
    @Column(name="version_control_type")
    private String versionControlType;
    @Column(name="name")
    private String name;
    @Column(name="version_control_url")
    private String versionControlUrl;
    @Column(name="version_control_name")
    private String versionControlName;
    @Column(name="jdk_version")
    private String jdkVersion;
    @Column(name="root_pom")
    private String rootPom;
    @Column(name="goal_options")
    private String goalOptions;
    @Column(name="buid_seq")
    private Integer buidSeq;
    @Column(name="buid_tool")
    private String buidTool;
    @Column(name="project_id")
    private Long projectId;
    @Column(name="vm_id")
    private String vmIds;
    @Column(name="ips")
    private String ips;
    @Transient
    private String sourceDir = "dist";
    @Transient
    public List<OpsAppDeployEntity> deployList = new ArrayList<OpsAppDeployEntity>();

    public List<OpsAppDeployEntity> getDeployList() {
        return this.deployList;
    }

    public void setDeployList(List<OpsAppDeployEntity> deployList) {
        this.deployList = deployList;
    }

    public Long getAppId() {
        return this.appId;
    }

    public void setAppId(Long appId) {
        this.appId = appId;
    }

    public String getAppType() {
        return this.appType;
    }

    public void setAppType(String appType) {
        this.appType = appType;
    }

    public String getVersionControlType() {
        return this.versionControlType;
    }

    public void setVersionControlType(String versionControlType) {
        this.versionControlType = versionControlType;
    }

    public String getVersionControlUrl() {
        return this.versionControlUrl;
    }

    public void setVersionControlUrl(String versionControlUrl) {
        this.versionControlUrl = versionControlUrl;
    }

    public String getVersionControlName() {
        return this.versionControlName;
    }

    public void setVersionControlName(String versionControlName) {
        this.versionControlName = versionControlName;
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

    public Integer getBuidSeq() {
        return this.buidSeq;
    }

    public void setBuidSeq(Integer buidSeq) {
        this.buidSeq = buidSeq;
    }

    public String getBuidTool() {
        return this.buidTool;
    }

    public void setBuidTool(String buidTool) {
        this.buidTool = buidTool;
    }

    public String getJdkVersion() {
        return this.jdkVersion;
    }

    public void setJdkVersion(String jdkVersion) {
        this.jdkVersion = jdkVersion;
    }

    public String getName() {
        return this.name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public Long getProjectId() {
        return this.projectId;
    }

    public void setProjectId(Long projectId) {
        this.projectId = projectId;
    }

    public String getVmIds() {
        return this.vmIds;
    }

    public void setVmIds(String vmIds) {
        this.vmIds = vmIds;
    }

    public String getIps() {
        return this.ips;
    }

    public void setIps(String ips) {
        this.ips = ips;
    }

    public String getSourceDir() {
        return this.sourceDir;
    }

    public void setSourceDir(String sourceDir) {
        this.sourceDir = sourceDir;
    }

    public String toString() {
        return "OpsAppInstanceConfig{appId=" + this.appId + ", appType='" + this.appType + '\'' + ", versionControlType='" + this.versionControlType + '\'' + ", name='" + this.name + '\'' + ", versionControlUrl='" + this.versionControlUrl + '\'' + ", versionControlName='" + this.versionControlName + '\'' + ", jdkVersion='" + this.jdkVersion + '\'' + ", rootPom='" + this.rootPom + '\'' + ", goalOptions='" + this.goalOptions + '\'' + ", buidSeq=" + this.buidSeq + ", buidTool='" + this.buidTool + '\'' + ", projectId=" + this.projectId + ", vmIds='" + this.vmIds + '\'' + ", ips='" + this.ips + '\'' + ", sourceDir='" + this.sourceDir + '\'' + ", deployList=" + this.deployList + '}';
    }
}
