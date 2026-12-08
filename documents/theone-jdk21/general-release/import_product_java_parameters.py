#!/usr/bin/env python3
"""Import the supported JDK 21 runtime parameters of a Java command into TheOne."""

import argparse
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
from urllib.parse import urlsplit


DEFAULT_PROPERTIES = Path('/opt/devops-jdk21-lab/apps/theone-web/WEB-INF/classes/resources.properties')
NACOS_FIELDS = tuple('spring.cloud.nacos.' + section + '.' + field
                     for section in ('config', 'discovery')
                     for field in ('server-addr', 'namespace', 'group'))
HEAP_PATTERN = r'[1-9][0-9]{0,8}[kKmMgG]'
STACK_PATTERN = r'[1-9][0-9]{0,8}[kKmM]'
OPEN_PATTERN = r'[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+=ALL-UNNAMED'


def remember(values, key, value):
    if key in values and values[key] != value:
        raise ValueError('Conflicting values for ' + key)
    values[key] = value


def parse_java_command(text):
    # Accept shell continuations and one argument per line, including pasted command reports.
    args = shlex.split(re.sub(r'\\[ \t]*(?:\r?\n|$)', ' ', text))
    if not args or Path(args[0]).name != 'java' or args.count('-jar') != 1:
        raise ValueError('Provide one Java command with exactly one -jar option')
    jar = args.index('-jar')
    if jar == len(args)-1 or args[jar+1].startswith('-') or not args[jar+1].endswith('.jar'):
        raise ValueError('The -jar option must name a JAR file')

    values = {}
    profiles = {}
    opens = []
    options = iter(args[1:jar])
    for arg in options:
        if arg == '--add-opens' or arg.startswith('--add-opens='):
            setting = next(options, '') if arg == '--add-opens' else arg.split('=', 1)[1]
            if len(setting) > 180 or not re.fullmatch(OPEN_PATTERN, setting):
                raise ValueError('Invalid --add-opens option')
            if setting not in opens:
                opens.append(setting)
        elif arg.startswith(('-Xms', '-Xmx', '-Xss')):
            key, value = arg[1:4], arg[4:]
            if not re.fullmatch(STACK_PATTERN if key == 'Xss' else HEAP_PATTERN, value):
                raise ValueError('Invalid ' + key + ' option')
            remember(values, key, value)
        elif arg.startswith('-D'):
            parse_property(values, profiles, arg[2:])
    for arg in args[jar+2:]:
        if arg.startswith('--'):
            parse_property(values, profiles, arg[2:])
    if profiles and profiles['spring.profiles.active'] != 'prod':
        raise ValueError('The command declares a Spring profile other than prod')
    if len(opens) > 12:
        raise ValueError('The production parameter page supports at most 12 --add-opens options')
    if opens:
        values['AddOpens'] = ','.join(opens)
    if not values:
        raise ValueError('No supported production parameters were found')
    return values


def parse_property(values, profiles, text):
    name, separator, value = text.partition('=')
    if name not in NACOS_FIELDS and name != 'spring.profiles.active':
        return
    if not separator:
        raise ValueError('Expected a value for ' + name)
    if name == 'spring.profiles.active':
        remember(profiles, name, value)
        return
    pattern = r'[A-Za-z0-9][A-Za-z0-9:./,_-]{0,511}' if name.endswith('.server-addr') else r'[A-Za-z0-9_.-]{1,128}'
    if not re.fullmatch(pattern, value):
        raise ValueError('Invalid value for ' + name)
    remember(values, name, value)


def positive_id(value):
    if not re.fullmatch(r'[1-9][0-9]{0,17}', value):
        raise argparse.ArgumentTypeError('expected a positive TheOne ID')
    return int(value)


def sql_string(value):
    return "CONVERT(UNHEX('{}') USING utf8mb4)".format(value.encode('utf-8').hex())


def mysql_command(properties):
    config = dict(line.strip().split('=', 1) for line in properties.read_text().splitlines()
                  if line.strip().startswith('connection.') and '=' in line)
    url = urlsplit(config['connection.url'].strip()[5:])
    if url.scheme != 'mysql' or not url.hostname or not re.fullmatch(r'/[A-Za-z0-9_]+', url.path):
        raise ValueError('Invalid TheOne MySQL configuration')
    return (['mysql', '--no-defaults', '--batch', '--raw', '--skip-column-names', '--default-character-set=utf8mb4',
             '--connect-timeout=6', '-h', url.hostname, '-P', str(url.port or 3306),
             '-u', config['connection.username'].strip(), url.path[1:]],
            dict(os.environ, MYSQL_PWD=config['connection.password'].strip()))


