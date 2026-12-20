export class ApiError extends Error {
  status: number;
  data: Record<string, unknown>;
  constructor(message: string, status: number, data: Record<string, unknown>) {
    super(message);
    this.status = status;
    this.data = data;
  }
}

let onUnauthorized: (() => void) | null = null;
export function setUnauthorizedHandler(fn: (() => void) | null): void {
  onUnauthorized = fn;
}

interface ApiOpts {
  method?: string;
  body?: unknown;
}

async function parse(resp: Response): Promise<Record<string, unknown>> {
  try {
    return (await resp.json()) as Record<string, unknown>;
  } catch {
    return {};
  }
}

function fail(resp: Response, data: Record<string, unknown>): never {
  if (resp.status === 401 && onUnauthorized) onUnauthorized();
  const hint = (data.hint || data.error) as string | undefined;
  throw new ApiError(hint || `HTTP ${resp.status}`, resp.status, data);
}

export async function api<T = Record<string, unknown>>(path: string, opts: ApiOpts = {}): Promise<T> {
  const init: RequestInit = { method: opts.method || 'GET', headers: {} };
  if (opts.body !== undefined) {
    init.method = opts.method || 'POST';
    (init.headers as Record<string, string>)['Content-Type'] = 'application/json';
    (init.headers as Record<string, string>)['X-Requested-With'] = 'zc-admin';
    init.body = JSON.stringify(opts.body);
  }
  const resp = await fetch(path, init);
  const data = await parse(resp);
  if (!resp.ok) fail(resp, data);
  return data as T;
}

export async function uploadPackage(kind: string, managed: boolean, file: File): Promise<{ package: { kind: string; name: string; version: string } }> {
  const resp = await fetch(`/admin/api/packages/upload?kind=${kind}&managed=${managed ? '1' : '0'}`, {
    method: 'POST',
    headers: { 'X-Requested-With': 'zc-admin', 'Content-Type': 'application/gzip' },
    body: file,
  });
  const data = await parse(resp);
  if (!resp.ok) fail(resp, data);
  return data as { package: { kind: string; name: string; version: string } };
}