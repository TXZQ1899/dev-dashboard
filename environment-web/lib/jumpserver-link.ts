/** JumpServer 控制台基础地址（与 runtime/server_inventory.py 中 BASE 常量一致） */
export const JUMPSERVER_BASE_URL = 'http://10.179.2.146:8080';

/** 生成 JumpServer Luna 资产直连登录 URL：login_to 参数即资产 ID */
export function jumpserverLoginUrl(assetId: string): string {
  return `${JUMPSERVER_BASE_URL}/luna/?login_to=${encodeURIComponent(assetId)}`;
}

