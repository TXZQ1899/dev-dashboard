/** Suggest a log path only when all identifiable JAR directories agree. */
export function suggestGcLogPath(commands: string[]): string {
  const paths = commands
    .map((command) => command.match(/(?:^|\s)-jar\s+(\/[^\s]+)\.jar(?:\s|$)/)?.[1]?.replace(/\/[^/]+$/, '') || '')
    .filter(Boolean);
  return paths.length > 0 && paths.every((path) => path === paths[0]) ? `${paths[0]}/logs/gc.log` : '';
}
