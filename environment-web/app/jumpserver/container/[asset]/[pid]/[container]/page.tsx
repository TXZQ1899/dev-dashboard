import SnapshotView from './snapshot-view';

export const metadata = { title: '容器信息 · EnvScope' };

export default async function ContainerInfoPage({ params }: { params: Promise<{ asset: string; pid: string; container: string }> }) {
  return <SnapshotView {...await params} />;
}
