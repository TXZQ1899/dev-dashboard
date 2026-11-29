'use client';

import { useEffect, useState, type ComponentType } from 'react';
import { loadSnapshots, type SnapshotName } from '@/lib/runtime-snapshots';

export function snapshotPage<Props extends object>(
  names: readonly SnapshotName[],
  importPage: () => Promise<{ default: ComponentType<Props> }>,
) {
  return function SnapshotPage(props: Props) {
    const [Page, setPage] = useState<ComponentType<Props>>();
    const [failed, setFailed] = useState(false);

    useEffect(() => {
      let mounted = true;
      loadSnapshots(names).then(importPage).then(module => {
        if (mounted) setPage(() => module.default);
      }).catch(error => {
        console.error('Unable to load the page snapshot', error);
        if (mounted) setFailed(true);
      });
      return () => { mounted = false; };
    }, []);

    if (Page) return <Page {...props} />;
    if (failed) return <main className="panel" role="alert">
      无法加载当前数据快照。 <button type="button" onClick={() => window.location.reload()}>重新加载</button>
    </main>;
    return <main className="panel"><output>正在加载数据快照…</output></main>;
  };
}
