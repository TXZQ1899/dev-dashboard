import unittest
from decimal import Decimal
from unittest.mock import Mock

from aliyun_billing import database_candidates, details, lookup


class BillingTest(unittest.TestCase):
    def test_identity_and_refund(self):
        ecs = dict(tenantId='a', accountId='1', id='i', privateIps=['ip'], publicIps=[], observedAt='now')
        row = dict(ProductCode='ecs', InstanceID='i', Currency='CNY', OwnerID='1', PretaxAmount='1.23')
        report = dict(tenant='a', account='1', differences={'ecs': '0'}, collectedAt='now',
                      rows=[row, dict(row, PretaxAmount='-0.13'), dict(row, OwnerID='2')])
        self.assertEqual(lookup([ecs], 'ip', report)['CNY'], Decimal('1.10'))
        self.assertEqual(lookup([ecs, ecs], 'ip', report)['status'], 'AMBIGUOUS')
        report['rows'] = []
        self.assertIsNone(lookup([ecs], 'ip', report)['CNY'])

    def test_dms(self):
        rows = [dict(resourceKey='r', **{'实例ID': 'db'}), dict(resourceKey='s', cloudInstanceId='db')]
        result = database_candidates(rows, dict(rows=[dict(ProductCode='rds', InstanceID='db')]))
        self.assertEqual([r['status'] for r in result], ['UNKNOWN', 'INFERRED'])

    def test_pages(self):
        client = Mock()
        page = dict(BillingCycle='2026-12', TotalCount=2, Items=[dict(ProductCode='ecs')])
        client.call.side_effect = [{'Data': dict(page, NextToken='x')}, {'Data': page}]
        self.assertEqual(len(details(client, '2026-12', 'ecs')), 2)
        client.call.side_effect = [{'Data': page}]
        with self.assertRaises(ValueError):
            details(client, '2026-12', 'ecs')
