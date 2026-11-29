'use client';

import { Suspense } from 'react';
import { useSearchParams } from 'next/navigation';
import { snapshotPage } from '@/components/snapshot-page';

const Certificates = snapshotPage(['clb-snapshot.json'], () => import('./certificate-landing'));
const Resources = snapshotPage([
  'clb-snapshot.json', 'nat-snapshot.json', 'ecs-snapshot.json', 'jumpserver-assets.json',
  'cloud-dns-snapshot.json', 'dns-snapshot.json', 'eip-snapshot.json',
], () => import('./clb-view'));

function ClbPage() {
  const query = useSearchParams();
  return ['dns', 'instances', 'eip', 'nat'].includes(query.get('view') ?? '')
    ? <Resources /> : <Certificates />;
}

export default function Page() {
  return <Suspense><ClbPage /></Suspense>;
}
