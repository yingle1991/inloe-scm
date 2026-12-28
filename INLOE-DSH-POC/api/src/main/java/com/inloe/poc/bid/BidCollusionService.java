package com.inloe.poc.bid;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * 围串标线索扫描：基于已解析投标文本层，做跨投标人的联系信息、人员、文件指纹、
 * 文本重合与相互引用比对，并汇总既有 D 类 AI 结论（如有）。
 * 只输出线索与证据，不自动定性；结论须人工复核。
 */
@Service
public class BidCollusionService {

    private static final int DOC_LIMIT = 300;
    private static final int BLOCK_LIMIT = 6000;
    private static final int TENDER_BLOCK_LIMIT = 1500;
    private static final int FINDING_LIMIT = 5000;
    private static final int BLOCK_TEXT_CAP = 1200;
    private static final int SNIPPET_RADIUS = 18;
    private static final int MIN_OVERLAP_BLOCKS = 3;
    private static final int MIN_OVERLAP_CHARS = 200;
    private static final double MIN_OVERLAP_RATIO = 0.35;
    private static final int MAX_SIGNALS = 40;

    private static final Pattern PHONE = Pattern.compile("(?<!\\d)(1[3-9]\\d{9}|0\\d{2,3}[-－— ]?\\d{7,8})(?!\\d)");
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern PERSON = Pattern.compile(
            "(法定代表人|法人代表|委托代理人|授权代表|被授权人|项目经理|项目负责人|拟派项目负责人)"
                    + "\\s*[：:]\\s*([\\u4e00-\\u9fa5]{2,4})");
    private static final Set<String> PERSON_STOP = Set.of(
            "身份证明", "授权委托", "委托书", "身份证", "居民身份", "签字", "盖章", "姓名",
            "职务", "本项目", "招标文件", "投标文件", "联系方式", "无", "未填写", "法定代表人");

    private static final Map<String, String> LEVEL_LABELS = Map.of(
            "Level-1", "强关联线索",
            "Level-2", "较强关联线索",
            "Level-3", "疑似相似线索",
            "Level-4", "弱提示线索");

    private final BidDocumentRepository documents;
    private final BidBlockStore blocks;
    private final BidFindingStore findings;

    public BidCollusionService(BidDocumentRepository documents, BidBlockStore blocks, BidFindingStore findings) {
        this.documents = documents;
        this.blocks = blocks;
        this.findings = findings;
    }

