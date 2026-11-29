import SnapshotView from './snapshot-view';

export const metadata = { title: '代码库详情 · EnvScope' };

export default async function RepositoryPage({ params }: { params: Promise<{ id: string }> }) {
  return <SnapshotView {...await params} />;
}
