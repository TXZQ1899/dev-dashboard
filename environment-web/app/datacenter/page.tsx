'use client';

import { snapshotPage } from '@/components/snapshot-page';

export default snapshotPage(['server-specs.json', 'snapshot.json'], () => import('./datacenter-view'));
