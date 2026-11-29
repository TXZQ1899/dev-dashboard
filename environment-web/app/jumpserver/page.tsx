'use client';

import { snapshotPage } from '@/components/snapshot-page';

export default snapshotPage(['jumpserver-assets.json', 'ecs-snapshot.json'], () => import('./jumpserver-view'));
