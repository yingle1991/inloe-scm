export interface ServiceInfo {
  name: string;
  version: string;
  transport: string;
}

export interface Overview {
  service: ServiceInfo;
  server_time: string;
  today: { queries: number; rows: number };
  tokens: { total: number; enabled: number };
  audit_log_dir: string;
}

export interface AuditEntry {
  ts: string;
  trace_id?: string;
  duration_ms?: number;
  actor?: { role?: string; user_name?: string; username?: string };
  auth?: { method?: string; credential_id?: string };
  network?: { client_ip?: string };
  request?: { tool?: string };
  result?: { status?: string; row_count?: number; mask_level?: string; block_reason?: string };
}

export interface AuditResponse {
  entries: AuditEntry[];
  summary: { total: number; ok: number; blocked: number; error: number };
  truncated?: boolean;
}

export interface TokenRow {
  token_id: string;
  name: string;
  role: string;
  user_name?: string;
  dept?: string;
  created_at?: string;
  enabled?: boolean;
  today?: { queries?: number; rows?: number; blocked?: number; last_ts?: string };
}

export interface MintResult {
  entry: { token_id: string; role: string; name: string; created_at: string };
  raw_token: string;
}

export interface UserRow {
  username: string;
  name?: string;
  role: string;
  permissions?: string[];
  dept?: string;
  enabled?: boolean;
  updated_at?: string;
}

export interface UsersResponse {
  users: UserRow[];
  role_permissions: Record<string, string[]>;
}

export interface MemoryEntry {
  text: string;
  source?: string;
  created_at?: string;
  updated_at?: string;
}

export interface MemoryRow {
  username: string;
  enabled: boolean;
  count: number;
  updated_at?: string;
  entries: MemoryEntry[];
}

export interface ManagedSection {
  managed?: boolean;
  [key: string]: unknown;
}

export interface PackageRow {
  kind: 'plugin' | 'skill';
  name: string;
  version: string;
  managed: boolean;
  size?: number;
  uploaded_at?: string;
  description?: string;
}

export interface RolePolicy {
  desc?: string;
  mask_level?: string;
  tools?: string[];
  max_rows_per_query?: number;
  daily_row_quota?: number;
  daily_query_quota?: number;
}

export interface PolicyResponse {
  roles: Record<string, RolePolicy>;
  apps?: { inloe?: { roles?: Record<string, string[]> } };
  permission_values?: string[];
  version?: number | string;
  allowed_databases?: string[];
  audit?: { log_dir?: string; retention_days?: number };
}

export interface SessionInfo {
  authed: boolean;
  password_set: boolean;
}
