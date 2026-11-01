/**
 * Stable random id for client-side list keys.
 *
 * `crypto.randomUUID()` only exists in secure contexts (HTTPS or localhost), so
 * uploading over plain HTTP to a LAN IP would otherwise throw in Safari.
 */
export function newId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;
}
