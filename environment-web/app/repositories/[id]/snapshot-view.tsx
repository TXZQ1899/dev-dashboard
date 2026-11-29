'use client';

import { snapshotPage } from '@/components/snapshot-page';

export default snapshotPage(['repositories.json', 'snapshot.json'], () => import('./repository-detail'));
