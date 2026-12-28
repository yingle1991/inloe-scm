package com.inloe.poc.notice;

/** 已有批量爬取任务在执行时再次触发。 */
public class BatchConflictException extends RuntimeException {

    private final String batchId;

    public BatchConflictException(String batchId) {
        super(batchId == null ? "已有批量爬取任务正在执行" : "已有批量爬取任务正在执行（batchId=" + batchId + "）");
        this.batchId = batchId;
    }

    public String batchId() {
        return batchId;
    }
}
