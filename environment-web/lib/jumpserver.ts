import snapshot from './jumpserver-snapshot.json';

import { jumpserverLoginUrl } from './jumpserver-link';
export { jumpserverLoginUrl, JUMPSERVER_BASE_URL } from './jumpserver-link';

/** 从当前快照按 IP 查找 JumpServer 直连登录链接；未收录返回 undefined */
const assetIdByIp = new Map<string, string>();
for (const a of snapshot.assets) assetIdByIp.set(a.ip, a.id);
export function jumpserverAssetHrefByIp(ip: string): string | undefined {
  const assetId = assetIdByIp.get(ip);
  return assetId ? jumpserverLoginUrl(assetId) : undefined;
}

export const jumpserver = snapshot;
