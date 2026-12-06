package com.inloe.poc.web;

public record CoverageExport(String taskId, int rows, byte[] body) {
}
