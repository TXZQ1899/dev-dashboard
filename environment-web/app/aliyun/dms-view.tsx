'use client';

import { snapshotPage } from '@/components/snapshot-page';

export default snapshotPage(['dms-snapshot.json'], () => import('./dms-inventory'));
