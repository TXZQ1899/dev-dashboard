import socket
import struct
import unittest
from unittest.mock import Mock, patch

import broker


class TestBrokerPeer(unittest.TestCase):
    def setUp(self):
        option = patch.object(socket, 'SO_PEERCRED', getattr(socket, 'SO_PEERCRED', 17), create=True)
        option.start()
        self.addCleanup(option.stop)

    def admitted(self, uid, groups='', pid=42):
        request = Mock()
        request.getsockopt.return_value = struct.pack('3i', pid, uid, 991)
        with patch.object(broker.Path, 'read_text', return_value=groups):
            result = broker.authorized_sender(request, 993)
        request.getsockopt.assert_called_once_with(socket.SOL_SOCKET, socket.SO_PEERCRED, 12)
        return result

    def test_existing_account_is_admitted(self):
        self.assertTrue(self.admitted(993))

    def test_root_in_replica_unit_is_admitted_on_both_cgroup_versions(self):
        for prefix in ('1:name=systemd:', '0::'):
            with self.subTest(prefix=prefix):
                self.assertTrue(self.admitted(0, prefix+broker.THEONE_SERVICE_CGROUP+'\n'))

    def test_unrelated_root_and_other_uids_are_rejected(self):
        self.assertFalse(self.admitted(0, '0::/system.slice/other.service'))
        self.assertFalse(self.admitted(0, '1:cpu:'+broker.THEONE_SERVICE_CGROUP))
        self.assertFalse(self.admitted(0, '0::'+broker.THEONE_SERVICE_CGROUP+'.other'))
        self.assertFalse(self.admitted(992, '0::'+broker.THEONE_SERVICE_CGROUP))
        self.assertFalse(self.admitted(0, '0::'+broker.THEONE_SERVICE_CGROUP, pid=0))

    def test_root_is_rejected_when_the_process_is_gone_or_unreadable(self):
        request = Mock()
        request.getsockopt.return_value = struct.pack('3i', 42, 0, 0)
        with patch.object(broker.Path, 'read_text', side_effect=FileNotFoundError):
            self.assertFalse(broker.authorized_sender(request, 993))


if __name__ == '__main__':
    unittest.main()
