package com.inloe.poc.web;

public class CoverageNotFoundException extends RuntimeException {

    public CoverageNotFoundException(String taskId) {
        super("任务没有清单覆盖率数据：" + taskId);
    }
}
