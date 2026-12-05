#!/usr/bin/python3
"""Render the two environment jobs from the installed sandboxed JDK 21 pipeline."""
import sys
from pathlib import Path
from xml.etree import ElementTree as ET

from build import DEPLOY_JOBS


def prepare_jobs(source, directory):
    for environment, name in DEPLOY_JOBS.items():
        root = ET.parse(str(source)).getroot()
        parameters = root.find('./properties/hudson.model.ParametersDefinitionProperty/parameterDefinitions')
        if (root.tag != 'flow-definition' or root.findtext('definition/sandbox') != 'true'
                or root.findtext('definition/script', '').count('/etc/jenkins/jdk21-jar.sh') != 3
                or parameters is None or [param.findtext('name') for param in parameters]
                != ['res_id', 'APP_ID', 'GIT_URL', 'GIT_REF']):
            raise ValueError('The installed JDK 21 job definition changed')
        param = ET.SubElement(parameters, 'hudson.model.StringParameterDefinition')
        ET.SubElement(param, 'name').text = 'VALIDATED_COMMIT'
        ET.SubElement(param, 'description').text = 'Git commit checked by TheOne before submission'
        ET.SubElement(param, 'defaultValue').text = ''
        ET.SubElement(param, 'trim').text = 'true'
        description = root.find('description')
        if description is None:
            description = ET.SubElement(root, 'description')
        description.text = 'TheOne managed JDK 21 Spring Boot JAR builds for ' + environment
        job = directory / name
        job.mkdir()
        ET.ElementTree(root).write(str(job / 'config.xml'), encoding='utf-8', xml_declaration=True)


if __name__ == '__main__':
    prepare_jobs(Path(sys.argv[1]), Path(sys.argv[2]))
