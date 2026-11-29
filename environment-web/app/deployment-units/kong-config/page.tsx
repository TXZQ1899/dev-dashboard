import Link from 'next/link';
import { Shell } from '@/components/shell';
import { KongConfigView } from './view';
import './style.css';

export const metadata = { title: 'Kong 配置 · EnvScope' };

export default async function KongConfigPage({ searchParams }: {searchParams: Promise<{unitId?: string; gateway?: string}>}) {
  const {unitId = '', gateway = ''} = await searchParams;
  return <Shell active="deployment-units"><main className="kong-config-page">
    <Link href="/deployment-units">← 返回部署单元</Link>
    <KongConfigView unitId={unitId} gateway={gateway} />
  </main></Shell>;
}
