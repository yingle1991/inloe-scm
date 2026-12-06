package com.inloe.poc.web;

/**
 * 任务尚未到达终态，结果暂不可导出，对业务侧表现为 409。
 */
public class ResultNotReadyException extends RuntimeException {

    public ResultNotReadyException(String taskId) {
        super("任务尚未结束，结果不可导出：" + taskId);
    }
}
