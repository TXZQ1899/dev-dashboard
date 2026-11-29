'use client';

import { snapshotPage } from '@/components/snapshot-page';

export default snapshotPage([
  'snapshot.json', 'repositories.json', 'jumpserver-assets.json', 'ecs-snapshot.json',
  'clb-snapshot.json', 'nat-snapshot.json', 'cloud-dns-snapshot.json',
  'dns-snapshot.json', 'eip-snapshot.json',
], () => import('./resource-view'));
