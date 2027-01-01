# 字段抽取 spike 报告（W1③，2026-12-29）

> 目标：验证保证金 / 等标期 / 评分结构三类字段用规则路正则从文件文本结构化抽取的可行性（dev-plan §3.2、§7 W1）。
> 实现：`api/src/main/java/com/inloe/poc/issuer/facts/`（DocumentFacts / FactValue / DocumentFactExtractor，纯 Java 无框架依赖）。
> 测试：`api/src/test/java/com/inloe/poc/issuer/IssuerFactsSpikeTest.java`（main harness，javac+java 直接跑，断言失败退出码非 0）。
> 样本为构造文本，非真实采购文件；真实文件回测在 P1-4。

## 样本设计

| 样本 | 场景 | 保证金 | 等标期 | 评分 |
|---|---|---|---|---|
| A | 合规 | 1.5% / 60万（预算4000万） | 2026-01-05 → 01-30 = 25日 | 总分100，30+50+20 |
| B | 违规 | 3% / 120万（限价3000万） | 2026年3月2日 → 3月17日 = 15日 | 总分110，40+50+20 |
| C | 边界+中文表述 | 百分之二 / 80万元（恰达上限，估算价5000万） | 文件获取2026/5/6 → 截止5/26 = 20日，另声明「等标期不少于二十日」 | 百分制（无显式总分），40+40+20 |

覆盖的表述形态：金额万元归一、比例 % 与「百分之X」中文、日期三种格式（yyyy-MM-dd / yyyy年M月d日 / yyyy/M/d）、
中文天数、百分制推断总分、评分大项分值。

## 实测输出（2026-12-29 本地 javac 17 编译运行，断言全过）

```
== 样本A（合规） ==
  bid_deadline             2026-01-30     conf=0.90 [rule] 投标文件递交截止时间为2026-01-30
  budget_amount            40000000       conf=0.90 [rule] 项目预算金额为4000万元
  guarantee_amount         600000         conf=0.90 [rule] 投标保证金为项目预算的1.5%，金额为60万元
  guarantee_ratio          0.015          conf=0.90 [rule] 投标保证金为项目预算的1.5%
  publish_date             2026-01-05     conf=0.90 [rule] 公告发布日期：2026-01-05
  score_item:价格分           30             conf=0.90 [rule] 价格分30分
  score_item:商务分           20             conf=0.90 [rule] 商务分20分
  score_item:技术分           50             conf=0.90 [rule] 技术分50分
  score_total              100            conf=0.90 [rule] 总分100分
  等标期(日期差) = 25 日
  评分大项合计 = 100 {价格分=30, 技术分=50, 商务分=20}

== 样本B（违规） ==
  bid_deadline             2026-03-17     conf=0.90 [rule] 投标截止时间为2026年3月17日
  budget_amount            30000000       conf=0.90 [rule] 最高限价3000万元
  guarantee_amount         1200000        conf=0.90 [rule] 投标保证金按最高限价的3%缴纳，金额120万元
  guarantee_ratio          0.03           conf=0.90 [rule] 投标保证金按最高限价的3%
  publish_date             2026-03-02     conf=0.90 [rule] 公告发布时间为2026年3月2日
  score_item:价格分           40             conf=0.90 [rule] 价格分40分
  score_item:商务分           20             conf=0.90 [rule] 商务分20分
  score_item:技术分           50             conf=0.90 [rule] 技术分50分
  score_total              110            conf=0.90 [rule] 总分110分
  等标期(日期差) = 15 日
  评分大项合计 = 110 {价格分=40, 技术分=50, 商务分=20}

== 样本C（边界/中文） ==
  bid_deadline             2026-05-26     conf=0.90 [rule] 投标截止时间：2026/5/26
  budget_amount            50000000       conf=0.90 [rule] 估算价5000万元
  guarantee_amount         800000         conf=0.90 [rule] 投标保证金为估算价的百分之二，金额为80万元
  guarantee_ratio          0.020          conf=0.90 [rule] 投标保证金为估算价的百分之二
  publish_date             2026-05-06     conf=0.90 [rule] 招标文件获取时间为2026/5/6
  score_item:价格分           40             conf=0.90 [rule] 价格分40分
  score_item:商务分           20             conf=0.90 [rule] 商务分20分
  score_item:技术分           40             conf=0.90 [rule] 技术分40分
  score_total              100            conf=0.75 [rule] 百分制（百分制推断总分100）
  stated_bid_days          20.0           conf=0.90 [rule] 等标期不少于二十日
  等标期(日期差) = 20 日
  评分大项合计 = 100 {价格分=40, 技术分=40, 商务分=20}

SPIKE OK: 全部断言通过
```

## 结论

- 三类字段规则路抽取可行：3 份样本全部关键字段抽中且值正确，证据片段可回指原文。
- 置信度分级已落地：显式命中 0.90、百分制推断 0.75、金额÷预算派生比例 0.70（本组样本均有显式比例，未触发派生）。
- 抽不到不猜：空关键字段文本返回空事实集，依赖规则走「未判定」。

## 已知边界（W2 完整实现时处理）

1. 中文大写金额（捌拾万元整）未覆盖；前附表表格单元格定位（block seq/locator）待接 bid_block。
2. 同一字段多处出现取首个命中；多证据聚合与不一致报 cross_field（W2/W3）。
3. 评分只抽大项（价格/技术/商务等），子项层级与「大项含子项防重复计」靠回归样本守，spike 未覆盖子项文本。
4. 日期只取日期部分（时分忽略），等标期按自然日差；工作日/节假日口径待法务确认（dev-plan §3.3）。
5. 保证金「免收/不收取」等否定表述未处理，W2 加语境护栏（同 keyword 执行器口径）。
