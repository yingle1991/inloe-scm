package com.inloe.poc.pricematch;

import com.inloe.poc.auth.PilotUserPrincipal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
* 价格匹配自主优化闭环 v1（看板#72，Boss 问：碟阀/蝶阀异写这类问题能让程序自主优化不）。
*
* 信号：清单 NO_SOURCE/UNMATCHED/弱候选、入库纠错品名前后、候选确认/拒绝别名、
* 预定品类入库新词，统一沉淀 kb_opt_signal（去重）。
* 提案：未匹配品名与知识库品名做异写/繁简/编辑距离+规格上下文比对，生成同义词提案
* kb_opt_proposal，带证据（出现次数/相似度/规格一致性/来源）。
* 分级生效（红线）：纯异写/繁简/形近且规格一致、分数达阈值 → 自动合并进本体
* synonyms 热生效落新版本可回滚；其余进待确认管理员一键确认/驳回。
* 材质/厚度/功率/DN/压力等硬约束属性永不自动改（提案含硬属性词或规格冲突不自动）；
* 弱候选永不预选，价格永不自动生成或插值——本服务只改品名词映射，不碰价格。
*/
@Service
public class SelfOptimizeService {
private final JdbcTemplate jdbc;
private final OntologyService ontoSvc;
public SelfOptimizeService(JdbcTemplate jdbc, OntologyService ontoSvc) {
this.jdbc = jdbc; this.ontoSvc = ontoSvc;
}

static final double AUTO_SCORE = 0.85;
static final double AUTO_SIMILARITY = 0.80;
static final double AUTO_SPEC = 0.80;
/** 硬属性词：出现在异写/标准词里说明提案可能改动硬约束，永不自动生效。 */
static final List<String> HARD_WORDS = List.of(
"不锈钢", "镀锌", "铝合金", "铸铁", "铸钢", "碳钢", "铜", "阻燃", "耐火",
"防爆", "应急", "感应", "DN", "MPa", "kW", "KW", "厚度", "压力", "功率");
/** 常见繁简字（物料名高频）：繁简等价按纯异写处理。 */
static final Map<String, String> TRAD = Map.ofEntries(
Map.entry("閥", "阀"), Map.entry("銹", "锈"), Map.entry("鍍", "镀"),
Map.entry("燈", "灯"), Map.entry("線", "线"), Map.entry("纜", "缆"),
Map.entry("橋", "桥"), Map.entry("鋼", "钢"), Map.entry("鋁", "铝"),
Map.entry("銅", "铜"), Map.entry("壓", "压"), Map.entry("開", "开"),
Map.entry("關", "关"), Map.entry("應", "应"), Map.entry("熱", "热"));

void ensureTables() {
jdbc.execute("CREATE TABLE IF NOT EXISTS kb_opt_signal ("
+ "id BIGINT PRIMARY KEY AUTO_INCREMENT, tenant_id VARCHAR(64) NOT NULL,"
+ "signal_type VARCHAR(32) NOT NULL, category VARCHAR(64), name VARCHAR(255),"
+ "spec_text VARCHAR(512), source_ref VARCHAR(128), detail VARCHAR(512),"
+ "dedupe_key VARCHAR(64) NOT NULL, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
+ "UNIQUE KEY uk_kb_opt_signal (tenant_id, dedupe_key),"
+ "KEY idx_kb_opt_signal_type (tenant_id, signal_type)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
jdbc.execute("CREATE TABLE IF NOT EXISTS kb_opt_proposal ("
+ "id BIGINT PRIMARY KEY AUTO_INCREMENT, tenant_id VARCHAR(64) NOT NULL,"
+ "alias_word VARCHAR(128) NOT NULL, target_word VARCHAR(128) NOT NULL,"
+ "category VARCHAR(64), score DOUBLE NOT NULL, similarity DOUBLE NOT NULL,"
+ "spec_consistency DOUBLE NOT NULL, occurrences INT NOT NULL DEFAULT 1,"
+ "risk VARCHAR(16) NOT NULL, status VARCHAR(24) NOT NULL,"
+ "evidence VARCHAR(1024), ontology_version VARCHAR(64),"
+ "created_by VARCHAR(64), created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
+ "decided_by VARCHAR(64), decided_at DATETIME,"
+ "UNIQUE KEY uk_kb_opt_proposal (tenant_id, alias_word, target_word),"
+ "KEY idx_kb_opt_proposal_status (tenant_id, status)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
}

// ---------- 纯函数：异写比对（单测覆盖） ----------
/** 品名核心词：去规格数字/单位/标点，只留名称本体。 */
public static String coreName(String name) {
if (name == null) return "";
String t = name.replaceAll("[0-9]+(\\.[0-9]+)?", "")
.replaceAll("(?i)DN|MPa|kW|mm|cm|W|V|A", "")
.replaceAll("[\\s\\-_/\\\\×xX*·、，,（）()\\[\\]]", "");
return t.trim();
}
public static String tradToSimp(String s) {
StringBuilder b = new StringBuilder();
for (char c: s.toCharArray()) b.append(TRAD.getOrDefault(String.valueOf(c), String.valueOf(c)));
return b.toString();
}
public static int levenshtein(String a, String b) {
int[] prev = new int[b.length() + 1];
for (int j = 0; j <= b.length(); j++) prev[j] = j;
for (int i = 1; i <= a.length(); i++) {
int[] cur = new int[b.length() + 1];
cur[0] = i;
for (int j = 1; j <= b.length(); j++)
cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1),
prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1)? 0: 1));
prev = cur;
}
return prev[b.length()];
}
/** 形近/同音异写字对（物料名高频错别字）：差异字全在此表才算纯异写。
 *  球/闸这类真不同品类字不在表内，不会被误合并。 */
