import SnapshotView from './snapshot-view';

export const metadata = { title: '应用进程分析 · EnvScope' };

export default async function ApplicationCheckPage({ params }: { params: Promise<{ asset: string; pid: string }> }) {
  return <SnapshotView {...await params} />;
}
