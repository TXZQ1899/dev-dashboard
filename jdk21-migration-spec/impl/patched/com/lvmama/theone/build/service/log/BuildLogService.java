/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  com.lvmama.prism.common.entity.search.SearchOperator
 *  com.lvmama.prism.common.entity.search.Searchable
 *  com.lvmama.prism.common.entity.search.filter.SearchFilterHelper
 *  com.lvmama.prism.common.utils.MemcachedUtil
 *  org.apache.commons.logging.Log
 *  org.apache.commons.logging.LogFactory
 *  org.springframework.beans.factory.InitializingBean
 *  org.springframework.beans.factory.annotation.Autowired
 *  org.springframework.data.domain.PageRequest
 *  org.springframework.data.domain.Pageable
 *  org.springframework.data.domain.Sort
 *  org.springframework.data.domain.Sort$Direction
 *  org.springframework.stereotype.Service
 *  org.springframework.transaction.annotation.Transactional
 */
package com.lvmama.theone.build.service.log;

import com.lvmama.prism.common.entity.search.SearchOperator;
import com.lvmama.prism.common.entity.search.Searchable;
import com.lvmama.prism.common.entity.search.filter.SearchFilterHelper;
import com.lvmama.prism.common.utils.MemcachedUtil;
import com.lvmama.prism.sys.user.entity.User;
import com.lvmama.prism.sys.user.service.UserService;
import com.lvmama.theone.build.constant.BuildStatus;
import com.lvmama.theone.build.dao.jpa.ActionRunRepository;
import com.lvmama.theone.build.dao.jpa.ActionTypeRepository;
import com.lvmama.theone.build.dao.jpa.BuildRepository;
import com.lvmama.theone.build.dao.jpa.SceneResourceRepository;
import com.lvmama.theone.build.dao.jpa.ScriptRunRepository;
import com.lvmama.theone.build.dao.jpa.ToPlanRepository;
import com.lvmama.theone.build.dao.mybatis.ActionRunMybatisDao;
import com.lvmama.theone.build.dao.mybatis.BuildMybatisDao;
import com.lvmama.theone.build.dao.mybatis.ScriptRunMybatisDao;
import com.lvmama.theone.build.entity.ToActionRun;
import com.lvmama.theone.build.entity.ToBuild;
import com.lvmama.theone.build.entity.ToScriptRun;
import com.lvmama.theone.build.service.log.SceneResourceActionLogFileAppender;
import com.lvmama.theone.build.util.StringUtil;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BuildLogService
implements InitializingBean {
    private static final Log log = LogFactory.getLog(BuildLogService.class);
    /** to_build.build_exception 为 varchar(1024)，超长会导致 hibernate DataException。 */
    private static final int BUILD_EXCEPTION_LIMIT = 1000;
    @Autowired
    private BuildRepository buildRepository;
    @Autowired
    private ActionRunRepository actionRunRepository;
    @Autowired
    private ScriptRunRepository scriptRunRepository;
    @Autowired
    private BuildMybatisDao buildMybatisDao;
    @Autowired
    private ActionRunMybatisDao actionRunMybatisDao;
    @Autowired
    private ScriptRunMybatisDao scriptRunMybatisDao;
    @Autowired
    private SceneResourceRepository sceneResourceRepository;
    @Autowired
    private ActionTypeRepository actionTypeRepository;
    @Autowired
    private ToPlanRepository toPlanRepository;
    @Autowired
    private UserService userService;
    ToActionRun EmptyToActionRun = new ToActionRun();

    public ToBuild saveBuildLog(ToBuild toBuild) {
        if (toBuild != null && toBuild.getBuildException() != null
                && toBuild.getBuildException().length() > BUILD_EXCEPTION_LIMIT) {
            log.warn((Object)("build_exception 超过列长度，已截断后落库 buildId=" + toBuild.getId()
                    + " length=" + toBuild.getBuildException().length()));
            toBuild.setBuildException(toBuild.getBuildException().substring(0, BUILD_EXCEPTION_LIMIT));
        }
        return (ToBuild)this.buildRepository.saveAndFlush(toBuild);
    }

    public ToActionRun saveActionRunLog(ToActionRun toActionRun) {
        ToActionRun savedActionRun = (ToActionRun)this.actionRunRepository.saveAndFlush(toActionRun);
        MemcachedUtil m1 = MemcachedUtil.getInstance();
        String cacheKey = "ActionRun_" + toActionRun.getBuildId() + "_" + toActionRun.getSceneResourceId() + "_" + toActionRun.getActionTypeId();
        m1.set(cacheKey, (Object)savedActionRun);
        return savedActionRun;
    }

    public ToScriptRun saveScriptRunLog(ToScriptRun toScriptRun) {
        return (ToScriptRun)this.scriptRunRepository.save(toScriptRun);
    }

    public ToBuild findBuildLog(Long id) {
        return (ToBuild)this.buildRepository.findOne(id);
    }

    public ToActionRun findActionRun(Long id) {
        return (ToActionRun)this.actionRunRepository.findOne(id);
    }

    public ToScriptRun findScriptRun(Long id) {
        return (ToScriptRun)this.scriptRunRepository.findOne(id);
    }

    public ToActionRun getLatestActionRun(Long sceneResourceId, Long actionTypeId) {
        return this.actionRunMybatisDao.findLatestActionRun(sceneResourceId, actionTypeId);
    }

    public List<ToActionRun> getActionRunHistory(Long sceneResourceId, Long actionTypeId) {
        return this.actionRunMybatisDao.findActionRunHistory(sceneResourceId, actionTypeId);
    }

    public boolean isResourceActionRunning(Long sceneResourceId, Long actionTypeId) {
        HashMap<String, Object> params = new HashMap<String, Object>();
        params.put("sceneResourceId", sceneResourceId);
        params.put("actionTypeId", actionTypeId);
        params.put("status", BuildStatus.RUNNING.getName());
        List<ToActionRun> actionRunList = this.actionRunMybatisDao.findList(params);
        return actionRunList != null && actionRunList.size() > 0;
    }

    public boolean isPlanPending(Long planId) {
        HashMap<String, Object> params = new HashMap<String, Object>();
        params.put("planId", planId);
        params.put("status", BuildStatus.INIT.name());
        List<ToBuild> initList = this.buildMybatisDao.getList(params);
        if (initList != null && !initList.isEmpty()) {
            return true;
        }
        params.put("status", BuildStatus.RUNNING.name());
        List<ToBuild> runningList = this.buildMybatisDao.getList(params);
        return runningList != null && !runningList.isEmpty();
    }

    public void afterPropertiesSet() throws Exception {
        this.abortRunningActionOnStartup();
    }

    public void abortRunningActionOnStartup() {
        log.info((Object)"============abortRunningActionOnStartup START===========");
        this.buildMybatisDao.abortOnStartup();
        this.actionRunMybatisDao.abortOnStartup();
        this.scriptRunMybatisDao.abortOnStartup();
        this.toPlanRepository.abortOnStartup();
        log.info((Object)"=============abortRunningActionOnStartup END=============");
    }

    /*
     * WARNING - Removed try catching itself - possible behaviour change.
     */
    public String getLogContentFromFile(Long buildId, Long sceneResourceId, Long actionTypeId) {
        BufferedReader reader = null;
        try {
            String line;
            String fileName = SceneResourceActionLogFileAppender.getLogFileName(buildId, sceneResourceId, actionTypeId);
            reader = new BufferedReader(new FileReader(new File(fileName)));
            StringBuilder logContent = new StringBuilder(50000);
            while ((line = reader.readLine()) != null) {
                if ("<b>".equals(line) || "</b>".equals(line)) {
                    logContent.append(line);
                    continue;
                }
                logContent.append(StringUtil.escapeHtml(line));
                logContent.append("<br/>");
            }
            line = logContent.toString();
            return line;
        }
        catch (Exception e) {
            log.error((Object)"error when get log from file", (Throwable)e);
            String string = "";
            return string;
        }
        finally {
            if (reader != null) {
                try {
                    reader.close();
                }
                catch (Exception e) {
                    log.error((Object)"fail to close reader", (Throwable)e);
                }
            }
        }
    }

    public ToActionRun findActionRun(Long buildId, Long sceneResourceId, Long actionTypeId) {
        String cacheKey;
        MemcachedUtil m1 = MemcachedUtil.getInstance();
        ToActionRun latestRun = (ToActionRun)m1.get(cacheKey = "ActionRun_" + buildId + "_" + sceneResourceId + "_" + actionTypeId);
        if (latestRun != null) {
            return latestRun.getId() != null ? latestRun : null;
        }
        Searchable sa = Searchable.newSearchable();
        sa.addSearchFilter(SearchFilterHelper.newCondition((String)"sceneResourceId", (SearchOperator)SearchOperator.eq, (Object)sceneResourceId));
        sa.addSearchFilter(SearchFilterHelper.newCondition((String)"actionTypeId", (SearchOperator)SearchOperator.eq, (Object)actionTypeId));
        sa.addSearchFilter(SearchFilterHelper.newCondition((String)"buildId", (SearchOperator)SearchOperator.eq, (Object)buildId));
        sa.addSort(new Sort(Sort.Direction.DESC, new String[]{"id"}));
        sa.setPage(0, 1);
        List actionRunList = this.actionRunRepository.findAll(sa).getContent();
        if (actionRunList == null || actionRunList.size() == 0) {
            m1.set(cacheKey, (Object)this.EmptyToActionRun);
            return null;
        }
        latestRun = (ToActionRun)actionRunList.get(0);
        m1.set(cacheKey, (Object)latestRun);
        return latestRun;
    }

    public List<ToScriptRun> getScriptRunHistory(Long actionRunId) {
        return this.scriptRunMybatisDao.getScriptRunHistory(actionRunId);
    }

    public ToBuild findPlanLastestBuild(Long planId) {
        return this.buildMybatisDao.findLastBuildByPlanId(planId);
    }

    public List<ToBuild> findBuildListByPlanId(Long planId) {
        HashMap<String, Long> params = new HashMap<String, Long>();
        params.put("planId", planId);
        return this.buildMybatisDao.getList(params);
    }

    public List<ToBuild> findBuildListByPlanIdOrderByIdDesc(Long planId) {
        PageRequest pageable = new PageRequest(0, 10);
        ArrayList<ToBuild> toBuildListRst = new ArrayList<ToBuild>();
        List<ToBuild> toBuildList = this.buildRepository.findTop10ByPlanIdOrderByIdDesc(planId, (Pageable)pageable);
        for (ToBuild toBuild : toBuildList) {
            if (BuildStatus.LINK.getName().equals(toBuild.getStatus())) {
                toBuild = this.findBuildLog(toBuild.getCreatorId());
            }
            if (toBuild == null) continue;
            User user = (User)this.userService.findOne(toBuild.getCreatorId());
            if (user != null) {
                toBuild.setCreatorName(user.getUsername());
            }
            toBuildListRst.add(toBuild);
        }
        return toBuildListRst;
    }

    public List<ToActionRun> getList(Map params) {
        return this.actionRunMybatisDao.findList(params);
    }

    @Transactional
    public int changeActionRunStatus(Long buildId, Long sceneResourceId, Long actionTypeId, String oldStatus, String newStatus) {
        String cacheKey;
        MemcachedUtil m1 = MemcachedUtil.getInstance();
        ToActionRun latestRun = (ToActionRun)m1.get(cacheKey = "ActionRun_" + buildId + "_" + sceneResourceId + "_" + actionTypeId);
        if (latestRun != null && latestRun.getId() != null && oldStatus.equals(latestRun.getStatus())) {
            latestRun.setStatus(newStatus);
            m1.set(cacheKey, (Object)latestRun);
        }
        return this.actionRunMybatisDao.changeRunStatus(buildId, sceneResourceId, actionTypeId, oldStatus, newStatus);
    }

    @Transactional
    public int changeActionRunStatus(Long buildId, String oldStatus, String newStatus) {
        HashMap<String, Object> params = new HashMap<String, Object>();
        params.put("buildId", buildId);
        params.put("status", oldStatus);
        List<ToActionRun> actionRunList = this.actionRunMybatisDao.findList(params);
        MemcachedUtil m1 = MemcachedUtil.getInstance();
        for (ToActionRun actionRun : actionRunList) {
            String cacheKey = "ActionRun_" + buildId + "_" + actionRun.getSceneResourceId() + "_" + actionRun.getActionTypeId();
            ToActionRun latestRun = (ToActionRun)m1.get(cacheKey);
            if (latestRun == null || latestRun.getId() == null || !oldStatus.equals(latestRun.getStatus())) continue;
            latestRun.setStatus(newStatus);
            m1.set(cacheKey, (Object)latestRun);
        }
        return this.actionRunMybatisDao.changeRunStatus(buildId, null, null, oldStatus, newStatus);
    }
}
