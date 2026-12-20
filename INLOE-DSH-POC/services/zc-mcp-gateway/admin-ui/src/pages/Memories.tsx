import { useCallback, useEffect, useState } from 'react';
import { api } from '../api/client';
import type { MemoryRow } from '../api/types';
import { IconEye, IconMemory, IconRefresh, IconTrash } from '../components/icons';
import { Button, Empty, Modal, PageHead, Status, useConfirm, useToast } from '../components/ui';

export function Memories() {
  const toast = useToast();
  const confirm = useConfirm();
  const [rows, setRows] = useState<MemoryRow[]>([]);
  const [viewing, setViewing] = useState<MemoryRow | null>(null);

  const load = useCallback(async () => {
    try {
      const data = await api<{ memories: MemoryRow[] }>('/admin/api/memories');
      setRows(data.memories);
    } catch (err) {
      toast('记忆加载失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    }
  }, [toast]);

  useEffect(() => { void load(); }, [load]);

  const clear = async (m: MemoryRow) => {
    const ok = await confirm({ title: '清空记忆', danger: true, message: `确认清空 ${m.username} 的全部 ${m.count} 条记忆？此操作不可恢复。`, confirmText: '清空' });
    if (!ok) return;
    try {
      await api('/admin/api/memories/clear', { body: { username: m.username } });
      toast('已清空 ' + m.username + ' 的记忆');
      void load();
    } catch (err) {
      toast('清空失败：' + (err instanceof Error ? err.message : String(err)), 'bad');
    }
  };

  const autoCount = (m: MemoryRow) => (m.entries || []).filter((e) => e.source === 'auto').length;

  return (
    <>
      <PageHead title="用户记忆" desc="按用户隔离的长期记忆 · 自动汇总与手动条目 · 服务端存储" />

      <div className="toolbar">
        <span className="muted">共 {rows.length} 个用户记忆</span>
        <span className="sep" />
        <Button icon={<IconRefresh size={15} />} onClick={() => void load()}>刷新</Button>
      </div>

      <div className="table-wrap">
        <table>
          <thead><tr>
            <th>用户</th><th>记忆状态</th><th>条目数</th><th>最近更新</th><th>操作</th>
          </tr></thead>
          <tbody>
            {rows.length === 0 ? (
              <tr><td colSpan={5}><Empty text="暂无用户记忆" icon={<IconMemory size={34} />} /></td></tr>
            ) : rows.map((m) => {
              const auto = autoCount(m);
              return (
                <tr key={m.username}>
                  <td className="mono">{m.username}</td>
                  <td><Status value={m.enabled ? '启用' : '已停用'} kind={m.enabled ? 'ok' : 'plain'} /></td>
                  <td className="mono">{m.count}{auto > 0 && <span className="sub">（自动 {auto}）</span>}</td>
                  <td className="mono">{m.updated_at || '-'}</td>
                  <td>
                    <div className="actions">
                      <Button size="sm" icon={<IconEye size={13} />} onClick={() => setViewing(m)}>查看内容</Button>
                      <Button size="sm" variant="danger" disabled={m.count === 0} icon={<IconTrash size={13} />} onClick={() => void clear(m)}>清空</Button>
                    </div>
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>

      <Modal open={viewing !== null} title={`记忆内容 · ${viewing?.username || ''}`} onClose={() => setViewing(null)} width={680}>
        {viewing && (viewing.entries || []).length === 0 ? (
          <Empty text="该用户暂无记忆条目" />
        ) : (viewing?.entries || []).map((e, i) => (
          <div className="mem-card" key={i}>
            <div className="mem-text">{e.text}</div>
            <div className="mem-meta">
              <Status value={e.source === 'auto' ? '自动汇总' : e.source === 'manual' ? '手动' : (e.source || '未知')} kind={e.source === 'auto' ? 'accent' : 'plain'} />
              {e.created_at && <span>创建 {e.created_at}</span>}
              {e.updated_at && <span>更新 {e.updated_at}</span>}
            </div>
          </div>
        ))}
      </Modal>
    </>
  );
}