def heap_bytes_sql(name):
    return ("CAST(LEFT({0}, LENGTH({0})-1) AS UNSIGNED) * CASE LOWER(RIGHT({0},1)) "
            "WHEN 'k' THEN 1024 WHEN 'm' THEN 1048576 WHEN 'g' THEN 1073741824 END".format(name))


def transaction_sql(app_id, deploy_id, values, apply):
    rows = ',\n'.join('({},{})'.format(sql_string(key), sql_string(value)) for key, value in values.items())
    return f"""
CREATE TEMPORARY TABLE jdk21_import_requested (
    prop_name VARCHAR(128) PRIMARY KEY, config_value TEXT NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT INTO jdk21_import_requested VALUES {rows};
SET @locked_deploy = NULL;
START TRANSACTION;
SELECT d.id INTO @locked_deploy FROM ops_app_deploy d
WHERE d.id={deploy_id} AND d.app_id={app_id} AND d.app_env='PRODUCT' FOR UPDATE;

SELECT COUNT(*),MIN(r.id) INTO @resource_count,@resource
FROM ops_app_deploy d JOIN to_vm h ON h.id=d.vm_id AND h.ip=d.ip AND h.is_valid='Y'
JOIN to_scene_resource r ON r.vm_id=d.vm_id AND r.is_valid='Y'
  AND r.resource_name=CONCAT('JDK21-PRODUCT-deploy-',d.id,'-',d.vm_id)
JOIN to_scene s ON s.id=r.scene_id AND s.scene_type='PRODUCT' AND s.is_valid='Y'
JOIN to_resource_type t ON t.id=r.resource_type_id AND t.resource_type_code='jdk21-managed-jar-product' AND t.is_valid='Y'
WHERE d.id=@locked_deploy;

SET @active = (SELECT COUNT(*) FROM to_build b JOIN to_plan p ON p.id=b.plan_id
    LEFT JOIN ops_jdk21_product_release q ON p.object_type IN ('jdk21_prod_deploy','jdk21_prod_restart','jdk21_prod_stop')
         AND q.id=p.object_id
    LEFT JOIN ops_app_deploy d ON p.object_type='deploy_type' AND d.id=p.object_id AND d.app_env='PRODUCT'
    WHERE p.scene_id IN (SELECT id FROM to_scene WHERE scene_type='PRODUCT' AND is_valid='Y')
    AND b.end_time IS NULL AND b.status IN ('INIT','RUNNING')
    AND (q.app_id={app_id} OR d.app_id={app_id} OR (p.object_type='app_type' AND p.object_id={app_id})));

CREATE TEMPORARY TABLE jdk21_import_plan AS
SELECT requested.prop_name,requested.config_value,p.id AS prop_id,v.id AS value_id,
       v.config_value AS previous_value,r.creator_id,
       (SELECT COUNT(*) FROM to_scene_resource_prop history WHERE history.resource_id=r.id AND history.prop_id=p.id) AS related_rows
FROM jdk21_import_requested requested
JOIN to_scene_resource r ON r.id=@resource
JOIN to_resource_prop p ON p.resource_type_id=r.resource_type_id AND p.is_valid='Y'
     AND BINARY p.prop_name=BINARY requested.prop_name
LEFT JOIN to_scene_resource_prop v ON v.resource_id=r.id AND v.prop_id=p.id AND v.is_valid='Y';

SELECT COALESCE(MAX(CASE WHEN p.prop_name='Xms' THEN COALESCE(requested.config_value,v.config_value) END),''),
       COALESCE(MAX(CASE WHEN p.prop_name='Xmx' THEN COALESCE(requested.config_value,v.config_value) END),'')
       INTO @xms,@xmx
FROM to_scene_resource r JOIN to_resource_prop p ON p.resource_type_id=r.resource_type_id AND p.is_valid='Y'
LEFT JOIN jdk21_import_requested requested ON BINARY requested.prop_name=BINARY p.prop_name
LEFT JOIN to_scene_resource_prop v ON v.resource_id=r.id AND v.prop_id=p.id AND v.is_valid='Y'
WHERE r.id=@resource AND p.prop_name IN ('Xms','Xmx');
SET @xms=TRIM(@xms), @xmx=COALESCE(NULLIF(TRIM(@xmx),''),'512m');
SET @heap_ok = @xmx REGEXP '^{HEAP_PATTERN}$' AND (@xms='' OR
    (@xms REGEXP '^{HEAP_PATTERN}$' AND {heap_bytes_sql('@xms')} <= {heap_bytes_sql('@xmx')}));

SELECT COUNT(*),COUNT(DISTINCT prop_name),COALESCE(SUM(value_id IS NULL AND related_rows>0),0)
INTO @rows,@fields,@inactive FROM jdk21_import_plan;
SET @ok = @resource_count=1 AND @rows={len(values)} AND @fields={len(values)} AND @inactive=0 AND @active=0 AND @heap_ok;
SELECT JSON_OBJECT('kind','check','resource',@resource,'resourceCount',@resource_count,'fields',@fields,
                   'rows',@rows,'inactive',@inactive,'active',@active,'heap',@heap_ok,'ok',@ok);
SELECT JSON_OBJECT('kind','parameter','name',prop_name,'previous',previous_value,'value',config_value)
FROM jdk21_import_plan ORDER BY prop_id;

UPDATE to_scene_resource_prop v JOIN jdk21_import_plan p ON p.value_id=v.id
SET v.config_value=p.config_value,v.update_time=NOW()
WHERE @ok=1 AND {int(apply)}=1 AND v.resource_id=@resource AND v.is_valid='Y'
AND NOT (BINARY v.config_value <=> BINARY p.config_value);
SET @updated=ROW_COUNT();
INSERT INTO to_scene_resource_prop(resource_id,prop_id,config_value,creator_id,create_time,update_time,is_valid)
SELECT @resource,prop_id,config_value,creator_id,NOW(),NOW(),'Y' FROM jdk21_import_plan
WHERE @ok=1 AND {int(apply)}=1 AND value_id IS NULL;
SET @inserted=ROW_COUNT();
SELECT JSON_OBJECT('kind','stored','name',p.prop_name,'value',v.config_value)
FROM jdk21_import_plan p JOIN to_scene_resource_prop v ON v.prop_id=p.prop_id AND v.resource_id=@resource AND v.is_valid='Y';
SELECT JSON_OBJECT('kind','writes','count',@updated+@inserted);
{'COMMIT' if apply else 'ROLLBACK'};
"""


