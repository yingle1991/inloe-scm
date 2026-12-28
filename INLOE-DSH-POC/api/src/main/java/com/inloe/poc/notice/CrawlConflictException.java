package com.inloe.poc.notice;

/** 已有爬取任务在执行时再次触发。 */
public class CrawlConflictException extends RuntimeException {

    private final Long runId;

    public CrawlConflictException(Long runId) {
        super(runId == null ? "已有通知公告爬取任务正在执行" : "已有通知公告爬取任务正在执行（runId=" + runId + "）");
        this.runId = runId;
    }

    public Long runId() {
        return runId;
    }
}
