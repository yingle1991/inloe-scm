package com.inloe.poc.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 行业方案数字员工 Skills 维护请求模型。 */
public final class DigitalEmployeeSkillDtos {

    private DigitalEmployeeSkillDtos() {
    }

    public record CreateRequest(
            @NotBlank @Size(max = 64)
            @Pattern(regexp = "^[a-z0-9]+(?:-[a-z0-9]+)*$",
                    message = "调用名只能由小写字母、数字和单个连字符组成")
            String dshName,
            @NotBlank @Size(max = 128) String name,
            @NotBlank @Size(max = 1000) String description,
            @Size(max = 60000) String instructions,
            Boolean enabled) {
    }

    public record UpdateRequest(
            @Size(max = 64)
            @Pattern(regexp = "^[a-z0-9]+(?:-[a-z0-9]+)*$",
                    message = "调用名只能由小写字母、数字和单个连字符组成")
            String dshName,
            @Size(max = 128) String name,
            @Size(max = 1000) String description,
            @Size(max = 60000) String instructions,
            Boolean enabled) {
    }
}
