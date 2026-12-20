package com.inloe.poc.video;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 确定性模拟素材库：在未配置 ASR/OCR、无字幕且无可用 ffmpeg 时生成可复现的会议/培训/宣讲转写与关键帧，
 * 结果统一标注 source=MOCK，便于演示与回归测试，不代表真实识别内容。
 */
public final class VideoMockLibrary {

    private VideoMockLibrary() {
    }

    public static String normalizeCategory(String category) {
        if (category == null) {
            return "other";
        }
        String c = category.trim().toLowerCase(Locale.ROOT);
        return switch (c) {
            case "meeting", "training", "presentation" -> c;
            default -> "other";
        };
    }

    public static boolean isMeeting(String category) {
        return "meeting".equals(normalizeCategory(category));
    }

    public static boolean isTraining(String category) {
        return "training".equals(normalizeCategory(category));
    }

    public static List<String> chapterTitles(String category) {
        return switch (normalizeCategory(category)) {
            case "meeting" -> List.of("会议开场与背景", "工作进展回顾", "问题与风险分析", "决议与行动分工", "总结与要求");
            case "training" -> List.of("课程导入与目标", "核心概念讲解", "操作流程与步骤", "常见问题解析", "练习与总结");
            case "presentation" -> List.of("背景与目标", "核心方案", "亮点与重点", "计划与风险", "总结");
            default -> List.of("内容概览", "核心要点", "重点说明", "计划与分工", "总结");
        };
    }