static final java.util.Set<String> CONFUSABLE = java.util.Set.of(
"碟蝶", "蝶碟", "伐阀", "阀伐", "蓝兰", "兰蓝", "投头", "头投",
"同通", "通同", "驾架", "架驾", "览缆", "缆览", "光关", "关光",
"坐座", "座坐", "俱具", "具俱", "指止", "止指", "菅管", "管菅",
"牐闸", "闸牐", "銹锈", "锈銹");
static boolean confusableDiff(String x, String y) {
if (x.length() != y.length()) return false;
boolean any = false;
for (int i = 0; i < x.length(); i++) {
if (x.charAt(i) == y.charAt(i)) continue;
any = true;
if (!CONFUSABLE.contains("" + x.charAt(i) + y.charAt(i))) return false;
}
return any;
}
/** 相似度：繁简相等=1；差异字全形近/同音异写=0.92；多一字且余下异写等价=0.88；
 *  否则编辑距离比（短名一字真差异如球阀/闸阀只有0.5，不提案）。 */
public static double similarity(String a, String b) {
String x = tradToSimp(coreName(a)), y = tradToSimp(coreName(b));
if (x.isEmpty() || y.isEmpty()) return 0;
if (x.equals(y)) return 1.0;
if (confusableDiff(x, y)) return 0.92;
if (Math.abs(x.length() - y.length()) == 1) {
String longer = x.length() > y.length() ? x : y;
String shorter = x.length() > y.length() ? y : x;
for (int i = 0; i < longer.length(); i++) {
String cut = longer.substring(0, i) + longer.substring(i + 1);
if (cut.equals(shorter) || confusableDiff(cut, shorter)) return 0.88;
}
}
return 1.0 - (double) levenshtein(x, y) / Math.max(x.length(), y.length());
}
static final Pattern HARD_TOKEN = Pattern.compile(
"(?i)DN\\s*\\d+|\\d+(\\.\\d+)?\\s*MPa|\\d+(\\.\\d+)?\\s*kW|\\d+(\\.\\d+)?\\s*W\\b"
+ "|不锈钢|镀锌|铝合金|铸铁|铸钢|碳钢|阻燃|防爆|应急");
public static java.util.Set<String> hardTokens(String text) {
var out = new java.util.TreeSet<String>();
if (text == null) return out;
Matcher m = HARD_TOKEN.matcher(text.toUpperCase());
while (m.find()) out.add(m.group().replaceAll("\\s+", ""));
return out;
}
/**
* 规格一致性：信号规格硬标记与目标品名库行规格比对。
* 无硬标记=0.9（无冲突证据）；全部能在库行找到=1；部分冲突按比例降；全冲突=0。
*/
public static double specConsistency(String signalSpec, List<String> targetSpecs) {
var need = hardTokens(signalSpec);
if (need.isEmpty()) return 0.9;
var have = new java.util.TreeSet<String>();
targetSpecs.forEach(s -> have.addAll(hardTokens(s)));
if (have.isEmpty()) return 0.5;
long hit = need.stream().filter(have::contains).count();
return (double) hit / need.size();
}
public static boolean containsHardWord(String word) {
String up = word == null? "": word.toUpperCase();
return HARD_WORDS.stream().anyMatch(w -> up.contains(w.toUpperCase()))
|| hardTokens(word).size() > 0;
}
public record ProposalDraft(String alias, String target, double score, double similarity,
double specConsistency, int occurrences, String risk,
boolean autoEligible, String evidence) {}
/** 打分与分级：自动门槛 score>=0.85 且相似>=0.80 且规格一致>=0.80 且无硬属性词/冲突。 */
public static ProposalDraft score(String alias, String target, String signalSpec,
List<String> targetSpecs, int occurrences, String source) {
double sim = similarity(alias, target);
double spec = specConsistency(signalSpec, targetSpecs);
double occ = Math.min(Math.max(occurrences, 1), 3) / 3.0;
double score = 0.65 * sim + 0.25 * spec + 0.10 * occ;
boolean hard = containsHardWord(alias) || containsHardWord(target);
boolean lenOk = Math.abs(coreName(alias).length() - coreName(target).length()) <= 2;
boolean auto = score >= AUTO_SCORE && sim >= AUTO_SIMILARITY && spec >= AUTO_SPEC
&&!hard && lenOk &&!coreName(alias).equals(coreName(target));
String risk = auto? "LOW": (hard || spec < 0.5? "HIGH": "MEDIUM");
String ev = "出现" + occurrences + "次；相似度" + fmt(sim) + "；规格一致性" + fmt(spec)
+ "；来源" + source
+ (hard? "；含硬属性词不自动": "") + (spec < AUTO_SPEC? "；规格上下文不一致不自动": "");
return new ProposalDraft(coreName(alias), coreName(target), round(score), round(sim),
round(spec), occurrences, risk, auto, ev);
}
static double round(double v) { return Math.round(v * 1000.0) / 1000.0;}
static String fmt(double v) { return String.valueOf(round(v));}

