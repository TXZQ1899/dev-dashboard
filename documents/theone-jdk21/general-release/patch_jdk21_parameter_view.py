"""Show the JDK 21 template and display its deployment-managed version."""

from pathlib import Path
import sys


ANCHOR = "<es:contentHeader/>"
LINKS = """
<c:if test="${jdk21ParameterView}">
    <p>
        <c:choose>
            <c:when test="${jdk21LegacyParameterView}">
                <a href="${ctx}/sceneResourceProp/listConfigValue?sceneResourceId=${sceneResourceId}">返回 JDK 21 参数模板</a>
            </c:when>
            <c:otherwise>
                <a href="${ctx}/sceneResourceProp/listConfigValue?sceneResourceId=${sceneResourceId}&amp;legacy=1">查看全部兼容参数</a>
            </c:otherwise>
        </c:choose>
    </p>
</c:if>
"""
OLD_LINKS = LINKS.replace("返回 JDK 21 参数模板", "返回运行参数")
LOOP = '<c:forEach items="${scenePropConfigList}" var="m" varStatus="status">'
MANAGED_VERSION = """<c:set var="jdk21ManagedVersion"
                 value="${jdk21ManagedParameters and m.propName eq 'version_code'}"/>"""


def patch(source):
    if OLD_LINKS in source:
        source = source.replace(OLD_LINKS, LINKS, 1)
    elif LINKS not in source:
        source = replace_one(source, ANCHOR, ANCHOR + LINKS)
    if MANAGED_VERSION in source:
        return source
    source = replace_one(source, LOOP, LOOP + "\n        " + MANAGED_VERSION)
    readonly = """<c:if test="${jdk21ManagedVersion}">readonly="readonly"</c:if>"""
    for field in ("configValue", "scenePropDescription"):
        start = '<textarea name="' + field + '"'
        source = replace_one(source, start, start + " " + readonly)
    select = '<select id="isValid" name="isValid"'
    source = replace_one(source, select, select
                         + """ <c:if test="${jdk21ManagedVersion}">disabled="disabled"</c:if>""")
    multi = "for(var i=0;i<form1.propId.length;i++){"
    source = replace_one(source, multi, multi + "\n             if (form1.configValue[i].readOnly) continue;")
    single = "customerArray.push({sceneResourceId:form1.sceneResourceId.value,"
    return replace_one(source, single, "if (!form1.configValue.readOnly) " + single)


def replace_one(source, old, new):
    if source.count(old) != 1:
        raise ValueError("Unexpected native parameter form: " + old)
    return source.replace(old, new, 1)


if __name__ == "__main__":
    original, output = map(Path, sys.argv[1:])
    output.write_text(patch(original.read_text(encoding="utf-8")), encoding="utf-8")