def explain_check(check, expected):
    if check['resourceCount'] != 1:
        raise ValueError('No unique JDK 21 parameter resource for the specified production node')
    if check['active']:
        raise ValueError('A production operation for this application is in progress')
    if check['fields'] != expected or check['rows'] != expected or check['inactive']:
        raise ValueError('The requested fields are missing, duplicated or inactive on the parameter page')
    if not check['heap']:
        raise ValueError('Effective Xms and Xmx are invalid or Xms exceeds Xmx')


def main():
    parser = argparse.ArgumentParser(description=__doc__, epilog='Run on the DevOps replica. A preview does not save changes.')
    parser.add_argument('--app-id', required=True, type=positive_id)
    parser.add_argument('--deploy-id', required=True, type=positive_id)
    parser.add_argument('--command-file', type=Path, help='Read the Java command from this file, otherwise use stdin')
    parser.add_argument('--properties', type=Path, default=DEFAULT_PROPERTIES, help='TheOne resources.properties path')
    parser.add_argument('--apply', action='store_true', help='Save only the parameters present in the supplied command')
    args = parser.parse_args()
    try:
        command = args.command_file.read_text() if args.command_file else sys.stdin.read()
        values = parse_java_command(command)
        mysql, env = mysql_command(args.properties)
        result = subprocess.run(mysql, input=transaction_sql(args.app_id, args.deploy_id, values, args.apply).encode(),
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=45, env=env)
        if result.returncode:
            error = re.search(rb'ERROR (\d+)', result.stderr)
            raise ValueError('MySQL transaction failed' + (' (error ' + error.group(1).decode() + ')' if error else ''))
        records = [json.loads(line) for line in result.stdout.decode().splitlines()]
        check, = [record for record in records if record['kind'] == 'check']
        explain_check(check, len(values))
        if not check['ok']:
            raise ValueError('The production parameter scope could not be verified')
        if args.apply:
            stored = {row['name']: row['value'] for row in records if row['kind'] == 'stored'}
            if stored != values:
                raise ValueError('Saved values failed readback verification')
        report = {
            'mode': 'applied' if args.apply else 'preview', 'appId': args.app_id, 'deployId': args.deploy_id,
            'resourceId': check['resource'], 'rowsWritten': next(row['count'] for row in records if row['kind'] == 'writes'),
            'parameters': {row['name']: {'previous': row['previous'], 'value': row['value']}
                           for row in records if row['kind'] == 'parameter'},
        }
        print(json.dumps(report, ensure_ascii=False, indent=2))
    except (OSError, KeyError, ValueError, subprocess.SubprocessError) as error:
        parser.exit(1, 'Import failed: {}\n'.format(error))


if __name__ == '__main__':
    main()