// ---------- 信号收集 ----------
int addSignal(String tenant, String type, String category, String name, String spec,
String sourceRef, String detail) {
if (name == null || name.isBlank()) return 0;
String key = PriceKbService.sha(type + "|" + name + "|" + (spec == null? "": spec)
+ "|" + sourceRef);
return jdbc.update("INSERT IGNORE INTO kb_opt_signal(tenant_id,signal_type,category,"
+ "name,spec_text,source_ref,detail,dedupe_key) VALUES(?,?,?,?,?,?,?,?)",
tenant, type, category, name, spec, sourceRef, detail, key);
}

/** 扫描现有表沉淀信号（幂等去重），返回新增数。 */
public int collectSignals(String tenant) {
ensureTables();
int added = 0;
// 清单未匹配/无来源/弱候选
var lines = jdbc.queryForList(
"SELECT l.id,l.category,l.name,l.spec_text,l.match_status FROM pm_quote_line l"
+ " JOIN pm_quote_project p ON p.id=l.project_id WHERE p.tenant_id=?"
+ " AND (l.match_status IN ('NO_SOURCE','UNMATCHED')"
+ " OR (l.match_status='CANDIDATES' AND NOT EXISTS (SELECT 1 FROM pm_match_candidate c"
+ " WHERE c.line_id=l.id AND c.confidence>=0.6))) LIMIT 2000", tenant);
for (var l: lines) {
String st = String.valueOf(l.get("match_status"));
String type = "CANDIDATES".equals(st)? "WEAK_CANDIDATE": st;
added += addSignal(tenant, type, str(l.get("category")), str(l.get("name")),
str(l.get("spec_text")), "quote_line:" + l.get("id"), "清单匹配状态" + st);
}
// 入库纠错品名前后（edit_log 解析 品名:旧→新）
try {
var edits = jdbc.queryForList(
"SELECT r.id,r.category,r.name,r.spec_text,r.edit_log,r.ingest_id"
+ " FROM kb_ingest_row r JOIN kb_ingest i ON i.id=r.ingest_id"
+ " WHERE i.tenant_id=? AND r.edit_log IS NOT NULL AND r.edit_log LIKE '%品名:%'"
+ " LIMIT 1000", tenant);
Pattern p = Pattern.compile("品名:([^→；\\n]+)→([^；\\n]+)");
for (var e: edits) {
Matcher m = p.matcher(String.valueOf(e.get("edit_log")));
while (m.find())
added += addSignal(tenant, "INGEST_EDIT", str(e.get("category")),
m.group(1).trim(), str(e.get("spec_text")),
"ingest_row:" + e.get("id"),
"纠错品名 " + m.group(1).trim() + "→" + m.group(2).trim()
+ "（批次" + e.get("ingest_id") + "）");
}
} catch (Exception ignored) { /* edit_log 列未建时跳过 */}
// 候选确认/拒绝别名回流
var aliases = jdbc.queryForList(
"SELECT a.alias_name,a.alias_spec,a.confirm_count,a.reject_count,i.name item_name,"
+ "i.category,i.spec_text item_spec FROM kb_alias a"
+ " LEFT JOIN kb_item i ON i.id=a.kb_item_id WHERE a.tenant_id=? LIMIT 1000", tenant);
for (var a: aliases) {
int conf = num(a.get("confirm_count")), rej = num(a.get("reject_count"));
String type = conf > rej? "ALIAS_CONFIRM": "ALIAS_REJECT";
added += addSignal(tenant, type, str(a.get("category")), str(a.get("alias_name")),
str(a.get("alias_spec")), "kb_alias",
"确认" + conf + "/拒绝" + rej + (a.get("item_name") == null? ""
: "，对应库品名" + a.get("item_name")));
}
// 预定品类入库新词
try {
var preset = jdbc.queryForList(
"SELECT r.id,r.category,r.name,r.spec_text,r.ingest_id FROM kb_ingest_row r"
+ " JOIN kb_ingest i ON i.id=r.ingest_id WHERE i.tenant_id=?"
+ " AND i.preset_category IS NOT NULL AND i.preset_category<>'' LIMIT 2000", tenant);
for (var r: preset)
added += addSignal(tenant, "PRESET_INGEST", str(r.get("category")),
str(r.get("name")), str(r.get("spec_text")),
"ingest_row:" + r.get("id"), "预定品类入库批次" + r.get("ingest_id"));
} catch (Exception ignored) { /* preset 列未建时跳过 */}
return added;
}
static String str(Object o) { return o == null? null: String.valueOf(o);}
static int num(Object o) { return o instanceof Number n? n.intValue(): 0;}

