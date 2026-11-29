'use client';

import { snapshotPage } from '@/components/snapshot-page';

export default snapshotPage(['jumpserver-snapshot.json'], () => import('./container-info-view'));
