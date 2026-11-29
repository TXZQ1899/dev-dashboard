'use client';

import { snapshotPage } from '@/components/snapshot-page';
import { processSnapshots } from '@/lib/snapshot-profiles';

export default snapshotPage(processSnapshots, () => import('./ip-set-view'));