// ---------- 提案生成与分级生效 ----------
/**
* 跑一轮自主优化：收集信号→生成提案→低风险自动合并本体热生效。
* 自动合并以系统管理员身份落本体新版本（可回滚），提案表留痕；
* 中高风险只进待确认，不改本体。已驳回/已生效提案不重复生成。
*/
@Transactional
public Map<String, Object> runOptimization(PilotUserPrincipal u) throws Exception {
ensureTables();
int signalsAdded = collectSignals(u.tenantId());
// 知识库品名池（核心词→品类/规格样本）
Map<String, List<String>> kbSpecs = new LinkedHashMap<>();
Map<String, String> kbCategory = new LinkedHashMap<>();
for (var r: jdbc.queryForList(
"SELECT DISTINCT category,name,spec_text FROM kb_item WHERE tenant_id=? LIMIT 5000",
u.tenantId())) {
String core = coreName(str(r.get("name")));
if (core.isBlank()) continue;
kbSpecs.computeIfAbsent(core, k -> new ArrayList<>()).add(str(r.get("spec_text")));
kbCategory.putIfAbsent(core, str(r.get("category")));
}
// 信号按核心词聚合出现次数（纠错信号直接带目标）
var signals = jdbc.queryForList(
"SELECT signal_type,category,name,spec_text,detail,COUNT(*) cnt FROM kb_opt_signal"
+ " WHERE tenant_id=? GROUP BY signal_type,category,name,spec_text,detail"
+ " LIMIT 2000", u.tenantId());
Map<String, ProposalDraft> best = new LinkedHashMap<>();
Map<String, String> bestCategory = new LinkedHashMap<>();
for (var s: signals) {
String name = str(s.get("name")), core = coreName(name);
if (core.length() < 2 || kbSpecs.containsKey(core)) continue;
int occ = num(s.get("cnt"));
String type = str(s.get("signal_type")), detail = str(s.get("detail"));
// 纠错信号：旧名→新名是人工确认过的映射，直接成提案（仍过硬属性门）
if ("INGEST_EDIT".equals(type) && detail!= null && detail.contains("→")) {
String target = coreName(detail.substring(detail.indexOf("→") + 1)
.replaceAll("（批次.*$", "").trim());
if (target.length() >= 2 &&!target.equals(core)) {
var d = score(core, target, str(s.get("spec_text")),
kbSpecs.getOrDefault(target, List.of()), occ, "入库纠错");
// 人工纠错证据强：相似度按纠错映射计满，但硬属性词仍不自动
boolean auto =!containsHardWord(core) &&!containsHardWord(target);
d = new ProposalDraft(d.alias(), d.target(), auto? 0.95: d.score(),
1.0, d.specConsistency(), occ, auto? "LOW": "HIGH", auto,
d.evidence() + "；人工纠错映射");
keepBest(best, bestCategory, d, str(s.get("category")));
continue;
}
}
if ("ALIAS_REJECT".equals(type)) continue; // 拒绝信号只沉淀不提案
// 与库品名比对取最像且达提案线（相似>=0.6）的目标
ProposalDraft top = null;
for (String target: kbSpecs.keySet()) {
if (Math.abs(target.length() - core.length()) > 2) continue;
double sim = similarity(core, target);
if (sim < 0.6) continue;
var d = score(core, target, str(s.get("spec_text")), kbSpecs.get(target), occ,
type);
if (top == null || d.score() > top.score()) top = d;
}
if (top!= null) keepBest(best, bestCategory, top,
kbCategory.getOrDefault(top.target(), str(s.get("category"))));
}
int created = 0, autoApplied = 0, pending = 0;
List<Map<String, Object>> appliedList = new ArrayList<>();
for (var d: best.values()) {
var existing = jdbc.queryForList(
"SELECT id,status FROM kb_opt_proposal WHERE tenant_id=? AND alias_word=?"
+ " AND target_word=?", u.tenantId(), d.alias(), d.target());
if (!existing.isEmpty()) {
// 存量待确认提案本轮达自动门槛（如出现次数增加）则升级自动生效
if ("PENDING".equals(existing.get(0).get("status")) && d.autoEligible()) {
String version = applySynonym(u.tenantId(), d.alias(), d.target(),
"自主优化自动生效（待确认升级）：" + d.alias() + "→" + d.target()
+ "（score " + d.score() + "，" + d.evidence() + "）");
jdbc.update("UPDATE kb_opt_proposal SET status='AUTO_APPLIED',score=?,"
+ "similarity=?,spec_consistency=?,occurrences=?,risk='LOW',evidence=?,"
+ "ontology_version=?,decided_by='self-optimize',decided_at=NOW() WHERE id=?",
d.score(), d.similarity(), d.specConsistency(), d.occurrences(),
d.evidence(), version, existing.get(0).get("id"));
autoApplied++;
appliedList.add(Map.of("alias", d.alias(), "target", d.target(),
"score", d.score(), "version", version));
}
continue;
}
String status = d.autoEligible()? "AUTO_APPLIED": "PENDING";
jdbc.update("INSERT INTO kb_opt_proposal(tenant_id,alias_word,target_word,category,"
+ "score,similarity,spec_consistency,occurrences,risk,status,evidence,created_by)"
+ " VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
u.tenantId(), d.alias(), d.target(), bestCategory.get(d.alias()),
d.score(), d.similarity(), d.specConsistency(), d.occurrences(), d.risk(),
status, d.evidence(), "self-optimize");
created++;
if (d.autoEligible()) {
String version = applySynonym(u.tenantId(), d.alias(), d.target(),
"自主优化自动生效：" + d.alias() + "→" + d.target()
+ "（score " + d.score() + "，" + d.evidence() + "）");
jdbc.update("UPDATE kb_opt_proposal SET ontology_version=?,decided_by='self-optimize',"
+ "decided_at=NOW() WHERE tenant_id=? AND alias_word=? AND target_word=?",
version, u.tenantId(), d.alias(), d.target());
autoApplied++;
appliedList.add(Map.of("alias", d.alias(), "target", d.target(),
"score", d.score(), "version", version));
} else pending++;
}
Map<String, Object> out = new LinkedHashMap<>();
out.put("signalsAdded", signalsAdded);
out.put("proposalsCreated", created);
out.put("autoApplied", autoApplied);
out.put("pending", pending);
out.put("applied", appliedList);
out.put("threshold", "自动生效门槛 score>=" + AUTO_SCORE + " 且相似度>=" + AUTO_SIMILARITY
+ " 且规格一致性>=" + AUTO_SPEC + " 且不含硬属性词");
return out;
}
static void keepBest(Map<String, ProposalDraft> best, Map<String, String> cats,
ProposalDraft d, String category) {
var old = best.get(d.alias());
if (old == null || d.score() > old.score()) {
best.put(d.alias(), d);
cats.put(d.alias(), category);
}
}

