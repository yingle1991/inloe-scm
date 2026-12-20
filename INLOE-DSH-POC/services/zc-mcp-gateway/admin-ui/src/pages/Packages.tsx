import { useCallback, useEffect, useRef, useState } from 'react';
import { api, uploadPackage } from '../api/client';
import type { PackageRow } from '../api/types';
import { IconPackage, IconPlus, IconRefresh, IconTrash } from '../components/icons';
import { Button, Card, Empty, Field, PageHead, Status, useConfirm, useToast } from '../components/ui';

function fmtSize(n?: number): string {
  if (n === undefined || n === null) return '-';
  if (n >= 1048576) return (n / 1048576).toFixed(1) + ' MiB';
  if (n >= 1024) return (n / 1024).toFixed(1) + ' KiB';
  return n + ' B';
}

export function Packages() {
  const toast = useToast();
  const confirm = useConfirm();
  const [rows, setRows] = useState<PackageRow[]>([]);
  const [kind, setKind] = useState<'plugin' | 'skill'>('plugin');
  const [managed, setManaged] = useState(true);
  const [uploading, setUploading] = useState(false);
  const fileRef = useRef<HTMLInputElement>(null);

  const load = useCallback(async () => {
    try {
      const data = await api<{ packages: PackageRow[] }>('/admin/api/packages');
      setRows(data.packages);
    } catch (err) {
      toast('扩展加载失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    }
  }, [toast]);

  useEffect(() => { void load(); }, [load]);

  const upload = async () => {
    const file = fileRef.current?.files?.[0];
    if (!file) { toast('请选择 .tgz 扩展包', 'bad'); return; }
    setUploading(true);
    try {
      const res = await uploadPackage(kind, managed, file);
      toast(`已上传 ${res.package.name}@${res.package.version}`);
      if (fileRef.current) fileRef.current.value = '';
      void load();
    } catch (err) {
      toast('上传失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    } finally {
      setUploading(false);
    }
  };

  const toggleManaged = async (p: PackageRow, next: boolean) => {
    try {
      await api('/admin/api/packages/managed', { body: { kind: p.kind, name: p.name, managed: next } });
      toast(next ? `已设为受管：${p.name}` : `已取消受管：${p.name}`);
      void load();
    } catch (err) {
      toast('操作失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    }
  };

  const remove = async (p: PackageRow) => {
    const ok = await confirm({ title: '删除扩展', danger: true, message: `确认删除 ${p.kind} ${p.name}@${p.version}？受管扩展删除后，客户端下次同步将卸载它。`, confirmText: '删除' });
    if (!ok) return;
    try {
      await api('/admin/api/packages/remove', { body: { kind: p.kind, name: p.name } });
      toast('已删除 ' + p.name);
      void load();
    } catch (err) {
      toast('删除失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    }
  };

  return (
    <>
      <PageHead title="扩展仓库" desc="插件与技能在线分发 · 受管扩展由服务端自动安装并锁定" />

      <Card title="上传扩展包" icon={<IconPlus size={16} />} desc="上传 .tgz 包（插件含 package.json，技能含 SKILL.md）。勾选「受管」后客户端将自动安装且不可自行卸载。" className="section-gap">
        <div className="form-grid">
          <Field label="类型">
            <select className="select" value={kind} onChange={(e) => setKind(e.target.value as 'plugin' | 'skill')}>
              <option value="plugin">插件 plugin</option>
              <option value="skill">技能 skill</option>
            </select>
          </Field>
          <Field label="扩展包文件（.tgz）">
            <input ref={fileRef} className="input" type="file" accept=".tgz,.gz,application/gzip" />
          </Field>
        </div>
        <label className="check" style={{ marginBottom: 14 }}>
          <input type="checkbox" checked={managed} onChange={(e) => setManaged(e.target.checked)} />
          <span>设为受管（自动安装 + 锁定，客户端不可自定义/卸载）</span>
        </label>
        <div>
          <Button variant="primary" disabled={uploading} icon={<IconPlus size={15} />} onClick={() => void upload()}>
            {uploading ? '上传中…' : '上传扩展'}
          </Button>
        </div>
      </Card>

      <div className="toolbar">
        <span className="muted">共 {rows.length} 个扩展</span>
        <span className="sep" />
        <Button icon={<IconRefresh size={15} />} onClick={() => void load()}>刷新</Button>
      </div>

      <div className="table-wrap">
        <table>
          <thead><tr>
            <th>类型</th><th>名称</th><th>描述</th><th>版本</th><th>策略</th>
            <th>大小</th><th>上传时间</th><th>操作</th>
          </tr></thead>
          <tbody>
            {rows.length === 0 ? (
              <tr><td colSpan={8}><Empty text="暂无扩展，用上方表单上传" icon={<IconPackage size={34} />} /></td></tr>
            ) : rows.map((p) => (
              <tr key={`${p.kind}:${p.name}`}>
                <td><Status value={p.kind === 'plugin' ? '插件' : '技能'} kind="info" /></td>
                <td className="mono">{p.name}</td>
                <td className="sub" style={{ maxWidth: 240 }}>{p.description || '-'}</td>
                <td className="mono">{p.version}</td>
                <td><Status value={p.managed ? '受管' : '自由'} kind={p.managed ? 'accent' : 'plain'} /></td>
                <td className="mono">{fmtSize(p.size)}</td>
                <td className="mono">{p.uploaded_at || '-'}</td>
                <td>
                  <div className="actions">
                    <Button size="sm" onClick={() => void toggleManaged(p, !p.managed)}>{p.managed ? '取消受管' : '设为受管'}</Button>
                    <Button size="sm" variant="danger" icon={<IconTrash size={13} />} onClick={() => void remove(p)}>删除</Button>
                  </div>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </>
  );
}