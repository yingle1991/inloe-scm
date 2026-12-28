package com.inloe.poc.notice;

/** 站点已有爬取任务在执行时再次触发。 */
public class SiteCrawlConflictException extends RuntimeException {

    private final long siteId;
    private final Long runId;

    public SiteCrawlConflictException(long siteId, Long runId) {
        super(runId == null ? "该站点已有爬取任务正在执行" : "该站点已有爬取任务正在执行（runId=" + runId + "）");
        this.siteId = siteId;
        this.runId = runId;
    }

    public long siteId() {
        return siteId;
    }

    public Long runId() {
        return runId;
    }
}