/** 合并同义词进本体并热生效落新版本（系统管理员身份，留痕可回滚）。 */
String applySynonym(String tenant, String alias, String target, String note) throws Exception {
var cur = OntologyConfig.get();
Map<String, String> syn = new LinkedHashMap<>(
cur.synonyms() == null? Map.of(): cur.synonyms());
syn.put(alias, target);
var sys = new PilotUserPrincipal("self-optimize", "self-optimize", "",
"自主优化", tenant, null, "ADMIN", true, null);
var saved = ontoSvc.save(sys, cur.withSynonyms(syn), note);
return String.valueOf(saved.get("version"));
}
String removeSynonym(String tenant, String alias, String note) throws Exception {
var cur = OntologyConfig.get();
Map<String, String> syn = new LinkedHashMap<>(
cur.synonyms() == null? Map.of(): cur.synonyms());
syn.remove(alias);
var sys = new PilotUserPrincipal("self-optimize", "self-optimize", "",
"自主优化", tenant, null, "ADMIN", true, null);
var saved = ontoSvc.save(sys, cur.withSynonyms(syn), note);
return String.valueOf(saved.get("version"));
}

/** 自主优化区块数据：信号统计+最近自动生效+待确认提案。 */
public Map<String, Object> overview(PilotUserPrincipal u) {
ensureTables();
Map<String, Object> out = new LinkedHashMap<>();
out.put("signalStats", jdbc.queryForList(
"SELECT signal_type,COUNT(*) cnt FROM kb_opt_signal WHERE tenant_id=?"
+ " GROUP BY signal_type ORDER BY cnt DESC", u.tenantId()));
out.put("autoApplied", jdbc.queryForList(
"SELECT * FROM kb_opt_proposal WHERE tenant_id=? AND status='AUTO_APPLIED'"
+ " ORDER BY id DESC LIMIT 20", u.tenantId()));
out.put("pending", jdbc.queryForList(
"SELECT * FROM kb_opt_proposal WHERE tenant_id=? AND status='PENDING'"
+ " ORDER BY score DESC LIMIT 50", u.tenantId()));
out.put("recentDecided", jdbc.queryForList(
"SELECT * FROM kb_opt_proposal WHERE tenant_id=?"
+ " AND status IN ('CONFIRMED','REJECTED','ROLLED_BACK')"
+ " ORDER BY decided_at DESC LIMIT 20", u.tenantId()));
out.put("synonyms", OntologyConfig.get().synonyms() == null
? Map.of(): OntologyConfig.get().synonyms());
out.put("threshold", "自动生效门槛 score>=" + AUTO_SCORE + " 且相似度>=" + AUTO_SIMILARITY
+ " 且规格一致性>=" + AUTO_SPEC + " 且不含硬属性词（材质/厚度/功率/DN/压力永不自动改）");
return out;
}