    public static List<VideoStore.SegmentDraft> segments(String title, String category, int durationSeconds) {
        String safeTitle = title == null || title.isBlank() ? "视频内容" : title.trim();
        String cat = normalizeCategory(category);
        List<String[]> pool = scriptPool(cat, safeTitle);
        int duration = Math.max(10, durationSeconds);
        int count = Math.max(5, Math.min(40, Math.round(duration / 12.0f)));
        int used = Math.min(pool.size(), count);
        // 先从脚本池按比例取前 needed 条，保证决定/行动项/总结出现
        List<Integer> order = new ArrayList<>();
        if (count <= pool.size()) {
            for (int i = 0; i < count; i++) {
                order.add((int) Math.round(i * (pool.size() - 1) / (double) (count - 1)));
            }
        } else {
            for (int i = 0; i < pool.size(); i++) {
                order.add(i);
            }
            for (int i = pool.size(); i < count; i++) {
                order.add(i % pool.size());
            }
        }
        List<VideoStore.SegmentDraft> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String[] entry = pool.get(order.get(i));
            int start = (int) ((long) i * duration * 1000L / count);
            int end = (int) ((long) (i + 1) * duration * 1000L / count) - (i == count - 1 ? 0 : 250);
            String text = entry[1];
            if (count > pool.size() && i >= pool.size()) {
                text = "（补充说明）" + text;
            }
            out.add(new VideoStore.SegmentDraft(Math.max(0, start), Math.max(start + 500, end),
                    entry[0], text, "MOCK"));
        }
        return out;
    }

    private static List<String[]> scriptPool(String cat, String title) {
        List<String[]> pool = new ArrayList<>();
        if ("meeting".equals(cat)) {
            add(pool, "主持人", "各位同事好，今天召开《" + title + "》专题会议，主要讨论上阶段进展、存在问题与下阶段计划。");
            add(pool, "张总", "先通报上阶段整体情况：各项任务总体按计划推进，关键节点完成率达到百分之九十以上。");
            add(pool, "李经理", "市场方面，华北区域新签合同额同比增长明显，但部分回款周期拉长，需要重点关注现金流。");
            add(pool, "王工", "生产方面，设备检修计划已经完成，产能保持稳定，本月没有发生安全环保事故。");
            add(pool, "赵经理", "技术方面，新系统上线后运行平稳，接口平均响应时间下降到三百毫秒以内。");
            add(pool, "李经理", "当前主要问题是部分物料采购周期偏长，容易影响交付节奏，建议提前锁定供应商。");
            add(pool, "张总", "会议决定：建立周度风险清单，由各条线负责人每周五中午前更新并及时上报。");
            add(pool, "张总", "会议决定：下阶段优先保障重点项目资源投入，压缩非紧急支出，预算调整方案报集团审批。");
            add(pool, "李经理", "行动项：李经理负责梳理回款台账，于下周三前提交重点客户清收计划。");
            add(pool, "王工", "行动项：王工负责完成设备备件安全库存测算，于本月底前形成采购建议清单。");
            add(pool, "赵经理", "行动项：赵经理负责推进系统二期需求评审，于下周五前输出需求规格说明书。");
            add(pool, "张总", "我再强调一点，安全和质量是底线，任何进度安排都不能以牺牲安全为代价。");
            add(pool, "主持人", "下阶段工作原则是问题不过夜、责任到人、闭环管理，请各条线按会议纪要抓好落实。");
            add(pool, "主持人", "今天的会议就到这里，会后由综合部整理会议纪要并发至各位，谢谢大家。");
        } else if ("training".equals(cat)) {
            add(pool, "讲师", "欢迎参加《" + title + "》培训课程，本次课程围绕基础概念、操作流程和常见问题三个部分展开。");
            add(pool, "讲师", "第一部分是背景与目标，掌握本课程内容能够帮助大家理解业务标准并规范日常操作。");
            add(pool, "讲师", "核心概念方面，首先要明确流程、角色和权限三者的关系，这是后续学习的基础。");
            add(pool, "讲师", "重点掌握三个关键步骤：事前准备、事中执行和事后复核，缺一不可。");
            add(pool, "讲师", "在事前准备阶段，需要核对资料清单，确认责任人，并按要求完成审批流程。");
            add(pool, "讲师", "在事中执行阶段，要注意时间节点和数据口径，所有记录必须真实完整、可追溯。");
            add(pool, "讲师", "在事后复核阶段，要对照检查表逐项核验，发现问题及时整改并形成闭环记录。");
            add(pool, "讲师", "常见问题一：资料不全是导致返工的主要原因，建议提交前使用检查表自查。");
            add(pool, "讲师", "常见问题二：审批超时会影响整体进度，请提前沟通并预留充足的审批时间。");
            add(pool, "讲师", "关键原则：先规范后效率，先确认后执行，过程留痕，结果可查。");
            add(pool, "讲师", "接下来做一个练习：请结合本岗位工作，列出三项最容易出错的环节并说明改进措施。");
            add(pool, "讲师", "总结一下，本节课程的重点是三个关键步骤和两个常见问题，请大家课后复习巩固。");
            add(pool, "讲师", "本次培训到此结束，课程资料和测验题已经发布，请大家按时完成并提交。");
            add(pool, "讲师", "感谢大家的参与，如有疑问欢迎在课后随时交流。");
        } else {
            add(pool, "主讲人", "大家好，今天由我向大家介绍《" + title + "》的整体情况，内容包括背景、核心方案和下一步计划。");
            add(pool, "主讲人", "首先介绍背景：随着业务规模扩大，统一标准和流程管控的重要性日益凸显。");
            add(pool, "主讲人", "核心方案包括三个部分：资源整合、流程再造和数据驱动决策。");
            add(pool, "主讲人", "在资源整合方面，我们统一了入口和台账，实现资产集中管理与权限分级。");
            add(pool, "主讲人", "在流程再造方面，关键环节全部线上化，做到事前有标准、事中有记录、事后可追溯。");
            add(pool, "主讲人", "在数据驱动方面，通过统一指标口径，为管理层提供及时准确的决策依据。");
            add(pool, "主讲人", "亮点一：全流程留痕，每一条结论都可以定位到原始材料的具体位置。");
            add(pool, "主讲人", "亮点二：权限继承机制确保不同部门只能访问授权范围内的数据。");
            add(pool, "主讲人", "重点说明：平台建设分三个阶段推进，第一阶段完成基础能力，第二阶段完成集成，第三阶段完成推广。");
            add(pool, "主讲人", "下一步计划：由项目组负责，于下月底前完成试点部门上线和培训。");
            add(pool, "主讲人", "风险提示：数据质量是决定效果的关键，请各业务部门配合做好数据清理。");
            add(pool, "主讲人", "总结来看，本项目将显著提升管理效率，降低合规风险，形成可持续的数据资产。");
            add(pool, "主讲人", "以上就是《" + title + "》的主要内容，欢迎各位提出意见和建议。");
            add(pool, "主讲人", "感谢大家的聆听，详细材料会后发送，谢谢。");
        }
        return pool;
    }

    private static void add(List<String[]> pool, String speaker, String text) {
        pool.add(new String[] {speaker, text});
    }

    public static List<VideoStore.KeyframeDraft> keyframes(String title, String category, int durationSeconds,
            List<VideoStore.SegmentDraft> segments, int intervalSeconds, int maxFrames) {
        int duration = Math.max(10, durationSeconds);
        int interval = Math.max(5, intervalSeconds);
        List<String> chapterTitles = chapterTitles(category);
        List<VideoStore.KeyframeDraft> out = new ArrayList<>();
        int count = Math.min(maxFrames, Math.max(1, duration / interval));
        for (int i = 0; i < count; i++) {
            int timeMs = i * interval * 1000;
            int chapterIdx = Math.min(chapterTitles.size() - 1,
                    (int) ((long) timeMs * chapterTitles.size() / (duration * 1000L)));
            String label = chapterTitles.get(chapterIdx);
            String excerpt = nearestText(segments, timeMs, 48);
            String ocr = "PPT · " + label + (excerpt.isEmpty() ? "" : "：" + excerpt);
            String caption = "画面展示「" + label + "」相关幻灯片与要点讲解（" + fmt(timeMs) + "）";
            out.add(new VideoStore.KeyframeDraft(timeMs, null, ocr, caption, label, "MOCK"));
        }
        return out;
    }

    static String nearestText(List<VideoStore.SegmentDraft> segments, int timeMs, int maxChars) {
        if (segments == null || segments.isEmpty()) {
            return "";
        }
        String best = "";
        int bestDist = Integer.MAX_VALUE;
        for (VideoStore.SegmentDraft seg : segments) {
            int dist = timeMs < seg.startMs() ? seg.startMs() - timeMs
                    : timeMs > seg.endMs() ? timeMs - seg.endMs() : 0;
            if (dist < bestDist) {
                bestDist = dist;
                best = seg.text();
            }
        }
        if (best == null) {
            return "";
        }
        return best.length() > maxChars ? best.substring(0, maxChars) : best;
    }

    public static String fmt(int timeMs) {
        int totalSeconds = Math.max(0, timeMs) / 1000;
        int h = totalSeconds / 3600;
        int m = (totalSeconds % 3600) / 60;
        int s = totalSeconds % 60;
        return h > 0 ? String.format("%d:%02d:%02d", h, m, s) : String.format("%02d:%02d", m, s);
    }
}
