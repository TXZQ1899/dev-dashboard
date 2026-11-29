'use client';

import { snapshotPage } from '@/components/snapshot-page';

export default snapshotPage(['snapshot.json', 'repositories.json'], () => import('./application-list'));
