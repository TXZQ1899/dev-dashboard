'use client';

import { snapshotPage } from '@/components/snapshot-page';

export default snapshotPage(['ecs-snapshot.json'], () => import('./ecs-inventory'));
