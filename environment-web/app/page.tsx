'use client';

import { snapshotPage } from '@/components/snapshot-page';

export default snapshotPage(['snapshot.json'], () => import('./dashboard'));