    public Map<String, Object> scan(String tenantId, String projectId) {
        List<BidDocumentView> allDocs = documents.list(tenantId, projectId, null, null, DOC_LIMIT);
        if (allDocs == null) {
            allDocs = List.of();
        }
        Map<String, List<BidDocumentView>> bySubject = new LinkedHashMap<>();
        Map<String, String> docSubject = new HashMap<>();
        for (BidDocumentView doc : allDocs) {
            if (!bidLike(doc.kind()) || doc.subject() == null || doc.subject().isBlank()) {
                continue;
            }
            String subject = doc.subject().strip();
            bySubject.computeIfAbsent(subject, k -> new ArrayList<>()).add(doc);
            docSubject.put(doc.documentId(), subject);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("bidderCount", bySubject.size());
        out.put("parsedBidders", 0);
        out.put("scannedBlocks", 0);
        out.put("signals", List.of());
        out.put("signalCount", 0);
        out.put("byLevel", levelRows(List.of()));
        out.put("aiFindings", List.of());
        out.put("aiFindingCount", 0);
        out.put("riskLevel", "NONE");
        out.put("riskLabel", "待检查");
        out.put("tone", "info");
        out.put("stateLabel", "待检查");
        out.put("stateMessage", "");
        out.put("summary", "");
        out.put("limitations", LIMITATIONS);
        if (bySubject.isEmpty()) {
            return state(out, "NO_BIDDERS", "尚未登记投标文件",
                    "项目里还没有带投标人全称的投标文件/报价清单，无法执行围串标检查。");
        }
        Set<String> parsedSubjects = new LinkedHashSet<>();
        for (Map.Entry<String, List<BidDocumentView>> e : bySubject.entrySet()) {
            for (BidDocumentView doc : e.getValue()) {
                if ("PARSED".equalsIgnoreCase(doc.parseStatus())) {
                    parsedSubjects.add(e.getKey());
                    break;
                }
            }
        }
        out.put("parsedBidders", parsedSubjects.size());
        if (bySubject.size() < 2 || parsedSubjects.size() < 2) {
            return state(out, "NEED_MORE_BIDDERS", "投标人不足",
                    "围串标检查至少需要 2 家投标人的已解析投标文件（当前登记 " + bySubject.size()
                            + " 家，已解析 " + parsedSubjects.size() + " 家）。");
        }

        Set<String> tenderContacts = tenderContacts(tenantId, projectId);
        Map<String, SubjectData> data = new LinkedHashMap<>();
        for (String subject : parsedSubjects) {
            data.put(subject, new SubjectData(subject));
        }
        List<Map<String, Object>> blockRows = blocks.textsForKinds(tenantId, projectId,
                List.of("bid", "boq"), BLOCK_LIMIT);
        int scannedBlocks = 0;
        if (blockRows != null) {
            for (Map<String, Object> row : blockRows) {
                String docId = str(row.get("document_id") != null ? row.get("document_id") : row.get("documentId"));
                String subject = docSubject.get(docId);
                SubjectData subjectData = subject == null ? null : data.get(subject);
                if (subjectData == null) {
                    continue;
                }
                String text = str(row.get("text"));
                if (text.isBlank()) {
                    continue;
                }
                scannedBlocks++;
                String meta = location(row);
                subjectData.absorb(text, meta, tenderContacts);
            }
        }
        out.put("scannedBlocks", scannedBlocks);

        List<Map<String, Object>> signals = new ArrayList<>();
        signals.addAll(contactSignals(data));
        signals.addAll(personSignals(data));
        signals.addAll(duplicateFileSignals(bySubject, parsedSubjects));
        signals.addAll(mentionSignals(data));
        signals.addAll(overlapSignals(data));
        signals.sort(Comparator.comparingInt((Map<String, Object> s) -> levelRank(str(s.get("level"))))
                .thenComparingInt(s -> severityRank(str(s.get("severity"))))
                .thenComparing(s -> str(s.get("code")))
                .thenComparing(s -> str(s.get("summary"))));
        if (signals.size() > MAX_SIGNALS) {
            signals = new ArrayList<>(signals.subList(0, MAX_SIGNALS));
        }
        List<Map<String, Object>> aiFindings = aiFindings(tenantId, projectId);

        int high = 0;
        int medium = 0;
        for (Map<String, Object> signal : signals) {
            if ("Level-1".equals(str(signal.get("level"))) || "Level-2".equals(str(signal.get("level")))) {
                high++;
            } else if ("Level-3".equals(str(signal.get("level")))) {
                medium++;
            }
        }
        String riskLevel;
        String riskLabel;
        String tone;
        if (high > 0) {
            riskLevel = "HIGH";
            riskLabel = "存在高关注线索";
            tone = "bad";
        } else if (medium > 0) {
            riskLevel = "MEDIUM";
            riskLabel = "存在待复核线索";
            tone = "warn";
        } else if (!signals.isEmpty()) {
            riskLevel = "LOW";
            riskLabel = "存在弱提示线索";
            tone = "warn";
        } else {
            riskLevel = "NONE";
            riskLabel = "未发现明显线索";
            tone = "ok";
        }
        String summary;
        if (signals.isEmpty()) {
            summary = "未发现跨投标人联系信息、人员、文件指纹、文本重合或相互引用层面的明显围串标线索。";
        } else {
            summary = "在 " + parsedSubjects.size() + " 家已解析投标人中识别 " + signals.size()
                    + " 条围串标线索（强关联 " + high + " 条 · 疑似相似 " + medium + " 条），需人工复核。";
        }
        if (!aiFindings.isEmpty()) {
            summary += "另有 " + aiFindings.size() + " 条 D 类 AI 结论待核对。";
        }
        out.put("signals", signals);
        out.put("signalCount", signals.size());
        out.put("byLevel", levelRows(signals));
        out.put("aiFindings", aiFindings);
        out.put("aiFindingCount", aiFindings.size());
        out.put("riskLevel", riskLevel);
        out.put("riskLabel", riskLabel);
        out.put("tone", tone);
        out.put("state", "READY");
        out.put("stateLabel", signals.isEmpty() && aiFindings.isEmpty() ? "未发现明显线索"
                : (signals.isEmpty() ? "发现 AI 围串标结论" : "发现 " + signals.size() + " 条线索"));
        out.put("stateMessage", summary);
        out.put("summary", summary);
        return out;
    }

    private List<Map<String, Object>> contactSignals(Map<String, SubjectData> data) {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, List<String>> phoneOwners = new LinkedHashMap<>();
        Map<String, List<String>> emailOwners = new LinkedHashMap<>();
        for (SubjectData subject : data.values()) {
            subject.phones.keySet().forEach(p -> phoneOwners.computeIfAbsent(p, k -> new ArrayList<>()).add(subject.subject));
            subject.emails.keySet().forEach(e -> emailOwners.computeIfAbsent(e, k -> new ArrayList<>()).add(subject.subject));
        }
        for (Map.Entry<String, List<String>> e : phoneOwners.entrySet()) {
            if (e.getValue().size() >= 2) {
                out.add(contactSignal("D01", "联系电话交叉一致", "Level-1", e.getKey(),
                        maskPhone(e.getKey()), "相同联系电话", e.getValue(), data, true));
            }
        }
        for (Map.Entry<String, List<String>> e : emailOwners.entrySet()) {
            if (e.getValue().size() >= 2) {
                out.add(contactSignal("D01", "联系邮箱交叉一致", "Level-1", e.getKey(),
                        e.getKey(), "相同联系邮箱", e.getValue(), data, false));
            }
        }
        return out;
    }

    private Map<String, Object> contactSignal(String code, String title, String level, String key,
            String display, String label, List<String> subjects, Map<String, SubjectData> data,
            boolean phone) {
        StringBuilder evidence = new StringBuilder();
        for (String subject : subjects) {
            SubjectData sd = data.get(subject);
            String meta = (phone ? sd.phones : sd.emails).get(key);
            if (meta != null) {
                if (evidence.length() > 0) {
                    evidence.append("；");
                }
                evidence.append(subject).append(" · ").append(meta);
            }
        }
        return signal(code, title, level, String.join("、", subjects) + " 的投标文件出现" + label + "："
                + display, "建议核对该联系方式/人员是否为同一经办人或关联主体，并结合投标授权与保证金流水复核。",
                subjects, evidence.toString());
    }

    private List<Map<String, Object>> personSignals(Map<String, SubjectData> data) {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, List<String>> owners = new LinkedHashMap<>();
        for (SubjectData subject : data.values()) {
            subject.people.keySet().forEach(p -> owners.computeIfAbsent(p, k -> new ArrayList<>()).add(subject.subject));
        }
        for (Map.Entry<String, List<String>> e : owners.entrySet()) {
            if (e.getValue().size() < 2) {
                continue;
            }
            StringBuilder evidence = new StringBuilder();
            for (String subject : e.getValue()) {
                String meta = data.get(subject).people.get(e.getKey());
                if (meta != null) {
                    if (evidence.length() > 0) {
                        evidence.append("；");
                    }
                    evidence.append(subject).append(" · ").append(meta);
                }
            }
            out.add(signal("D02", "关键人员交叉一致", "Level-2",
                    String.join("、", e.getValue()) + " 的投标文件出现相同人员：" + e.getKey(),
                    "建议核对人员任职、社保与授权关系，确认是否存在同一主体控制或代拟标书。",
                    e.getValue(), evidence.toString()));
        }
        return out;
    }

    private List<Map<String, Object>> duplicateFileSignals(Map<String, List<BidDocumentView>> bySubject,
            Set<String> parsedSubjects) {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Map<String, BidDocumentView>> groups = new LinkedHashMap<>();
        for (String subject : parsedSubjects) {
            for (BidDocumentView doc : bySubject.getOrDefault(subject, List.of())) {
                if (!"PARSED".equalsIgnoreCase(doc.parseStatus())) {
                    continue;
                }
                String hash = doc.contentHash();
                if (hash == null || hash.isBlank()) {
                    continue;
                }
                groups.computeIfAbsent(hash, k -> new LinkedHashMap<>()).putIfAbsent(subject, doc);
            }
        }
        for (Map.Entry<String, Map<String, BidDocumentView>> e : groups.entrySet()) {
            if (e.getValue().size() < 2) {
                continue;
            }
            List<String> subjects = new ArrayList<>(e.getValue().keySet());
            StringBuilder evidence = new StringBuilder();
            for (Map.Entry<String, BidDocumentView> doc : e.getValue().entrySet()) {
                if (evidence.length() > 0) {
                    evidence.append("；");
                }
                evidence.append(doc.getKey()).append(" · ").append(doc.getValue().filename());
            }
            out.add(signal("D04", "投标文件内容完全一致", "Level-1",
                    String.join("、", subjects) + " 上传了内容哈希相同的投标文件",
                    "建议核对上传来源与制作过程，确认是否由同一主体编制或代为递交。",
                    subjects, evidence.toString()));
        }
        return out;
    }

    private List<Map<String, Object>> mentionSignals(Map<String, SubjectData> data) {
        List<Map<String, Object>> out = new ArrayList<>();
        List<String> subjects = new ArrayList<>(data.keySet());
        for (SubjectData owner : data.values()) {
            for (String other : subjects) {
                if (other.equals(owner.subject) || other.length() < 4) {
                    continue;
                }
                String hit = owner.findMention(other);
                if (hit != null) {
                    out.add(signal("D05", "投标文件相互提及", "Level-2",
                            owner.subject + " 的投标文件中出现其他投标人名称：" + other,
                            "建议核对该章节上下文，确认是否存在陪标、代写或串通投标情形。",
                            List.of(owner.subject, other), hit));
                }
            }
        }
        return out;
    }

    private List<Map<String, Object>> overlapSignals(Map<String, SubjectData> data) {
        List<Map<String, Object>> out = new ArrayList<>();
        List<SubjectData> subjects = new ArrayList<>(data.values());
        for (int i = 0; i < subjects.size(); i++) {
            for (int j = i + 1; j < subjects.size(); j++) {
                SubjectData a = subjects.get(i);
                SubjectData b = subjects.get(j);
                if (a.blockNorms.isEmpty() || b.blockNorms.isEmpty()) {
                    continue;
                }
                int sharedBlocks = 0;
                int sharedChars = 0;
                List<String> samples = new ArrayList<>();
                for (Map.Entry<String, String> e : a.blockNorms.entrySet()) {
                    String otherMeta = b.blockNorms.get(e.getKey());
                    if (otherMeta == null) {
                        continue;
                    }
                    sharedBlocks++;
                    sharedChars += e.getKey().length();
                    if (samples.size() < 3) {
                        samples.add("「" + cut(e.getValue(), 70) + "」");
                    }
                }
                if (sharedBlocks < MIN_OVERLAP_BLOCKS || sharedChars < MIN_OVERLAP_CHARS) {
                    continue;
                }
                int minChars = Math.min(a.normChars, b.normChars);
                double ratio = minChars <= 0 ? 0 : (double) sharedChars / minChars;
                if (ratio < MIN_OVERLAP_RATIO) {
                    continue;
                }
                String level = ratio >= 0.7 ? "Level-2" : "Level-3";
                String evidence = "相同文本块 " + sharedBlocks + " 段、约 " + sharedChars + " 字，占较少方文本 "
                        + Math.round(ratio * 100) + "%；样例：" + String.join("、", samples);
                out.add(signal("D03", "投标文件文本高度重合", level,
                        a.subject + " 与 " + b.subject + " 的投标文件存在 " + sharedBlocks + " 段完全相同文本",
                        "建议排除招标文件格式模板后复核非模板章节；若商务/技术方案大段一致，需启动串标核查。",
                        List.of(a.subject, b.subject), evidence));
            }
        }
        return out;
    }

    private List<Map<String, Object>> aiFindings(String tenantId, String projectId) {
        List<Map<String, Object>> rows = findings.list(tenantId, projectId, null, null, null, null,
                null, null, null, FINDING_LIMIT);
        List<Map<String, Object>> out = new ArrayList<>();
        if (rows == null) {
            return out;
        }
        for (Map<String, Object> row : rows) {
            String code = str(row.get("checkCode"));
            if (!code.startsWith("D")) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("findingId", row.get("findingId"));
            item.put("checkCode", code);
            item.put("subject", row.get("subject"));
            item.put("verdict", row.get("verdict"));
            item.put("verdictLabel", BidConstants.VERDICT_LABELS.getOrDefault(str(row.get("verdict")),
                    str(row.get("verdict"))));
            item.put("level", row.get("level"));
            item.put("levelLabel", LEVEL_LABELS.getOrDefault(str(row.get("level")), str(row.get("level"))));
            item.put("severity", row.get("severity"));
            item.put("severityLabel", BidConstants.SEVERITY_LABELS.getOrDefault(str(row.get("severity")),
                    str(row.get("severity"))));
            item.put("evidence", cut(str(row.get("evidence")), 320));
            item.put("suggestion", cut(str(row.get("suggestion")), 240));
            item.put("status", row.get("status"));
            out.add(item);
        }
        return out;
    }

    private Set<String> tenderContacts(String tenantId, String projectId) {
        Set<String> out = new LinkedHashSet<>();
        List<Map<String, Object>> rows = blocks.textsForKinds(tenantId, projectId,
                List.of("tender", "addendum", "clarify"), TENDER_BLOCK_LIMIT);
        if (rows == null) {
            return out;
        }
        for (Map<String, Object> row : rows) {
            String text = str(row.get("text"));
            Matcher phone = PHONE.matcher(text);
            while (phone.find()) {
                out.add("P:" + normalizePhone(phone.group(1)));
            }
            Matcher email = EMAIL.matcher(text);
            while (email.find()) {
                out.add("E:" + email.group().toLowerCase());
            }
        }
        return out;
    }

    private static Map<String, Object> signal(String code, String title, String level, String summary,
            String suggestion, List<String> bidders, String evidence) {
        String severity = switch (level) {
            case "Level-1", "Level-2" -> "HIGH";
            case "Level-3" -> "MEDIUM";
            default -> "LOW";
        };
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", code);
        out.put("title", title);
        out.put("level", level);
        out.put("levelLabel", LEVEL_LABELS.getOrDefault(level, level));
        out.put("severity", severity);
        out.put("severityLabel", BidConstants.SEVERITY_LABELS.getOrDefault(severity, severity));
        out.put("summary", summary);
        out.put("suggestion", suggestion);
        out.put("bidders", bidders);
        out.put("evidence", maskPhones(evidence));
        return out;
    }

    private static Map<String, Object> state(Map<String, Object> out, String state, String label, String message) {
        out.put("state", state);
        out.put("stateLabel", label);
        out.put("stateMessage", message);
        out.put("summary", message);
        out.put("riskLevel", "NONE");
        out.put("riskLabel", label);
        out.put("tone", "NO_BIDDERS".equals(state) ? "info" : "warn");
        return out;
    }

    private static List<Map<String, Object>> levelRows(List<Map<String, Object>> signals) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String level : BidConstants.EVIDENCE_LEVELS) {
            int count = 0;
            for (Map<String, Object> signal : signals) {
                if (level.equals(str(signal.get("level")))) {
                    count++;
                }
            }
            out.add(Map.of("level", level, "label", LEVEL_LABELS.get(level), "count", count));
        }
        return out;
    }

    private static boolean bidLike(String kind) {
        return "bid".equals(kind) || "boq".equals(kind);
    }

    private static String location(Map<String, Object> row) {
        String locator = str(row.get("locator"));
        Object page = row.get("page");
        StringBuilder sb = new StringBuilder();
        if (page != null && !String.valueOf(page).isBlank() && !"0".equals(String.valueOf(page))) {
            sb.append("第 ").append(page).append(" 页");
        }
        if (!locator.isBlank()) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(locator);
        }
        return sb.toString();
    }

    private static String maskPhone(String phone) {
        String digits = normalizePhone(phone);
        if (digits.length() < 7) {
            return phone;
        }
        return digits.substring(0, 3) + "****" + digits.substring(digits.length() - 4);
    }

    private static String normalizePhone(String phone) {
        return phone.replaceAll("[-－— ]", "");
    }

    private static String maskPhones(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        Matcher matcher = PHONE.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            matcher.appendReplacement(sb, Matcher.quoteReplacement(maskPhone(matcher.group(1))));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static String snippet(String text, int start, int end) {
        int from = Math.max(0, start - SNIPPET_RADIUS);
        int to = Math.min(text.length(), end + SNIPPET_RADIUS);
        return (from > 0 ? "…" : "") + text.substring(from, to).replaceAll("\\s+", " ").trim()
                + (to < text.length() ? "…" : "");
    }

    private static String normalizeBlock(String text) {
        return text.replaceAll("[\\s\\p{Punct}，。；：、“”‘’（）《》【】！？·—－…]+", "").toLowerCase();
    }

    private static int levelRank(String level) {
        int idx = BidConstants.EVIDENCE_LEVELS.indexOf(level);
        return idx < 0 ? BidConstants.EVIDENCE_LEVELS.size() : idx;
    }

    private static int severityRank(String severity) {
        int idx = BidConstants.SEVERITIES.indexOf(severity);
        return idx < 0 ? BidConstants.SEVERITIES.size() : idx;
    }

    private static String cut(String text, int limit) {
        if (text == null) {
            return "";
        }
        if (text.codePointCount(0, text.length()) <= limit) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, limit)) + "…";
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static final String LIMITATIONS =
            "仅基于已解析文本层做联系信息、关键人员、文件指纹、文本重合与相互引用比对，"
                    + "未覆盖扫描件/图片、股权与人员任职关系；结果仅为线索，须人工复核后定性。";

    private static final class SubjectData {
        final String subject;
        final Map<String, String> phones = new LinkedHashMap<>();
        final Map<String, String> emails = new LinkedHashMap<>();
        final Map<String, String> people = new LinkedHashMap<>();
        final List<String[]> rawBlocks = new ArrayList<>();
        final Map<String, String> blockNorms = new LinkedHashMap<>();
        int normChars;

        SubjectData(String subject) {
            this.subject = subject;
        }

        void absorb(String rawText, String meta, Set<String> tenderContacts) {
            String text = cut(rawText, BLOCK_TEXT_CAP);
            Matcher phone = PHONE.matcher(text);
            while (phone.find()) {
                String normalized = normalizePhone(phone.group(1));
                if (!tenderContacts.contains("P:" + normalized)) {
                    phones.putIfAbsent(normalized, withSnippet(meta, snippet(text, phone.start(), phone.end())));
                }
            }
            Matcher email = EMAIL.matcher(text);
            while (email.find()) {
                String value = email.group().toLowerCase();
                if (!tenderContacts.contains("E:" + value)) {
                    emails.putIfAbsent(value, withSnippet(meta, snippet(text, email.start(), email.end())));
                }
            }
            Matcher person = PERSON.matcher(text);
            while (person.find()) {
                String name = person.group(2).trim();
                if (name.length() < 2 || PERSON_STOP.contains(name)) {
                    continue;
                }
                people.putIfAbsent(name, withSnippet(meta,
                        person.group(1) + "：" + name + "（" + snippet(text, person.start(), person.end()) + "）"));
            }
            if (rawBlocks.size() < BLOCK_LIMIT) {
                rawBlocks.add(new String[] {text, meta == null ? "" : meta});
            }
            String normalized = normalizeBlock(text);
            if (normalized.length() >= 24) {
                if (!blockNorms.containsKey(normalized)) {
                    blockNorms.put(normalized, meta);
                    normChars += normalized.length();
                }
            }
        }

        String findMention(String other) {
            for (String[] block : rawBlocks) {
                int idx = block[0].indexOf(other);
                if (idx >= 0) {
                    return withSnippet(block[1], snippet(block[0], idx, idx + other.length()));
                }
            }
            return null;
        }

        private static String withSnippet(String meta, String snippet) {
            return (meta == null || meta.isBlank() ? "" : meta + " · ") + snippet;
        }
    }
}
