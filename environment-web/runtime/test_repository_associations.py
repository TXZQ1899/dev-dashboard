import unittest
from repository_associations import reconcile_application


class RepositoryAssociationsTests(unittest.TestCase):
    def test_refresh_moves_only_target_application_and_retains_access_evidence(self):
        old = 'https://codeup.aliyun.com/org/team/old.git'
        new = 'https://codeup.aliyun.com/org/team/new.git'
        override = 'https://codeup.aliyun.com/org/team/test.git'
        app = {'id':'1','name':'orders','branch':'main'}
        unrelated = {'id':'2','name':'another','branch':'main'}
        original = {
            'groups':[{'id':'group','path':'org/team'}],
            'repos':[
                {'id':'old','url':old,'apps':[app, unrelated],'inCodeup':True,'difference':'both','access':'是'},
                {'id':'new','url':new,'apps':[],'inCodeup':True,'difference':'codeup_only','access':'是'},
            ],
            'accessDate':'preserve',
        }
        result = reconcile_application(original, {**app, 'repository':new,
                                                  'envs':{'TEST':[{'repository':override}]}})
        by_name = {row.get('id'): row for row in result['repos']}
        self.assertEqual(by_name['old']['apps'], [unrelated])
        self.assertEqual(by_name['new']['apps'], [app])
        self.assertEqual(by_name['new']['access'], '是')
        self.assertEqual(next(row for row in result['repos'] if row.get('name') == 'test')['access'], '无法确认')
        self.assertEqual(result['accessDate'], 'preserve')
        self.assertEqual(original['repos'][0]['apps'], [app, unrelated])