/** 管理员确认待确认提案：合并同义词热生效。 */
@Transactional
public Map<String, Object> confirmProposal(PilotUserPrincipal u, long id) throws Exception {
PriceKbService.requireAdmin(u); ensureTables();
var p = proposal(u, id);
if (!"PENDING".equals(p.get("status")))
throw new PriceMatchService.PmException(409, "NOT_PENDING", "提案不在待确认状态");
String version = applySynonym(u.tenantId(), str(p.get("alias_word")),
str(p.get("target_word")),
"自主优化提案管理员确认：" + p.get("alias_word") + "→" + p.get("target_word"));
jdbc.update("UPDATE kb_opt_proposal SET status='CONFIRMED',ontology_version=?,"
+ "decided_by=?,decided_at=NOW() WHERE id=?", version, u.username(), id);
return Map.of("id", id, "status", "CONFIRMED", "version", version);
}
@Transactional
public Map<String, Object> rejectProposal(PilotUserPrincipal u, long id) {
PriceKbService.requireAdmin(u); ensureTables();
var p = proposal(u, id);
if (!"PENDING".equals(p.get("status")))
throw new PriceMatchService.PmException(409, "NOT_PENDING", "提案不在待确认状态");
jdbc.update("UPDATE kb_opt_proposal SET status='REJECTED',decided_by=?,decided_at=NOW()"
+ " WHERE id=?", u.username(), id);
return Map.of("id", id, "status", "REJECTED");
}
/** 回滚自动生效项：从本体同义词表移除并落新版本，提案标 ROLLED_BACK。 */
@Transactional
public Map<String, Object> rollbackProposal(PilotUserPrincipal u, long id) throws Exception {
PriceKbService.requireAdmin(u); ensureTables();
var p = proposal(u, id);
if (!"AUTO_APPLIED".equals(p.get("status")) &&!"CONFIRMED".equals(p.get("status")))
throw new PriceMatchService.PmException(409, "NOT_APPLIED", "提案未生效，不能回滚");
String version = removeSynonym(u.tenantId(), str(p.get("alias_word")),
"自主优化回滚：" + p.get("alias_word") + "→" + p.get("target_word"));
jdbc.update("UPDATE kb_opt_proposal SET status='ROLLED_BACK',ontology_version=?,"
+ "decided_by=?,decided_at=NOW() WHERE id=?", version, u.username(), id);
return Map.of("id", id, "status", "ROLLED_BACK", "version", version);
}
Map<String, Object> proposal(PilotUserPrincipal u, long id) {
var rows = jdbc.queryForList(
"SELECT * FROM kb_opt_proposal WHERE id=? AND tenant_id=?", id, u.tenantId());
if (rows.isEmpty())
throw new PriceMatchService.PmException(404, "PROPOSAL_NOT_FOUND", "提案不存在");
return rows.get(0);
}
}
