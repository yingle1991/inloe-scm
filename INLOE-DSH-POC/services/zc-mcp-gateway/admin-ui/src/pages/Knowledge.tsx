import { IconDatabase, IconKnowledge, IconLock, IconSearch, IconShield, IconSpark } from '../components/icons';
import { PageHead, Status } from '../components/ui';

export function Knowledge() {
  return (
    <>
      <PageHead title="知识库" desc="企业知识沉淀与检索 · 按应用场景授权">
        <Status value="规划中" kind="warn" />
      </PageHead>

      <div className="card">
        <div className="placeholder-hero">
          <div className="big-ico"><IconKnowledge size={38} /></div>
          <h2>知识库模块正在规划中</h2>
          <p>
            知识库将作为 Inloe 管理平台的核心能力之一，与「用户记忆」共同构成平台的记忆与知识层。
            它面向各应用场景提供统一的知识沉淀、检索与权限管控，后端能力将在后续版本落地。
          </p>
          <div className="feature-grid">
            <div className="feature">
              <h4><IconDatabase size={16} />多源知识接入</h4>
              <p>支持文档、结构化数据与外部知识源导入，统一编目与版本管理。</p>
            </div>
            <div className="feature">
              <h4><IconSearch size={16} />语义检索</h4>
              <p>面向 Agent 与用户的语义召回，按相关度返回可追溯的知识片段。</p>
            </div>
            <div className="feature">
              <h4><IconShield size={16} />场景级权限</h4>
              <p>按应用场景与角色管控知识可见范围，与平台权限映射联动。</p>
            </div>
            <div className="feature">
              <h4><IconLock size={16} />受管分发</h4>
              <p>受管知识集由服务端统一下发并锁定，客户端只读使用。</p>
            </div>
            <div className="feature">
              <h4><IconSpark size={16} />记忆协同</h4>
              <p>与用户记忆打通，沉淀对话中的可复用知识，反哺检索质量。</p>
            </div>
            <div className="feature">
              <h4><IconKnowledge size={16} />审计可追溯</h4>
              <p>知识访问与引用纳入审计链路，满足合规与追溯要求。</p>
            </div>
          </div>
        </div>
      </div>
    </>
  );
}