'use client';

import { snapshotPage } from '@/components/snapshot-page';

export default snapshotPage(['ecs-snapshot.json', 'server-specs.json', 'snapshot.json'], () => import('./server-overview'));
